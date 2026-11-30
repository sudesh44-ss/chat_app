package com.nexa.app

import com.nexa.app.core.calling.CallCryptoManager
import com.nexa.app.core.crypto.Ed25519Signer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

class CallCryptoManagerUnitTests {

    private val random = SecureRandom()

    @Test
    fun `test call media key derivation is deterministic and produces 32 bytes`() {
        val rootKey = ByteArray(32).also { random.nextBytes(it) }
        val callId = "call_test_12345"

        val mediaKey1 = CallCryptoManager.deriveCallMediaKey(rootKey, callId)
        val mediaKey2 = CallCryptoManager.deriveCallMediaKey(rootKey, callId)

        assertEquals(32, mediaKey1.size)
        assertEquals(32, mediaKey2.size)
        assertTrue(mediaKey1.contentEquals(mediaKey2))

        // Different callId must produce distinct media key
        val mediaKey3 = CallCryptoManager.deriveCallMediaKey(rootKey, "call_test_67890")
        assertFalse(mediaKey1.contentEquals(mediaKey3))
    }

    @Test
    fun `test Ed25519 DTLS fingerprint signing and anti-MITM verification`() {
        val privKeySeed = ByteArray(32).also { random.nextBytes(it) }
        val pubKey = Ed25519Signer.derivePublicKey(privKeySeed)
        val dtlsFingerprint = "2A:1B:4C:5D:6E:7F:80:91:A2:B3:C4:D5:E6:F7:08:19:20:31:42:53:64:75:86:97:A8:B9:CA:DB:EC:FD:0E:1F"

        val signatureHex = CallCryptoManager.signDtlsFingerprint(dtlsFingerprint, privKeySeed)
        assertTrue(signatureHex.isNotBlank())

        // Authentic signature verification succeeds
        val isValid = CallCryptoManager.verifyDtlsFingerprint(dtlsFingerprint, signatureHex, pubKey)
        assertTrue(isValid)

        // Tampered fingerprint fails (defeats MITM tampering)
        val tamperedFingerprint = dtlsFingerprint.replace("2A", "FF")
        val isTamperedValid = CallCryptoManager.verifyDtlsFingerprint(tamperedFingerprint, signatureHex, pubKey)
        assertFalse(isTamperedValid)

        // Wrong peer public key fails
        val wrongPub = ByteArray(32).also { random.nextBytes(it) }
        val isWrongKeyValid = CallCryptoManager.verifyDtlsFingerprint(dtlsFingerprint, signatureHex, wrongPub)
        assertFalse(isWrongKeyValid)
    }

    @Test
    fun `test deterministic 4-Emoji safety verification code matches for both callers`() {
        val callerPub = ByteArray(32).also { random.nextBytes(it) }
        val calleePub = ByteArray(32).also { random.nextBytes(it) }
        val mediaKey = ByteArray(32).also { random.nextBytes(it) }

        val code1 = CallCryptoManager.deriveSafetyVerificationCode(callerPub, calleePub, mediaKey)
        val code2 = CallCryptoManager.deriveSafetyVerificationCode(callerPub, calleePub, mediaKey)

        assertEquals(code1, code2)

        // 4 emojis separated by spaces
        val parts = code1.split(" ")
        assertEquals(4, parts.size)
        parts.forEach { emoji ->
            assertTrue(emoji.isNotBlank())
        }

        // Altering key produces different emojis
        val alteredMediaKey = mediaKey.copyOf().also { it[0] = (it[0] + 1).toByte() }
        val alteredCode = CallCryptoManager.deriveSafetyVerificationCode(callerPub, calleePub, alteredMediaKey)
        assertNotEquals(code1, alteredCode)
    }
}
