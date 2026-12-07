package com.nexa.app.core.hardware

/**
 * #27 — Battery saver / thermal gentle-transfer policy.
 *
 * Thermal monitoring already exists ([ThermalThrottlingMonitor]); this adds the battery dimension
 * and the user-visible copy, so a 100 MB transfer on a 12% battery keeps flowing slowly instead of
 * dying or overheating.
 */
object TransferPowerPolicy {

    const val LOW_BATTERY_PERCENT = 15
    const val GENTLE_CHUNK_CAP_BYTES = 8 * 1024
    const val GENTLE_PILL_TEXT = "Battery saver active · Transferring gently"

    // PowerManager.THERMAL_STATUS_SEVERE == 3
    const val THERMAL_SEVERE = 3

    data class Snapshot(
        val batteryPercent: Int,
        val isCharging: Boolean,
        val thermalStatus: Int,
        val isPowerSaveMode: Boolean = false
    )

    fun isBatterySaverActive(snapshot: Snapshot): Boolean =
        !snapshot.isCharging && snapshot.batteryPercent in 0..LOW_BATTERY_PERCENT

    fun isThermallyThrottled(snapshot: Snapshot): Boolean = snapshot.thermalStatus >= THERMAL_SEVERE

    /** Gentle mode = low battery, OS power-saver or severe thermal. */
    fun isGentleMode(snapshot: Snapshot): Boolean =
        isBatterySaverActive(snapshot) || isThermallyThrottled(snapshot) || snapshot.isPowerSaveMode

    /** Never grow the chunk beyond the caller's adaptive size; gentle mode caps at 8 KB. */
    fun effectiveChunkSize(requestedChunkSize: Int, snapshot: Snapshot): Int {
        if (requestedChunkSize <= 0) return GENTLE_CHUNK_CAP_BYTES
        return if (isGentleMode(snapshot)) minOf(requestedChunkSize, GENTLE_CHUNK_CAP_BYTES) else requestedChunkSize
    }

    /** Extra delay inserted between chunks in gentle mode (0 when charging && cool). */
    fun interChunkDelayMs(snapshot: Snapshot): Long = when {
        isThermallyThrottled(snapshot) -> 250L
        isGentleMode(snapshot) -> 120L
        else -> 0L
    }

    fun statusPill(snapshot: Snapshot): String? = if (isGentleMode(snapshot)) GENTLE_PILL_TEXT else null
}
