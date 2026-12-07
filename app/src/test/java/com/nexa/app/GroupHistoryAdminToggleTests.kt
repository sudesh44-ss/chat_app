package com.nexa.app

import com.nexa.app.core.group.GroupConfig
import com.nexa.app.core.group.GroupHistoryPrivacyManager
import com.nexa.app.core.group.GroupMediaCategory
import com.nexa.app.core.group.GroupNewMemberHistoryPolicy
import com.nexa.app.core.group.HistoryContentFilters
import com.nexa.app.core.group.HistoryRangeType
import com.nexa.app.core.group.HistorySnapshotOptions
import com.nexa.app.core.group.NewMemberHistoryMode
import com.nexa.app.data.local.entity.MessageEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Admin-controlled `Chat History for New Members` behaviour.
 *
 * Covers:
 *  - admin-only toggle semantics and fail-closed wire parsing,
 *  - exact UI labels/subtitles for `Text Only` and `Hidden`,
 *  - TEXT_ONLY: earlier text visible, earlier media only as `<= 4 KB` expired stubs,
 *  - HIDDEN: earlier text suppressed and a join pill required,
 *  - pre-join download / silent P2P pull always blocked,
 *  - snapshot options constrained so media keys can never be shared.
 */
class GroupHistoryAdminToggleTests {

    private val groupId = "GRP-ADMIN-HISTORY-2026"
    private val joinedAt = 1_800_000_000_000L
    private val beforeJoin = joinedAt - 120_000L
    private val afterJoin = joinedAt + 120_000L

    private fun message(
        id: String,
        type: String,
        at: Long,
        sender: String = "NX-ALICE",
        text: String = "hello",
        deleted: Boolean = false
    ) = MessageEntity(
        packetId = id,
        conversationId = groupId,
        senderNxId = sender,
        recipientNxId = groupId,
        plainTextContent = text,
        status = "DELIVERED",
        timestamp = at,
        isOutgoing = false,
        messageType = type,
        isDeleted = deleted,
        isDeletedForEveryone = deleted
    )

    private fun history(): List<MessageEntity> = listOf(
        message("m-text-old", "TEXT", beforeJoin, text = "earlier discussion"),
        message("m-image-old", "IMAGE", beforeJoin + 1_000L, text = "r2_grp_secret_object?cek=deadbeef"),
        message("m-video-old", "VIDEO", beforeJoin + 2_000L, text = "r2_grp_secret_object?cek=deadbeef"),
        message("m-file-old", "FILE", beforeJoin + 3_000L, text = "r2_grp_secret_object?cek=deadbeef"),
        message("m-deleted-old", "TEXT", beforeJoin + 4_000L, text = "deleted secret", deleted = true),
        message("m-text-at", "TEXT", joinedAt, text = "welcome at join"),
        message("m-text-new", "TEXT", afterJoin, text = "new discussion"),
        message("m-image-new", "IMAGE", afterJoin + 1_000L, text = "fresh upload")
    )

    // ------------------------------------------------------------ Admin toggle

    @Test
    fun onlyAdminsCanToggleHistoryMode() {
        assertTrue(GroupNewMemberHistoryPolicy.canToggle(GroupConfig.ROLE_ADMIN))
        assertTrue(GroupNewMemberHistoryPolicy.canToggle(" admin "))
        assertFalse(GroupNewMemberHistoryPolicy.canToggle(GroupConfig.ROLE_MEMBER))
        assertFalse(GroupNewMemberHistoryPolicy.canToggle("moderator"))
        assertFalse(GroupNewMemberHistoryPolicy.canToggle(null))
        assertFalse(GroupNewMemberHistoryPolicy.canToggle(""))
    }

    @Test
    fun wireParsingFailsClosedToHidden() {
        assertEquals(NewMemberHistoryMode.TEXT_ONLY, NewMemberHistoryMode.fromWire("TEXT_ONLY"))
        assertEquals(NewMemberHistoryMode.TEXT_ONLY, NewMemberHistoryMode.fromWire(" text_only "))
        assertEquals(NewMemberHistoryMode.HIDDEN, NewMemberHistoryMode.fromWire("HIDDEN"))
        assertEquals(NewMemberHistoryMode.HIDDEN, NewMemberHistoryMode.fromWire("EVERYTHING"))
        assertEquals(NewMemberHistoryMode.HIDDEN, NewMemberHistoryMode.fromWire(""))
        assertEquals(NewMemberHistoryMode.HIDDEN, NewMemberHistoryMode.fromWire(null))
        assertEquals(NewMemberHistoryMode.HIDDEN, NewMemberHistoryMode.fromWire("VISIBLE"))
    }

    @Test
    fun modeLabelsAndSubtitlesAreExact() {
        assertEquals("Text Only", NewMemberHistoryMode.TEXT_ONLY.displayLabel)
        assertEquals("Hidden", NewMemberHistoryMode.HIDDEN.displayLabel)
        assertEquals(
            "New members can read past text messages (prior media expired)",
            NewMemberHistoryMode.TEXT_ONLY.subtitle
        )
        assertEquals(
            "Earlier messages are hidden for new members",
            NewMemberHistoryMode.HIDDEN.subtitle
        )
    }

    // ------------------------------------------------------------ TEXT_ONLY plan

    @Test
    fun textOnly_showsEarlierTextButNeverEarlierMedia() {
        val plan = GroupNewMemberHistoryPolicy.planForNewMember(
            mode = NewMemberHistoryMode.TEXT_ONLY,
            groupId = groupId,
            joinedAt = joinedAt,
            messages = history(),
            senderDisplayNames = mapOf("NX-ALICE" to "Alice")
        )

        assertEquals(listOf("m-text-old"), plan.visibleTextMessages.map { it.packetId })
        assertFalse(plan.showJoinPill)
        assertTrue(plan.includeHistoricalText)

        // Only pre-join media becomes a stub; post-join media is untouched. Stub ids are hashed,
        // so we assert on the coarse category instead of the source ref.
        val stubCategories = plan.expiredMediaStubs.map { it.mediaCategory }.toSet()
        assertTrue(stubCategories.contains(GroupMediaCategory.IMAGE))
        assertTrue(stubCategories.contains(GroupMediaCategory.VIDEO))
        assertTrue(stubCategories.contains(GroupMediaCategory.FILE))
        assertEquals(3, plan.expiredMediaStubs.size)

        // Deleted-for-everyone and at/after-join messages never appear in the history plan.
        assertFalse(plan.visibleTextMessages.any { it.packetId == "m-deleted-old" })
        assertFalse(plan.visibleTextMessages.any { it.packetId == "m-text-at" })
        assertFalse(plan.visibleTextMessages.any { it.packetId == "m-text-new" })
    }

    @Test
    fun textOnly_stubsNeverLeakKeysAndStayUnder4KB() {
        val plan = GroupNewMemberHistoryPolicy.planForNewMember(
            mode = NewMemberHistoryMode.TEXT_ONLY,
            groupId = groupId,
            joinedAt = joinedAt,
            messages = history(),
            senderDisplayNames = mapOf("NX-ALICE" to "Alice")
        )
        assertTrue(plan.expiredMediaStubs.isNotEmpty())
        for (stub in plan.expiredMediaStubs) {
            assertTrue(stub.sizeBytes() <= GroupHistoryPrivacyManager.MAX_STUB_BYTES)
            assertTrue(stub.sizeBytes() <= 4 * 1024)
            assertFalse(stub.canDownload())
            assertFalse(stub.canSwarmPull())
            assertFalse(stub.hasKeyMaterial())

            val serialized = stub.serialize().lowercase()
            for (forbidden in listOf("cek", "deadbeef", "sha256", "object", "r2_grp_", "http://", "https://")) {
                assertFalse("stub leaked $forbidden: $serialized", serialized.contains(forbidden))
            }
        }
        val videoStub = plan.expiredMediaStubs.first {
            it.mediaCategory == GroupMediaCategory.VIDEO
        }
        assertEquals("This video has expired", videoStub.expiredMessage())
        assertEquals("Video · Expired", videoStub.cardLabel())
    }

    // ------------------------------------------------------------ HIDDEN plan

    @Test
    fun hidden_suppressesEarlierTextAndRequiresJoinPill() {
        val plan = GroupNewMemberHistoryPolicy.planForNewMember(
            mode = NewMemberHistoryMode.HIDDEN,
            groupId = groupId,
            joinedAt = joinedAt,
            messages = history(),
            senderDisplayNames = mapOf("NX-ALICE" to "Alice")
        )

        assertTrue(plan.visibleTextMessages.isEmpty())
        assertTrue(plan.showJoinPill)
        assertFalse(plan.includeHistoricalText)
        assertEquals(
            "You joined the group · Earlier messages are end-to-end encrypted",
            GroupHistoryPrivacyManager.JOIN_SYSTEM_PILL
        )

        // Media still only ever appears as sanitized stubs, even in HIDDEN.
        assertTrue(plan.expiredMediaStubs.isNotEmpty())
        assertTrue(plan.expiredMediaStubs.all { !it.hasKeyMaterial() && !it.canDownload() })
    }

    @Test
    fun textVisibilityRespectsModeAndJoinBoundary() {
        assertTrue(
            GroupNewMemberHistoryPolicy.textVisibleToNewMember(
                NewMemberHistoryMode.TEXT_ONLY, beforeJoin, joinedAt
            )
        )
        assertFalse(
            GroupNewMemberHistoryPolicy.textVisibleToNewMember(
                NewMemberHistoryMode.HIDDEN, beforeJoin, joinedAt
            )
        )
        assertTrue(
            GroupNewMemberHistoryPolicy.textVisibleToNewMember(
                NewMemberHistoryMode.TEXT_ONLY, joinedAt, joinedAt
            )
        )
        assertTrue(
            GroupNewMemberHistoryPolicy.textVisibleToNewMember(
                NewMemberHistoryMode.HIDDEN, afterJoin, joinedAt
            )
        )
    }

    // ------------------------------------------------------------ Blocked media

    @Test
    fun preJoinMediaIsNeverDownloadableOrSwarmPulledInEitherMode() {
        for (mode in NewMemberHistoryMode.values()) {
            assertFalse(GroupNewMemberHistoryPolicy.canDownloadPreJoinMedia(mode))
            assertFalse(GroupNewMemberHistoryPolicy.canSwarmPullPreJoinMedia(mode))
        }
    }

    // ------------------------------------------------------------ Snapshot constraints

    @Test
    fun hiddenModeDisablesManualHistorySharing() {
        val requested = HistorySnapshotOptions(
            shareHistory = true,
            contentFilters = HistoryContentFilters(
                includeText = true,
                includeImages = true,
                includeVideos = true,
                includeDocuments = true,
                includeGifsMemes = true,
                includeVoice = true
            ),
            rangeType = HistoryRangeType.LAST_30_DAYS
        )
        val constrained = GroupNewMemberHistoryPolicy.constrainedSnapshotOptions(
            NewMemberHistoryMode.HIDDEN,
            requested
        )
        assertFalse(constrained.shareHistory)
    }

    @Test
    fun textOnlyModeForcesTextOnlyAndDisablesEveryMediaFilter() {
        val requested = HistorySnapshotOptions(
            shareHistory = true,
            contentFilters = HistoryContentFilters(
                includeText = false,
                includeImages = true,
                includeVideos = true,
                includeDocuments = true,
                includeGifsMemes = true,
                includeVoice = true
            ),
            rangeType = HistoryRangeType.ALL_AVAILABLE
        )
        val constrained = GroupNewMemberHistoryPolicy.constrainedSnapshotOptions(
            NewMemberHistoryMode.TEXT_ONLY,
            requested
        )
        assertTrue(constrained.shareHistory)
        assertTrue(constrained.contentFilters.includeText)
        assertFalse(constrained.contentFilters.includeImages)
        assertFalse(constrained.contentFilters.includeVideos)
        assertFalse(constrained.contentFilters.includeDocuments)
        assertFalse(constrained.contentFilters.includeGifsMemes)
        assertFalse(constrained.contentFilters.includeVoice)
    }

    @Test
    fun defaultModeIsHiddenAndRequiresPill() {
        assertEquals(NewMemberHistoryMode.HIDDEN, NewMemberHistoryMode.fromWire(null))
        assertTrue(NewMemberHistoryMode.HIDDEN.requiresJoinPill)
        assertFalse(NewMemberHistoryMode.TEXT_ONLY.requiresJoinPill)
        assertNotNull(GroupHistoryPrivacyManager.buildJoinPillMessageId(groupId))
    }
}
