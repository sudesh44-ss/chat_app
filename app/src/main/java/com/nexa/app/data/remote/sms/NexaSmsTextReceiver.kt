package com.nexa.app.data.remote.sms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.util.Log
import com.nexa.app.NexaApplication
import com.nexa.app.core.sms.nx1.Nx1Codec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Intercepts incoming carrier SMS (`SMS_RECEIVED`) carrying `NX1:` E2EE payloads,
 * authenticates and decrypts them via `SmsFallbackRepository`, and inserts into the
 * recipient's encrypted chat timeline cleanly.
 */
class NexaSmsTextReceiver : BroadcastReceiver() {

    private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (messages.isNullOrEmpty()) return

        // Concatenate multipart SMS bodies grouped by originating phone address
        val groupedBySender = linkedMapOf<String, StringBuilder>()
        for (msg in messages) {
            val sender = msg.originatingAddress?.trim().orEmpty()
            val body = msg.messageBody ?: continue
            if (sender.isNotBlank() && body.isNotEmpty()) {
                groupedBySender.getOrPut(sender) { StringBuilder() }.append(body)
            }
        }

        val nx1Entries = groupedBySender.mapValues { it.value.toString().trim() }
            .filterValues { body -> body.startsWith(NX1_PREFIX, ignoreCase = false) || Nx1Codec.extractTokens(body).isNotEmpty() }

        if (nx1Entries.isEmpty()) return

        val pendingResult = goAsync()
        receiverScope.launch {
            try {
                val app = context.applicationContext as? NexaApplication ?: return@launch
                for ((senderPhone, rawText) in nx1Entries) {
                    val outcome = app.smsFallbackRepository.importBody(senderPhone, rawText)
                    Log.d(TAG, "Processed inbound NX1 E2EE SMS from $senderPhone -> $outcome")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error ingesting inbound NX1 SMS", e)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "NexaSmsTextReceiver"
        const val NX1_PREFIX = "NX1:"
    }
}
