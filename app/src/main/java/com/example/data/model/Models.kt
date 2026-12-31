package com.example.data.model

enum class DownloadStatus(val label: String, val isTerminal: Boolean, val isActive: Boolean) {
    QUEUED("Queued", false, false),
    INSPECTING("Inspecting", false, true),
    DOWNLOADING("Downloading", false, true),
    MERGING("Merging", false, true),
    EXPORTING("Exporting", false, true),
    COMPLETED("Completed", true, false),
    PAUSED("Paused", false, false),
    FAILED("Failed", true, false),
    CANCELLED("Cancelled", true, false)
}

enum class FluxErrorCode(val title: String, val retryable: Boolean, val guidance: String) {
    DRM_PROTECTED(
        title = "DRM Protected",
        retryable = false,
        guidance = "Paid or DRM-protected streams cannot be downloaded."
    ),
    AUTH_REQUIRED(
        title = "Sign-In Required",
        retryable = false,
        guidance = "Only access media you own or have permission to save. Optional Cookie Vault is in Settings."
    ),
    GEO_BLOCKED(
        title = "Region Restricted",
        retryable = false,
        guidance = "This source is unavailable in your current region."
    ),
    RATE_LIMITED(
        title = "Rate Limited",
        retryable = true,
        guidance = "Too many requests were sent to the host. Wait briefly before retrying."
    ),
    NETWORK_DROP(
        title = "Connection Interrupted",
        retryable = true,
        guidance = "Network dropped or timed out. Resume or retry when connected."
    ),
    FORMAT_UNAVAILABLE(
        title = "Format Unavailable",
        retryable = false,
        guidance = "The chosen format is unavailable or requires a different container."
    ),
    STORAGE_FULL(
        title = "Insufficient Storage",
        retryable = false,
        guidance = "Free at least 1.5x the estimated file size before starting."
    ),
    ENGINE_OUTDATED(
        title = "Extractor Needed",
        retryable = false,
        guidance = "This page link needs the Chaquopy + yt-dlp CI build. Direct media URLs (.mp4, .m4a, .mp3, .webm) work immediately."
    ),
    INVALID_URL(
        title = "Invalid Link",
        retryable = false,
        guidance = "Enter a valid public http:// or https:// URL."
    ),
    CANCELLED(
        title = "Cancelled",
        retryable = false,
        guidance = "Download was cancelled."
    )
}

enum class MediaCategory {
    VIDEO,
    AUDIO,
    IMAGE
}

enum class LibraryFilter(val label: String) {
    ALL("All"),
    VIDEOS("Videos"),
    AUDIO("Audio"),
    PHOTOS("Photos"),
    SOURCE("Source")
}

enum class DefaultQualityPreference(val label: String) {
    BEST_READY("Best Ready"),
    HD_1080("1080p HD"),
    SD_720("720p"),
    AUDIO_ONLY("Audio Only")
}

data class MediaFormatOption(
    val formatId: String,
    val label: String,
    val ext: String,
    val height: Int = 0,
    val bitrateKbps: Int = 0,
    val estimatedBytes: Long = 0L,
    val hasVideo: Boolean = true,
    val hasAudio: Boolean = true,
    val requiresMerge: Boolean = false
) {
    val category: MediaCategory
        get() = if (hasVideo) MediaCategory.VIDEO else MediaCategory.AUDIO
}

data class MediaGalleryItem(
    val id: String,
    val url: String,
    val previewUrl: String = url,
    val label: String,
    val ext: String = "jpg",
    val width: Int = 0,
    val height: Int = 0,
    val estimatedBytes: Long = 0L,
    val isVideo: Boolean = false,
    val isThumbnail: Boolean = false,
    val referer: String = ""
) {
    val category: MediaCategory
        get() = if (isVideo) MediaCategory.VIDEO else MediaCategory.IMAGE

    val resolutionLabel: String
        get() = if (width > 0 && height > 0) "${width}×${height}" else ext.uppercase(java.util.Locale.US)
}

data class MediaInspectionResult(
    val normalizedUrl: String,
    val title: String,
    val uploader: String,
    val sourceName: String,
    val durationSec: Int,
    val thumbnailUrl: String,
    val mimeType: String,
    val engineLabel: String,
    val formats: List<MediaFormatOption>,
    val isDirectStream: Boolean,
    val mediaKind: String = "video",
    val galleryItems: List<MediaGalleryItem> = emptyList()
)

data class BatchEnqueueResult(
    val enqueuedCount: Int,
    val duplicateCount: Int,
    val storageBlockedCount: Int
)

data class AppSettings(
    val signatureRgbGlass: Boolean = false,
    val wifiOnly: Boolean = false,
    val autoClipboardCheck: Boolean = false,
    val maxConcurrency: Int = 2,
    val speedCapKbps: Int = 0,
    val cookieVaultEnabled: Boolean = false,
    val manifestUrl: String = "",
    val defaultQuality: String = DefaultQualityPreference.BEST_READY.name,
    val vaultProfileName: String = "Fu X Eren"
)

data class StoragePreflightResult(
    val freeBytes: Long,
    val estimatedBytes: Long,
    val requiredBytes: Long,
    val hasEnoughSpace: Boolean
)

data class DeviceGuardStatus(
    val isWifiConnected: Boolean = true,
    val isNetworkConnected: Boolean = true,
    val batteryPercent: Int = 100,
    val isCharging: Boolean = false,
    val thermalThrottled: Boolean = false,
    val effectiveMaxConcurrency: Int = 2,
    val pauseReason: String? = null
)

data class DiagnosticLogEntry(
    val timestampMs: Long,
    val level: String,
    val tag: String,
    val message: String
)

data class CompatibilityStatus(
    val bundledEngine: String,
    val ytDlpVersion: String,
    val lastCheckedMs: Long? = null,
    val summary: String,
    val isRemoteReachable: Boolean? = null
)

fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unitIndex = 0
    while (value >= 1024.0 && unitIndex < units.lastIndex) {
        value /= 1024.0
        unitIndex++
    }
    return if (unitIndex == 0) {
        "${value.toLong()} B"
    } else {
        String.format(java.util.Locale.US, "%.1f %s", value, units[unitIndex])
    }
}

fun formatSpeed(bytesPerSec: Double): String {
    if (bytesPerSec <= 1.0) return "—"
    return "${formatBytes(bytesPerSec.toLong())}/s"
}

fun formatEta(seconds: Int): String {
    if (seconds < 0) return "—"
    val hrs = seconds / 3600
    val mins = (seconds % 3600) / 60
    val secs = seconds % 60
    return when {
        hrs > 0 -> String.format(java.util.Locale.US, "%dh %02dm", hrs, mins)
        mins > 0 -> String.format(java.util.Locale.US, "%dm %02ds", mins, secs)
        else -> "${secs}s"
    }
}

fun formatDuration(seconds: Int): String {
    if (seconds <= 0) return "Stream"
    val hrs = seconds / 3600
    val mins = (seconds % 3600) / 60
    val secs = seconds % 60
    return if (hrs > 0) {
        String.format(java.util.Locale.US, "%d:%02d:%02d", hrs, mins, secs)
    } else {
        String.format(java.util.Locale.US, "%d:%02d", mins, secs)
    }
}
