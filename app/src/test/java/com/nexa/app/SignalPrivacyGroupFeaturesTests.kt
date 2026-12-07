package com.nexa.app

import android.content.SharedPreferences
import com.nexa.app.core.crypto.Ed25519Signer
import com.nexa.app.core.crypto.SealedSenderEngine
import com.nexa.app.core.group.privacy.GroupInviteRequestStore
import com.nexa.app.core.group.privacy.NoteToSelfHelper
import com.nexa.app.core.group.privacy.PendingGroupInvite
import com.nexa.app.core.media.ImagePrivacyBlurEngine
import com.nexa.app.core.media.NormalizedBlurRect
import com.nexa.app.core.proto.NexaWirePacket
import com.nexa.app.core.proto.PacketType
import com.nexa.app.core.security.SafetyNumberEngine
import com.nexa.app.core.security.SafetyNumberEvents
import com.nexa.app.data.local.entity.ContactStatus
import com.nexa.app.data.local.preferences.ChatPrivacyPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SignalPrivacyGroupFeaturesTests {

    private val testDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun sealedSenderEngine_hidesOuterSenderAndVerifiesInnerEd25519Certificate() {
        val aliceSeed = ByteArray(32) { (it + 11).toByte() }
        val alicePubHex = Ed25519Signer.derivePublicKey(aliceSeed).joinToString("") { "%02x".format(it) }

        val packet = SealedSenderEngine.buildSealedGroupPacket(
            groupId = "GRP-SIG-01",
            senderNxId = "NX-ALICE",
            privateKeySeed = aliceSeed,
            plaintextBody = "Zero metadata leakage"
        )

        assertEquals(PacketType.PACKET_GROUP_SEALED_TEXT, packet.type)
        assertTrue("Outer wire senderNxId must be redacted", packet.senderNxId.isBlank())
        assertEquals("GRP-SIG-01", packet.groupId)

        val token1 = SealedSenderEngine.computeGroupRoutingToken("GRP-SIG-01")
        val token2 = SealedSenderEngine.computeGroupRoutingToken("GRP-SIG-01")
        assertEquals(token1, token2)
        assertFalse(token1.contains("GRP-SIG-01"))

        val unsealed = SealedSenderEngine.unsealAndVerifyGroupPacket(
            packet = packet,
            trustedPublicKeyHexProvider = { nxId -> if (nxId == "NX-ALICE") alicePubHex else null }
        )
        assertNotNull(unsealed)
        assertTrue(unsealed!!.isCertificateValid)
        assertEquals("NX-ALICE", unsealed.verifiedSenderNxId)
        assertEquals("Zero metadata leakage", unsealed.plaintext)

        // Spoofed/mismatched pinned peer public key must fail verification closed
        val wrongKey = ByteArray(32) { 0x42.toByte() }.joinToString("") { "%02x".format(it) }
        val forgedCheck = SealedSenderEngine.unsealAndVerifyGroupPacket(
            packet = packet,
            trustedPublicKeyHexProvider = { wrongKey }
        )
        assertNotNull(forgedCheck)
        assertFalse("Certificate verification must reject key mismatch", forgedCheck!!.isCertificateValid)

        // Tampered envelope routing token must be dropped
        val rawJson = String(packet.message!!.ciphertext, Charsets.UTF_8)
            .replace(token1, "0000000000000000")
            .toByteArray(Charsets.UTF_8)
        val tamperedPacket = NexaWirePacket(
            packetId = packet.packetId,
            type = packet.type,
            senderNxId = packet.senderNxId,
            recipientNxId = packet.recipientNxId,
            timestamp = packet.timestamp,
            message = packet.message!!.copy(ciphertext = rawJson),
            groupId = packet.groupId
        )
        assertNull(SealedSenderEngine.unsealAndVerifyGroupPacket(tamperedPacket))
    }

    @Test
    fun groupInviteRequestStore_gatesUnknownInvitersAndTracksMutualContacts() {
        val store = GroupInviteRequestStore(InMemorySharedPrefs())

        assertTrue(store.shouldGateInvite(null))
        assertTrue(store.shouldGateInvite(ContactStatus.REQUEST_SENT))
        assertTrue(store.shouldGateInvite(ContactStatus.REQUEST_RECEIVED))
        assertFalse(store.shouldGateInvite(ContactStatus.MUTUAL_FRIEND))
        assertFalse(store.shouldGateInvite(ContactStatus.CONTACT_VERIFIED))

        store.enqueueInvite(
            PendingGroupInvite(
                groupId = "GRP-UNKNOWN-9",
                groupTitle = "Crypto Club",
                memberCount = 14,
                addedByNxId = "NX-STRANGER",
                addedByName = "Stranger",
                mutualContactNames = listOf("Rahul", "Priya")
            )
        )

        assertTrue(store.isGroupPendingAcceptance("GRP-UNKNOWN-9"))
        assertEquals(1, store.invites.value.size)
        assertEquals(listOf("Rahul", "Priya"), store.invites.value.first().mutualContactNames)

        val consumed = store.consumeInvite("GRP-UNKNOWN-9")
        assertNotNull(consumed)
        assertEquals("Crypto Club", consumed!!.groupTitle)
        assertFalse(store.isGroupPendingAcceptance("GRP-UNKNOWN-9"))
        assertTrue(store.invites.value.isEmpty())
    }

    @Test
    fun safetyNumberEngine_producesSymmetric60Digits_qrPayload_andKeyChangeAlert() = runTest {
        val pubA = "aa".repeat(32)
        val pubB = "bb".repeat(32)
        val numAlice = SafetyNumberEngine.compute60DigitSafetyNumber("NX-ALICE", pubA, "NX-BOB", pubB)
        val numBob = SafetyNumberEngine.compute60DigitSafetyNumber("NX-BOB", pubB, "NX-ALICE", pubA)

        assertEquals(60, numAlice.length)
        assertTrue(numAlice.all { it.isDigit() })
        assertEquals("Alice & Bob must compute identical 60-digit safety numbers", numAlice, numBob)
        assertEquals(12, SafetyNumberEngine.formatGridGroups(numAlice).size)

        val qrPayload = SafetyNumberEngine.encodeQrPayload(numAlice, "NX-ALICE", "NX-BOB")
        assertTrue(qrPayload.startsWith("NXSN1:"))
        assertTrue(SafetyNumberEngine.verifyScannedQrPayload(qrPayload, numBob))
        assertFalse(SafetyNumberEngine.verifyScannedQrPayload("NXSN1:${"0".repeat(60)}:deadbeef", numBob))

        val prefs = InMemorySharedPrefs()
        assertFalse("First observation should baseline without warning", SafetyNumberEngine.detectKeyChangeAndNotify(prefs, "NX-ALICE", pubA, "NX-BOB", "Bob", pubB))
        SafetyNumberEngine.setVerified(prefs, "NX-BOB", true, pubB)
        assertTrue(SafetyNumberEngine.isVerified(prefs, "NX-BOB"))

        var receivedReason: String? = null
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            receivedReason = SafetyNumberEvents.updates.first().reason
        }
        val rotatedPubB = "cc".repeat(32)
        assertTrue(SafetyNumberEngine.detectKeyChangeAndNotify(prefs, "NX-ALICE", pubA, "NX-BOB", "Bob", rotatedPubB))
        assertFalse("Verification badge must reset when peer key changes", SafetyNumberEngine.isVerified(prefs, "NX-BOB"))
        assertTrue(receivedReason?.contains("Safety number", ignoreCase = true) == true)
        job.cancel()
    }

    @Test
    fun imagePrivacyBlurEngine_pixelatesTargetRegionsAndLeavesOutsideUntouched() {
        val w = 20
        val h = 20
        val pixels = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            // High-frequency checkerboard inside [0..9, 0..9], distinct solid sentinel outside
            if (x < 10 && y < 10) {
                if ((x + y) % 2 == 0) 0xFF112233.toInt() else 0xFFEEDD11.toInt()
            } else {
                0xFF445566.toInt()
            }
        }
        val out = ImagePrivacyBlurEngine.applyMosaicToPixelBuffer(
            pixels = pixels,
            width = w,
            height = h,
            faceRects = listOf(NormalizedBlurRect(0f, 0f, 0.5f, 0.5f)),
            blockSizePx = 5
        )
        // Inside blurred region [0..4, 0..4], mosaic collapses distinct adjacent pixels to the sampled block color
        assertEquals(out[0], out[1])
        assertEquals(out[0], out[w + 1])
        // Outside region [15, 15] remains completely untouched
        assertEquals(0xFF445566.toInt(), out[15 * w + 15])
        assertNotEquals(pixels[1], out[1])
    }

    @Test
    fun privacyPrefsAndNoteToSelfHelper_workDeterministically() {
        val prefs = ChatPrivacyPrefs(InMemorySharedPrefs())
        assertTrue("Incognito keyboard should default to enabled", prefs.incognitoKeyboardEnabled)
        assertFalse("Screen security should default to disabled unless opted in", prefs.screenSecurityEnabled)

        prefs.incognitoKeyboardEnabled = false
        prefs.screenSecurityEnabled = true
        assertFalse(prefs.incognitoKeyboardEnabled)
        assertTrue(prefs.screenSecurityEnabled)

        val cid = NoteToSelfHelper.conversationIdFor("NX-SUDESH")
        assertEquals("note_to_self_NX-SUDESH", cid)
        assertTrue(NoteToSelfHelper.isNoteToSelf(cid, "NX-OTHER", "NX-SUDESH"))
        assertTrue(NoteToSelfHelper.isNoteToSelf(null, "NX-SUDESH", "NX-SUDESH"))
        assertFalse(NoteToSelfHelper.isNoteToSelf("NX-A_NX-B", "NX-OTHER", "NX-SUDESH"))

        val entity = NoteToSelfHelper.buildChatEntity("NX-SUDESH", 12345L)
        assertTrue(entity.isPinned)
        assertEquals("Note to Self", entity.participantName)
        assertEquals("DIRECT", entity.chatType)
    }

    private class InMemorySharedPrefs : SharedPreferences {
        private val map = mutableMapOf<String, Any?>()
        override fun getAll(): MutableMap<String, *> = map.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private val removals = mutableSetOf<String>()
            private var clearAll = false
            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removals.add(key) }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) map.clear()
                removals.forEach { map.remove(it) }
                pending.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
            }
        }
    }
}
