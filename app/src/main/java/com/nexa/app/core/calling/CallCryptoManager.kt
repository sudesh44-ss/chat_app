package com.nexa.app.core.calling

import com.nexa.app.core.crypto.Ed25519Signer
import com.nexa.app.core.crypto.X3dhHandshakeEngine
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Manages zero-ratchet-disruption key derivation, Ed25519 DTLS fingerprint signatures,
 * and deterministic 4-Emoji safety verification codes for E2EE voice and video calls.
 */
object CallCryptoManager {

    private val EMOJI_ALPHABET = listOf(
        "🍎", "🍋", "🍇", "🍉", "🍒", "🍓", "🍑", "🍍",
        "🥥", "🥝", "🥑", "🌽", "🥕", "🌸", "🌺", "🌻",
        "🌼", "⭐", "🌙", "⚡", "🔥", "🌈", "☀️", "💧",
        "🌊", "🦁", "🐯", "🐻", "🐼", "🐨", "🦊", "🐰",
        "🐱", "🐶", "🐵", "🦄", "🦅", "🦉", "🦋", "🐬",
        "🐳", "🐘", "🦒", "🦓", "🎸", "🎨", "🚀", "🛸",
        "⛵", "🚗", "🚲", "⚓", "💎", "🔔", "🔑", "🏆",
        "🎯", "🛡️", "🔮", "🪄", "🧩", "🎈", "🎁", "🎉"
    )

    /**
     * Derives a dedicated 32-byte Call Media Key from the Double Ratchet Root Key
     * using HKDF-SHA256 (RFC 5869).
     *
     * Crucially, this does NOT advance sender or receiver sequence numbers, preserving
     * asynchronous chat ratchet state completely intact.
     */
    fun deriveCallMediaKey(sessionRootKey: ByteArray, callId: String): ByteArray {
        require(sessionRootKey.isNotEmpty()) { "Session root key must not be empty" }
        require(callId.isNotBlank()) { "callId must not be blank" }

        val info = "NexaCallMedia:$callId".toByteArray(StandardCharsets.UTF_8)
        return X3dhHandshakeEngine.hkdfExtractAndExpand(
            salt = ByteArray(0),
            ikm = sessionRootKey,
            info = info,
            length = 32
        )
    }

    /**
     * Signs the local WebRTC DTLS fingerprint with the user's Ed25519 Identity Key.
     */
    fun signDtlsFingerprint(dtlsFingerprint: String, privateKeySeed: ByteArray): String {
        require(privateKeySeed.size == 32) { "Ed25519 private key seed must be 32 bytes" }
        val canonical = dtlsFingerprint.trim().uppercase().toByteArray(StandardCharsets.UTF_8)
        val signature = Ed25519Signer.sign(canonical, privateKeySeed)
        return toHex(signature)
    }

    /**
     * Verifies the remote peer's WebRTC DTLS fingerprint signature against their Ed25519 Public Key.
     * Prevents any active Man-In-The-Middle (MITM) relay attack on WebRTC DTLS-SRTP.
     */
    fun verifyDtlsFingerprint(
        dtlsFingerprint: String,
        signatureHex: String,
        peerPublicKeyBytes: ByteArray
    ): Boolean {
        if (dtlsFingerprint.isBlank() || signatureHex.isBlank() || peerPublicKeyBytes.size != 32) {
            return false
        }
        return try {
            val canonical = dtlsFingerprint.trim().uppercase().toByteArray(StandardCharsets.UTF_8)
            val signature = fromHex(signatureHex)
            Ed25519Signer.verify(canonical, signature, peerPublicKeyBytes)
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Computes a deterministic 4-Emoji safety verification code from:
     * SHA-256(callerPubKey || calleePubKey || callMediaKey)
     *
     * Both callers will see the exact same 4 emojis on their screen, guaranteeing E2EE verification.
     */
    fun deriveSafetyVerificationCode(
        callerPubKey: ByteArray,
        calleePubKey: ByteArray,
        callMediaKey: ByteArray
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(callerPubKey)
        digest.update(calleePubKey)
        digest.update(callMediaKey)
        val hash = digest.digest()

        val idx0 = (hash[0].toInt() and 0xFF) % EMOJI_ALPHABET.size
        val idx1 = (hash[1].toInt() and 0xFF) % EMOJI_ALPHABET.size
        val idx2 = (hash[2].toInt() and 0xFF) % EMOJI_ALPHABET.size
        val idx3 = (hash[3].toInt() and 0xFF) % EMOJI_ALPHABET.size

        return "${EMOJI_ALPHABET[idx0]} ${EMOJI_ALPHABET[idx1]} ${EMOJI_ALPHABET[idx2]} ${EMOJI_ALPHABET[idx3]}"
    }

    private fun toHex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            sb.append(String.format("%02x", b))
        }
        return sb.toString()
    }

    private fun fromHex(hex: String): ByteArray {
        val clean = hex.trim()
        val len = clean.length
        val data = ByteArray(len / 2)
        var i = 0
        while (i < len) {
            data[i / 2] = ((Character.digit(clean[i], 16) shl 4) +
                    Character.digit(clean[i + 1], 16)).toByte()
            i += 2
        }
        return data
    }
}
