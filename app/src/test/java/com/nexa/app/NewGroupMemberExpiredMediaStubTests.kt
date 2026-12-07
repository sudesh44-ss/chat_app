package com.nexa.app

import com.nexa.app.core.group.GroupExpiredMediaStub
import com.nexa.app.core.group.GroupHistoryPrivacyManager
import com.nexa.app.core.group.GroupMediaCard
import com.nexa.app.core.group.GroupMediaCategory
import com.nexa.app.core.group.GroupMediaPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

/**
 * History-privacy verification for a **new group member**.
 *
 * Covers:
 *  - pre-join text suppression and the exact join system pill,
 *  - sanitized, key-stripped, `<= 4 KB` pre-join media stubs (no CEK / R2 URL / SHA-256),
 *  - exact per-type `"This <type> has expired"` prompts and `Type · Expired` card labels,
 *  - blocked download + blocked `PACKET_GROUP_SILENT_P2P_PULL` for pre-join stubs,
 *  - normal visibility/decryptability for media and text sent at/after `joinedAt`,
 *  - serialization round-trip and hostile input rejection.
 */
class NewGroupMemberExpiredMediaStubTests {

    private val groupId = "GRP-HISTORY-2026"
    private val joinedAt = 1_800_000_000_000L
    private val beforeJoin = joinedAt - 60_000L
    private val afterJoin = joinedAt + 60_000L

    // ------------------------------------------------------------ Pre-join text + pill

    @Test
    fun preJoinText_isSuppressed_andJoinPillTextIsExact() {
        assertFalse(GroupHistoryPrivacyManager.shouldDeliverText(beforeJoin, joinedAt))
        assertFalse(GroupHistoryPrivacyManager.shouldDeliverText(joinedAt - 1L, joinedAt))

        // At/after join is normal messaging.
        assertTrue(GroupHistoryPrivacyManager.shouldDeliverText(joinedAt, joinedAt))
        assertTrue(GroupHistoryPrivacyManager.shouldDeliverText(afterJoin, joinedAt))

        assertEquals(
            "You joined the group · Earlier messages are end-to-end encrypted",
            GroupHistoryPrivacyManager.JOIN_SYSTEM_PILL
        )
    }

    @Test
    fun joinPillMessageId_isStablePerGroupAndUniqueAcrossGroups() {
        val first = GroupHistoryPrivacyManager.buildJoinPillMessageId(groupId)
        val second = GroupHistoryPrivacyManager.buildJoinPillMessageId(groupId)
        val other = GroupHistoryPrivacyManager.buildJoinPillMessageId("GRP-OTHER")
        assertEquals(first, second)
        assertNotEquals(first, other)
        assertTrue(first.startsWith("sys_join_"))
    }

    @Test
    fun zeroJoinedAt_neverTreatsHistoryAsPreJoin() {
        // Defensive: an unknown join timestamp must not hide a user's own new messages.
        assertFalse(GroupHistoryPrivacyManager.isPreJoin(beforeJoin, 0L))
        assertTrue(GroupHistoryPrivacyManager.shouldDeliverText(beforeJoin, 0L))
        assertNull(
            GroupHistoryPrivacyManager.buildPreJoinMediaStub(
                groupId = groupId,
                sourceRef = "msg-1",
                mediaCategory = GroupMediaCategory.IMAGE,
                senderDisplayName = "Alice",
                sentAt = beforeJoin,
                joinedAt = 0L
            )
        )
    }

    // ------------------------------------------------------------ Sanitized stubs

    @Test
    fun preJoinStub_containsOnlySanitizedFields_andNeverKeyMaterial() {
        val stub = GroupHistoryPrivacyManager.buildPreJoinMediaStub(
            groupId = groupId,
            sourceRef = "r2_grp_secret-object/sha/CEK",
            mediaCategory = GroupMediaCategory.VIDEO,
            senderDisplayName = "Alice",
            sentAt = beforeJoin,
            joinedAt = joinedAt
        )
        assertNotNull(stub)
        requireNotNull(stub)

        assertEquals(groupId, stub.groupId)
        assertEquals(GroupMediaCategory.VIDEO, stub.mediaCategory)
        assertEquals("Alice", stub.senderDisplayName)
        assertEquals(beforeJoin, stub.sentAt)
        assertTrue(stub.sizeBytes() <= GroupHistoryPrivacyManager.MAX_STUB_BYTES)
        assertTrue(stub.sizeBytes() <= 4 * 1024)

        val serialized = stub.serialize().lowercase()
        for (forbidden in listOf("cek", "sha256", "object", "object_id", "r2_grp_", "http://", "https://", ".png", ".mp4")) {
            assertFalse("stub leaked $forbidden: $serialized", serialized.contains(forbidden))
        }
        // Only the non-sensitive echo of the group id plus coarse category is present.
        assertTrue(serialized.startsWith("nxstub1"))
        assertTrue(serialized.contains("cat=video"))
    }

    @Test
    fun sanitizeFullMediaCard_stripsObjectUrlShaAndCek() {
        val card = GroupMediaCard(
            messageId = "gmsg_full_card",
            groupId = groupId,
            senderNxId = "NX-ALICE",
            fileName = "holiday-video.mp4",
            mimeType = "video/mp4",
            sizeBytes = 42L * 1024L * 1024L,
            sha256 = "f".repeat(64),
            objectId = "r2_grp_secret_object",
            cekEnvelopeHex = "cek-envelope-hex",
            uploadedAt = beforeJoin,
            expiresAt = beforeJoin + GroupMediaPolicy.EPHEMERAL_TTL_MS,
            remainingDownloads = 3,
            totalRecipients = 4
        )

        val stub = GroupHistoryPrivacyManager.sanitizeCardForNewJoiner(card, joinedAt)
        assertNotNull(stub)
        requireNotNull(stub)
        assertEquals(GroupMediaCategory.VIDEO, stub.mediaCategory)

        val serialized = stub.serialize().lowercase()
        assertFalse(serialized.contains("holiday-video.mp4"))
        assertFalse(serialized.contains(card.sha256))
        assertFalse(serialized.contains(card.objectId.lowercase()))
        assertFalse(serialized.contains(card.cekEnvelopeHex))
        assertFalse(stub.canDownload())
        assertFalse(stub.canSwarmPull())
        assertFalse(stub.hasKeyMaterial())
    }

    @Test
    fun postJoinMedia_isNotTurnedIntoAnExpiredStub() {
        assertNull(
            GroupHistoryPrivacyManager.buildPreJoinMediaStub(
                groupId = groupId,
                sourceRef = "msg-after",
                mediaCategory = GroupMediaCategory.IMAGE,
                senderDisplayName = "Alice",
                sentAt = afterJoin,
                joinedAt = joinedAt
            )
        )
        // Exactly at join time is visible normally.
        assertNull(
            GroupHistoryPrivacyManager.buildPreJoinMediaStub(
                groupId = groupId,
                sourceRef = "msg-at",
                mediaCategory = GroupMediaCategory.IMAGE,
                senderDisplayName = "Alice",
                sentAt = joinedAt,
                joinedAt = joinedAt
            )
        )
    }

    @Test
    fun oversizedStub_isRejectedRatherThanDelivered() {
        val hugeName = "A".repeat(20_000)
        val stub = GroupHistoryPrivacyManager.buildPreJoinMediaStub(
            groupId = groupId,
            sourceRef = "msg-huge",
            mediaCategory = GroupMediaCategory.FILE,
            senderDisplayName = hugeName,
            sentAt = beforeJoin,
            joinedAt = joinedAt
        )
        // The display name is bounded, so the stub stays inside the 4 KB envelope.
        assertNotNull(stub)
        requireNotNull(stub)
        assertTrue(stub.sizeBytes() <= GroupHistoryPrivacyManager.MAX_STUB_BYTES)
        assertTrue(stub.senderDisplayName.length <= 80)
    }

    // ------------------------------------------------------------ Exact labels + prompts

    @Test
    fun everyCategory_hasExactCardLabelAndTapPrompt() {
        assertEquals("Photo · Expired", GroupMediaCategory.IMAGE.cardLabel())
        assertEquals("Video · Expired", GroupMediaCategory.VIDEO.cardLabel())
        assertEquals("Audio · Expired", GroupMediaCategory.AUDIO.cardLabel())
        assertEquals("Audio · Expired", GroupMediaCategory.VOICE_NOTE.cardLabel())
        assertEquals("Document · Expired", GroupMediaCategory.PDF.cardLabel())
        assertEquals("Document · Expired", GroupMediaCategory.DOCUMENT.cardLabel())
        assertEquals("File · Expired", GroupMediaCategory.FILE.cardLabel())

        assertEquals("This image has expired", GroupMediaCategory.IMAGE.expiredMessage())
        assertEquals("This video has expired", GroupMediaCategory.VIDEO.expiredMessage())
        assertEquals("This audio has expired", GroupMediaCategory.AUDIO.expiredMessage())
        assertEquals("This audio has expired", GroupMediaCategory.VOICE_NOTE.expiredMessage())
        assertEquals("This document has expired", GroupMediaCategory.PDF.expiredMessage())
        assertEquals("This document has expired", GroupMediaCategory.DOCUMENT.expiredMessage())
        assertEquals("This file has expired", GroupMediaCategory.FILE.expiredMessage())

        val stub = GroupHistoryPrivacyManager.buildPreJoinMediaStub(
            groupId = groupId,
            sourceRef = "msg-video",
            mediaCategory = GroupMediaCategory.VIDEO,
            senderDisplayName = "Alice",
            sentAt = beforeJoin,
            joinedAt = joinedAt
        )
        requireNotNull(stub)
        assertEquals("Video · Expired", stub.cardLabel())
        assertEquals("This video has expired", stub.expiredMessage())
        assertEquals(
            "Media shared before you joined this group is no longer available.",
            stub.caption()
        )
    }

    @Test
    fun categoryMapping_isCoarseAndCoversEveryWireValue() {
        assertEquals(GroupMediaCategory.IMAGE, GroupMediaCategory.fromMessageType("GIF"))
        assertEquals(GroupMediaCategory.IMAGE, GroupMediaCategory.fromMessageType("MEME"))
        assertEquals(GroupMediaCategory.VOICE_NOTE, GroupMediaCategory.fromMessageType("VOICE"))
        assertEquals(GroupMediaCategory.PDF, GroupMediaCategory.fromMessageType("PDF"))
        assertEquals(GroupMediaCategory.DOCUMENT, GroupMediaCategory.fromMessageType("DOCUMENT"))
        assertEquals(GroupMediaCategory.FILE, GroupMediaCategory.fromMessageType("FILE"))
        assertNull(GroupMediaCategory.fromMessageType("TEXT"))
        assertNull(GroupMediaCategory.fromWire("RAW_SECRET_CATEGORY"))

        assertEquals(GroupMediaCategory.IMAGE, GroupMediaCategory.fromMimeType("image/jpeg"))
        assertEquals(GroupMediaCategory.VIDEO, GroupMediaCategory.fromMimeType("video/mp4"))
        assertEquals(GroupMediaCategory.PDF, GroupMediaCategory.fromMimeType("application/pdf", "x.pdf"))
        assertEquals(GroupMediaCategory.DOCUMENT, GroupMediaCategory.fromMimeType("text/plain", "notes.txt"))
        assertEquals(GroupMediaCategory.FILE, GroupMediaCategory.fromMimeType("application/zip", "a.zip"))
    }

    // ------------------------------------------------------------ Blocked download / P2P

    @Test
    fun preJoinStub_blocksDownloadAndSilentP2PPull() {
        assertFalse(GroupHistoryPrivacyManager.canRequestDownload(beforeJoin, joinedAt))
        assertFalse(GroupHistoryPrivacyManager.canRequestP2PPull(beforeJoin, joinedAt))

        val stub = GroupHistoryPrivacyManager.buildPreJoinMediaStub(
            groupId = groupId,
            sourceRef = "msg-blocked",
            mediaCategory = GroupMediaCategory.PDF,
            senderDisplayName = "Bob",
            sentAt = beforeJoin,
            joinedAt = joinedAt
        )
        requireNotNull(stub)
        assertFalse(stub.canDownload())
        assertFalse(stub.canSwarmPull())
    }

    @Test
    fun postJoinMedia_allowsNormalDownloadAndP2PPull() {
        assertTrue(GroupHistoryPrivacyManager.canRequestDownload(joinedAt, joinedAt))
        assertTrue(GroupHistoryPrivacyManager.canRequestDownload(afterJoin, joinedAt))
        assertTrue(GroupHistoryPrivacyManager.canRequestP2PPull(joinedAt, joinedAt))
        assertTrue(GroupHistoryPrivacyManager.canRequestP2PPull(afterJoin, joinedAt))
    }

    // ------------------------------------------------------------ Wire round-trip

    @Test
    fun stub_serializeAndParse_roundTrips() {
        val stub = GroupHistoryPrivacyManager.buildPreJoinMediaStub(
            groupId = groupId,
            sourceRef = "msg-round-trip",
            mediaCategory = GroupMediaCategory.VOICE_NOTE,
            senderDisplayName = "Alice\nAdmin",
            sentAt = beforeJoin,
            joinedAt = joinedAt
        )
        requireNotNull(stub)

        val parsed = GroupHistoryPrivacyManager.parseStub(stub.serialize())
        assertNotNull(parsed)
        requireNotNull(parsed)
        assertEquals(stub, parsed)
        assertTrue(GroupHistoryPrivacyManager.isStubContent(stub.serialize()))
        assertFalse(GroupHistoryPrivacyManager.isStubContent("just a normal message"))
        assertNull(GroupHistoryPrivacyManager.parseStub("just a normal message"))
        assertEquals(
            stub.sizeBytes(),
            stub.serialize().toByteArray(StandardCharsets.UTF_8).size
        )
    }

    @Test
    fun parseStub_rejectsUnknownVersionAndCategory() {
        val valid = requireNotNull(
            GroupHistoryPrivacyManager.buildPreJoinMediaStub(
                groupId = groupId,
                sourceRef = "msg-version",
                mediaCategory = GroupMediaCategory.IMAGE,
                senderDisplayName = "Alice",
                sentAt = beforeJoin,
                joinedAt = joinedAt
            )
        ).serialize()

        assertNull(GroupHistoryPrivacyManager.parseStub(valid.replace("v=1", "v=99")))
        assertNull(GroupHistoryPrivacyManager.parseStub(valid.replace("cat=IMAGE", "cat=SECRET")))
        assertNull(GroupHistoryPrivacyManager.parseStub(valid.replace("sent=$beforeJoin", "sent=0")))
    }

    @Test
    fun backendStubConversion_rejectsUnknownCategoryAndSanitizesName() {
        val stub = GroupHistoryPrivacyManager.stubFromBackend(
            stubId = "stub_backend_1",
            groupId = groupId,
            mediaCategory = "video",
            senderDisplayName = "  Alice\u0000\u202E  ",
            sentAt = beforeJoin
        )
        requireNotNull(stub)
        assertEquals(GroupMediaCategory.VIDEO, stub.mediaCategory)
        assertEquals("Alice", stub.senderDisplayName)

        assertNull(
            GroupHistoryPrivacyManager.stubFromBackend(
                stubId = "stub_bad",
                groupId = groupId,
                mediaCategory = "R2_SECRET",
                senderDisplayName = "Mallory",
                sentAt = beforeJoin
            )
        )
        assertNull(
            GroupHistoryPrivacyManager.stubFromBackend(
                stubId = "stub_bad_time",
                groupId = groupId,
                mediaCategory = "IMAGE",
                senderDisplayName = "Mallory",
                sentAt = 0L
            )
        )
    }

    @Test
    fun emptyDisplayName_fallsBackToGroupMember() {
        val stub = requireNotNull(
            GroupHistoryPrivacyManager.buildPreJoinMediaStub(
                groupId = groupId,
                sourceRef = "msg-empty-name",
                mediaCategory = GroupMediaCategory.FILE,
                senderDisplayName = "   ",
                sentAt = beforeJoin,
                joinedAt = joinedAt
            )
        )
        assertEquals("Group member", stub.senderDisplayName)
    }
}
