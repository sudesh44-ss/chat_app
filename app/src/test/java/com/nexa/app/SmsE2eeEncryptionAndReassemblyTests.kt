package com.nexa.app

import com.google.crypto.tink.subtle.X25519
import com.nexa.app.core.proto.PacketType
import com.nexa.app.core.sms.SmsBlockReason
import com.nexa.app.core.sms.SmsEligibilityEvaluator
import com.nexa.app.core.sms.SmsEligibilityInput
import com.nexa.app.core.sms.SmsPhonePrivacyGuard
import com.nexa.app.core.sms.SmsSendFailover
import com.nexa.app.core.sms.nx1.InMemorySmsInboundPartStore
import com.nexa.app.core.sms.nx1.Nx1
import com.nexa.app.core.sms.nx1.Nx1Cipher
import com.nexa.app.core.sms.nx1.Nx1Codec
import com.nexa.app.core.sms.nx1.Nx1DecryptFailure
import com.nexa.app.core.sms.nx1.Nx1DecryptResult
import com.nexa.app.core.sms.nx1.Nx1DirectionKeys
import com.nexa.app.core.sms.nx1.Nx1InboundPart
import com.nexa.app.core.sms.nx1.Nx1KeySchedule
import com.nexa.app.core.sms.nx1.Nx1MessagePacket
import com.nexa.app.core.sms.nx1.Nx1ParseResult
import com.nexa.app.core.sms.nx1.SmsAssemblyStatus
import com.nexa.app.core.sms.nx1.SmsMultipartAssembler
import com.nexa.app.core.transport.NonTextPayloadRejectedException
import com.nexa.app.core.transport.TransportPayloadGuard
import com.nexa.app.core.transport.TransportWirePayload
import com.nexa.app.data.transport.MediaAttachmentKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.charset.StandardCharsets

/**
 * End-to-end verification for the encrypted `NX1:` / `NX1M:` SMS fallback:
 * offline X25519 key agreement, AEAD confidentiality + integrity, multipart reassembly,
 * dual-SIM failover, strict text-only routing, and the phone-number privacy guard.
 *
 * Pure JVM: no Android framework, no database, no carrier.
 */
class SmsE2eeEncryptionAndReassemblyTests {

    private val aliceNxId = "NX-ALICE-E2EE"
    private val bobNxId = "NX-BOB-E2EE"
    private val malloryNxId = "NX-MALLORY-E2EE"

    private class DeviceKeys(val sending: Nx1DirectionKeys, val receiving: Nx1DirectionKeys)

    private fun pairwiseKeys(keyVersion: Int = 1): DeviceKeys {
        val alicePriv = X25519.generatePrivateKey()
        val alicePub = X25519.publicFromPrivate(alicePriv)
        val bobPriv = X25519.generatePrivateKey()
        val bobPub = X25519.publicFromPrivate(bobPriv)

        val aliceShared = X25519.computeSharedSecret(alicePriv, bobPub)
        val bobShared = X25519.computeSharedSecret(bobPriv, alicePub)

        val aliceRoot = Nx1KeySchedule.deriveSessionRoot(aliceShared, aliceNxId, bobNxId, keyVersion)
        val bobRoot = Nx1KeySchedule.deriveSessionRoot(bobShared, bobNxId, aliceNxId, keyVersion)

        return DeviceKeys(
            sending = Nx1KeySchedule.deriveDirectionKeys(aliceRoot, aliceNxId, bobNxId, keyVersion),
            receiving = Nx1KeySchedule.deriveDirectionKeys(bobRoot, bobNxId, aliceNxId, keyVersion)
        )
    }

    private fun encrypt(
        keys: Nx1DirectionKeys,
        messageId: String,
        text: String,
        counter: Long = 0L
    ): ByteArray = Nx1Cipher.encryptPart(
        keys = keys,
        counter = counter,
        messageId = messageId,
        senderNxId = aliceNxId,
        recipientNxId = bobNxId,
        plaintext = text.toByteArray(StandardCharsets.UTF_8)
    )

    private fun slices(payload: ByteArray, total: Int): List<ByteArray> {
        val chunk = (payload.size + total - 1) / total
        return (0 until total).map { index ->
            val start = index * chunk
            val end = minOf(payload.size, start + chunk)
            payload.copyOfRange(start, end)
        }.filter { it.isNotEmpty() }
    }

    // ------------------------------------------------------------ wire confidentiality

    @Test
    fun plaintextNeverAppearsInTheCarrierSmsPayload() {
        val keys = pairwiseKeys()
        val secret = "TOPSECRET-PLAINTEXT-SMS-9f3c"
        val payload = encrypt(keys.sending, Nx1Codec.newMessageId(), secret)

        // Opaque ciphertext plus tag: the secret must not survive in any textual rendering.
        assertFalse(String(payload, StandardCharsets.ISO_8859_1).contains(secret))
        assertFalse(String(payload, StandardCharsets.UTF_8).contains(secret))

        val token = Nx1Codec.encodeMessage(
            Nx1MessagePacket(
                messageId = Nx1Codec.newMessageId(),
                partIndex = 0,
                totalParts = 1,
                payload = payload
            )
        )
        assertTrue(token.startsWith("NX1:1:"))
        assertFalse(token.contains(secret))
        assertTrue("carrier-visible body must stay within the token budget", token.length <= Nx1.MAX_PART_TOKEN_CHARS)
    }

    @Test
    fun tamperedCiphertextFailsAuthenticationAndReturnsNoPlaintext() {
        val keys = pairwiseKeys()
        val messageId = Nx1Codec.newMessageId()
        val payload = encrypt(keys.sending, messageId, "integrity matters")
        payload[payload.size - 20] = (payload[payload.size - 20].toInt() xor 0x40).toByte()

        val result = Nx1Cipher.decryptPart(keys.receiving, messageId, aliceNxId, bobNxId, payload)
        assertEquals(
            Nx1DecryptFailure.AUTHENTICATION_FAILED,
            (result as Nx1DecryptResult.Failure).reason
        )
    }

    @Test
    fun wrongRecipientIdentityCannotDecryptEvenWithTheSameMessageId() {
        val keys = pairwiseKeys()
        val messageId = Nx1Codec.newMessageId()
        val payload = encrypt(keys.sending, messageId, "for bob only")

        val result = Nx1Cipher.decryptPart(keys.receiving, messageId, aliceNxId, malloryNxId, payload)
        assertTrue(result is Nx1DecryptResult.Failure)
        assertEquals(
            Nx1DecryptFailure.AUTHENTICATION_FAILED,
            (result as Nx1DecryptResult.Failure).reason
        )
    }

    // ------------------------------------------------------------ multipart reassembly

    @Test
    fun multipartOutOfOrderReassemblesAndDecryptsExactlyOnce() = runBlocking {
        val keys = pairwiseKeys()
        val messageId = Nx1Codec.newMessageId()
        val plaintext = "नमस्ते Sudesh — offline E2EE SMS with long payload ✓ " + "A".repeat(420)
        val payload = encrypt(keys.sending, messageId, plaintext, counter = 7L)

        val parts = slices(payload, 3)
        assertEquals(3, parts.size)

        val tokens = parts.mapIndexed { index, chunk ->
            Nx1Codec.encodeMessage(
                Nx1MessagePacket(
                    messageId = messageId,
                    partIndex = index,
                    totalParts = parts.size,
                    payload = chunk
                )
            )
        }
        tokens.forEach { token ->
            assertTrue(token.startsWith("NX1:1:$messageId:"))
            assertTrue(token.length <= Nx1.MAX_PART_TOKEN_CHARS)
            assertFalse(token.contains("offline E2EE SMS"))
        }

        val assembler = SmsMultipartAssembler(InMemorySmsInboundPartStore())
        val now = 1_700_000_000_000L

        // Deliver last, first, middle — the exact order carriers may use.
        val deliveryOrder = listOf(2, 0, 1)
        var completed: ByteArray? = null
        deliveryOrder.forEachIndexed { step, partIndex ->
            val parsed = Nx1Codec.parse(tokens[partIndex]) as Nx1ParseResult.Message
            val outcome = assembler.accept(
                Nx1InboundPart(
                    messageId = parsed.packet.messageId,
                    senderNxId = aliceNxId,
                    partIndex = parsed.packet.partIndex,
                    totalParts = parsed.packet.totalParts,
                    payload = parsed.packet.payload,
                    receivedAt = now + step
                ),
                now + step
            )
            if (step < deliveryOrder.lastIndex) {
                assertEquals(SmsAssemblyStatus.INCOMPLETE, outcome.status)
                assertNull(outcome.assembled)
            } else {
                assertEquals(SmsAssemblyStatus.COMPLETE, outcome.status)
                completed = outcome.assembled
            }
        }

        assertArrayEquals(payload, completed)
        val decrypted = Nx1Cipher.decryptPart(
            keys = keys.receiving,
            messageId = messageId,
            senderNxId = aliceNxId,
            recipientNxId = bobNxId,
            payload = completed!!
        )
        assertTrue(decrypted is Nx1DecryptResult.Success)
        val success = decrypted as Nx1DecryptResult.Success
        assertEquals(plaintext, String(success.plaintext, StandardCharsets.UTF_8))
        assertEquals(7L, success.counter)
    }

    @Test
    fun replayingAnAlreadyCompletedMessagePartIsRejectedByTheReplayWindow() {
        val window = com.nexa.app.core.sms.nx1.SmsReplayWindow()
        assertTrue(window.accept(7L))
        assertFalse("same counter must never be accepted twice", window.accept(7L))
    }

    // ------------------------------------------------------------ dual-SIM failover

    @Test
    fun dualSimFailoverRetriesTheSecondSimWhenTheFirstFails() {
        val available = listOf(1, 2)
        val tried = mutableSetOf<Int>()
        val attempts = mutableListOf<Int>()

        // Simulate SIM 1 rejecting the message, then the planner moving to SIM 2.
        var next: Int? = SmsSendFailover.nextSubscription(
            availableSubscriptionIds = available,
            systemDefaultSubscriptionId = 1,
            triedSubscriptionIds = tried
        )
        while (next != null) {
            attempts.add(next)
            tried.add(next)
            next = SmsSendFailover.nextSubscription(
                availableSubscriptionIds = available,
                systemDefaultSubscriptionId = 1,
                triedSubscriptionIds = tried
            )
        }

        assertEquals(listOf(1, 2), attempts)
        assertTrue(SmsSendFailover.hasFailoverCandidate(available, setOf(1)))
        assertFalse(SmsSendFailover.hasFailoverCandidate(available, setOf(1, 2)))
    }

    @Test
    fun onlyServiceOrCarrierFailuresAreRetriedOnAnotherSim() {
        assertTrue(SmsSendFailover.isRetryableOnAnotherSim(SmsSendFailover.ERROR_NO_SERVICE)) // RESULT_ERROR_NO_SERVICE
        assertTrue(SmsSendFailover.isRetryableOnAnotherSim(SmsSendFailover.ERROR_GENERIC_FAILURE))
        assertTrue(SmsSendFailover.isRetryableOnAnotherSim(SmsSendFailover.ERROR_LIMIT_EXCEEDED))
        assertTrue(SmsSendFailover.isRetryableOnAnotherSim(SmsSendFailover.ERROR_RADIO_OFF))
        assertFalse("a programming/PDU error must not be retried", SmsSendFailover.isRetryableOnAnotherSim(SmsSendFailover.ERROR_NULL_PDU))
    }

    // ------------------------------------------------------------ text-only hard lock

    @Test
    fun filesAndMediaAreStrictlyRejectedByTextOnlySmsRouting() {
        val filePayload = TransportWirePayload.file(
            wireBytes = byteArrayOf(0x25, 0x50, 0x44, 0x46),
            mediaKind = MediaAttachmentKind.PDF
        )
        try {
            TransportPayloadGuard.requireTextOnly("Carrier SMS", filePayload)
            fail("PDF/file payload must never be routed over SMS")
        } catch (expected: NonTextPayloadRejectedException) {
            assertTrue(expected.message!!.contains("Internet-only"))
        }

        // Text remains allowed.
        TransportPayloadGuard.requireTextOnly(
            "Carrier SMS",
            TransportWirePayload.text("hello".toByteArray(StandardCharsets.UTF_8))
        )

        assertEquals(PacketType.PACKET_MESSAGE, PacketType.PACKET_MESSAGE)
        TransportPayloadGuard.requireTextPacket("Carrier SMS", PacketType.PACKET_MESSAGE)
        try {
            TransportPayloadGuard.requireTextPacket("Carrier SMS", PacketType.PACKET_ACK)
            fail("non-text packet types must be rejected")
        } catch (expected: NonTextPayloadRejectedException) {
            // expected
        }
    }

    // ------------------------------------------------------------ phone-number privacy

    @Test
    fun hiddenPhoneNumberNeverBecomesAnSmsDestination() {
        val resolution = SmsPhonePrivacyGuard.resolve(
            permittedNumber = null,
            explicitNumber = "+919876543210",
            storedNumber = "+919876543210",
            isPhoneInLocalAddressBook = false,
            isPhoneSharedByPeer = false
        )

        assertNull("QR/NX-ID-only peers must not receive SMS", resolution.permittedNumber)
        assertTrue(resolution.blockedByPrivacy)
        assertFalse(resolution.isPermitted)
    }

    @Test
    fun permittedNumberIsAcceptedOnlyForTheSameSubscriber() {
        val sameNumber = SmsPhonePrivacyGuard.resolve(
            permittedNumber = "+919876543210",
            explicitNumber = "+91 98765 43210",
            storedNumber = "+919876543210",
            isPhoneInLocalAddressBook = false,
            isPhoneSharedByPeer = true
        )
        assertEquals("+91 98765 43210", sameNumber.permittedNumber)
        assertFalse(sameNumber.blockedByPrivacy)

        val differentNumber = SmsPhonePrivacyGuard.resolve(
            permittedNumber = "+919876543210",
            explicitNumber = "+919000000000",
            storedNumber = "+919876543210",
            isPhoneInLocalAddressBook = false,
            isPhoneSharedByPeer = true
        )
        assertNull("typed value must not redirect the message", differentNumber.permittedNumber)
    }

    @Test
    fun localAddressBookNumberIsPermittedEvenWithoutPeerSharing() {
        val resolution = SmsPhonePrivacyGuard.resolve(
            permittedNumber = "9876543210",
            explicitNumber = null,
            storedNumber = "9876543210",
            isPhoneInLocalAddressBook = true,
            isPhoneSharedByPeer = false
        )
        assertEquals("9876543210", resolution.permittedNumber)
        assertFalse(resolution.blockedByPrivacy)
    }

    @Test
    fun eligibilitySurfacesTheExactPhoneNotSharedMessage() {
        val hidden = SmsEligibilityEvaluator.evaluate(
            SmsEligibilityInput(
                isGroupConversation = false,
                contactStatusName = "MUTUAL_FRIEND",
                hasPeerPhoneNumber = true,
                phoneNumberVisibleToUser = false,
                sessionReady = true,
                sessionExpired = false,
                sessionRevoked = false,
                simAvailable = true
            )
        )
        assertFalse(hidden.eligible)
        assertEquals(SmsBlockReason.PHONE_NUMBER_UNAVAILABLE, hidden.reason)
        assertEquals(SmsPhonePrivacyGuard.PHONE_NOT_SHARED_MESSAGE, hidden.userMessage)

        val missing = SmsEligibilityEvaluator.evaluate(
            SmsEligibilityInput(
                isGroupConversation = false,
                contactStatusName = "MUTUAL_FRIEND",
                hasPeerPhoneNumber = false,
                phoneNumberVisibleToUser = false,
                sessionReady = true,
                sessionExpired = false,
                sessionRevoked = false,
                simAvailable = true
            )
        )
        assertEquals(SmsPhonePrivacyGuard.PHONE_NOT_AVAILABLE_MESSAGE, missing.userMessage)
    }
}
