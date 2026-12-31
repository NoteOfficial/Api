package com.example.data.repository

import android.content.Context
import android.content.Intent
import android.os.Build
import com.example.data.db.DownloadDao
import com.example.data.db.DownloadTaskEntity
import com.example.data.engine.DeviceGuardMonitor
import com.example.data.engine.ExtractionEngine
import com.example.data.engine.FluxEngineException
import com.example.data.engine.HybridExtractionEngine
import com.example.data.model.AppSettings
import com.example.data.model.BatchEnqueueResult
import com.example.data.model.CompatibilityStatus
import com.example.data.model.DeviceGuardStatus
import com.example.data.model.DownloadStatus
import com.example.data.model.FluxErrorCode
import com.example.data.model.MediaFormatOption
import com.example.data.model.MediaGalleryItem
import com.example.data.model.MediaInspectionResult
import com.example.data.model.StoragePreflightResult
import com.example.data.preferences.SettingsRepository
import com.example.data.security.CookieVault
import com.example.data.security.LogSanitizer
import com.example.data.storage.MediaMuxerProcessor
import com.example.data.storage.StoragePreflight
import com.example.service.DownloadForegroundService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.ConcurrentHashMap

sealed class EnqueueOutcome {
    data class Enqueued(val taskId: Long) : EnqueueOutcome()
    data class Duplicate(val existingTask: DownloadTaskEntity) : EnqueueOutcome()
    data class InsufficientStorage(val preflight: StoragePreflightResult) : EnqueueOutcome()
}

data class ActiveServiceSnapshot(
    val activeCount: Int = 0,
    val title: String = "",
    val progress: Float = 0f,
    val speedBytesPerSec: Double = 0.0,
    val etaSeconds: Int = -1
)

class DownloadRepository(
    private val context: Context,
    private val dao: DownloadDao,
    val settingsRepository: SettingsRepository,
    val storagePreflight: StoragePreflight,
    val cookieVault: CookieVault,
    val engine: ExtractionEngine,
    private val guardMonitor: DeviceGuardMonitor,
    private val mediaMuxerProcessor: MediaMuxerProcessor
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val schedulerMutex = Mutex()
    private val activeJobs = ConcurrentHashMap<Long, Job>()
    private val cancelFlags = ConcurrentHashMap<Long, File>()

    val queueFlow: Flow<List<DownloadTaskEntity>> = dao.observeQueue()
    val libraryFlow: Flow<List<DownloadTaskEntity>> = dao.observeLibrary()
    val settingsFlow: Flow<AppSettings> = settingsRepository.settingsFlow

    private val _guardStatus = MutableStateFlow(DeviceGuardStatus())
    val guardStatus: StateFlow<DeviceGuardStatus> = _guardStatus.asStateFlow()

    private val _serviceSnapshot = MutableStateFlow(ActiveServiceSnapshot())
    val serviceSnapshot: StateFlow<ActiveServiceSnapshot> = _serviceSnapshot.asStateFlow()

    private val _compatibilityStatus = MutableStateFlow(
        CompatibilityStatus(
            bundledEngine = engine.engineName,
            ytDlpVersion = if (engine.isChaquopyAvailable) "loading..." else "not-bundled",
            summary = if (engine.isChaquopyAvailable) {
                "Initializing Chaquopy + yt-dlp..."
            } else {
                "Direct HTTP + MediaStore ready. Bundle Chaquopy + yt-dlp for site extractors."
            }
        )
    )
    val compatibilityStatus: StateFlow<CompatibilityStatus> = _compatibilityStatus.asStateFlow()

    private val _tempUsageBytes = MutableStateFlow(0L)
    val tempUsageBytes: StateFlow<Long> = _tempUsageBytes.asStateFlow()

    suspend fun performStartupRecovery() {
        val recoveredCount = dao.recoverInterruptedTasks(System.currentTimeMillis())
        if (recoveredCount > 0) {
            LogSanitizer.record("W", "Recovery", "Marked $recoveredCount interrupted task(s) as PAUSED on startup.")
        }
        val activePaths = dao.observeQueue().first()
            .filter { it.statusEnum == DownloadStatus.PAUSED || it.statusEnum == DownloadStatus.QUEUED }
            .mapNotNull { it.tempFilePath }
            .toSet()
        storagePreflight.cleanupOrphanedParts(activePaths)
        refreshSystemStatus()
    }

    suspend fun refreshSystemStatus() {
        val settings = settingsFlow.first()
        val freeBytes = storagePreflight.availableBytes()
        _guardStatus.value = guardMonitor.evaluate(settings, freeBytes)
        _tempUsageBytes.value = storagePreflight.getTempUsageBytes()
    }

    suspend fun inspectLink(rawUrl: String): Result<MediaInspectionResult> {
        val settings = settingsFlow.first()
        var tempCookie: File? = null
        return try {
            if (settings.cookieVaultEnabled && cookieVault.hasStoredCookies()) {
                tempCookie = cookieVault.materializeTempCookieFile()
            }
            engine.inspect(rawUrl, tempCookie)
        } finally {
            tempCookie?.delete()
        }
    }

    suspend fun enqueueDownload(
        inspection: MediaInspectionResult,
        format: MediaFormatOption
    ): EnqueueOutcome {
        val canonicalUrl = HybridExtractionEngine.normalizeUrlForDedupe(inspection.normalizedUrl)
        val existing = dao.findActiveDuplicate(canonicalUrl, format.formatId)
        if (existing != null) {
            LogSanitizer.record("I", "Queue", "Duplicate prevented for ${inspection.title} (${format.label}).")
            return EnqueueOutcome.Duplicate(existing)
        }

        val preflight = storagePreflight.checkPreflight(format.estimatedBytes)
        if (!preflight.hasEnoughSpace) {
            LogSanitizer.record("W", "Storage", "Preflight blocked: free=${preflight.freeBytes}, required=${preflight.requiredBytes}")
            return EnqueueOutcome.InsufficientStorage(preflight)
        }

        val partFile = File(
            storagePreflight.stagingDir,
            "flux_${System.currentTimeMillis()}_${format.formatId.replace(Regex("[^a-zA-Z0-9_]"), "_")}.part"
        )
        val now = System.currentTimeMillis()
        val taskId = dao.insert(
            DownloadTaskEntity(
                normalizedUrl = canonicalUrl,
                formatId = format.formatId,
                formatLabel = format.label,
                ext = format.ext,
                mimeType = inspection.mimeType,
                category = format.category.name,
                title = inspection.title,
                sourceName = inspection.sourceName,
                uploader = inspection.uploader,
                thumbnailUrl = inspection.thumbnailUrl,
                requiresMerge = format.requiresMerge,
                status = DownloadStatus.QUEUED.name,
                totalBytes = format.estimatedBytes,
                tempFilePath = partFile.absolutePath,
                createdAtMs = now,
                updatedAtMs = now
            )
        )
        LogSanitizer.record("I", "Queue", "Enqueued task #$taskId (${format.label})")
        scheduleNext()
        return EnqueueOutcome.Enqueued(taskId)
    }

    suspend fun enqueueGalleryBatch(
        inspection: MediaInspectionResult,
        selectedItems: List<MediaGalleryItem>
    ): BatchEnqueueResult {
        var enqueued = 0
        var duplicates = 0
        var storageBlocked = 0

        selectedItems.forEachIndexed { idx, item ->
            val canonicalUrl = HybridExtractionEngine.normalizeUrlForDedupe(item.url)
            val cleanItemId = if (item.id.startsWith("img_")) item.id else "img_${item.id}"
            val formatKey = if (item.isVideo) "direct_url::${item.url}" else cleanItemId
            val existing = dao.findActiveDuplicate(canonicalUrl, formatKey)
            if (existing != null) {
                duplicates++
                return@forEachIndexed
            }

            val preflight = storagePreflight.checkPreflight(item.estimatedBytes)
            if (!preflight.hasEnoughSpace) {
                storageBlocked++
                return@forEachIndexed
            }

            val safeExt = item.ext.lowercase().ifBlank { if (item.isVideo) "mp4" else "jpg" }
            val mime = when {
                item.isVideo -> "video/mp4"
                safeExt == "png" -> "image/png"
                safeExt == "webp" -> "image/webp"
                safeExt == "gif" -> "image/gif"
                safeExt == "avif" -> "image/avif"
                else -> "image/jpeg"
            }
            val displayTitle = if (selectedItems.size == 1 && !item.isThumbnail) {
                inspection.title
            } else {
                "${inspection.title}_${item.label.replace(Regex("[^a-zA-Z0-9]+"), "_").trim('_').ifBlank { (idx + 1).toString() }}"
            }

            val partFile = File(
                storagePreflight.stagingDir,
                "flux_img_${System.currentTimeMillis()}_${idx}_${item.id.replace(Regex("[^a-zA-Z0-9_]"), "_")}.part"
            )
            val now = System.currentTimeMillis()
            dao.insert(
                DownloadTaskEntity(
                    normalizedUrl = canonicalUrl,
                    formatId = formatKey,
                    formatLabel = "${item.label} • ${item.resolutionLabel}",
                    ext = safeExt,
                    mimeType = mime,
                    category = item.category.name,
                    title = displayTitle,
                    sourceName = inspection.sourceName,
                    uploader = inspection.uploader,
                    thumbnailUrl = item.previewUrl,
                    requiresMerge = false,
                    status = DownloadStatus.QUEUED.name,
                    totalBytes = item.estimatedBytes,
                    tempFilePath = partFile.absolutePath,
                    createdAtMs = now,
                    updatedAtMs = now
                )
            )
            enqueued++
        }

        if (enqueued > 0) {
            LogSanitizer.record("I", "Batch", "Queued $enqueued photo/media item(s) from ${inspection.sourceName}.")
            scheduleNext()
        }
        return BatchEnqueueResult(enqueued, duplicates, storageBlocked)
    }

    suspend fun pauseTask(id: Long) {
        signalCancelFlag(id)
        activeJobs.remove(id)?.cancel()
        val current = dao.getById(id) ?: return
        if (current.statusEnum.isTerminal) return
        dao.updateFailure(
            id = id,
            status = DownloadStatus.PAUSED.name,
            errorCode = null,
            errorMessage = null,
            nowMs = System.currentTimeMillis()
        )
        updateServiceSnapshot()
        scheduleNext()
    }

    suspend fun resumeTask(id: Long) {
        clearCancelFlag(id)
        val current = dao.getById(id) ?: return
        if (current.statusEnum == DownloadStatus.COMPLETED) return
        dao.updateFailure(
            id = id,
            status = DownloadStatus.QUEUED.name,
            errorCode = null,
            errorMessage = null,
            nowMs = System.currentTimeMillis()
        )
        scheduleNext()
    }

    suspend fun cancelTask(id: Long) {
        signalCancelFlag(id)
        activeJobs.remove(id)?.cancel()
        val current = dao.getById(id) ?: return
        current.tempFilePath?.let { path -> runCatching { File(path).delete() } }
        clearCancelFlag(id)
        dao.updateFailure(
            id = id,
            status = DownloadStatus.CANCELLED.name,
            errorCode = FluxErrorCode.CANCELLED.name,
            errorMessage = FluxErrorCode.CANCELLED.guidance,
            nowMs = System.currentTimeMillis()
        )
        refreshSystemStatus()
        updateServiceSnapshot()
        scheduleNext()
    }

    suspend fun deleteTaskAndMedia(task: DownloadTaskEntity) {
        signalCancelFlag(task.id)
        activeJobs.remove(task.id)?.cancel()
        clearCancelFlag(task.id)
        task.tempFilePath?.let { runCatching { File(it).delete() } }
        if (task.statusEnum == DownloadStatus.COMPLETED) {
            storagePreflight.deleteExportedMedia(task.exportedUri)
        }
        dao.deleteById(task.id)
        refreshSystemStatus()
    }

    suspend fun pauseAllActive() {
        val ids = activeJobs.keys().toList()
        ids.forEach { pauseTask(it) }
    }

    suspend fun resumeAllPaused() {
        val queue = dao.observeQueue().first()
        queue.filter { it.statusEnum == DownloadStatus.PAUSED || it.statusEnum == DownloadStatus.FAILED }
            .forEach { resumeTask(it.id) }
    }

    suspend fun retryAllFailed() {
        val queue = dao.observeQueue().first()
        queue.filter { it.statusEnum == DownloadStatus.FAILED }
            .forEach { resumeTask(it.id) }
    }

    suspend fun cancelAllActive() {
        val ids = activeJobs.keys().toList()
        ids.forEach { cancelTask(it) }
    }

    suspend fun cleanupTemp(): Long {
        val activePaths = dao.observeQueue().first()
            .filter { !it.statusEnum.isTerminal }
            .mapNotNull { it.tempFilePath }
            .toSet()
        val reclaimed = storagePreflight.clearAllTempFiles(activePaths)
        refreshSystemStatus()
        return reclaimed
    }

    suspend fun runCompatibilityCheck(manifestUrl: String): CompatibilityStatus {
        val status = engine.checkCompatibility(manifestUrl)
        _compatibilityStatus.value = status
        return status
    }

    suspend fun refreshEngineStatus() {
        val settings = settingsFlow.first()
        _compatibilityStatus.value = engine.checkCompatibility(settings.manifestUrl)
    }

    fun scheduleNext() {
        scope.launch {
            schedulerMutex.withLock {
                val settings = settingsFlow.first()
                val guard = guardMonitor.evaluate(settings, storagePreflight.availableBytes())
                _guardStatus.value = guard

                if (guard.effectiveMaxConcurrency <= 0) {
                    updateServiceSnapshot()
                    return@withLock
                }

                val slots = guard.effectiveMaxConcurrency - activeJobs.size
                if (slots <= 0) return@withLock

                val queued = dao.getNextQueued(slots)
                queued.forEach { task ->
                    if (!activeJobs.containsKey(task.id)) {
                        val job = scope.launch { executeTask(task.id) }
                        activeJobs[task.id] = job
                    }
                }
                updateServiceSnapshot()
            }
        }
    }

    private suspend fun executeTask(taskId: Long) {
        var tempCookie: File? = null
        val cancelFlag = File(storagePreflight.stagingDir, "cancel_${taskId}.flag")
        cancelFlags[taskId] = cancelFlag
        runCatching { if (cancelFlag.exists()) cancelFlag.delete() }

        try {
            val task = dao.getById(taskId) ?: return
            val settings = settingsFlow.first()

            dao.updateProgress(
                id = taskId,
                status = DownloadStatus.INSPECTING.name,
                progress = task.progress,
                downloadedBytes = task.downloadedBytes,
                totalBytes = task.totalBytes,
                speed = 0.0,
                eta = -1,
                nowMs = System.currentTimeMillis()
            )
            updateServiceSnapshot(overrideTitle = task.title)

            val preflight = storagePreflight.checkPreflight(task.totalBytes)
            if (!preflight.hasEnoughSpace) {
                throw FluxEngineException(FluxErrorCode.STORAGE_FULL, FluxErrorCode.STORAGE_FULL.guidance)
            }

            if (settings.cookieVaultEnabled && cookieVault.hasStoredCookies()) {
                tempCookie = cookieVault.materializeTempCookieFile()
            }

            val partFile = task.tempFilePath?.let { File(it) }
                ?: File(storagePreflight.stagingDir, "flux_${task.id}.part")

            val downloadResult = engine.download(
                url = task.normalizedUrl,
                formatId = task.formatId,
                preferredExt = task.ext,
                preferredTitle = task.title,
                outDir = storagePreflight.stagingDir,
                tempPartFile = partFile,
                speedCapKbps = settings.speedCapKbps,
                cookieFile = tempCookie,
                cancelFlagFile = cancelFlag,
                requiresMerge = task.requiresMerge
            ) { progress ->
                dao.updateProgress(
                    id = taskId,
                    status = progress.status.name,
                    progress = progress.progress,
                    downloadedBytes = progress.downloadedBytes,
                    totalBytes = progress.totalBytes,
                    speed = progress.speedBytesPerSec,
                    eta = progress.etaSeconds,
                    nowMs = System.currentTimeMillis()
                )
                updateServiceSnapshot(
                    overrideTitle = task.title,
                    overrideProgress = progress.progress,
                    overrideSpeed = progress.speedBytesPerSec,
                    overrideEta = progress.etaSeconds
                )
            }.getOrThrow()

            // Real on-device merge via MediaMuxer when extractor returned separate video + audio streams
            val fileReadyForExport: File = when {
                downloadResult.separateVideoFile != null && downloadResult.separateAudioFile != null -> {
                    dao.updateProgress(
                        id = taskId,
                        status = DownloadStatus.MERGING.name,
                        progress = 0.96f,
                        downloadedBytes = downloadResult.separateVideoFile.length() + downloadResult.separateAudioFile.length(),
                        totalBytes = downloadResult.separateVideoFile.length() + downloadResult.separateAudioFile.length(),
                        speed = 0.0,
                        eta = -1,
                        nowMs = System.currentTimeMillis()
                    )
                    updateServiceSnapshot(overrideTitle = "Merging ${task.title}", overrideProgress = 0.96f, overrideSpeed = 0.0, overrideEta = -1)
                    val mergedOut = File(storagePreflight.stagingDir, "merged_${taskId}.mp4")
                    val muxed = mediaMuxerProcessor.muxVideoAndAudio(
                        videoFile = downloadResult.separateVideoFile,
                        audioFile = downloadResult.separateAudioFile,
                        outputFile = mergedOut
                    ).getOrThrow()
                    downloadResult.separateVideoFile.delete()
                    downloadResult.separateAudioFile.delete()
                    muxed
                }
                downloadResult.file != null -> downloadResult.file
                else -> throw FluxEngineException(
                    FluxErrorCode.FORMAT_UNAVAILABLE,
                    "No playable output file was produced."
                )
            }

            dao.updateProgress(
                id = taskId,
                status = DownloadStatus.EXPORTING.name,
                progress = 0.99f,
                downloadedBytes = fileReadyForExport.length(),
                totalBytes = fileReadyForExport.length(),
                speed = 0.0,
                eta = -1,
                nowMs = System.currentTimeMillis()
            )
            updateServiceSnapshot(overrideTitle = "Exporting ${task.title}", overrideProgress = 0.99f, overrideSpeed = 0.0, overrideEta = -1)

            val export = storagePreflight.exportToMediaStore(
                sourceFile = fileReadyForExport,
                displayName = downloadResult.title,
                mimeType = downloadResult.mimeType,
                category = task.categoryEnum,
                ext = downloadResult.ext
            ).getOrThrow()

            dao.markCompleted(
                id = taskId,
                status = DownloadStatus.COMPLETED.name,
                exportedUri = export.uriString,
                relativePath = export.relativePath,
                nowMs = System.currentTimeMillis()
            )
            LogSanitizer.record("I", "Export", "Completed #${taskId} -> ${export.relativePath}")
        } catch (_: CancellationException) {
            // Handled explicitly by pause/cancel callers
        } catch (fe: FluxEngineException) {
            LogSanitizer.record("E", fe.code.name, "${fe.message} ${fe.sanitizedDetail}")
            dao.updateFailure(
                id = taskId,
                status = DownloadStatus.FAILED.name,
                errorCode = fe.code.name,
                errorMessage = fe.message,
                nowMs = System.currentTimeMillis()
            )
        } catch (e: Exception) {
            val rawMsg = e.message ?: "Unexpected failure"
            val detail = LogSanitizer.mask(rawMsg)
            LogSanitizer.record("E", "Task", "Task #$taskId failed: $detail")
            val low = rawMsg.lowercase()
            val mappedCode = when {
                low.contains("codec") || low.contains("mux") || low.contains("track") -> FluxErrorCode.FORMAT_UNAVAILABLE
                low.contains("no space") || low.contains("enospc") -> FluxErrorCode.STORAGE_FULL
                low.contains("401") || low.contains("403") -> FluxErrorCode.AUTH_REQUIRED
                low.contains("400") || low.contains("404") || low.contains("410") -> FluxErrorCode.FORMAT_UNAVAILABLE
                else -> FluxErrorCode.NETWORK_DROP
            }
            val friendlyMsg = when (mappedCode) {
                FluxErrorCode.FORMAT_UNAVAILABLE -> "Stream format incompatible or expired ($detail). Re-inspect and pick a Ready MP4 option."
                FluxErrorCode.STORAGE_FULL -> FluxErrorCode.STORAGE_FULL.guidance
                FluxErrorCode.AUTH_REQUIRED -> FluxErrorCode.AUTH_REQUIRED.guidance
                else -> "Transfer failed ($detail). Check connection and retry."
            }
            dao.updateFailure(
                id = taskId,
                status = DownloadStatus.FAILED.name,
                errorCode = mappedCode.name,
                errorMessage = friendlyMsg,
                nowMs = System.currentTimeMillis()
            )
        } finally {
            tempCookie?.delete()
            clearCancelFlag(taskId)
            activeJobs.remove(taskId)
            refreshSystemStatus()
            updateServiceSnapshot()
            scheduleNext()
        }
    }

    private fun signalCancelFlag(taskId: Long) {
        cancelFlags[taskId]?.let { flag ->
            runCatching { flag.parentFile?.mkdirs(); flag.createNewFile() }
        }
    }

    private fun clearCancelFlag(taskId: Long) {
        cancelFlags.remove(taskId)?.let { flag ->
            runCatching { if (flag.exists()) flag.delete() }
        }
    }

    private suspend fun updateServiceSnapshot(
        overrideTitle: String? = null,
        overrideProgress: Float? = null,
        overrideSpeed: Double? = null,
        overrideEta: Int? = null
    ) {
        val activeCount = activeJobs.size
        val snapshot = if (activeCount == 0) {
            ActiveServiceSnapshot()
        } else {
            ActiveServiceSnapshot(
                activeCount = activeCount,
                title = overrideTitle ?: _serviceSnapshot.value.title.ifBlank { "Downloading media" },
                progress = overrideProgress ?: _serviceSnapshot.value.progress,
                speedBytesPerSec = overrideSpeed ?: _serviceSnapshot.value.speedBytesPerSec,
                etaSeconds = overrideEta ?: _serviceSnapshot.value.etaSeconds
            )
        }
        _serviceSnapshot.value = snapshot
        syncForegroundService(snapshot)
    }

    private fun syncForegroundService(snapshot: ActiveServiceSnapshot) {
        val intent = Intent(context, DownloadForegroundService::class.java)
        if (snapshot.activeCount > 0) {
            intent.action = DownloadForegroundService.ACTION_UPDATE
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        } else {
            runCatching { context.stopService(intent) }
        }
    }
}
