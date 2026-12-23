package com.zyro.downloader.v2.download

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * Room persistence (docs/V2-SPEC.md §2, §4, §5).
 * Compiled only in the Android v2 app module — the pure-JVM core
 * (model/parser/engine/playlist) has no Room dependency.
 */

@Entity(tableName = "download_tasks")
data class DownloadTaskEntity(
    @PrimaryKey val taskId: String,
    val playlistId: String? = null,
    val playlistIndex: Int? = null,
    val sourceUrl: String,
    val platform: String,
    val mediaId: String,
    val targetFormatSpec: String,
    val outputPath: String,
    val status: String,               // TaskStatus.name
    val bytesDownloaded: Long = 0,
    val totalBytes: Long = -1,
    val speedBps: Long = 0,
    val retryCount: Int = 0,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
)

/** Download archive — duplicate prevention + "Sync New Only" (§4). */
@Entity(
    tableName = "download_archive",
    indices = [Index(value = ["platform", "mediaId", "qualityProfile"], unique = true)],
)
data class DownloadArchiveEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val platform: String,
    val mediaId: String,
    val qualityProfile: String,
    val filePath: String?,
    val downloadedAt: Long,
)

@Dao
interface DownloadTaskDao {
    @Query("SELECT * FROM download_tasks ORDER BY createdAt ASC")
    fun observeAll(): Flow<List<DownloadTaskEntity>>

    @Query("SELECT * FROM download_tasks WHERE status = :status ORDER BY createdAt ASC")
    fun observeByStatus(status: String): Flow<List<DownloadTaskEntity>>

    @Query("SELECT * FROM download_tasks WHERE status IN ('QUEUED','RESOLVING','DOWNLOADING','MUXING','PAUSED')")
    suspend fun pendingOnStartup(): List<DownloadTaskEntity>

    @Query("UPDATE download_tasks SET status='QUEUED', errorCode=NULL, errorMessage=NULL WHERE status='FAILED'")
    suspend fun requeueFailed()

    @Query("UPDATE download_tasks SET status=:status, bytesDownloaded=:bytes, totalBytes=:total, speedBps=:speed, retryCount=:retries, errorCode=:errCode, errorMessage=:errMsg, updatedAt=:now WHERE taskId=:taskId")
    suspend fun updateProgress(
        taskId: String, status: String, bytes: Long, total: Long, speed: Long,
        retries: Int, errCode: String?, errMsg: String?, now: Long,
    )
}

@Dao
interface DownloadArchiveDao {
    @Query("SELECT platform || '|' || mediaId || '|' || qualityProfile FROM download_archive")
    suspend fun allKeys(): List<String>

    @Query("SELECT COUNT(*) FROM download_archive WHERE platform=:platform AND mediaId=:mediaId AND qualityProfile=:profile")
    suspend fun exists(platform: String, mediaId: String, profile: String): Int
}
