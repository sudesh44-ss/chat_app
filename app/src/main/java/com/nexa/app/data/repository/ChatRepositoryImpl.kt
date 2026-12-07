package com.nexa.app.data.repository

import android.util.Log
import com.nexa.app.core.crypto.DoubleRatchetEngine
import com.nexa.app.core.crypto.EncryptedEnvelope
import com.nexa.app.core.group.GroupKeyHex
import com.nexa.app.core.group.GroupMembershipCryptoCoordinator
import com.nexa.app.core.proto.GroupEnvelope
import com.nexa.app.core.proto.GroupEnvelopeCodec
import com.nexa.app.core.proto.GroupEnvelopeKind
import com.nexa.app.core.network.ConnectionState
import com.nexa.app.core.network.NetworkMonitor
import com.nexa.app.core.network.WebSocketManager
import com.nexa.app.core.notification.NexaNotificationDispatcher
import com.nexa.app.core.proto.AckStatus
import com.nexa.app.core.proto.DeliveryAckPayload
import com.nexa.app.core.proto.EncryptedMessagePayload
import com.nexa.app.core.proto.NexaWirePacket
import com.nexa.app.core.proto.PacketType
import com.nexa.app.core.proto.PresencePayload
import com.nexa.app.core.proto.PresenceStatus
import com.nexa.app.core.proto.MessageDeletePayload
import com.nexa.app.core.proto.MessageEditPayload
import com.nexa.app.core.security.CryptoKeystoreManager
import com.nexa.app.core.security.SecureStorage
import com.nexa.app.data.local.dao.ChatDao
import com.nexa.app.data.local.dao.ChatDraftDao
import com.nexa.app.data.local.dao.ContactDao
import com.nexa.app.data.local.dao.FileTransferDao
import com.nexa.app.data.local.dao.getAllContactsList
import com.nexa.app.data.local.dao.MessageAttachmentDao
import com.nexa.app.data.local.dao.MessageDao
import com.nexa.app.data.local.dao.MessageReactionDao
import com.nexa.app.data.local.dao.UserDao
import com.nexa.app.data.local.entity.ChatDraftEntity
import com.nexa.app.data.local.entity.ChatEntity
import com.nexa.app.data.local.entity.ContactStatus
import com.nexa.app.data.local.entity.MessageAttachmentEntity
import com.nexa.app.data.local.entity.MessageEntity
import com.nexa.app.data.local.entity.MessageReactionEntity
import com.nexa.app.data.local.entity.toDomain
import com.nexa.app.data.local.preferences.ChatPrivacyPrefs
import com.nexa.app.data.local.preferences.OnlinePrivacyMode
import com.nexa.app.data.local.preferences.TypingPrivacyMode
import com.nexa.app.data.local.preferences.ConversationPreferences
import com.nexa.app.data.remote.sms.NexaDataSmsSender
import com.nexa.app.domain.model.ChatConversation
import com.nexa.app.domain.model.Message
import com.nexa.app.domain.model.MessageStatus
import com.nexa.app.domain.model.MessageType
import com.nexa.app.domain.model.TransportType
import com.nexa.app.domain.repository.ChatRepository
import com.nexa.app.domain.repository.DtnRepository
import kotlinx.coroutines.CoroutineScope
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.charset.StandardCharsets
import java.util.UUID
import com.nexa.app.core.transport.NexaUniversalTransportIngest
import com.nexa.app.core.transport.TransportMedium
import com.nexa.app.core.ordering.ChatOutboxQueueManager
import com.nexa.app.core.ordering.IncomingSequenceReorderBuffer
import com.nexa.app.core.ordering.OrderedIncomingItem
import com.nexa.app.data.local.entity.ReorderBufferEntity

class ChatRepositoryImpl(
    private val messageDao: MessageDao,
    private val chatDao: ChatDao,
    private val userDao: UserDao,
    private val secureStorage: SecureStorage,
    private val keystoreManager: CryptoKeystoreManager,
    private val webSocketManager: WebSocketManager,
    private val dataSmsSender: NexaDataSmsSender,
    private val networkMonitor: NetworkMonitor,
    private val dtnRepository: DtnRepository,
    private val doubleRatchetEngine: DoubleRatchetEngine,
    private val contactDao: ContactDao? = null,
    private val chatPrivacyPrefs: ChatPrivacyPrefs? = null,
    private val notificationDispatcher: NexaNotificationDispatcher? = null,
    private val chatDraftDao: ChatDraftDao? = null,
    private val messageReactionDao: MessageReactionDao? = null,
    private val messageAttachmentDao: MessageAttachmentDao? = null,
    private val conversationPreferences: ConversationPreferences? = null,
    private val outboxQueueManager: ChatOutboxQueueManager = ChatOutboxQueueManager(),
    private val incomingReorderBuffer: IncomingSequenceReorderBuffer? = null,
    private val fileTransferDao: FileTransferDao? = null,
    private val clearChatUseCase: com.nexa.app.domain.usecase.ClearChatUseCase? = null
) : ChatRepository {

    var onOutboxEnqueuedOffline: (() -> Unit)? = null
    var smsFallbackRepository: com.nexa.app.domain.repository.SmsFallbackRepository? = null
    var peerKeyRefresher: (suspend (String) -> String?)? = null

    var universalTransportIngest: NexaUniversalTransportIngest? = null

    /**
     * Group read receipts. Receivers report their high-watermark through
     * `POST /api/v1/groups/receipts` so the sender can render "Delivered to X/N · Read by Y/N"
     * without one row per message per member.
     */
    var groupApiService: com.nexa.app.data.remote.api.GroupApiService? = null

    /**
     * Automatic E2EE key resync: a peer reinstall changes their X25519 key, so every message fails
     * the Double Ratchet MAC check. Instead of "[Verification Failed]" forever we silently refresh
     * the peer's published prekey, re-initialise the bilateral session, notify the peer with a
     * KEY_RESYNC signaling packet and surface a "Safety number updated" notice.
     */
    private val keyResyncCoordinator = com.nexa.app.core.security.KeyResyncCoordinator(
        refreshPeerKey = { peerNxId -> peerKeyRefresher?.invoke(peerNxId) },
        previousKeyProvider = { peerNxId -> contactDao?.getContact(peerNxId)?.publicKeyHex },
        sendResyncSignal = { peerNxId ->
            val myNxId = secureStorage.getActiveNxId().orEmpty()
            if (myNxId.isBlank()) {
                false
            } else {
                val payload = org.json.JSONObject().apply {
                    put("reason", com.nexa.app.core.security.KeyResyncCoordinator.REASON_DECRYPT_FAILED)
                    put("timestamp", System.currentTimeMillis())
                }
                webSocketManager.sendPacket(
                    com.nexa.app.core.proto.NexaWirePacket(
                        packetId = "key_resync_${System.currentTimeMillis()}",
                        type = com.nexa.app.core.proto.PacketType.PACKET_SIGNALING,
                        senderNxId = myNxId,
                        recipientNxId = peerNxId,
                        timestamp = System.currentTimeMillis(),
                        signaling = com.nexa.app.core.proto.SignalingPayload(
                            action = com.nexa.app.core.security.KeyResyncCoordinator.ACTION_KEY_RESYNC,
                            data = payload.toString()
                        )
                    )
                )
            }
        }
    )

    /** Public entry point for the ingestion pipeline: heal a session after a MAC failure. */
    suspend fun handleDecryptionFailure(peerNxId: String) {
        if (peerNxId.isBlank()) return
        val previousKey = contactDao?.getContact(peerNxId)?.publicKeyHex
        val outcome = keyResyncCoordinator.onDecryptFailure(peerNxId, previousKey)
        Log.i(TAG, "Key resync for $peerNxId: $outcome")
    }
    var scheduledMessageManager: com.nexa.app.domain.manager.ScheduledMessageManager? = null
    var chatMemberDao: com.nexa.app.data.local.dao.ChatMemberDao? = null

    /** Module 3: supplies this device's SMS provisioning public key for E2EE provisioning packets. */
    var smsProvisioningPublicKeyProvider: (suspend () -> String?)? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _typingFlow = MutableSharedFlow<Pair<String, Boolean>>(extraBufferCapacity = 32)
    private val _typingActivityFlow = MutableSharedFlow<com.nexa.app.core.presence.PeerTypingState>(extraBufferCapacity = 64)
    private val _presenceFlow = MutableSharedFlow<Pair<String, Boolean>>(extraBufferCapacity = 32)
    private val pendingWirePackets = ConcurrentHashMap<String, NexaWirePacket>()
    private val typingExpiryJobs = ConcurrentHashMap<String, Job>()
    private val autoFallbackSmsPackets = ConcurrentHashMap.newKeySet<String>()

    // "groupId:memberNxId" -> highest sender-key epoch whose distribution was already sent.
    private val sentGroupSenderKeyEpochs = ConcurrentHashMap<String, Long>()
    @Volatile
    private var lastAutoSmsFailureAtMs: Long = 0L

    fun hasRecentAutoSmsFailure(windowMs: Long = 60_000L): Boolean {
        val elapsed = System.currentTimeMillis() - lastAutoSmsFailureAtMs
        return elapsed in 0L until windowMs
    }

    init {
        incomingReorderBuffer?.registerDefaultCommitHandler(ReorderBufferEntity.TYPE_MESSAGE) { item ->
            if (item is OrderedIncomingItem.MessageItem && universalTransportIngest == null) {
                commitOrderedIncomingMessage(item)
            }
        }
        observeIncomingPackets()
        observeConnectionState()
        observeKeyResyncRequests()
    }

    /** Peer told us their session rotated: refresh their published key so our outbound ratchet heals. */
    private fun observeKeyResyncRequests() {
        scope.launch {
            webSocketManager.incomingPackets.collect { packet ->
                if (packet.type != com.nexa.app.core.proto.PacketType.PACKET_SIGNALING) return@collect
                val action = packet.signaling?.action ?: return@collect
                if (action == com.nexa.app.core.security.KeyResyncCoordinator.ACTION_KEY_RESYNC) {
                    val outcome = keyResyncCoordinator.onRemoteResyncRequest(packet.senderNxId)
                    Log.i(TAG, "Remote KEY_RESYNC from ${packet.senderNxId}: $outcome")
                }
            }
        }
    }

    override fun getMessages(conversationId: String): Flow<List<Message>> {
        return messageDao.getMessagesFlow(conversationId)
            .map { list -> list.map { it.toDomain() } }
            .catch { e ->
                Log.e(TAG, "Error collecting messages for $conversationId", e)
                emit(emptyList())
            }
            .flowOn(Dispatchers.IO)
    }

    override suspend fun loadMessagesUntilId(
        conversationId: String,
        targetPacketId: String
    ): List<Message> = withContext(Dispatchers.IO) {
        val allLoaded = messageDao.getMessagesFlow(conversationId).firstOrNull().orEmpty()
            .map { it.toDomain() }
        if (allLoaded.any { it.packetId == targetPacketId }) {
            return@withContext allLoaded
        }
        val target = messageDao.getMessageByPacketId(targetPacketId)?.toDomain()
        if (target != null && !target.isDeleted) {
            (listOf(target) + allLoaded).distinctBy { it.packetId }
        } else {
            allLoaded
        }
    }

    override fun getConversations(): Flow<List<ChatConversation>> {
        return chatDao.getChatsFlow()
            .map { list -> list.map { it.toDomain() } }
            .catch { e ->
                Log.e(TAG, "Error collecting conversations from local vault", e)
                emit(emptyList())
            }
            .flowOn(Dispatchers.IO)
    }

    override suspend fun sendMessage(
        recipientNxId: String,
        text: String,
        transport: TransportType,
        destinationPhone: String?
    ): Result<Message> = sendMessage(recipientNxId, text, transport, destinationPhone, null)

    override suspend fun sendMessage(
        recipientNxId: String,
        text: String,
        transport: TransportType,
        destinationPhone: String?,
        replyToMessageId: String?
    ): Result<Message> = sendMessage(recipientNxId, text, transport, destinationPhone, replyToMessageId, false)

    override suspend fun sendMessage(
        recipientNxId: String,
        text: String,
        transport: TransportType,
        destinationPhone: String?,
        replyToMessageId: String?,
        isScheduledDispatch: Boolean
    ): Result<Message> = sendMessage(
        recipientNxId = recipientNxId,
        text = text,
        transport = transport,
        destinationPhone = destinationPhone,
        replyToMessageId = replyToMessageId,
        isScheduledDispatch = isScheduledDispatch,
        isForwarded = false
    )

    override suspend fun sendMessageWithQuote(
        recipientNxId: String,
        text: String,
        transport: TransportType,
        destinationPhone: String?,
        replyToMessageId: String?,
        replyQuoteSender: String?,
        replyQuoteSnippet: String?,
        isScheduledDispatch: Boolean,
        isForwarded: Boolean
    ): Result<Message> = sendMessageInternal(
        recipientNxId = recipientNxId,
        text = text,
        transport = transport,
        destinationPhone = destinationPhone,
        replyToMessageId = replyToMessageId,
        fallbackReplySender = replyQuoteSender,
        fallbackReplySnippet = replyQuoteSnippet,
        isScheduledDispatch = isScheduledDispatch,
        isForwarded = isForwarded,
        allowAutoSmsToMeshFallback = false
    )

    override suspend fun sendMessageWithPolicy(
        recipientNxId: String,
        text: String,
        transport: TransportType,
        destinationPhone: String?,
        replyToMessageId: String?,
        replyQuoteSender: String?,
        replyQuoteSnippet: String?,
        isScheduledDispatch: Boolean,
        isForwarded: Boolean,
        allowAutoSmsToMeshFallback: Boolean
    ): Result<Message> = sendMessageInternal(
        recipientNxId = recipientNxId,
        text = text,
        transport = transport,
        destinationPhone = destinationPhone,
        replyToMessageId = replyToMessageId,
        fallbackReplySender = replyQuoteSender,
        fallbackReplySnippet = replyQuoteSnippet,
        isScheduledDispatch = isScheduledDispatch,
        isForwarded = isForwarded,
        allowAutoSmsToMeshFallback = allowAutoSmsToMeshFallback
    )

    override suspend fun sendMessage(
        recipientNxId: String,
        text: String,
        transport: TransportType,
        destinationPhone: String?,
        replyToMessageId: String?,
        isScheduledDispatch: Boolean,
        isForwarded: Boolean
    ): Result<Message> = sendMessageInternal(
        recipientNxId = recipientNxId,
        text = text,
        transport = transport,
        destinationPhone = destinationPhone,
        replyToMessageId = replyToMessageId,
        fallbackReplySender = null,
        fallbackReplySnippet = null,
        isScheduledDispatch = isScheduledDispatch,
        isForwarded = isForwarded,
        allowAutoSmsToMeshFallback = false
    )

    private suspend fun sendMessageInternal(
        recipientNxId: String,
        text: String,
        transport: TransportType,
        destinationPhone: String?,
        replyToMessageId: String?,
        fallbackReplySender: String?,
        fallbackReplySnippet: String?,
        isScheduledDispatch: Boolean,
        isForwarded: Boolean,
        allowAutoSmsToMeshFallback: Boolean = false
    ): Result<Message> = withContext(Dispatchers.IO) {
        try {
            val myNxId = getMyNxId()
            val packetId = UUID.randomUUID().toString()
            // Scenario 23: clock-skew safe timestamp (server-anchored, monotonic).
            val timestamp = com.nexa.app.core.time.NexaClock.nowMs()

            // Resolve original message or transfer metadata if replying
            var replyToSender: String? = fallbackReplySender?.takeIf { it.isNotBlank() }
            var replyToSnippet: String? = fallbackReplySnippet?.takeIf { it.isNotBlank() }?.take(120)
            if (!replyToMessageId.isNullOrBlank()) {
                val originalMsg = messageDao.getMessageByPacketId(replyToMessageId)
                if (originalMsg != null) {
                    if (replyToSender.isNullOrBlank()) {
                        replyToSender = originalMsg.senderNxId
                    }
                    if (replyToSnippet.isNullOrBlank()) {
                        replyToSnippet = originalMsg.plainTextContent.take(120)
                    }
                }
            }

            // Intercept Note to Self personal E2EE vault so notes stay strictly in SQLCipher without relay uploads
            if (com.nexa.app.core.group.privacy.NoteToSelfHelper.isNoteToSelf(recipientNxId, recipientNxId, myNxId)) {
                val targetConvId = com.nexa.app.core.group.privacy.NoteToSelfHelper.conversationIdFor(myNxId)
                val allocated = outboxQueueManager.allocateSequenceOnly(targetConvId, packetId)
                val nextSeq = messageDao.getNextLocalSequence(targetConvId)
                val selfMsg = MessageEntity(
                    packetId = packetId,
                    conversationId = targetConvId,
                    senderNxId = myNxId,
                    recipientNxId = myNxId,
                    plainTextContent = text,
                    status = MessageStatus.READ.name,
                    timestamp = timestamp,
                    isOutgoing = true,
                    transportType = TransportType.INTERNET.name,
                    replyToMessageId = replyToMessageId,
                    replyToSenderNxId = replyToSender,
                    replyToSnippet = replyToSnippet,
                    localSequence = nextSeq,
                    clientSeq = allocated.clientSeq,
                    prevMessageId = allocated.prevMessageId,
                    isForwarded = isForwarded
                )
                messageDao.insertMessage(selfMsg)
                chatDraftDao?.deleteDraft(targetConvId)
                if (!isScheduledDispatch) {
                    runCatching { scheduledMessageManager?.cancelPendingSchedulesForChat(targetConvId) }
                }
                val updatedSelf = chatDao.updateLastMessage(
                    conversationId = targetConvId,
                    text = text,
                    timestamp = timestamp,
                    lastMessageId = packetId,
                    lastSenderNxId = myNxId
                )
                if (updatedSelf == 0) {
                    chatDao.upsertChat(
                        com.nexa.app.core.group.privacy.NoteToSelfHelper.buildChatEntity(myNxId, timestamp).copy(
                            lastMessageText = text,
                            lastMessageTimestamp = timestamp,
                            lastMessageId = packetId,
                            lastMessageSenderNxId = myNxId,
                            unreadCount = 0
                        )
                    )
                }
                Log.i(TAG, "Note to Self entry $packetId stored purely inside encrypted local vault")
                return@withContext Result.success(selfMsg.toDomain())
            }

            // Intercept Demo Conversations for safe local-only development testing
            if (recipientNxId.startsWith("NX-DEMO")) {
                val existingChat = chatDao.getChatByParticipant(recipientNxId)
                val targetConvId = existingChat?.conversationId ?: deriveConversationId(myNxId, recipientNxId)
                val targetName = existingChat?.participantName ?: recipientNxId
                val allocated = outboxQueueManager.allocateSequenceOnly(targetConvId, packetId)
                val nextSeq = messageDao.getNextLocalSequence(targetConvId)
                val demoMsg = MessageEntity(
                    packetId = packetId,
                    conversationId = targetConvId,
                    senderNxId = myNxId,
                    recipientNxId = recipientNxId,
                    plainTextContent = text,
                    status = MessageStatus.DELIVERED.name,
                    timestamp = timestamp,
                    isOutgoing = true,
                    transportType = transport.name,
                    replyToMessageId = replyToMessageId,
                    replyToSenderNxId = replyToSender,
                    replyToSnippet = replyToSnippet,
                    localSequence = nextSeq,
                    clientSeq = allocated.clientSeq,
                    prevMessageId = allocated.prevMessageId,
                    isForwarded = isForwarded
                )
                messageDao.insertMessage(demoMsg)
                chatDraftDao?.deleteDraft(targetConvId)
                if (!isScheduledDispatch) {
                    try {
                        scheduledMessageManager?.cancelPendingSchedulesForChat(targetConvId)
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to cancel pending schedules for demo chat $targetConvId: ${e.message}")
                    }
                }
                val updatedDemo = chatDao.updateLastMessage(
                    conversationId = targetConvId,
                    text = text,
                    timestamp = timestamp,
                    lastMessageId = packetId,
                    lastSenderNxId = myNxId
                )
                if (updatedDemo == 0) {
                    chatDao.upsertChat(
                        ChatEntity(
                            conversationId = targetConvId,
                            participantNxId = recipientNxId,
                            participantName = targetName,
                            lastMessageText = text,
                            lastMessageTimestamp = timestamp,
                            lastMessageId = packetId,
                            lastMessageSenderNxId = myNxId,
                            unreadCount = 0
                        )
                    )
                }
                Log.i(TAG, "Demo message $packetId stored locally as DELIVERED without cloud transmission")
                return@withContext Result.success(demoMsg.toDomain())
            }

            val existingGroupOrChat = chatDao.getChatById(recipientNxId) ?: chatDao.getChatByParticipant(recipientNxId)
            val isGroupChat = existingGroupOrChat?.chatType == "GROUP" ||
                recipientNxId.contains("group", ignoreCase = true) ||
                recipientNxId.startsWith("GRP-", ignoreCase = true) ||
                recipientNxId.startsWith("grp_", ignoreCase = true)
            val conversationId = existingGroupOrChat?.conversationId ?: deriveConversationId(myNxId, recipientNxId)

            // Enforce Group Send & Reply Permissions (Everyone vs Admins Only)
            if (isGroupChat && existingGroupOrChat != null) {
                val myRole = chatMemberDao?.getMember(conversationId, myNxId)?.role
                val isAdmin = myRole == com.nexa.app.core.group.GroupConfig.ROLE_ADMIN
                if (!isAdmin) {
                    if (existingGroupOrChat.sendPermission == com.nexa.app.core.group.GroupConfig.PERMISSION_ADMINS_ONLY) {
                        return@withContext Result.failure(IllegalStateException("Only admins can send messages in this group."))
                    }
                    if (!replyToMessageId.isNullOrBlank() &&
                        existingGroupOrChat.replyPermission == com.nexa.app.core.group.GroupConfig.PERMISSION_ADMINS_ONLY
                    ) {
                        return@withContext Result.failure(IllegalStateException("Only admins can reply in this group."))
                    }
                }
            }

            // Blocking Enforcement: Drop outgoing messages if recipient is blocked by user
            if (contactDao?.isUserBlocked(recipientNxId) == true) {
                Log.w(TAG, "Cannot send message: recipient $recipientNxId is blocked by user")
                return@withContext Result.failure(IllegalStateException("You blocked this contact. Unblock to send messages."))
            }

            // 1. Ensure conversation exists in local vault before queueing
            if (!isGroupChat) {
                createOrGetConversation(recipientNxId)
            }

            // 2. Strict Per-Chat FIFO Reservation + Single-Lane Outbox Dispatch
            lateinit var messageEntity: MessageEntity
            val dispatchResult: Result<Message> = outboxQueueManager.reserveAndEnqueue(
                conversationId = conversationId,
                messageId = packetId,
                onReserved = { allocated ->
                    val nextSeq = messageDao.getNextLocalSequence(conversationId)
                    messageEntity = MessageEntity(
                        packetId = packetId,
                        conversationId = conversationId,
                        senderNxId = myNxId,
                        recipientNxId = recipientNxId,
                        plainTextContent = text,
                        status = MessageStatus.PENDING.name,
                        timestamp = timestamp,
                        isOutgoing = true,
                        transportType = transport.name,
                        replyToMessageId = replyToMessageId,
                        replyToSenderNxId = replyToSender,
                        replyToSnippet = replyToSnippet,
                        localSequence = nextSeq,
                        clientSeq = allocated.clientSeq,
                        prevMessageId = allocated.prevMessageId,
                        isForwarded = isForwarded
                    )
                    messageDao.insertMessage(messageEntity)
                    chatDraftDao?.deleteDraft(conversationId)

                    // Critical Rule: Scheduled Message Must Remain the Last Message
                    // When a normal outgoing message is committed, automatically cancel all active pending schedules in this chat
                    if (!isScheduledDispatch) {
                        try {
                            scheduledMessageManager?.cancelPendingSchedulesForChat(conversationId)
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed to cancel pending schedules for chat $conversationId: ${e.message}")
                        }
                    }

                    // Update conversation snippet preserving pin/archive/mute metadata
                    val updated = chatDao.updateLastMessage(
                        conversationId = conversationId,
                        text = text,
                        timestamp = timestamp,
                        lastMessageId = packetId,
                        lastSenderNxId = myNxId
                    )
                    if (updated == 0) {
                        val contact = contactDao?.getContact(recipientNxId)
                        chatDao.upsertChat(
                            ChatEntity(
                                conversationId = conversationId,
                                participantNxId = recipientNxId,
                                participantName = resolveChatParticipantName(recipientNxId, null, null, contact),
                                lastMessageText = text,
                                lastMessageTimestamp = timestamp,
                                lastMessageId = packetId,
                                lastMessageSenderNxId = myNxId,
                                unreadCount = 0
                            )
                        )
                    }
                },
                onDispatch = { allocated ->
                    if (!isPeerAcceptedForMessaging(recipientNxId, isGroupChat)) {
                        messageDao.updateMessageStatus(packetId, MessageStatus.PENDING_ACCEPTANCE.name)
                        onOutboxEnqueuedOffline?.invoke()
                        Log.i(TAG, "Message $packetId (seq=${allocated.clientSeq}) queued as PENDING_ACCEPTANCE until $recipientNxId accepts")
                        return@reserveAndEnqueue Result.success(
                            messageEntity.toDomain().copy(status = MessageStatus.PENDING_ACCEPTANCE)
                        )
                    }
                    val payloadToEncrypt = com.nexa.app.core.util.SafeMessageParser.formatOutgoingPayload(
                        text = text,
                        replyToMessageId = replyToMessageId,
                        replyToSenderNxId = replyToSender,
                        replyToSnippet = replyToSnippet,
                        clientSeq = allocated.clientSeq,
                        prevMessageId = allocated.prevMessageId,
                        isForwarded = isForwarded
                    )

                    when (transport) {
                        TransportType.DTN_MESH -> {
                            val recipientPkHex = resolveRecipientDhPubKeyHex(recipientNxId) ?: "00".repeat(32)
                            val dtnResult = dtnRepository.createAndCacheEnvelope(
                                recipientNxId = recipientNxId,
                                recipientPublicKeyHex = recipientPkHex,
                                plainText = payloadToEncrypt,
                                packetId = packetId
                            )
                            if (dtnResult.isSuccess) {
                                messageDao.updateMessageStatus(packetId, MessageStatus.SENT.name)
                                Log.i(TAG, "Message $packetId (seq=${allocated.clientSeq}) encapsulated into DTN envelope and queued for mesh mules")
                            } else {
                                messageDao.updateMessageStatus(packetId, MessageStatus.FAILED.name)
                                return@reserveAndEnqueue Result.failure(dtnResult.exceptionOrNull() ?: Exception("DTN encapsulation failed"))
                            }
                        }

                        TransportType.DATA_SMS -> {
                            val targetPhone = destinationPhone?.trim()
                            val canTrySms = dataSmsSender.isSupported() && !targetPhone.isNullOrBlank()
                            if (!canTrySms) {
                                if (allowAutoSmsToMeshFallback) {
                                    lastAutoSmsFailureAtMs = System.currentTimeMillis()
                                    val meshResult = fallbackEntityToDtnMesh(messageEntity, payloadToEncrypt)
                                    if (meshResult != null) {
                                        return@reserveAndEnqueue Result.success(meshResult)
                                    }
                                }
                                messageDao.updateMessageStatus(packetId, MessageStatus.FAILED.name)
                                val error = if (!dataSmsSender.isSupported()) {
                                    UnsupportedOperationException(
                                        "Carrier SMS requires SEND_SMS permission. Grant permission or use NX1 SMS composer, Internet, or DTN Mesh."
                                    )
                                } else {
                                    IllegalArgumentException("Data SMS transport requires a destination phone number")
                                }
                                Log.w(TAG, "Carrier SMS transmission blocked for packet $packetId: ${error.message}")
                                return@reserveAndEnqueue Result.failure(error)
                            }

                            val safeTargetPhone = targetPhone!!
                            if (allowAutoSmsToMeshFallback) {
                                autoFallbackSmsPackets.add(packetId)
                            }

                            // Prefer NX1 compact E2EE multipart SMS when NX1 session is ready (reuse packetId so no duplicate row is inserted)
                            val nx1Outcome = smsFallbackRepository?.prepareOutbound(
                                peerNxId = recipientNxId,
                                text = text,
                                destinationPhone = safeTargetPhone,
                                requestedConversationId = conversationId,
                                existingPacketId = packetId,
                                skipMessageInsert = true
                            )
                            // Hard policy blocks (group chat, unaccepted contact, hidden phone number,
                            // invalid payload, no SIM) must NEVER fall through to the legacy raw
                            // Data-SMS path, otherwise the same policy could be bypassed.
                            if (nx1Outcome is com.nexa.app.core.sms.SmsPrepareOutcome.Blocked &&
                                nx1Outcome.eligibility.reason !in setOf(
                                    com.nexa.app.core.sms.SmsBlockReason.SESSION_MISSING,
                                    com.nexa.app.core.sms.SmsBlockReason.SESSION_EXPIRED,
                                    com.nexa.app.core.sms.SmsBlockReason.SESSION_REVOKED
                                )
                            ) {
                                autoFallbackSmsPackets.remove(packetId)
                                pendingWirePackets.remove(packetId)
                                if (allowAutoSmsToMeshFallback) {
                                    lastAutoSmsFailureAtMs = System.currentTimeMillis()
                                    val meshResult = fallbackEntityToDtnMesh(messageEntity, payloadToEncrypt)
                                    if (meshResult != null) {
                                        return@reserveAndEnqueue Result.success(meshResult)
                                    }
                                }
                                messageDao.updateMessageStatus(packetId, MessageStatus.FAILED.name)
                                val policyMessage = nx1Outcome.eligibility.userMessage
                                Log.w(TAG, "SMS policy block for packet $packetId: $policyMessage")
                                return@reserveAndEnqueue Result.failure(SecurityException(policyMessage))
                            }
                            val smsResult: Result<Int> = if (nx1Outcome is com.nexa.app.core.sms.SmsPrepareOutcome.Ready) {
                                dataSmsSender.sendEncryptedTextSms(
                                    destinationPhone = safeTargetPhone,
                                    nx1Segments = nx1Outcome.plan.parts,
                                    packetId = packetId
                                )
                            } else {
                                val rawPlainBytes = payloadToEncrypt.toByteArray(StandardCharsets.UTF_8)
                                val recipientPubKey = resolveRecipientDhPubKeyHex(recipientNxId)?.let { fromHexOrNull(it) }
                                val envelope = doubleRatchetEngine.ratchetEncrypt(recipientNxId, rawPlainBytes, recipientPubKey)
                                val wirePacket = NexaWirePacket(
                                    packetId = packetId,
                                    type = PacketType.PACKET_MESSAGE,
                                    senderNxId = myNxId,
                                    recipientNxId = recipientNxId,
                                    groupId = if (isGroupChat) conversationId else "",
                                    timestamp = timestamp,
                                    message = envelope.toProtobufPayload(clientSeq = allocated.clientSeq)
                                )
                                val encodedBytes = wirePacket.encode()
                                val numericMessageId = UUID.fromString(packetId).mostSignificantBits
                                pendingWirePackets[packetId] = wirePacket
                                dataSmsSender.sendDataSms(
                                    destinationPhone = safeTargetPhone,
                                    messageId = numericMessageId,
                                    encryptedPayload = encodedBytes,
                                    packetId = packetId
                                )
                            }

                            if (smsResult.isSuccess) {
                                pendingWirePackets.remove(packetId)
                                // Keep PENDING (🕒) until NexaSmsStatusReceiver confirms carrier SENT (✓) / DELIVERED (✓✓)
                                Log.d(TAG, "Message $packetId (seq=${allocated.clientSeq}) handed to SmsManager for $safeTargetPhone")
                            } else {
                                autoFallbackSmsPackets.remove(packetId)
                                pendingWirePackets.remove(packetId)
                                if (allowAutoSmsToMeshFallback) {
                                    lastAutoSmsFailureAtMs = System.currentTimeMillis()
                                    val meshResult = fallbackEntityToDtnMesh(messageEntity, payloadToEncrypt)
                                    if (meshResult != null) {
                                        return@reserveAndEnqueue Result.success(meshResult)
                                    }
                                }
                                messageDao.updateMessageStatus(packetId, MessageStatus.FAILED.name)
                                val error = smsResult.exceptionOrNull() ?: Exception("SMS transmission failed")
                                Log.e(TAG, "SMS transmission failed for packet $packetId", error)
                                return@reserveAndEnqueue Result.failure(error)
                            }
                        }

                        TransportType.INTERNET -> {
                            val confirmedStatus = dispatchInternetWirePayload(
                                myNxId = myNxId,
                                packetId = packetId,
                                conversationId = conversationId,
                                recipientNxId = recipientNxId,
                                isGroupChat = isGroupChat,
                                timestamp = timestamp,
                                clientSeq = allocated.clientSeq,
                                rawPlainBytes = payloadToEncrypt.toByteArray(StandardCharsets.UTF_8)
                            )
                            return@reserveAndEnqueue Result.success(
                                messageEntity.toDomain().copy(status = confirmedStatus)
                            )
                        }
                    }

                    Result.success(
                        messageEntity.toDomain().copy(
                            status = MessageStatus.PENDING
                        )
                    )
                }
            )
            dispatchResult
        } catch (e: Exception) {
            Log.e(TAG, "Error dispatching outgoing message", e)
            Result.failure(e)
        }
    }

    override suspend fun handleIncomingDataSmsPacket(packet: NexaWirePacket) = withContext(Dispatchers.IO) {
        if (contactDao?.isUserBlocked(packet.senderNxId) == true) {
            Log.d(TAG, "SMS Policy: Dropping incoming SMS packet ${packet.packetId}: sender ${packet.senderNxId} is blocked")
            return@withContext
        }
        val ingest = universalTransportIngest
        if (ingest != null) {
            ingest.ingestWirePacket(packet, TransportMedium.CELLULAR_DATA_SMS)
            return@withContext
        }
        val myNxId = getMyNxId()
        when (packet.type) {
            PacketType.PACKET_MESSAGE -> {
                val senderNxId = packet.senderNxId
                val payload = packet.message ?: return@withContext
                val conversationId = deriveConversationId(myNxId, senderNxId)

                // 1. Decrypt incoming SMS payload via Double Ratchet
                val envelope = parseEnvelopeFromPayload(payload)
                var decryptedBytes = doubleRatchetEngine.ratchetDecrypt(senderNxId, envelope)
                if (decryptedBytes == null) {
                    Log.w(TAG, "Double Ratchet SMS decryption failed for packet ${packet.packetId} from $senderNxId")
                    // Heal the session now, then retry this packet once (peer reinstall / key rotation).
                    runCatching { handleDecryptionFailure(senderNxId) }
                    decryptedBytes = runCatching { doubleRatchetEngine.ratchetDecrypt(senderNxId, envelope) }.getOrNull()
                }

                val decryptedText = if (decryptedBytes != null) {
                    String(decryptedBytes, StandardCharsets.UTF_8)
                } else {
                    "[Encrypted Data SMS - Decryption Failed]"
                }

                if (decryptedBytes != null) {
                    if (decryptedText.startsWith("{") && (decryptedText.contains("\"type\":\"PIN_MESSAGE\"") || decryptedText.contains("\"type\":\"UNPIN_MESSAGE\""))) {
                        handlePinControlPacket(decryptedText)
                        return@withContext
                    }
                    if (decryptedText.startsWith("{") && decryptedText.contains("\"type\":\"PROFILE_UPDATE\"")) {
                        handleProfileUpdateControlPacket(decryptedText)
                        return@withContext
                    }
                }

                val messageStatus = if (decryptedBytes != null) MessageStatus.DELIVERED else MessageStatus.FAILED

                val parsedMessage = if (decryptedBytes != null) {
                    com.nexa.app.core.util.SafeMessageParser.parseIncomingPayload(decryptedText)
                } else {
                    com.nexa.app.core.util.SafeMessageParser.DecryptedChatMessage(plainText = decryptedText)
                }

                // 2. Persist in local encrypted SQLCipher Room DB
                val nextSeq = messageDao.getNextLocalSequence(conversationId)
                val messageEntity = MessageEntity(
                    packetId = packet.packetId,
                    conversationId = conversationId,
                    senderNxId = senderNxId,
                    recipientNxId = myNxId,
                    plainTextContent = parsedMessage.plainText,
                    status = messageStatus.name,
                    timestamp = packet.timestamp,
                    isOutgoing = false,
                    transportType = TransportType.DATA_SMS.name,
                    replyToMessageId = parsedMessage.replyToMessageId,
                    replyToSenderNxId = parsedMessage.replyToSenderNxId,
                    replyToSnippet = parsedMessage.replyToSnippet,
                    localSequence = nextSeq
                )
                messageDao.insertMessage(messageEntity)

                // 3. Update conversation snippet & unread count preserving pin/archive/mute metadata
                val existingChat = chatDao.getChatById(conversationId)
                val unread = (existingChat?.unreadCount ?: 0) + 1
                val updatedChat = chatDao.updateLastMessage(
                    conversationId = conversationId,
                    text = parsedMessage.plainText,
                    timestamp = packet.timestamp,
                    lastMessageId = packet.packetId,
                    lastSenderNxId = senderNxId
                )
                if (updatedChat > 0) {
                    chatDao.incrementUnread(conversationId)
                } else {
                    val contact = contactDao?.getContact(senderNxId)
                    chatDao.upsertChat(
                        ChatEntity(
                            conversationId = conversationId,
                            participantNxId = senderNxId,
                            participantName = resolveChatParticipantName(senderNxId, null, existingChat?.participantName, contact),
                            lastMessageText = parsedMessage.plainText,
                            lastMessageTimestamp = packet.timestamp,
                            lastMessageId = packet.packetId,
                            lastMessageSenderNxId = senderNxId,
                            unreadCount = unread
                        )
                    )
                }

                // 4. Dispatch privacy-preserving local notification if decrypted successfully and not muted
                val isMuted = existingChat?.isMuted == true && (existingChat.mutedUntil == 0L || existingChat.mutedUntil > System.currentTimeMillis())
                if (decryptedBytes != null && !isMuted) {
                    val contact = contactDao?.getContact(senderNxId)
                    val resolvedName = contact?.effectiveDisplayName ?: existingChat?.participantName ?: senderNxId
                    val isGroup = existingChat?.chatType == "GROUP" ||
                        conversationId.contains("group", ignoreCase = true) ||
                        senderNxId.contains("GROUP", ignoreCase = true)

                    if (isGroup) {
                        val groupTitle = existingChat?.title?.ifBlank { null } ?: existingChat?.participantName ?: "Group Chat"
                        val myProfile = userDao.getLocalProfile()
                        notificationDispatcher?.postGroupMessageNotification(
                            groupId = conversationId,
                            groupName = groupTitle,
                            senderName = resolvedName,
                            decryptedText = parsedMessage.plainText,
                            messageId = packet.packetId,
                            myNxId = myProfile?.nxId,
                            myDisplayName = myProfile?.fullName,
                            silent = packet.message?.silent ?: false
                        )
                    } else {
                        notificationDispatcher?.postDirectMessageNotification(
                            conversationId = conversationId,
                            senderNxId = senderNxId,
                            senderDisplayName = resolvedName,
                            decryptedText = parsedMessage.plainText,
                            messageId = packet.packetId,
                            silent = packet.message?.silent ?: false
                        )
                    }
                }

                Log.d(TAG, "Incoming Data SMS from $senderNxId stored in local vault (status=$messageStatus)")
            }
            PacketType.PACKET_ACK -> {
                handleIncomingAck(packet)
            }
            else -> Unit
        }
    }

    /**
     * Reports this device's group read watermark. Failure is non-fatal: the local read state is
     * already applied, only the sender's aggregated "Read by Y/N" stays stale until the next attempt.
     */
    private suspend fun reportGroupReadReceipt(conversationId: String) {
        val api = groupApiService ?: return
        val chat = chatDao.getChatById(conversationId)
        val isGroup = chat?.chatType == com.nexa.app.core.group.GroupConfig.CHAT_TYPE_GROUP ||
            conversationId.startsWith("GRP-", ignoreCase = true) ||
            conversationId.contains("group", ignoreCase = true)
        if (!isGroup) return
        val latest = messageDao.getLatestMessage(conversationId) ?: return
        val seq = maxOf(latest.clientSeq, latest.localSequence)
        if (seq <= 0L) return
        val token = secureStorage.getSessionToken() ?: return
        runCatching { api.postGroupReceipt(token, conversationId, seq, read = true) }
            .onFailure { Log.w(TAG, "Group read watermark failed for $conversationId: ${it.message}") }
    }

    override suspend fun markConversationRead(conversationId: String): Unit = withContext(Dispatchers.IO) {
        val myNxId = getMyNxId()
        val unreadMessages = messageDao.getUnreadIncomingMessages(conversationId)
        val unreadTransfers = fileTransferDao?.getUnreadIncomingTransfers(conversationId).orEmpty()
        chatDao.resetUnreadCount(conversationId)
        messageDao.markMessagesAsRead(conversationId)
        fileTransferDao?.markIncomingTransfersAsRead(conversationId)

        // Read Receipts Gatekeeper: Silent drop if disabled by user settings (Zero Server Knowledge)
        if (chatPrivacyPrefs?.readReceiptsEnabled == false) {
            Log.d(TAG, "Read receipts suppressed by user privacy gatekeeper (Zero Server Knowledge)")
            return@withContext
        }

        // Group read watermark: aggregated per-member counts instead of per-recipient rows.
        reportGroupReadReceipt(conversationId)

        // Dispatch read ACK directly to each unread message author (supports both 1-to-1 and Group chats)
        val chat = chatDao.getChatById(conversationId)
        val ackTargets: List<Pair<String, String>> = if (unreadMessages.isNotEmpty()) {
            unreadMessages.mapNotNull { msg ->
                val targetPeer = msg.senderNxId.takeIf { it.isNotBlank() && it != myNxId }
                    ?: chat?.participantNxId?.takeIf { it.isNotBlank() && !it.startsWith("GRP-", ignoreCase = true) }
                if (targetPeer != null) msg.packetId to targetPeer else null
            }
        } else {
            val latest = messageDao.getLatestMessage(conversationId)
            if (latest != null && !latest.isOutgoing && unreadTransfers.isEmpty()) {
                val targetPeer = latest.senderNxId.takeIf { it.isNotBlank() && it != myNxId }
                    ?: chat?.participantNxId?.takeIf { it.isNotBlank() && !it.startsWith("GRP-", ignoreCase = true) }
                if (targetPeer != null) listOf(latest.packetId to targetPeer) else emptyList()
            } else emptyList()
        }

        for ((pid, peerNxId) in ackTargets) {
            val readAck = NexaWirePacket(
                packetId = UUID.randomUUID().toString(),
                type = PacketType.PACKET_ACK,
                senderNxId = myNxId,
                recipientNxId = peerNxId,
                timestamp = System.currentTimeMillis(),
                ack = DeliveryAckPayload(
                    originalPacketId = pid,
                    recipientNxId = myNxId,
                    timestamp = System.currentTimeMillis(),
                    status = AckStatus.ACK_DEVICE_READ
                )
            )
            webSocketManager.sendPacket(readAck)
        }

        // Also dispatch ACK_DEVICE_READ for unread incoming media/file transfers
        val transferPeerNxId = chat?.participantNxId?.takeIf { it.isNotBlank() && !it.startsWith("GRP-", ignoreCase = true) }
            ?: extractPeerNxIdFromConversation(conversationId, myNxId)
        if (!transferPeerNxId.isNullOrBlank()) {
            for (transfer in unreadTransfers) {
                val readAck = NexaWirePacket(
                    packetId = UUID.randomUUID().toString(),
                    type = PacketType.PACKET_ACK,
                    senderNxId = myNxId,
                    recipientNxId = transferPeerNxId,
                    timestamp = System.currentTimeMillis(),
                    ack = DeliveryAckPayload(
                        originalPacketId = "transfer_${transfer.transferId}",
                        recipientNxId = myNxId,
                        timestamp = System.currentTimeMillis(),
                        status = AckStatus.ACK_DEVICE_READ
                    )
                )
                webSocketManager.sendPacket(readAck)
            }
        }
    }

    private fun extractPeerNxIdFromConversation(conversationId: String, myNxId: String): String? {
        val parts = conversationId.split("_")
        if (parts.size == 2) {
            return if (parts[0] == myNxId) parts[1] else parts[0]
        }
        return null
    }

    override suspend fun markConversationUnread(conversationId: String): Unit = withContext(Dispatchers.IO) {
        chatDao.markConversationUnread(conversationId, System.currentTimeMillis())
    }

    override suspend fun retryFailedMessage(
        packetId: String,
        transport: TransportType,
        destinationPhone: String?
    ): Result<Message> = withContext(Dispatchers.IO) {
        val existing = messageDao.getMessageByPacketId(packetId)
            ?: return@withContext Result.failure(IllegalArgumentException("Message $packetId not found in local vault"))

        // Update local status back to PENDING before re-dispatching
        messageDao.updateMessageStatus(packetId, MessageStatus.PENDING.name)

        sendMessage(
            recipientNxId = existing.recipientNxId,
            text = existing.plainTextContent,
            transport = transport,
            destinationPhone = destinationPhone
        )
    }

    override suspend fun createOrGetConversation(
        participantNxId: String,
        participantName: String?
    ): ChatConversation = withContext(Dispatchers.IO) {
        if (participantNxId.isBlank()) {
            Log.w(TAG, "Refusing to create conversation with blank participant id")
            return@withContext ChatConversation(
                conversationId = "",
                participantNxId = "",
                participantName = participantName ?: "Unknown contact",
                lastMessageText = "Conversation unavailable",
                lastMessageTimestamp = System.currentTimeMillis(),
                unreadCount = 0
            )
        }

        val myNxId = getMyNxId()
        val conversationId = deriveConversationId(myNxId, participantNxId)
        val existing = chatDao.getChatById(conversationId) ?: chatDao.getChatByParticipant(participantNxId)
        val contact = contactDao?.getContact(participantNxId)
        val resolvedBestName = resolveChatParticipantName(
            peerNxId = participantNxId,
            explicitName = participantName,
            existingChatName = existing?.participantName,
            contact = contact
        )
        if (existing != null) {
            if (existing.participantName.isBlank() ||
                (existing.participantName.equals(participantNxId, ignoreCase = true) &&
                    !resolvedBestName.equals(participantNxId, ignoreCase = true))
            ) {
                chatDao.updateParticipantName(participantNxId, resolvedBestName)
                return@withContext existing.copy(participantName = resolvedBestName).toDomain()
            }
            return@withContext existing.toDomain()
        }

        val name = resolvedBestName
        val newChat = ChatEntity(
            conversationId = conversationId,
            participantNxId = participantNxId,
            participantName = name,
            lastMessageText = "Conversation started",
            lastMessageTimestamp = System.currentTimeMillis(),
            unreadCount = 0
        )
        chatDao.upsertChat(newChat)
        newChat.toDomain()
    }

    override suspend fun ensurePendingOutgoingConversation(
        participantNxId: String,
        participantName: String?,
        avatarUrl: String?,
        previewText: String
    ): ChatConversation = withContext(Dispatchers.IO) {
        if (participantNxId.isBlank()) {
            return@withContext createOrGetConversation(participantNxId, participantName)
        }
        val myNxId = getMyNxId()
        val conversationId = deriveConversationId(myNxId, participantNxId)
        val existing = chatDao.getChatById(conversationId) ?: chatDao.getChatByParticipant(participantNxId)
        val contact = contactDao?.getContact(participantNxId)
        val resolvedBestName = resolveChatParticipantName(
            peerNxId = participantNxId,
            explicitName = participantName,
            existingChatName = existing?.participantName,
            contact = contact
        )
        val now = System.currentTimeMillis()
        if (existing != null) {
            val shouldUpdateName = !resolvedBestName.equals(participantNxId, ignoreCase = true) &&
                !resolvedBestName.equals(existing.participantName, ignoreCase = false)
            val shouldUpdatePreview = existing.lastMessageText.isBlank() ||
                existing.lastMessageText == "Conversation started"
            val updated = existing.copy(
                participantName = if (shouldUpdateName) resolvedBestName else existing.participantName,
                avatarUrl = existing.avatarUrl ?: avatarUrl ?: contact?.effectiveAvatarUrl,
                lastMessageText = if (shouldUpdatePreview) previewText else existing.lastMessageText,
                lastMessageTimestamp = if (shouldUpdatePreview && existing.lastMessageTimestamp == 0L) now else existing.lastMessageTimestamp,
                updatedAt = now
            )
            if (updated != existing) {
                chatDao.upsertChat(updated)
            }
            return@withContext updated.toDomain()
        }

        val newChat = ChatEntity(
            conversationId = conversationId,
            participantNxId = participantNxId,
            participantName = resolvedBestName,
            avatarUrl = avatarUrl ?: contact?.effectiveAvatarUrl,
            lastMessageText = previewText,
            lastMessageTimestamp = now,
            unreadCount = 0,
            createdAt = now,
            updatedAt = now
        )
        chatDao.upsertChat(newChat)
        newChat.toDomain()
    }

    override fun startConnection() {
        try {
            val myNxId = secureStorage.getActiveNxId() ?: return
            val deviceId = secureStorage.getDeviceId()
            webSocketManager.connect(myNxId, deviceId)
            if (webSocketManager.connectionState.value !is ConnectionState.Connected) {
                webSocketManager.reconnectIfDisconnected(forceIfStale = false)
            }

            val showOnline = chatPrivacyPrefs?.showOnlineStatus ?: true
            val presenceMode = chatPrivacyPrefs?.onlinePresenceMode ?: OnlinePrivacyMode.EVERYONE
            val initialStatus = if (showOnline && presenceMode != OnlinePrivacyMode.NOBODY) {
                PresenceStatus.PRESENCE_ONLINE
            } else {
                PresenceStatus.PRESENCE_HIDDEN
            }
            if (webSocketManager.connectionState.value is ConnectionState.Connected) {
                sendPresenceStatus(initialStatus)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start connection", e)
        }
    }

    override fun stopConnection() {
        webSocketManager.disconnect()
    }

    override fun getConnectionState(): StateFlow<ConnectionState> {
        return webSocketManager.connectionState
    }

    override fun sendTypingIndicator(recipientNxId: String, conversationId: String, isTyping: Boolean) {
        val action = if (isTyping) com.nexa.app.core.proto.TypingAction.TYPING else com.nexa.app.core.proto.TypingAction.IDLE
        sendTypingIndicator(
            recipientNxId = recipientNxId,
            conversationId = conversationId,
            action = action,
            isGroup = conversationId.startsWith("GRP-", ignoreCase = true) || recipientNxId.startsWith("GRP-", ignoreCase = true)
        )
    }

    override fun sendTypingIndicator(
        recipientNxId: String,
        conversationId: String,
        action: com.nexa.app.core.proto.TypingAction,
        isGroup: Boolean
    ) {
        scope.launch {
            if (chatPrivacyPrefs?.typingIndicatorsEnabled == false) {
                Log.d(TAG, "Typing indicator suppressed by user privacy gatekeeper (Zero Server Knowledge)")
                return@launch
            }
            if (!isGroup) {
                if (contactDao?.isUserBlocked(recipientNxId) == true) {
                    return@launch
                }
                val contact = contactDao?.getContact(recipientNxId)
                if (contact != null &&
                    (contact.status == ContactStatus.REQUEST_SENT || contact.status == ContactStatus.REQUEST_RECEIVED)
                ) {
                    return@launch
                }
            }
            webSocketManager.sendTyping(
                recipientNxId = recipientNxId,
                conversationId = conversationId,
                isTyping = action.isActive,
                action = action,
                isGroup = isGroup
            )
        }
    }

    override fun getTypingEvents(): Flow<Pair<String, Boolean>> = _typingFlow.asSharedFlow()

    override fun getTypingActivityEvents(): Flow<com.nexa.app.core.presence.PeerTypingState> =
        _typingActivityFlow.asSharedFlow()

    override fun getPresenceEvents(): Flow<Pair<String, Boolean>> = _presenceFlow.asSharedFlow()

    fun notifyPresenceUpdate(peerNxId: String, isOnline: Boolean) {
        if (peerNxId.isNotBlank()) {
            _presenceFlow.tryEmit(Pair(peerNxId, isOnline))
        }
    }

    override fun queryPeerPresence(peerNxId: String) {
        val cleanPeer = peerNxId.trim()
        if (cleanPeer.isBlank() || cleanPeer.startsWith("NX-DEMO", ignoreCase = true) || cleanPeer.startsWith("GRP-", ignoreCase = true)) {
            return
        }
        val myNxId = secureStorage.getActiveNxId()?.takeIf { it.isNotBlank() } ?: return
        val now = System.currentTimeMillis()
        val queryPacket = NexaWirePacket(
            packetId = "pq_${UUID.randomUUID()}",
            type = PacketType.PACKET_PRESENCE_QUERY,
            senderNxId = myNxId,
            recipientNxId = cleanPeer,
            timestamp = now,
            presence = PresencePayload(
                nxId = cleanPeer,
                status = PresenceStatus.PRESENCE_OFFLINE,
                timestamp = now
            )
        )
        webSocketManager.sendPacket(queryPacket)
    }

    override fun sendPresenceStatus(status: com.nexa.app.core.proto.PresenceStatus) {
        val effectiveStatus = if (chatPrivacyPrefs?.showOnlineStatus == false ||
            chatPrivacyPrefs?.onlinePresenceMode == OnlinePrivacyMode.NOBODY) {
            PresenceStatus.PRESENCE_HIDDEN
        } else {
            status
        }
        val myNxId = getMyNxId()
        val offlineWireValue = chatPrivacyPrefs?.offlineStatusMode?.wireValue ?: 0
        val now = System.currentTimeMillis()
        val serverPacket = NexaWirePacket(
            packetId = UUID.randomUUID().toString(),
            type = PacketType.PACKET_PRESENCE,
            senderNxId = myNxId,
            recipientNxId = "SERVER",
            timestamp = now,
            presence = PresencePayload(
                nxId = myNxId,
                status = effectiveStatus,
                timestamp = now,
                offlineMode = offlineWireValue
            )
        )
        webSocketManager.sendPacket(serverPacket)

        // Dispatch personalized peer presence packets locally evaluated against Zero Server Knowledge audience rules
        val dao = contactDao ?: return
        scope.launch {
            try {
                val contacts = dao.getAllContactsList()
                    .filter {
                        it.status == ContactStatus.MUTUAL_FRIEND ||
                            it.status == ContactStatus.CONTACT_VERIFIED
                    }
                for (contact in contacts) {
                    val peerNxId = contact.nxId
                    if (peerNxId.isBlank() || peerNxId == myNxId) continue
                    val peerStatus = when {
                        status == PresenceStatus.PRESENCE_OFFLINE -> PresenceStatus.PRESENCE_OFFLINE
                        chatPrivacyPrefs == null -> effectiveStatus
                        chatPrivacyPrefs.isPeerAllowedForOnlineStatus(peerNxId, isContact = true) -> effectiveStatus
                        else -> PresenceStatus.PRESENCE_HIDDEN
                    }
                    val peerPacket = NexaWirePacket(
                        packetId = UUID.randomUUID().toString(),
                        type = PacketType.PACKET_PRESENCE,
                        senderNxId = myNxId,
                        recipientNxId = peerNxId,
                        timestamp = now,
                        presence = PresencePayload(
                            nxId = myNxId,
                            status = peerStatus,
                            timestamp = now,
                            offlineMode = offlineWireValue
                        )
                    )
                    webSocketManager.sendPacket(peerPacket)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed dispatching personalized peer presence updates: ${e.message}")
            }
        }
    }

    override fun getPinnedMessages(conversationId: String): Flow<List<Message>> {
        val now = System.currentTimeMillis()
        return messageDao.getPinnedMessagesFlow(conversationId, now)
            .map { entities -> entities.map { it.toDomain() } }
            .catch { e ->
                Log.e(TAG, "Error collecting pinned messages for $conversationId", e)
                emit(emptyList())
            }
            .flowOn(Dispatchers.IO)
    }

    override suspend fun pinMessage(
        packetId: String,
        conversationId: String,
        recipientNxId: String,
        durationMillis: Long?
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val count = messageDao.getPinnedMessagesCount(conversationId, now)
        if (count >= 4) {
            return@withContext Result.failure(
                IllegalStateException("Pin limit reached: You can pin up to 4 messages in this chat. Unpin an existing message to pin another one.")
            )
        }

        val expiresAt = if (durationMillis != null) now + durationMillis else null
        messageDao.updatePinStatus(packetId, isPinned = true, pinnedExpiresAt = expiresAt, pinnedAt = now)

        val controlPayload = org.json.JSONObject().apply {
            put("type", "PIN_MESSAGE")
            put("targetMessageId", packetId)
            put("expiresAt", expiresAt ?: -1L)
            put("pinnedAt", now)
            put("pinnedBy", getMyNxId())
        }.toString()

        sendControlPacket(recipientNxId, controlPayload)
        Result.success(Unit)
    }

    override suspend fun unpinMessage(
        packetId: String,
        conversationId: String,
        recipientNxId: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        messageDao.unpinMessage(packetId)

        val controlPayload = org.json.JSONObject().apply {
            put("type", "UNPIN_MESSAGE")
            put("targetMessageId", packetId)
            put("unpinnedBy", getMyNxId())
        }.toString()

        sendControlPacket(recipientNxId, controlPayload)
        Result.success(Unit)
    }

    override suspend fun clearExpiredPins(conversationId: String): Unit = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        messageDao.clearExpiredPins(conversationId, now)
        Unit
    }

    override suspend fun sendSmsKeyProvisioning(recipientNxId: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val publicKeyHex = smsProvisioningPublicKeyProvider?.invoke()
                ?: return@withContext Result.failure(IllegalStateException("SMS provisioning key unavailable"))
            val myNxId = getMyNxId()
            val payload = org.json.JSONObject().apply {
                put("type", com.nexa.app.core.sms.SmsProvisioningProtocol.CONTROL_TYPE)
                put("v", com.nexa.app.core.sms.SmsProvisioningProtocol.VERSION)
                put("pub", publicKeyHex)
                put("peer", recipientNxId)
                put("issuedAt", System.currentTimeMillis())
                put("from", myNxId)
            }.toString()
            sendControlPacket(recipientNxId, payload)
            Log.d(TAG, "Dispatched SMS provisioning control packet to $recipientNxId (public key only)")
            Result.success(Unit)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to dispatch SMS provisioning packet: ${e.javaClass.simpleName}")
            Result.failure(e)
        }
    }

    private suspend fun sendControlPacket(recipientNxId: String, payloadJson: String) {
        try {
            val myNxId = getMyNxId()
            val packetId = UUID.randomUUID().toString()
            // Scenario 23: clock-skew safe timestamp (server-anchored, monotonic).
            val timestamp = com.nexa.app.core.time.NexaClock.nowMs()
            val rawPlainBytes = payloadJson.toByteArray(StandardCharsets.UTF_8)
            val recipientContact = contactDao?.getContact(recipientNxId)
            val recipientPubKey = recipientContact?.publicKeyHex?.let { fromHexOrNull(it) }

            val envelope = doubleRatchetEngine.ratchetEncrypt(recipientNxId, rawPlainBytes, recipientPubKey)
            val wirePacket = NexaWirePacket(
                packetId = packetId,
                type = PacketType.PACKET_MESSAGE,
                senderNxId = myNxId,
                recipientNxId = recipientNxId,
                timestamp = timestamp,
                message = EncryptedMessagePayload(
                    conversationSeq = timestamp,
                    ciphertext = envelope.ciphertext,
                    nonce = envelope.ephemeralPublicKey,
                    authTag = envelope.authTag
                )
            )
            webSocketManager.sendPacket(wirePacket)
            Log.d(TAG, "Dispatched pin control packet ($packetId) to $recipientNxId")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to dispatch control packet: ${e.message}")
        }
    }

    private suspend fun handlePinControlPacket(jsonString: String) {
        try {
            val json = org.json.JSONObject(jsonString)
            when (json.optString("type")) {
                "PIN_MESSAGE" -> {
                    val targetMessageId = json.getString("targetMessageId")
                    val expiresAtRaw = json.optLong("expiresAt", -1L)
                    val expiresAt = if (expiresAtRaw > 0L) expiresAtRaw else null
                    val pinnedAt = json.optLong("pinnedAt", System.currentTimeMillis())
                    messageDao.updatePinStatus(targetMessageId, isPinned = true, pinnedExpiresAt = expiresAt, pinnedAt = pinnedAt)
                    Log.d(TAG, "Processed remote PIN_MESSAGE for message $targetMessageId (ExpiresAt: $expiresAt)")
                }
                "UNPIN_MESSAGE" -> {
                    val targetMessageId = json.getString("targetMessageId")
                    messageDao.unpinMessage(targetMessageId)
                    Log.d(TAG, "Processed remote UNPIN_MESSAGE for message $targetMessageId")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse PIN control packet: ${e.message}")
        }
    }

    private suspend fun handleProfileUpdateControlPacket(jsonString: String) {
        try {
            val json = org.json.JSONObject(jsonString)
            val nxId = json.getString("nxId")
            val newAvatarUrl = if (json.has("newAvatarUrl") && !json.isNull("newAvatarUrl")) {
                json.getString("newAvatarUrl").takeIf { it.isNotBlank() }
            } else null

            contactDao?.updateAvatarUrl(nxId, newAvatarUrl)
            Log.d(TAG, "Processed remote PROFILE_UPDATE for $nxId: $newAvatarUrl")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse remote PROFILE_UPDATE control packet: ${e.message}")
        }
    }

    private fun observeIncomingPackets() {
        scope.launch {
            webSocketManager.incomingPackets.collect { packet ->
                try {
                    if (contactDao?.isUserBlocked(packet.senderNxId) == true) {
                        Log.d(TAG, "Wire Policy: Dropping incoming packet ${packet.packetId}: sender ${packet.senderNxId} is blocked by user")
                        return@collect
                    }
                    val ingest = universalTransportIngest
                    if (ingest != null) {
                        val handled = ingest.ingestWirePacket(packet, TransportMedium.INTERNET_WS)
                        if (handled) {
                            when (packet.type) {
                                PacketType.PACKET_TYPING -> {
                                    packet.typing?.let { t ->
                                        val isGrp = packet.groupId.isNotBlank() || t.isGroup ||
                                            t.conversationId.startsWith("GRP-", ignoreCase = true)
                                        val resolvedConvId = t.conversationId.ifBlank { packet.groupId }
                                        val senderId = packet.senderNxId.ifBlank { if (isGrp) "ANON_ADMIN" else "" }
                                        if (chatPrivacyPrefs?.typingIndicatorsEnabled == false) {
                                            com.nexa.app.core.presence.DefaultPresenceRepository.getInstance()
                                                .updateConversationTypingState(resolvedConvId, senderId, "", com.nexa.app.core.proto.TypingAction.IDLE, isGrp)
                                            return@let
                                        }
                                        if (!isGrp) {
                                            val contact = contactDao?.getContact(senderId)
                                            if (contact != null &&
                                                (contact.status == ContactStatus.REQUEST_SENT || contact.status == ContactStatus.REQUEST_RECEIVED)
                                            ) {
                                                return@let
                                            }
                                        }
                                        val action = t.resolvedAction
                                        val eventState = com.nexa.app.core.presence.PeerTypingState(
                                            conversationId = resolvedConvId,
                                            senderNxId = senderId,
                                            senderDisplayName = t.senderDisplayName,
                                            action = action,
                                            isGroup = isGrp
                                        )
                                        scheduleTypingAutoExpiry(senderId, resolvedConvId, action, isGrp)
                                        _typingActivityFlow.tryEmit(eventState)
                                        _typingFlow.tryEmit(Pair(resolvedConvId, action.isActive))
                                    }
                                }
                                PacketType.PACKET_PRESENCE -> {
                                    packet.presence?.let { pr ->
                                        val isOnline = pr.status == PresenceStatus.PRESENCE_ONLINE
                                        if (!isOnline && pr.status != PresenceStatus.PRESENCE_HIDDEN) {
                                            typingExpiryJobs.remove(packet.senderNxId)?.cancel()
                                        }
                                        _presenceFlow.tryEmit(Pair(packet.senderNxId, isOnline))
                                    }
                                }
                                else -> Unit
                            }
                        }
                    } else {
                        when (packet.type) {
                            PacketType.PACKET_MESSAGE -> handleIncomingMessage(packet)
                            PacketType.PACKET_ACK -> handleIncomingAck(packet)
                            PacketType.PACKET_MESSAGE_EDIT -> handleIncomingMessageEdit(packet)
                            PacketType.PACKET_MESSAGE_DELETE -> handleIncomingMessageDelete(packet)
                            PacketType.PACKET_TYPING -> {
                                packet.typing?.let { t ->
                                    val isGrp = packet.groupId.isNotBlank() || t.isGroup ||
                                        t.conversationId.startsWith("GRP-", ignoreCase = true)
                                    val resolvedConvId = t.conversationId.ifBlank { packet.groupId }
                                    val senderId = packet.senderNxId.ifBlank { if (isGrp) "ANON_ADMIN" else "" }
                                    if (chatPrivacyPrefs?.typingIndicatorsEnabled == false) {
                                        com.nexa.app.core.presence.DefaultPresenceRepository.getInstance()
                                            .updateConversationTypingState(resolvedConvId, senderId, "", com.nexa.app.core.proto.TypingAction.IDLE, isGrp)
                                        return@let
                                    }
                                    val action = t.resolvedAction
                                    val eventState = com.nexa.app.core.presence.PeerTypingState(
                                        conversationId = resolvedConvId,
                                        senderNxId = senderId,
                                        senderDisplayName = t.senderDisplayName,
                                        action = action,
                                        isGroup = isGrp
                                    )
                                    com.nexa.app.core.presence.DefaultPresenceRepository.getInstance()
                                        .updateConversationTypingState(resolvedConvId, senderId, t.senderDisplayName, action, isGrp)
                                    scheduleTypingAutoExpiry(senderId, resolvedConvId, action, isGrp)
                                    _typingActivityFlow.tryEmit(eventState)
                                    _typingFlow.tryEmit(Pair(resolvedConvId, action.isActive))
                                }
                            }
                            PacketType.PACKET_PRESENCE -> {
                                packet.presence?.let { pr ->
                                    val targetPeer = pr.nxId.takeIf { it.isNotBlank() } ?: packet.senderNxId
                                    val isOnline = pr.status == PresenceStatus.PRESENCE_ONLINE
                                    val isHidden = pr.status == PresenceStatus.PRESENCE_HIDDEN
                                    val offlineMode = com.nexa.app.core.presence.OfflineStatusMode.fromWireValue(pr.offlineMode)
                                    val repo = com.nexa.app.core.presence.DefaultPresenceRepository.getInstance()
                                    when {
                                        isHidden -> {
                                            repo.updatePeerPresence(
                                                peerNxId = targetPeer,
                                                isOnline = false,
                                                offlineMode = offlineMode,
                                                showOnlineStatus = false,
                                                timestamp = pr.timestamp
                                            )
                                        }
                                        isOnline -> {
                                            repo.updatePeerPresence(
                                                peerNxId = targetPeer,
                                                isOnline = true,
                                                offlineMode = offlineMode,
                                                showOnlineStatus = true,
                                                timestamp = pr.timestamp
                                            )
                                        }
                                        else -> {
                                            repo.updatePeerPresence(
                                                peerNxId = targetPeer,
                                                isOnline = false,
                                                offlineMode = offlineMode,
                                                timestamp = pr.timestamp
                                            )
                                            repo.updatePeerTyping(targetPeer, false)
                                            typingExpiryJobs.remove(targetPeer)?.cancel()
                                        }
                                    }
                                    _presenceFlow.tryEmit(Pair(targetPeer, isOnline))
                                }
                            }
                            PacketType.PACKET_PING -> { /* Heartbeat handled at network level */ }
                            else -> Unit
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error processing incoming wire packet: ${packet.packetId}", e)
                }
            }
        }
    }

    private suspend fun handleIncomingMessage(packet: NexaWirePacket) = withContext(Dispatchers.IO) {
        val myNxId = getMyNxId()
        val senderNxId = packet.senderNxId
        val payload = packet.message ?: return@withContext
        val conversationId = deriveConversationId(myNxId, senderNxId)

        // 1. Decrypt payload via Double Ratchet Engine
        val envelope = parseEnvelopeFromPayload(payload)
        var decryptedBytes = doubleRatchetEngine.ratchetDecrypt(senderNxId, envelope)
        if (decryptedBytes == null) {
            Log.w(TAG, "Double Ratchet decryption failed for packet ${packet.packetId} from $senderNxId")
            // Heal the session now, then retry this packet once (peer reinstall / key rotation).
            runCatching { handleDecryptionFailure(senderNxId) }
            decryptedBytes = runCatching { doubleRatchetEngine.ratchetDecrypt(senderNxId, envelope) }.getOrNull()
        }

        val decryptedText = if (decryptedBytes != null) {
            String(decryptedBytes, StandardCharsets.UTF_8)
        } else {
            "[Encrypted Message - Verification Failed]"
        }

        if (decryptedBytes != null) {
            if (decryptedText.startsWith("{") && (decryptedText.contains("\"type\":\"PIN_MESSAGE\"") || decryptedText.contains("\"type\":\"UNPIN_MESSAGE\""))) {
                handlePinControlPacket(decryptedText)
                return@withContext
            }
            if (decryptedText.startsWith("{") && decryptedText.contains("\"type\":\"PROFILE_UPDATE\"")) {
                handleProfileUpdateControlPacket(decryptedText)
                return@withContext
            }
        }

        val messageStatus = if (decryptedBytes != null) MessageStatus.DELIVERED else MessageStatus.FAILED

        val parsedMessage = if (decryptedBytes != null) {
            com.nexa.app.core.util.SafeMessageParser.parseIncomingPayload(decryptedText)
        } else {
            com.nexa.app.core.util.SafeMessageParser.DecryptedChatMessage(plainText = decryptedText)
        }

        val effectiveConversationId = if (packet.groupId.isNotBlank()) packet.groupId else conversationId
        val displaySummaryText = when (parsedMessage.messageType) {
            MessageType.VOICE -> "🎤 Voice note"
            MessageType.AUDIO -> "🎵 Audio"
            else -> parsedMessage.plainText
        }

        val orderedItem = OrderedIncomingItem.MessageItem(
            conversationId = effectiveConversationId,
            senderNxId = senderNxId,
            packetId = packet.packetId,
            recipientNxId = myNxId,
            plainTextContent = parsedMessage.plainText,
            status = messageStatus.name,
            timestamp = packet.timestamp,
            transportType = TransportType.INTERNET.name,
            replyToMessageId = parsedMessage.replyToMessageId,
            replyToSenderNxId = parsedMessage.replyToSenderNxId,
            replyToSnippet = parsedMessage.replyToSnippet,
            messageType = parsedMessage.messageType.name,
            clientSeq = parsedMessage.clientSeq,
            prevMessageId = parsedMessage.prevMessageId,
            displaySummaryText = displaySummaryText,
            shouldNotifyAndAck = (decryptedBytes != null),
            transportMediumName = TransportMedium.INTERNET_WS.name,
            isForwarded = parsedMessage.isForwarded
        )

        val reorderBuffer = incomingReorderBuffer
        if (reorderBuffer != null && orderedItem.clientSeq > 0L) {
            reorderBuffer.submit(orderedItem) { readyItem ->
                if (readyItem is OrderedIncomingItem.MessageItem) {
                    commitOrderedIncomingMessage(readyItem)
                }
            }
        } else {
            commitOrderedIncomingMessage(orderedItem)
        }
    }

    private suspend fun commitOrderedIncomingMessage(item: OrderedIncomingItem.MessageItem) {
        // 2. Persist in local encrypted Room DB
        val nextSeq = messageDao.getNextLocalSequence(item.conversationId)
        val messageEntity = MessageEntity(
            packetId = item.packetId,
            conversationId = item.conversationId,
            senderNxId = item.senderNxId,
            recipientNxId = item.recipientNxId,
            plainTextContent = item.plainTextContent,
            status = item.status,
            timestamp = item.timestamp,
            isOutgoing = false,
            transportType = item.transportType,
            replyToMessageId = item.replyToMessageId,
            replyToSenderNxId = item.replyToSenderNxId,
            replyToSnippet = item.replyToSnippet,
            messageType = item.messageType,
            localSequence = nextSeq,
            clientSeq = item.clientSeq,
            prevMessageId = item.prevMessageId,
            isForwarded = item.isForwarded
        )
        messageDao.insertMessage(messageEntity)

        // 3. Update conversation list & unread count preserving pin/archive/mute metadata
        val existingChat = chatDao.getChatById(item.conversationId)
        val unread = (existingChat?.unreadCount ?: 0) + 1
        val updatedChat = chatDao.updateLastMessage(
            conversationId = item.conversationId,
            text = item.displaySummaryText,
            timestamp = item.timestamp,
            lastMessageId = item.packetId,
            lastSenderNxId = item.senderNxId
        )
        if (updatedChat > 0) {
            chatDao.incrementUnread(item.conversationId)
        } else {
            val contact = contactDao?.getContact(item.senderNxId)
            chatDao.upsertChat(
                ChatEntity(
                    conversationId = item.conversationId,
                    participantNxId = item.senderNxId,
                    participantName = resolveChatParticipantName(item.senderNxId, null, existingChat?.participantName, contact),
                    lastMessageText = item.displaySummaryText,
                    lastMessageTimestamp = item.timestamp,
                    lastMessageId = item.packetId,
                    lastMessageSenderNxId = item.senderNxId,
                    unreadCount = unread
                )
            )
        }

        // 4. Dispatch privacy-preserving local notification if decrypted successfully and not muted
        val isMuted = existingChat?.isMuted == true && (existingChat.mutedUntil == 0L || existingChat.mutedUntil > System.currentTimeMillis())
        if (item.shouldNotifyAndAck && !isMuted) {
            val contact = contactDao?.getContact(item.senderNxId)
            val resolvedName = contact?.effectiveDisplayName ?: existingChat?.participantName ?: item.senderNxId
            val isGroup = existingChat?.chatType == "GROUP" ||
                item.conversationId.contains("group", ignoreCase = true) ||
                item.senderNxId.contains("GROUP", ignoreCase = true)

            if (isGroup) {
                val groupTitle = existingChat?.title?.ifBlank { null } ?: existingChat?.participantName ?: "Group Chat"
                val myProfile = userDao.getLocalProfile()
                notificationDispatcher?.postGroupMessageNotification(
                    groupId = item.conversationId,
                    groupName = groupTitle,
                    senderName = resolvedName,
                    decryptedText = item.plainTextContent,
                    messageId = item.packetId,
                    myNxId = myProfile?.nxId,
                    myDisplayName = myProfile?.fullName
                )
            } else {
                notificationDispatcher?.postDirectMessageNotification(
                    conversationId = item.conversationId,
                    senderNxId = item.senderNxId,
                    senderDisplayName = resolvedName,
                    decryptedText = item.plainTextContent,
                    messageId = item.packetId
                )
            }
        }

        // 5. Send ACK_DEVICE_DELIVERED back to sender (zero-disk relay) if decryption succeeded
        if (item.shouldNotifyAndAck) {
            val myNxId = getMyNxId()
            val deliveryAck = NexaWirePacket(
                packetId = UUID.randomUUID().toString(),
                type = PacketType.PACKET_ACK,
                senderNxId = myNxId,
                recipientNxId = item.senderNxId,
                timestamp = System.currentTimeMillis(),
                ack = DeliveryAckPayload(
                    originalPacketId = item.packetId,
                    status = AckStatus.ACK_DEVICE_DELIVERED
                )
            )
            webSocketManager.sendPacket(deliveryAck)
        }
    }

    private suspend fun handleIncomingAck(packet: NexaWirePacket) = withContext(Dispatchers.IO) {
        val ackPayload = packet.ack ?: return@withContext
        val targetPacketId = ackPayload.originalPacketId
        if (targetPacketId.isEmpty()) return@withContext

        val newStatus = when (ackPayload.status) {
            AckStatus.ACK_SERVER_RECEIVED -> MessageStatus.SENT
            AckStatus.ACK_DEVICE_DELIVERED -> MessageStatus.DELIVERED
            AckStatus.ACK_DEVICE_READ -> MessageStatus.READ
            AckStatus.ACK_UNKNOWN -> return@withContext
        }

        // Monotonic state machine transition: PENDING -> SENT -> DELIVERED -> READ (never downgrades)
        val targetRank = MessageStatus.monotonicRank(newStatus)
        if (targetPacketId.startsWith("transfer_")) {
            val transferId = targetPacketId.removePrefix("transfer_").toLongOrNull()
            if (transferId != null) {
                fileTransferDao?.updateTransferStatusMonotonic(transferId, newStatus.name, targetRank)
            }
        } else {
            messageDao.updateMessageStatusMonotonic(targetPacketId, newStatus.name, targetRank)
        }
        if (newStatus != MessageStatus.PENDING) {
            outboxQueueManager.notifyServerAck(targetPacketId)
        }
        Log.d(TAG, "Updated message $targetPacketId status monotonically to $newStatus via incoming ACK")
    }

    private suspend fun handleIncomingMessageEdit(packet: NexaWirePacket) = withContext(Dispatchers.IO) {
        val editPayload = packet.messageEdit ?: return@withContext
        val targetPacketId = editPayload.targetPacketId
        if (targetPacketId.isBlank()) return@withContext

        val existing = messageDao.getMessageByPacketId(targetPacketId) ?: return@withContext
        val editedAt = if (editPayload.editedAt != 0L) editPayload.editedAt else System.currentTimeMillis()
        if (editedAt - existing.timestamp > 16 * 60 * 1000L) {
            Log.w(TAG, "Incoming edit for packet $targetPacketId rejected: exceeded 15-minute window")
            return@withContext
        }
        val senderNxId = packet.senderNxId

        val envelope = parseEnvelopeFromPayload(
            EncryptedMessagePayload(
                ciphertext = editPayload.newCiphertext,
                nonce = editPayload.nonce,
                authTag = editPayload.authTag,
                aeadNonce = editPayload.aeadNonce,
                header = editPayload.header
            )
        )
        val decryptedBytes = doubleRatchetEngine.ratchetDecrypt(senderNxId, envelope)
        val newText = if (decryptedBytes != null) {
            String(decryptedBytes, StandardCharsets.UTF_8)
        } else {
            "[Edited message - Decryption failed]"
        }
        messageDao.updateMessageContent(targetPacketId, newText, editedAt)
        chatDao.updateLastMessage(existing.conversationId, newText, existing.timestamp, existing.packetId, existing.senderNxId)
        Log.d(TAG, "Processed incoming edit for packet $targetPacketId from $senderNxId")
    }

    private suspend fun handleIncomingMessageDelete(packet: NexaWirePacket) = withContext(Dispatchers.IO) {
        val deletePayload = packet.messageDelete ?: return@withContext
        val targetPacketId = deletePayload.targetPacketId
        if (targetPacketId.isBlank()) return@withContext

        val existing = messageDao.getMessageByPacketId(targetPacketId) ?: return@withContext
        val attachments = messageAttachmentDao?.getAttachmentsList(targetPacketId).orEmpty()
        val decision = com.nexa.app.core.security.MessageRevokePolicy.onIncomingRevoke(attachments.isNotEmpty())
        messageDao.tombstoneMessage(targetPacketId, decision.tombstoneText)
        if (decision.wipeReceiverVault) {
            wipeMessageAttachmentMedia(targetPacketId)
        }
        chatDao.updateLastMessage(existing.conversationId, decision.tombstoneText, existing.timestamp, existing.packetId, existing.senderNxId)
        Log.d(TAG, "Processed incoming delete-for-everyone for packet $targetPacketId from ${packet.senderNxId} (vault wiped=${decision.wipeReceiverVault})")
    }

    /**
     * Revoke-side media wipe: shreds the local vault copy/thumbnail and removes the attachment row so
     * the tombstone cannot be tapped into a cached file. Paths that are not local files are ignored.
     */
    private suspend fun wipeMessageAttachmentMedia(messageId: String) {
        val attachments = messageAttachmentDao?.getAttachmentsList(messageId).orEmpty()
        for (attachment in attachments) {
            val paths = listOfNotNull(attachment.localPathReference, attachment.thumbnailReference)
            for (path in paths) {
                if (path.isBlank() || path.startsWith("content://")) continue
                runCatching {
                    val file = java.io.File(path.removePrefix("file://"))
                    if (file.exists() && file.isFile) {
                        com.nexa.app.core.util.FileShredder.shred(file)
                    }
                }.onFailure { Log.w(TAG, "Unable to wipe revoked media at $path: ${it.message}") }
            }
        }
        messageAttachmentDao?.deleteAttachmentsForMessage(messageId)
    }

    override suspend fun editMessage(packetId: String, newContent: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val existing = messageDao.getMessageByPacketId(packetId)
                ?: return@withContext Result.failure(IllegalArgumentException("Message $packetId not found"))

            if (!existing.isOutgoing) {
                return@withContext Result.failure(IllegalStateException("Cannot edit incoming message from peer"))
            }

            val now = System.currentTimeMillis()
            if (now - existing.timestamp > 15 * 60 * 1000L) {
                return@withContext Result.failure(IllegalStateException("Message editing window has expired (15 minutes limit)"))
            }

            val trimmed = newContent.trim()
            if (trimmed.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("Message content cannot be empty"))
            }
            if (trimmed == existing.plainTextContent.trim()) {
                return@withContext Result.success(Unit)
            }

            messageDao.updateMessageContent(packetId, trimmed, now)
            chatDao.updateLastMessage(existing.conversationId, trimmed, existing.timestamp, packetId, existing.senderNxId)

            val rawPlainBytes = trimmed.toByteArray(StandardCharsets.UTF_8)
            val recipientContact = contactDao?.getContact(existing.recipientNxId)
            val recipientPubKey = recipientContact?.publicKeyHex?.let { fromHexOrNull(it) }

            val envelope = doubleRatchetEngine.ratchetEncrypt(existing.recipientNxId, rawPlainBytes, recipientPubKey)
            val isGroup = existing.conversationId.contains("group", ignoreCase = true) || existing.recipientNxId.startsWith("GRP-")
            val editPacket = NexaWirePacket(
                packetId = UUID.randomUUID().toString(),
                type = PacketType.PACKET_MESSAGE_EDIT,
                senderNxId = getMyNxId(),
                recipientNxId = existing.recipientNxId,
                groupId = if (isGroup) existing.recipientNxId else "",
                timestamp = now,
                messageEdit = MessageEditPayload(
                    targetPacketId = packetId,
                    newCiphertext = envelope.ciphertext,
                    authTag = envelope.authTag,
                    nonce = envelope.ephemeralPublicKey,
                    aeadNonce = envelope.aeadNonce,
                    editedAt = now
                )
            )
            webSocketManager.sendPacket(editPacket)
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to edit message $packetId", e)
            Result.failure(e)
        }
    }

    override suspend fun deleteMessageForEveryone(packetId: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val existing = messageDao.getMessageByPacketId(packetId)
                ?: return@withContext Result.failure(IllegalArgumentException("Message $packetId not found"))

            if (!existing.isOutgoing) {
                return@withContext Result.failure(IllegalStateException("Cannot delete incoming message for everyone"))
            }

            val now = System.currentTimeMillis()
            val attachments = messageAttachmentDao?.getAttachmentsList(packetId).orEmpty()
            val hasAttachment = attachments.isNotEmpty()
            val receiverAcknowledged = existing.status == MessageStatus.READ.name ||
                existing.status == MessageStatus.DELIVERED.name
            val decision = com.nexa.app.core.security.MessageRevokePolicy.decide(
                uploadCompleted = hasAttachment,
                receiverAcknowledged = receiverAcknowledged,
                hasAttachment = hasAttachment
            )
            messageDao.tombstoneMessage(packetId, decision.tombstoneText)
            if (decision.wipeReceiverVault) {
                wipeMessageAttachmentMedia(packetId)
            }
            chatDao.updateLastMessage(existing.conversationId, decision.tombstoneText, existing.timestamp, packetId, existing.senderNxId)

            if (!decision.notifyReceiver) {
                return@withContext Result.success(Unit)
            }

            val deletePacket = NexaWirePacket(
                packetId = UUID.randomUUID().toString(),
                type = PacketType.PACKET_MESSAGE_DELETE,
                senderNxId = getMyNxId(),
                recipientNxId = existing.recipientNxId,
                timestamp = now,
                messageDelete = MessageDeletePayload(
                    targetPacketId = packetId,
                    deleteType = "FOR_EVERYONE",
                    deletedAt = now
                )
            )
            webSocketManager.sendPacket(deletePacket)
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to delete message for everyone $packetId", e)
            Result.failure(e)
        }
    }

    private fun scheduleTypingAutoExpiry(
        senderNxId: String,
        conversationId: String,
        action: com.nexa.app.core.proto.TypingAction,
        isGroup: Boolean
    ) {
        val jobKey = "$conversationId:$senderNxId"
        typingExpiryJobs.remove(jobKey)?.cancel()
        if (!action.isActive || senderNxId.isBlank() || conversationId.isBlank()) return
        typingExpiryJobs[jobKey] = scope.launch {
            delay(4500)
            com.nexa.app.core.presence.DefaultPresenceRepository.getInstance().updateConversationTypingState(
                conversationId = conversationId,
                senderNxId = senderNxId,
                senderDisplayName = "",
                action = com.nexa.app.core.proto.TypingAction.IDLE,
                isGroup = isGroup
            )
            _typingActivityFlow.tryEmit(
                com.nexa.app.core.presence.PeerTypingState(
                    conversationId = conversationId,
                    senderNxId = senderNxId,
                    action = com.nexa.app.core.proto.TypingAction.IDLE,
                    isGroup = isGroup
                )
            )
            _typingFlow.tryEmit(Pair(conversationId, false))
        }
    }

    private fun observeConnectionState() {
        scope.launch {
            webSocketManager.connectionState
                .filter { it is ConnectionState.Connected }
                .distinctUntilChanged()
                .collect {
                    drainOutboxQueue()
                    val showOnline = chatPrivacyPrefs?.showOnlineStatus ?: true
                    val presenceMode = chatPrivacyPrefs?.onlinePresenceMode ?: OnlinePrivacyMode.EVERYONE
                    val initialStatus = if (showOnline && presenceMode != OnlinePrivacyMode.NOBODY) {
                        PresenceStatus.PRESENCE_ONLINE
                    } else {
                        PresenceStatus.PRESENCE_HIDDEN
                    }
                    sendPresenceStatus(initialStatus)
                }
        }
    }

    override suspend fun drainOutboxQueue(): Int = withContext(Dispatchers.IO) {
        if (webSocketManager.connectionState.value !is ConnectionState.Connected) {
            return@withContext 0
        }
        val pendingMessages = messageDao.getPendingOutgoingMessages()
        if (pendingMessages.isEmpty()) return@withContext 0

        Log.d(TAG, "Draining ${pendingMessages.size} pending messages from Outbox...")
        val myNxId = getMyNxId()
        var flushedCount = 0
        for (msg in pendingMessages) {
            if (webSocketManager.connectionState.value !is ConnectionState.Connected) {
                break
            }
            // Only drain internet messages (or any PENDING_ACCEPTANCE messages once peer accepts), strictly serialized per conversation FIFO lane
            val existingChat = chatDao.getChatById(msg.conversationId)
            val isGroupMsg = msg.conversationId.startsWith("GRP-", ignoreCase = true) ||
                existingChat?.chatType == "GROUP"
            if (!isGroupMsg && !isPeerAcceptedForMessaging(msg.recipientNxId, false)) {
                if (msg.status != MessageStatus.PENDING_ACCEPTANCE.name) {
                    messageDao.updateMessageStatus(msg.packetId, MessageStatus.PENDING_ACCEPTANCE.name)
                }
                continue
            }
            // Strict manual transport lock: never hijack a DTN_MESH or DATA_SMS message onto INTERNET on reconnect.
            if (msg.transportType == TransportType.DTN_MESH.name && msg.status == MessageStatus.PENDING_ACCEPTANCE.name) {
                val payloadStr = com.nexa.app.core.util.SafeMessageParser.formatOutgoingPayload(
                    text = msg.plainTextContent,
                    replyToMessageId = msg.replyToMessageId,
                    replyToSenderNxId = msg.replyToSenderNxId,
                    replyToSnippet = msg.replyToSnippet,
                    clientSeq = msg.clientSeq,
                    prevMessageId = msg.prevMessageId,
                    isForwarded = msg.isForwarded
                )
                if (fallbackEntityToDtnMesh(msg, payloadStr) != null) {
                    flushedCount++
                }
                continue
            }
            if (msg.transportType == TransportType.INTERNET.name) {
                val dispatched = outboxQueueManager.enqueueOnly(msg.conversationId, msg.clientSeq) {
                    val resolvedGroupId = if (isGroupMsg) msg.conversationId else ""

                    // Reuse existing ratcheted wire packet if present to PREVENT burning ratchet keys
                    val packet = pendingWirePackets[msg.packetId] ?: run {
                        val payloadStr = if (msg.messageType == MessageType.TEXT.name) {
                            com.nexa.app.core.util.SafeMessageParser.formatOutgoingPayload(
                                text = msg.plainTextContent,
                                replyToMessageId = msg.replyToMessageId,
                                replyToSenderNxId = msg.replyToSenderNxId,
                                replyToSnippet = msg.replyToSnippet,
                                clientSeq = msg.clientSeq,
                                prevMessageId = msg.prevMessageId,
                                isForwarded = msg.isForwarded
                            )
                        } else {
                            com.nexa.app.core.util.SafeMessageParser.formatOutgoingMediaPayload(
                                content = msg.plainTextContent,
                                messageType = runCatching { MessageType.valueOf(msg.messageType) }.getOrDefault(MessageType.TEXT),
                                replyToMessageId = msg.replyToMessageId,
                                clientSeq = msg.clientSeq,
                                prevMessageId = msg.prevMessageId,
                                isForwarded = msg.isForwarded
                            )
                        }
                        val rawPlainBytes = payloadStr.toByteArray(StandardCharsets.UTF_8)
                        val recipientPubKey = resolveRecipientDhPubKeyHex(msg.recipientNxId)?.let { fromHexOrNull(it) }

                        val envelope = doubleRatchetEngine.ratchetEncrypt(msg.recipientNxId, rawPlainBytes, recipientPubKey)

                        val newPacket = NexaWirePacket(
                            packetId = msg.packetId,
                            type = PacketType.PACKET_MESSAGE,
                            senderNxId = myNxId,
                            recipientNxId = msg.recipientNxId,
                            groupId = resolvedGroupId,
                            timestamp = msg.timestamp,
                            message = envelope.toProtobufPayload(clientSeq = msg.clientSeq)
                        )
                        pendingWirePackets[msg.packetId] = newPacket
                        newPacket
                    }

                    val ackWaiter = outboxQueueManager.registerServerAckWaiter(msg.packetId)
                    val sentOnSocket = webSocketManager.sendPacket(packet)
                    if (sentOnSocket) {
                        val acked = outboxQueueManager.awaitServerAck(msg.packetId, ackWaiter)
                        if (acked) {
                            pendingWirePackets.remove(msg.packetId)
                            messageDao.updateMessageStatusMonotonic(
                                msg.packetId,
                                MessageStatus.SENT.name,
                                MessageStatus.monotonicRank(MessageStatus.SENT)
                            )
                            Log.d(TAG, "Outbox packet ${msg.packetId} (seq=${msg.clientSeq}) acknowledged by server (SENT)")
                            true
                        } else {
                            Log.w(TAG, "Outbox packet ${msg.packetId} timed out awaiting server ACK; keeping PENDING")
                            false
                        }
                    } else {
                        outboxQueueManager.cancelServerAckWaiter(msg.packetId)
                        false
                    }
                }
                if (dispatched) flushedCount++
            }
        }
        flushedCount
    }

    private fun parseEnvelopeFromPayload(payload: EncryptedMessagePayload): EncryptedEnvelope {
        return EncryptedEnvelope.fromProtobufPayload(payload)
    }

    private fun resolveChatParticipantName(
        peerNxId: String,
        explicitName: String?,
        existingChatName: String?,
        contact: com.nexa.app.data.local.entity.ContactEntity?
    ): String {
        val fromContact = contact?.effectiveDisplayName?.trim().orEmpty()
        if (fromContact.isNotBlank() && !fromContact.equals(peerNxId, ignoreCase = true)) {
            return fromContact
        }
        val fromExplicit = explicitName?.trim().orEmpty()
        if (fromExplicit.isNotBlank() && !fromExplicit.equals(peerNxId, ignoreCase = true)) {
            return fromExplicit
        }
        val fromExisting = existingChatName?.trim().orEmpty()
        if (fromExisting.isNotBlank() && !fromExisting.equals(peerNxId, ignoreCase = true)) {
            return fromExisting
        }
        return peerNxId
    }

    private fun deriveConversationId(id1: String, id2: String): String {
        val left = id1.trim()
        val right = id2.trim()
        return when {
            left.isBlank() && right.isBlank() -> "invalid_conversation_${UUID.randomUUID()}"
            left.isBlank() -> "invalid_${right}"
            right.isBlank() -> "invalid_${left}"
            left < right -> "${left}_$right"
            else -> "${right}_$left"
        }
    }

    override suspend fun clearChatMessages(conversationId: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            if (clearChatUseCase != null) {
                return@withContext clearChatUseCase(conversationId)
            }
            messageDao.deleteMessagesForConversation(conversationId)
            chatDraftDao?.deleteDraft(conversationId)
            chatDao.clearLastMessageText(conversationId)
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Error clearing chat messages for $conversationId", e)
            Result.failure(e)
        }
    }

    override suspend fun deleteChat(conversationId: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            messageDao.deleteMessagesForConversation(conversationId)
            chatDao.deleteChat(conversationId)
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Error deleting chat $conversationId", e)
            Result.failure(e)
        }
    }

    override suspend fun getMessageById(packetId: String): Message? = withContext(Dispatchers.IO) {
        try {
            messageDao.getMessageByPacketId(packetId)?.toDomain()
        } catch (e: Exception) {
            Log.w(TAG, "Error fetching message by id: $packetId", e)
            null
        }
    }

    override suspend fun searchMessagesInConversation(conversationId: String, query: String): List<Message> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank() || conversationId.isBlank()) return@withContext emptyList()
        try {
            messageDao.searchMessagesInConversation(conversationId, trimmed).map { it.toDomain() }
        } catch (e: Exception) {
            Log.e(TAG, "Error searching messages in conversation $conversationId for '$trimmed'", e)
            emptyList()
        }
    }

    override suspend fun getFirstMessageOnDate(conversationId: String, startOfDay: Long, endOfDay: Long): Message? = withContext(Dispatchers.IO) {
        if (conversationId.isBlank()) return@withContext null
        try {
            messageDao.getFirstMessageOnDate(conversationId, startOfDay, endOfDay)?.toDomain()
        } catch (e: Exception) {
            Log.e(TAG, "Error querying first message on date for $conversationId", e)
            null
        }
    }

    override suspend fun getMessagesOnDate(conversationId: String, startOfDay: Long, endOfDay: Long): List<Message> = withContext(Dispatchers.IO) {
        if (conversationId.isBlank()) return@withContext emptyList()
        try {
            messageDao.getMessagesOnDate(conversationId, startOfDay, endOfDay).map { it.toDomain() }
        } catch (e: Exception) {
            Log.e(TAG, "Error querying messages on date for $conversationId", e)
            emptyList()
        }
    }

    // --- Conversation Organization ---
    override suspend fun pinConversation(conversationId: String, isPinned: Boolean, pinPosition: Int): Unit = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val pinnedAt = if (isPinned) now else null
        chatDao.updatePinStatus(conversationId, isPinned, pinPosition, pinnedAt, now)
        Unit
    }

    override suspend fun archiveConversation(conversationId: String, isArchived: Boolean): Unit = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val archivedAt = if (isArchived) now else null
        chatDao.updateArchiveStatus(conversationId, isArchived, archivedAt, now)
        Unit
    }

    override suspend fun muteConversation(conversationId: String, isMuted: Boolean, mutedUntil: Long): Unit = withContext(Dispatchers.IO) {
        chatDao.updateMuteStatus(conversationId, isMuted, mutedUntil, System.currentTimeMillis())
        val preferenceUntil = when {
            !isMuted -> 0L
            mutedUntil == 0L -> -1L
            else -> mutedUntil
        }
        conversationPreferences?.setMuted(conversationId, isMuted, preferenceUntil)
        Unit
    }

    override fun getArchivedConversations(): Flow<List<ChatConversation>> {
        return chatDao.getArchivedChatsFlow()
            .map { list -> list.map { it.toDomain() } }
            .catch { e ->
                Log.e(TAG, "Error collecting archived conversations", e)
                emit(emptyList())
            }
            .flowOn(Dispatchers.IO)
    }

    override suspend fun setConversationPriorityBackup(conversationId: String, isPriority: Boolean): Unit = withContext(Dispatchers.IO) {
        chatDao.setPriorityBackup(conversationId, isPriority)
        Unit
    }

    override fun getPriorityConversations(): Flow<List<ChatConversation>> {
        return chatDao.getPriorityChatsFlow()
            .map { list -> list.map { it.toDomain() } }
            .catch { e ->
                Log.e(TAG, "Error collecting priority conversations", e)
                emit(emptyList())
            }
            .flowOn(Dispatchers.IO)
    }

    // --- Message Drafts ---
    override fun getDraftFlow(conversationId: String): Flow<ChatDraftEntity?> {
        if (conversationId.isBlank() || conversationId.startsWith("ghost_", ignoreCase = true)) {
            return kotlinx.coroutines.flow.flowOf(null)
        }
        return chatDraftDao?.getDraftFlow(conversationId) ?: kotlinx.coroutines.flow.flowOf(null)
    }

    override suspend fun getDraft(conversationId: String): ChatDraftEntity? = withContext(Dispatchers.IO) {
        if (conversationId.isBlank() || conversationId.startsWith("ghost_", ignoreCase = true)) {
            return@withContext null
        }
        chatDraftDao?.getDraft(conversationId)
    }

    override suspend fun saveDraft(
        conversationId: String,
        draftText: String,
        replyToMessageId: String?,
        attachmentDraftReference: String?
    ) = withContext(Dispatchers.IO) {
        persistDraft(
            conversationId = conversationId,
            draftText = draftText,
            replyToMessageId = replyToMessageId,
            replyPreviewTitle = null,
            replyPreviewSnippet = null,
            attachmentDraftReference = attachmentDraftReference
        )
    }

    override suspend fun saveDraftWithReplyPreview(
        conversationId: String,
        draftText: String,
        replyToMessageId: String?,
        replyPreviewTitle: String?,
        replyPreviewSnippet: String?,
        attachmentDraftReference: String?
    ) = withContext(Dispatchers.IO) {
        persistDraft(
            conversationId = conversationId,
            draftText = draftText,
            replyToMessageId = replyToMessageId,
            replyPreviewTitle = replyPreviewTitle,
            replyPreviewSnippet = replyPreviewSnippet,
            replyMediaType = null,
            replyThumbnailUri = null,
            attachmentDraftReference = attachmentDraftReference
        )
    }

    override suspend fun saveDraftWithRichReplyPreview(
        conversationId: String,
        draftText: String,
        replyToMessageId: String?,
        replyPreviewTitle: String?,
        replyPreviewSnippet: String?,
        replyMediaType: String?,
        replyThumbnailUri: String?,
        attachmentDraftReference: String?
    ) = withContext(Dispatchers.IO) {
        persistDraft(
            conversationId = conversationId,
            draftText = draftText,
            replyToMessageId = replyToMessageId,
            replyPreviewTitle = replyPreviewTitle,
            replyPreviewSnippet = replyPreviewSnippet,
            replyMediaType = replyMediaType,
            replyThumbnailUri = replyThumbnailUri,
            attachmentDraftReference = attachmentDraftReference
        )
    }

    private suspend fun persistDraft(
        conversationId: String,
        draftText: String,
        replyToMessageId: String?,
        replyPreviewTitle: String?,
        replyPreviewSnippet: String?,
        replyMediaType: String? = null,
        replyThumbnailUri: String? = null,
        attachmentDraftReference: String?
    ) {
        if (conversationId.isBlank() || conversationId.startsWith("ghost_", ignoreCase = true)) {
            return
        }
        if (draftText.isBlank() && replyToMessageId.isNullOrBlank() && attachmentDraftReference.isNullOrBlank()) {
            chatDraftDao?.deleteDraft(conversationId)
        } else {
            chatDraftDao?.saveDraft(
                ChatDraftEntity(
                    conversationId = conversationId,
                    draftText = draftText,
                    replyToMessageId = replyToMessageId?.takeIf { it.isNotBlank() },
                    replyPreviewTitle = if (!replyToMessageId.isNullOrBlank()) replyPreviewTitle?.takeIf { it.isNotBlank() } else null,
                    replyPreviewSnippet = if (!replyToMessageId.isNullOrBlank()) replyPreviewSnippet?.takeIf { it.isNotBlank() } else null,
                    replyMediaType = if (!replyToMessageId.isNullOrBlank()) replyMediaType?.takeIf { it.isNotBlank() } else null,
                    replyThumbnailUri = if (!replyToMessageId.isNullOrBlank()) replyThumbnailUri?.takeIf { it.isNotBlank() } else null,
                    attachmentDraftReference = attachmentDraftReference?.takeIf { it.isNotBlank() },
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
    }

    override suspend fun clearDraft(conversationId: String) = withContext(Dispatchers.IO) {
        if (conversationId.isBlank() || conversationId.startsWith("ghost_", ignoreCase = true)) {
            return@withContext
        }
        chatDraftDao?.deleteDraft(conversationId)
        Unit
    }

    // --- Message Reactions ---
    override fun getReactionsForMessage(messageId: String): Flow<List<MessageReactionEntity>> {
        return messageReactionDao?.getReactionsForMessage(messageId) ?: kotlinx.coroutines.flow.flowOf(emptyList())
    }

    override fun getReactionsForConversation(conversationId: String): Flow<List<MessageReactionEntity>> {
        return messageReactionDao?.getReactionsForConversation(conversationId) ?: kotlinx.coroutines.flow.flowOf(emptyList())
    }

    override suspend fun addReaction(messageId: String, reaction: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val myNxId = getMyNxId()
            val reactionEntity = MessageReactionEntity(
                reactionId = UUID.randomUUID().toString(),
                messageId = messageId,
                userNxId = myNxId,
                reaction = reaction,
                createdAt = System.currentTimeMillis()
            )
            messageReactionDao?.upsertReaction(reactionEntity)
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to upsert reaction for $messageId", e)
            Result.failure(e)
        }
    }

    override suspend fun removeReaction(messageId: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val myNxId = getMyNxId()
            messageReactionDao?.removeReaction(messageId, myNxId)
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to remove reaction for $messageId", e)
            Result.failure(e)
        }
    }

    // --- Soft Delete & Starring ---
    override suspend fun softDeleteMessage(packetId: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            messageDao.softDeleteMessage(packetId)
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to soft delete message $packetId", e)
            Result.failure(e)
        }
    }

    override suspend fun starMessage(packetId: String, isStarred: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            messageDao.updateStarredStatus(packetId, isStarred)
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to update star status for $packetId", e)
            Result.failure(e)
        }
    }

    // --- GIF / Meme / Media Messaging ---
    override suspend fun sendMediaMessage(
        recipientNxId: String,
        localPath: String,
        messageType: MessageType,
        caption: String,
        replyToMessageId: String?,
        durationMs: Long?,
        waveform: List<Float>,
        isForwarded: Boolean
    ): Result<Message> = withContext(Dispatchers.IO) {
        try {
            val myNxId = getMyNxId()
            val packetId = UUID.randomUUID().toString()
            // Scenario 23: clock-skew safe timestamp (server-anchored, monotonic).
            val timestamp = com.nexa.app.core.time.NexaClock.nowMs()
            val existingGroupOrChat = chatDao.getChatById(recipientNxId) ?: chatDao.getChatByParticipant(recipientNxId)
            val isGroupChat = existingGroupOrChat?.chatType == "GROUP" ||
                recipientNxId.contains("group", ignoreCase = true) ||
                recipientNxId.startsWith("GRP-", ignoreCase = true) ||
                recipientNxId.startsWith("grp_", ignoreCase = true)
            val conversationId = existingGroupOrChat?.conversationId ?: deriveConversationId(myNxId, recipientNxId)

            // Enforce Group Send & Reply Permissions (Everyone vs Admins Only)
            if (isGroupChat && existingGroupOrChat != null) {
                val myRole = chatMemberDao?.getMember(conversationId, myNxId)?.role
                val isAdmin = myRole == com.nexa.app.core.group.GroupConfig.ROLE_ADMIN
                if (!isAdmin) {
                    if (existingGroupOrChat.sendPermission == com.nexa.app.core.group.GroupConfig.PERMISSION_ADMINS_ONLY) {
                        return@withContext Result.failure(IllegalStateException("Only admins can send messages in this group."))
                    }
                    if (!replyToMessageId.isNullOrBlank() &&
                        existingGroupOrChat.replyPermission == com.nexa.app.core.group.GroupConfig.PERMISSION_ADMINS_ONLY
                    ) {
                        return@withContext Result.failure(IllegalStateException("Only admins can reply in this group."))
                    }
                }
            }
            val nextSeq = messageDao.getNextLocalSequence(conversationId)

            val file = java.io.File(localPath)
            val fileSize = if (file.exists()) file.length() else 0L
            val fileName = file.name

            val mimeType = when (messageType) {
                MessageType.GIF -> "image/gif"
                MessageType.MEME, MessageType.IMAGE -> "image/jpeg"
                MessageType.VIDEO -> "video/mp4"
                MessageType.AUDIO, MessageType.VOICE -> "audio/mp4"
                else -> "application/octet-stream"
            }

            val attachment = MessageAttachmentEntity(
                attachmentId = UUID.randomUUID().toString(),
                messageId = packetId,
                fileName = fileName,
                mimeType = mimeType,
                detectedFileType = messageType.name,
                fileSize = fileSize,
                localPathReference = localPath,
                thumbnailReference = localPath,
                durationMs = durationMs,
                transferState = "COMPLETED",
                integrityState = "VERIFIED",
                securityScanState = "SAFE",
                createdAt = timestamp
            )
            messageAttachmentDao?.insertAttachment(attachment)

            val finalContent = if (messageType == MessageType.VOICE || messageType == MessageType.AUDIO) {
                com.nexa.app.core.audio.VoiceNoteMetadata(
                    filePath = localPath,
                    durationMs = durationMs ?: 0L,
                    waveform = waveform,
                    fileName = fileName,
                    fileSize = fileSize,
                    isAudioFile = (messageType == MessageType.AUDIO)
                ).toJson()
            } else if (caption.isNotBlank()) {
                caption
            } else {
                localPath
            }

            val displaySnippet = when (messageType) {
                MessageType.VOICE -> {
                    val durSec = ((durationMs ?: 0L) + 500) / 1000
                    val durMin = durSec / 60
                    val durRem = durSec % 60
                    String.format(java.util.Locale.getDefault(), "🎤 Voice note (%d:%02d)", durMin, durRem)
                }
                MessageType.AUDIO -> "🎵 Audio: $fileName"
                MessageType.GIF -> "🎬 GIF"
                MessageType.MEME -> "🎭 MEME"
                MessageType.IMAGE -> "📷 Photo"
                MessageType.VIDEO -> "📹 Video"
                else -> if (caption.isNotBlank()) caption else "[${messageType.name}]"
            }

            lateinit var messageEntity: MessageEntity
            outboxQueueManager.reserveAndEnqueue(
                conversationId = conversationId,
                messageId = packetId,
                onReserved = { allocated ->
                    val nextSeq = messageDao.getNextLocalSequence(conversationId)
                    messageEntity = MessageEntity(
                        packetId = packetId,
                        conversationId = conversationId,
                        senderNxId = myNxId,
                        recipientNxId = recipientNxId,
                        plainTextContent = finalContent,
                        status = MessageStatus.PENDING.name,
                        timestamp = timestamp,
                        isOutgoing = true,
                        transportType = TransportType.INTERNET.name,
                        replyToMessageId = replyToMessageId,
                        messageType = messageType.name,
                        localSequence = nextSeq,
                        clientSeq = allocated.clientSeq,
                        prevMessageId = allocated.prevMessageId,
                        isForwarded = isForwarded,
                        localState = "PERSISTED"
                    )
                    messageDao.insertMessage(messageEntity)

                    val updated = chatDao.updateLastMessage(
                        conversationId = conversationId,
                        text = displaySnippet,
                        timestamp = timestamp,
                        lastMessageId = packetId,
                        lastSenderNxId = myNxId
                    )
                    if (updated == 0) {
                        val contact = contactDao?.getContact(recipientNxId)
                        chatDao.upsertChat(
                            ChatEntity(
                                conversationId = conversationId,
                                participantNxId = recipientNxId,
                                participantName = resolveChatParticipantName(recipientNxId, null, null, contact),
                                lastMessageText = displaySnippet,
                                lastMessageTimestamp = timestamp,
                                lastMessageId = packetId,
                                lastMessageSenderNxId = myNxId,
                                unreadCount = 0
                            )
                        )
                    }
                },
                onDispatch = { allocated ->
                    if (!isPeerAcceptedForMessaging(recipientNxId, isGroupChat)) {
                        messageDao.updateMessageStatus(packetId, MessageStatus.PENDING_ACCEPTANCE.name)
                        onOutboxEnqueuedOffline?.invoke()
                        Log.i(TAG, "Media message $packetId (seq=${allocated.clientSeq}) queued as PENDING_ACCEPTANCE until $recipientNxId accepts")
                        return@reserveAndEnqueue Result.success(
                            messageEntity.toDomain().copy(status = MessageStatus.PENDING_ACCEPTANCE)
                        )
                    }
                    // Wire packet dispatch with Double Ratchet E2EE strictly serialized in FIFO queue (supports both 1-to-1 and group pairwise fan-out)
                    try {
                        val wireContent = com.nexa.app.core.util.SafeMessageParser.formatOutgoingMediaPayload(
                            content = finalContent,
                            messageType = messageType,
                            replyToMessageId = replyToMessageId,
                            clientSeq = allocated.clientSeq,
                            prevMessageId = allocated.prevMessageId,
                            isForwarded = isForwarded
                        )
                        dispatchInternetWirePayload(
                            myNxId = myNxId,
                            packetId = packetId,
                            conversationId = conversationId,
                            recipientNxId = recipientNxId,
                            isGroupChat = isGroupChat,
                            timestamp = timestamp,
                            clientSeq = allocated.clientSeq,
                            rawPlainBytes = wireContent.toByteArray(StandardCharsets.UTF_8)
                        )
                    } catch (e: Exception) {
                        outboxQueueManager.cancelServerAckWaiter(packetId)
                        onOutboxEnqueuedOffline?.invoke()
                        Log.w(TAG, "Wire packet dispatch failed or offline: ${e.message}")
                    }
                }
            )

            val saved = messageDao.getMessageByPacketId(packetId)?.toDomain() ?: messageEntity.toDomain()
            Result.success(saved)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to send media message", e)
            Result.failure(e)
        }
    }

    private suspend fun dispatchInternetWirePayload(
        myNxId: String,
        packetId: String,
        conversationId: String,
        recipientNxId: String,
        isGroupChat: Boolean,
        timestamp: Long,
        clientSeq: Long,
        rawPlainBytes: ByteArray
    ): MessageStatus {
        val activeGroupPeers = if (isGroupChat) {
            chatMemberDao?.getActiveMembers(conversationId)
                .orEmpty()
                .map { it.userNxId }
                .filter { it.isNotBlank() && it != myNxId }
                .distinct()
        } else {
            emptyList()
        }

        if (isGroupChat && activeGroupPeers.isNotEmpty()) {
            // Primary group path: Signal-style Sender Keys. One ChaCha20-Poly1305 encryption and one
            // wire packet for the whole group (O(1)); sender keys are distributed pairwise first.
            // If this cannot run (offline / crypto failure) we fall back to the legacy pairwise
            // fan-out below, so existing group behaviour and offline queues never regress.
            val senderKeyStatus = runCatching {
                dispatchGroupSenderKeyPayload(
                    myNxId = myNxId,
                    packetId = packetId,
                    conversationId = conversationId,
                    activeGroupPeers = activeGroupPeers,
                    timestamp = timestamp,
                    rawPlainBytes = rawPlainBytes
                )
            }.getOrNull()
            if (senderKeyStatus != null) return senderKeyStatus

            val isConnected = webSocketManager.connectionState.value is ConnectionState.Connected
            var anyDispatched = false
            var anyAcked = false
            val singlePeer = activeGroupPeers.size == 1
            for (memberNxId in activeGroupPeers) {
                val memberContact = contactDao?.getContact(memberNxId)
                val memberPubKey = memberContact?.publicKeyHex?.let { fromHexOrNull(it) }
                val memberEnvelope = doubleRatchetEngine.ratchetEncrypt(memberNxId, rawPlainBytes, memberPubKey)
                val wirePacketId = if (singlePeer) packetId else "${packetId}::peer::${memberNxId}"
                val memberWirePacket = NexaWirePacket(
                    packetId = wirePacketId,
                    type = PacketType.PACKET_MESSAGE,
                    senderNxId = myNxId,
                    recipientNxId = memberNxId,
                    groupId = conversationId,
                    timestamp = timestamp,
                    message = memberEnvelope.toProtobufPayload(clientSeq = clientSeq)
                )
                val waiter = outboxQueueManager.registerServerAckWaiter(wirePacketId)
                pendingWirePackets[wirePacketId] = memberWirePacket
                if (isConnected && webSocketManager.sendPacket(memberWirePacket)) {
                    anyDispatched = true
                    if (outboxQueueManager.awaitServerAck(wirePacketId, waiter)) {
                        pendingWirePackets.remove(wirePacketId)
                        anyAcked = true
                    }
                } else {
                    outboxQueueManager.cancelServerAckWaiter(wirePacketId)
                }
            }
            return if (anyAcked) {
                messageDao.updateMessageStatusMonotonic(
                    packetId,
                    MessageStatus.SENT.name,
                    MessageStatus.monotonicRank(MessageStatus.SENT)
                )
                MessageStatus.SENT
            } else {
                if (!anyDispatched) {
                    onOutboxEnqueuedOffline?.invoke()
                }
                MessageStatus.PENDING
            }
        }

        val recipientPubKey = resolveRecipientDhPubKeyHex(recipientNxId)?.let { fromHexOrNull(it) }
        val envelope = doubleRatchetEngine.ratchetEncrypt(recipientNxId, rawPlainBytes, recipientPubKey)
        val wirePacket = NexaWirePacket(
            packetId = packetId,
            type = PacketType.PACKET_MESSAGE,
            senderNxId = myNxId,
            recipientNxId = recipientNxId,
            groupId = if (isGroupChat) conversationId else "",
            timestamp = timestamp,
            message = envelope.toProtobufPayload(clientSeq = clientSeq)
        )
        val ackWaiter = outboxQueueManager.registerServerAckWaiter(packetId)
        pendingWirePackets[packetId] = wirePacket
        val isConnected = webSocketManager.connectionState.value is ConnectionState.Connected
        val isDispatched = if (isConnected) webSocketManager.sendPacket(wirePacket) else false
        var confirmedStatus = MessageStatus.PENDING
        if (isDispatched) {
            val acked = outboxQueueManager.awaitServerAck(packetId, ackWaiter)
            if (acked) {
                pendingWirePackets.remove(packetId)
                messageDao.updateMessageStatusMonotonic(
                    packetId,
                    MessageStatus.SENT.name,
                    MessageStatus.monotonicRank(MessageStatus.SENT)
                )
                confirmedStatus = MessageStatus.SENT
                Log.d(TAG, "Message $packetId (seq=$clientSeq) acknowledged by server (SENT)")
            } else {
                onOutboxEnqueuedOffline?.invoke()
                Log.d(TAG, "Message $packetId (seq=$clientSeq) awaiting server ACK; retained as PENDING")
            }
        } else {
            outboxQueueManager.cancelServerAckWaiter(packetId)
            onOutboxEnqueuedOffline?.invoke()
            Log.d(TAG, "Device offline: message $packetId (seq=$clientSeq) queued as PENDING")
        }
        return confirmedStatus
    }

    /**
     * Signal-style group send: distribute the current sender key pairwise (only when the epoch
     * changed) and then fan out a single sender-key ciphertext to the whole group.
     *
     * Returns null when the primary path cannot be used, so the caller can fall back to the legacy
     * pairwise fan-out (for example while offline).
     */
    private suspend fun dispatchGroupSenderKeyPayload(
        myNxId: String,
        packetId: String,
        conversationId: String,
        activeGroupPeers: List<String>,
        timestamp: Long,
        rawPlainBytes: ByteArray
    ): MessageStatus? {
        if (webSocketManager.connectionState.value !is ConnectionState.Connected) return null

        val coordinator = GroupMembershipCryptoCoordinator.getInstance()
        val distribution = coordinator.ensureInitialized(conversationId, myNxId)

        // One-time-per-epoch pairwise key distribution to every remaining active member.
        for (peer in activeGroupPeers) {
            val marker = "$conversationId:$peer"
            val alreadySentEpoch = sentGroupSenderKeyEpochs[marker]
            if (alreadySentEpoch != null && alreadySentEpoch >= distribution.epoch) continue
            if (sendGroupSenderKeyDistribution(myNxId, peer, conversationId, distribution, timestamp, packetId)) {
                sentGroupSenderKeyEpochs[marker] = distribution.epoch
            }
        }

        // Encrypt exactly once for the entire group and send one group-addressed packet.
        val envelope = GroupEnvelope(
            kind = GroupEnvelopeKind.TEXT,
            ciphertext = coordinator.encrypt(conversationId, myNxId, rawPlainBytes)
        )
        val wirePacket = GroupEnvelopeCodec.toWirePacket(envelope, packetId, timestamp)

        val waiter = outboxQueueManager.registerServerAckWaiter(packetId)
        pendingWirePackets[packetId] = wirePacket
        if (!webSocketManager.sendPacket(wirePacket)) {
            outboxQueueManager.cancelServerAckWaiter(packetId)
            pendingWirePackets.remove(packetId)
            return null
        }
        val acked = outboxQueueManager.awaitServerAck(packetId, waiter)
        if (!acked) {
            onOutboxEnqueuedOffline?.invoke()
            Log.d(TAG, "Sender-key group packet $packetId awaiting server ACK; retained as PENDING")
            return MessageStatus.PENDING
        }
        pendingWirePackets.remove(packetId)
        messageDao.updateMessageStatusMonotonic(
            packetId,
            MessageStatus.SENT.name,
            MessageStatus.monotonicRank(MessageStatus.SENT)
        )
        Log.d(
            TAG,
            "Sender-key group message $packetId encrypted once for ${activeGroupPeers.size} members " +
                "(epoch=${envelope.ciphertext.epoch}, iteration=${envelope.ciphertext.iteration})"
        )
        return MessageStatus.SENT
    }

    /**
     * Dispatches a Signal-style Sealed Sender group packet (`PACKET_GROUP_SEALED_TEXT`), where the
     * outer relay header hides sender identity (`""` / `"SEALED"`) and only carries `groupId`,
     * while the inner payload carries an Ed25519 sender certificate verified only by recipients.
     */
    suspend fun sendSealedGroupMessage(
        groupId: String,
        plainText: String,
        packetId: String = UUID.randomUUID().toString(),
        timestamp: Long = com.nexa.app.core.time.NexaClock.nowMs()
    ): Result<MessageStatus> = withContext(Dispatchers.IO) {
        val myNxId = getMyNxId()
        val idKeys = keystoreManager.getOrCreateIdentityKeyPair(secureStorage)
        val rawPriv = keystoreManager.decryptWithMasterKey(idKeys.iv, idKeys.encryptedPrivateKey)
        try {
            val sealedPacket = com.nexa.app.core.crypto.SealedSenderEngine.buildSealedGroupPacket(
                groupId = groupId,
                senderNxId = myNxId,
                privateKeySeed = rawPriv,
                plaintextBody = plainText,
                packetId = packetId,
                timestamp = timestamp
            )
            if (webSocketManager.connectionState.value !is ConnectionState.Connected) {
                pendingWirePackets[packetId] = sealedPacket
                onOutboxEnqueuedOffline?.invoke()
                return@withContext Result.success(MessageStatus.PENDING)
            }
            val waiter = outboxQueueManager.registerServerAckWaiter(packetId)
            pendingWirePackets[packetId] = sealedPacket
            if (!webSocketManager.sendPacket(sealedPacket)) {
                outboxQueueManager.cancelServerAckWaiter(packetId)
                return@withContext Result.success(MessageStatus.PENDING)
            }
            val acked = outboxQueueManager.awaitServerAck(packetId, waiter)
            if (acked) {
                pendingWirePackets.remove(packetId)
                Result.success(MessageStatus.SENT)
            } else {
                onOutboxEnqueuedOffline?.invoke()
                Result.success(MessageStatus.PENDING)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Sealed sender group send failed for $groupId: ${e.message}")
            Result.failure(e)
        } finally {
            java.util.Arrays.fill(rawPriv, 0.toByte())
        }
    }

    /**
     * Dispatches NEXA group differentiator live-sync control packets (`PACKET_GROUP_EXPENSE_SETTLE`,
     * `PACKET_GROUP_TASK_TOGGLE`, `PACKET_GROUP_CONSENSUS_SIGN`) or 24h status packets (`PACKET_STATUS_VIEWED_ACK`,
     * `PACKET_STATUS_REVOKE`) cleanly over WebSocket.
     */
    suspend fun sendGroupControlPacket(
        targetId: String,
        packetType: PacketType,
        payloadJson: String,
        groupId: String = targetId
    ): Boolean = withContext(Dispatchers.IO) {
        val myNxId = getMyNxId()
        val packet = NexaWirePacket(
            packetId = UUID.randomUUID().toString(),
            type = packetType,
            senderNxId = myNxId,
            recipientNxId = targetId,
            timestamp = com.nexa.app.core.time.NexaClock.nowMs(),
            message = EncryptedMessagePayload(
                ciphertext = payloadJson.toByteArray(Charsets.UTF_8),
                nonce = ByteArray(12),
                authTag = ByteArray(16)
            ),
            groupId = groupId
        )
        webSocketManager.sendPacket(packet)
    }

    private suspend fun sendGroupSenderKeyDistribution(
        myNxId: String,
        peerNxId: String,
        groupId: String,
        distribution: com.nexa.app.core.crypto.SenderKeyDistributionMessage,
        timestamp: Long,
        parentPacketId: String
    ): Boolean {
        return try {
            val payload = org.json.JSONObject().apply {
                put("type", "GROUP_SENDER_KEY_DIST")
                put("groupId", groupId)
                put("epoch", distribution.epoch)
                put("iteration", distribution.iteration)
                put("chainKey", GroupKeyHex.encode(distribution.chainKey))
                put("signingPublicKey", GroupKeyHex.encode(distribution.signingPublicKey))
            }.toString().toByteArray(StandardCharsets.UTF_8)

            val peerPubKey = resolveRecipientDhPubKeyHex(peerNxId)?.let { fromHexOrNull(it) }
            val envelope = doubleRatchetEngine.ratchetEncrypt(peerNxId, payload, peerPubKey)
            val packet = NexaWirePacket(
                packetId = "$parentPacketId::keydist::$peerNxId::${distribution.epoch}",
                type = PacketType.PACKET_MESSAGE,
                senderNxId = myNxId,
                recipientNxId = peerNxId,
                groupId = groupId,
                timestamp = timestamp,
                message = envelope.toProtobufPayload()
            )
            webSocketManager.sendPacket(packet)
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to distribute sender key epoch=${distribution.epoch} to $peerNxId: ${t.message}")
            false
        }
    }

    override suspend fun isUserBlocked(targetNxId: String): Boolean = withContext(Dispatchers.IO) {
        contactDao?.isUserBlocked(targetNxId) ?: false
    }

    private suspend fun fallbackEntityToDtnMesh(
        entity: MessageEntity,
        payloadToEncrypt: String
    ): Message? {
        val recipientPkHex = resolveRecipientDhPubKeyHex(entity.recipientNxId) ?: "00".repeat(32)
        val dtnResult = dtnRepository.createAndCacheEnvelope(
            recipientNxId = entity.recipientNxId,
            recipientPublicKeyHex = recipientPkHex,
            plainText = payloadToEncrypt,
            packetId = entity.packetId
        )
        return if (dtnResult.isSuccess) {
            val meshEntity = entity.copy(
                transportType = TransportType.DTN_MESH.name,
                status = MessageStatus.SENT.name
            )
            messageDao.insertMessage(meshEntity)
            Log.i(TAG, "Auto SMS fallback -> encapsulated packet ${entity.packetId} into DTN Mesh envelope")
            meshEntity.toDomain()
        } else {
            null
        }
    }

    override suspend fun fallbackAutoSmsFailureToMesh(packetId: String): Boolean = withContext(Dispatchers.IO) {
        if (!autoFallbackSmsPackets.remove(packetId)) {
            return@withContext false
        }
        lastAutoSmsFailureAtMs = System.currentTimeMillis()
        val existing = messageDao.getMessageByPacketId(packetId) ?: return@withContext false
        val payloadStr = com.nexa.app.core.util.SafeMessageParser.formatOutgoingPayload(
            text = existing.plainTextContent,
            replyToMessageId = existing.replyToMessageId,
            replyToSenderNxId = existing.replyToSenderNxId,
            replyToSnippet = existing.replyToSnippet,
            clientSeq = existing.clientSeq,
            prevMessageId = existing.prevMessageId,
            isForwarded = existing.isForwarded
        )
        fallbackEntityToDtnMesh(existing, payloadStr) != null
    }

    private suspend fun isPeerAcceptedForMessaging(recipientNxId: String, isGroupChat: Boolean): Boolean {
        if (isGroupChat) return true
        val dao = contactDao ?: return true
        val contact = dao.getContact(recipientNxId) ?: return false
        return contact.status == ContactStatus.MUTUAL_FRIEND ||
            contact.status == ContactStatus.CONTACT_VERIFIED
    }

    suspend fun handleConnectionPendingRejection(packetId: String, recipientNxId: String) = withContext(Dispatchers.IO) {
        if (packetId.isBlank()) return@withContext
        outboxQueueManager.cancelServerAckWaiter(packetId)
        pendingWirePackets.remove(packetId)
        messageDao.updateMessageStatus(packetId, MessageStatus.PENDING_ACCEPTANCE.name)
        onOutboxEnqueuedOffline?.invoke()
        Log.w(TAG, "Server returned ERR_CONNECTION_PENDING for packet $packetId ($recipientNxId); keeping queued with clock icon")
    }

    private fun getMyNxId(): String {
        return secureStorage.getActiveNxId() ?: "NX-ANONYMOUS"
    }

    private suspend fun resolveRecipientDhPubKeyHex(recipientNxId: String): String? {
        val localHex = contactDao?.getContact(recipientNxId)?.publicKeyHex?.takeIf { it.length == 64 }
        if (localHex != null) return localHex
        return peerKeyRefresher?.invoke(recipientNxId)?.takeIf { it.length == 64 }
    }

    private fun fromHexOrNull(hex: String): ByteArray? {
        return try {
            if (hex.length % 2 != 0) return null
            val data = ByteArray(hex.length / 2)
            var i = 0
            while (i < hex.length) {
                data[i / 2] = ((Character.digit(hex[i], 16) shl 4) + Character.digit(hex[i + 1], 16)).toByte()
                i += 2
            }
            data
        } catch (e: Exception) {
            null
        }
    }

    companion object {
        private const val TAG = "ChatRepositoryImpl"
    }
}
