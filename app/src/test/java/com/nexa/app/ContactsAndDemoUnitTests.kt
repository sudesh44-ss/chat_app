package com.nexa.app

import com.nexa.app.core.config.AppLaunchConfig
import com.nexa.app.core.contacts.ContactsProviderHelper
import com.nexa.app.core.demo.DemoDataSeeder
import com.nexa.app.data.local.dao.ChatDao
import com.nexa.app.data.local.dao.ContactDao
import com.nexa.app.data.local.dao.MessageDao
import com.nexa.app.data.local.entity.ChatEntity
import com.nexa.app.data.local.entity.ContactEntity
import com.nexa.app.data.local.entity.ContactStatus
import com.nexa.app.data.local.entity.MessageEntity
import com.nexa.app.domain.model.DeviceContact
import com.nexa.app.domain.repository.ContactRepository
import com.nexa.app.presentation.contacts.ContactViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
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
class ContactsAndDemoUnitTests {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        AppLaunchConfig.DEV_BYPASS_AUTH_TO_HOME_SCREEN = true
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // ==========================================
    // 1. ContactsProviderHelper Tests
    // ==========================================

    @Test
    fun testNormalizePhoneNumber_validE164() {
        val result = ContactsProviderHelper.normalizePhoneNumber("+1 (415) 555-2671")
        assertEquals("+14155552671", result)
    }

    @Test
    fun testNormalizePhoneNumber_indianNumberWithPlus91() {
        val result = ContactsProviderHelper.normalizePhoneNumber("+91 98765 43210")
        assertEquals("+919876543210", result)
    }

    @Test
    fun testNormalizePhoneNumber_localTenDigitNumber() {
        val result = ContactsProviderHelper.normalizePhoneNumber("9876543210")
        assertEquals("+919876543210", result)
    }

    @Test
    fun testNormalizePhoneNumber_internationalLeadingZeroZero() {
        val result = ContactsProviderHelper.normalizePhoneNumber("0014155552671")
        assertEquals("+14155552671", result)
    }

    @Test
    fun testNormalizePhoneNumber_blankOrInvalidReturnsNull() {
        assertNull(ContactsProviderHelper.normalizePhoneNumber(""))
        assertNull(ContactsProviderHelper.normalizePhoneNumber("   "))
        assertNull(ContactsProviderHelper.normalizePhoneNumber("12345"))
        assertNull(ContactsProviderHelper.normalizePhoneNumber("abc-defg"))
    }

    // ==========================================
    // 2. ContactViewModel State & Error Tests
    // ==========================================

    @Test
    fun testContactViewModel_initialState() = runTest {
        val mockRepo = FakeContactRepository()
        val viewModel = ContactViewModel(mockRepo)

        val state = viewModel.uiState.value
        assertFalse(state.isPermissionGranted)
        assertFalse(state.isPermissionDeniedPermanently)
        assertFalse(state.permissionChecked)
        assertTrue(state.deviceContacts.isEmpty())
    }

    @Test
    fun testContactViewModel_setPermissionGrantedLoadsContacts() = runTest {
        val mockRepo = FakeContactRepository()
        mockRepo.fakeDeviceContacts = listOf(
            DeviceContact(
                id = "1",
                displayName = "Alice Smith",
                phoneNumber = "+14155551234",
                normalizedNumber = "+14155551234"
            )
        )
        val viewModel = ContactViewModel(mockRepo)

        viewModel.setPermissionState(granted = true, permanentlyDenied = false)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state.isPermissionGranted)
        assertFalse(state.isPermissionDeniedPermanently)
        assertTrue(state.permissionChecked)
        assertEquals(1, state.deviceContacts.size)
        assertEquals("Alice Smith", state.deviceContacts[0].displayName)
    }

    @Test
    fun testContactViewModel_setPermissionDeniedPermanently() = runTest {
        val mockRepo = FakeContactRepository()
        val viewModel = ContactViewModel(mockRepo)

        viewModel.setPermissionState(granted = false, permanentlyDenied = true)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertFalse(state.isPermissionGranted)
        assertTrue(state.isPermissionDeniedPermanently)
        assertTrue(state.permissionChecked)
    }

    @Test
    fun testContactViewModel_searchFilter() = runTest {
        val mockRepo = FakeContactRepository()
        mockRepo.fakeDeviceContacts = listOf(
            DeviceContact(id = "1", displayName = "Alice Smith", phoneNumber = "9876543210", normalizedNumber = "+919876543210"),
            DeviceContact(id = "2", displayName = "Bob Jones", phoneNumber = "1234567890", normalizedNumber = "+11234567890")
        )
        val viewModel = ContactViewModel(mockRepo)
        viewModel.setPermissionState(granted = true)
        advanceUntilIdle()

        viewModel.onSearchQueryChanged("Alice")
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(1, state.deviceContacts.size)
        assertEquals("Alice Smith", state.deviceContacts[0].displayName)

        viewModel.onSearchQueryChanged("1234")
        advanceUntilIdle()

        val state2 = viewModel.uiState.value
        assertEquals(1, state2.deviceContacts.size)
        assertEquals("Bob Jones", state2.deviceContacts[0].displayName)
    }

    @Test
    fun testContactViewModel_dbErrorCaughtCleanly() = runTest {
        val mockRepo = FakeContactRepository(throwOnFlow = true)
        val viewModel = ContactViewModel(mockRepo)
        advanceUntilIdle()

        // Should not throw or crash; uiState remains safely accessible
        val state = viewModel.uiState.value
        assertNotNull(state)
        assertTrue(state.mutualFriends.isEmpty())
    }

    // ==========================================
    // 3. Demo Data Seeder Tests
    // ==========================================

    @Test
    fun testDemoDataSeeder_seedsBothConversationsIdempotently() = runTest {
        val fakeChatDao = FakeChatDao()
        val fakeMessageDao = FakeMessageDao()
        val fakeContactDao = FakeContactDao()

        // Initial Seed
        DemoDataSeeder.seedDemoConversations(fakeChatDao, fakeMessageDao, fakeContactDao)

        val personalChat = fakeChatDao.getChatById(DemoDataSeeder.DEMO_PERSONAL_CONVERSATION_ID)
        assertNotNull(personalChat)
        assertEquals("Demo Contact", personalChat?.participantName)
        assertEquals("NX-DEMO-CONTACT", personalChat?.participantNxId)

        val coreGroup = fakeChatDao.getChatById(DemoDataSeeder.DEMO_GROUP_NEXA_CORE_ID)
        assertNotNull(coreGroup)
        assertEquals("NEXA Core Team", coreGroup?.participantName)
        assertEquals(DemoDataSeeder.DEMO_GROUP_NEXA_CORE_ID, coreGroup?.participantNxId)

        val collegeGroup = fakeChatDao.getChatById(DemoDataSeeder.DEMO_GROUP_COLLEGE_ID)
        assertNotNull(collegeGroup)
        assertEquals("College Friends", collegeGroup?.participantName)
        assertEquals(DemoDataSeeder.DEMO_GROUP_COLLEGE_ID, collegeGroup?.participantNxId)

        val demoContact = fakeContactDao.getContact("NX-DEMO-CONTACT")
        assertNotNull(demoContact)
        assertEquals("Demo Contact", demoContact?.displayName)

        val coreMessages = fakeMessageDao.messages.filter { it.conversationId == DemoDataSeeder.DEMO_GROUP_NEXA_CORE_ID }
        assertEquals(3, coreMessages.size)

        val collegeMessages = fakeMessageDao.messages.filter { it.conversationId == DemoDataSeeder.DEMO_GROUP_COLLEGE_ID }
        assertEquals(3, collegeMessages.size)

        val personalMessages = fakeMessageDao.messages.filter { it.conversationId == DemoDataSeeder.DEMO_PERSONAL_CONVERSATION_ID }
        assertEquals(3, personalMessages.size)

        // Second Seed should be completely idempotent
        DemoDataSeeder.seedDemoConversations(fakeChatDao, fakeMessageDao, fakeContactDao)
        assertEquals(3, fakeMessageDao.messages.filter { it.conversationId == DemoDataSeeder.DEMO_GROUP_NEXA_CORE_ID }.size)
        assertEquals(3, fakeMessageDao.messages.filter { it.conversationId == DemoDataSeeder.DEMO_GROUP_COLLEGE_ID }.size)
        assertEquals(3, fakeMessageDao.messages.filter { it.conversationId == DemoDataSeeder.DEMO_PERSONAL_CONVERSATION_ID }.size)

        // Demo Contact & Rahul have valid SMS phone numbers; Sam (QR peer) intentionally has none
        assertEquals("+15550101001", demoContact?.phoneNumber)
        val samContact = fakeContactDao.getContact(DemoDataSeeder.DEMO_MEMBER_SAM_NX_ID)
        assertNotNull(samContact)
        assertNull(com.nexa.app.core.contacts.ContactVisibilityResolver.resolvePermittedSmsPhoneNumber(samContact!!))
    }

    @Test
    fun resolvePermittedSmsPhoneNumber_respectsPeerSharingAndLocalDeviceContacts() {
        val sharedQrPeer = ContactEntity(
            nxId = "NX-QR-SHARED",
            displayName = "Aria",
            publicKeyHex = "aa".repeat(32),
            phoneNumber = "+919988776655",
            isPhoneSharedByPeer = true,
            isPhoneInLocalAddressBook = false,
            connectionSource = "QR"
        )
        assertEquals(
            "+919988776655",
            com.nexa.app.core.contacts.ContactVisibilityResolver.resolvePermittedSmsPhoneNumber(sharedQrPeer)
        )

        val unsharedQrPeer = ContactEntity(
            nxId = "NX-QR-HIDDEN",
            displayName = "Zed",
            publicKeyHex = "bb".repeat(32),
            phoneNumber = null,
            isPhoneSharedByPeer = false,
            isPhoneInLocalAddressBook = false,
            connectionSource = "QR"
        )
        assertNull(
            com.nexa.app.core.contacts.ContactVisibilityResolver.resolvePermittedSmsPhoneNumber(unsharedQrPeer)
        )

        // Local device contact match when READ_CONTACTS returns a unique match
        val matchedFromDeviceBook = com.nexa.app.core.contacts.ContactVisibilityResolver.resolvePermittedSmsPhoneNumber(
            unsharedQrPeer,
            deviceContacts = listOf(
                DeviceContact(
                    id = "1",
                    displayName = "Zed",
                    phoneNumber = "9876543210",
                    normalizedNumber = "+919876543210"
                )
            )
        )
        assertEquals("+919876543210", matchedFromDeviceBook)
    }

    // ==========================================
    // 4. Fake Implementations for Testing
    // ==========================================

    private class FakeContactRepository(private val throwOnFlow: Boolean = false) : ContactRepository {
        var fakeDeviceContacts: List<DeviceContact> = emptyList()

        override suspend fun loadDeviceContacts(): Result<List<DeviceContact>> {
            return Result.success(fakeDeviceContacts)
        }

        override suspend fun syncPendingRequests(): Int = 0
        override suspend fun lookupSinglePhone(phoneNumber: String): Result<DeviceContact?> = Result.success(null)
        override suspend fun sendFriendRequest(targetNxId: String, introMessage: String?): Result<Unit> = Result.success(Unit)
        override suspend fun acceptFriendRequest(contact: ContactEntity): Result<Unit> = Result.success(Unit)
        override suspend fun rejectOrBlockContact(nxId: String, block: Boolean): Result<Unit> = Result.success(Unit)
        override suspend fun setContactNickname(nxId: String, customNickname: String?): Result<Unit> = Result.success(Unit)
        override suspend fun getContact(nxId: String): ContactEntity? = null

        override fun getContactsByStatus(status: ContactStatus): Flow<List<ContactEntity>> {
            return if (throwOnFlow) {
                flow { throw RuntimeException("DB Disk read error") }
            } else {
                flowOf(emptyList())
            }
        }

        override fun getPendingCount(): Flow<Int> {
            return if (throwOnFlow) {
                flow { throw RuntimeException("DB Disk count error") }
            } else {
                flowOf(0)
            }
        }

        override fun getAllContacts(): Flow<List<ContactEntity>> = flowOf(emptyList())
        override fun searchContacts(query: String): Flow<List<ContactEntity>> = flowOf(emptyList())
        override suspend fun discoverUser(nxId: String): Result<com.nexa.app.data.remote.dto.DiscoveredUserDto> =
            Result.failure(Exception("Not implemented"))
        override suspend fun getIncomingConnectionRequests(): Result<List<com.nexa.app.data.remote.dto.ConnectionRequestItemDto>> =
            Result.success(emptyList())
        override suspend fun getOutgoingConnectionRequests(): Result<List<com.nexa.app.data.remote.dto.ConnectionRequestItemDto>> =
            Result.success(emptyList())
        override suspend fun acceptConnectionRequestById(requestId: String, contact: ContactEntity): Result<Unit> =
            Result.success(Unit)
        override suspend fun rejectConnectionRequestById(requestId: String, nxId: String): Result<Unit> =
            Result.success(Unit)
        override suspend fun cancelConnectionRequestById(requestId: String): Result<Unit> =
            Result.success(Unit)
        override suspend fun removeConnection(targetNxId: String): Result<Unit> =
            Result.success(Unit)
        override suspend fun blockUser(targetNxId: String): Result<Unit> =
            Result.success(Unit)
        override suspend fun unblockUser(targetNxId: String): Result<Unit> =
            Result.success(Unit)
        override suspend fun getBlockedUsers(): Result<List<com.nexa.app.data.remote.dto.BlockedUserItemDto>> =
            Result.success(emptyList())
        override suspend fun syncConnectionsFromServer(): Result<List<ContactEntity>> =
            Result.success(emptyList())
    }

    private class FakeChatDao : ChatDao {
        override suspend fun setDisappearingSeconds(conversationId: String, seconds: Long): Int = 0
        override suspend fun getDisappearingSeconds(conversationId: String): Long? = null
        override suspend fun getDisappearingConversationIds(): List<String> = emptyList()
        val chats = mutableMapOf<String, ChatEntity>()

        override fun getChatsFlow(): Flow<List<ChatEntity>> = flowOf(chats.values.toList())
        override suspend fun upsertChat(chat: ChatEntity): Long {
            chats[chat.conversationId] = chat
            return 1L
        }
        override suspend fun getChatByParticipant(nxId: String): ChatEntity? =
            chats.values.firstOrNull { it.participantNxId == nxId }
        override suspend fun getChatById(conversationId: String): ChatEntity? =
            chats[conversationId]
        override suspend fun resetUnreadCount(conversationId: String): Int = 0
        override suspend fun markConversationUnread(conversationId: String, updatedAt: Long): Int {
            val chat = chats[conversationId] ?: return 0
            chats[conversationId] = chat.copy(hasManualUnread = true, updatedAt = updatedAt)
            return 1
        }
        override suspend fun deleteChat(conversationId: String): Int = 0
        override suspend fun updateParticipantName(nxId: String, newName: String): Int = 0
        override suspend fun clearLastMessageText(conversationId: String): Int = 1
        override fun getArchivedChatsFlow(): Flow<List<ChatEntity>> = flowOf(chats.values.filter { it.isArchived })
        override fun getChatsByTypeFlow(chatType: String): Flow<List<ChatEntity>> =
            flowOf(chats.values.filter { !it.isArchived && it.chatType == chatType })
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
        override fun getPriorityChatsFlow(): Flow<List<ChatEntity>> = flowOf(chats.values.filter { it.isPriorityBackup })
        override fun getPriorityPersonalChatsFlow(): Flow<List<ChatEntity>> = flowOf(chats.values.filter { it.isPriorityBackup && it.chatType != "GROUP" })
        override fun getPriorityGroupChatsFlow(): Flow<List<ChatEntity>> = flowOf(chats.values.filter { it.isPriorityBackup && it.chatType == "GROUP" })
        override suspend fun getPriorityChatIds(): List<String> = chats.values.filter { it.isPriorityBackup }.map { it.conversationId }
        override fun getPriorityChatCountFlow(): Flow<Int> = flowOf(chats.values.count { it.isPriorityBackup })
        override fun getPriorityPersonalChatCountFlow(): Flow<Int> = flowOf(chats.values.count { it.isPriorityBackup && it.chatType != "GROUP" })
        override fun getPriorityGroupChatCountFlow(): Flow<Int> = flowOf(chats.values.count { it.isPriorityBackup && it.chatType == "GROUP" })
        override suspend fun clearAllPriorityBackups(updatedAt: Long): Int {
            chats.values.filter { it.isPriorityBackup }.forEach { chats[it.conversationId] = it.copy(isPriorityBackup = false, updatedAt = updatedAt) }
            return 1
        }
        override suspend fun setConversationBackupPolicy(conversationId: String, policy: String, customCategoriesJson: String?, isPriority: Boolean, updatedAt: Long): Int {
            val existing = chats[conversationId] ?: return 0
            chats[conversationId] = existing.copy(backupPolicy = policy, customBackupCategories = customCategoriesJson, isPriorityBackup = isPriority, updatedAt = updatedAt)
            return 1
        }
        override fun getAllPersonalChatsFlow(): Flow<List<ChatEntity>> = flowOf(chats.values.filter { it.chatType != "GROUP" })
        override fun getAllGroupChatsFlow(): Flow<List<ChatEntity>> = flowOf(chats.values.filter { it.chatType == "GROUP" })
        override suspend fun getAllChatsForBackup(): List<ChatEntity> = chats.values.toList()
        override fun getExcludedChatCountFlow(): Flow<Int> = flowOf(chats.values.count { it.backupPolicy == "EXCLUDED" })
        override fun getCustomPolicyChatCountFlow(): Flow<Int> = flowOf(chats.values.count { it.backupPolicy == "CUSTOM" })
    }

    private class FakeMessageDao : MessageDao {
        override suspend fun deleteMessagesOlderThan(conversationId: String, cutoff: Long): Int = 0
        override suspend fun countLinkMessages(conversationId: String): Int = 0
        override suspend fun updateMessageContent(packetId: String, newContent: String, editedAt: Long): Int = 0
        override suspend fun tombstoneMessage(packetId: String, tombstoneText: String): Int = 0
        override suspend fun getUnreadIncomingPacketIds(conversationId: String): List<String> = emptyList()
        val messages = mutableListOf<MessageEntity>()

        override fun getMessagesFlow(conversationId: String): Flow<List<MessageEntity>> =
            flowOf(messages.filter { it.conversationId == conversationId })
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
            flowOf(emptyList())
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

    private class FakeContactDao : ContactDao {
        val contacts = mutableMapOf<String, ContactEntity>()

        override suspend fun upsertContact(contact: ContactEntity): Long {
            contacts[contact.nxId] = contact
            return 1L
        }
        override fun getContactsByStatus(status: ContactStatus): Flow<List<ContactEntity>> =
            flowOf(contacts.values.filter { it.status == status })
        override suspend fun getContact(nxId: String): ContactEntity? = contacts[nxId]
        override suspend fun updateStatus(nxId: String, newStatus: ContactStatus): Int = 1
        override suspend fun updateStatusMuted(nxId: String, isMuted: Boolean): Int {
            val contact = contacts[nxId] ?: return 0
            contacts[nxId] = contact.copy(isStatusMuted = isMuted)
            return 1
        }
        override suspend fun deleteContact(nxId: String): Int = 1
        override fun getPendingReceivedCount(): Flow<Int> = flowOf(0)
        override fun getAllContacts(): Flow<List<ContactEntity>> = flowOf(contacts.values.toList())
        override suspend fun updateNickname(nxId: String, nickname: String?): Int = 1
        override suspend fun updateDeviceContactName(nxId: String, deviceContactName: String?): Int = 1
        override fun searchContacts(query: String): Flow<List<ContactEntity>> = flowOf(emptyList())
        override suspend fun updatePeerPhoneSharing(nxId: String, isShared: Boolean, phone: String?): Int = 1
        override suspend fun updateAvatarUrl(nxId: String, avatarUrl: String?): Int = 1
        override suspend fun updateDeviceContactPhotoUri(nxId: String, photoUri: String?): Int = 1
        override suspend fun isUserBlocked(nxId: String): Boolean = false
        override fun isUserBlockedSync(nxId: String): Boolean = false
        override suspend fun getBlockedContactsList(): List<ContactEntity> = emptyList()
    }
}
