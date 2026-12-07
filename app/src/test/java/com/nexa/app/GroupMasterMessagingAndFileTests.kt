package com.nexa.app

import com.nexa.app.core.crypto.GroupSenderKeyEngine
import com.nexa.app.core.group.GroupConfig
import com.nexa.app.core.group.GroupIdHasher
import com.nexa.app.core.group.GroupKeyHex
import com.nexa.app.core.group.GroupMediaDownloadPlan
import com.nexa.app.core.group.GroupMediaObjectRef
import com.nexa.app.core.group.GroupMediaPolicy
import com.nexa.app.core.group.GroupMediaRejection
import com.nexa.app.core.group.GroupMediaRoute
import com.nexa.app.core.group.GroupMediaShareResult
import com.nexa.app.core.group.GroupMediaSharingPolicy
import com.nexa.app.core.group.GroupMediaUploadPlan
import com.nexa.app.core.group.GroupMembershipCryptoCoordinator
import com.nexa.app.core.group.GroupMembershipEvent
import com.nexa.app.core.group.GroupMeshBroadcaster
import com.nexa.app.core.group.GroupPeerHolder
import com.nexa.app.core.group.GroupPermissionPolicy
import com.nexa.app.core.group.GroupPhonePrivacy
import com.nexa.app.core.group.GroupRevokePolicy
import com.nexa.app.core.group.GroupTextRoute
import com.nexa.app.core.group.GroupTransportPolicy
import com.nexa.app.core.group.InMemoryGroupSenderKeyStore
import com.nexa.app.core.proto.GroupEnvelope
import com.nexa.app.core.proto.GroupEnvelopeCodec
import com.nexa.app.core.proto.GroupEnvelopeKind
import com.nexa.app.core.proto.NexaWirePacket
import com.nexa.app.core.transfer.DownloadRangePolicy
import com.nexa.app.core.transfer.RangeVerification
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

/**
 * Master verification suite for the NEXA group messaging + group file-sharing engine.
 *
 * Covers:
 *  - one-encryption sender keys and all-member decryption,
 *  - immediate forward-secrecy rotation on leave/kick,
 *  - backward secrecy on join (current epoch only),
 *  - durable sender-key hydration across restart,
 *  - group envelope wire round-trip,
 *  - single-upload 20-day buffer + reference-counted auto-delete,
 *  - 45% `HTTP 206` resume, > 20 day peer-swarm P2P pull,
 *  - group phone-number privacy,
 *  - internet/mesh-only transport (never carrier SMS),
 *  - Nearby Mesh offline group broadcast,
 *  - admin delete-for-everyone vault wipe.
 */
class GroupMasterMessagingAndFileTests {

    private val groupId = "GRP-MASTER-2026"
    private val alice = "NX-ALICE"
    private val bob = "NX-BOB"
    private val carol = "NX-CAROL"
    private val eve = "NX-EVE"

    private fun text(value: String) = value.toByteArray(StandardCharsets.UTF_8)

    // ------------------------------------------------------------------ Sender keys

    @Test
    fun senderKeys_encryptOnce_andEveryActiveMemberDecrypts() {
        val aliceCoordinator = GroupMembershipCryptoCoordinator()
        val bobCoordinator = GroupMembershipCryptoCoordinator()
        val carolCoordinator = GroupMembershipCryptoCoordinator()

        val distribution = aliceCoordinator.ensureInitialized(groupId, alice)
        assertEquals(1L, distribution.epoch)
        assertTrue(bobCoordinator.acceptDistribution(distribution))
        assertTrue(carolCoordinator.acceptDistribution(distribution))

        // One encryption for the whole group, independent of member count.
        val ciphertext = aliceCoordinator.encrypt(groupId, alice, text("Namaste group"))

        assertArrayEquals(text("Namaste group"), bobCoordinator.decrypt(ciphertext))
        assertArrayEquals(text("Namaste group"), carolCoordinator.decrypt(ciphertext))
        assertEquals(1L, ciphertext.epoch)
        assertEquals(0, ciphertext.iteration)
    }

    @Test
    fun removedMember_cannotDecryptAfterImmediateRotation() {
        val aliceCoordinator = GroupMembershipCryptoCoordinator()
        val bobCoordinator = GroupMembershipCryptoCoordinator()
        val eveCoordinator = GroupMembershipCryptoCoordinator()

        val epoch1 = aliceCoordinator.ensureInitialized(groupId, alice)
        bobCoordinator.acceptDistribution(epoch1)
        eveCoordinator.acceptDistribution(epoch1)

        val beforeKick = aliceCoordinator.encrypt(groupId, alice, text("Welcome everyone"))
        assertArrayEquals(text("Welcome everyone"), eveCoordinator.decrypt(beforeKick))

        // Admin removes Eve: rotate *immediately* and distribute only to remaining active members.
        val rotation = aliceCoordinator.rotateForMembershipChange(
            groupId = groupId,
            myNxId = alice,
            activeMemberNxIds = listOf(alice, bob, carol),
            event = GroupMembershipEvent.MEMBER_REMOVED,
            departedNxId = eve
        )

        assertEquals(2L, rotation.newEpoch)
        assertTrue(rotation.isRecipient(bob))
        assertTrue(rotation.isRecipient(carol))
        assertFalse(rotation.isRecipient(eve))
        assertTrue(rotation.isExcluded(eve))

        bobCoordinator.acceptDistribution(rotation.distribution)
        val afterKick = aliceCoordinator.encrypt(groupId, alice, text("Eve is gone"))

        assertArrayEquals(text("Eve is gone"), bobCoordinator.decrypt(afterKick))
        // Forward secrecy: Eve's old epoch key cannot open the rotated ciphertext.
        assertNull(eveCoordinator.decrypt(afterKick))
    }

    @Test
    fun newMember_getsCurrentEpochOnly_cannotReadPreJoinHistory() {
        val aliceCoordinator = GroupMembershipCryptoCoordinator()
        val bobCoordinator = GroupMembershipCryptoCoordinator()

        aliceCoordinator.ensureInitialized(groupId, alice)
        val preJoin = aliceCoordinator.encrypt(groupId, alice, text("Before Bob joined"))

        val onJoin = aliceCoordinator.rotateForMembershipChange(
            groupId = groupId,
            myNxId = alice,
            activeMemberNxIds = listOf(alice, bob),
            event = GroupMembershipEvent.MEMBER_JOINED
        )
        assertTrue(onJoin.isRecipient(bob))
        assertTrue(onJoin.excludedNxIds.isEmpty())
        bobCoordinator.acceptDistribution(onJoin.distribution)

        // Backward secrecy: Bob never received epoch 1, so prior ciphertext stays unreadable.
        assertNull(bobCoordinator.decrypt(preJoin))
        assertEquals(2L, onJoin.newEpoch)

        val postJoin = aliceCoordinator.encrypt(groupId, alice, text("After Bob joined"))
        assertArrayEquals(text("After Bob joined"), bobCoordinator.decrypt(postJoin))
    }

    @Test
    fun senderKeys_surviveProcessRestart_withExactEpochAndIteration() {
        val store = InMemoryGroupSenderKeyStore()
        val bobCoordinator = GroupMembershipCryptoCoordinator()

        val firstProcess = GroupMembershipCryptoCoordinator(store = store)
        val epoch1 = firstProcess.ensureInitialized(groupId, alice)
        bobCoordinator.acceptDistribution(epoch1)

        val rotation = firstProcess.rotateForMembershipChange(
            groupId, alice, listOf(alice, bob), GroupMembershipEvent.MEMBER_LEFT, carol
        )
        bobCoordinator.acceptDistribution(rotation.distribution)
        firstProcess.encrypt(groupId, alice, text("first process message"))

        // New process: fresh engine, same durable store.
        val restarted = GroupMembershipCryptoCoordinator(
            engine = GroupSenderKeyEngine(),
            store = store
        )
        val restoredDistribution = restarted.ensureInitialized(groupId, alice)
        assertEquals(2L, restoredDistribution.epoch)
        assertEquals(1, restarted.storedKeyCount(groupId))
        assertEquals(2L, restarted.currentEpoch(groupId, alice))

        val afterRestart = restarted.encrypt(groupId, alice, text("after restart"))
        assertArrayEquals(text("after restart"), bobCoordinator.decrypt(afterRestart))
        assertEquals(2L, afterRestart.epoch)
    }

    @Test
    fun distributionRollback_isRejected() {
        val aliceCoordinator = GroupMembershipCryptoCoordinator()
        val bobCoordinator = GroupMembershipCryptoCoordinator()
        val epoch1 = aliceCoordinator.ensureInitialized(groupId, alice)
        assertTrue(bobCoordinator.acceptDistribution(epoch1))

        val rotation = aliceCoordinator.rotateForMembershipChange(
            groupId, alice, listOf(alice, bob), GroupMembershipEvent.MEMBER_REMOVED, carol
        )
        assertTrue(bobCoordinator.acceptDistribution(rotation.distribution))
        // Replaying the old epoch must not roll Bob's chain back.
        assertFalse(bobCoordinator.acceptDistribution(epoch1))
    }

    // ------------------------------------------------------------------ Envelope codec

    @Test
    fun groupEnvelope_roundTripsThroughWirePacket() {
        val coordinator = GroupMembershipCryptoCoordinator()
        coordinator.ensureInitialized(groupId, alice)
        val ciphertext = coordinator.encrypt(groupId, alice, text("wire envelope"))

        val envelope = GroupEnvelope(GroupEnvelopeKind.MEDIA_CARD, ciphertext)
        val decoded = GroupEnvelope.decode(envelope.encode())
        assertNotNull(decoded)
        assertEquals(GroupEnvelopeKind.MEDIA_CARD, decoded!!.kind)
        assertEquals(groupId, decoded.ciphertext.groupId)
        assertArrayEquals(ciphertext.ciphertext, decoded.ciphertext.ciphertext)
        assertArrayEquals(ciphertext.signature, decoded.ciphertext.signature)

        val packet = GroupEnvelopeCodec.toWirePacket(envelope, "pkt-1", 1_700_000_000_000L)
        val wireDecoded = NexaWirePacket.decode(packet.encode())
        assertTrue(GroupEnvelopeCodec.isGroupEnvelope(wireDecoded))
        val unwrapped = GroupEnvelopeCodec.fromWirePacket(wireDecoded)
        assertNotNull(unwrapped)
        assertEquals(groupId, unwrapped!!.ciphertext.groupId)

        // Cross-group context mismatch must fail closed.
        assertNull(GroupEnvelopeCodec.fromWirePacket(wireDecoded.copy(groupId = "GRP-OTHER")))
        // Tampering is rejected by the magic/version/length checks.
        val tampered = envelope.encode()
        tampered[0] = 0x00
        assertNull(GroupEnvelope.decode(tampered))
    }

    // ------------------------------------------------------------------ Media policy

    private fun sha(seed: Char = 'a'): String = seed.toString().repeat(64)

    @Test
    fun groupMedia_singleUpload_andReferenceCountedAutoDelete() {
        val policy = GroupMediaSharingPolicy()
        val cek = ByteArray(32) { it.toByte() }
        val result = policy.planShare(
            groupId = groupId,
            senderNxId = alice,
            senderRole = GroupConfig.ROLE_MEMBER,
            mediaPermission = GroupConfig.PERMISSION_EVERYONE,
            fileName = "notes.pdf",
            mimeType = "application/pdf",
            sizeBytes = 50L * 1024L * 1024L,
            sha256 = sha(),
            activeMemberNxIds = listOf(alice, bob, carol, "NX-DAVE"),
            cekEnvelope = cek
        )
        assertTrue(result is GroupMediaShareResult.Allowed)
        val allowed = result as GroupMediaShareResult.Allowed
        val card = allowed.card

        // Exactly one upload, on-demand only, 4 KB card, 20-day TTL, internet-only.
        assertTrue(allowed.upload is GroupMediaUploadPlan.UploadOnce)
        assertEquals(GroupMediaPolicy.EPHEMERAL_TTL_HOURS, (allowed.upload as GroupMediaUploadPlan.UploadOnce).ttlHours)
        assertFalse(card.autoDownload)
        assertTrue(card.metadataCardSizeBytes() <= GroupMediaPolicy.METADATA_CARD_MAX_BYTES)
        assertEquals(3, card.remainingDownloads)
        assertEquals(3, card.totalRecipients)
        assertEquals(GroupMediaPolicy.TRANSPORT_INTERNET, card.transport)

        val first = policy.onDownloadCompleted(card, bob)
        assertEquals(2, first.card.remainingDownloads)
        assertFalse(first.deleteObjectNow)
        // Idempotent double tap.
        val duplicate = policy.onDownloadCompleted(first.card, bob)
        assertTrue(duplicate.alreadyCounted)
        assertEquals(2, duplicate.card.remainingDownloads)

        val second = policy.onDownloadCompleted(duplicate.card, carol)
        assertEquals(1, second.card.remainingDownloads)
        assertFalse(second.deleteObjectNow)

        val third = policy.onDownloadCompleted(second.card, "NX-DAVE")
        assertEquals(0, third.card.remainingDownloads)
        assertTrue(third.deleteObjectNow)

        // Sender's own vault copy never consumes a recipient slot.
        val senderCopy = policy.onDownloadCompleted(card, alice)
        assertTrue(senderCopy.alreadyCounted)
        assertEquals(3, senderCopy.card.remainingDownloads)
    }

    @Test
    fun groupMedia_reusesContentAddressableVaultCopy_withoutSecondUpload() {
        val policy = GroupMediaSharingPolicy()
        val existing = GroupMediaObjectRef(
            objectId = "r2_existing_pdf",
            sha256 = sha('b'),
            sizeBytes = 10L * 1024L * 1024L,
            uploadedAt = 1L
        )
        val result = policy.planShare(
            groupId = groupId,
            senderNxId = alice,
            senderRole = GroupConfig.ROLE_ADMIN,
            mediaPermission = GroupConfig.PERMISSION_ADMINS_ONLY,
            fileName = "shared.pdf",
            mimeType = "application/pdf",
            sizeBytes = existing.sizeBytes,
            sha256 = existing.sha256,
            activeMemberNxIds = listOf(alice, bob),
            cekEnvelope = ByteArray(16),
            existingObject = existing
        )
        assertTrue(result is GroupMediaShareResult.Allowed)
        val allowed = result as GroupMediaShareResult.Allowed
        assertTrue(allowed.upload is GroupMediaUploadPlan.ReuseExisting)
        assertEquals("r2_existing_pdf", allowed.card.objectId)
    }

    @Test
    fun groupMedia_rejectsOversize_restricted_smsAndBadHash() {
        val policy = GroupMediaSharingPolicy()
        fun plan(
            size: Long = 1024L,
            role: String = GroupConfig.ROLE_MEMBER,
            mediaPermission: String = GroupConfig.PERMISSION_EVERYONE,
            sha256: String = sha(),
            transport: String = GroupMediaPolicy.TRANSPORT_INTERNET,
            members: List<String> = listOf(alice, bob)
        ) = policy.planShare(
            groupId, alice, role, mediaPermission, "file.bin", "application/octet-stream",
            size, sha256, members, ByteArray(16), transport
        )

        assertEquals(
            GroupMediaRejection.FILE_TOO_LARGE,
            (plan(size = GroupMediaPolicy.MAX_FILE_BYTES + 1) as GroupMediaShareResult.Rejected).reason
        )
        assertEquals(
            GroupMediaRejection.EMPTY_FILE,
            (plan(size = 0) as GroupMediaShareResult.Rejected).reason
        )
        assertEquals(
            GroupMediaRejection.INVALID_SHA256,
            (plan(sha256 = "not-a-hash") as GroupMediaShareResult.Rejected).reason
        )
        assertEquals(
            GroupMediaRejection.TRANSPORT_FORBIDDEN,
            (plan(transport = "SMS") as GroupMediaShareResult.Rejected).reason
        )
        assertEquals(
            GroupMediaRejection.MEDIA_RESTRICTED_TO_ADMINS,
            (plan(mediaPermission = GroupConfig.PERMISSION_ADMINS_ONLY) as GroupMediaShareResult.Rejected).reason
        )
        assertEquals(
            GroupMediaRejection.NO_ACTIVE_RECIPIENTS,
            (plan(members = listOf(alice)) as GroupMediaShareResult.Rejected).reason
        )
    }

    @Test
    fun groupMedia_resumesFrom45Percent_withHttp206() {
        val policy = GroupMediaSharingPolicy()
        val total = 80L * 1024L * 1024L
        val downloaded = (total * 45L) / 100L

        val resume = policy.resumeRequest(downloaded, total)
        assertNotNull(resume)
        assertEquals("bytes=$downloaded-", resume!!.rangeHeader)
        assertEquals(downloaded, resume.offsetBytes)

        // A real server must honour Range with 206; 200 would restart from 0% and is refused.
        assertTrue(DownloadRangePolicy.verify(resume.offsetBytes, 206) is RangeVerification.ValidPartial)
        assertTrue(
            DownloadRangePolicy.verify(resume.offsetBytes, 200) is RangeVerification.ServerIgnoredRange
        )
        assertNull(policy.resumeRequest(0L, total))
        assertNull(policy.resumeRequest(total, total))
    }

    @Test
    fun groupMedia_after20Days_swarmPullsFromSenderThenOnlinePeer() {
        var now = 1_000_000L
        val policy = GroupMediaSharingPolicy(clock = { now })
        val result = policy.planShare(
            groupId, alice, GroupConfig.ROLE_MEMBER, GroupConfig.PERMISSION_EVERYONE,
            "video.mp4", "video/mp4", 80L * 1024L * 1024L, sha('c'),
            listOf(alice, bob, carol), ByteArray(32)
        )
        val card = (result as GroupMediaShareResult.Allowed).card

        // Inside the 20-day window -> signed R2 download with resume.
        val live = policy.resolveDownload(card, bob, now = now)
        assertTrue(live is GroupMediaDownloadPlan.FromEphemeralBuffer)
        assertTrue((live as GroupMediaDownloadPlan.FromEphemeralBuffer).supportsRangeResume)

        now = card.expiresAt + 1L
        assertTrue(policy.isExpired(card, now))
        assertTrue(policy.shouldDeleteObject(card, now))

        // Sender offline, Carol holds a verified copy online -> swarm from Carol.
        val fromPeer = policy.resolveDownload(
            card, bob,
            listOf(
                GroupPeerHolder(alice, isSender = true, isOnline = false, hasVerifiedSha256 = true),
                GroupPeerHolder(carol, isSender = false, isOnline = true, hasVerifiedSha256 = true)
            ),
            now
        )
        assertTrue(fromPeer is GroupMediaDownloadPlan.PeerSwarmPull)
        assertEquals(carol, (fromPeer as GroupMediaDownloadPlan.PeerSwarmPull).preferredPeerNxId)

        // Sender online always wins.
        val fromSender = policy.resolveDownload(
            card, bob,
            listOf(
                GroupPeerHolder(alice, isSender = true, isOnline = true, hasVerifiedSha256 = true),
                GroupPeerHolder(carol, isSender = false, isOnline = true, hasVerifiedSha256 = true)
            ),
            now
        )
        assertEquals(
            alice,
            (fromSender as GroupMediaDownloadPlan.PeerSwarmPull).preferredPeerNxId
        )

        // Nobody online with a verified copy -> honest unavailable (no fake spinner).
        val unavailable = policy.resolveDownload(
            card, bob,
            listOf(GroupPeerHolder(alice, isSender = true, isOnline = false, hasVerifiedSha256 = false)),
            now
        )
        assertTrue(unavailable is GroupMediaDownloadPlan.Unavailable)
    }

    // ------------------------------------------------------------------ Privacy

    @Test
    fun groupPhonePrivacy_hidesNumbersUnlessSavedOrShared() {
        val members = listOf(
            GroupPhonePrivacy.MemberRecord(alice, "Sudesh"),
            GroupPhonePrivacy.MemberRecord(bob, "+91 98765 43210", "+919876543210"),
            GroupPhonePrivacy.MemberRecord(carol, "Carol", "+919111111111", phoneNumberSharedExplicitly = true),
            GroupPhonePrivacy.MemberRecord("NX-DAVE", "Dave", "+919222222222")
        )
        val views = GroupPhonePrivacy.sanitizeMembers(
            members = members,
            viewerNxId = alice,
            savedContactNxIds = setOf("NX-DAVE"),
            sharedNxIds = emptySet()
        )
        val byId = views.associateBy { it.nxId }

        assertFalse(byId.getValue(bob).phoneVisible)
        assertNull(byId.getValue(bob).phoneNumber)
        assertEquals(bob, byId.getValue(bob).subtitle)
        // A phone-shaped display name must also be masked.
        assertFalse(GroupPhonePrivacy.leaksPhoneNumber(byId.getValue(bob).displayName, "+919876543210"))

        assertTrue(byId.getValue(carol).phoneVisible)
        assertEquals("+919111111111", byId.getValue(carol).phoneNumber)

        assertTrue(byId.getValue("NX-DAVE").phoneVisible)
        assertEquals("+919222222222", byId.getValue("NX-DAVE").phoneNumber)

        // A rendered header for a stranger must not leak hidden digits.
        val header = "${byId.getValue(bob).displayName} · ${byId.getValue(bob).subtitle}"
        assertFalse(GroupPhonePrivacy.leaksPhoneNumber(header, "+919876543210"))
    }

    // ------------------------------------------------------------------ Transport / mesh / revoke

    @Test
    fun groupTransport_internetFirst_meshFallback_neverCarrierSms() {
        assertFalse(GroupTransportPolicy.CARRIER_SMS_ALLOWED_FOR_GROUPS)

        assertEquals(
            GroupTextRoute.INTERNET_WEBSOCKET,
            GroupTransportPolicy.decideTextTransport(GroupTransportPolicy.MODE_AUTO, true, false)
        )
        assertEquals(
            GroupTextRoute.NEARBY_MESH,
            GroupTransportPolicy.decideTextTransport(GroupTransportPolicy.MODE_AUTO, false, true)
        )
        assertEquals(
            GroupTextRoute.UNAVAILABLE,
            GroupTransportPolicy.decideTextTransport(GroupTransportPolicy.MODE_INTERNET, false, true)
        )
        // Media is never offline-routed; it waits for internet.
        assertEquals(
            GroupMediaRoute.QUEUED_UNTIL_ONLINE,
            GroupTransportPolicy.decideMediaTransport(GroupTransportPolicy.MODE_AUTO, false)
        )
        assertEquals(
            GroupMediaRoute.BLOCKED,
            GroupTransportPolicy.decideMediaTransport(GroupTransportPolicy.MODE_AUTO, true, true)
        )

        assertFalse(
            GroupPermissionPolicy.canSendText(GroupConfig.ROLE_MEMBER, GroupConfig.PERMISSION_ADMINS_ONLY)
        )
        assertTrue(
            GroupPermissionPolicy.canSendText(GroupConfig.ROLE_ADMIN, GroupConfig.PERMISSION_ADMINS_ONLY)
        )
    }

    @Test
    fun nearbyMesh_offlineGroupBroadcast_isSenderKeyEncrypted_andScopedToGroup() {
        val aliceCoordinator = GroupMembershipCryptoCoordinator()
        val bobCoordinator = GroupMembershipCryptoCoordinator()
        val distribution = aliceCoordinator.ensureInitialized(groupId, alice)
        bobCoordinator.acceptDistribution(distribution)

        val aliceMesh = GroupMeshBroadcaster(aliceCoordinator)
        val bobMesh = GroupMeshBroadcaster(bobCoordinator)

        assertTrue(aliceMesh.isEligible(GroupTransportPolicy.MODE_AUTO, internetAvailable = false, meshActive = true))
        assertFalse(aliceMesh.isEligible(GroupTransportPolicy.MODE_INTERNET, internetAvailable = false, meshActive = true))

        val packet = aliceMesh.broadcast(groupId, alice, text("Mesh hello"))
        assertEquals(GroupIdHasher.hash(groupId), packet.groupIdHash)
        assertArrayEquals(text("Mesh hello"), bobMesh.receive(groupId, packet))

        // A different group's member cannot match the hash or decrypt the envelope.
        assertNull(bobMesh.receive("GRP-STRANGERS", packet))

        assertEquals(2, aliceMesh.nextHop(packet)!!.hopLimit)
        assertNull(aliceMesh.nextHop(packet.copy(hopLimit = 1)))
    }

    @Test
    fun deleteForEveryone_wipesMessageAndLocalVault_butOnlyForAdminOrSender() {
        val adminPlan = GroupRevokePolicy.planDeleteForEveryone(
            groupId, "gmsg_1", bob, GroupConfig.ROLE_ADMIN, alice, listOf("r2_obj_1")
        )
        assertNotNull(adminPlan)
        assertEquals(setOf("gmsg_1", "r2_obj_1"), adminPlan!!.localWipeKeys())

        val senderPlan = GroupRevokePolicy.planDeleteForEveryone(
            groupId, "gmsg_2", alice, GroupConfig.ROLE_MEMBER, alice
        )
        assertNotNull(senderPlan)

        val memberPlan = GroupRevokePolicy.planDeleteForEveryone(
            groupId, "gmsg_3", carol, GroupConfig.ROLE_MEMBER, alice
        )
        assertNull(memberPlan)
    }

    @Test
    fun rawHexRoundTrip_neverLosesKeyMaterial() {
        val bytes = ByteArray(32) { (it * 7).toByte() }
        val hex = GroupKeyHex.encode(bytes)
        assertEquals(64, hex.length)
        assertArrayEquals(bytes, GroupKeyHex.decode(hex))
        assertNull(GroupKeyHex.decode("zz"))
        assertNull(GroupKeyHex.decode("abc"))
    }
}
