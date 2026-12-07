package com.nexa.app

import com.google.crypto.tink.subtle.X25519
import com.nexa.app.core.crypto.DoubleRatchetEngine
import com.nexa.app.core.presence.DefaultPresenceRepository
import com.nexa.app.core.presence.OfflineStatusMode
import com.nexa.app.core.presence.PresencePolicyEvaluator
import com.nexa.app.core.proto.NexaWirePacket
import com.nexa.app.core.proto.PacketType
import com.nexa.app.core.proto.PresencePayload
import com.nexa.app.core.proto.PresenceStatus
import com.nexa.app.core.proto.TypingPayload
import com.nexa.app.core.transport.NexaUniversalTransportIngest
import com.nexa.app.core.transport.TransportMedium
import com.nexa.app.data.local.dao.ChatDao
import com.nexa.app.data.local.dao.ContactDao
import com.nexa.app.data.local.dao.MessageDao
import com.nexa.app.data.local.dao.RatchetDao
import com.nexa.app.data.local.dao.UserDao
import com.nexa.app.data.local.entity.ChatEntity
import com.nexa.app.data.local.entity.ContactEntity
import com.nexa.app.data.local.entity.ContactStatus
import com.nexa.app.data.local.entity.MessageEntity
import com.nexa.app.data.local.entity.RatchetStateEntity
import com.nexa.app.data.local.entity.SkippedKeyEntity
import com.nexa.app.data.local.entity.UserEntity
import com.nexa.app.data.local.preferences.OnlinePrivacyMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Unit tests verifying strict real-time binding between Active Green Dot (🟢),
 * live WebSocket presence/typing state, and user privacy settings across all surfaces.
 */
class GreenDotPrivacySyncUnitTests {

    private lateinit var presenceRepository: DefaultPresenceRepository

    @Before
    fun setUp() {
        DefaultPresenceRepository.resetForTests()
        presenceRepository = DefaultPresenceRepository.getInstance()
        presenceRepository.clear()
    }

    @Test
    fun greenDot_isTrueOnlyWhenOnlineAndViewerPermitted() {
        val onlinePermitted = PresencePolicyEvaluator.evaluatePeerPresence(
            actualOnline = true,
            isTyping = false,
            showOnlineStatus = true,
            onlinePrivacyMode = OnlinePrivacyMode.EVERYONE,
            viewerNxId = "NX-VIEWER",
            isViewerInContacts = false,
            selectedAllowedNxIds = emptySet(),
            peerDisplayName = "Aarav"
        )
        assertTrue(onlinePermitted.isGreenDotVisible)
        assertEquals("Online", onlinePermitted.statusText)

        val offlinePermitted = PresencePolicyEvaluator.evaluatePeerPresence(
            actualOnline = false,
            isTyping = false,
            showOnlineStatus = true,
            onlinePrivacyMode = OnlinePrivacyMode.EVERYONE,
            viewerNxId = "NX-VIEWER",
            isViewerInContacts = true,
            selectedAllowedNxIds = emptySet(),
            offlineMode = OfflineStatusMode.LAST_SEEN_RECENTLY,
            peerDisplayName = "Aarav"
        )
        assertFalse(offlinePermitted.isGreenDotVisible)
        assertEquals("Last seen recently", offlinePermitted.statusText)
    }

    @Test
    fun greenDot_immediatelyHidesWhenPrivacyTurnedOffNobodyOrViewerExcluded() {
        val peerNxId = "NX-ROHIT"
        val allowedViewer = "NX-ALLOWED"
        val excludedViewer = "NX-EXCLUDED"

        // 1. Peer is connected with EVERYONE
        presenceRepository.updatePeerPresence(
            peerNxId = peerNxId,
            isOnline = true,
            offlineMode = OfflineStatusMode.TAKING_A_BREAK,
            showOnlineStatus = true,
            onlinePrivacyMode = OnlinePrivacyMode.EVERYONE
        )
        assertTrue(presenceRepository.getPeerPresenceUiState(peerNxId, excludedViewer, true, "Rohit").isGreenDotVisible)

        // 2. Toggle showOnlineStatus = false while peer stays connected
        presenceRepository.updatePeerPrivacy(
            peerNxId = peerNxId,
            showOnlineStatus = false,
            onlinePrivacyMode = OnlinePrivacyMode.EVERYONE
        )
        val hiddenMaster = presenceRepository.getPeerPresenceUiState(peerNxId, excludedViewer, true, "Rohit")
        assertFalse(hiddenMaster.isGreenDotVisible)
        assertEquals("Offline", hiddenMaster.statusText)

        // 3. Re-enable master toggle, switch audience to NOBODY
        presenceRepository.updatePeerPrivacy(
            peerNxId = peerNxId,
            showOnlineStatus = true,
            onlinePrivacyMode = OnlinePrivacyMode.NOBODY
        )
        val hiddenNobody = presenceRepository.getPeerPresenceUiState(peerNxId, allowedViewer, true, "Rohit")
        assertFalse(hiddenNobody.isGreenDotVisible)
        assertEquals("Offline", hiddenNobody.statusText)

        // 4. Switch audience to SELECTED_PEOPLE excluding excludedViewer
        presenceRepository.updatePeerPrivacy(
            peerNxId = peerNxId,
            showOnlineStatus = true,
            onlinePrivacyMode = OnlinePrivacyMode.SELECTED_PEOPLE,
            allowedViewerNxIds = setOf(allowedViewer)
        )
        val allowedState = presenceRepository.getPeerPresenceUiState(peerNxId, allowedViewer, true, "Rohit")
        val excludedState = presenceRepository.getPeerPresenceUiState(peerNxId, excludedViewer, true, "Rohit")
        assertTrue(allowedState.isGreenDotVisible)
        assertFalse(excludedState.isGreenDotVisible)
        assertEquals("Offline", excludedState.statusText)
    }

    @Test
    fun typingShowsTypingTextAndRespectsPrivacyForGreenDot() {
        val peerNxId = "NX-PRIYA"

        // Connected & allowed -> typing shows "typing..." + blinking green dot
        presenceRepository.updatePeerPresence(
            peerNxId = peerNxId,
            isOnline = true,
            showOnlineStatus = true,
            onlinePrivacyMode = OnlinePrivacyMode.MY_CONTACTS
        )
        presenceRepository.updatePeerTyping(peerNxId, true)

        val contactTyping = presenceRepository.getPeerPresenceUiState(peerNxId, "NX-FRIEND", true, "Priya")
        assertEquals("typing...", contactTyping.statusText)
        assertTrue(contactTyping.isTyping)
        assertTrue(contactTyping.isGreenDotVisible)
        assertTrue(contactTyping.isDotBlinking)

        // Non-contact (privacy disallows green dot) -> still shows "typing..." with green dot hidden
        val strangerTyping = presenceRepository.getPeerPresenceUiState(peerNxId, "NX-STRANGER", false, "Priya")
        assertEquals("typing...", strangerTyping.statusText)
        assertTrue(strangerTyping.isTyping)
        assertFalse(strangerTyping.isGreenDotVisible)
        assertFalse(strangerTyping.isDotBlinking)
    }

    @Test
    fun wireIngestUpdatesPresenceRepositoryOnOnlineHiddenOfflineAndTypingPackets() = runTest {
        val myNxId = "NX-ME-1"
        val peerNxId = "NX-PEER-2"
        val priv = X25519.generatePrivateKey()
        val pub = X25519.publicFromPrivate(priv)
        val pubHex = pub.joinToString("") { "%02x".format(it) }

        val userDao = FakePresenceTestUserDao(
            UserEntity(
                nxId = myNxId,
                fullName = "Me",
                phoneNumber = "+10000000001",
                age = 25,
                gender = "Male",
                bio = null,
                publicKeyHex = pubHex,
                isVerified = true
            )
        )
        val contactDao = FakePresenceTestContactDao(
            mutableMapOf(
                peerNxId to ContactEntity(
                    nxId = peerNxId,
                    displayName = "Peer",
                    publicKeyHex = pubHex,
                    status = ContactStatus.MUTUAL_FRIEND
                )
            )
        )
        val ingest = NexaUniversalTransportIngest(
            messageDao = FakePresenceTestMessageDao(),
            chatDao = FakePresenceTestChatDao(),
            userDao = userDao,
            contactDao = contactDao,
            doubleRatchetEngine = DoubleRatchetEngine(FakePresenceTestRatchetDao()) { Pair(priv, pub) }
        )

        // 1. Peer sends PRESENCE_ONLINE via WebSocket
        assertTrue(
            ingest.ingestWirePacket(
                NexaWirePacket(
                    packetId = "p1",
                    type = PacketType.PACKET_PRESENCE,
                    senderNxId = peerNxId,
                    recipientNxId = myNxId,
                    timestamp = 1000L,
                    presence = PresencePayload(
                        nxId = peerNxId,
                        status = PresenceStatus.PRESENCE_ONLINE,
                        timestamp = 1000L,
                        offlineMode = OfflineStatusMode.TAKING_A_BREAK.wireValue
                    )
                ),
                TransportMedium.INTERNET_WS
            )
        )
        var ui = presenceRepository.getPeerPresenceUiState(peerNxId, myNxId, true, "Peer")
        assertTrue(ui.isGreenDotVisible)
        assertEquals("Online", ui.statusText)

        // 2. Peer starts typing while online
        assertTrue(
            ingest.ingestWirePacket(
                NexaWirePacket(
                    packetId = "t1",
                    type = PacketType.PACKET_TYPING,
                    senderNxId = peerNxId,
                    recipientNxId = myNxId,
                    timestamp = 1100L,
                    typing = TypingPayload(conversationId = "NX-ME-1_NX-PEER-2", isTyping = true)
                ),
                TransportMedium.INTERNET_WS
            )
        )
        ui = presenceRepository.getPeerPresenceUiState(peerNxId, myNxId, true, "Peer")
        assertTrue(ui.isGreenDotVisible)
        assertTrue(ui.isDotBlinking)
        assertEquals("typing...", ui.statusText)

        // 3. Peer switches privacy to PRESENCE_HIDDEN while typing -> green dot disappears immediately, "typing..." stays
        assertTrue(
            ingest.ingestWirePacket(
                NexaWirePacket(
                    packetId = "p2",
                    type = PacketType.PACKET_PRESENCE,
                    senderNxId = peerNxId,
                    recipientNxId = myNxId,
                    timestamp = 1200L,
                    presence = PresencePayload(
                        nxId = peerNxId,
                        status = PresenceStatus.PRESENCE_HIDDEN,
                        timestamp = 1200L,
                        offlineMode = OfflineStatusMode.TAKING_A_BREAK.wireValue
                    )
                ),
                TransportMedium.INTERNET_WS
            )
        )
        ui = presenceRepository.getPeerPresenceUiState(peerNxId, myNxId, true, "Peer")
        assertFalse(ui.isGreenDotVisible)
        assertFalse(ui.isDotBlinking)
        assertEquals("typing...", ui.statusText)

        // 4. Peer re-enables online and stops typing -> steady green dot returns
        ingest.ingestWirePacket(
            NexaWirePacket(
                packetId = "p3",
                type = PacketType.PACKET_PRESENCE,
                senderNxId = peerNxId,
                recipientNxId = myNxId,
                timestamp = 1300L,
                presence = PresencePayload(
                    nxId = peerNxId,
                    status = PresenceStatus.PRESENCE_ONLINE,
                    timestamp = 1300L,
                    offlineMode = OfflineStatusMode.TAKING_A_BREAK.wireValue
                )
            ),
            TransportMedium.INTERNET_WS
        )
        ingest.ingestWirePacket(
            NexaWirePacket(
                packetId = "t2",
                type = PacketType.PACKET_TYPING,
                senderNxId = peerNxId,
                recipientNxId = myNxId,
                timestamp = 1350L,
                typing = TypingPayload(conversationId = "NX-ME-1_NX-PEER-2", isTyping = false)
            ),
            TransportMedium.INTERNET_WS
        )
        ui = presenceRepository.getPeerPresenceUiState(peerNxId, myNxId, true, "Peer")
        assertTrue(ui.isGreenDotVisible)
        assertFalse(ui.isDotBlinking)
        assertEquals("Online", ui.statusText)

        // 5. Peer disconnects (PRESENCE_OFFLINE) -> green dot gone, permitted offline status shown
        ingest.ingestWirePacket(
            NexaWirePacket(
                packetId = "p4",
                type = PacketType.PACKET_PRESENCE,
                senderNxId = peerNxId,
                recipientNxId = myNxId,
                timestamp = 1400L,
                presence = PresencePayload(
                    nxId = peerNxId,
                    status = PresenceStatus.PRESENCE_OFFLINE,
                    timestamp = 1400L,
                    offlineMode = OfflineStatusMode.TAKING_A_BREAK.wireValue
                )
            ),
            TransportMedium.INTERNET_WS
        )
        ui = presenceRepository.getPeerPresenceUiState(peerNxId, myNxId, true, "Peer")
        assertFalse(ui.isGreenDotVisible)
        assertFalse(ui.isTyping)
        assertEquals("Peer is taking a break — back soon", ui.statusText)
    }
}

private class FakePresenceTestUserDao(private var user: UserEntity?) : UserDao {
    override suspend fun saveUserProfile(user: UserEntity): Long { this.user = user; return 1L }
    override fun getProfileByNxIdFlow(nxId: String): Flow<UserEntity?> = flowOf(if (user?.nxId == nxId) user else null)
    override suspend fun getProfileByNxId(nxId: String): UserEntity? = if (user?.nxId == nxId) user else null
    override suspend fun getLocalProfile(): UserEntity? = user
    override fun getActiveUserFlow(): Flow<UserEntity?> = flowOf(user)
    override suspend fun getActiveNxId(): String? = user?.nxId
    override suspend fun countVerifiedUsers(): Int = if (user?.isVerified == true) 1 else 0
    override suspend fun updateFullName(nxId: String, fullName: String): Int = 1
    override suspend fun updatePhoneNumber(nxId: String, phoneNumber: String): Int = 1
    override suspend fun deleteDemoProfile(): Int = 0
    override suspend fun deleteProfileByNxId(nxId: String): Int = 0
    override suspend fun clearProfile(): Int { user = null; return 1 }
}

private class FakePresenceTestContactDao(val contacts: MutableMap<String, ContactEntity>) : ContactDao {
    override suspend fun upsertContact(contact: ContactEntity): Long { contacts[contact.nxId] = contact; return 1L }
    override fun getContactsByStatus(status: ContactStatus): Flow<List<ContactEntity>> = flowOf(contacts.values.filter { it.status == status })
    override suspend fun getContact(nxId: String): ContactEntity? = contacts[nxId]
    override suspend fun updateStatus(nxId: String, newStatus: ContactStatus): Int = 0
    override suspend fun updateStatusMuted(nxId: String, isMuted: Boolean): Int = 0
    override suspend fun deleteContact(nxId: String): Int = 0
    override fun getPendingReceivedCount(): Flow<Int> = flowOf(0)
    override fun getAllContacts(): Flow<List<ContactEntity>> = flowOf(contacts.values.toList())
    override suspend fun updateNickname(nxId: String, nickname: String?): Int = 0
    override suspend fun updateDeviceContactName(nxId: String, deviceContactName: String?): Int = 0
    override fun searchContacts(query: String): Flow<List<ContactEntity>> = flowOf(emptyList())
    override suspend fun updatePeerPhoneSharing(nxId: String, isShared: Boolean, phone: String?): Int = 0
    override suspend fun updateAvatarUrl(nxId: String, avatarUrl: String?): Int = 0
    override suspend fun updateDeviceContactPhotoUri(nxId: String, photoUri: String?): Int = 0
    override suspend fun isUserBlocked(nxId: String): Boolean = contacts[nxId]?.status == ContactStatus.BLOCKED
    override fun isUserBlockedSync(nxId: String): Boolean = contacts[nxId]?.status == ContactStatus.BLOCKED
    override suspend fun getBlockedContactsList(): List<ContactEntity> = emptyList()
}

private class FakePresenceTestMessageDao : MessageDao {
    override suspend fun deleteMessagesOlderThan(conversationId: String, cutoff: Long): Int = 0
    override suspend fun countLinkMessages(conversationId: String): Int = 0
    private val map = linkedMapOf<String, MessageEntity>()
    override fun getMessagesFlow(conversationId: String): Flow<List<MessageEntity>> = flowOf(emptyList())
    override suspend fun insertMessage(message: MessageEntity): Long { map[message.packetId] = message; return 1L }
    override suspend fun insertMessageIfNotExists(message: MessageEntity): Long { map[message.packetId] = message; return 1L }
    override suspend fun updateMessageStatus(packetId: String, status: String): Int = 0
    override suspend fun updateMessageStatusMonotonic(packetId: String, targetStatus: String, targetRank: Int): Int = 0
    override suspend fun getUnreadIncomingMessages(conversationId: String): List<MessageEntity> = emptyList()
    override suspend fun getPendingOutgoingMessages(): List<MessageEntity> = emptyList()
    override suspend fun markMessagesAsRead(conversationId: String): Int = 0
    override suspend fun getMessageByPacketId(packetId: String): MessageEntity? = map[packetId]
    override suspend fun getLatestMessage(conversationId: String): MessageEntity? = null
    override fun getPinnedMessagesFlow(conversationId: String, currentTimeMillis: Long): Flow<List<MessageEntity>> = flowOf(emptyList())
    override suspend fun getPinnedMessages(conversationId: String, currentTimeMillis: Long): List<MessageEntity> = emptyList()
    override suspend fun getPinnedMessagesCount(conversationId: String, currentTimeMillis: Long): Int = 0
    override suspend fun clearExpiredPins(conversationId: String, currentTimeMillis: Long): Int = 0
    override suspend fun updatePinStatus(packetId: String, isPinned: Boolean, pinnedExpiresAt: Long?, pinnedAt: Long?): Int = 0
    override suspend fun unpinMessage(packetId: String): Int = 0
    override suspend fun deleteMessagesForConversation(conversationId: String): Int = 0
    override suspend fun getMessageIdsAfterTimestamp(conversationId: String, afterTimestamp: Long, limit: Int): List<String> = emptyList()
    override suspend fun getMessagesAfterTimestamp(conversationId: String, afterTimestamp: Long, limit: Int): List<MessageEntity> = emptyList()
    override suspend fun searchMessagesInConversation(conversationId: String, query: String): List<MessageEntity> = emptyList()
    override suspend fun getFirstMessageOnDate(conversationId: String, startOfDay: Long, endOfDay: Long): MessageEntity? = null
    override suspend fun getMessagesOnDate(conversationId: String, startOfDay: Long, endOfDay: Long): List<MessageEntity> = emptyList()
    override suspend fun countMessagesOnDate(conversationId: String, startOfDay: Long, endOfDay: Long): Int = 0
    override suspend fun countMessagesBeforeTimestamp(conversationId: String, timestamp: Long): Int = 0
    override suspend fun getMessagesPaged(conversationId: String, limit: Int, offset: Int): List<MessageEntity> = emptyList()
    override suspend fun getNextLocalSequence(conversationId: String): Long = 1L
    override suspend fun softDeleteMessage(packetId: String): Int = 0
    override suspend fun updateStarredStatus(packetId: String, isStarred: Boolean): Int = 0
    override suspend fun updateMessageContent(packetId: String, newContent: String, editedAt: Long): Int = 0
    override suspend fun tombstoneMessage(packetId: String, tombstoneText: String): Int = 0
    override suspend fun getUnreadIncomingPacketIds(conversationId: String): List<String> = emptyList()
}

private class FakePresenceTestChatDao : ChatDao {
    override suspend fun setDisappearingSeconds(conversationId: String, seconds: Long): Int = 0
    override suspend fun getDisappearingSeconds(conversationId: String): Long? = null
    override suspend fun getDisappearingConversationIds(): List<String> = emptyList()
    private val chats = linkedMapOf<String, ChatEntity>()
    override fun getChatsFlow(): Flow<List<ChatEntity>> = flowOf(chats.values.toList())
    override fun getArchivedChatsFlow(): Flow<List<ChatEntity>> = flowOf(emptyList())
    override fun getChatsByTypeFlow(chatType: String): Flow<List<ChatEntity>> = flowOf(emptyList())
    override suspend fun upsertChat(chat: ChatEntity): Long { chats[chat.conversationId] = chat; return 1L }
    override suspend fun getChatByParticipant(nxId: String): ChatEntity? = chats.values.firstOrNull { it.participantNxId == nxId }
    override suspend fun getChatById(conversationId: String): ChatEntity? = chats[conversationId]
    override suspend fun resetUnreadCount(conversationId: String): Int = 0
    override suspend fun markConversationUnread(conversationId: String, updatedAt: Long): Int = 0
    override suspend fun deleteChat(conversationId: String): Int = 0
    override suspend fun updateParticipantName(nxId: String, newName: String): Int = 0
    override suspend fun clearLastMessageText(conversationId: String): Int = 0
    override suspend fun updatePinStatus(conversationId: String, isPinned: Boolean, pinPosition: Int, pinnedAt: Long?, updatedAt: Long): Int = 0
    override suspend fun updateArchiveStatus(conversationId: String, isArchived: Boolean, archivedAt: Long?, updatedAt: Long): Int = 0
    override suspend fun updateMuteStatus(conversationId: String, isMuted: Boolean, mutedUntil: Long, updatedAt: Long): Int = 0
    override suspend fun updateLastMessage(conversationId: String, text: String, timestamp: Long, lastMessageId: String?, lastSenderNxId: String?): Int = 0
    override suspend fun incrementUnread(conversationId: String): Int = 0
    override suspend fun countActiveChats(): Int = 0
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

private class FakePresenceTestRatchetDao : RatchetDao {
    private val sessions = mutableMapOf<String, RatchetStateEntity>()
    private val skippedKeys = mutableMapOf<String, SkippedKeyEntity>()
    override suspend fun upsertSession(session: RatchetStateEntity): Long { sessions[session.contactNxId] = session; return 1L }
    override suspend fun getSession(contactNxId: String): RatchetStateEntity? = sessions[contactNxId]
    override suspend fun getSessionById(sessionId: String): RatchetStateEntity? = sessions.values.find { it.sessionId == sessionId }
    override suspend fun deleteSession(contactNxId: String): Int = if (sessions.remove(contactNxId) != null) 1 else 0
    override suspend fun insertSkippedKey(key: SkippedKeyEntity): Long = 1L
    override suspend fun getSkippedKey(contactNxId: String, seq: Int): SkippedKeyEntity? = skippedKeys["${contactNxId}_$seq"]
    override suspend fun getSkippedKeyByHeader(contactNxId: String, ratchetPubHex: String, msgIdx: Int): SkippedKeyEntity? = null
    override suspend fun deleteSkippedKey(contactNxId: String, seq: Int): Int = 0
    override suspend fun deleteSkippedKeyByHeader(contactNxId: String, ratchetPubHex: String, msgIdx: Int): Int = 0
    override suspend fun purgeOldSkippedKeys(thresholdTimestamp: Long): Int = 0
    override suspend fun countSkippedKeys(contactNxId: String): Int = 0
}
