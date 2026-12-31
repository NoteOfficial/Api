package com.example.data.engine

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.example.data.model.CompatibilityStatus
import com.example.data.model.DownloadStatus
import com.example.data.model.FluxErrorCode
import com.example.data.model.MediaFormatOption
import com.example.data.model.MediaGalleryItem
import com.example.data.model.MediaInspectionResult
import com.example.data.security.CookieFormatter
import com.example.data.security.LogSanitizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.URI
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.min

data class EngineProgress(
    val status: DownloadStatus,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val progress: Float,
    val speedBytesPerSec: Double,
    val etaSeconds: Int
)

data class EngineDownloadResult(
    val file: File?,
    val title: String,
    val ext: String,
    val mimeType: String,
    val bytesWritten: Long,
    val separateVideoFile: File? = null,
    val separateAudioFile: File? = null
)

class FluxEngineException(
    val code: FluxErrorCode,
    override val message: String,
    val sanitizedDetail: String = ""
) : Exception(message)

interface ExtractionEngine {
    val engineName: String
    val isChaquopyAvailable: Boolean
    val ytDlpVersion: String

    suspend fun inspect(url: String, cookieFile: File?): Result<MediaInspectionResult>

    suspend fun download(
        url: String,
        formatId: String,
        preferredExt: String,
        preferredTitle: String,
        outDir: File,
        tempPartFile: File,
        speedCapKbps: Int,
        cookieFile: File?,
        cancelFlagFile: File? = null,
        requiresMerge: Boolean = false,
        onProgress: suspend (EngineProgress) -> Unit
    ): Result<EngineDownloadResult>

    suspend fun checkCompatibility(manifestUrl: String): CompatibilityStatus
}

class ChaquopyProgressBridge(
    private val onEvent: (String) -> Unit
) {
    fun emit(jsonPayload: String) {
        onEvent(jsonPayload)
    }
}

class HybridExtractionEngine(
    private val appContext: Context? = null,
    private val httpClient: OkHttpClient = defaultOkHttpClient()
) : ExtractionEngine {

    private val startLock = Any()

    private fun ensurePythonStarted(): Boolean {
        val ctx = appContext ?: return false
        return try {
            synchronized(startLock) {
                if (!Python.isStarted()) {
                    Python.start(AndroidPlatform(ctx))
                }
            }
            true
        } catch (t: Throwable) {
            LogSanitizer.record("W", "Chaquopy", "Python start unavailable: ${LogSanitizer.mask(t.message.orEmpty())}")
            false
        }
    }

    override val isChaquopyAvailable: Boolean
        get() = appContext != null && runCatching {
            Class.forName("com.chaquo.python.Python")
            true
        }.getOrDefault(false)

    override val engineName: String
        get() = if (isChaquopyAvailable) "Chaquopy + yt-dlp" else "Direct HTTP + MediaStore"

    override val ytDlpVersion: String
        get() = if (ensurePythonStarted()) {
            runCatching {
                val mod = Python.getInstance().getModule("downloader")
                mod.callAttr("get_engine_version").toString()
            }.getOrDefault("unavailable")
        } else if (isChaquopyAvailable) {
            "initializing"
        } else {
            "CI build only"
        }

    override suspend fun inspect(url: String, cookieFile: File?): Result<MediaInspectionResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val safeUrl = normalizeUrlForDedupe(validatePublicUrl(url))

                if (!isLikelyDirectMediaUrl(safeUrl) && ensurePythonStarted()) {
                    val json = invokeChaquopyFetchInfo(safeUrl, cookieFile)
                    if (json != null) {
                        val obj = JSONObject(json)
                        if (!obj.optBoolean("ok", false)) {
                            throw parseJsonError(obj)
                        }
                        return@runCatching parseInspectionJson(obj, safeUrl)
                    } else if (!isLikelyDirectMediaUrl(safeUrl)) {
                        throw FluxEngineException(
                            FluxErrorCode.ENGINE_OUTDATED,
                            "Embedded extractor bridge failed to respond for this link."
                        )
                    }
                }

                inspectDirectHttp(safeUrl, cookieFile)
            }
        }

    override suspend fun download(
        url: String,
        formatId: String,
        preferredExt: String,
        preferredTitle: String,
        outDir: File,
        tempPartFile: File,
        speedCapKbps: Int,
        cookieFile: File?,
        cancelFlagFile: File?,
        requiresMerge: Boolean,
        onProgress: suspend (EngineProgress) -> Unit
    ): Result<EngineDownloadResult> = withContext(Dispatchers.IO) {
        runCatching {
            val safeUrl = normalizeUrlForDedupe(validatePublicUrl(url))

            val isDirectOverride = formatId.startsWith("direct_url::")
            val rawEffective = if (isDirectOverride) {
                formatId.removePrefix("direct_url::")
            } else {
                safeUrl
            }.replace("&amp;", "&").trim()
            val effectiveUrl = normalizeUrlForDedupe(validatePublicUrl(rawEffective))
            val isDirectImage = formatId.startsWith("img_") || isLikelyDirectImageUrl(effectiveUrl)

            if (!isDirectOverride && !isDirectImage && !isLikelyDirectMediaUrl(effectiveUrl) && ensurePythonStarted()) {
                val json = invokeChaquopyDownload(
                    url = effectiveUrl,
                    outDir = outDir.absolutePath,
                    formatId = formatId,
                    cookieFile = cookieFile,
                    maxRateBytes = if (speedCapKbps > 0) speedCapKbps * 1024L else 0L,
                    cancelFlagPath = cancelFlagFile?.absolutePath ?: "",
                    requiresMerge = requiresMerge,
                    onProgress = onProgress
                ) ?: throw FluxEngineException(
                    FluxErrorCode.ENGINE_OUTDATED,
                    "Embedded yt-dlp bridge returned no response for this link."
                )

                val obj = JSONObject(json)
                if (!obj.optBoolean("ok", false)) throw parseJsonError(obj)

                val finalPath = obj.optString("filePath", "")
                val videoPath = obj.optString("videoPath", "")
                val audioPath = obj.optString("audioPath", "")
                val ext = obj.optString("ext", preferredExt).ifBlank { "mp4" }
                val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "video/mp4"

                val finalFile = finalPath.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.isFile }
                val separateVideo = videoPath.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.isFile }
                val separateAudio = audioPath.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.isFile }

                if (finalFile == null && (separateVideo == null || separateAudio == null)) {
                    throw FluxEngineException(
                        FluxErrorCode.FORMAT_UNAVAILABLE,
                        "Extractor finished without producing a usable media file."
                    )
                }

                return@runCatching EngineDownloadResult(
                    file = finalFile,
                    title = obj.optString("title", preferredTitle),
                    ext = ext,
                    mimeType = mime,
                    bytesWritten = finalFile?.length() ?: obj.optLong("bytesWritten", 0L),
                    separateVideoFile = separateVideo,
                    separateAudioFile = separateAudio
                )
            }

            if (!isDirectOverride && !isDirectImage && !isChaquopyAvailable && !isLikelyDirectMediaUrl(effectiveUrl)) {
                throw FluxEngineException(
                    FluxErrorCode.ENGINE_OUTDATED,
                    "This webpage requires the Chaquopy + yt-dlp build. Direct media URLs (.mp4, .m4a, .mp3, .webm, .jpg, .png, .webp) work directly here."
                )
            }

            downloadDirectWithRetry(
                url = effectiveUrl,
                preferredExt = preferredExt,
                preferredTitle = preferredTitle,
                tempPartFile = tempPartFile,
                speedCapKbps = speedCapKbps,
                cookieFile = cookieFile,
                cancelFlagFile = cancelFlagFile,
                onProgress = onProgress
            )
        }
    }

    override suspend fun checkCompatibility(manifestUrl: String): CompatibilityStatus =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val activeVersion = ytDlpVersion
            if (manifestUrl.isBlank()) {
                return@withContext CompatibilityStatus(
                    bundledEngine = engineName,
                    ytDlpVersion = activeVersion,
                    lastCheckedMs = now,
                    summary = if (isChaquopyAvailable) {
                        "Chaquopy + yt-dlp $activeVersion active. Add a manifest URL to track remote updates."
                    } else {
                        "Direct HTTP + MediaStore active. Build with Chaquopy enabled to extract social links."
                    },
                    isRemoteReachable = null
                )
            }

            runCatching {
                val safeUrl = validatePublicUrl(manifestUrl)
                val req = Request.Builder().url(safeUrl).get().build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        CompatibilityStatus(
                            bundledEngine = engineName,
                            ytDlpVersion = ytDlpVersion,
                            lastCheckedMs = now,
                            summary = "Manifest server returned HTTP ${resp.code}.",
                            isRemoteReachable = false
                        )
                    } else {
                        val body = resp.body?.string().orEmpty().take(4096)
                        val json = JSONObject(body)
                        val minYtDlp = json.optString("minYtDlpVersion", "latest")
                        val note = json.optString("statusNote", "Compatibility manifest reachable.")
                        CompatibilityStatus(
                            bundledEngine = engineName,
                            ytDlpVersion = ytDlpVersion,
                            lastCheckedMs = now,
                            summary = "Target yt-dlp: $minYtDlp — ${LogSanitizer.mask(note)}",
                            isRemoteReachable = true
                        )
                    }
                }
            }.getOrElse { err ->
                LogSanitizer.record("W", "Manifest", "Manifest check failed: ${err.message}")
                CompatibilityStatus(
                    bundledEngine = engineName,
                    ytDlpVersion = ytDlpVersion,
                    lastCheckedMs = now,
                    summary = "Could not reach manifest URL (offline or invalid JSON).",
                    isRemoteReachable = false
                )
            }
        }

    private fun inspectDirectHttp(safeUrl: String, cookieFile: File? = null): MediaInspectionResult {
        val uri = Uri.parse(safeUrl)
        val host = uri.host ?: "Web"

        val headReqBuilder = Request.Builder().url(safeUrl).head()
        inferCdnReferer(safeUrl)?.let { headReqBuilder.header("Referer", it) }
        attachScopedCookies(headReqBuilder, safeUrl, cookieFile)
        val headResponse = try {
            httpClient.newCall(headReqBuilder.build()).execute()
        } catch (io: IOException) {
            throw FluxEngineException(
                FluxErrorCode.NETWORK_DROP,
                "Could not connect to $host.",
                LogSanitizer.mask(io.message.orEmpty())
            )
        }

        // Some CDNs return 405 Method Not Allowed for HEAD — fall back to a 1-byte Range GET
        val finalResponse = if (headResponse.code == 405) {
            headResponse.close()
            try {
                httpClient.newCall(
                    Request.Builder().url(safeUrl).addHeader("Range", "bytes=0-0").get().build()
                ).execute()
            } catch (io: IOException) {
                throw FluxEngineException(
                    FluxErrorCode.NETWORK_DROP,
                    "Could not connect to $host.",
                    LogSanitizer.mask(io.message.orEmpty())
                )
            }
        } else {
            headResponse
        }

        finalResponse.use { resp ->
            val contentType = resp.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            val contentRangeTotal = resp.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
            val contentLength = contentRangeTotal ?: resp.header("Content-Length")?.toLongOrNull() ?: 0L
            val acceptRanges = resp.code == 206 || resp.header("Accept-Ranges")?.lowercase()?.contains("bytes") == true

            when (resp.code) {
                401, 403 -> throw FluxEngineException(
                    FluxErrorCode.AUTH_REQUIRED,
                    "Host denied access (HTTP ${resp.code}). Verify ownership or sign-in requirements.",
                    "HTTP ${resp.code}"
                )
                429 -> throw FluxEngineException(
                    FluxErrorCode.RATE_LIMITED,
                    "Host rate-limited this inspection (HTTP 429).",
                    "HTTP 429"
                )
                in 500..599 -> throw FluxEngineException(
                    FluxErrorCode.NETWORK_DROP,
                    "Server temporarily unavailable (HTTP ${resp.code}).",
                    "HTTP ${resp.code}"
                )
            }

            val isImageMime = contentType.startsWith("image/")
            val isMediaMime = contentType.startsWith("video/") ||
                contentType.startsWith("audio/") ||
                isImageMime ||
                contentType == "application/octet-stream"
            val directByUrl = isLikelyDirectMediaUrl(safeUrl)
            val directImgByUrl = isLikelyDirectImageUrl(safeUrl)

            if (!resp.isSuccessful || (!isMediaMime && !directByUrl)) {
                val lowerUrl = safeUrl.lowercase(Locale.US)
                if (lowerUrl.contains("widevine") || lowerUrl.contains("netflix.") || lowerUrl.contains("spotify.")) {
                    throw FluxEngineException(
                        FluxErrorCode.DRM_PROTECTED,
                        "Paid or DRM-protected streams cannot be downloaded.",
                        "DRM source pattern"
                    )
                }
                throw FluxEngineException(
                    FluxErrorCode.ENGINE_OUTDATED,
                    "This webpage requires the Chaquopy + yt-dlp build. Direct media URLs (.mp4, .m4a, .mp3, .webm, .jpg, .png, .webp) work directly here.",
                    "Content-Type: ${contentType.ifBlank { "unknown" }} (HTTP ${resp.code})"
                )
            }

            val lastSegment = uri.lastPathSegment
                ?.substringBefore('?')
                ?.substringAfterLast('/')
                .orEmpty()
            val inferredExt = MimeTypeMap.getSingleton()
                .getExtensionFromMimeType(contentType)
                ?.let { if (it == "jpeg") "jpg" else it }
                ?: lastSegment.substringAfterLast('.', "").takeIf { it.length in 2..5 }
                ?: when {
                    isImageMime || directImgByUrl -> "jpg"
                    contentType.startsWith("audio/") -> "m4a"
                    else -> "mp4"
                }

            val title = lastSegment
                .substringBeforeLast('.')
                .replace('_', ' ')
                .replace('-', ' ')
                .trim()
                .ifBlank { "Media from $host" }

            val isImage = isImageMime || directImgByUrl
            val isAudioOnly = !isImage && (contentType.startsWith("audio/") || inferredExt in setOf("mp3", "m4a", "wav", "ogg", "aac", "flac"))
            val resolvedMime = contentType.ifBlank {
                when {
                    isImage -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(inferredExt) ?: "image/jpeg"
                    isAudioOnly -> "audio/mp4"
                    else -> "video/mp4"
                }
            }

            if (isImage) {
                val galleryItem = MediaGalleryItem(
                    id = "img_1",
                    url = safeUrl,
                    previewUrl = safeUrl,
                    label = "Original ${inferredExt.uppercase(Locale.US)}",
                    ext = inferredExt,
                    estimatedBytes = contentLength,
                    isVideo = false,
                    isThumbnail = false,
                    referer = "https://$host/"
                )
                return MediaInspectionResult(
                    normalizedUrl = safeUrl,
                    title = title,
                    uploader = host,
                    sourceName = host.removePrefix("www."),
                    durationSec = 0,
                    thumbnailUrl = safeUrl,
                    mimeType = resolvedMime,
                    engineLabel = engineName,
                    formats = emptyList(),
                    isDirectStream = true,
                    mediaKind = "image",
                    galleryItems = listOf(galleryItem)
                )
            }

            val primaryFormat = MediaFormatOption(
                formatId = if (isAudioOnly) "direct_audio_$inferredExt" else "direct_video_$inferredExt",
                label = buildString {
                    append(if (isAudioOnly) "Original Audio" else "Original Video")
                    append(" ${inferredExt.uppercase(Locale.US)}")
                    if (acceptRanges) append(" • Resumable")
                },
                ext = inferredExt,
                estimatedBytes = contentLength,
                hasVideo = !isAudioOnly,
                hasAudio = true,
                requiresMerge = false
            )

            return MediaInspectionResult(
                normalizedUrl = safeUrl,
                title = title,
                uploader = host,
                sourceName = host.removePrefix("www."),
                durationSec = 0,
                thumbnailUrl = "",
                mimeType = resolvedMime,
                engineLabel = engineName,
                formats = listOf(primaryFormat),
                isDirectStream = true,
                mediaKind = if (isAudioOnly) "audio" else "video"
            )
        }
    }

    private enum class CdnHeaderProfile {
        BROWSER_WITH_REFERER,
        DESKTOP_NO_REFERER,
        CRAWLER_SOCIAL
    }

    private suspend fun downloadDirectWithRetry(
        url: String,
        preferredExt: String,
        preferredTitle: String,
        tempPartFile: File,
        speedCapKbps: Int,
        cookieFile: File?,
        cancelFlagFile: File?,
        onProgress: suspend (EngineProgress) -> Unit
    ): EngineDownloadResult {
        val isSocialCdn = url.lowercase(Locale.US).let {
            it.contains("fbcdn") || it.contains("fbsbx") || it.contains("facebook") ||
                it.contains("instagram") || it.contains("cdninstagram") || it.contains("tiktokcdn")
        }
        val profiles = buildList {
            add(CdnHeaderProfile.BROWSER_WITH_REFERER)
            add(CdnHeaderProfile.DESKTOP_NO_REFERER)
            if (isSocialCdn) add(CdnHeaderProfile.CRAWLER_SOCIAL)
        }

        var lastError: FluxEngineException? = null
        for ((idx, profile) in profiles.withIndex()) {
            try {
                return downloadDirectStream(
                    url = url,
                    preferredExt = preferredExt,
                    preferredTitle = preferredTitle,
                    tempPartFile = tempPartFile,
                    speedCapKbps = speedCapKbps,
                    cookieFile = cookieFile,
                    cancelFlagFile = cancelFlagFile,
                    headerProfile = profile,
                    onProgress = onProgress
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (fe: FluxEngineException) {
                lastError = fe
                val isHeaderRejected = fe.sanitizedDetail.contains("400") ||
                    fe.sanitizedDetail.contains("403") ||
                    fe.sanitizedDetail.contains("416") ||
                    fe.message.contains("400") ||
                    fe.message.contains("403")
                if (isHeaderRejected) {
                    if (tempPartFile.exists()) runCatching { tempPartFile.delete() }
                    LogSanitizer.record("W", "CDN", "Profile ${profile.name} rejected (${fe.message}); trying fallback profile.")
                    continue
                }
                if (!fe.code.retryable || idx >= profiles.lastIndex) break
                delay((1000L * (1 shl idx)).coerceAtMost(4000L))
            } catch (io: IOException) {
                lastError = FluxEngineException(
                    FluxErrorCode.NETWORK_DROP,
                    "Network connection dropped while downloading.",
                    LogSanitizer.mask(io.message.orEmpty())
                )
                if (idx >= profiles.lastIndex) break
                delay((1000L * (1 shl idx)).coerceAtMost(4000L))
            }
        }

        // Final fallback via Python urllib multi-profile binary downloader (handles lookaside.fbsbx & strict fbcdn edges)
        if (ensurePythonStarted() && (isLikelyDirectImageUrl(url) || preferredExt.lowercase(Locale.US) in DIRECT_IMAGE_EXTENSIONS)) {
            val pyJson = invokeChaquopyImageFallback(url, tempPartFile.absolutePath, inferCdnReferer(url).orEmpty(), cookieFile)
            if (pyJson != null) {
                val obj = JSONObject(pyJson)
                if (obj.optBoolean("ok", false)) {
                    val resolvedExt = obj.optString("ext", preferredExt).ifBlank { "jpg" }
                    val finalFile = finalizePartFile(tempPartFile, resolvedExt)
                    val mime = obj.optString("contentType", "image/jpeg").ifBlank { "image/jpeg" }
                    val bytes = finalFile.length()
                    onProgress(EngineProgress(DownloadStatus.EXPORTING, bytes, bytes, 0.99f, 0.0, 0))
                    return EngineDownloadResult(finalFile, preferredTitle, resolvedExt, mime, bytes)
                }
            }
        }

        throw lastError ?: FluxEngineException(FluxErrorCode.NETWORK_DROP, "Download failed across all CDN strategies.")
    }

    private suspend fun downloadDirectStream(
        url: String,
        preferredExt: String,
        preferredTitle: String,
        tempPartFile: File,
        speedCapKbps: Int,
        cookieFile: File?,
        cancelFlagFile: File?,
        headerProfile: CdnHeaderProfile,
        onProgress: suspend (EngineProgress) -> Unit
    ): EngineDownloadResult {
        tempPartFile.parentFile?.mkdirs()
        val isImageTarget = isLikelyDirectImageUrl(url) || preferredExt.lowercase(Locale.US) in DIRECT_IMAGE_EXTENSIONS
        val existingBytes = if (!isImageTarget && tempPartFile.exists()) tempPartFile.length() else 0L

        val ua = when (headerProfile) {
            CdnHeaderProfile.BROWSER_WITH_REFERER -> MOBILE_USER_AGENT
            CdnHeaderProfile.DESKTOP_NO_REFERER -> DESKTOP_USER_AGENT
            CdnHeaderProfile.CRAWLER_SOCIAL -> CRAWLER_USER_AGENT
        }
        val acceptHeader = if (isImageTarget) {
            "image/avif,image/webp,image/apng,image/*,*/*;q=0.8"
        } else {
            "*/*"
        }

        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", ua)
            .header("Accept", acceptHeader)
            .header("Accept-Language", "en-US,en;q=0.9")
            .get()
        if (headerProfile == CdnHeaderProfile.BROWSER_WITH_REFERER) {
            inferCdnReferer(url)?.let { reqBuilder.header("Referer", it) }
        }
        attachScopedCookies(reqBuilder, url, cookieFile)
        if (existingBytes > 0L) {
            reqBuilder.addHeader("Range", "bytes=$existingBytes-")
        }

        val call = httpClient.newCall(reqBuilder.build())
        call.execute().use { resp ->
            when (resp.code) {
                400 -> throw FluxEngineException(FluxErrorCode.FORMAT_UNAVAILABLE, "CDN rejected request (HTTP 400).", "HTTP 400")
                401, 403 -> throw FluxEngineException(FluxErrorCode.AUTH_REQUIRED, "Access denied (HTTP ${resp.code}).", "HTTP ${resp.code}")
                404, 410 -> throw FluxEngineException(FluxErrorCode.FORMAT_UNAVAILABLE, "Media resource no longer exists (HTTP ${resp.code}).", "HTTP ${resp.code}")
                429 -> throw FluxEngineException(FluxErrorCode.RATE_LIMITED, "Rate limited by host (HTTP 429).", "HTTP 429")
                in 500..599 -> throw FluxEngineException(FluxErrorCode.NETWORK_DROP, "Server error (HTTP ${resp.code}).", "HTTP ${resp.code}")
            }

            if (resp.code == 416 && existingBytes > 0L) {
                val finalFile = finalizePartFile(tempPartFile, preferredExt)
                val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(preferredExt) ?: "video/mp4"
                return EngineDownloadResult(finalFile, preferredTitle, preferredExt, mime, finalFile.length())
            }

            if (!resp.isSuccessful) {
                throw FluxEngineException(FluxErrorCode.NETWORK_DROP, "Download failed (HTTP ${resp.code}).", "HTTP ${resp.code}")
            }

            val isPartial = resp.code == 206
            val startOffset = if (isPartial) existingBytes else 0L
            val body = resp.body ?: throw FluxEngineException(FluxErrorCode.NETWORK_DROP, "Empty server response.")
            val remainingLength = body.contentLength()
            val totalBytes = if (remainingLength > 0L) startOffset + remainingLength else 0L
            val contentType = body.contentType()?.toString()?.substringBefore(';')?.trim().orEmpty()

            var downloaded = startOffset
            var windowBytes = 0L
            var windowStartNs = System.nanoTime()
            var lastEmitNs = 0L
            val capBytesPerSec = if (speedCapKbps > 0) speedCapKbps * 1024L else 0L
            val buffer = ByteArray(32 * 1024)

            FileOutputStream(tempPartFile, isPartial).use { out ->
                body.byteStream().use { input ->
                    while (true) {
                        if (cancelFlagFile?.exists() == true) {
                            throw CancellationException("Cancelled via flag file")
                        }
                        val read = input.read(buffer)
                        if (read == -1) break
                        out.write(buffer, 0, read)
                        downloaded += read
                        windowBytes += read

                        val nowNs = System.nanoTime()
                        if (capBytesPerSec > 0L) {
                            val elapsedMs = (nowNs - windowStartNs) / 1_000_000L
                            val expectedMs = (windowBytes * 1000L) / capBytesPerSec
                            if (expectedMs > elapsedMs) {
                                delay(min(expectedMs - elapsedMs, 250L))
                            }
                        }

                        if (nowNs - lastEmitNs >= 250_000_000L) {
                            val elapsedSec = ((nowNs - windowStartNs).coerceAtLeast(1_000_000L)) / 1_000_000_000.0
                            val speed = windowBytes / elapsedSec
                            val progress = if (totalBytes > 0L) (downloaded.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
                            val eta = if (totalBytes > 0L && speed > 1.0) {
                                ((totalBytes - downloaded) / speed).toInt().coerceAtLeast(0)
                            } else -1
                            onProgress(
                                EngineProgress(
                                    status = DownloadStatus.DOWNLOADING,
                                    downloadedBytes = downloaded,
                                    totalBytes = totalBytes,
                                    progress = progress,
                                    speedBytesPerSec = speed,
                                    etaSeconds = eta
                                )
                            )
                            lastEmitNs = nowNs
                            if (elapsedSec >= 1.5) {
                                windowBytes = 0L
                                windowStartNs = nowNs
                            }
                        }
                    }
                }
            }

            val resolvedMime = contentType.ifBlank {
                MimeTypeMap.getSingleton().getMimeTypeFromExtension(preferredExt) ?: "video/mp4"
            }
            val resolvedExt = MimeTypeMap.getSingleton()
                .getExtensionFromMimeType(resolvedMime)
                ?.let { if (it == "jpeg") "jpg" else it }
                ?.takeIf { it.isNotBlank() }
                ?: preferredExt
            val finalFile = finalizePartFile(tempPartFile, resolvedExt)
            return EngineDownloadResult(
                file = finalFile,
                title = preferredTitle,
                ext = resolvedExt,
                mimeType = resolvedMime,
                bytesWritten = finalFile.length()
            )
        }
    }

    private fun finalizePartFile(partFile: File, ext: String): File {
        val baseName = partFile.name.removeSuffix(".part")
        val target = File(partFile.parentFile, "$baseName.$ext")
        if (target.exists()) target.delete()
        if (!partFile.renameTo(target)) {
            partFile.copyTo(target, overwrite = true)
            partFile.delete()
        }
        return target
    }

    private fun invokeChaquopyFetchInfo(url: String, cookieFile: File?): String? {
        return runCatching {
            val mod = Python.getInstance().getModule("downloader")
            mod.callAttr("fetch_info", url, cookieFile?.absolutePath ?: "").toString()
        }.onFailure {
            LogSanitizer.record("W", "Chaquopy", "fetch_info failed: ${LogSanitizer.mask(it.message.orEmpty())}")
        }.getOrNull()
    }

    private fun invokeChaquopyImageFallback(
        url: String,
        outPath: String,
        referer: String,
        cookieFile: File?
    ): String? {
        return runCatching {
            val mod = Python.getInstance().getModule("downloader")
            mod.callAttr("download_image_fallback", url, outPath, referer, cookieFile?.absolutePath ?: "").toString()
        }.onFailure {
            LogSanitizer.record("W", "Chaquopy", "download_image_fallback failed: ${LogSanitizer.mask(it.message.orEmpty())}")
        }.getOrNull()
    }

    private fun invokeChaquopyDownload(
        url: String,
        outDir: String,
        formatId: String,
        cookieFile: File?,
        maxRateBytes: Long,
        cancelFlagPath: String,
        requiresMerge: Boolean,
        onProgress: suspend (EngineProgress) -> Unit
    ): String? {
        var maxDownloadedSeen = 0L
        var maxTotalSeen = 0L
        val bridge = ChaquopyProgressBridge { jsonStr ->
            runCatching {
                val p = JSONObject(jsonStr)
                val stateName = p.optString("state", DownloadStatus.DOWNLOADING.name)
                val status = runCatching { DownloadStatus.valueOf(stateName) }.getOrDefault(DownloadStatus.DOWNLOADING)
                val emittedDl = p.optLong("downloadedBytes", 0L)
                val emittedTotal = p.optLong("totalBytes", 0L)
                if (emittedDl > maxDownloadedSeen) maxDownloadedSeen = emittedDl
                if (emittedTotal > maxTotalSeen) maxTotalSeen = emittedTotal
                val progress = EngineProgress(
                    status = status,
                    downloadedBytes = maxDownloadedSeen,
                    totalBytes = maxTotalSeen,
                    progress = p.optDouble("progress", 0.0).toFloat().coerceIn(0f, 1f),
                    speedBytesPerSec = p.optDouble("speedBytesPerSec", 0.0),
                    etaSeconds = p.optInt("etaSeconds", -1)
                )
                runBlocking { onProgress(progress) }
            }
        }
        return runCatching {
            val mod = Python.getInstance().getModule("downloader")
            mod.callAttr(
                "download_media",
                url,
                outDir,
                formatId,
                bridge,
                cookieFile?.absolutePath ?: "",
                maxRateBytes,
                cancelFlagPath,
                requiresMerge
            ).toString()
        }.onFailure {
            LogSanitizer.record("W", "Chaquopy", "download_media failed: ${LogSanitizer.mask(it.message.orEmpty())}")
        }.getOrNull()
    }

    private fun parseInspectionJson(obj: JSONObject, fallbackUrl: String): MediaInspectionResult {
        val formatsArray = obj.optJSONArray("formats")
        val formats = mutableListOf<MediaFormatOption>()
        if (formatsArray != null) {
            for (i in 0 until formatsArray.length()) {
                val f = formatsArray.getJSONObject(i)
                formats.add(
                    MediaFormatOption(
                        formatId = f.optString("formatId"),
                        label = f.optString("label"),
                        ext = f.optString("ext", "mp4"),
                        height = f.optInt("height", 0),
                        bitrateKbps = f.optInt("bitrateKbps", 0),
                        estimatedBytes = f.optLong("estimatedBytes", 0L),
                        hasVideo = f.optBoolean("hasVideo", true),
                        hasAudio = f.optBoolean("hasAudio", true),
                        requiresMerge = f.optBoolean("requiresMerge", false)
                    )
                )
            }
        }
        val galleryArray = obj.optJSONArray("galleryItems")
        val galleryItems = mutableListOf<MediaGalleryItem>()
        if (galleryArray != null) {
            for (i in 0 until galleryArray.length()) {
                val g = galleryArray.getJSONObject(i)
                val gUrl = g.optString("url", "")
                if (gUrl.isBlank()) continue
                galleryItems.add(
                    MediaGalleryItem(
                        id = g.optString("id", "img_${i + 1}"),
                        url = gUrl,
                        previewUrl = g.optString("previewUrl", gUrl).ifBlank { gUrl },
                        label = g.optString("label", "Photo ${i + 1}"),
                        ext = g.optString("ext", "jpg").ifBlank { "jpg" },
                        width = g.optInt("width", 0),
                        height = g.optInt("height", 0),
                        estimatedBytes = g.optLong("estimatedBytes", 0L),
                        isVideo = g.optBoolean("isVideo", false),
                        isThumbnail = g.optBoolean("isThumbnail", false),
                        referer = g.optString("referer", "")
                    )
                )
            }
        }
        return MediaInspectionResult(
            normalizedUrl = obj.optString("url", fallbackUrl),
            title = obj.optString("title", "Untitled Media"),
            uploader = obj.optString("uploader", "Unknown"),
            sourceName = obj.optString("sourceName", "Web"),
            durationSec = obj.optInt("durationSec", 0),
            thumbnailUrl = obj.optString("thumbnailUrl", galleryItems.firstOrNull()?.previewUrl.orEmpty()),
            mimeType = if (formats.isEmpty() && galleryItems.isNotEmpty() && !galleryItems.first().isVideo) "image/jpeg" else "video/mp4",
            engineLabel = "Chaquopy + yt-dlp ${obj.optString("engineVersion", "")}".trim(),
            formats = formats,
            isDirectStream = false,
            mediaKind = obj.optString("mediaKind", if (galleryItems.size > 1 && formats.isEmpty()) "carousel" else "video"),
            galleryItems = galleryItems
        )
    }

    private fun parseJsonError(obj: JSONObject): FluxEngineException {
        val rawCode = obj.optString("errorCode", FluxErrorCode.NETWORK_DROP.name)
        val code = runCatching { FluxErrorCode.valueOf(rawCode) }.getOrDefault(FluxErrorCode.NETWORK_DROP)
        return FluxEngineException(
            code = code,
            message = obj.optString("message", code.guidance),
            sanitizedDetail = LogSanitizer.mask(obj.optString("sanitizedDetail", ""))
        )
    }

    private fun isLikelyDirectMediaUrl(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#').lowercase(Locale.US)
        return DIRECT_EXTENSIONS.any { path.endsWith(".$it") }
    }

    private fun isLikelyDirectImageUrl(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#').lowercase(Locale.US)
        return DIRECT_IMAGE_EXTENSIONS.any { path.endsWith(".$it") }
    }

    companion object {
        private val DIRECT_IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "bmp")
        private val DIRECT_EXTENSIONS = setOf("mp4", "m4v", "mov", "webm", "mkv", "mp3", "m4a", "aac", "ogg", "wav", "flac") + DIRECT_IMAGE_EXTENSIONS

        private const val MOBILE_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        private const val DESKTOP_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private const val CRAWLER_USER_AGENT =
            "facebookexternalhit/1.1 (+http://www.facebook.com/externalhit_uatext.php)"

        fun isDirectImageExtension(ext: String): Boolean = ext.lowercase(Locale.US) in DIRECT_IMAGE_EXTENSIONS

        fun inferCdnReferer(url: String): String? {
            val host = runCatching { URI(url).host?.lowercase(Locale.US).orEmpty() }.getOrDefault("")
            return when {
                host.contains("cdninstagram") || host.contains("instagram") -> "https://www.instagram.com/"
                host.contains("fbcdn") || host.contains("fbsbx") || host.contains("facebook") -> "https://www.facebook.com/"
                host.contains("tiktokcdn") || host.contains("tiktok") -> "https://www.tiktok.com/"
                host.contains("ytimg") || host.contains("youtube") -> "https://www.youtube.com/"
                else -> null
            }
        }

        fun resolveCdnUserAgent(url: String): String {
            val host = runCatching { URI(url).host?.lowercase(Locale.US).orEmpty() }.getOrDefault("")
            return if (host.contains("fbsbx")) CRAWLER_USER_AGENT else DESKTOP_USER_AGENT
        }

        /**
         * Normalizes URL casing, removes #fragment, and trims trailing root slashes for accurate deduplication.
         */
        fun normalizeUrlForDedupe(raw: String): String {
            val trimmed = raw.trim().substringBefore('#')
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return trimmed
            val scheme = uri.scheme?.lowercase(Locale.US) ?: return trimmed
            val host = uri.host?.lowercase(Locale.US) ?: return trimmed
            val portPart = if (uri.port != -1 && !(scheme == "http" && uri.port == 80) && !(scheme == "https" && uri.port == 443)) {
                ":${uri.port}"
            } else ""
            val path = uri.rawPath.orEmpty().ifEmpty { "/" }.let { if (it.length > 1) it.trimEnd('/') else it }
            val query = uri.rawQuery?.let { "?$it" }.orEmpty()
            return "$scheme://$host$portPart$path$query"
        }

        /**
         * Restricts schemes to http/https and blocks loopback, private LAN, link-local, and unspecified hosts.
         */
        fun validatePublicUrl(raw: String): String {
            val trimmed = raw.trim()
            val parsed = runCatching { URI(trimmed) }.getOrNull()
                ?: throw FluxEngineException(FluxErrorCode.INVALID_URL, "Enter a valid http:// or https:// URL.")
            val scheme = parsed.scheme?.lowercase(Locale.US).orEmpty()
            val host = parsed.host?.lowercase(Locale.US).orEmpty()
            if (scheme !in setOf("http", "https") || host.isBlank()) {
                throw FluxEngineException(FluxErrorCode.INVALID_URL, "Only public http:// and https:// links are allowed.")
            }
            if (host == "localhost" || host == "localhost.localdomain" || host == "0.0.0.0") {
                throw FluxEngineException(FluxErrorCode.INVALID_URL, "Localhost targets are blocked.")
            }
            runCatching { InetAddress.getAllByName(host) }.getOrNull()?.forEach { addr ->
                if (addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isSiteLocalAddress || addr.isAnyLocalAddress) {
                    throw FluxEngineException(FluxErrorCode.INVALID_URL, "Private or loopback addresses are blocked.")
                }
            }
            return trimmed
        }

        fun attachScopedCookies(reqBuilder: Request.Builder, url: String, cookieFile: File?) {
            if (cookieFile == null || !cookieFile.isFile) return
            val raw = runCatching { cookieFile.readText() }.getOrNull() ?: return
            val header = CookieFormatter.buildCookieHeaderForUrl(raw, url) ?: return
            reqBuilder.header("Cookie", header)
            reqBuilder.tag(File::class.java, cookieFile)
        }

        private val ssrfRedirectInterceptor = Interceptor { chain ->
            val request = chain.request()
            validatePublicUrl(request.url.toString())
            val response = chain.proceed(request)
            if (response.isRedirect) {
                val location = response.header("Location")
                if (!location.isNullOrBlank()) {
                    val resolved = request.url.resolve(location)
                    if (resolved != null) {
                        validatePublicUrl(resolved.toString())
                    }
                }
            }
            response
        }

        private val scopedCookieHopInterceptor = Interceptor { chain ->
            val request = chain.request()
            val cookieFile = request.tag(File::class.java)
            if (cookieFile == null || !cookieFile.isFile) {
                val stripped = if (request.header("Cookie") != null && !"https".equals(request.url.scheme, ignoreCase = true)) {
                    request.newBuilder().removeHeader("Cookie").build()
                } else {
                    request
                }
                return@Interceptor chain.proceed(stripped)
            }
            val raw = runCatching { cookieFile.readText() }.getOrNull()
            val hopHeader = CookieFormatter.buildCookieHeaderForUrl(raw, request.url.toString())
            val updated = request.newBuilder().apply {
                removeHeader("Cookie")
                if (!hopHeader.isNullOrBlank()) {
                    header("Cookie", hopHeader)
                }
            }.build()
            chain.proceed(updated)
        }

        fun defaultOkHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(45, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .addInterceptor(ssrfRedirectInterceptor)
                .addNetworkInterceptor(scopedCookieHopInterceptor)
                .build()
        }
    }
}
