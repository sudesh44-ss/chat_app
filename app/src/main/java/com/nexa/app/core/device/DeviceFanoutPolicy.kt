package com.nexa.app.core.device

/**
 * #30 — Multi-device / linked-session fan-out.
 *
 * Every linked device gets its own device key pair. Small text packets are fanned out encrypted
 * per device; file transfers are uploaded once and the same R2 content-encryption key (CEK) is
 * delivered to each active device in its own E2EE envelope.
 */
object DeviceFanoutPolicy {

    data class LinkedDevice(
        val deviceId: String,
        val publicKeyHex: String,
        val isRevoked: Boolean = false
    )

    data class FanoutPlan(
        val textRecipients: List<String>,
        val cekRecipients: List<String>,
        val skippedRevoked: Int
    )

    fun activeDevices(devices: List<LinkedDevice>): List<LinkedDevice> = devices
        .filter { !it.isRevoked && it.deviceId.isNotBlank() && it.publicKeyHex.length >= 32 }
        .distinctBy { it.deviceId }

    /**
     * Text: one envelope per active device (cheap, and lets each device read independently).
     * Files: upload once, wrap the same CEK for every active device.
     */
    fun plan(devices: List<LinkedDevice>, isFileTransfer: Boolean): FanoutPlan {
        val active = activeDevices(devices)
        val skipped = devices.count { it.isRevoked }
        return if (isFileTransfer) {
            FanoutPlan(
                textRecipients = emptyList(),
                cekRecipients = active.map { it.deviceId },
                skippedRevoked = skipped
            )
        } else {
            FanoutPlan(
                textRecipients = active.map { it.deviceId },
                cekRecipients = emptyList(),
                skippedRevoked = skipped
            )
        }
    }

    /** Files are uploaded exactly once no matter how many devices are linked. */
    fun uploadsRequired(plan: FanoutPlan): Int = if (plan.cekRecipients.isEmpty()) 0 else 1
}
