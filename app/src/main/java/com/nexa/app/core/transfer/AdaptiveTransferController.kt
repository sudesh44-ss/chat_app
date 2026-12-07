package com.nexa.app.core.transfer

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Live link quality sample used to downshift chunk sizes on weak mobile networks.
 */
data class LinkQuality(
    val throughputBytesPerSec: Long,
    val rttMillis: Long
) {
    companion object {
        val UNKNOWN = LinkQuality(throughputBytesPerSec = -1L, rttMillis = 0L)
    }
}

/**
 * Resolved transfer parameters for the current link quality.
 */
data class AdaptiveTransferConfig(
    val chunkSizeBytes: Int,
    val stallTimeoutMs: Long,
    val maxChunkRetries: Int,
    val isWeakNetwork: Boolean
)

/**
 * Live transfer telemetry shown on the media bubble.
 */
data class AdaptiveProgressSnapshot(
    val throughputBytesPerSec: Long,
    val percent: Int,
    val etaSeconds: Long?,
    val isWeakNetwork: Boolean
)

/**
 * Raised when a chunk exhausted its retries on a weak link. Carries the exact verified byte offset
 * so the transfer pauses at (for example) 45% and resumes there instead of restarting at 0%.
 */
class TransferInterruptedException(
    val resumeOffsetBytes: Long,
    message: String
) : Exception(message)

/**
 * Adaptive weak-network strategy for NEXA file transfers.
 *
 * - Strong link (> 250 KB/s, RTT < 300ms): 64 KB chunks
 * - Moderate link (50-250 KB/s): 32 KB chunks
 * - Weak link (< 50 KB/s or RTT > 600ms): 16 KB chunks
 * - Critical link (< 16 KB/s): 8 KB chunks
 * - Stall timeout grows from 10s to 60s on weak links, and a dropped chunk is retried on its own
 *   (1s -> 2s -> 4s backoff) before the transfer pauses at the exact byte offset.
 */
class AdaptiveTransferController(
    private val nowMillis: () -> Long = { System.currentTimeMillis() }
) {
    private val _quality = MutableStateFlow(LinkQuality.UNKNOWN)
    val quality: StateFlow<LinkQuality> = _quality.asStateFlow()

    private var lastSampleAtMillis: Long = 0L
    private var lastSampleBytes: Long = 0L

    fun resolveConfig(quality: LinkQuality = _quality.value): AdaptiveTransferConfig {
        val weak = isWeak(quality)
        return AdaptiveTransferConfig(
            chunkSizeBytes = selectChunkSize(quality),
            stallTimeoutMs = if (weak) TIMEOUT_WEAK_MS else TIMEOUT_STANDARD_MS,
            maxChunkRetries = MAX_CHUNK_RETRIES,
            isWeakNetwork = weak
        )
    }

    /** Records transferred bytes and returns a fresh speed/ETA snapshot for the UI. */
    fun recordProgress(
        transferredBytes: Long,
        totalBytes: Long,
        rttMillis: Long = _quality.value.rttMillis
    ): AdaptiveProgressSnapshot {
        val now = nowMillis()
        val elapsed = (now - lastSampleAtMillis).coerceAtLeast(0L)
        val deltaBytes = (transferredBytes - lastSampleBytes).coerceAtLeast(0L)
        val instantSpeed = if (elapsed > 0L) (deltaBytes * 1000L) / elapsed else 0L

        val previous = _quality.value.throughputBytesPerSec
        val smoothed = when {
            previous <= 0L -> instantSpeed
            instantSpeed <= 0L -> previous
            else -> (previous * 3L + instantSpeed) / 4L // EWMA to avoid UI jitter
        }

        lastSampleAtMillis = now
        lastSampleBytes = transferredBytes
        val quality = LinkQuality(throughputBytesPerSec = smoothed, rttMillis = rttMillis)
        _quality.update { quality }

        val remaining = (totalBytes - transferredBytes).coerceAtLeast(0L)
        val eta = if (smoothed > 0L && remaining > 0L) remaining / smoothed else null
        return AdaptiveProgressSnapshot(
            throughputBytesPerSec = smoothed,
            percent = if (totalBytes > 0L) ((transferredBytes * 100L) / totalBytes).toInt().coerceIn(0, 100) else 0,
            etaSeconds = eta,
            isWeakNetwork = isWeak(quality)
        )
    }

    fun isWeakNetwork(): Boolean = isWeak(_quality.value)

    companion object {
        const val CHUNK_STRONG_BYTES = 64 * 1024
        const val CHUNK_MODERATE_BYTES = 32 * 1024
        const val CHUNK_WEAK_BYTES = 16 * 1024
        const val CHUNK_CRITICAL_BYTES = 8 * 1024

        const val TIMEOUT_STANDARD_MS = 10_000L
        const val TIMEOUT_WEAK_MS = 60_000L
        const val MAX_CHUNK_RETRIES = 3
        val RETRY_BACKOFF_MS = longArrayOf(1_000L, 2_000L, 4_000L)

        /** Below this throughput (< 40 KB/s) the UI shows the calm "weak network" label. */
        const val WEAK_UI_THRESHOLD_BYTES_PER_SEC = 40 * 1024L

        fun isWeak(quality: LinkQuality): Boolean {
            if (quality.throughputBytesPerSec < 0L) return false // unknown: assume healthy
            return quality.throughputBytesPerSec < 50 * 1024L || quality.rttMillis > 600L
        }

        fun selectChunkSize(quality: LinkQuality): Int {
            val throughput = quality.throughputBytesPerSec
            if (throughput < 0L) return CHUNK_STRONG_BYTES
            return when {
                throughput < 16 * 1024L -> CHUNK_CRITICAL_BYTES
                throughput < 50 * 1024L -> CHUNK_WEAK_BYTES
                throughput < 250 * 1024L -> CHUNK_MODERATE_BYTES
                else -> if (quality.rttMillis > 600L) CHUNK_WEAK_BYTES else CHUNK_STRONG_BYTES
            }
        }

        fun backoffFor(attempt: Int): Long =
            RETRY_BACKOFF_MS[attempt.coerceIn(0, RETRY_BACKOFF_MS.size - 1)]

        /** Human label for the media bubble. */
        fun describeThroughput(bytesPerSec: Long): String = when {
            bytesPerSec <= 0L -> ""
            bytesPerSec < 1024L -> "$bytesPerSec B/s"
            bytesPerSec < 1024L * 1024L -> "${(bytesPerSec / 1024L)} KB/s"
            else -> String.format(java.util.Locale.US, "%.1f MB/s", bytesPerSec / (1024.0 * 1024.0))
        }
    }
}

/**
 * Runs one chunk send with per-chunk retries (1s -> 2s -> 4s) instead of aborting the whole file.
 * Throws [TransferInterruptedException] carrying the already-transferred byte offset when exhausted.
 */
suspend fun <T> retryChunkSend(
    attemptSend: suspend (attempt: Int) -> T,
    transferredBytes: Long,
    maxRetries: Int = AdaptiveTransferController.MAX_CHUNK_RETRIES,
    onRetry: (suspend (attempt: Int, backoffMs: Long) -> Unit)? = null
): T {
    var lastError: Throwable? = null
    for (attempt in 0 until maxRetries) {
        try {
            return attemptSend(attempt)
        } catch (t: Throwable) {
            lastError = t
            if (attempt == maxRetries - 1) break
            val backoff = AdaptiveTransferController.backoffFor(attempt)
            onRetry?.invoke(attempt + 1, backoff)
            delay(backoff)
        }
    }
    throw TransferInterruptedException(
        resumeOffsetBytes = transferredBytes,
        message = "Chunk failed after $maxRetries attempts on a weak link: ${lastError?.message}"
    )
}

/**
 * Dedicated single-lane dispatcher for file/media streaming.
 * Keeping one active file stream leaves the shared IO pool free, so text messages, delivery ACKs
 * and typing/presence packets are never head-of-line blocked by a large upload/download.
 */
object FileTransferDispatcher {
    val io = kotlinx.coroutines.Dispatchers.IO.limitedParallelism(1)
}
