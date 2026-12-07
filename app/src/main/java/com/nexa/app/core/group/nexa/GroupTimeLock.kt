package com.nexa.app.core.group.nexa

enum class RevealState { SEALED, UNLOCKED, INVALID }

/**
 * Cryptographic time-lock gate for `PACKET_GROUP_SEALED_TEXT` / sealed files.
 *
 * The ciphertext is delivered immediately and only the CEK is time-gated, so the
 * reveal happens on every member's device even when the sender has gone offline.
 * All comparisons use the server-corrected clock from `ClockOffsetEstimator`.
 */
object GroupTimeLock {

    const val MAX_LOCK_AHEAD_MS = 365L * 24L * 60L * 60L * 1000L
    const val PACKET_GROUP_SEALED_TEXT = "PACKET_GROUP_SEALED_TEXT"

    fun serverNow(deviceNowEpochMs: Long, clockOffsetMs: Long): Long =
        deviceNowEpochMs + clockOffsetMs

    fun isValidLock(unlockAtEpochMs: Long, nowEpochMs: Long): Boolean {
        if (unlockAtEpochMs <= nowEpochMs) return false
        return unlockAtEpochMs - nowEpochMs <= MAX_LOCK_AHEAD_MS
    }

    fun state(unlockAtEpochMs: Long, deviceNowEpochMs: Long, clockOffsetMs: Long = 0L): RevealState {
        if (unlockAtEpochMs <= 0L) return RevealState.INVALID
        val now = serverNow(deviceNowEpochMs, clockOffsetMs)
        return if (now >= unlockAtEpochMs) RevealState.UNLOCKED else RevealState.SEALED
    }

    fun canDecrypt(
        unlockAtEpochMs: Long,
        deviceNowEpochMs: Long,
        clockOffsetMs: Long,
        ceqKeyPresent: Boolean
    ): Boolean = ceqKeyPresent && state(unlockAtEpochMs, deviceNowEpochMs, clockOffsetMs) == RevealState.UNLOCKED

    /** Sealed card label, e.g. `🔒 Unlocks in 2h 05m` or `🔒 Unlocks 09:00`. */
    fun sealedLabel(unlockAtEpochMs: Long, deviceNowEpochMs: Long, clockOffsetMs: Long = 0L): String {
        val remaining = unlockAtEpochMs - serverNow(deviceNowEpochMs, clockOffsetMs)
        if (remaining <= 0L) return "\uD83D\uDD13 Unlocked"
        val minutes = (remaining + 59_999L) / 60_000L
        return when {
            minutes < 60L -> "\uD83D\uDD12 Unlocks in ${minutes}m"
            minutes < 24L * 60L -> {
                val hours = minutes / 60L
                val mins = minutes % 60L
                "\uD83D\uDD12 Unlocks in ${hours}h ${mins.toString().padStart(2, '0')}m"
            }
            else -> {
                val days = minutes / (24L * 60L)
                "\uD83D\uDD12 Unlocks in ${days}d"
            }
        }
    }

    /** Remaining lock duration in ms, clamped at zero. */
    fun remainingMs(unlockAtEpochMs: Long, deviceNowEpochMs: Long, clockOffsetMs: Long = 0L): Long =
        (unlockAtEpochMs - serverNow(deviceNowEpochMs, clockOffsetMs)).coerceAtLeast(0L)
}
