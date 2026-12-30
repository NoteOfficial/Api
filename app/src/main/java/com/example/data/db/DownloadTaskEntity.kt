package com.example.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.data.model.DownloadStatus
import com.example.data.model.MediaCategory

@Entity(
    tableName = "download_tasks",
    indices = [
        Index(value = ["normalizedUrl", "formatId"], name = "idx_dedupe_url_format"),
        Index(value = ["status"], name = "idx_status"),
        Index(value = ["updatedAtMs"], name = "idx_updated_at")
    ]
)
data class DownloadTaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val normalizedUrl: String,
    val formatId: String,
    val formatLabel: String,
    val ext: String,
    val mimeType: String,
    val category: String = MediaCategory.VIDEO.name,
    val title: String,
    val sourceName: String,
    val uploader: String,
    val thumbnailUrl: String,
    val requiresMerge: Boolean = false,
    val status: String = DownloadStatus.QUEUED.name,
    val progress: Float = 0f,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Double = 0.0,
    val etaSeconds: Int = -1,
    val tempFilePath: String? = null,
    val exportedUri: String? = null,
    val exportedRelativePath: String? = null,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val retryCount: Int = 0,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    val statusEnum: DownloadStatus
        get() = runCatching { DownloadStatus.valueOf(status) }.getOrDefault(DownloadStatus.FAILED)

    val categoryEnum: MediaCategory
        get() = runCatching { MediaCategory.valueOf(category) }.getOrDefault(MediaCategory.VIDEO)
}
