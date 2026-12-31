package com.example.data.storage

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.example.data.model.MediaCategory
import com.example.data.model.StoragePreflightResult
import com.example.data.security.LogSanitizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream

data class ExportedMediaInfo(
    val uriString: String,
    val relativePath: String
)

class StoragePreflight(private val context: Context) {

    val stagingDir: File
        get() = File(context.filesDir, "staging").apply { mkdirs() }

    private val legacyExportDir: File
        get() = File(context.filesDir, "exports").apply { mkdirs() }

    fun availableBytes(): Long {
        return runCatching {
            val stat = StatFs(context.filesDir.absolutePath)
            stat.availableBytes
        }.getOrDefault(0L)
    }

    /**
     * Checks freeBytes >= estimatedBytes * 1.5 (reserves headroom for temp merge & export).
     * When size is unknown (0L), requires at least 64 MB of baseline free space.
     */
    fun checkPreflight(estimatedBytes: Long): StoragePreflightResult {
        val free = availableBytes()
        val effectiveEstimate = if (estimatedBytes > 0L) estimatedBytes else 0L
        val required = if (effectiveEstimate > 0L) {
            (effectiveEstimate * 1.5).toLong()
        } else {
            MIN_UNKNOWN_SIZE_BYTES
        }
        return StoragePreflightResult(
            freeBytes = free,
            estimatedBytes = effectiveEstimate,
            requiredBytes = required,
            hasEnoughSpace = free >= required
        )
    }

    fun sanitizeFileName(raw: String, ext: String): String {
        val cleanedBase = raw
            .replace("..", "_")
            .replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1F]+"), "_")
            .replace(Regex("\\s+"), " ")
            .trim(' ', '.', '_', '-')
            .take(100)
            .ifBlank { "fluxfetch_media" }
        val safeExt = ext.lowercase().replace(Regex("[^a-z0-9]"), "").ifBlank { "mp4" }
        return "$cleanedBase.$safeExt"
    }

    suspend fun getTempUsageBytes(): Long = withContext(Dispatchers.IO) {
        val dirs = listOf(stagingDir, File(context.cacheDir, "vault_tmp"), File(context.cacheDir, "logs"))
        dirs.sumOf { dir ->
            if (!dir.exists()) 0L
            else dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }
    }

    suspend fun cleanupOrphanedParts(activeTempPaths: Set<String> = emptySet()): Int =
        withContext(Dispatchers.IO) {
            var removed = 0
            val canonicalActive = activeTempPaths.mapNotNull {
                runCatching { File(it).canonicalPath }.getOrNull()
            }.toSet()

            stagingDir.listFiles()?.forEach { file ->
                val isOrphan = file.name.endsWith(".part") || file.name.endsWith(".tmp") || file.name.endsWith(".flag")
                val isActive = runCatching { file.canonicalPath }.getOrNull() in canonicalActive
                if (isOrphan && !isActive && file.delete()) {
                    removed++
                }
            }

            val vaultTmp = File(context.cacheDir, "vault_tmp")
            if (vaultTmp.exists()) {
                vaultTmp.listFiles()?.forEach { if (it.delete()) removed++ }
            }
            if (removed > 0) {
                LogSanitizer.record("I", "Storage", "Cleaned $removed orphaned temp file(s).")
            }
            removed
        }

    suspend fun clearAllTempFiles(activeTempPaths: Set<String> = emptySet()): Long =
        withContext(Dispatchers.IO) {
            var reclaimed = 0L
            val canonicalActive = activeTempPaths.mapNotNull {
                runCatching { File(it).canonicalPath }.getOrNull()
            }.toSet()

            listOf(stagingDir, File(context.cacheDir, "vault_tmp"), File(context.cacheDir, "logs"))
                .forEach { dir ->
                    dir.walkBottomUp().filter { it.isFile }.forEach { file ->
                        val canonical = runCatching { file.canonicalPath }.getOrNull()
                        if (canonical !in canonicalActive) {
                            val len = file.length()
                            if (file.delete()) reclaimed += len
                        }
                    }
                }
            LogSanitizer.record("I", "Storage", "Reclaimed $reclaimed bytes from temporary cache.")
            reclaimed
        }

    /**
     * Scoped Storage compliant export from app-private staging file into MediaStore.
     * Uses Movies/FluxFetch or Music/FluxFetch, falling back to Downloads/FluxFetch if
     * the container/MIME is rejected by the media collection.
     */
    suspend fun exportToMediaStore(
        sourceFile: File,
        displayName: String,
        mimeType: String,
        category: MediaCategory,
        ext: String
    ): Result<ExportedMediaInfo> = withContext(Dispatchers.IO) {
        runCatching {
            require(sourceFile.exists() && sourceFile.isFile) { "Staging file not found." }
            val safeName = sanitizeFileName(displayName, ext)
            val resolvedMime = mimeType.ifBlank {
                when (category) {
                    MediaCategory.AUDIO -> "audio/mp4"
                    MediaCategory.IMAGE -> "image/jpeg"
                    MediaCategory.VIDEO -> "video/mp4"
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver: ContentResolver = context.contentResolver
                val primaryTarget = when (category) {
                    MediaCategory.VIDEO ->
                        MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to
                            "${Environment.DIRECTORY_MOVIES}/FluxFetch"
                    MediaCategory.AUDIO ->
                        MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to
                            "${Environment.DIRECTORY_MUSIC}/FluxFetch"
                    MediaCategory.IMAGE ->
                        MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to
                            "${Environment.DIRECTORY_PICTURES}/FluxFetch"
                }
                val fallbackTarget =
                    MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to
                        "${Environment.DIRECTORY_DOWNLOADS}/FluxFetch"

                val result = insertAndCopy(resolver, primaryTarget.first, primaryTarget.second, sourceFile, safeName, resolvedMime)
                    ?: insertAndCopy(resolver, fallbackTarget.first, fallbackTarget.second, sourceFile, safeName, resolvedMime)
                    ?: error("MediaStore could not allocate destination URI.")

                sourceFile.delete()
                result
            } else {
                val dest = File(legacyExportDir, "${System.currentTimeMillis()}_$safeName")
                sourceFile.copyTo(dest, overwrite = true)
                sourceFile.delete()
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    dest
                )
                ExportedMediaInfo(
                    uriString = uri.toString(),
                    relativePath = "FluxFetch/${dest.name}"
                )
            }
        }
    }

    private fun insertAndCopy(
        resolver: ContentResolver,
        collection: Uri,
        relativeFolder: String,
        sourceFile: File,
        safeName: String,
        mimeType: String
    ): ExportedMediaInfo? {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativeFolder)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }

        val uri = runCatching { resolver.insert(collection, values) }.getOrNull() ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(sourceFile).use { input ->
                    input.copyTo(out, bufferSize = 64 * 1024)
                }
            } ?: error("MediaStore output stream unavailable.")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val completeValues = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                resolver.update(uri, completeValues, null, null)
            }
            ExportedMediaInfo(uriString = uri.toString(), relativePath = "$relativeFolder/$safeName")
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }

    suspend fun deleteExportedMedia(uriString: String?): Boolean = withContext(Dispatchers.IO) {
        if (uriString.isNullOrBlank()) return@withContext false
        runCatching {
            val uri = Uri.parse(uriString)
            if (uri.scheme == "content") {
                if (uri.authority == "${context.packageName}.fileprovider") {
                    val fileName = uri.lastPathSegment ?: return@runCatching false
                    val candidate = File(legacyExportDir, fileName).canonicalFile
                    if (candidate.path.startsWith(legacyExportDir.canonicalPath + File.separator)) {
                        candidate.delete()
                    } else {
                        false
                    }
                } else {
                    context.contentResolver.delete(uri, null, null) > 0
                }
            } else {
                false
            }
        }.getOrDefault(false)
    }

    companion object {
        private const val MIN_UNKNOWN_SIZE_BYTES = 64L * 1024L * 1024L
    }
}
