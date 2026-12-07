package com.nexa.app.core.transfer

import com.nexa.app.domain.model.MediaTransferUiState
import com.nexa.app.domain.model.TransferStage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import kotlin.math.min

/**
 * Unified chunk-by-chunk progress tracker for E2EE network transfers across:
 * - WebRTC DataChannel
 * - WebSocket Relay
 * - Cloudflare R2 Encrypted Fallback
 * - Nearby Mesh Store-Carry-Forward
 *
 * Emits smooth 0%..100% integer percentages and transferred byte counters while throttling
 * database/UI persistence writes to avoid excessive churn.
 */
class ChunkedMediaTransferEngine {

    private val _liveProgress = MutableStateFlow<Map<Long, MediaTransferUiState>>(emptyMap())
    val liveProgress: StateFlow<Map<Long, MediaTransferUiState>> = _liveProgress.asStateFlow()

    fun updateStageProgress(
        transferId: Long,
        fileName: String,
        stage: TransferStage,
        transferredBytes: Long,
        totalBytes: Long,
        isIncoming: Boolean,
        overridePercent: Int? = null,
        speedMBps: Double? = null,
        etaSeconds: Long? = null
    ): MediaTransferUiState {
        val safeTotal = totalBytes.coerceAtLeast(0L)
        val safeTransferred = if (safeTotal > 0L) transferredBytes.coerceIn(0L, safeTotal) else transferredBytes.coerceAtLeast(0L)
        val computedPct = overridePercent?.coerceIn(0, 100) ?: when (stage) {
            TransferStage.VERIFIED_COMPLETE, TransferStage.QUEUED_OFFLINE -> 100
            TransferStage.QUEUED_IN_FIFO -> 0
            else -> computeProgressPercent(safeTransferred, safeTotal)
        }
        val state = MediaTransferUiState(
            transferId = transferId,
            fileName = fileName,
            stage = stage,
            progressPercent = computedPct,
            scanProgressPercent = if (stage == TransferStage.SANDBOX_SCANNING) computedPct else if (stage == TransferStage.VERIFIED_COMPLETE || stage == TransferStage.QUEUED_OFFLINE) 100 else _liveProgress.value[transferId]?.scanProgressPercent ?: 0,
            transferredBytes = safeTransferred,
            totalBytes = safeTotal,
            isIncoming = isIncoming,
            speedMBps = speedMBps,
            etaSeconds = etaSeconds
        )
        _liveProgress.update { it + (transferId to state) }
        return state
    }

    /**
     * Streams bytes in fixed [chunkSizeBytes] slices while emitting granular percentage progress updates.
     */
    suspend fun copyStreamWithProgress(
        input: InputStream,
        output: OutputStream,
        totalBytes: Long,
        chunkSizeBytes: Int = DEFAULT_CHUNK_SIZE_BYTES,
        onProgress: suspend (transferredBytes: Long, totalBytes: Long, percent: Int) -> Unit
    ): Long {
        val buffer = ByteArray(chunkSizeBytes.coerceAtLeast(4096))
        var totalTransferred = 0L
        var lastEmittedPercent = -1
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            output.write(buffer, 0, read)
            totalTransferred += read
            val pct = computeProgressPercent(totalTransferred, totalBytes)
            if (pct != lastEmittedPercent || totalTransferred == totalBytes) {
                lastEmittedPercent = pct
                onProgress(totalTransferred, totalBytes, pct)
            }
        }
        if (lastEmittedPercent < 100 && totalBytes > 0L && totalTransferred >= totalBytes) {
            onProgress(totalBytes, totalBytes, 100)
        }
        return totalTransferred
    }

    /**
     * Simulates or executes chunked dispatch over a pluggable transport callback with monotonic progress reporting.
     */
    suspend fun transferFileChunks(
        transferId: Long,
        file: File,
        fileName: String,
        isIncoming: Boolean,
        chunkSizeBytes: Int = DEFAULT_CHUNK_SIZE_BYTES,
        sendChunk: suspend (chunkIndex: Int, bytes: ByteArray, transferredBytes: Long, totalBytes: Long, percent: Int) -> Unit
    ) {
        val totalBytes = file.length().coerceAtLeast(1L)
        val buffer = ByteArray(chunkSizeBytes.coerceAtLeast(4096))
        var transferred = 0L
        var chunkIndex = 0
        var lastPercent = -1
        file.inputStream().use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                val slice = if (read == buffer.size) buffer.copyOf() else buffer.copyOf(read)
                transferred = min(transferred + read, totalBytes)
                val pct = computeProgressPercent(transferred, totalBytes)
                sendChunk(chunkIndex, slice, transferred, totalBytes, pct)
                if (pct != lastPercent) {
                    lastPercent = pct
                    updateStageProgress(
                        transferId = transferId,
                        fileName = fileName,
                        stage = TransferStage.TRANSFERRING,
                        transferredBytes = transferred,
                        totalBytes = totalBytes,
                        isIncoming = isIncoming,
                        overridePercent = pct
                    )
                }
                chunkIndex++
            }
        }
    }

    companion object {
        const val DEFAULT_CHUNK_SIZE_BYTES = 64 * 1024

        fun computeProgressPercent(transferredBytes: Long, totalBytes: Long): Int {
            if (totalBytes <= 0L) return 0
            return ((transferredBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
        }
    }
}
