package com.nexa.app.data.transport

import com.nexa.app.core.transport.TransportPayloadGuard
import com.nexa.app.core.transport.TransportWirePayload
import com.nexa.app.data.remote.sms.NexaDataSmsSender

/**
 * Carrier binary Data SMS transport.
 *
 * HARD LOCK: text-only. Any file/media payload (Image, Video <= 100 MB, Voice Note, Audio, PDF,
 * Document, Archive, any other file) is rejected with [com.nexa.app.core.transport.NonTextPayloadRejectedException]
 * before touching `SmsManager`; those payloads must use the Internet pipeline.
 */
class SmsTransport(
    private val dataSmsSender: NexaDataSmsSender
) {
    suspend fun sendDataSms(recipientPhone: String, payload: TransportWirePayload): Boolean {
        TransportPayloadGuard.requireTextOnly("Carrier Data SMS", payload)
        val messageId = System.currentTimeMillis()
        val result = dataSmsSender.sendDataSms(
            destinationPhone = recipientPhone,
            messageId = messageId,
            encryptedPayload = payload.wireBytes
        )
        return result.isSuccess
    }
}
