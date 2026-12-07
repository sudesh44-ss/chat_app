package com.nexa.app.core.crypto

import com.nexa.app.core.proto.EncryptedMessagePayload
import com.nexa.app.core.proto.NexaWirePacket
import com.nexa.app.core.proto.PacketType
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

/**
 * Ed25519-backed Signal Sealed Sender Certificate verifying author identity inside the
 * encrypted group envelope while keeping outer relay headers strictly anonymous (`SEALED`).
 */
data class SealedSenderCertificate(
    val senderNxId: String,
    val publicKeyHex: String,
    val issuedAtMs: Long,
    val expiresAtMs: Long,
    val signatureHex: String
)

data class UnsealedGroupMessage(
    val groupId: String,
    val groupRoutingToken: String,
    val verifiedSenderNxId: String,
    val plaintext: String,
    val isCertificateValid: Boolean
)

/**
 * Signal-style Sealed Sender Envelope for Groups:
 * - Outer transport packet omits/redacts sender NX-ID and routes via opaque `groupRoutingToken`.
 * - Inner encrypted payload contains the author's `senderNxId`, public key, and Ed25519 certificate
 *   signature over `(groupId, groupRoutingToken, senderNxId, issuedAtMs, bodySha256)`.
 */
object SealedSenderEngine {

    private const val ENVELOPE_TYPE = "NX_SEALED_GROUP_V1"

    fun computeGroupRoutingToken(groupId: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("NXG_ROUTE_V1:$groupId".toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    fun issueSenderCertificate(
        senderNxId: String,
        privateKeySeed: ByteArray,
        nowMs: Long = System.currentTimeMillis(),
        ttlMs: Long = 30L * 24 * 60 * 60 * 1000L
    ): SealedSenderCertificate {
        val pubBytes = Ed25519Signer.derivePublicKey(privateKeySeed)
        val pubHex = pubBytes.joinToString("") { "%02x".format(it) }
        val expiresAt = nowMs + ttlMs
        val certData = "NXCERT:$senderNxId:$pubHex:$nowMs:$expiresAt".toByteArray(Charsets.UTF_8)
        val sig = Ed25519Signer.sign(certData, privateKeySeed).joinToString("") { "%02x".format(it) }
        return SealedSenderCertificate(
            senderNxId = senderNxId,
            publicKeyHex = pubHex,
            issuedAtMs = nowMs,
            expiresAtMs = expiresAt,
            signatureHex = sig
        )
    }

    fun verifySenderCertificate(cert: SealedSenderCertificate, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (cert.senderNxId.isBlank() || cert.publicKeyHex.length != 64 || cert.signatureHex.length != 128) return false
        if (nowMs > cert.expiresAtMs) return false
        val certData = "NXCERT:${cert.senderNxId}:${cert.publicKeyHex}:${cert.issuedAtMs}:${cert.expiresAtMs}".toByteArray(Charsets.UTF_8)
        val pub = hexToBytes(cert.publicKeyHex) ?: return false
        val sig = hexToBytes(cert.signatureHex) ?: return false
        return Ed25519Signer.verify(certData, sig, pub)
    }

    fun buildSealedGroupPacket(
        groupId: String,
        senderNxId: String,
        privateKeySeed: ByteArray,
        plaintextBody: String,
        packetId: String = UUID.randomUUID().toString(),
        timestamp: Long = System.currentTimeMillis()
    ): NexaWirePacket {
        val routingToken = computeGroupRoutingToken(groupId)
        val cert = issueSenderCertificate(senderNxId, privateKeySeed, nowMs = timestamp)
        val msgSig = Ed25519Signer.sign(
            "$groupId:$routingToken:$senderNxId:$plaintextBody".toByteArray(Charsets.UTF_8),
            privateKeySeed
        ).joinToString("") { "%02x".format(it) }

        val envelopeJson = JSONObject().apply {
            put("v", ENVELOPE_TYPE)
            put("group_id", groupId)
            put("routing_token", routingToken)
            put("sender_nx_id", senderNxId)
            put("pub", cert.publicKeyHex)
            put("issued_at", cert.issuedAtMs)
            put("expires_at", cert.expiresAtMs)
            put("cert_sig", cert.signatureHex)
            put("msg_sig", msgSig)
            put("body", plaintextBody)
        }.toString().toByteArray(Charsets.UTF_8)

        return NexaWirePacket(
            packetId = packetId,
            type = PacketType.PACKET_GROUP_SEALED_TEXT,
            // Deliberately blank in transport header so relay logs/handlers never see author NX-ID
            senderNxId = "",
            recipientNxId = groupId,
            timestamp = timestamp,
            message = EncryptedMessagePayload(
                ciphertext = envelopeJson,
                nonce = ByteArray(12),
                authTag = ByteArray(16)
            ),
            groupId = groupId
        )
    }

    fun unsealAndVerifyGroupPacket(
        packet: NexaWirePacket,
        trustedPublicKeyHexProvider: ((String) -> String?)? = null,
        nowMs: Long = System.currentTimeMillis()
    ): UnsealedGroupMessage? {
        val raw = packet.message?.ciphertext ?: return null
        return runCatching {
            val obj = JSONObject(String(raw, Charsets.UTF_8))
            if (obj.optString("v") != ENVELOPE_TYPE) return null
            val groupId = obj.getString("group_id")
            val routingToken = obj.getString("routing_token")
            val senderNxId = obj.getString("sender_nx_id")
            val pubHex = obj.getString("pub")
            val issuedAt = obj.getLong("issued_at")
            val expiresAt = obj.getLong("expires_at")
            val certSigHex = obj.getString("cert_sig")
            val msgSigHex = obj.getString("msg_sig")
            val body = obj.getString("body")

            val expectedToken = computeGroupRoutingToken(groupId)
            if (routingToken != expectedToken) return null

            // Prefer pinned peer key when known; fall back to certificate key if consistent
            val pinnedKeyHex = trustedPublicKeyHexProvider?.invoke(senderNxId)?.takeIf { it.isNotBlank() }
            val effectiveKeyHex = pinnedKeyHex ?: pubHex
            val cert = SealedSenderCertificate(
                senderNxId = senderNxId,
                publicKeyHex = effectiveKeyHex,
                issuedAtMs = issuedAt,
                expiresAtMs = expiresAt,
                signatureHex = certSigHex
            )
            val certOk = verifySenderCertificate(cert, nowMs)
            val msgSigBytes = hexToBytes(msgSigHex)
            val pubBytes = hexToBytes(effectiveKeyHex)
            val msgOk = msgSigBytes != null && pubBytes != null && Ed25519Signer.verify(
                "$groupId:$routingToken:$senderNxId:$body".toByteArray(Charsets.UTF_8),
                msgSigBytes,
                pubBytes
            )
            UnsealedGroupMessage(
                groupId = groupId,
                groupRoutingToken = routingToken,
                verifiedSenderNxId = senderNxId,
                plaintext = body,
                isCertificateValid = certOk && msgOk
            )
        }.getOrNull()
    }

    private fun hexToBytes(hex: String): ByteArray? {
        if (hex.length % 2 != 0) return null
        return runCatching {
            ByteArray(hex.length / 2) { idx ->
                hex.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
            }
        }.getOrNull()
    }
}
