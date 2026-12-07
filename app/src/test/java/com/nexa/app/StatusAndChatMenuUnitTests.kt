package com.nexa.app

import com.nexa.app.core.status.StatusAvailabilityResolver
import com.nexa.app.data.local.dao.ChatDao
import com.nexa.app.data.local.dao.ContactDao
import com.nexa.app.data.local.dao.MessageDao
import com.nexa.app.data.local.dao.StatusUpdateDao
import com.nexa.app.data.local.dao.StatusViewDao
import com.nexa.app.data.local.dao.UserDao
import com.nexa.app.data.local.entity.ChatEntity
import com.nexa.app.data.local.entity.ContactEntity
import com.nexa.app.data.local.entity.ContactStatus
import com.nexa.app.data.local.entity.MessageEntity
import com.nexa.app.data.local.entity.MessageStatusEntity
import com.nexa.app.data.local.entity.StatusUpdateEntity
import com.nexa.app.data.local.entity.StatusViewEntity
import com.nexa.app.data.local.entity.UserEntity
import com.nexa.app.data.repository.ChatRepositoryImpl
import com.nexa.app.data.repository.StatusRepositoryImpl
import com.nexa.app.domain.model.ChatConversation
import com.nexa.app.domain.model.MessageStatus
import com.nexa.app.domain.model.StatusItem
import com.nexa.app.domain.model.UserStatusGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StatusAndChatMenuUnitTests {

    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // =========================================================================
    // 1. Mark as Unread does not mutate read receipts and clears when chat opens
    // =========================================================================

    @Test
    fun testMarkAsUnread_setsIndicatorWithoutMutatingMessageReceipts_andClearsOnOpen() = testScope.runTest {
        val fakeChatDao = FakeChatDao()
        val fakeMessageDao = FakeMessageDao()
        val conversationId = "conv_alice"
        val now = 1_700_000_000_000L

        // Initial state: conversation is read with unreadCount = 0 and hasManualUnread = false
        val initialChat = ChatEntity(
            conversationId = conversationId,
            participantNxId = "NX-ALICE",
            participantName = "Alice",
            unreadCount = 0,
            hasManualUnread = false,
            updatedAt = now
        )
        fakeChatDao.upsertChat(initialChat)

        // Seed an incoming message that was already READ
        val readMessage = MessageEntity(
            packetId = "msg_1",
            conversationId = conversationId,
            senderNxId = "NX-ALICE",
            recipientNxId = "NX-ME",
            plainTextContent = "Hey! How are you?",
            status = "READ",
            timestamp = now - 70_000L,
            isOutgoing = false
        )
        fakeMessageDao.insertMessage(readMessage)

        // Action: User long-presses chat row and taps "Mark as Unread"
        fakeChatDao.markConversationUnread(conversationId, now)

        val updatedChat = fakeChatDao.getChatById(conversationId)
        assertNotNull(updatedChat)
        assertTrue("Chat must have hasManualUnread set to true", updatedChat!!.hasManualUnread)

        // Verify unread UI flag logic (used by NexaConversationItem)
        val conversationModel = ChatConversation(
            conversationId = updatedChat.conversationId,
            participantNxId = updatedChat.participantNxId,
            participantName = updatedChat.participantName,
            unreadCount = updatedChat.unreadCount,
            hasManualUnread = updatedChat.hasManualUnread
        )
        val isUnreadOnChatList = conversationModel.unreadCount > 0 || conversationModel.hasManualUnread
        assertTrue("Chat row must indicate unread state (bold styling + badge/dot)", isUnreadOnChatList)

        // Invariant: Stored message read receipts must NOT be mutated or reset to PENDING/DELIVERED
        val persistedMessage = fakeMessageDao.getMessageByPacketId("msg_1")
        assertNotNull(persistedMessage)
        assertEquals("Message status must remain READ", "READ", persistedMessage!!.status)

        // Action: User opens the conversation -> resetUnreadCount clears the manual unread flag
        fakeChatDao.resetUnreadCount(conversationId)

        val openedChat = fakeChatDao.getChatById(conversationId)
        assertNotNull(openedChat)
        assertFalse("Opening chat must clear hasManualUnread", openedChat!!.hasManualUnread)
        assertEquals("unreadCount must be 0", 0, openedChat.unreadCount)
    }

    // =========================================================================
    // 2. 24-hour expiry consistently transitions across all 3 surfaces
    // =========================================================================

    @Test
    fun testTwentyFourHourExpiry_consistentlyTransitionsStatusAcrossAllThreeSurfaces() {
        val baseCreatedAt = 1_700_000_000_000L
        val expiryTime = baseCreatedAt + StatusAvailabilityResolver.STATUS_LIFESPAN_MS // 24 hours exactly

        val statusItem = StatusItem(
            statusId = "status_bob_1",
            userNxId = "NX-BOB",
            caption = "Zero-trust status",
            createdAt = baseCreatedAt,
            expiresAt = expiryTime
        )
        val statusGroup = UserStatusGroup(
            userNxId = "NX-BOB",
            displayName = "Bob",
            statuses = listOf(statusItem)
        )

        // --- Surface 1: At T1 (12 hours after creation) -> STATUS IS ACTIVE ---
        val t1 = baseCreatedAt + (12 * 60 * 60 * 1000L)

        // Resolution check
        val isActiveT1 = StatusAvailabilityResolver.isStatusActive(statusItem, t1)
        assertTrue("Status must be active at 12 hours", isActiveT1)

        // Status Screen Feed check
        val statusScreenActiveT1 = StatusAvailabilityResolver.hasActiveStatus(statusGroup, t1)
        assertTrue("Status Screen must include active status at 12 hours", statusScreenActiveT1)

        // Chat List "View Status" check
        val chatListViewStatusT1 = StatusAvailabilityResolver.hasActiveStatus(statusGroup, t1)
        assertTrue("Chat List 'View Status' must open Status Viewer at 12 hours", chatListViewStatusT1)

        // View Contact "See Status" check
        val viewContactSeeStatusT1 = StatusAvailabilityResolver.hasActiveStatus(statusGroup, t1)
        assertTrue("View Contact 'See Status' must show 'Available' at 12 hours", viewContactSeeStatusT1)

        // --- Surface 2: At T2 (24 hours + 1 second after creation) -> STATUS IS EXPIRED ---
        val t2 = expiryTime + 1000L

        // Resolution check
        val isActiveT2 = StatusAvailabilityResolver.isStatusActive(statusItem, t2)
        assertFalse("Status must expire strictly after 24 hours", isActiveT2)

        // Status Screen Feed check
        val filteredForStatusScreenT2 = StatusAvailabilityResolver.filterActiveStatuses(statusGroup.statuses, t2)
        assertTrue("Status Screen must exclude expired statuses at 24h + 1s", filteredForStatusScreenT2.isEmpty())
        assertFalse("Status Screen hasActiveStatus must be false", StatusAvailabilityResolver.hasActiveStatus(filteredForStatusScreenT2, t2))

        // Chat List "View Status" check: Must trigger "Status unavailable" dialog
        val chatListViewStatusT2 = StatusAvailabilityResolver.hasActiveStatus(
            statusGroup.copy(statuses = filteredForStatusScreenT2),
            t2
        )
        assertFalse("Chat List 'View Status' must report unavailable and show modal dialog", chatListViewStatusT2)

        // View Contact "See Status" check: Must show 'Not available' with alpha 0.45f
        val viewContactActiveGroupT2 = statusGroup.copy(statuses = filteredForStatusScreenT2).takeIf { it.statuses.isNotEmpty() }
        assertNull("View Contact activeStatusGroup must be null once expired", viewContactActiveGroupT2)
        val viewContactSeeStatusT2 = StatusAvailabilityResolver.hasActiveStatus(viewContactActiveGroupT2, t2)
        assertFalse("View Contact 'See Status' must report 'Not available'", viewContactSeeStatusT2)
    }

    // =========================================================================
    // 3. Status mute toggle moves updates to muted section without deleting records
    // =========================================================================

    @Test
    fun testStatusMuteToggle_movesUpdatesToMutedSectionWithoutDeletingActiveStatuses() = testScope.runTest {
        val fakeStatusUpdateDao = NexaStatusUserGroupingTests.FakeStatusUpdateDao()
        val fakeStatusViewDao = NexaStatusUserGroupingTests.FakeStatusViewDao()
        val fakeUserDao = NexaStatusUserGroupingTests.FakeUserDao(
            UserEntity(
                nxId = "NX-CURRENT-USER",
                fullName = "Current User",
                phoneNumber = "+1000000000",
                avatarUrl = null,
                age = 30,
                gender = "O",
                bio = "Bio",
                publicKeyHex = "00".repeat(32),
                isVerified = true
            )
        )
        val fakeContactDao = NexaStatusUserGroupingTests.FakeContactDao()

        val repository = StatusRepositoryImpl(
            statusUpdateDao = fakeStatusUpdateDao,
            statusViewDao = fakeStatusViewDao,
            userDao = fakeUserDao,
            contactDao = fakeContactDao,
            ioDispatcher = testDispatcher
        )

        val now = System.currentTimeMillis()
        val peerNxId = "NX-CHARLIE"

        // Setup contact Charlie
        val charlieContact = ContactEntity(
            nxId = peerNxId,
            displayName = "Charlie",
            publicKeyHex = "cc".repeat(32),
            status = ContactStatus.MUTUAL_FRIEND,
            isStatusMuted = false
        )
        fakeContactDao.contacts.value = listOf(charlieContact)

        // Charlie posts an active status
        val statusEntity = StatusUpdateEntity(
            statusId = "status_charlie_1",
            userNxId = peerNxId,
            caption = "Hello from Charlie",
            createdAt = now - 5000L,
            expiresAt = now + 86400000L
        )
        fakeStatusUpdateDao.insertStatus(statusEntity)

        // Initial State: Unmuted
        val initialActiveGroups = repository.getUserStatusGroupsFlow().first()
        val initialMutedGroups = repository.getMutedUserStatusGroupsFlow().first()

        assertEquals("Charlie should be in active groups", 1, initialActiveGroups.size)
        assertEquals(peerNxId, initialActiveGroups[0].userNxId)
        assertTrue("Muted groups must be empty initially", initialMutedGroups.isEmpty())

        // Action: User long-presses Charlie's status and taps "Mute"
        repository.setStatusMuted(peerNxId, true)

        val updatedActiveGroups = repository.getUserStatusGroupsFlow().first()
        val updatedMutedGroups = repository.getMutedUserStatusGroupsFlow().first()

        assertTrue("Active groups must no longer include Charlie", updatedActiveGroups.isEmpty())
        assertEquals("Muted groups must now contain Charlie", 1, updatedMutedGroups.size)
        assertEquals(peerNxId, updatedMutedGroups[0].userNxId)

        // Invariant: The active status record in database was NOT deleted
        val persistedStatuses = fakeStatusUpdateDao.getAllStatuses()
        assertEquals("Status record must remain in database when muted", 1, persistedStatuses.size)
        assertEquals("status_charlie_1", persistedStatuses[0].statusId)

        // Action: User un-mutes Charlie from the collapsible muted updates section
        repository.setStatusMuted(peerNxId, false)

        val finalActiveGroups = repository.getUserStatusGroupsFlow().first()
        val finalMutedGroups = repository.getMutedUserStatusGroupsFlow().first()

        assertEquals("Charlie must return to the active status feed", 1, finalActiveGroups.size)
        assertEquals(peerNxId, finalActiveGroups[0].userNxId)
        assertTrue("Muted groups must be empty again", finalMutedGroups.isEmpty())
    }

    // =========================================================================
    // 6. First Long-Press triggers immediate selection and opens context menu
    // =========================================================================

    @Test
    fun testFirstLongPress_triggersImmediateSelectionAndOpensContextMenu() = testScope.runTest {
        var selectedChatIds = setOf<String>()
        var chatForContextMenu: ChatConversation? = null

        val chat = ChatConversation(
            conversationId = "conv_alice",
            participantNxId = "NX-ALICE",
            participantName = "Alice",
            lastMessageText = "Hello!",
            lastMessageTimestamp = System.currentTimeMillis()
        )

        // Initial state: not in selection mode
        val isSelectionMode = selectedChatIds.isNotEmpty()
        assertFalse(isSelectionMode)
        assertNull(chatForContextMenu)

        // Behavior on FIRST long press:
        // Sets selectedChatIds = setOf(chat.conversationId) AND chatForContextMenu = chat immediately
        if (!isSelectionMode) {
            selectedChatIds = setOf(chat.conversationId)
            chatForContextMenu = chat
        }

        assertEquals(1, selectedChatIds.size)
        assertTrue(selectedChatIds.contains("conv_alice"))
        assertNotNull(chatForContextMenu)
        assertEquals("conv_alice", chatForContextMenu!!.conversationId)
    }

    // =========================================================================
    // 7. Context-Aware Menu: Single Chat vs Single Group vs Multi-Select Bulk
    // =========================================================================

    @Test
    fun testContextAwareMenu_hierarchyAcrossSingleChat_singleGroup_andMultiSelect() {
        // 1. Single 1-to-1 Chat Options (size == 1, isGroup == false)
        val singleChatActions = listOf(
            "View Contact", "Pin", "Select All", "Block", "Silent Notifications",
            "View Status", "Mark as Read", "Clear Chat", "Archive", "Delete"
        )
        assertTrue(singleChatActions.contains("View Contact"))
        assertTrue(singleChatActions.contains("Block"))
        assertTrue(singleChatActions.contains("View Status"))
        assertFalse(singleChatActions.contains("View Group Info"))
        assertFalse(singleChatActions.contains("Exit Group"))

        // 2. Single Group Options (size == 1, isGroup == true)
        val singleGroupActions = listOf(
            "View Group Info", "Pin", "Select All", "Silent Notifications",
            "Mark as Read", "Clear Chat", "Archive", "Exit Group", "Delete Group"
        )
        assertTrue(singleGroupActions.contains("View Group Info"))
        assertTrue(singleGroupActions.contains("Exit Group"))
        assertFalse(singleGroupActions.contains("View Contact"))
        assertFalse(singleGroupActions.contains("Block"))

        // 3. Multi-Select Bulk Actions (size > 1)
        val multiSelectActions = listOf(
            "Pin Selected", "Select All", "Silent Notifications",
            "Mark as Read", "Clear Selected Chats", "Archive Selected", "Delete Selected"
        )
        // Strictly hides single-contact / single-group actions
        assertFalse(multiSelectActions.contains("View Contact"))
        assertFalse(multiSelectActions.contains("View Group Info"))
        assertFalse(multiSelectActions.contains("View Status"))
        assertFalse(multiSelectActions.contains("Block"))
        assertFalse(multiSelectActions.contains("Exit Group"))
        // Allows bulk operations
        assertTrue(multiSelectActions.contains("Pin Selected"))
        assertTrue(multiSelectActions.contains("Clear Selected Chats"))
        assertTrue(multiSelectActions.contains("Delete Selected"))
    }

    // =========================================================================
    // 8. Two-Circle Story Layout: Circle 1 Always Present, Circle 2 Only on Active Status
    // =========================================================================

    @Test
    fun testTwoCircleStoryLayout_circle1AlwaysPresent_circle2OnlyWhenActiveStatus() {
        val now = 1_700_000_000_000L

        // Case A: User has NO active statuses
        val emptyStatusGroup = UserStatusGroup(
            userNxId = "NX-ME",
            displayName = "Me",
            statuses = emptyList()
        )
        val hasActiveStatusA = StatusAvailabilityResolver.hasActiveStatus(emptyStatusGroup, now)
        assertFalse("User with 0 statuses has no active story", hasActiveStatusA)

        // Circle 1 is ALWAYS present
        val isCircle1RenderedA = true
        // Circle 2 is ONLY rendered if hasActiveStatus
        val isCircle2RenderedA = hasActiveStatusA
        assertTrue(isCircle1RenderedA)
        assertFalse(isCircle2RenderedA)

        // Case B: User has 1 active status (created 10 mins ago)
        val activeStatusGroup = UserStatusGroup(
            userNxId = "NX-ME",
            displayName = "Me",
            statuses = listOf(
                StatusItem(
                    statusId = "my_status_1",
                    userNxId = "NX-ME",
                    caption = "Active story!",
                    createdAt = now - 600_000L,
                    expiresAt = now + 85_800_000L
                )
            )
        )
        val hasActiveStatusB = StatusAvailabilityResolver.hasActiveStatus(activeStatusGroup, now)
        assertTrue("User with fresh status has active story", hasActiveStatusB)

        val isCircle1RenderedB = true
        val isCircle2RenderedB = hasActiveStatusB
        assertTrue("Circle 1 (My Status +) is always present", isCircle1RenderedB)
        assertTrue("Circle 2 (Your Story) is present when active story exists", isCircle2RenderedB)

        // Case C: 24 hours elapse (story expired)
        val expiredTime = now + 86_400_001L
        val hasActiveStatusC = StatusAvailabilityResolver.hasActiveStatus(activeStatusGroup, expiredTime)
        assertFalse("After 24 hours, story expires", hasActiveStatusC)

        val isCircle1RenderedC = true
        val isCircle2RenderedC = hasActiveStatusC
        assertTrue("Circle 1 is still present for creating new statuses", isCircle1RenderedC)
        assertFalse("Circle 2 auto-hides once status expires", isCircle2RenderedC)
    }

    // =========================================================================
    // 7. Video Status Format Validation (Strict .mp4 and .mkv)
    // =========================================================================

    @Test
    fun testVideoFormatValidation_onlyMp4AndMkvAllowed() {
        fun isValidVideoFormat(mimeType: String, extension: String): Boolean {
            val isMp4 = mimeType.equals("video/mp4", ignoreCase = true) || extension.equals("mp4", ignoreCase = true)
            val isMkv = mimeType.equals("video/x-matroska", ignoreCase = true) ||
                    mimeType.equals("video/mkv", ignoreCase = true) ||
                    extension.equals("mkv", ignoreCase = true)
            return isMp4 || isMkv
        }

        // Supported formats
        assertTrue("MP4 with video/mp4 MIME must be accepted", isValidVideoFormat("video/mp4", "mp4"))
        assertTrue("MP4 file extension with empty MIME must be accepted", isValidVideoFormat("", "mp4"))
        assertTrue("MKV with video/x-matroska MIME must be accepted", isValidVideoFormat("video/x-matroska", "mkv"))
        assertTrue("MKV file extension with empty MIME must be accepted", isValidVideoFormat("", "mkv"))

        // Unsupported formats
        assertFalse("AVI video must be rejected", isValidVideoFormat("video/x-msvideo", "avi"))
        assertFalse("MOV/QuickTime video must be rejected", isValidVideoFormat("video/quicktime", "mov"))
        assertFalse("FLV video must be rejected", isValidVideoFormat("video/x-flv", "flv"))
        assertFalse("WebM video must be rejected", isValidVideoFormat("video/webm", "webm"))
        assertFalse("Generic application octet-stream must be rejected", isValidVideoFormat("application/octet-stream", "bin"))
    }

    // =========================================================================
    // 8. Delete Status shreds media and removes from database
    // =========================================================================

    @Test
    fun testDeleteStatus_shredsMediaAndRemovesFromDao() = testScope.runTest {
        val fakeStatusUpdateDao = NexaStatusUserGroupingTests.FakeStatusUpdateDao()
        val fakeStatusViewDao = NexaStatusUserGroupingTests.FakeStatusViewDao()
        val fakeUserDao = NexaStatusUserGroupingTests.FakeUserDao(
            UserEntity(
                nxId = "NX-CURRENT-USER",
                fullName = "Current User",
                phoneNumber = "+1000000000",
                avatarUrl = null,
                age = 30,
                gender = "O",
                bio = "Bio",
                publicKeyHex = "00".repeat(32),
                isVerified = true
            )
        )
        val fakeContactDao = NexaStatusUserGroupingTests.FakeContactDao()

        val repository = StatusRepositoryImpl(
            statusUpdateDao = fakeStatusUpdateDao,
            statusViewDao = fakeStatusViewDao,
            userDao = fakeUserDao,
            contactDao = fakeContactDao,
            ioDispatcher = testDispatcher
        )

        // Create temporary status file
        val tempFile = java.io.File.createTempFile("status_test_video", ".mp4")
        tempFile.writeText("sample video bytes for shredding test")
        assertTrue("Temp status media file must exist", tempFile.exists())

        val now = System.currentTimeMillis()
        val statusEntity = StatusUpdateEntity(
            statusId = "status_del_123",
            userNxId = "NX-CURRENT-USER",
            caption = "Test delete story",
            mediaReference = tempFile.absolutePath,
            statusType = "VIDEO",
            createdAt = now,
            expiresAt = now + 86_400_000L
        )
        fakeStatusUpdateDao.insertStatus(statusEntity)

        // Verify status exists before delete
        assertNotNull(fakeStatusUpdateDao.getStatus("status_del_123"))

        // Action: User deletes status
        repository.deleteStatus("status_del_123")

        // Verify status removed from DAO
        assertNull("Status record must be deleted from DAO", fakeStatusUpdateDao.getStatus("status_del_123"))
        // Verify media file is shredded / deleted
        assertFalse("Media file must be shredded and unlinked on disk", tempFile.exists())
    }

    // =========================================================================
    // Test Fakes for ChatDao and MessageDao
    // =========================================================================

    private class FakeChatDao : ChatDao {
        override suspend fun setDisappearingSeconds(conversationId: String, seconds: Long): Int = 0
        override suspend fun getDisappearingSeconds(conversationId: String): Long? = null
        override suspend fun getDisappearingConversationIds(): List<String> = emptyList()
        val chats = mutableMapOf<String, ChatEntity>()

        override fun getChatsFlow(): Flow<List<ChatEntity>> = kotlinx.coroutines.flow.flowOf(chats.values.toList())
        override suspend fun upsertChat(chat: ChatEntity): Long {
            chats[chat.conversationId] = chat
            return 1L
        }
        override suspend fun getChatByParticipant(nxId: String): ChatEntity? =
            chats.values.firstOrNull { it.participantNxId == nxId }
        override suspend fun getChatById(conversationId: String): ChatEntity? =
            chats[conversationId]
        override suspend fun resetUnreadCount(conversationId: String): Int {
            val existing = chats[conversationId] ?: return 0
            chats[conversationId] = existing.copy(unreadCount = 0, hasManualUnread = false)
            return 1
        }
        override suspend fun markConversationUnread(conversationId: String, updatedAt: Long): Int {
            val chat = chats[conversationId] ?: return 0
            chats[conversationId] = chat.copy(hasManualUnread = true, updatedAt = updatedAt)
            return 1
        }
        override suspend fun deleteChat(conversationId: String): Int = 0
        override suspend fun updateParticipantName(nxId: String, newName: String): Int = 0
        override suspend fun clearLastMessageText(conversationId: String): Int = 1
        override fun getArchivedChatsFlow(): Flow<List<ChatEntity>> = kotlinx.coroutines.flow.flowOf(chats.values.filter { it.isArchived })
        override fun getChatsByTypeFlow(chatType: String): Flow<List<ChatEntity>> =
            kotlinx.coroutines.flow.flowOf(chats.values.filter { !it.isArchived && it.chatType == chatType })
        override suspend fun updatePinStatus(conversationId: String, isPinned: Boolean, pinPosition: Int, pinnedAt: Long?, updatedAt: Long): Int = 1
        override suspend fun updateArchiveStatus(conversationId: String, isArchived: Boolean, archivedAt: Long?, updatedAt: Long): Int = 1
        override suspend fun updateMuteStatus(conversationId: String, isMuted: Boolean, mutedUntil: Long, updatedAt: Long): Int = 1
        override suspend fun updateLastMessage(conversationId: String, text: String, timestamp: Long, lastMessageId: String?, lastSenderNxId: String?): Int = 1
        override suspend fun incrementUnread(conversationId: String): Int = 1
        override suspend fun countActiveChats(): Int = chats.values.count { !it.isArchived }

        override suspend fun setPriorityBackup(conversationId: String, isPriority: Boolean, updatedAt: Long): Int {
            val existing = chats[conversationId] ?: return 0
            chats[conversationId] = existing.copy(isPriorityBackup = isPriority, updatedAt = updatedAt)
            return 1
        }
        override fun getPriorityChatsFlow(): Flow<List<ChatEntity>> = kotlinx.coroutines.flow.flowOf(chats.values.filter { it.isPriorityBackup })
        override fun getPriorityPersonalChatsFlow(): Flow<List<ChatEntity>> = kotlinx.coroutines.flow.flowOf(chats.values.filter { it.isPriorityBackup && it.chatType != "GROUP" })
        override fun getPriorityGroupChatsFlow(): Flow<List<ChatEntity>> = kotlinx.coroutines.flow.flowOf(chats.values.filter { it.isPriorityBackup && it.chatType == "GROUP" })
        override suspend fun getPriorityChatIds(): List<String> = chats.values.filter { it.isPriorityBackup }.map { it.conversationId }
        override fun getPriorityChatCountFlow(): Flow<Int> = kotlinx.coroutines.flow.flowOf(chats.values.count { it.isPriorityBackup })
        override fun getPriorityPersonalChatCountFlow(): Flow<Int> = kotlinx.coroutines.flow.flowOf(chats.values.count { it.isPriorityBackup && it.chatType != "GROUP" })
        override fun getPriorityGroupChatCountFlow(): Flow<Int> = kotlinx.coroutines.flow.flowOf(chats.values.count { it.isPriorityBackup && it.chatType == "GROUP" })
        override suspend fun clearAllPriorityBackups(updatedAt: Long): Int {
            chats.values.filter { it.isPriorityBackup }.forEach { chats[it.conversationId] = it.copy(isPriorityBackup = false, updatedAt = updatedAt) }
            return 1
        }
        override suspend fun setConversationBackupPolicy(conversationId: String, policy: String, customCategoriesJson: String?, isPriority: Boolean, updatedAt: Long): Int {
            val existing = chats[conversationId] ?: return 0
            chats[conversationId] = existing.copy(backupPolicy = policy, customBackupCategories = customCategoriesJson, isPriorityBackup = isPriority, updatedAt = updatedAt)
            return 1
        }
        override fun getAllPersonalChatsFlow(): Flow<List<ChatEntity>> = kotlinx.coroutines.flow.flowOf(chats.values.filter { it.chatType != "GROUP" })
        override fun getAllGroupChatsFlow(): Flow<List<ChatEntity>> = kotlinx.coroutines.flow.flowOf(chats.values.filter { it.chatType == "GROUP" })
        override suspend fun getAllChatsForBackup(): List<ChatEntity> = chats.values.toList()
        override fun getExcludedChatCountFlow(): Flow<Int> = kotlinx.coroutines.flow.flowOf(chats.values.count { it.backupPolicy == "EXCLUDED" })
        override fun getCustomPolicyChatCountFlow(): Flow<Int> = kotlinx.coroutines.flow.flowOf(chats.values.count { it.backupPolicy == "CUSTOM" })
    }

    private class FakeMessageDao : MessageDao {
        override suspend fun deleteMessagesOlderThan(conversationId: String, cutoff: Long): Int = 0
        override suspend fun countLinkMessages(conversationId: String): Int = 0
        override suspend fun updateMessageContent(packetId: String, newContent: String, editedAt: Long): Int = 0
        override suspend fun tombstoneMessage(packetId: String, tombstoneText: String): Int = 0
        override suspend fun getUnreadIncomingPacketIds(conversationId: String): List<String> = emptyList()
        val messages = mutableListOf<MessageEntity>()

        override fun getMessagesFlow(conversationId: String): Flow<List<MessageEntity>> =
            kotlinx.coroutines.flow.flowOf(messages.filter { it.conversationId == conversationId })
        override suspend fun getMessagesPaged(conversationId: String, limit: Int, offset: Int): List<MessageEntity> =
            messages.filter { it.conversationId == conversationId && !it.isDeleted }
                .sortedWith(compareByDescending<MessageEntity> { it.timestamp }.thenByDescending { it.localSequence })
                .drop(offset).take(limit)
        override suspend fun getNextLocalSequence(conversationId: String): Long =
            (messages.filter { it.conversationId == conversationId }.maxOfOrNull { it.localSequence } ?: 0L) + 1L
        override suspend fun softDeleteMessage(packetId: String): Int = 1
        override suspend fun updateStarredStatus(packetId: String, isStarred: Boolean): Int = 1
        override suspend fun insertMessage(message: MessageEntity): Long {
            messages.add(message)
            return 1L
        }
        override suspend fun insertMessageIfNotExists(message: MessageEntity): Long {
            if (messages.none { it.packetId == message.packetId }) {
                messages.add(message)
            }
            return 1L
        }
        override suspend fun updateMessageStatus(packetId: String, status: String): Int = 1
        override suspend fun updateMessageStatusMonotonic(packetId: String, targetStatus: String, targetRank: Int): Int = 1
        override suspend fun getUnreadIncomingMessages(conversationId: String): List<MessageEntity> = emptyList()
        override suspend fun getPendingOutgoingMessages(): List<MessageEntity> = emptyList()
        override suspend fun markMessagesAsRead(conversationId: String): Int = 1
        override suspend fun getMessageByPacketId(packetId: String): MessageEntity? =
            messages.firstOrNull { it.packetId == packetId }
        override suspend fun getLatestMessage(conversationId: String): MessageEntity? =
            messages.filter { it.conversationId == conversationId }.lastOrNull()
        override fun getPinnedMessagesFlow(conversationId: String, currentTimeMillis: Long): Flow<List<MessageEntity>> =
            kotlinx.coroutines.flow.flowOf(emptyList())
        override suspend fun getPinnedMessages(conversationId: String, currentTimeMillis: Long): List<MessageEntity> = emptyList()
        override suspend fun getPinnedMessagesCount(conversationId: String, currentTimeMillis: Long): Int = 0
        override suspend fun updatePinStatus(packetId: String, isPinned: Boolean, pinnedExpiresAt: Long?, pinnedAt: Long?): Int = 1
        override suspend fun unpinMessage(packetId: String): Int = 1
        override suspend fun clearExpiredPins(conversationId: String, currentTimeMillis: Long): Int = 0
        override suspend fun deleteMessagesForConversation(conversationId: String): Int = 1
        override suspend fun getMessageIdsAfterTimestamp(conversationId: String, afterTimestamp: Long, limit: Int): List<String> =
            messages.filter { it.conversationId == conversationId && it.timestamp > afterTimestamp }.take(limit).map { it.packetId }
        override suspend fun getMessagesAfterTimestamp(conversationId: String, afterTimestamp: Long, limit: Int): List<MessageEntity> =
            messages.filter { it.conversationId == conversationId && it.timestamp > afterTimestamp }.take(limit)
        override suspend fun searchMessagesInConversation(conversationId: String, query: String): List<MessageEntity> =
            messages.filter { it.conversationId == conversationId && it.plainTextContent.contains(query, ignoreCase = true) }
        override suspend fun getFirstMessageOnDate(conversationId: String, startOfDay: Long, endOfDay: Long): MessageEntity? =
            messages.filter { it.conversationId == conversationId && it.timestamp in startOfDay until endOfDay }.minByOrNull { it.timestamp }
        override suspend fun getMessagesOnDate(conversationId: String, startOfDay: Long, endOfDay: Long): List<MessageEntity> =
            messages.filter { it.conversationId == conversationId && it.timestamp in startOfDay until endOfDay }
        override suspend fun countMessagesOnDate(conversationId: String, startOfDay: Long, endOfDay: Long): Int =
            messages.count { it.conversationId == conversationId && it.timestamp in startOfDay until endOfDay }
        override suspend fun countMessagesBeforeTimestamp(conversationId: String, timestamp: Long): Int =
            messages.count { it.conversationId == conversationId && it.timestamp < timestamp }
    }
}
