package com.zyro.downloader.v2.download

import com.zyro.downloader.v2.model.*
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.random.Random

/**
 * Phase 5 — Resilient Download Queue (docs/V2-SPEC.md §5).
 *
 * Invariants:
 *  - Tasks persist in Room (see Entities.kt); this engine executes them in a
 *    foreground-service-bound coroutine scope on Android.
 *  - Just-In-Time resolution: [resolver] runs immediately before a download
 *    slot starts, never at queue time — CDN URLs cannot expire in the queue.
 *  - Failure isolation: a failed item is logged, marked FAILED, and the queue
 *    moves on. One bad item never cancels the rest.
 *  - Retries use jittered exponential backoff for 429/5xx/timeouts only.
 */
class QueueEngine(
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val maxParallel: Int = 3,
    private val maxRetries: Int = 3,
    private val backoffBaseMs: Long = 1_000,
    private val resolver: suspend (task: DownloadTask) -> MediaFormat,
    private val downloader: suspend (task: DownloadTask, format: MediaFormat, onProgress: (downloaded: Long, total: Long, speedBps: Long) -> Unit) -> Unit,
    private val muxer: suspend (task: DownloadTask, format: MediaFormat) -> Unit = { _, _ -> },
    private val freeBytesProvider: () -> Long = { Long.MAX_VALUE },
) {
    private val _tasks = MutableStateFlow<List<DownloadTask>>(emptyList())
    val tasks: Flow<List<DownloadTask>> = _tasks

    private val events = Channel<String>(Channel.BUFFERED)
    val eventLog: Flow<String> = events.receiveAsFlow()

    private val semaphore = Semaphore(maxParallel)

    fun enqueue(task: DownloadTask) {
        _tasks.value = _tasks.value + task
    }

    /** Pre-flight storage check for a whole batch (§5 System Safety). */
    fun checkStorage(estimatedTotalBytes: Long): ExtractError.LowStorage? {
        val free = freeBytesProvider()
        return if (estimatedTotalBytes > 0 && estimatedTotalBytes > free) {
            ExtractError.LowStorage(estimatedTotalBytes, free)
        } else null
    }

    suspend fun runAll() = coroutineScope {
        val pending = _tasks.value.filter { it.status == TaskStatus.QUEUED }
        pending.forEach { task ->
            launch(io) {
                semaphore.withPermit { process(task) }
            }
        }
    }

    /** One-tap "Retry Failed Items" (§5): re-queues only FAILED tasks. */
    fun retryFailed() {
        _tasks.value = _tasks.value.map { t ->
            if (t.status == TaskStatus.FAILED) {
                t.status = TaskStatus.QUEUED
                t.errorCode = null
                t.errorMessage = null
                t.retryCount = 0
            }
            t
        }
        events.trySend("Re-queued failed items for retry.")
    }

    private suspend fun process(task: DownloadTask) {
        update(task) { it.status = TaskStatus.RESOLVING }
        var lastError: ExtractError? = null
        var attempt = 0
        while (attempt <= maxRetries) {
            attempt++
            try {
                // JIT: resolve the fresh CDN URL right now, not when queued.
                val format = resolver(task)
                if (format.isDrmProtected) {
                    update(task) { it.fail(ExtractError.DrmProtected().code, ExtractError.DrmProtected().userMessage) }
                    events.trySend("[$task.taskId] DRM-protected — skipped, queue continues.")
                    return
                }
                update(task) { it.status = TaskStatus.DOWNLOADING; it.totalBytes = format.estimatedBytes ?: -1 }
                downloader(task, format) { downloaded, total, speed ->
                    update(task) {
                        it.bytesDownloaded = downloaded
                        if (total > 0) it.totalBytes = total
                        it.speedBps = speed
                    }
                }
                if (format.requiresMux) {
                    update(task) { it.status = TaskStatus.MUXING }
                    muxer(task, format)
                }
                update(task) { it.status = TaskStatus.COMPLETED; it.speedBps = 0; it.updatedAt = System.currentTimeMillis() }
                events.trySend("[$task.taskId] Completed.")
                return
            } catch (e: ExpiredUrlException) {
                // 403/410 mid-download: re-resolve once with a fresh URL (§4 auto-refresh).
                lastError = ExtractError.Forbidden()
                if (attempt > maxRetries) break
                events.trySend("[$task.taskId] URL expired — refreshing stream URL…")
            } catch (e: RateLimitException) {
                lastError = ExtractError.RateLimited()
                if (attempt > maxRetries) break
                delay(backoffWithJitter(attempt))
            } catch (e: Exception) {
                lastError = ExtractError.Network(e.message ?: e.javaClass.simpleName)
                if (attempt > maxRetries) break
                delay(backoffWithJitter(attempt))
            }
        }
        val err = lastError ?: ExtractError.Network("Unknown error")
        update(task) {
            it.retryCount = attempt - 1
            it.fail(err.code, err.userMessage)
        }
        events.trySend("[$task.taskId] FAILED (${err.code}): ${err.userMessage} — queue continues.")
    }

    private fun backoffWithJitter(attempt: Int): Long {
        val base = backoffBaseMs * (1L shl (attempt - 1).coerceAtMost(5))
        return base + Random.nextLong(0, base / 2 + 1)
    }

    private fun update(task: DownloadTask, mutate: (DownloadTask) -> Unit) {
        mutate(task)
        task.updatedAt = System.currentTimeMillis()
        _tasks.value = _tasks.value.map { if (it.taskId == task.taskId) task else it }
    }

    class ExpiredUrlException(message: String = "403/410 mid-download") : Exception(message)
    class RateLimitException(message: String = "429") : Exception(message)
}
