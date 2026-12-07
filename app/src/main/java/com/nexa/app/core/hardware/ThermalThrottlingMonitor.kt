package com.nexa.app.core.hardware

import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager

/**
 * Monitors hardware temperature via the Android PowerManager Thermal API (Scenario 15).
 * Detects severe thermal escalation during sustained heavy crypto & radio usage,
 * signaling the streaming engine to inject backoff delays and cut transfer rates by 50%.
 */
class ThermalThrottlingMonitor(context: Context) {

    private var isThrottled = false
    private var thermalStatus = 0

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                powerManager?.addThermalStatusListener { status ->
                    thermalStatus = status
                    isThrottled = when (status) {
                        PowerManager.THERMAL_STATUS_SEVERE,
                        PowerManager.THERMAL_STATUS_CRITICAL,
                        PowerManager.THERMAL_STATUS_EMERGENCY,
                        PowerManager.THERMAL_STATUS_SHUTDOWN -> true
                        else -> false
                    }
                }
            } catch (ignored: Exception) {
                isThrottled = false
            }
        }
    }

    fun isThrottlingRequired(): Boolean = isThrottled

    fun getThermalStatus(): Int = thermalStatus

    // ---- Scenario 27: battery-aware gentle transfer ----

    private val appContext: Context = context.applicationContext

    fun currentSnapshot(): TransferPowerPolicy.Snapshot {
        var percent = 100
        var charging = true
        var powerSave = false
        try {
            val batteryManager = appContext.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            percent = batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 } ?: 100
            charging = batteryManager?.isCharging ?: true
            val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            powerSave = powerManager?.isPowerSaveMode ?: false
        } catch (ignored: Exception) {
            // unit tests / restricted profiles: assume a healthy device
        }
        return TransferPowerPolicy.Snapshot(
            batteryPercent = percent,
            isCharging = charging,
            thermalStatus = thermalStatus,
            isPowerSaveMode = powerSave
        )
    }

    fun isGentleMode(): Boolean = TransferPowerPolicy.isGentleMode(currentSnapshot())

    fun statusPill(): String? = TransferPowerPolicy.statusPill(currentSnapshot())

    fun effectiveChunkSize(requestedChunkSize: Int): Int =
        TransferPowerPolicy.effectiveChunkSize(requestedChunkSize, currentSnapshot())

    fun interChunkDelayMs(): Long = TransferPowerPolicy.interChunkDelayMs(currentSnapshot())

    // Visible for testing
    fun setThrottledForTesting(throttled: Boolean) {
        isThrottled = throttled
    }
}
