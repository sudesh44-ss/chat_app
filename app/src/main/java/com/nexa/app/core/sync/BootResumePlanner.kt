package com.nexa.app.core.sync

/**
 * #26 — Recovery after device restart / battery death.
 *
 * When the phone dies mid-transfer or with queued outbox messages, `BOOT_COMPLETED` should resume
 * work without the user opening the app. This planner decides *what* is still resumable (inside the
 * 20-day buffer, partially transferred, not already complete) and in which order.
 */
object BootResumePlanner {

    data class ResumableTransfer(
        val transferId: String,
        val isIncoming: Boolean,
        val transferredBytes: Long,
        val totalBytes: Long,
        val createdAtMs: Long
    )

    const val BUFFER_TTL_MS: Long = 20L * 24 * 60 * 60 * 1000

    /** Transfer statuses that are worth resuming after `BOOT_COMPLETED`. */
    private val RESUMABLE_STATUSES = setOf(
        "TRANSFERRING",
        "PAUSED",
        "PAUSED_DOWNLOAD",
        "RECONNECTING_DOWNLOAD",
        "QUEUED_OFFLINE",
        "WAITING_FOR_SENDER",
        "WAITING_FOR_SENDER_SYNC"
    )

    fun isResumableStatus(status: String): Boolean =
        status.trim().uppercase() in RESUMABLE_STATUSES

    /**
     * Maps a persisted transfer row to the planner model. `transferredBytes` is used when present,
     * otherwise the completed chunk count is converted with [chunkSizeBytes].
     */
    fun fromTransfer(
        transferId: String,
        isIncoming: Boolean,
        status: String,
        transferredBytes: Long,
        chunksCompleted: Int,
        totalBytes: Long,
        createdAtMs: Long,
        chunkSizeBytes: Long = 64L * 1024L
    ): ResumableTransfer? {
        if (!isResumableStatus(status)) return null
        if (totalBytes <= 0L) return null
        val transferred = when {
            transferredBytes > 0L -> transferredBytes
            chunksCompleted > 0 -> chunksCompleted.toLong() * chunkSizeBytes
            else -> 0L
        }
        return ResumableTransfer(
            transferId = transferId,
            isIncoming = isIncoming,
            transferredBytes = transferred.coerceIn(0L, totalBytes),
            totalBytes = totalBytes,
            createdAtMs = createdAtMs
        )
    }

    fun isPartial(transfer: ResumableTransfer): Boolean =
        transfer.totalBytes > 0L && transfer.transferredBytes in 1 until transfer.totalBytes

    fun isResumable(transfer: ResumableTransfer, nowMs: Long, ttlMs: Long = BUFFER_TTL_MS): Boolean =
        isPartial(transfer) && nowMs - transfer.createdAtMs < ttlMs

    /**
     * Outgoing first (the peer is waiting on us), then incoming, each oldest-first so the oldest
     * request resumes before newer ones.
     */
    fun resumePlan(
        transfers: List<ResumableTransfer>,
        nowMs: Long,
        ttlMs: Long = BUFFER_TTL_MS
    ): List<ResumableTransfer> = transfers
        .filter { isResumable(it, nowMs, ttlMs) }
        .sortedWith(compareBy({ if (it.isIncoming) 1 else 0 }, { it.createdAtMs }, { it.transferId }))

    /** Partial transfers that expired out of the 20-day buffer and must be marked EXPIRED. */
    fun expiredTransfers(
        transfers: List<ResumableTransfer>,
        nowMs: Long,
        ttlMs: Long = BUFFER_TTL_MS
    ): List<ResumableTransfer> = transfers.filter {
        isPartial(it) && nowMs - it.createdAtMs >= ttlMs
    }
}
