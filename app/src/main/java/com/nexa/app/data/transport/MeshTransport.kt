package com.nexa.app.data.transport

import com.nexa.app.core.dtn.DtnEnvelope
import com.nexa.app.core.transport.TransportPayloadGuard
import com.nexa.app.core.transport.TransportWirePayload
import com.nexa.app.domain.repository.DtnRepository
import java.util.Random

/**
 * Nearby DTN Mesh (Bluetooth / Wi-Fi) store-carry-forward transport.
 *
 * HARD LOCK: text-only. Any file/media payload is rejected with
 * [com.nexa.app.core.transport.NonTextPayloadRejectedException] before a DTN envelope is created,
 * so files can never leak onto the mesh even if `TransportRouteMode.MESH` is selected.
 */
class MeshTransport(
    private val dtnRepository: DtnRepository
) {
    suspend fun broadcastDtnEnvelope(blindTokenHex: String, payload: TransportWirePayload): Boolean {
        TransportPayloadGuard.requireTextOnly("Nearby Mesh", payload)
        val envId = ByteArray(16).also { Random().nextBytes(it) }
        val tokenBytes = fromHex(blindTokenHex.padEnd(32, '0').take(32))
        val envelope = DtnEnvelope.createNew(
            blindToken = tokenBytes,
            encryptedPayload = payload.wireBytes
        )
        return dtnRepository.ingestInboundEnvelope(envelope)
    }

    private fun fromHex(hex: String): ByteArray {
        val len = hex.length
        val data = ByteArray(len / 2)
        var i = 0
        while (i < len) {
            data[i / 2] = ((Character.digit(hex[i], 16) shl 4) + Character.digit(hex[i + 1], 16)).toByte()
            i += 2
        }
        return data
    }
}
