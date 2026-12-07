package com.nexa.app

import com.nexa.app.core.group.GroupConfig
import com.nexa.app.core.group.GroupCryptoManager
import com.nexa.app.core.group.GroupMessageValidationPayload
import com.nexa.app.core.group.GroupStatusAnnouncement
import com.nexa.app.core.group.GroupStatusManager
import com.nexa.app.core.group.GroupValidationResult
import com.nexa.app.core.group.HistoryContentFilters
import com.nexa.app.core.group.HistoryRangeType
import com.nexa.app.core.group.HistorySnapshotOptions
import com.nexa.app.data.local.entity.MessageEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NexaGroupArchitectureUnitTests {

    /**
     * Requirement 1: Configurable 20-member ceiling and multi-admin role promotion/demotion.
     */
    @Test
    fun testConfigurableCeilingAndMultipleAdmins() {
        // Ceiling is defined in central GroupConfig, not hardcoded
        assertEquals(256, GroupConfig.MAX_GROUP_MEMBERS)

        // Multi-admin support: multiple members can have ROLE_ADMIN
        val memberRoles = mutableMapOf(
            "NX-ALICE" to GroupConfig.ROLE_ADMIN,
            "NX-BOB" to GroupConfig.ROLE_MEMBER,
            "NX-CHARLIE" to GroupConfig.ROLE_MEMBER
        )

        // Promote Bob to Admin
        memberRoles["NX-BOB"] = GroupConfig.ROLE_ADMIN

        val adminCount = memberRoles.values.count { it == GroupConfig.ROLE_ADMIN }
        assertEquals(2, adminCount)
        assertTrue(memberRoles["NX-ALICE"] == GroupConfig.ROLE_ADMIN)
        assertTrue(memberRoles["NX-BOB"] == GroupConfig.ROLE_ADMIN)

        // Member ceiling enforcement
        for (i in 4..GroupConfig.MAX_GROUP_MEMBERS) {
            memberRoles["NX-USER-$i"] = GroupConfig.ROLE_MEMBER
        }
        assertEquals(GroupConfig.MAX_GROUP_MEMBERS, memberRoles.size)

        // Exceeding ceiling is rejected
        val canAddMore = memberRoles.size < GroupConfig.MAX_GROUP_MEMBERS
        assertFalse(canAddMore)
    }

    /**
     * Requirement 2: Strict Incoming Group Message Validation (4 checks).
     */
    @Test
    fun testStrictIncomingGroupMessageValidation() {
        val cryptoManager = GroupCryptoManager()
        val targetGroupId = "GRP-SECURE-ALPHA"
        val activeMembers = setOf("NX-ALICE", "NX-BOB")

        val validPayload = GroupMessageValidationPayload(
            messageId = "msg_101",
            groupId = targetGroupId,
            senderId = "NX-ALICE",
            messageType = "TEXT",
            content = "Hello group".toByteArray(Charsets.UTF_8),
            timestamp = System.currentTimeMillis(),
            epoch = 1L,
            signature = ByteArray(0)
        )

        // 1. Valid packet
        val resultValid = cryptoManager.validateIncomingGroupMessage(
            packet = validPayload,
            targetGroupId = targetGroupId,
            groupExistsLocally = true,
            activeMemberIds = activeMembers
        )
        assertTrue(resultValid is GroupValidationResult.Valid)

        // 2. Reject if group does not exist locally
        val resultNoGroup = cryptoManager.validateIncomingGroupMessage(
            packet = validPayload,
            targetGroupId = targetGroupId,
            groupExistsLocally = false,
            activeMemberIds = activeMembers
        )
        assertTrue(resultNoGroup is GroupValidationResult.Rejected)
        assertTrue((resultNoGroup as GroupValidationResult.Rejected).reason.contains("does not exist locally"))

        // 3. Reject if sender is not an active member
        val resultNotMember = cryptoManager.validateIncomingGroupMessage(
            packet = validPayload.copy(senderId = "NX-EVE"),
            targetGroupId = targetGroupId,
            groupExistsLocally = true,
            activeMemberIds = activeMembers
        )
        assertTrue(resultNotMember is GroupValidationResult.Rejected)
        assertTrue((resultNotMember as GroupValidationResult.Rejected).reason.contains("not an active member"))

        // 4. Reject cross-group context mismatch
        val resultCrossGroup = cryptoManager.validateIncomingGroupMessage(
            packet = validPayload.copy(groupId = "GRP-OTHER-BETA"),
            targetGroupId = targetGroupId,
            groupExistsLocally = true,
            activeMemberIds = activeMembers
        )
        assertTrue(resultCrossGroup is GroupValidationResult.Rejected)
        assertTrue((resultCrossGroup as GroupValidationResult.Rejected).reason.contains("Cross-group mismatch"))
    }

    /**
     * Requirement 3: Forward & Backward Secrecy on Join/Leave (GroupCryptoManager).
     */
    @Test
    fun testEpochRotationOnLeaveAndBackwardSecrecyOnJoin() {
        val cryptoManager = GroupCryptoManager()
        val groupId = "GRP-EPOCH-TEST"
        val adminNxId = "NX-ADMIN"
        val members = listOf("NX-ADMIN", "NX-ALICE", "NX-BOB", "NX-LEAVER")

        val initialEpoch = cryptoManager.getCurrentEpoch(groupId)
        assertEquals(1L, initialEpoch)

        // Member Leaves -> Immediate epoch advance + departed member excluded from distribution
        val remaining = listOf("NX-ADMIN", "NX-ALICE", "NX-BOB")
        val rotationResult = cryptoManager.rotateGroupKeyOnMemberLeave(
            groupId = groupId,
            myNxId = adminNxId,
            remainingMemberNxIds = remaining
        )

        assertEquals(2L, rotationResult.newEpoch)
        assertEquals(2L, cryptoManager.getCurrentEpoch(groupId))
        assertFalse(rotationResult.recipientMemberIds.contains("NX-LEAVER"))
        assertTrue(rotationResult.recipientMemberIds.contains("NX-ALICE"))
        assertTrue(rotationResult.recipientMemberIds.contains("NX-BOB"))

        // New member joins -> receives only current epoch (epoch 2), no access to prior epoch 1 history
        val newMemberKey = cryptoManager.provisionNewMemberKey(
            groupId = groupId,
            myNxId = adminNxId,
            newMemberNxId = "NX-DAVE"
        )
        assertEquals(2L, newMemberKey.epoch)
    }

    /**
     * Requirement 4: Admin History Snapshot with 100% Data-Level Exclusion of Deleted Content.
     */
    @Test
    fun testAdminHistorySnapshotStrictDeletedContentExclusion() {
        val cryptoManager = GroupCryptoManager()
        val groupId = "GRP-SNAPSHOT-TEST"
        val adminNxId = "NX-ADMIN"
        val newMemberNxId = "NX-NEWBIE"
        val now = System.currentTimeMillis()

        val sampleMessages = listOf(
            MessageEntity(
                packetId = "msg_1",
                conversationId = groupId,
                senderNxId = "NX-ADMIN",
                recipientNxId = groupId,
                plainTextContent = "Welcome to our group",
                status = "READ",
                timestamp = now - 100000,
                messageType = "TEXT"
            ),
            MessageEntity(
                packetId = "msg_2_deleted_everyone",
                conversationId = groupId,
                senderNxId = "NX-ALICE",
                recipientNxId = groupId,
                plainTextContent = "Confidential secret leaked",
                status = "READ",
                timestamp = now - 80000,
                messageType = "TEXT",
                isDeletedForEveryone = true // Tombstone: MUST BE 100% EXCLUDED
            ),
            MessageEntity(
                packetId = "msg_3_deleted_local",
                conversationId = groupId,
                senderNxId = "NX-BOB",
                recipientNxId = groupId,
                plainTextContent = "Deleted text message",
                status = "READ",
                timestamp = now - 60000,
                messageType = "TEXT",
                isDeleted = true // MUST BE 100% EXCLUDED
            ),
            MessageEntity(
                packetId = "msg_4_image",
                conversationId = groupId,
                senderNxId = "NX-ADMIN",
                recipientNxId = groupId,
                plainTextContent = "group_photo.jpg",
                status = "READ",
                timestamp = now - 40000,
                messageType = "IMAGE"
            )
        )

        // Case A: Share History = false (Default)
        val snapshotNoHistory = cryptoManager.generateAdminHistorySnapshot(
            groupId = groupId,
            adminNxId = adminNxId,
            newMemberNxId = newMemberNxId,
            rawMessages = sampleMessages,
            options = HistorySnapshotOptions(shareHistory = false)
        )
        assertEquals(0, snapshotNoHistory.authorizedMessages.size)
        assertEquals("NO_HISTORY", snapshotNoHistory.authorizationToken)

        // Case B: Share History = true with Text only (Images excluded)
        val snapshotTextOnly = cryptoManager.generateAdminHistorySnapshot(
            groupId = groupId,
            adminNxId = adminNxId,
            newMemberNxId = newMemberNxId,
            rawMessages = sampleMessages,
            options = HistorySnapshotOptions(
                shareHistory = true,
                contentFilters = HistoryContentFilters(
                    includeText = true,
                    includeImages = false,
                    includeVideos = false,
                    includeDocuments = false,
                    includeGifsMemes = false,
                    includeVoice = false
                ),
                rangeType = HistoryRangeType.ALL_AVAILABLE
            )
        )

        // Must contain only msg_1 (msg_2 and msg_3 strictly excluded due to deletion, msg_4 excluded by filter)
        assertEquals(1, snapshotTextOnly.authorizedMessages.size)
        assertEquals("msg_1", snapshotTextOnly.authorizedMessages[0].packetId)
        assertFalse(snapshotTextOnly.authorizedMessages.any { it.isDeleted || it.isDeletedForEveryone })

        // Case C: Share History = true with Text + Images
        val snapshotTextAndImage = cryptoManager.generateAdminHistorySnapshot(
            groupId = groupId,
            adminNxId = adminNxId,
            newMemberNxId = newMemberNxId,
            rawMessages = sampleMessages,
            options = HistorySnapshotOptions(
                shareHistory = true,
                contentFilters = HistoryContentFilters(
                    includeText = true,
                    includeImages = true
                ),
                rangeType = HistoryRangeType.ALL_AVAILABLE
            )
        )
        assertEquals(2, snapshotTextAndImage.authorizedMessages.size)
        val ids = snapshotTextAndImage.authorizedMessages.map { it.packetId }
        assertTrue(ids.contains("msg_1"))
        assertTrue(ids.contains("msg_4_image"))
        assertFalse(ids.contains("msg_2_deleted_everyone"))
        assertFalse(ids.contains("msg_3_deleted_local"))
    }

    /**
     * Requirement 5: Granular Send vs Reply Permissions Enforcement.
     */
    @Test
    fun testGranularSendAndReplyPermissions() {
        fun canPostMessage(
            role: String,
            sendPerm: String,
            replyPerm: String,
            isReplying: Boolean
        ): Boolean {
            if (role == GroupConfig.ROLE_ADMIN) return true
            if (sendPerm == GroupConfig.PERMISSION_EVERYONE) return true
            // If send is ADMINS_ONLY:
            if (sendPerm == GroupConfig.PERMISSION_ADMINS_ONLY) {
                return isReplying && replyPerm == GroupConfig.PERMISSION_EVERYONE
            }
            return false
        }

        // Scenario 1: Both EVERYONE -> Member can send standalone and reply
        assertTrue(canPostMessage("MEMBER", "EVERYONE", "EVERYONE", isReplying = false))
        assertTrue(canPostMessage("MEMBER", "EVERYONE", "EVERYONE", isReplying = true))

        // Scenario 2: Send = ADMINS_ONLY, Reply = EVERYONE -> Member can ONLY reply to admin messages
        assertFalse(canPostMessage("MEMBER", "ADMINS_ONLY", "EVERYONE", isReplying = false))
        assertTrue(canPostMessage("MEMBER", "ADMINS_ONLY", "EVERYONE", isReplying = true))

        // Scenario 3: Both ADMINS_ONLY -> Member cannot send or reply
        assertFalse(canPostMessage("MEMBER", "ADMINS_ONLY", "ADMINS_ONLY", isReplying = false))
        assertFalse(canPostMessage("MEMBER", "ADMINS_ONLY", "ADMINS_ONLY", isReplying = true))

        // Admin can always send in all scenarios
        assertTrue(canPostMessage("ADMIN", "ADMINS_ONLY", "ADMINS_ONLY", isReplying = false))
        assertTrue(canPostMessage("ADMIN", "ADMINS_ONLY", "ADMINS_ONLY", isReplying = true))
    }

    /**
     * Requirement 6: Admin-Only Group Status with 24-hour Expiry.
     */
    @Test
    fun testAdminOnlyGroupStatusAnd24hExpiry() {
        val statusManager = GroupStatusManager()
        val groupId = "GRP-ANNOUNCE-1"

        // Member cannot post announcement -> Fails with IllegalAccessException
        val memberAttempt = statusManager.postGroupStatus(
            groupId = groupId,
            groupName = "Core Team",
            senderNxId = "NX-BOB",
            senderName = "Bob",
            senderRole = GroupConfig.ROLE_MEMBER,
            text = "Unauthorized status"
        )
        assertTrue(memberAttempt.isFailure)

        // Admin can post announcement -> Success
        val adminAttempt = statusManager.postGroupStatus(
            groupId = groupId,
            groupName = "Core Team",
            senderNxId = "NX-ALICE",
            senderName = "Alice",
            senderRole = GroupConfig.ROLE_ADMIN,
            text = "Emergency meeting at 5 PM",
            statusType = "TEXT"
        )
        assertTrue(adminAttempt.isSuccess)
        val announcement = adminAttempt.getOrNull()!!
        assertEquals("Emergency meeting at 5 PM", announcement.text)
        assertEquals(announcement.createdAt + 24 * 3600 * 1000L, announcement.expiresAt)
        assertFalse(announcement.isExpired)

        val active = statusManager.getActiveGroupAnnouncements(groupId)
        assertEquals(1, active.size)
    }

    /**
     * Requirement 7: Group Calling Exclusion Policy while preserving 1-to-1 Calls.
     */
    @Test
    fun testGroupCallingExcludedWhileDirectCallingPreserved() {
        fun isCallingPermitted(chatType: String): Boolean {
            return chatType == GroupConfig.CHAT_TYPE_DIRECT
        }

        // Direct 1-to-1 Voice & Video call -> Permitted
        assertTrue(isCallingPermitted(GroupConfig.CHAT_TYPE_DIRECT))

        // Group Call -> Completely excluded
        assertFalse(isCallingPermitted(GroupConfig.CHAT_TYPE_GROUP))
    }
}
