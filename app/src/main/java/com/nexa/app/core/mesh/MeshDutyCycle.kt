package com.nexa.app.core.mesh

/**
 * #34 — Nearby Mesh battery duty-cycle.
 *
 * With 5–10 NEXA phones nearby, continuous BLE/Wi-Fi Direct advertising and scanning drains
 * batteries and causes discovery storms. Radios run in a burst cycle: 3 s scanning/advertising,
 * 7 s sleeping, with a per-device phase offset so two phones do not always sleep at the same time.
 */
object MeshDutyCycle {

    const val SCAN_WINDOW_MS = 3_000L
    const val SLEEP_WINDOW_MS = 7_000L
    val CYCLE_MS: Long = SCAN_WINDOW_MS + SLEEP_WINDOW_MS

    /** Deterministic per-device phase so neighbours interleave instead of colliding. */
    fun phaseOffsetFor(deviceSeed: String): Long {
        if (deviceSeed.isBlank()) return 0L
        val hash = deviceSeed.fold(0L) { acc, ch -> (acc * 31 + ch.code) and 0x7FFFFFFF }
        return hash % CYCLE_MS
    }

    fun isScanWindow(elapsedMs: Long, phaseOffsetMs: Long = 0L): Boolean {
        val position = Math.floorMod(elapsedMs + phaseOffsetMs, CYCLE_MS)
        return position < SCAN_WINDOW_MS
    }

    /** Milliseconds until the next scan window opens (0 when already scanning). */
    fun msUntilNextScan(elapsedMs: Long, phaseOffsetMs: Long = 0L): Long {
        val position = Math.floorMod(elapsedMs + phaseOffsetMs, CYCLE_MS)
        return if (position < SCAN_WINDOW_MS) 0L else CYCLE_MS - position
    }

    /** Air-time fraction, useful for telemetry assertions (must stay <= 0.35). */
    fun scanDutyFraction(): Double = SCAN_WINDOW_MS.toDouble() / CYCLE_MS.toDouble()
}
