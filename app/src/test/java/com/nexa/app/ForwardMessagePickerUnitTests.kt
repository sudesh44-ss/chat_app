package com.nexa.app

import com.nexa.app.core.group.GroupConfig
import com.nexa.app.core.network.ConnectionState
import com.nexa.app.core.ordering.ChatOutboxQueueManager
import com.nexa.app.core.proto.NexaWirePacket
import com.nexa.app.core.util.SafeMessageParser
import com.nexa.app.data.local.dao.ChatDao
import com.nexa.app.data.local.dao.ChatMemberDao
import com.nexa.app.data.local.dao.UserDao
import com.nexa.app.data.local.entity.ChatEntity
import com.nexa.app.data.local.entity.ChatMemberEntity
import com.nexa.app.data.local.entity.ContactEntity
import com.nexa.app.data.local.entity.ContactStatus
import com.nexa.app.data.local.entity.UserEntity
import com.nexa.app.data.remote.signaling.SignalingMessage
import com.nexa.app.domain.model.ChatConversation
import com.nexa.app.domain.model.DeviceContact
import com.nexa.app.domain.model.Message
import com.nexa.app.domain.model.MessageStatus
import com.nexa.app.domain.model.MessageType
import com.nexa.app.domain.model.TransportType
import com.nexa.app.domain.repository.ChatRepository
import com.nexa.app.domain.repository.ContactRepository
import com.nexa.app.presentation.chat.ChatViewModel
import com.nexa.app.presentation.chat.ForwardPayload
import com.nexa.app.presentation.chat.components.ForwardFilterCategory
import com.nexa.app.presentation.chat.components.filterForwardTargets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class ForwardMessagePickerUnitTests {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeForwardChatRepository(
        private val chats: List<ChatConversation>
    ) : ChatRepository {
        private val outbox = ChatOutboxQueueManager()
        val dispatchedMessages = mutableListOf<Message>()

        override fun getMessages(conversationId: String): Flow<List<Message>> = flowOf(emptyList())
        override fun getConversations(): Flow<List<ChatConversation>> = flowOf(chats)

        override suspend fun sendMessage(
            recipientNxId: String,
            text: String,
            transport: TransportType,
            destinationPhone: String?
        ): Result<Message> = sendMessage(recipientNxId, text, transport, destinationPhone, null, false, false)

        override suspend fun sendMessage(
            recipientNxId: String,
            text: String,
            transport: TransportType,
            destinationPhone: String?,
            replyToMessageId: String?,
            isScheduledDispatch: Boolean,
            isForwarded: Boolean
        ): Result<Message> {
            val convId = chats.firstOrNull {
                it.conversationId == recipientNxId || it.participantNxId == recipientNxId
            }?.conversationId ?: "conv_$recipientNxId"
            val pktId = UUID.randomUUID().toString()
            val msg = outbox.reserveAndEnqueue(
                conversationId = convId,
                messageId = pktId,
                onReserved = {},
                onDispatch = { seq ->
                    val built = Message(
                        packetId = pktId,
                        conversationId = convId,
                        senderNxId = "NX-ME",
                        recipientNxId = recipientNxId,
                        plainTextContent = text,
                        status = MessageStatus.SENT,
                        timestamp = System.currentTimeMillis(),
                        isOutgoing = true,
                        transportType = transport,
                        clientSeq = seq.clientSeq,
                        prevMessageId = seq.prevMessageId,
                        isForwarded = isForwarded
                    )
                    dispatchedMessages.add(built)
                    built
                }
            )
            return Result.success(msg)
        }

        override suspend fun sendMediaMessage(
            recipientNxId: String,
            localPath: String,
            messageType: MessageType,
            caption: String,
            replyToMessageId: String?,
            durationMs: Long?,
            waveform: List<Float>,
            isForwarded: Boolean
        ): Result<Message> {
            val convId = chats.firstOrNull {
                it.conversationId == recipientNxId || it.participantNxId == recipientNxId
            }?.conversationId ?: "conv_$recipientNxId"
            val pktId = UUID.randomUUID().toString()
            val msg = outbox.reserveAndEnqueue(
                conversationId = convId,
                messageId = pktId,
                onReserved = {},
                onDispatch = { seq ->
                    val built = Message(
                        packetId = pktId,
                        conversationId = convId,
                        senderNxId = "NX-ME",
                        recipientNxId = recipientNxId,
                        plainTextContent = localPath,
                        status = MessageStatus.SENT,
                        timestamp = System.currentTimeMillis(),
                        isOutgoing = true,
                        transportType = TransportType.INTERNET,
                        messageType = messageType,
                        clientSeq = seq.clientSeq,
                        prevMessageId = seq.prevMessageId,
                        isForwarded = isForwarded
                    )
                    dispatchedMessages.add(built)
                    built
                }
            )
            return Result.success(msg)
        }

        override suspend fun markConversationRead(conversationId: String) {}
        override suspend fun createOrGetConversation(participantNxId: String, participantName: String?): ChatConversation =
            chats.first()
        override fun startConnection() {}
        override fun stopConnection() {}
        override fun getConnectionState(): StateFlow<ConnectionState> = MutableStateFlow(ConnectionState.Connected)
        override suspend fun handleIncomingDataSmsPacket(packet: NexaWirePacket) {}
        override fun sendTypingIndicator(recipientNxId: String, conversationId: String, isTyping: Boolean) {}
        override fun getTypingEvents(): Flow<Pair<String, Boolean>> = flowOf()
    }

    private class FakeForwardContactRepo(
        private val contacts: Map<String, ContactEntity>,
        private val blocked: Set<String>
    ) : ContactRepository {
        override suspend fun sendFriendRequest(targetNxId: String, introMessage: String?): Result<Unit> = Result.success(Unit)
        override suspend fun acceptFriendRequest(contact: ContactEntity): Result<Unit> = Result.success(Unit)
        override suspend fun rejectOrBlockContact(nxId: String, block: Boolean): Result<Unit> = Result.success(Unit)
        override suspend fun syncPendingRequests(): Int = 0
        override fun getContactsByStatus(status: ContactStatus): Flow<List<ContactEntity>> = flowOf(emptyList())
        override fun getPendingCount(): Flow<Int> = flowOf(0)
        override fun getAllContacts(): Flow<List<ContactEntity>> = flowOf(contacts.values.toList())
        override suspend fun getContact(nxId: String): ContactEntity? = contacts[nxId]
        override suspend fun setContactNickname(nxId: String, customNickname: String?): Result<Unit> = Result.success(Unit)
        override fun searchContacts(query: String): Flow<List<ContactEntity>> = flowOf(emptyList())
        override suspend fun loadDeviceContacts(): Result<List<DeviceContact>> = Result.success(emptyList())
        override suspend fun lookupSinglePhone(phoneNumber: String): Result<DeviceContact?> = Result.success(null)
        override suspend fun isUserBlocked(targetNxId: String): Boolean = targetNxId in blocked
    }

    private class FakeForwardChatDao(
        private val entities: Map<String, ChatEntity>
    ) : ChatDao {
        override suspend fun setDisappearingSeconds(conversationId: String, seconds: Long): Int = 0
        override suspend fun getDisappearingSeconds(conversationId: String): Long? = null
        override suspend fun getDisappearingConversationIds(): List<String> = emptyList()
        override fun getChatsFlow(): Flow<List<ChatEntity>> = flowOf(entities.values.toList())
        override fun getArchivedChatsFlow(): Flow<List<ChatEntity>> = flowOf(emptyList())
        override fun getChatsByTypeFlow(chatType: String): Flow<List<ChatEntity>> = flowOf(emptyList())
        override suspend fun upsertChat(chat: ChatEntity): Long = 1L
        override suspend fun getChatByParticipant(nxId: String): ChatEntity? = entities.values.firstOrNull { it.participantNxId == nxId }
        override suspend fun getChatById(conversationId: String): ChatEntity? = entities[conversationId]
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
        override suspend fun countActiveChats(): Int = entities.size
        override suspend fun setPriorityBackup(conversationId: String, isPriority: Boolean, updatedAt: Long): Int = 0
        override suspend fun setConversationBackupPolicy(conversationId: String, policy: String, customCategoriesJson: String?, isPriority: Boolean, updatedAt: Long): Int = 0
        override fun getPriorityChatsFlow(): Flow<List<ChatEntity>> = flowOf(emptyList())
        override fun getPriorityPersonalChatsFlow(): Flow<List<ChatEntity>> = flowOf(emptyList())
        override fun getPriorityGroupChatsFlow(): Flow<List<ChatEntity>> = flowOf(emptyList())
        override fun getAllPersonalChatsFlow(): Flow<List<ChatEntity>> = flowOf(emptyList())
        override fun getAllGroupChatsFlow(): Flow<List<ChatEntity>> = flowOf(emptyList())
        override suspend fun getAllChatsForBackup(): List<ChatEntity> = emptyList()
        override suspend fun getPriorityChatIds(): List<String> = emptyList()
        override fun getPriorityChatCountFlow(): Flow<Int> = flowOf(0)
        override fun getPriorityPersonalChatCountFlow(): Flow<Int> = flowOf(0)
        override fun getPriorityGroupChatCountFlow(): Flow<Int> = flowOf(0)
        override fun getExcludedChatCountFlow(): Flow<Int> = flowOf(0)
        override fun getCustomPolicyChatCountFlow(): Flow<Int> = flowOf(0)
        override suspend fun clearAllPriorityBackups(updatedAt: Long): Int = 0
    }

    private class FakeForwardChatMemberDao(
        private val membersByChat: Map<String, List<ChatMemberEntity>>
    ) : ChatMemberDao {
        override fun getActiveMembersFlow(chatId: String): Flow<List<ChatMemberEntity>> = flowOf(membersByChat[chatId].orEmpty())
        override suspend fun getActiveMembers(chatId: String): List<ChatMemberEntity> = membersByChat[chatId].orEmpty()
        override suspend fun getMember(chatId: String, userNxId: String): ChatMemberEntity? =
            membersByChat[chatId]?.firstOrNull { it.userNxId == userNxId }
        override suspend fun upsertMember(member: ChatMemberEntity): Long = 1L
        override suspend fun updateMembershipState(chatId: String, userNxId: String, state: String, leftAt: Long?): Int = 0
        override suspend fun updateMemberRole(chatId: String, userNxId: String, role: String): Int = 0
        override suspend fun removeMember(chatId: String, userNxId: String): Int = 0
        override suspend fun countActiveMembers(chatId: String): Int = membersByChat[chatId]?.size ?: 0
        override fun getPastMembersFlow(chatId: String): Flow<List<ChatMemberEntity>> = flowOf(emptyList())
    }

    private class FakeForwardUserDao(private val myNxId: String) : UserDao {
        private val profile = UserEntity(
            nxId = myNxId,
            fullName = "Me",
            phoneNumber = "+910000000000",
            age = 25,
            gender = null,
            bio = null,
            publicKeyHex = "a".repeat(64),
            isVerified = true
        )
        override suspend fun saveUserProfile(user: UserEntity): Long = 1L
        override fun getProfileByNxIdFlow(nxId: String): Flow<UserEntity?> = flowOf(profile)
        override suspend fun getProfileByNxId(nxId: String): UserEntity? = profile
        override suspend fun getLocalProfile(): UserEntity = profile
        override fun getActiveUserFlow(): Flow<UserEntity?> = flowOf(profile)
        override suspend fun getActiveNxId(): String = myNxId
        override suspend fun countVerifiedUsers(): Int = 1
        override suspend fun updateFullName(nxId: String, fullName: String): Int = 1
        override suspend fun updatePhoneNumber(nxId: String, phoneNumber: String): Int = 1
        override suspend fun deleteDemoProfile(): Int = 0
        override suspend fun deleteProfileByNxId(nxId: String): Int = 0
        override suspend fun clearProfile(): Int = 0
    }

    @Test
    fun forwardPicker_loadsAllActiveChatsAndGroups_excludesBlockedAndArchived_andFilters() = runBlocking {
        val convs = listOf(
            ChatConversation(
                conversationId = "conv_rahul",
                participantNxId = "NX-RAHUL",
                participantName = "Rahul",
                chatType = "DIRECT",
                lastMessageTimestamp = 2000L
            ),
            ChatConversation(
                conversationId = "conv_blocked",
                participantNxId = "NX-SPAM",
                participantName = "Spam User",
                chatType = "DIRECT",
                lastMessageTimestamp = 9000L
            ),
            ChatConversation(
                conversationId = "conv_archived",
                participantNxId = "NX-OLD",
                participantName = "Archived Friend",
                chatType = "DIRECT",
                isArchived = true,
                lastMessageTimestamp = 8000L
            ),
            ChatConversation(
                conversationId = "grp_design",
                participantNxId = "GRP-DESIGN",
                participantName = "Design Team",
                title = "Design Team",
                chatType = "GROUP",
                isPinned = true,
                pinPosition = 0,
                lastMessageTimestamp = 1500L
            ),
            ChatConversation(
                conversationId = "grp_announce",
                participantNxId = "GRP-ANN",
                participantName = "Announcements",
                title = "Announcements",
                chatType = "GROUP",
                lastMessageTimestamp = 3000L
            )
        )
        val contacts = mapOf(
            "NX-RAHUL" to ContactEntity(
                nxId = "NX-RAHUL",
                displayName = "Rahul",
                publicKeyHex = "b".repeat(64),
                customNickname = "Rahul Bhai",
                status = ContactStatus.MUTUAL_FRIEND
            )
        )
        val chatEntities = mapOf(
            "grp_design" to ChatEntity(
                conversationId = "grp_design",
                participantNxId = "GRP-DESIGN",
                chatType = "GROUP",
                title = "Design Team",
                sendPermission = GroupConfig.PERMISSION_EVERYONE
            ),
            "grp_announce" to ChatEntity(
                conversationId = "grp_announce",
                participantNxId = "GRP-ANN",
                chatType = "GROUP",
                title = "Announcements",
                sendPermission = GroupConfig.PERMISSION_ADMINS_ONLY
            )
        )
        val memberMap = mapOf(
            "grp_design" to listOf(
                ChatMemberEntity(chatId = "grp_design", userNxId = "NX-ME", role = GroupConfig.ROLE_MEMBER),
                ChatMemberEntity(chatId = "grp_design", userNxId = "NX-RAHUL", role = GroupConfig.ROLE_ADMIN),
                ChatMemberEntity(chatId = "grp_design", userNxId = "NX-PRIYA", role = GroupConfig.ROLE_MEMBER)
            ),
            "grp_announce" to listOf(
                ChatMemberEntity(chatId = "grp_announce", userNxId = "NX-ME", role = GroupConfig.ROLE_MEMBER),
                ChatMemberEntity(chatId = "grp_announce", userNxId = "NX-PRIYA", role = GroupConfig.ROLE_ADMIN)
            )
        )

        val vm = ChatViewModel(
            chatRepository = FakeForwardChatRepository(convs),
            contactRepository = FakeForwardContactRepo(contacts, blocked = setOf("NX-SPAM")),
            chatDao = FakeForwardChatDao(chatEntities),
            chatMemberDao = FakeForwardChatMemberDao(memberMap),
            userDao = FakeForwardUserDao("NX-ME")
        )

        val targets = vm.loadForwardTargets()
        assertEquals(3, targets.size)
        // Pinned group sorts first
        assertEquals("grp_design", targets[0].conversationId)
        assertTrue(targets[0].isGroup)
        assertEquals(3, targets[0].memberCount)
        assertFalse(targets[0].isPostingRestricted)

        // Admins-Only group where NX-ME is only MEMBER is locked
        val announce = targets.first { it.conversationId == "grp_announce" }
        assertTrue(announce.isPostingRestricted)
        assertEquals("Only admins can send messages", announce.restrictionLabel)

        // Personal chat resolves 3-tier custom nickname
        val rahul = targets.first { it.conversationId == "conv_rahul" }
        assertFalse(rahul.isGroup)
        assertEquals("Rahul Bhai", rahul.displayName)

        // Category & Search filters
        assertEquals(1, filterForwardTargets(targets, "", ForwardFilterCategory.CHATS).size)
        assertEquals(2, filterForwardTargets(targets, "", ForwardFilterCategory.GROUPS).size)
        assertEquals(listOf("Design Team"), filterForwardTargets(targets, "design", ForwardFilterCategory.ALL).map { it.displayName })
        assertEquals(listOf("Rahul Bhai"), filterForwardTargets(targets, "NX-RAHUL", ForwardFilterCategory.ALL).map { it.displayName })
    }

    @Test
    fun forwardItemsToTargets_enqueuesWithIsForwardedSequentialClientSeq_andSkipsAdminsOnlyGroups() = runBlocking {
        val convs = listOf(
            ChatConversation(conversationId = "conv_rahul", participantNxId = "NX-RAHUL", participantName = "Rahul", chatType = "DIRECT"),
            ChatConversation(conversationId = "grp_open", participantNxId = "GRP-OPEN", participantName = "Friends Group", title = "Friends Group", chatType = "GROUP"),
            ChatConversation(conversationId = "grp_locked", participantNxId = "GRP-LOCK", participantName = "Admin Broadcast", title = "Admin Broadcast", chatType = "GROUP")
        )
        val chatEntities = mapOf(
            "grp_open" to ChatEntity("grp_open", "GRP-OPEN", chatType = "GROUP", title = "Friends Group", sendPermission = GroupConfig.PERMISSION_EVERYONE),
            "grp_locked" to ChatEntity("grp_locked", "GRP-LOCK", chatType = "GROUP", title = "Admin Broadcast", sendPermission = GroupConfig.PERMISSION_ADMINS_ONLY)
        )
        val members = mapOf(
            "grp_open" to listOf(ChatMemberEntity(chatId = "grp_open", userNxId = "NX-ME", role = GroupConfig.ROLE_MEMBER)),
            "grp_locked" to listOf(ChatMemberEntity(chatId = "grp_locked", userNxId = "NX-ME", role = GroupConfig.ROLE_MEMBER))
        )
        val repo = FakeForwardChatRepository(convs)
        val vm = ChatViewModel(
            chatRepository = repo,
            chatDao = FakeForwardChatDao(chatEntities),
            chatMemberDao = FakeForwardChatMemberDao(members),
            userDao = FakeForwardUserDao("NX-ME")
        )

        val targets = vm.loadForwardTargets()
        val msg1 = Message(
            packetId = "orig_1",
            conversationId = "conv_other",
            senderNxId = "NX-OTHER",
            recipientNxId = "NX-ME",
            plainTextContent = "Meeting at 5 PM",
            status = MessageStatus.DELIVERED,
            timestamp = 1000L,
            isOutgoing = false,
            transportType = TransportType.INTERNET
        )
        val msg2 = msg1.copy(packetId = "orig_2", plainTextContent = "Bring laptop")

        // Forward multi-selection to all loaded targets -> locked group MUST be skipped!
        val sentTargetCount = vm.forwardItemsToTargets(targets, ForwardPayload.MultiSelection(listOf(msg1, msg2)))
        assertEquals(2, sentTargetCount)
        assertEquals(4, repo.dispatchedMessages.size)

        // All forwarded messages carry isForwarded = true and NEVER hit grp_locked
        assertTrue(repo.dispatchedMessages.all { it.isForwarded })
        assertTrue(repo.dispatchedMessages.none { it.conversationId == "grp_locked" })

        val rahulMsgs = repo.dispatchedMessages.filter { it.conversationId == "conv_rahul" }
        val groupMsgs = repo.dispatchedMessages.filter { it.conversationId == "grp_open" }
        assertEquals(listOf(1L, 2L), rahulMsgs.map { it.clientSeq })
        assertEquals(listOf(1L, 2L), groupMsgs.map { it.clientSeq })
    }

    @Test
    fun wirePayload_andOfferTransfer_preserveIsForwardedFlag() {
        val wireText = SafeMessageParser.formatOutgoingPayload(
            text = "Forwarded note",
            clientSeq = 4L,
            prevMessageId = "pkt_3",
            isForwarded = true
        )
        val parsedText = SafeMessageParser.parseIncomingPayload(wireText)
        assertEquals("Forwarded note", parsedText.plainText)
        assertEquals(4L, parsedText.clientSeq)
        assertEquals("pkt_3", parsedText.prevMessageId)
        assertTrue(parsedText.isForwarded)

        val offer = SignalingMessage.OfferTransfer(
            transferId = 555L,
            fileName = "invoice.pdf",
            fileSizeBytes = 1024L,
            fileHash = "f".repeat(64),
            senderNxId = "NX-A",
            recipientNxId = "NX-B",
            clientSeq = 5L,
            conversationId = "NX-A_NX-B",
            isForwarded = true
        )
        val decodedOffer = SignalingMessage.fromJson(offer.toJson().toString()) as? SignalingMessage.OfferTransfer
        assertNotNull(decodedOffer)
        assertTrue(decodedOffer!!.isForwarded)
        assertEquals(5L, decodedOffer.clientSeq)
    }
}
