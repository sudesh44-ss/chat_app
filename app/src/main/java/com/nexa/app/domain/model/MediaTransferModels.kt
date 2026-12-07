package com.nexa.app.domain.model

import com.nexa.app.data.local.entity.TransferEntity

/**
 * Dual-phase lifecycle stages for Zero-Trust media/file transfers.
 */
enum class TransferStage {
    SANDBOX_SCANNING,
    QUEUED_IN_FIFO,
    QUEUED_OFFLINE,
    TRANSFERRING,
    VERIFIED_COMPLETE,
    BLOCKED_THREAT,
    FAILED
}

/**
 * Rich UI progress snapshot combining Sandbox Security Scan (0..100%) and
 * actual chunked network transfer (0..100%) with byte counters.
 */
data class MediaTransferUiState(
    val transferId: Long,
    val fileName: String,
    val stage: TransferStage,
    val progressPercent: Int = 0,
    val scanProgressPercent: Int = 0,
    val transferredBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val isIncoming: Boolean = false,
    val speedMBps: Double? = null,
    val etaSeconds: Long? = null
)

fun TransferEntity.resolveTransferStage(): TransferStage {
    val st = status.uppercase()
    val sec = securityState.uppercase()
    val explicit = runCatching { TransferStage.valueOf(transferStage.uppercase()) }.getOrNull()

    return when {
        st.contains("REJECTED") || sec == "SCAN_REJECTED" || sec == "REJECTED_TRANSFER" -> TransferStage.BLOCKED_THREAT
        st == "FAILED" || st == "SCAN_ERROR" || sec == "FAILED" -> TransferStage.FAILED
        sec == "RELEASED" || (st == "COMPLETED") -> TransferStage.VERIFIED_COMPLETE
        st == "QUEUED_OFFLINE" || sec == "VERIFIED_OFFLINE_QUEUED" || explicit == TransferStage.QUEUED_OFFLINE -> TransferStage.QUEUED_OFFLINE
        st == "VERIFYING" || sec == "SCANNING" || st == "PREPARING" || sec == "PREPARING" -> {
            if (explicit == TransferStage.QUEUED_IN_FIFO) TransferStage.QUEUED_IN_FIFO
            else TransferStage.SANDBOX_SCANNING
        }
        st == "TRANSFERRING" || st == "ACTIVE" || st == "CONNECTING" -> TransferStage.TRANSFERRING
        explicit == TransferStage.QUEUED_IN_FIFO && st == "PENDING" -> TransferStage.QUEUED_IN_FIFO
        st == "SCAN_PASSED" && isIncoming && sec == "WAITING_FOR_USER_ACCEPTANCE" -> TransferStage.SANDBOX_SCANNING
        explicit != null -> explicit
        else -> TransferStage.TRANSFERRING
    }
}

fun TransferEntity.toMediaTransferUiState(
    speedMBps: Double? = null,
    etaSeconds: Long? = null
): MediaTransferUiState {
    val resolvedStage = resolveTransferStage()
    val chunkPct = if (totalChunks > 0) ((chunksCompleted * 100) / totalChunks).coerceIn(0, 100) else 0
    val effectiveTransferred = when {
        transferredBytes > 0L -> transferredBytes.coerceAtMost(fileSizeBytes.coerceAtLeast(transferredBytes))
        resolvedStage == TransferStage.VERIFIED_COMPLETE -> fileSizeBytes
        totalChunks > 0 && chunksCompleted > 0 -> {
            ((chunksCompleted.toLong() * fileSizeBytes) / totalChunks.toLong()).coerceIn(0L, fileSizeBytes)
        }
        else -> 0L
    }
    val effectivePercent = when (resolvedStage) {
        TransferStage.SANDBOX_SCANNING -> when {
            status.equals("SCAN_PASSED", ignoreCase = true) -> 100
            scanProgressPercent > 0 -> scanProgressPercent.coerceIn(0, 100)
            else -> progressPercent.coerceIn(0, 100)
        }
        TransferStage.TRANSFERRING -> maxOf(progressPercent, chunkPct).coerceIn(0, 100)
        TransferStage.VERIFIED_COMPLETE, TransferStage.QUEUED_OFFLINE -> 100
        TransferStage.QUEUED_IN_FIFO -> 0
        TransferStage.BLOCKED_THREAT, TransferStage.FAILED -> progressPercent.coerceIn(0, 100)
    }

    return MediaTransferUiState(
        transferId = transferId,
        fileName = fileName,
        stage = resolvedStage,
        progressPercent = effectivePercent,
        scanProgressPercent = scanProgressPercent.coerceIn(0, 100),
        transferredBytes = effectiveTransferred,
        totalBytes = fileSizeBytes,
        isIncoming = isIncoming,
        speedMBps = speedMBps,
        etaSeconds = etaSeconds
    )
}
