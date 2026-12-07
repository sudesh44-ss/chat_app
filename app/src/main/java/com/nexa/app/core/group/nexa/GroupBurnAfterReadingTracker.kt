package com.nexa.app.core.group.nexa

data class BurnSchedule(
    val messageId: String,
    val readAtEpochMs: Long,
    val expiresAtEpochMs: Long
)

/**
 * Burn-after-reading state machine.
 *
 * The first `read` receipt starts a fixed countdown; later reads (other devices,
 * re-opens, scroll-backs) never extend it. When the countdown expires the caller wipes
 * the local vault copy and zero-fills the ciphertext buffer.
 */
class GroupBurnAfterReadingTracker(
    val burnDelayMs: Long = DEFAULT_BURN_DELAY_MS
) {
    companion object {
        const val DEFAULT_BURN_DELAY_MS = 10_000L
    }

    private val schedules = LinkedHashMap<String, BurnSchedule>()

    fun schedule(messageId: String): BurnSchedule? = schedules[messageId]

    /** Idempotent: only the first read starts the timer. */
    fun markRead(messageId: String, nowEpochMs: Long): BurnSchedule? {
        if (messageId.isBlank()) return null
        schedules[messageId]?.let { return it }
        val schedule = BurnSchedule(messageId, nowEpochMs, nowEpochMs + burnDelayMs)
        schedules[messageId] = schedule
        return schedule
    }

    fun remainingMs(messageId: String, nowEpochMs: Long): Long {
        val schedule = schedules[messageId] ?: return burnDelayMs
        return (schedule.expiresAtEpochMs - nowEpochMs).coerceAtLeast(0L)
    }

    fun isExpired(messageId: String, nowEpochMs: Long): Boolean {
        val schedule = schedules[messageId] ?: return false
        return nowEpochMs >= schedule.expiresAtEpochMs
    }

    fun dueForWipe(nowEpochMs: Long): List<String> =
        schedules.values.filter { nowEpochMs >= it.expiresAtEpochMs }.map { it.messageId }

    /** Returns due ids and forgets them so the caller can perform the physical wipe once. */
    fun consumeDue(nowEpochMs: Long): List<String> {
        val due = dueForWipe(nowEpochMs)
        due.forEach { schedules.remove(it) }
        return due
    }

    fun clear(messageId: String) {
        schedules.remove(messageId)
    }

    fun reset() {
        schedules.clear()
    }

    /** Best-effort cryptographic wipe of a local media/message buffer. */
    fun zeroFill(bytes: ByteArray) {
        java.util.Arrays.fill(bytes, 0)
    }
}
