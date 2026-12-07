package com.nexa.app.data.remote.sms

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SmsManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.nexa.app.core.sms.SmsConstants
import com.nexa.app.core.sms.SmsPayloadCodec

/**
 * Outbound Data SMS Dispatcher.
 * Transmits binary WAP-push/PDU packets over Port 8901 using SmsManager.sendDataMessage().
 * Strictly ensures packets do not exceed 133 bytes so they never fragment at the telecom layer.
 */
class NexaDataSmsSender(
    private val context: Context,
    /** Scenario 24: active SIM subscription ids; empty on builds without READ_PHONE_STATE. */
    private val subscriptionIdsProvider: () -> List<Int> = { emptyList() },
    private val preferredSubscriptionIdProvider: () -> Int? = { null }
) {

    /**
     * Scenario 24 — dual-SIM failover: try the preferred SIM first, then the remaining active SIMs.
     * Returns the subscription id that dispatched, or null when the system default was used.
     */
    private fun dispatchWithSimFailover(description: String, block: (SmsManager) -> Unit): Int? {
        val candidates = buildList {
            preferredSubscriptionIdProvider()?.let(::add)
            addAll(subscriptionIdsProvider())
        }.distinct()
        if (candidates.isEmpty()) {
            block(getSmsManager())
            return null
        }
        var lastError: Exception? = null
        val tried = mutableSetOf<Int>()
        while (true) {
            val subscriptionId = com.nexa.app.core.sms.SmsSendFailover.nextSubscription(
                availableSubscriptionIds = candidates,
                triedSubscriptionIds = tried
            ) ?: break
            tried.add(subscriptionId)
            try {
                block(getSmsManagerForSubscriptionId(subscriptionId))
                return subscriptionId
            } catch (e: Exception) {
                lastError = e
                Log.w(TAG, "$description failed on SIM $subscriptionId, trying next SIM", e)
            }
        }
        throw lastError ?: IllegalStateException("No SIM available for $description")
    }

    @Suppress("DEPRECATION")
    private fun getSmsManagerForSubscriptionId(subscriptionId: Int): SmsManager {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(SmsManager::class.java).createForSubscriptionId(subscriptionId)
        } else {
            SmsManager.getDefault()
        }
    }

    /**
     * Determines whether binary Data SMS on Port 8901 is operational on this device.
     * Always returns false on production builds where SEND_SMS and RECEIVE_SMS
     * permissions are omitted for Google Play Protect and ECM anti-fraud compliance.
     */
    fun isSupported(): Boolean {
        val hasPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.SEND_SMS
        ) == PackageManager.PERMISSION_GRANTED
        return hasPermission
    }

    /**
     * Sends a chunked binary payload to [destinationPhone] over Port 8901.
     * @param destinationPhone E.164 formatted phone number (e.g., +919876543210)
     * @param messageId Unique numeric identifier for chunk reassembly
     * @param encryptedPayload Full ChaCha20-Poly1305 encrypted byte array
     * @param packetId Optional UUID packet identifier for delivery tracking
     * @return Result indicating number of SMS chunks dispatched
     */
    fun sendDataSms(
        destinationPhone: String,
        messageId: Long,
        encryptedPayload: ByteArray,
        packetId: String? = null
    ): Result<Int> {
        if (!isSupported()) {
            Log.w(TAG, "Data SMS transport blocked: SEND_SMS permission is omitted in this build for security compliance")
            return Result.failure(
                UnsupportedOperationException(
                    "Data SMS transport is disabled in this build for Google Play Protect compliance. Please use Internet or DTN Mesh."
                )
            )
        }

        val cleanedPhone = destinationPhone.trim()
        if (cleanedPhone.isBlank()) {
            return Result.failure(IllegalArgumentException("Destination phone number cannot be blank"))
        }

        return try {
            val smsManager = getSmsManager()
            val chunks = SmsPayloadCodec.chunkPayload(messageId, encryptedPayload)

            Log.d(TAG, "Dispatching ${chunks.size} Data SMS chunk(s) to $cleanedPhone on port ${SmsConstants.DATA_SMS_PORT}")

            chunks.forEachIndexed { index, chunkBytes ->
                val sentPendingIntent = packetId?.let { pid ->
                    val intent = Intent(ACTION_DATA_SMS_SENT).apply {
                        setPackage(context.packageName)
                        putExtra(EXTRA_PACKET_ID, pid)
                        putExtra(EXTRA_CHUNK_INDEX, index)
                        putExtra(EXTRA_TOTAL_CHUNKS, chunks.size)
                    }
                    val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    } else {
                        PendingIntent.FLAG_UPDATE_CURRENT
                    }
                    PendingIntent.getBroadcast(
                        context,
                        (messageId xor index.toLong()).toInt(),
                        intent,
                        flags
                    )
                }

                smsManager.sendDataMessage(
                    cleanedPhone,
                    null,
                    SmsConstants.DATA_SMS_PORT,
                    chunkBytes,
                    sentPendingIntent,
                    buildDeliveryPendingIntent(cleanedPhone, packetId, index, chunks.size)
                )
            }

            Result.success(chunks.size)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to dispatch Data SMS to $cleanedPhone", e)
            Result.failure(e)
        }
    }

    /**
     * Dispatches compact `NX1:` E2EE text SMS segments via Android `SmsManager`
     * with `SENT` and `DELIVERED` `PendingIntent` status callbacks that advance bubble ticks (`🕒 -> ✓ -> ✓✓`).
     */
    fun sendEncryptedTextSms(
        destinationPhone: String,
        nx1Segments: List<String>,
        packetId: String
    ): Result<Int> {
        if (!isSupported()) {
            return Result.failure(
                UnsupportedOperationException("SEND_SMS runtime permission is required to dispatch SMS")
            )
        }
        val cleanedPhone = destinationPhone.trim()
        if (cleanedPhone.isBlank() || nx1Segments.isEmpty()) {
            return Result.failure(IllegalArgumentException("Destination phone and SMS payload cannot be blank"))
        }

        return try {
            val total = nx1Segments.size
            // Scenario 24: if the default SIM has no balance/service, retry on the other active SIM.
            val usedSubscription = dispatchWithSimFailover("NX1 text SMS") { smsManager ->
                if (total == 1) {
                    smsManager.sendTextMessage(
                        cleanedPhone,
                        null,
                        nx1Segments[0],
                        buildSentPendingIntent(packetId, 0, 1),
                        buildDeliveryPendingIntent(cleanedPhone, packetId, 0, 1)
                    )
                } else {
                    val sentIntents = ArrayList<PendingIntent>(total)
                    val deliveryIntents = ArrayList<PendingIntent>(total)
                    for (i in 0 until total) {
                        buildSentPendingIntent(packetId, i, total)?.let { sentIntents.add(it) }
                        buildDeliveryPendingIntent(cleanedPhone, packetId, i, total)?.let { deliveryIntents.add(it) }
                    }
                    smsManager.sendMultipartTextMessage(
                        cleanedPhone,
                        null,
                        ArrayList(nx1Segments),
                        sentIntents,
                        deliveryIntents
                    )
                }
            }
            Log.d(TAG, "Dispatched $total NX1 E2EE SMS part(s) to $cleanedPhone (packet=$packetId, sim=${usedSubscription ?: "default"})")
            Result.success(total)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to dispatch encrypted text SMS to $cleanedPhone", e)
            Result.failure(e)
        }
    }

    private fun buildSentPendingIntent(packetId: String?, index: Int, total: Int): PendingIntent? {
        val pid = packetId ?: return null
        val intent = Intent(context, NexaSmsStatusReceiver::class.java).apply {
            action = ACTION_DATA_SMS_SENT
            putExtra(EXTRA_PACKET_ID, pid)
            putExtra(EXTRA_CHUNK_INDEX, index)
            putExtra(EXTRA_TOTAL_CHUNKS, total)
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val reqCode = ((pid.hashCode().toLong() shl 8) xor index.toLong()).toInt()
        return PendingIntent.getBroadcast(context, reqCode, intent, flags)
    }

    private fun buildDeliveryPendingIntent(
        phone: String,
        packetId: String?,
        index: Int,
        total: Int
    ): PendingIntent? {
        val pid = packetId ?: return null
        val intent = Intent(context, NexaSmsStatusReceiver::class.java).apply {
            action = ACTION_SMS_DELIVERED
            putExtra(EXTRA_PACKET_ID, pid)
            putExtra(EXTRA_DESTINATION_PHONE, phone)
            putExtra(EXTRA_CHUNK_INDEX, index)
            putExtra(EXTRA_TOTAL_CHUNKS, total)
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val reqCode = ((pid.hashCode().toLong() shl 8) xor index.toLong() xor 0x5555L).toInt()
        return PendingIntent.getBroadcast(context, reqCode, intent, flags)
    }

    @Suppress("DEPRECATION")
    private fun getSmsManager(): SmsManager {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(SmsManager::class.java)
        } else {
            SmsManager.getDefault()
        }
    }

    companion object {
        private const val TAG = "NexaDataSmsSender"
        const val ACTION_DATA_SMS_SENT = "com.nexa.app.action.DATA_SMS_SENT"
        const val ACTION_SMS_DELIVERED = "com.nexa.app.action.SMS_DELIVERED"
        const val EXTRA_PACKET_ID = "extra_packet_id"
        const val EXTRA_DESTINATION_PHONE = "extra_destination_phone"
        const val EXTRA_CHUNK_INDEX = "extra_chunk_index"
        const val EXTRA_TOTAL_CHUNKS = "extra_total_chunks"
    }
}
