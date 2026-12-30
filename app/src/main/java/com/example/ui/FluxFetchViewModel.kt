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
import com.example.data.security.LogSanitizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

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
        val selectedFormat: MediaFormatOption,
        val preflight: StoragePreflightResult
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
            _vaultSummary.value = repository.cookieVault.getMaskedSummary()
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
                val defaultFmt = info.formats.firstOrNull()
                if (defaultFmt == null) {
                    _inspectionState.value = InspectionUiState.Error(
                        FluxErrorCode.FORMAT_UNAVAILABLE,
                        FluxErrorCode.FORMAT_UNAVAILABLE.guidance
                    )
                } else {
                    val preflight = repository.storagePreflight.checkPreflight(defaultFmt.estimatedBytes)
                    _inspectionState.value = InspectionUiState.Success(info, defaultFmt, preflight)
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

    fun selectFormat(format: MediaFormatOption) {
        val current = _inspectionState.value as? InspectionUiState.Success ?: return
        val preflight = repository.storagePreflight.checkPreflight(format.estimatedBytes)
        _inspectionState.value = current.copy(selectedFormat = format, preflight = preflight)
    }

    fun enqueueSelected() {
        val current = _inspectionState.value as? InspectionUiState.Success ?: return
        viewModelScope.launch {
            when (val outcome = repository.enqueueDownload(current.result, current.selectedFormat)) {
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

    fun saveCookies(rawCookies: String) = viewModelScope.launch {
        repository.cookieVault.saveCookies(rawCookies).onSuccess { summary ->
            _vaultSummary.value = summary
            _snackbarMessage.value = "Cookie Vault updated (encrypted via Android Keystore)."
        }.onFailure {
            _snackbarMessage.value = "Could not save cookies securely."
        }
    }

    fun clearCookies() = viewModelScope.launch {
        repository.cookieVault.clear()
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
