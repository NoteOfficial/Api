package com.example.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadDao {

    @Query("SELECT * FROM download_tasks ORDER BY updatedAtMs DESC")
    fun observeAll(): Flow<List<DownloadTaskEntity>>

    @Query(
        "SELECT * FROM download_tasks " +
            "WHERE status IN ('QUEUED', 'INSPECTING', 'DOWNLOADING', 'MERGING', 'EXPORTING', 'PAUSED', 'FAILED') " +
            "ORDER BY createdAtMs DESC"
    )
    fun observeQueue(): Flow<List<DownloadTaskEntity>>

    @Query("SELECT * FROM download_tasks WHERE status = 'COMPLETED' ORDER BY updatedAtMs DESC")
    fun observeLibrary(): Flow<List<DownloadTaskEntity>>

    @Query("SELECT * FROM download_tasks WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): DownloadTaskEntity?

    @Query(
        "SELECT * FROM download_tasks " +
            "WHERE normalizedUrl = :normalizedUrl AND formatId = :formatId " +
            "AND status NOT IN ('CANCELLED', 'FAILED') " +
            "LIMIT 1"
    )
    suspend fun findActiveDuplicate(normalizedUrl: String, formatId: String): DownloadTaskEntity?

    @Query("SELECT * FROM download_tasks WHERE status = 'QUEUED' ORDER BY createdAtMs ASC LIMIT :limit")
    suspend fun getNextQueued(limit: Int): List<DownloadTaskEntity>

    @Query(
        "UPDATE download_tasks " +
            "SET status = 'PAUSED', speedBytesPerSec = 0.0, etaSeconds = -1, " +
            "errorMessage = 'Interrupted before completion — tap Resume to continue.', " +
            "updatedAtMs = :nowMs " +
            "WHERE status IN ('INSPECTING', 'DOWNLOADING', 'MERGING', 'EXPORTING')"
    )
    suspend fun recoverInterruptedTasks(nowMs: Long): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(task: DownloadTaskEntity): Long

    @Update
    suspend fun update(task: DownloadTaskEntity)

    @Query(
        "UPDATE download_tasks SET status = :status, progress = :progress, " +
            "downloadedBytes = :downloadedBytes, totalBytes = :totalBytes, " +
            "speedBytesPerSec = :speed, etaSeconds = :eta, updatedAtMs = :nowMs " +
            "WHERE id = :id AND status NOT IN ('PAUSED', 'CANCELLED', 'COMPLETED', 'FAILED')"
    )
    suspend fun updateProgress(
        id: Long,
        status: String,
        progress: Float,
        downloadedBytes: Long,
        totalBytes: Long,
        speed: Double,
        eta: Int,
        nowMs: Long
    )

    @Query(
        "UPDATE download_tasks SET status = :status, errorCode = :errorCode, errorMessage = :errorMessage, " +
            "speedBytesPerSec = 0.0, etaSeconds = -1, updatedAtMs = :nowMs " +
            "WHERE id = :id"
    )
    suspend fun updateFailure(
        id: Long,
        status: String,
        errorCode: String?,
        errorMessage: String?,
        nowMs: Long
    )

    @Query(
        "UPDATE download_tasks SET status = :status, progress = 1.0, exportedUri = :exportedUri, " +
            "exportedRelativePath = :relativePath, tempFilePath = NULL, speedBytesPerSec = 0.0, " +
            "etaSeconds = 0, errorCode = NULL, errorMessage = NULL, updatedAtMs = :nowMs " +
            "WHERE id = :id"
    )
    suspend fun markCompleted(
        id: Long,
        status: String,
        exportedUri: String,
        relativePath: String,
        nowMs: Long
    )

    @Query("DELETE FROM download_tasks WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM download_tasks WHERE status IN ('COMPLETED', 'CANCELLED')")
    suspend fun clearHistory()
}
