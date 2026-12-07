package com.nexa.app.data.remote.sms

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.nexa.app.NexaApplication
import com.nexa.app.domain.model.MessageStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Receives `SmsManager` `SENT` and `DELIVERED` PendingIntent callbacks and monotonically advances
 * the outgoing SMS bubble delivery ticks (`🕒 PENDING` -> `✓ SENT` -> `✓✓ DELIVERED`).
 */
class NexaSmsStatusReceiver : BroadcastReceiver() {

    private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onReceive(context: Context, intent: Intent) {
        val packetId = intent.getStringExtra(NexaDataSmsSender.EXTRA_PACKET_ID) ?: return
        val resultCode = resultCode
        val action = intent.action ?: return

        val pendingResult = goAsync()
        receiverScope.launch {
            try {
                val app = context.applicationContext as? NexaApplication ?: return@launch
                val dao = app.database.messageDao()
                when (action) {
                    NexaDataSmsSender.ACTION_DATA_SMS_SENT -> {
                        if (resultCode == Activity.RESULT_OK) {
                            dao.updateMessageStatusMonotonic(
                                packetId,
                                MessageStatus.SENT.name,
                                MessageStatus.monotonicRank(MessageStatus.SENT)
                            )
                            runCatching { app.smsFallbackRepository.markSentUnconfirmed(packetId) }
                            Log.d(TAG, "SMS carrier accepted packet $packetId -> SENT (✓)")
                        } else {
                            val fellBackToMesh = runCatching {
                                app.chatRepository.fallbackAutoSmsFailureToMesh(packetId)
                            }.getOrDefault(false)
                            if (fellBackToMesh) {
                                Log.w(
                                    TAG,
                                    "Auto SMS carrier failure (resultCode=$resultCode) for $packetId -> fell back to DTN Mesh"
                                )
                            } else {
                                val currentStatus = dao.getMessageByPacketId(packetId)?.status
                                if (currentStatus == MessageStatus.PENDING.name) {
                                    dao.updateMessageStatus(packetId, MessageStatus.FAILED.name)
                                }
                                runCatching {
                                    app.smsFallbackRepository.markFailed(
                                        packetId,
                                        "CARRIER_SEND_ERROR_$resultCode",
                                        "Carrier SMS failed with result code $resultCode"
                                    )
                                }
                                Log.w(TAG, "SMS carrier send failed for packet $packetId (resultCode=$resultCode)")
                            }
                        }
                    }
                    NexaDataSmsSender.ACTION_SMS_DELIVERED -> {
                        if (resultCode == Activity.RESULT_OK) {
                            dao.updateMessageStatusMonotonic(
                                packetId,
                                MessageStatus.DELIVERED.name,
                                MessageStatus.monotonicRank(MessageStatus.DELIVERED)
                            )
                            Log.d(TAG, "SMS handset delivered packet $packetId -> DELIVERED (✓✓)")
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed handling SMS status broadcast for $packetId: ${e.message}")
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "NexaSmsStatusReceiver"
    }
}
