package com.example.ui

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.FluxFetchApp
import com.example.data.db.DownloadTaskEntity
import com.example.data.engine.FluxEngineException
import com.example.data.model.AppSettings
import com.example.data.model.CompatibilityStatus
import com.example.data.model.DeviceGuardStatus
import com.example.data.model.DiagnosticLogEntry
import com.example.data.model.FluxErrorCode
import com.example.data.model.LibraryFilter
import com.example.data.model.MediaFormatOption
import com.example.data.model.MediaInspectionResult
import com.example.data.model.StoragePreflightResult
import com.example.data.model.formatBytes
import com.example.data.repository.EnqueueOutcome
import com.example.data.security.CookiePlatform
import com.example.data.security.LogSanitizer
import com.example.data.security.NormalizedCookie
import com.example.data.security.VaultHealthReport
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

import com.example.data.model.DefaultQualityPreference
import com.example.data.model.MediaGalleryItem

enum class FluxTab(val label: String) {
    HOME("Home"),
    QUEUE("Queue"),
    LIBRARY("Library"),
    VAULT("Vault")
}

sealed class InspectionUiState {
    data object Idle : InspectionUiState()
    data object Loading : InspectionUiState()
    data class Success(
        val result: MediaInspectionResult,
        val selectedFormat: MediaFormatOption?,
        val preflight: StoragePreflightResult,
        val selectedGalleryIds: Set<String> = emptySet()
    ) : InspectionUiState()
    data class Error(val code: FluxErrorCode, val message: String) : InspectionUiState()
}

class FluxFetchViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as FluxFetchApp
    private val container = app.container
    private val repository = container.downloadRepository

    private val _selectedTab = MutableStateFlow(FluxTab.HOME)
    val selectedTab: StateFlow<FluxTab> = _selectedTab.asStateFlow()

    private val _urlInput = MutableStateFlow("")
    val urlInput: StateFlow<String> = _urlInput.asStateFlow()

    private val _inspectionState = MutableStateFlow<InspectionUiState>(InspectionUiState.Idle)
    val inspectionState: StateFlow<InspectionUiState> = _inspectionState.asStateFlow()

    private val _libraryFilter = MutableStateFlow(LibraryFilter.ALL)
    val libraryFilter: StateFlow<LibraryFilter> = _libraryFilter.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private val _vaultSummary = MutableStateFlow("Empty")
    val vaultSummary: StateFlow<String> = _vaultSummary.asStateFlow()

    private val _vaultHealth = MutableStateFlow(VaultHealthReport())
    val vaultHealth: StateFlow<VaultHealthReport> = _vaultHealth.asStateFlow()

    private val _isCheckingManifest = MutableStateFlow(false)
    val isCheckingManifest: StateFlow<Boolean> = _isCheckingManifest.asStateFlow()

    val settings: StateFlow<AppSettings> = repository.settingsFlow.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), AppSettings()
    )

    val queueTasks: StateFlow<List<DownloadTaskEntity>> = repository.queueFlow.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList()
    )

    val libraryTasks: StateFlow<List<DownloadTaskEntity>> = repository.libraryFlow.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList()
    )

    val guardStatus: StateFlow<DeviceGuardStatus> = repository.guardStatus
    val compatibilityStatus: StateFlow<CompatibilityStatus> = repository.compatibilityStatus
    val tempUsageBytes: StateFlow<Long> = repository.tempUsageBytes
    val diagnosticLogs: StateFlow<List<DiagnosticLogEntry>> = LogSanitizer.entries

    val isChaquopyBundled: Boolean get() = repository.engine.isChaquopyAvailable
    val engineName: String get() = repository.engine.engineName
    val ytDlpVersion: String get() = repository.engine.ytDlpVersion

    init {
        viewModelScope.launch {
            val health = repository.cookieVault.getVaultHealth()
            _vaultHealth.value = health
            _vaultSummary.value = health.summary
            repository.refreshSystemStatus()
        }
    }

    fun selectTab(tab: FluxTab) {
        _selectedTab.value = tab
        if (tab == FluxTab.QUEUE || tab == FluxTab.VAULT) {
            viewModelScope.launch { repository.refreshSystemStatus() }
        }
    }

    fun updateUrlInput(value: String) {
        _urlInput.value = value
        if (value.isBlank() && _inspectionState.value !is InspectionUiState.Idle) {
            _inspectionState.value = InspectionUiState.Idle
        }
    }

    fun handleIncomingShareUrl(rawText: String?) {
        val url = extractFirstUrl(rawText) ?: return
        _urlInput.value = url
        _selectedTab.value = FluxTab.HOME
        inspectCurrentUrl()
    }

    fun inspectCurrentUrl() {
        val raw = _urlInput.value.trim()
        if (raw.isEmpty()) {
            _inspectionState.value = InspectionUiState.Error(
                FluxErrorCode.INVALID_URL,
                "Paste a public media link to inspect formats."
            )
            return
        }
        viewModelScope.launch {
            _inspectionState.value = InspectionUiState.Loading
            val res = repository.inspectLink(raw)
            res.onSuccess { info ->
                val defaultFmt = pickPreferredFormat(info.formats, settings.value.defaultQuality)
                val defaultGallery = if (info.formats.isEmpty()) {
                    info.galleryItems.map { it.id }.toSet()
                } else {
                    emptySet()
                }
                if (defaultFmt == null && info.galleryItems.isEmpty()) {
                    _inspectionState.value = InspectionUiState.Error(
                        FluxErrorCode.FORMAT_UNAVAILABLE,
                        "No downloadable video, audio, or photo found at this link."
                    )
                } else {
                    val estBytes = defaultFmt?.estimatedBytes ?: info.galleryItems.sumOf { it.estimatedBytes }
                    val preflight = repository.storagePreflight.checkPreflight(estBytes)
                    _inspectionState.value = InspectionUiState.Success(
                        result = info,
                        selectedFormat = defaultFmt,
                        preflight = preflight,
                        selectedGalleryIds = defaultGallery
                    )
                }
            }.onFailure { err ->
                val mapped = err as? FluxEngineException
                val code = mapped?.code ?: FluxErrorCode.NETWORK_DROP
                val msg = mapped?.message ?: code.guidance
                LogSanitizer.record("E", code.name, msg)
                _inspectionState.value = InspectionUiState.Error(code, msg)
            }
        }
    }

    private fun pickPreferredFormat(formats: List<MediaFormatOption>, prefName: String): MediaFormatOption? {
        if (formats.isEmpty()) return null
        val pref = runCatching { DefaultQualityPreference.valueOf(prefName) }.getOrDefault(DefaultQualityPreference.BEST_READY)
        return when (pref) {
            DefaultQualityPreference.AUDIO_ONLY -> formats.firstOrNull { !it.hasVideo && it.hasAudio } ?: formats.first()
            DefaultQualityPreference.HD_1080 -> formats.firstOrNull { it.hasVideo && it.height in 900..1200 } ?: formats.first()
            DefaultQualityPreference.SD_720 -> formats.firstOrNull { it.hasVideo && it.height in 600..800 } ?: formats.first()
            DefaultQualityPreference.BEST_READY -> formats.firstOrNull { it.hasVideo && it.hasAudio } ?: formats.first()
        }
    }

    fun selectFormat(format: MediaFormatOption) {
        val current = _inspectionState.value as? InspectionUiState.Success ?: return
        val preflight = repository.storagePreflight.checkPreflight(format.estimatedBytes)
        _inspectionState.value = current.copy(selectedFormat = format, preflight = preflight)
    }

    fun toggleGalleryItem(id: String) {
        val current = _inspectionState.value as? InspectionUiState.Success ?: return
        val next = current.selectedGalleryIds.toMutableSet().apply {
            if (!add(id)) remove(id)
        }
        _inspectionState.value = current.copy(selectedGalleryIds = next)
    }

    fun selectAllGallery() {
        val current = _inspectionState.value as? InspectionUiState.Success ?: return
        _inspectionState.value = current.copy(
            selectedGalleryIds = current.result.galleryItems.map { it.id }.toSet()
        )
    }

    fun clearGallerySelection() {
        val current = _inspectionState.value as? InspectionUiState.Success ?: return
        _inspectionState.value = current.copy(selectedGalleryIds = emptySet())
    }

    fun downloadSelectedGallery() {
        val current = _inspectionState.value as? InspectionUiState.Success ?: return
        val picked = current.result.galleryItems.filter { it.id in current.selectedGalleryIds }
        if (picked.isEmpty()) {
            _snackbarMessage.value = "Select at least one photo first."
            return
        }
        enqueueGalleryList(current.result, picked)
    }

    fun downloadAllGallery() {
        val current = _inspectionState.value as? InspectionUiState.Success ?: return
        if (current.result.galleryItems.isEmpty()) return
        enqueueGalleryList(current.result, current.result.galleryItems)
    }

    fun downloadSingleGalleryItem(item: MediaGalleryItem) {
        val current = _inspectionState.value as? InspectionUiState.Success ?: return
        enqueueGalleryList(current.result, listOf(item))
    }

    private fun enqueueGalleryList(info: MediaInspectionResult, items: List<MediaGalleryItem>) {
        viewModelScope.launch {
            val outcome = repository.enqueueGalleryBatch(info, items)
            val msg = buildString {
                if (outcome.enqueuedCount > 0) append("Queued ${outcome.enqueuedCount} item(s). ")
                if (outcome.duplicateCount > 0) append("${outcome.duplicateCount} duplicate(s) skipped. ")
                if (outcome.storageBlockedCount > 0) append("${outcome.storageBlockedCount} blocked (low storage).")
            }.trim().ifBlank { "Nothing queued." }
            _snackbarMessage.value = msg
            if (outcome.enqueuedCount > 0) {
                _selectedTab.value = FluxTab.QUEUE
            }
        }
    }

    fun batchInspectAndQueue(rawMultiLinks: String) {
        val links = urlRegex.findAll(rawMultiLinks).map { it.value }.distinct().take(15).toList()
        if (links.isEmpty()) {
            _snackbarMessage.value = "Paste one or more valid http/https links (one per line)."
            return
        }
        viewModelScope.launch {
            _snackbarMessage.value = "Inspecting ${links.size} link(s)..."
            var queuedTotal = 0
            var failedTotal = 0
            links.forEach { link ->
                repository.inspectLink(link).onSuccess { info ->
                    val prefFmt = pickPreferredFormat(info.formats, settings.value.defaultQuality)
                    if (prefFmt != null) {
                        if (repository.enqueueDownload(info, prefFmt) is EnqueueOutcome.Enqueued) queuedTotal++
                    } else if (info.galleryItems.isNotEmpty()) {
                        queuedTotal += repository.enqueueGalleryBatch(info, info.galleryItems).enqueuedCount
                    } else {
                        failedTotal++
                    }
                }.onFailure { failedTotal++ }
            }
            _snackbarMessage.value = "Batch done: $queuedTotal queued, $failedTotal failed."
            if (queuedTotal > 0) _selectedTab.value = FluxTab.QUEUE
        }
    }

    fun enqueueSelected() {
        val current = _inspectionState.value as? InspectionUiState.Success ?: return
        val fmt = current.selectedFormat ?: run {
            downloadSelectedGallery()
            return
        }
        viewModelScope.launch {
            when (val outcome = repository.enqueueDownload(current.result, fmt)) {
                is EnqueueOutcome.Enqueued -> {
                    _snackbarMessage.value = "Added to download queue."
                    _selectedTab.value = FluxTab.QUEUE
                }
                is EnqueueOutcome.Duplicate -> {
                    _snackbarMessage.value = "Already in queue or library (${outcome.existingTask.statusEnum.label})."
                }
                is EnqueueOutcome.InsufficientStorage -> {
                    _snackbarMessage.value =
                        "Need ${formatBytes(outcome.preflight.requiredBytes)} free (1.5x buffer)."
                }
            }
        }
    }

    fun setLibraryFilter(filter: LibraryFilter) {
        _libraryFilter.value = filter
    }

    fun pauseTask(id: Long) = viewModelScope.launch { repository.pauseTask(id) }
    fun resumeTask(id: Long) = viewModelScope.launch { repository.resumeTask(id) }
    fun cancelTask(id: Long) = viewModelScope.launch { repository.cancelTask(id) }
    fun pauseAll() = viewModelScope.launch { repository.pauseAllActive() }
    fun resumeAll() = viewModelScope.launch { repository.resumeAllPaused() }
    fun retryAllFailed() = viewModelScope.launch { repository.retryAllFailed() }

    fun deleteTask(task: DownloadTaskEntity) = viewModelScope.launch {
        repository.deleteTaskAndMedia(task)
        _snackbarMessage.value = "Removed from FluxFetch."
    }

    fun setSignatureRgbGlass(enabled: Boolean) = viewModelScope.launch {
        repository.settingsRepository.setSignatureRgbGlass(enabled)
    }

    fun setWifiOnly(enabled: Boolean) = viewModelScope.launch {
        repository.settingsRepository.setWifiOnly(enabled)
        repository.refreshSystemStatus()
        repository.scheduleNext()
    }

    fun setAutoClipboardCheck(enabled: Boolean) = viewModelScope.launch {
        repository.settingsRepository.setAutoClipboardCheck(enabled)
    }

    fun setMaxConcurrency(count: Int) = viewModelScope.launch {
        repository.settingsRepository.setMaxConcurrency(count)
        repository.refreshSystemStatus()
        repository.scheduleNext()
    }

    fun setSpeedCapKbps(kbps: Int) = viewModelScope.launch {
        repository.settingsRepository.setSpeedCapKbps(kbps)
    }

    fun setCookieVaultEnabled(enabled: Boolean) = viewModelScope.launch {
        repository.settingsRepository.setCookieVaultEnabled(enabled)
    }

    fun setManifestUrl(url: String) = viewModelScope.launch {
        repository.settingsRepository.setManifestUrl(url)
    }

    fun setDefaultQuality(pref: DefaultQualityPreference) = viewModelScope.launch {
        repository.settingsRepository.setDefaultQuality(pref.name)
    }

    fun setVaultProfileName(name: String) = viewModelScope.launch {
        repository.settingsRepository.setVaultProfileName(name)
        _snackbarMessage.value = "Vault profile updated."
    }

    fun saveCookies(
        rawCookies: String,
        defaultDomain: String? = null,
        mergeWithExisting: Boolean = false
    ) = viewModelScope.launch {
        repository.cookieVault.saveCookies(rawCookies, defaultDomain, mergeWithExisting).onSuccess { health ->
            _vaultHealth.value = health
            _vaultSummary.value = health.summary
            if (health.entryCount > 0) {
                repository.settingsRepository.setCookieVaultEnabled(true)
            }
            _snackbarMessage.value = if (health.entryCount > 0) {
                "Vault saved (${health.detectedFormat}: ${health.activeEntryCount} active)."
            } else {
                "Cookie Vault cleared."
            }
        }.onFailure { err ->
            _snackbarMessage.value = err.message ?: "Could not save cookies securely."
        }
    }

    fun mergeCapturedPlatformCookies(
        platform: CookiePlatform,
        entries: List<NormalizedCookie>
    ) = viewModelScope.launch {
        repository.cookieVault.mergePlatformCookies(platform, entries).onSuccess { health ->
            _vaultHealth.value = health
            _vaultSummary.value = health.summary
            repository.settingsRepository.setCookieVaultEnabled(true)
            _snackbarMessage.value = "${platform.displayName} session encrypted into ${settings.value.vaultProfileName} Vault."
        }.onFailure { err ->
            _snackbarMessage.value = err.message ?: "Could not save ${platform.displayName} session."
        }
    }

    fun verifyVaultHealth() = viewModelScope.launch {
        val health = repository.cookieVault.getVaultHealth()
        _vaultHealth.value = health
        _vaultSummary.value = health.summary
        val ready = health.platformStatuses.filter { it.cookieCount > 0 }.joinToString(", ") {
            "${it.platform.displayName} (${it.cookieCount}${if (it.expiredCount > 0) ", ${it.expiredCount} exp" else ""})"
        }
        _snackbarMessage.value = when {
            health.entryCount == 0 -> "Vault is empty. Use Sign In & Capture or Import File."
            health.expiredCount > 0 -> "Vault check: ${health.activeEntryCount} active, ${health.expiredCount} expired — refresh expired site."
            else -> "Vault OK: $ready"
        }
    }

    fun clearCookies() = viewModelScope.launch {
        repository.cookieVault.clear()
        repository.settingsRepository.setCookieVaultEnabled(false)
        _vaultHealth.value = VaultHealthReport()
        _vaultSummary.value = "Empty"
        _snackbarMessage.value = "Cookie Vault cleared."
    }

    fun cleanTempFiles() = viewModelScope.launch {
        val reclaimed = repository.cleanupTemp()
        _snackbarMessage.value = "Reclaimed ${formatBytes(reclaimed)} of temporary cache."
    }

    fun checkCompatibilityManifest() = viewModelScope.launch {
        _isCheckingManifest.value = true
        val status = repository.runCompatibilityCheck(settings.value.manifestUrl)
        _isCheckingManifest.value = false
        _snackbarMessage.value = status.summary
    }

    fun buildSanitizedLogShareIntent(): Intent {
        return LogSanitizer.createShareIntent(app, engineName, ytDlpVersion)
    }

    fun postMessage(message: String) {
        _snackbarMessage.value = message
    }

    fun consumeSnackbar() {
        _snackbarMessage.value = null
    }

    companion object {
        private val urlRegex = Regex("https?://[^\\s]+", RegexOption.IGNORE_CASE)
        fun extractFirstUrl(text: String?): String? = text?.let { urlRegex.find(it)?.value }
    }
}
