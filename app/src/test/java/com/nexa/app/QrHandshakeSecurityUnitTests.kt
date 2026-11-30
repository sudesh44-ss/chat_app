package com.nexa.app

import com.google.crypto.tink.subtle.X25519
import com.nexa.app.core.crypto.Ed25519Signer
import com.nexa.app.core.qr.QrPayloadCodec
import com.nexa.app.core.qr.QrPeerPayload
import com.nexa.app.core.qr.QrSecurityValidator
import com.nexa.app.core.qr.QrValidationResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

/**
 * Comprehensive cryptographic unit tests for NEXA Identity Handshake QR code generation,
 * Ed25519 digital signature signing and verification, anti-tampering, 15-minute ephemeral anti-stalking,
 * and self-scan detection.
 */
class QrHandshakeSecurityUnitTests {

    private val secureRandom = SecureRandom()

    private fun generateEd25519KeyPair(): Pair<ByteArray, ByteArray> {
        val privKey = ByteArray(32).also { secureRandom.nextBytes(it) }
        val pubKey = Ed25519Signer.derivePublicKey(privKey)
        return privKey to pubKey
    }

    private fun generateX25519KeyPair(): Pair<ByteArray, ByteArray> {
        val privKey = X25519.generatePrivateKey()
        val pubKey = X25519.publicFromPrivate(privKey)
        return privKey to pubKey
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    @Test
    fun testPermanentProfileQrGenerateAndVerifySuccess() {
        val (edPriv, edPub) = generateEd25519KeyPair()
        val (_, dhPub) = generateX25519KeyPair()

        val payload = QrPeerPayload(
            nxId = "NX-V58SVEM3",
            displayName = "Nexa User",
            identityPubKeyHex = edPub.toHex(),
            dhPubKeyHex = dhPub.toHex(),
            blePeerId = "12:34:56:78:9A:BC",
            expiresAtEpochSec = null,
            version = 1
        )

        val qrUri = QrPayloadCodec.encode(payload, edPriv)
        assertTrue("URI must start with nx://add?", qrUri.startsWith("nx://add?"))
        assertTrue("URI must contain Ed25519 identity key ik=", qrUri.contains("ik=${edPub.toHex()}"))
        assertTrue("URI must contain X25519 DH key pk=", qrUri.contains("pk=${dhPub.toHex()}"))
        assertTrue("URI must contain version v=1", qrUri.contains("v=1"))

        val decoded = QrPayloadCodec.decode(qrUri)
        assertNotNull("Decoded QR payload must not be null", decoded)
        assertEquals(payload.nxId, decoded?.nxId)
        assertEquals(payload.displayName, decoded?.displayName)
        assertEquals(edPub.toHex(), decoded?.identityPubKeyHex)
        assertEquals(dhPub.toHex(), decoded?.dhPubKeyHex)
        assertEquals(payload.blePeerId, decoded?.blePeerId)
        assertNull(decoded?.expiresAtEpochSec)
        assertNotNull(decoded?.signatureHex)
        assertEquals(128, decoded?.signatureHex?.length)

        val validation = QrSecurityValidator.validate(decoded!!)
        assertEquals("Cryptographic Ed25519 signature must verify valid", QrValidationResult.Valid, validation)
    }

    @Test
    fun testEphemeral15MinuteQrGenerateAndVerifySuccess() {
        val (edPriv, edPub) = generateEd25519KeyPair()
        val (_, dhPub) = generateX25519KeyPair()
        val now = System.currentTimeMillis() / 1000
        val expiry = now + (15 * 60) // 15 minutes

        val payload = QrPeerPayload(
            nxId = "NX-V58SVEM3",
            displayName = "Ephemeral User",
            identityPubKeyHex = edPub.toHex(),
            dhPubKeyHex = dhPub.toHex(),
            blePeerId = "AA:BB:CC:DD:EE:FF",
            expiresAtEpochSec = expiry,
            version = 1
        )

        val qrUri = QrPayloadCodec.encode(payload, edPriv)
        assertTrue("URI must contain exp=", qrUri.contains("exp=$expiry"))

        val decoded = QrPayloadCodec.decode(qrUri)
        assertNotNull(decoded)
        assertEquals(expiry, decoded?.expiresAtEpochSec)

        // Verify valid before expiry
        val validResult = QrSecurityValidator.validate(decoded!!, currentEpochSec = now + 100)
        assertEquals(QrValidationResult.Valid, validResult)

        // Verify expired after 15 minutes
        val expiredResult = QrSecurityValidator.validate(decoded, currentEpochSec = expiry + 1)
        assertEquals(QrValidationResult.Expired, expiredResult)
    }

    @Test
    fun testRejectTamperedNxId() {
        val (edPriv, edPub) = generateEd25519KeyPair()
        val (_, dhPub) = generateX25519KeyPair()

        val payload = QrPeerPayload(
            nxId = "NX-ORIGINAL-ID",
            displayName = "Legit Name",
            identityPubKeyHex = edPub.toHex(),
            dhPubKeyHex = dhPub.toHex(),
            blePeerId = "11:22:33:44:55:66"
        )

        val encoded = QrPayloadCodec.encode(payload, edPriv)
        val decoded = QrPayloadCodec.decode(encoded)!!

        val tampered = decoded.copy(nxId = "NX-TAMPERED-ID")
        val result = QrSecurityValidator.validate(tampered)
        assertEquals(QrValidationResult.SignatureMismatch, result)
    }

    @Test
    fun testRejectTamperedDisplayName() {
        val (edPriv, edPub) = generateEd25519KeyPair()
        val (_, dhPub) = generateX25519KeyPair()

        val payload = QrPeerPayload(
            nxId = "NX-TEST-ID",
            displayName = "Original Name",
            identityPubKeyHex = edPub.toHex(),
            dhPubKeyHex = dhPub.toHex(),
            blePeerId = "11:22:33:44:55:66"
        )

        val encoded = QrPayloadCodec.encode(payload, edPriv)
        val decoded = QrPayloadCodec.decode(encoded)!!

        val tampered = decoded.copy(displayName = "Impostor Name")
        val result = QrSecurityValidator.validate(tampered)
        assertEquals(QrValidationResult.SignatureMismatch, result)
    }

    @Test
    fun testRejectTamperedIdentityPublicKey() {
        val (edPriv, edPub) = generateEd25519KeyPair()
        val (_, otherPub) = generateEd25519KeyPair()
        val (_, dhPub) = generateX25519KeyPair()

        val payload = QrPeerPayload(
            nxId = "NX-TEST-ID",
            displayName = "Original Name",
            identityPubKeyHex = edPub.toHex(),
            dhPubKeyHex = dhPub.toHex(),
            blePeerId = "11:22:33:44:55:66"
        )

        val encoded = QrPayloadCodec.encode(payload, edPriv)
        val decoded = QrPayloadCodec.decode(encoded)!!

        // Attacker substitutes identity public key
        val tampered = decoded.copy(identityPubKeyHex = otherPub.toHex())
        val result = QrSecurityValidator.validate(tampered)
        assertEquals(QrValidationResult.SignatureMismatch, result)
    }

    @Test
    fun testRejectTamperedDhPublicKey() {
        val (edPriv, edPub) = generateEd25519KeyPair()
        val (_, dhPub) = generateX25519KeyPair()
        val (_, otherDhPub) = generateX25519KeyPair()

        val payload = QrPeerPayload(
            nxId = "NX-TEST-ID",
            displayName = "Original Name",
            identityPubKeyHex = edPub.toHex(),
            dhPubKeyHex = dhPub.toHex(),
            blePeerId = "11:22:33:44:55:66"
        )

        val encoded = QrPayloadCodec.encode(payload, edPriv)
        val decoded = QrPayloadCodec.decode(encoded)!!

        // Attacker substitutes DH key to intercept Double Ratchet
        val tampered = decoded.copy(dhPubKeyHex = otherDhPub.toHex())
        val result = QrSecurityValidator.validate(tampered)
        assertEquals(QrValidationResult.SignatureMismatch, result)
    }

    @Test
    fun testRejectTamperedBlePeerId() {
        val (edPriv, edPub) = generateEd25519KeyPair()
        val (_, dhPub) = generateX25519KeyPair()

        val payload = QrPeerPayload(
            nxId = "NX-TEST-ID",
            displayName = "Original Name",
            identityPubKeyHex = edPub.toHex(),
            dhPubKeyHex = dhPub.toHex(),
            blePeerId = "11:22:33:44:55:66"
        )

        val encoded = QrPayloadCodec.encode(payload, edPriv)
        val decoded = QrPayloadCodec.decode(encoded)!!

        val tampered = decoded.copy(blePeerId = "99:88:77:66:55:44")
        val result = QrSecurityValidator.validate(tampered)
        assertEquals(QrValidationResult.SignatureMismatch, result)
    }

    @Test
    fun testRejectTamperedExpiryTimestamp() {
        val (edPriv, edPub) = generateEd25519KeyPair()
        val (_, dhPub) = generateX25519KeyPair()
        val now = System.currentTimeMillis() / 1000

        val payload = QrPeerPayload(
            nxId = "NX-TEST-ID",
            displayName = "Original Name",
            identityPubKeyHex = edPub.toHex(),
            dhPubKeyHex = dhPub.toHex(),
            blePeerId = "11:22:33:44:55:66",
            expiresAtEpochSec = now + 900
        )

        val encoded = QrPayloadCodec.encode(payload, edPriv)
        val decoded = QrPayloadCodec.decode(encoded)!!

        // Attacker extends expiration
        val tampered = decoded.copy(expiresAtEpochSec = now + 999999)
        val result = QrSecurityValidator.validate(tampered, currentEpochSec = now + 10)
        assertEquals(QrValidationResult.SignatureMismatch, result)
    }

    @Test
    fun testRejectTamperedSignature() {
        val (edPriv, edPub) = generateEd25519KeyPair()
        val (_, dhPub) = generateX25519KeyPair()

        val payload = QrPeerPayload(
            nxId = "NX-TEST-ID",
            displayName = "Original Name",
            identityPubKeyHex = edPub.toHex(),
            dhPubKeyHex = dhPub.toHex(),
            blePeerId = "11:22:33:44:55:66"
        )

        val encoded = QrPayloadCodec.encode(payload, edPriv)
        val decoded = QrPayloadCodec.decode(encoded)!!

        // Flip 1 character in signature
        val sig = decoded.signatureHex!!
        val flippedLastChar = if (sig.last() == '0') '1' else '0'
        val corruptedSig = sig.substring(0, sig.length - 1) + flippedLastChar

        val tampered = decoded.copy(signatureHex = corruptedSig)
        val result = QrSecurityValidator.validate(tampered)
        assertEquals(QrValidationResult.SignatureMismatch, result)
    }
}
