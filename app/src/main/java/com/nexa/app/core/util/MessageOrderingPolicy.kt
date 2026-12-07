package com.nexa.app.core.util

/**
 * #25 — Deterministic cross-device message ordering.
 *
 * Two messages sent in the same millisecond (or with skewed clocks) must render identically on
 * both phones. Server-assigned sequence wins once a message is relayed; unsent/pending messages
 * fall back to the sender's monotonic `clientSeq`, then the server-corrected timestamp, then the
 * packet id as a final total-order tiebreak.
 */
object MessageOrderingPolicy {

    data class OrderKey(
        val serverSeq: Long,
        val clientSeq: Long,
        val timestampMs: Long,
        val packetId: String,
        val isPending: Boolean = false
    )

    /**
     * Delivered/authenticated messages (serverSeq > 0) always sort before still-pending ones, so a
     * pending bubble never jumps above an already-acknowledged message on one device only.
     */
    fun compare(a: OrderKey, b: OrderKey): Int {
        if (a.isPending != b.isPending) return if (a.isPending) 1 else -1
        if (a.serverSeq > 0 && b.serverSeq > 0 && a.serverSeq != b.serverSeq) {
            return a.serverSeq.compareTo(b.serverSeq)
        }
        if (a.clientSeq != b.clientSeq) return a.clientSeq.compareTo(b.clientSeq)
        if (a.timestampMs != b.timestampMs) return a.timestampMs.compareTo(b.timestampMs)
        return a.packetId.compareTo(b.packetId)
    }

    fun sort(keys: List<OrderKey>): List<OrderKey> = keys.sortedWith(::compare)

    /** Stable sort key for a Room query / list mapping. */
    fun sortKey(serverSeq: Long, clientSeq: Long, timestampMs: Long, packetId: String, isPending: Boolean): List<Comparable<*>> =
        listOf(
            if (isPending) 1 else 0,
            if (serverSeq > 0) serverSeq else 0L,
            clientSeq,
            timestampMs,
            packetId
        )
}
