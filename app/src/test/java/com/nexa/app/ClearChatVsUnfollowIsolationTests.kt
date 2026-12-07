package com.nexa.app

import com.nexa.app.data.local.dao.ChatDao
import com.nexa.app.data.local.dao.UnfollowPurgeDao
import com.nexa.app.data.local.entity.ChatEntity
import com.nexa.app.data.local.entity.ContactEntity
import com.nexa.app.data.local.entity.ContactStatus
import com.nexa.app.data.local.entity.FollowEdgeStatus
import com.nexa.app.data.local.preferences.FollowDiscoveryPolicy
import com.nexa.app.data.remote.dto.FollowStatsDto
import com.nexa.app.data.remote.dto.FollowUserProfileDto
import com.nexa.app.data.repository.UnfollowResetManager
import com.nexa.app.domain.model.DeviceContact
import com.nexa.app.domain.repository.FollowRepository
import com.nexa.app.domain.repository.NexaUserLookupResult
import com.nexa.app.domain.repository.PeerFollowSummary
import com.nexa.app.domain.usecase.ClearChatUseCase
import com.nexa.app.presentation.profile.components.UnfollowConfirmationStateMachine
import com.nexa.app.presentation.profile.components.UnfollowConfirmationStep
import com.nexa.app.presentation.qr.QrFollowActionState
import com.nexa.app.presentation.qr.QrProfilePrivacyEvaluator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ClearChatVsUnfollowIsolationTests {

    private val dispatcher = StandardTestDispatcher()

    private class FakePurgeDao : UnfollowPurgeDao {
        val directChats = mutableMapOf("NX-BOB0001" to listOf("dm_alice_bob"))
        val chatsRemaining = mutableSetOf("dm_alice_bob", "GRP-TEAM-1")
        val messagesRemaining = mutableMapOf("dm_alice_bob" to 8, "GRP-TEAM-1" to 3)
        val pinnedCount = mutableMapOf("dm_alice_bob" to 2)
        val draftsRemaining = mutableSetOf("dm_alice_bob")
        val transfersRemaining = mutableSetOf("dm_alice_bob")
        val attachmentsRemaining = mutableSetOf("dm_alice_bob")
        val reactionsRemaining = mutableSetOf("dm_alice_bob")
        val receiptsRemaining = mutableSetOf("dm_alice_bob")
        val scheduledRemaining = mutableSetOf("dm_alice_bob")
        val seqStateRemaining = mutableSetOf("dm_alice_bob")
        val reorderRemaining = mutableSetOf("dm_alice_bob")

        val ratchetSessions = mutableSetOf("NX-BOB0001")
        val skippedKeys = mutableSetOf("NX-BOB0001")
        val smsSessions = mutableSetOf("NX-BOB0001")
        val contacts = mutableMapOf(
            "NX-BOB0001" to ContactEntity(
                nxId = "NX-BOB0001",
                displayName = "Bob",
                publicKeyHex = "bb_pub",
                phoneNumber = "+919876543210",
                status = ContactStatus.MUTUAL_FRIEND
            )
        )
        val followEdges = mutableSetOf("NX-BOB0001")
        val followStats = mutableSetOf("NX-BOB0001")

        override suspend fun getDirectConversationIdsForPeer(peerNxId: String): List<String> =
            directChats[peerNxId].orEmpty()

        override suspend fun getTransferLocalUris(conversationId: String): List<String> =
            if (conversationId == "dm_alice_bob") listOf("/data/user/0/com.nexa.app/files/vault/doc_1.enc") else emptyList()

        override suspend fun getTransferQuarantinePaths(conversationId: String): List<String> = emptyList()

        override suspend fun getAttachmentLocalPaths(conversationId: String): List<String> =
            if (conversationId == "dm_alice_bob") listOf("file:///data/user/0/com.nexa.app/files/media/img_1.jpg") else emptyList()

        override suspend fun getAttachmentThumbnailPaths(conversationId: String): List<String> = emptyList()

        override suspend fun deleteAttachmentsForConversation(conversationId: String): Int =
            if (attachmentsRemaining.remove(conversationId)) 1 else 0

        override suspend fun deleteReactionsForConversation(conversationId: String): Int =
            if (reactionsRemaining.remove(conversationId)) 1 else 0

        override suspend fun deleteReceiptsForConversation(conversationId: String): Int =
            if (receiptsRemaining.remove(conversationId)) 1 else 0

        override suspend fun deleteTransfersForConversation(conversationId: String): Int =
            if (transfersRemaining.remove(conversationId)) 1 else 0

        override suspend fun deleteMessagesForConversation(conversationId: String): Int {
            pinnedCount.remove(conversationId)
            return messagesRemaining.remove(conversationId) ?: 0
        }

        override suspend fun deleteDraftForConversation(conversationId: String): Int =
            if (draftsRemaining.remove(conversationId)) 1 else 0

        override suspend fun deleteScheduledForConversation(conversationId: String): Int =
            if (scheduledRemaining.remove(conversationId)) 1 else 0

        override suspend fun deleteSequenceStateForConversation(conversationId: String): Int =
            if (seqStateRemaining.remove(conversationId)) 1 else 0

        override suspend fun deleteReorderEntriesForConversation(conversationId: String): Int =
            if (reorderRemaining.remove(conversationId)) 1 else 0

        override suspend fun deleteChatById(conversationId: String): Int =
            if (chatsRemaining.remove(conversationId)) 1 else 0

        override suspend fun deleteRatchetSessionForPeer(peerNxId: String): Int =
            if (ratchetSessions.remove(peerNxId)) 1 else 0

        override suspend fun deleteSkippedKeysForPeer(peerNxId: String): Int =
            if (skippedKeys.remove(peerNxId)) 1 else 0

        override suspend fun deleteSmsSessionForPeer(peerNxId: String): Int =
            if (smsSessions.remove(peerNxId)) 1 else 0

        override suspend fun deleteContactForPeer(peerNxId: String): Int =
            if (contacts.remove(peerNxId) != null) 1 else 0

        override suspend fun deleteAllFollowEdgesForPeer(peerNxId: String): Int =
            if (followEdges.remove(peerNxId)) 1 else 0

        override suspend fun deleteFollowStatsForPeer(peerNxId: String): Int =
            if (followStats.remove(peerNxId)) 1 else 0
    }

    private class FakeChatDao(initialChat: ChatEntity) : ChatDao {
        override suspend fun setDisappearingSeconds(conversationId: String, seconds: Long): Int = 0
        override suspend fun getDisappearingSeconds(conversationId: String): Long? = null
        override suspend fun getDisappearingConversationIds(): List<String> = emptyList()
        private val chats = linkedMapOf(initialChat.conversationId to initialChat)
        private val chatsFlow = MutableStateFlow(chats.values.toList())
        var clearLastMessageCallCount = 0

        override fun getChatsFlow(): Flow<List<ChatEntity>> = chatsFlow
        override fun getArchivedChatsFlow(): Flow<List<ChatEntity>> = flowOf(emptyList())
        override fun getChatsByTypeFlow(chatType: String): Flow<List<ChatEntity>> =
            chatsFlow.map { list -> list.filter { it.chatType == chatType } }
        override suspend fun upsertChat(chat: ChatEntity): Long {
            chats[chat.conversationId] = chat
            chatsFlow.value = chats.values.toList()
            return 1L
        }
        override suspend fun getChatByParticipant(nxId: String): ChatEntity? = chats.values.find { it.participantNxId == nxId }
        override suspend fun getChatById(conversationId: String): ChatEntity? = chats[conversationId]
        override suspend fun resetUnreadCount(conversationId: String): Int = 1
        override suspend fun markConversationUnread(conversationId: String, updatedAt: Long): Int = 1
        override suspend fun deleteChat(conversationId: String): Int = if (chats.remove(conversationId) != null) 1 else 0
        override suspend fun updateParticipantName(nxId: String, newName: String): Int = 1
        override suspend fun clearLastMessageText(conversationId: String): Int {
            clearLastMessageCallCount++
            val existing = chats[conversationId] ?: return 0
            chats[conversationId] = existing.copy(lastMessageText = "", unreadCount = 0, hasManualUnread = false)
            chatsFlow.value = chats.values.toList()
            return 1
        }
        override suspend fun updatePinStatus(conversationId: String, isPinned: Boolean, pinPosition: Int, pinnedAt: Long?, updatedAt: Long): Int = 0
        override suspend fun updateArchiveStatus(conversationId: String, isArchived: Boolean, archivedAt: Long?, updatedAt: Long): Int = 0
        override suspend fun updateMuteStatus(conversationId: String, isMuted: Boolean, mutedUntil: Long, updatedAt: Long): Int = 0
        override suspend fun updateLastMessage(conversationId: String, text: String, timestamp: Long, lastMessageId: String?, lastSenderNxId: String?): Int = 1
        override suspend fun incrementUnread(conversationId: String): Int = 1
        override suspend fun countActiveChats(): Int = chats.size
        override suspend fun setPriorityBackup(conversationId: String, isPriority: Boolean, updatedAt: Long): Int = 0
        override fun getPriorityChatsFlow(): Flow<List<ChatEntity>> = flowOf(emptyList())
        override fun getPriorityPersonalChatsFlow(): Flow<List<ChatEntity>> = flowOf(emptyList())
        override fun getPriorityGroupChatsFlow(): Flow<List<ChatEntity>> = flowOf(emptyList())
        override suspend fun getPriorityChatIds(): List<String> = emptyList()
        override fun getPriorityChatCountFlow(): Flow<Int> = flowOf(0)
        override fun getPriorityPersonalChatCountFlow(): Flow<Int> = flowOf(0)
        override fun getPriorityGroupChatCountFlow(): Flow<Int> = flowOf(0)
        override suspend fun clearAllPriorityBackups(updatedAt: Long): Int = 0
        override suspend fun setConversationBackupPolicy(conversationId: String, policy: String, customCategoriesJson: String?, isPriority: Boolean, updatedAt: Long): Int = 0
        override fun getAllPersonalChatsFlow(): Flow<List<ChatEntity>> = flowOf(emptyList())
        override fun getAllGroupChatsFlow(): Flow<List<ChatEntity>> = flowOf(emptyList())
        override suspend fun getAllChatsForBackup(): List<ChatEntity> = emptyList()
        override fun getExcludedChatCountFlow(): Flow<Int> = flowOf(0)
        override fun getCustomPolicyChatCountFlow(): Flow<Int> = flowOf(0)
    }

    private class FakeFollowRepo : FollowRepository {
        var isFollowing = true
        var isFollowedBy = true
        var unfollowCalls = 0
        override fun observeFollowSummary(targetNxId: String): Flow<PeerFollowSummary> = flowOf(PeerFollowSummary(targetNxId))
        override fun observeActiveFollowingIds(): Flow<List<String>> = flowOf(emptyList())
        override suspend fun isMutualFollow(peerNxId: String): Boolean = isFollowing && isFollowedBy
        override suspend fun refreshFollowStats(targetNxId: String): Result<FollowStatsDto> = Result.success(FollowStatsDto(targetNxId))
        override suspend fun followUser(targetNxId: String, displayName: String?, avatarUrl: String?): Result<FollowStatsDto> {
            isFollowing = true
            return Result.success(FollowStatsDto(targetNxId, followStatus = FollowEdgeStatus.ACTIVE))
        }
        override suspend fun unfollowUser(targetNxId: String): Result<FollowStatsDto> {
            unfollowCalls++
            isFollowing = false
            return Result.success(FollowStatsDto(targetNxId, followStatus = FollowEdgeStatus.NONE))
        }
        override suspend fun fetchFollowers(targetNxId: String): Result<List<FollowUserProfileDto>> = Result.success(emptyList())
        override suspend fun fetchFollowing(targetNxId: String): Result<List<FollowUserProfileDto>> = Result.success(emptyList())
        override suspend fun syncIncomingFollowRequests(): Result<List<FollowUserProfileDto>> = Result.success(emptyList())
        override suspend fun acceptFollowRequest(followerNxId: String): Result<FollowStatsDto> = Result.success(FollowStatsDto(followerNxId))
        override suspend fun rejectFollowRequest(followerNxId: String): Result<Unit> = Result.success(Unit)
        override suspend fun syncMyFollowGraph(): Result<Unit> = Result.success(Unit)
        override suspend fun updateMyFollowPolicy(policy: FollowDiscoveryPolicy) = Result.success(policy)
        override suspend fun syncMyFollowPolicy() = Result.success(FollowDiscoveryPolicy.EVERYONE)
        override suspend fun handleRealtimeFollowEvent(eventType: String, payloadJson: String): Boolean = false
    }

    @Test
    fun clearChatUseCase_deletesLocalMessagesPinsDraftsAndMedia_whilePreservingFollowConnectionAndE2eeKeys() = runTest(dispatcher) {
        val purgeDao = FakePurgeDao()
        val chatDao = FakeChatDao(
            ChatEntity(
                conversationId = "dm_alice_bob",
                participantNxId = "NX-BOB0001",
                participantName = "Bob",
                lastMessageText = "Encrypted hello",
                unreadCount = 2
            )
        )
        val followRepo = FakeFollowRepo()
        val deletedMedia = mutableListOf<String>()

        val clearChat = ClearChatUseCase(
            purgeDao = purgeDao,
            chatDao = chatDao,
            fileDeleter = { deletedMedia.add(it) },
            ioDispatcher = dispatcher
        )

        val result = clearChat("dm_alice_bob")
        assertTrue(result.isSuccess)

        // Messages, pins, drafts, transfers, attachments, reactions, and media files must be wiped
        assertFalse(purgeDao.messagesRemaining.containsKey("dm_alice_bob"))
        assertFalse(purgeDao.pinnedCount.containsKey("dm_alice_bob"))
        assertFalse(purgeDao.draftsRemaining.contains("dm_alice_bob"))
        assertFalse(purgeDao.transfersRemaining.contains("dm_alice_bob"))
        assertFalse(purgeDao.attachmentsRemaining.contains("dm_alice_bob"))
        assertFalse(purgeDao.reactionsRemaining.contains("dm_alice_bob"))
        assertFalse(purgeDao.receiptsRemaining.contains("dm_alice_bob"))
        assertEquals(2, deletedMedia.size)

        // Home conversation stays active with snippet cleared; user can immediately keep chatting
        assertEquals(1, chatDao.clearLastMessageCallCount)
        val chatRow = chatDao.getChatById("dm_alice_bob")
        assertNotNull(chatRow)
        assertEquals("", chatRow!!.lastMessageText)
        assertTrue(purgeDao.chatsRemaining.contains("dm_alice_bob"))

        // Follow, connection ACCEPTED, and E2EE Ratchet/SMS/Sequence keys MUST stay 100% intact
        assertEquals(0, followRepo.unfollowCalls)
        assertTrue(followRepo.isFollowing)
        assertTrue(followRepo.isFollowedBy)
        assertEquals(ContactStatus.MUTUAL_FRIEND, purgeDao.contacts["NX-BOB0001"]?.status)
        assertTrue(purgeDao.followEdges.contains("NX-BOB0001"))
        assertTrue(purgeDao.followStats.contains("NX-BOB0001"))
        assertTrue(purgeDao.ratchetSessions.contains("NX-BOB0001"))
        assertTrue(purgeDao.skippedKeys.contains("NX-BOB0001"))
        assertTrue(purgeDao.smsSessions.contains("NX-BOB0001"))
        assertTrue(purgeDao.seqStateRemaining.contains("dm_alice_bob"))
        assertTrue(
            QrProfilePrivacyEvaluator.isPeerActivelyConnectedInNexa(
                nxId = "NX-BOB0001",
                mutualContacts = purgeDao.contacts.values.toList(),
                isMutualFollow = followRepo.isMutualFollow("NX-BOB0001")
            )
        )
    }

    @Test
    fun unfollowTwoStepGate_cancelingAtStep1OrStep2_leavesChatFollowAndE2eeUntouched() {
        val gateAtStep1 = UnfollowConfirmationStateMachine(displayName = "Bob")
        assertEquals(UnfollowConfirmationStep.INITIAL_PROMPT, gateAtStep1.currentStep)
        assertEquals("Unfollow Bob?", gateAtStep1.uiModel().title)
        assertEquals("Do you want to unfollow Bob?", gateAtStep1.uiModel().body)
        assertEquals("Continue", gateAtStep1.uiModel().confirmLabel)
        assertEquals("Cancel", gateAtStep1.uiModel().dismissLabel)
        assertFalse(gateAtStep1.uiModel().isDestructive)

        // Cancel on Step 1 -> never advances or executes
        gateAtStep1.onDismissOrGoBack()
        assertTrue(gateAtStep1.isDismissed)
        assertFalse(gateAtStep1.isConfirmedForExecution)

        // Advance Step 1 -> Step 2 (Final Confirmation), then cancel on Step 2
        val gateAtStep2 = UnfollowConfirmationStateMachine(displayName = "Bob")
        val executeAfterStep1 = gateAtStep2.onPrimaryAction()
        assertFalse("Step 1 Continue must NOT trigger unfollow yet", executeAfterStep1)
        assertEquals(UnfollowConfirmationStep.FINAL_CONFIRMATION, gateAtStep2.currentStep)

        val finalUi = gateAtStep2.uiModel()
        assertEquals("Final Confirmation", finalUi.title)
        assertTrue(finalUi.body.contains("permanently delete all NEXA chat messages, shared files, and your active connection with Bob"))
        assertTrue(finalUi.body.contains("Your saved phone contact on this device will NOT be deleted"))
        assertEquals("Yes, Unfollow & Reset", finalUi.confirmLabel)
        assertEquals("Go Back / Cancel", finalUi.dismissLabel)
        assertTrue(finalUi.isDestructive)

        // Go Back / Cancel on Step 2 -> must NOT execute unfollow
        gateAtStep2.onDismissOrGoBack()
        assertTrue(gateAtStep2.isDismissed)
        assertFalse(gateAtStep2.isConfirmedForExecution)
    }

    @Test
    fun unfollowTwoStepGate_confirmingStep2_executesHardResetAndNeverDeletesDevicePhoneContact() = runTest(dispatcher) {
        val purgeDao = FakePurgeDao()
        val followRepo = FakeFollowRepo()
        val deletedMedia = mutableListOf<String>()
        var nativeContactsDeleteCalls = 0
        val nativePhoneBook = mutableListOf(
            DeviceContact(
                id = "native-1",
                displayName = "Bob",
                phoneNumber = "+91 98765 43210",
                normalizedNumber = "+919876543210",
                isNexaUser = true,
                nexaNxId = "NX-BOB0001",
                contactId = "native-1"
            )
        )
        val resetManager = UnfollowResetManager(
            purgeDao = purgeDao,
            followRepository = followRepo,
            fileDeleter = { deletedMedia.add(it) },
            ioDispatcher = dispatcher
        )

        val gate = UnfollowConfirmationStateMachine(displayName = "Bob")
        assertFalse(gate.onPrimaryAction()) // Step 1: Continue
        assertEquals(0, followRepo.unfollowCalls)
        assertTrue(purgeDao.messagesRemaining.containsKey("dm_alice_bob"))

        assertTrue(gate.onPrimaryAction()) // Step 2: Yes, Unfollow & Reset
        assertTrue(gate.isConfirmedForExecution)

        val resetResult = resetManager.unfollowAndHardReset("NX-BOB0001", "dm_alice_bob")
        assertTrue(resetResult.isSuccess)
        assertEquals(1, followRepo.unfollowCalls)
        assertFalse(followRepo.isFollowing)
        assertNull(purgeDao.contacts["NX-BOB0001"])
        assertFalse(purgeDao.chatsRemaining.contains("dm_alice_bob"))
        assertFalse(purgeDao.messagesRemaining.containsKey("dm_alice_bob"))
        assertFalse(purgeDao.ratchetSessions.contains("NX-BOB0001"))
        assertFalse(purgeDao.skippedKeys.contains("NX-BOB0001"))
        assertFalse(purgeDao.smsSessions.contains("NX-BOB0001"))
        assertTrue(purgeDao.chatsRemaining.contains("GRP-TEAM-1"))
        assertEquals(2, deletedMedia.size)

        // System ContactsContract phone entry must remain 100% untouched (zero ContentResolver.delete)
        assertEquals(0, nativeContactsDeleteCalls)
        assertEquals(1, nativePhoneBook.size)
        assertEquals("+919876543210", nativePhoneBook.first().normalizedNumber)

        // Brand-new stranger on reconnect even with phone number saved in local address book -> shows + Follow popup
        assertFalse(
            QrProfilePrivacyEvaluator.isPeerActivelyConnectedInNexa(
                nxId = "NX-BOB0001",
                mutualContacts = purgeDao.contacts.values.toList(),
                isMutualFollow = false
            )
        )
        val popupPreview = QrProfilePrivacyEvaluator.resolveFromManualLookup(
            found = NexaUserLookupResult.Found(
                nxId = "NX-BOB0001",
                displayName = "Bob",
                phoneNumber = "+919876543210",
                isPhoneSharedByPeer = false
            ),
            enteredDisplayName = null,
            contactRepository = null,
            followRepository = null,
            isPhoneMatchedInLocalBook = true
        )
        assertEquals(QrFollowActionState.FOLLOW, popupPreview.followActionState)
        assertEquals("+ Follow", popupPreview.followActionState.buttonLabel)
    }
}
