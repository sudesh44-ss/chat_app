package com.nexa.app.core.security

import android.content.Context
import android.content.SharedPreferences
import java.security.MessageDigest

/**
 * Deterministic Signal-style 60-digit Safety Number generator, QR verification helper,
 * and key-change alert detector.
 */
object SafetyNumberEngine {

    private const val PREFS_NAME = "nexa_safety_numbers_prefs"
    private const val KEY_HASH_PREFIX = "peer_key_hash_"
    private const val KEY_VERIFIED_PREFIX = "peer_verified_"
    private const val ITERATIONS = 1024

    /**
     * Generates a deterministic 60-digit numeric safety number shared identically by both peers
     * (lexicographically ordered by NX-ID so Alice & Bob compute the exact same digits).
     */
    fun compute60DigitSafetyNumber(
        localNxId: String,
        localPublicKeyHex: String,
        remoteNxId: String,
        remotePublicKeyHex: String
    ): String {
        val left = if (localNxId <= remoteNxId) {
            "${localNxId.trim()}:${localPublicKeyHex.trim().lowercase()}"
        } else {
            "${remoteNxId.trim()}:${remotePublicKeyHex.trim().lowercase()}"
        }
        val right = if (localNxId <= remoteNxId) {
            "${remoteNxId.trim()}:${remotePublicKeyHex.trim().lowercase()}"
        } else {
            "${localNxId.trim()}:${localPublicKeyHex.trim().lowercase()}"
        }

        val leftDigits = derive30Digits("NXSN_V1:$left")
        val rightDigits = derive30Digits("NXSN_V1:$right")
        return leftDigits + rightDigits
    }

    /** Formats a 60-digit safety number into 12 groups of 5 digits for easy visual comparison. */
    fun formatGridGroups(raw60Digits: String): List<String> {
        val clean = raw60Digits.filter { it.isDigit() }.padEnd(60, '0').take(60)
        return (0 until 12).map { idx -> clean.substring(idx * 5, (idx + 1) * 5) }
    }

    /** Compact 16-digit pill fingerprint used in chat banners. */
    fun shortFingerprint(raw60Digits: String): String {
        val clean = raw60Digits.filter { it.isDigit() }.padEnd(16, '0')
        return "${clean.substring(0, 4)}-${clean.substring(4, 8)}-${clean.substring(8, 12)}-${clean.substring(12, 16)}"
    }

    fun encodeQrPayload(
        safetyNumber60: String,
        localNxId: String,
        remoteNxId: String
    ): String {
        val sorted = listOf(localNxId.trim(), remoteNxId.trim()).sorted().joinToString(":")
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("NXSN_QR:$sorted:$safetyNumber60".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(16)
        return "NXSN1:$safetyNumber60:$digest"
    }

    fun verifyScannedQrPayload(scannedText: String, expectedSafetyNumber60: String): Boolean {
        val trimmed = scannedText.trim()
        val expectedClean = expectedSafetyNumber60.filter { it.isDigit() }
        if (trimmed == expectedClean) return true
        if (!trimmed.startsWith("NXSN1:")) return false
        val parts = trimmed.split(":")
        return parts.size >= 2 && parts[1].filter { it.isDigit() } == expectedClean
    }

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isVerified(prefs: SharedPreferences, peerNxId: String): Boolean =
        prefs.getBoolean(KEY_VERIFIED_PREFIX + peerNxId, false)

    fun setVerified(prefs: SharedPreferences, peerNxId: String, verified: Boolean, currentPubKeyHex: String? = null) {
        prefs.edit().apply {
            putBoolean(KEY_VERIFIED_PREFIX + peerNxId, verified)
            if (!currentPubKeyHex.isNullOrBlank()) {
                putString(KEY_HASH_PREFIX + peerNxId, currentPubKeyHex.trim().lowercase())
            }
            apply()
        }
    }

    /**
     * Checks whether a peer's identity/public key changed since last observation.
     * When a change is detected, resets verified badge and emits a live [SafetyNumberUpdate] alert.
     */
    fun detectKeyChangeAndNotify(
        prefs: SharedPreferences,
        localNxId: String,
        localPubKeyHex: String,
        peerNxId: String,
        peerName: String,
        newRemotePubKeyHex: String
    ): Boolean {
        val cleanNew = newRemotePubKeyHex.trim().lowercase()
        if (cleanNew.isBlank() || peerNxId.isBlank()) return false
        val prev = prefs.getString(KEY_HASH_PREFIX + peerNxId, null)
        if (prev.isNullOrBlank()) {
            prefs.edit().putString(KEY_HASH_PREFIX + peerNxId, cleanNew).apply()
            return false
        }
        if (prev == cleanNew) return false

        // Key rotated! Clear verified marker, store new hash, and emit inline alert.
        prefs.edit()
            .putString(KEY_HASH_PREFIX + peerNxId, cleanNew)
            .putBoolean(KEY_VERIFIED_PREFIX + peerNxId, false)
            .apply()

        val full60 = compute60DigitSafetyNumber(localNxId, localPubKeyHex, peerNxId, cleanNew)
        val fp = shortFingerprint(full60)
        val display = peerName.ifBlank { peerNxId }
        SafetyNumberEvents.emit(
            SafetyNumberUpdate(
                peerNxId = peerNxId,
                fingerprint = fp,
                reason = "$display's safety number changed · Tap to verify"
            )
        )
        return true
    }

    private fun derive30Digits(seed: String): String {
        val md = MessageDigest.getInstance("SHA-512")
        var current = seed.toByteArray(Charsets.UTF_8)
        repeat(ITERATIONS) {
            md.reset()
            md.update(current)
            current = md.digest()
        }
        val sb = StringBuilder(30)
        // Extract 6 chunks of 5 bytes each -> 5-digit decimal block modulo 100000
        for (i in 0 until 6) {
            val offset = i * 5
            val v = ((current[offset].toLong() and 0xFFL) shl 32) or
                ((current[offset + 1].toLong() and 0xFFL) shl 24) or
                ((current[offset + 2].toLong() and 0xFFL) shl 16) or
                ((current[offset + 3].toLong() and 0xFFL) shl 8) or
                (current[offset + 4].toLong() and 0xFFL)
            val block = (v % 100_000L).toInt()
            sb.append(block.toString().padStart(5, '0'))
        }
        return sb.toString()
    }
}
