package com.nexa.app.core.security

/**
 * #31 — Replay / re-injection defence.
 *
 * An attacker who captured an encrypted packet must not be able to replay it. E2EE already binds
 * session + ratchet counters, but network re-injection can still arrive through the relay/mailbox
 * and mesh. This guard keeps a 24-hour seen-window per (sender, messageId) with a bounded LRU so a
 * replay is dropped before it touches the chat state.
 */
class ReplayGuard(
    private val windowMs: Long = 24L * 60 * 60 * 1000,
    private val maxEntries: Int = 4096,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private data class Entry(val seenAt: Long, val packetTimestamp: Long)

    private val seen = object : LinkedHashMap<String, Entry>(maxEntries, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean =
            size > maxEntries
    }

    private val lock = Any()

    /**
     * @return true when this is the first time we see the message (accept it);
     *         false when it is a replay (drop it).
     */
    fun firstSeen(messageId: String, senderNxId: String, packetTimestampMs: Long = 0L): Boolean {
        if (messageId.isBlank() || senderNxId.isBlank()) return false
        val key = "$senderNxId|$messageId"
        val now = clock()
        synchronized(lock) {
            purgeExpired(now)
            if (seen.containsKey(key)) return false
            seen[key] = Entry(now, packetTimestampMs)
            return true
        }
    }

    /** Replay-window check for packets whose own timestamp is far outside the window. */
    fun isTimestampAcceptable(packetTimestampMs: Long, toleranceMs: Long = windowMs): Boolean {
        if (packetTimestampMs == 0L) return true // absent timestamp: nothing to bound
        return kotlin.math.abs(clock() - packetTimestampMs) <= toleranceMs
    }

    fun size(): Int = synchronized(lock) { seen.size }

    private fun purgeExpired(now: Long) {
        val iterator = seen.entries.iterator()
        while (iterator.hasNext()) {
            if (now - iterator.next().value.seenAt > windowMs) iterator.remove() else break
        }
    }
}
