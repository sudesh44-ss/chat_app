package com.nexa.app.core.time

/**
 * #23 — Device clock skew immunity.
 *
 * Users' phone clocks are frequently wrong (manual change, dead RTC after battery pull, wrong
 * timezone, VM/emulator drift). If we trust `System.currentTimeMillis()` for signing windows,
 * TTL expiry and bubble ordering, a 2-hour-wrong clock silently breaks messaging.
 *
 * We anchor to *server* time and advance with a monotonic clock (`System.nanoTime`), so the result
 * is immune to both wall-clock jumps and NTP corrections.
 */
class ClockOffsetEstimator(
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val monotonicMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val maxSaneOffsetMs: Long = 30L * 24 * 60 * 60 * 1000
) {
    private var anchorServerMs: Long = 0L
    private var anchorMonotonicMs: Long = 0L
    private var hasAnchor: Boolean = false

    var offsetMs: Long = 0L
        private set

    var sampleCount: Int = 0
        private set

    val isSynced: Boolean get() = hasAnchor

    /**
     * Feed a server timestamp. [serverEpochMs] is the server's wall clock; [roundTripMs] lets the
     * caller account for latency (server time is treated as the midpoint of the exchange).
     * @return true when the sample was accepted.
     */
    fun onServerTime(serverEpochMs: Long, roundTripMs: Long = 0L): Boolean {
        if (serverEpochMs <= 0L) return false
        val estimate = serverEpochMs - wallClock() + (roundTripMs / 2)
        if (estimate !in -maxSaneOffsetMs..maxSaneOffsetMs) return false

        anchorServerMs = serverEpochMs + (roundTripMs / 2)
        anchorMonotonicMs = monotonicMs()
        offsetMs = estimate
        hasAnchor = true
        sampleCount++
        return true
    }

    /** Server-corrected "now", safe even when the device clock is hours off. */
    fun serverNowMs(): Long =
        if (hasAnchor) anchorServerMs + (monotonicMs() - anchorMonotonicMs) else wallClock()

    /** Convert a device wall-clock timestamp (e.g. a stored bubble time) to server time. */
    fun deviceToServer(deviceEpochMs: Long): Long =
        if (hasAnchor) deviceEpochMs + offsetMs else deviceEpochMs
}

/** Process-wide corrected clock used for packet timestamps, TTL and bubble ordering. */
object NexaClock {
    private val estimator = ClockOffsetEstimator()

    fun updateFromServer(serverEpochMs: Long, roundTripMs: Long = 0L): Boolean =
        estimator.onServerTime(serverEpochMs, roundTripMs)

    fun nowMs(): Long = estimator.serverNowMs()

    fun deviceToServer(deviceEpochMs: Long): Long = estimator.deviceToServer(deviceEpochMs)

    val isSynced: Boolean get() = estimator.isSynced
}
