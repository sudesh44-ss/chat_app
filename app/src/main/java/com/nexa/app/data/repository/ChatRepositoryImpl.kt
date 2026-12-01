package com.nexa.app.data.repository

import android.util.Log
import com.nexa.app.core.crypto.DoubleRatchetEngine
import com.nexa.app.core.crypto.EncryptedEnvelope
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
    private val incomingReorderBuffer: IncomingSequenceReorderBuffer? = null
) : ChatRepository {

    var universalTransportIngest: NexaUniversalTransportIngest? = null
    var scheduledMessageManager: com.nexa.app.domain.manager.ScheduledMessageManager? = null

    /** Module 3: supplies this device's SMS provisioning public key for E2EE provisioning packets. */
    var smsProvisioningPublicKeyProvider: (suspend () -> String?)? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _typingFlow = MutableSharedFlow<Pair<String, Boolean>>(extraBufferCapacity = 32)
    private val _presenceFlow = MutableSharedFlow<Pair<String, Boolean>>(extraBufferCapacity = 32)
    private val pendingWirePackets = ConcurrentHashMap<String, NexaWirePacket>()
    private val typingExpiryJobs = ConcurrentHashMap<String, Job>()

    init {
        incomingReorderBuffer?.registerDefaultCommitHandler(ReorderBufferEntity.TYPE_MESSAGE) { item ->
            if (item is OrderedIncomingItem.MessageItem && universalTransportIngest == null) {
                commitOrderedIncomingMessage(item)
            }
        }
        observeIncomingPackets()
        observeConnectionState()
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

    override suspend fun sendMessage(
        recipientNxId: String,
        text: String,
        transport: TransportType,
        destinationPhone: String?,
        replyToMessageId: String?,
        isScheduledDispatch: Boolean,
        isForwarded: Boolean
    ): Result<Message> = withContext(Dispatchers.IO) {
        try {
            val myNxId = getMyNxId()
            val packetId = UUID.randomUUID().toString()
            val timestamp = System.currentTimeMillis()

            // Resolve original message if replying to embed fallback snapshot
            var replyToSender: String? = null
            var replyToSnippet: String? = null
            if (!replyToMessageId.isNullOrBlank()) {
                val originalMsg = messageDao.getMessageByPacketId(replyToMessageId)
                if (originalMsg != null) {
                    replyToSender = originalMsg.senderNxId
                    replyToSnippet = originalMsg.plainTextContent.take(120)
                }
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
                recipientNxId.startsWith("GRP-", ignoreCase = true)
            val conversationId = existingGroupOrChat?.conversationId ?: deriveConversationId(myNxId, recipientNxId)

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
                        chatDao.upsertChat(
                            ChatEntity(
                                conversationId = conversationId,
                                participantNxId = recipientNxId,
                                participantName = recipientNxId,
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
                            val contact = contactDao?.getContact(recipientNxId)
                            val recipientPkHex = contact?.publicKeyHex?.takeIf { it.isNotBlank() } ?: "00".repeat(32)
                            val dtnResult = dtnRepository.createAndCacheEnvelope(
                                recipientNxId = recipientNxId,
                                recipientPublicKeyHex = recipientPkHex,
                                plainText = payloadToEncrypt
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
                            if (!dataSmsSender.isSupported()) {
                                messageDao.updateMessageStatus(packetId, MessageStatus.FAILED.name)
                                val error = UnsupportedOperationException(
                                    "Data SMS transport is disabled in this build for Google Play Protect compliance. Please use Internet or DTN Mesh."
                                )
                                Log.w(TAG, "Data SMS transmission blocked for packet $packetId: transport is disabled")
                                return@reserveAndEnqueue Result.failure(error)
                            }

                            val targetPhone = destinationPhone?.trim()
                            if (targetPhone.isNullOrBlank()) {
                                throw IllegalArgumentException("Data SMS transport requires a destination phone number")
                            }

                            val rawPlainBytes = payloadToEncrypt.toByteArray(StandardCharsets.UTF_8)
                            val recipientContact = contactDao?.getContact(recipientNxId)
                            val recipientPubKey = recipientContact?.publicKeyHex?.let { fromHexOrNull(it) }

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
                            val smsResult = dataSmsSender.sendDataSms(
                                destinationPhone = targetPhone,
                                messageId = numericMessageId,
                                encryptedPayload = encodedBytes,
                                packetId = packetId
                            )

                            if (smsResult.isSuccess) {
                                pendingWirePackets.remove(packetId)
                                messageDao.updateMessageStatus(packetId, MessageStatus.SENT.name)
                                Log.d(TAG, "Message $packetId (seq=${allocated.clientSeq}) dispatched via Data SMS to $targetPhone with Double Ratchet E2EE")
                            } else {
                                messageDao.updateMessageStatus(packetId, MessageStatus.FAILED.name)
                                val error = smsResult.exceptionOrNull() ?: Exception("Data SMS transmission failed")
                                Log.e(TAG, "Data SMS transmission failed for packet $packetId", error)
                                return@reserveAndEnqueue Result.failure(error)
                            }
                        }

                        TransportType.INTERNET -> {
                            val rawPlainBytes = payloadToEncrypt.toByteArray(StandardCharsets.UTF_8)
                            val recipientContact = contactDao?.getContact(recipientNxId)
                            val recipientPubKey = recipientContact?.publicKeyHex?.let { fromHexOrNull(it) }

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

                            val ackWaiter = outboxQueueManager.registerServerAckWaiter(packetId)
                            pendingWirePackets[packetId] = wirePacket
                            val isDispatched = webSocketManager.sendPacket(wirePacket)
                            if (isDispatched) {
                                pendingWirePackets.remove(packetId)
                                if (webSocketManager.connectionState.value is ConnectionState.Connected) {
                                    outboxQueueManager.awaitServerAck(packetId, ackWaiter)
                                } else {
                                    outboxQueueManager.cancelServerAckWaiter(packetId)
                                }
                                Log.d(TAG, "Message $packetId (seq=${allocated.clientSeq}) enqueued in WebSocket outbox with Double Ratchet E2EE")
                            } else {
                                outboxQueueManager.cancelServerAckWaiter(packetId)
                            }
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
                val decryptedBytes = doubleRatchetEngine.ratchetDecrypt(senderNxId, envelope)

                val decryptedText = if (decryptedBytes != null) {
                    String(decryptedBytes, StandardCharsets.UTF_8)
                } else {
                    Log.w(TAG, "Double Ratchet SMS decryption failed for packet ${packet.packetId} from $senderNxId")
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
                    chatDao.upsertChat(
                        ChatEntity(
                            conversationId = conversationId,
                            participantNxId = senderNxId,
                            participantName = existingChat?.participantName ?: senderNxId,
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
                            myDisplayName = myProfile?.fullName
                        )
                    } else {
                        notificationDispatcher?.postDirectMessageNotification(
                            conversationId = conversationId,
                            senderNxId = senderNxId,
                            senderDisplayName = resolvedName,
                            decryptedText = parsedMessage.plainText,
                            messageId = packet.packetId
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

    override suspend fun markConversationRead(conversationId: String): Unit = withContext(Dispatchers.IO) {
        val myNxId = getMyNxId()
        val unreadPacketIds = messageDao.getUnreadIncomingPacketIds(conversationId)
        chatDao.resetUnreadCount(conversationId)
        messageDao.markMessagesAsRead(conversationId)

        // Read Receipts Gatekeeper: Silent drop if disabled by user settings (Zero Server Knowledge)
        if (chatPrivacyPrefs?.readReceiptsEnabled == false) {
            Log.d(TAG, "Read receipts suppressed by user privacy gatekeeper (Zero Server Knowledge)")
            return@withContext
        }

        // Dispatch read ACK to participant for each unread message
        val chat = chatDao.getChatById(conversationId)
        if (chat != null) {
            val targets = if (unreadPacketIds.isNotEmpty()) unreadPacketIds else {
                val latest = messageDao.getLatestMessage(conversationId)
                if (latest != null && !latest.isOutgoing) listOf(latest.packetId) else emptyList()
            }
            for (pid in targets) {
                val readAck = NexaWirePacket(
                    packetId = UUID.randomUUID().toString(),
                    type = PacketType.PACKET_ACK,
                    senderNxId = myNxId,
                    recipientNxId = chat.participantNxId,
                    timestamp = System.currentTimeMillis(),
                    ack = DeliveryAckPayload(
                        originalPacketId = pid,
                        status = AckStatus.ACK_DEVICE_READ
                    )
                )
                webSocketManager.sendPacket(readAck)
            }
        }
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
        if (existing != null) {
            return@withContext existing.toDomain()
        }

        val name = participantName ?: participantNxId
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

    override fun startConnection() {
        try {
            val myNxId = secureStorage.getActiveNxId() ?: return
            val deviceId = secureStorage.getDeviceId()
            webSocketManager.connect(myNxId, deviceId)

            val showOnline = chatPrivacyPrefs?.showOnlineStatus ?: true
            val presenceMode = chatPrivacyPrefs?.onlinePresenceMode ?: OnlinePrivacyMode.EVERYONE
            val initialStatus = if (showOnline && presenceMode != OnlinePrivacyMode.NOBODY) {
                PresenceStatus.PRESENCE_ONLINE
            } else {
                PresenceStatus.PRESENCE_HIDDEN
            }
            sendPresenceStatus(initialStatus)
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
        scope.launch {
            if (contactDao?.isUserBlocked(recipientNxId) == true) {
                return@launch
            }
            if (chatPrivacyPrefs?.typingIndicatorMode == TypingPrivacyMode.NOBODY) {
                Log.d(TAG, "Typing indicator suppressed by user privacy gatekeeper (Zero Server Knowledge)")
                return@launch
            }
            webSocketManager.sendTyping(recipientNxId, conversationId, isTyping)
        }
    }

    override fun getTypingEvents(): Flow<Pair<String, Boolean>> = _typingFlow.asSharedFlow()

    override fun getPresenceEvents(): Flow<Pair<String, Boolean>> = _presenceFlow.asSharedFlow()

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
            val timestamp = System.currentTimeMillis()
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
                                        scheduleTypingAutoExpiry(packet.senderNxId, t.conversationId, t.isTyping)
                                        _typingFlow.tryEmit(Pair(t.conversationId, t.isTyping))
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
                                    com.nexa.app.core.presence.DefaultPresenceRepository.getInstance().updatePeerTyping(
                                        peerNxId = packet.senderNxId,
                                        isTyping = t.isTyping
                                    )
                                    scheduleTypingAutoExpiry(packet.senderNxId, t.conversationId, t.isTyping)
                                    _typingFlow.tryEmit(Pair(t.conversationId, t.isTyping))
                                }
                            }
                            PacketType.PACKET_PRESENCE -> {
                                packet.presence?.let { pr ->
                                    val isOnline = pr.status == PresenceStatus.PRESENCE_ONLINE
                                    val isHidden = pr.status == PresenceStatus.PRESENCE_HIDDEN
                                    val offlineMode = com.nexa.app.core.presence.OfflineStatusMode.fromWireValue(pr.offlineMode)
                                    val repo = com.nexa.app.core.presence.DefaultPresenceRepository.getInstance()
                                    when {
                                        isHidden -> {
                                            repo.updatePeerPresence(
                                                peerNxId = packet.senderNxId,
                                                isOnline = false,
                                                offlineMode = offlineMode,
                                                showOnlineStatus = false,
                                                timestamp = pr.timestamp
                                            )
                                        }
                                        isOnline -> {
                                            repo.updatePeerPresence(
                                                peerNxId = packet.senderNxId,
                                                isOnline = true,
                                                offlineMode = offlineMode,
                                                showOnlineStatus = true,
                                                timestamp = pr.timestamp
                                            )
                                        }
                                        else -> {
                                            repo.updatePeerPresence(
                                                peerNxId = packet.senderNxId,
                                                isOnline = false,
                                                offlineMode = offlineMode,
                                                timestamp = pr.timestamp
                                            )
                                            repo.updatePeerTyping(packet.senderNxId, false)
                                            typingExpiryJobs.remove(packet.senderNxId)?.cancel()
                                        }
                                    }
                                    _presenceFlow.tryEmit(Pair(packet.senderNxId, isOnline))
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
        val decryptedBytes = doubleRatchetEngine.ratchetDecrypt(senderNxId, envelope)

        val decryptedText = if (decryptedBytes != null) {
            String(decryptedBytes, StandardCharsets.UTF_8)
        } else {
            Log.w(TAG, "Double Ratchet decryption failed for packet ${packet.packetId} from $senderNxId")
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
            chatDao.upsertChat(
                ChatEntity(
                    conversationId = item.conversationId,
                    participantNxId = item.senderNxId,
                    participantName = existingChat?.participantName ?: item.senderNxId,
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

        // Update local status machine (SENT -> DELIVERED -> READ)
        messageDao.updateMessageStatus(targetPacketId, newStatus.name)
        if (newStatus != MessageStatus.PENDING) {
            outboxQueueManager.notifyServerAck(targetPacketId)
        }
        Log.d(TAG, "Updated message $targetPacketId status to $newStatus via incoming ACK")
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
        messageDao.tombstoneMessage(targetPacketId, "This message was deleted")
        chatDao.updateLastMessage(existing.conversationId, "This message was deleted", existing.timestamp, existing.packetId, existing.senderNxId)
        Log.d(TAG, "Processed incoming delete-for-everyone for packet $targetPacketId from ${packet.senderNxId}")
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
            messageDao.tombstoneMessage(packetId, "This message was deleted")
            chatDao.updateLastMessage(existing.conversationId, "This message was deleted", existing.timestamp, packetId, existing.senderNxId)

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

    private fun scheduleTypingAutoExpiry(senderNxId: String, conversationId: String, isTyping: Boolean) {
        typingExpiryJobs.remove(senderNxId)?.cancel()
        if (!isTyping || senderNxId.isBlank()) return
        typingExpiryJobs[senderNxId] = scope.launch {
            delay(4000)
            com.nexa.app.core.presence.DefaultPresenceRepository.getInstance().updatePeerTyping(senderNxId, false)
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

    private suspend fun drainOutboxQueue() = withContext(Dispatchers.IO) {
        val pendingMessages = messageDao.getPendingOutgoingMessages()
        if (pendingMessages.isEmpty()) return@withContext

        Log.d(TAG, "Draining ${pendingMessages.size} pending messages from Outbox...")
        val myNxId = getMyNxId()
        for (msg in pendingMessages) {
            // Only drain internet messages via WebSocket, strictly serialized per conversation FIFO lane
            if (msg.transportType == TransportType.INTERNET.name) {
                outboxQueueManager.enqueueOnly(msg.conversationId, msg.clientSeq) {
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
                        val recipientContact = contactDao?.getContact(msg.recipientNxId)
                        val recipientPubKey = recipientContact?.publicKeyHex?.let { fromHexOrNull(it) }

                        val envelope = doubleRatchetEngine.ratchetEncrypt(msg.recipientNxId, rawPlainBytes, recipientPubKey)

                        val newPacket = NexaWirePacket(
                            packetId = msg.packetId,
                            type = PacketType.PACKET_MESSAGE,
                            senderNxId = myNxId,
                            recipientNxId = msg.recipientNxId,
                            timestamp = msg.timestamp,
                            message = envelope.toProtobufPayload(clientSeq = msg.clientSeq)
                        )
                        pendingWirePackets[msg.packetId] = newPacket
                        newPacket
                    }

                    val ackWaiter = outboxQueueManager.registerServerAckWaiter(msg.packetId)
                    if (webSocketManager.sendPacket(packet)) {
                        pendingWirePackets.remove(msg.packetId)
                        if (webSocketManager.connectionState.value is ConnectionState.Connected) {
                            outboxQueueManager.awaitServerAck(msg.packetId, ackWaiter)
                        } else {
                            outboxQueueManager.cancelServerAckWaiter(msg.packetId)
                        }
                        messageDao.updateMessageStatus(msg.packetId, MessageStatus.SENT.name)
                        Log.d(TAG, "Outbox packet ${msg.packetId} (seq=${msg.clientSeq}) dispatched via WebSocket")
                    } else {
                        outboxQueueManager.cancelServerAckWaiter(msg.packetId)
                    }
                }
            }
        }
    }

    private fun parseEnvelopeFromPayload(payload: EncryptedMessagePayload): EncryptedEnvelope {
        return EncryptedEnvelope.fromProtobufPayload(payload)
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
            messageDao.deleteMessagesForConversation(conversationId)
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
            attachmentDraftReference = attachmentDraftReference
        )
    }

    private suspend fun persistDraft(
        conversationId: String,
        draftText: String,
        replyToMessageId: String?,
        replyPreviewTitle: String?,
        replyPreviewSnippet: String?,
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
            val timestamp = System.currentTimeMillis()
            val existingGroupOrChat = chatDao.getChatById(recipientNxId) ?: chatDao.getChatByParticipant(recipientNxId)
            val isGroupChat = existingGroupOrChat?.chatType == "GROUP" ||
                recipientNxId.contains("group", ignoreCase = true) ||
                recipientNxId.startsWith("GRP-", ignoreCase = true)
            val conversationId = existingGroupOrChat?.conversationId ?: deriveConversationId(myNxId, recipientNxId)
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
                        chatDao.upsertChat(
                            ChatEntity(
                                conversationId = conversationId,
                                participantNxId = recipientNxId,
                                participantName = recipientNxId,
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
                    // Wire packet dispatch with Double Ratchet E2EE strictly serialized in FIFO queue
                    try {
                        val wireContent = com.nexa.app.core.util.SafeMessageParser.formatOutgoingMediaPayload(
                            content = finalContent,
                            messageType = messageType,
                            replyToMessageId = replyToMessageId,
                            clientSeq = allocated.clientSeq,
                            prevMessageId = allocated.prevMessageId,
                            isForwarded = isForwarded
                        )
                        val rawPlainBytes = wireContent.toByteArray(java.nio.charset.StandardCharsets.UTF_8)
                        val recipientContact = contactDao?.getContact(recipientNxId)
                        val recipientPubKey = recipientContact?.publicKeyHex?.let { fromHexOrNull(it) }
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
                        val ackWaiter = outboxQueueManager.registerServerAckWaiter(packetId)
                        pendingWirePackets[packetId] = wirePacket
                        if (webSocketManager.sendPacket(wirePacket)) {
                            pendingWirePackets.remove(packetId)
                            if (webSocketManager.connectionState.value is ConnectionState.Connected) {
                                outboxQueueManager.awaitServerAck(packetId, ackWaiter)
                            } else {
                                outboxQueueManager.cancelServerAckWaiter(packetId)
                            }
                            messageDao.updateMessageStatus(packetId, MessageStatus.SENT.name)
                        } else {
                            outboxQueueManager.cancelServerAckWaiter(packetId)
                        }
                    } catch (e: Exception) {
                        outboxQueueManager.cancelServerAckWaiter(packetId)
                        Log.w(TAG, "Wire packet dispatch failed or offline: ${e.message}")
                    }
                }
            )

            Result.success(messageEntity.toDomain())
        } catch (e: Exception) {
            Log.e(TAG, "Failed to send media message", e)
            Result.failure(e)
        }
    }

    override suspend fun isUserBlocked(targetNxId: String): Boolean = withContext(Dispatchers.IO) {
        contactDao?.isUserBlocked(targetNxId) ?: false
    }

    private fun getMyNxId(): String {
        return secureStorage.getActiveNxId() ?: "NX-ANONYMOUS"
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
