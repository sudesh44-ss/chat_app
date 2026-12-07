package com.nexa.app.domain.repository

import com.nexa.app.core.network.ConnectionState
import com.nexa.app.core.proto.NexaWirePacket
import com.nexa.app.domain.model.ChatConversation
import com.nexa.app.domain.model.Message
import com.nexa.app.domain.model.TransportType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.firstOrNull

interface ChatRepository {
    fun getMessages(conversationId: String): Flow<List<Message>>
    fun getConversations(): Flow<List<ChatConversation>>
    suspend fun sendMessage(
        recipientNxId: String,
        text: String,
        transport: TransportType = TransportType.INTERNET,
        destinationPhone: String? = null
    ): Result<Message>

    suspend fun sendMessage(
        recipientNxId: String,
        text: String,
        transport: TransportType,
        destinationPhone: String?,
        replyToMessageId: String?
    ): Result<Message> = sendMessage(recipientNxId, text, transport, destinationPhone)

    suspend fun sendMessage(
        recipientNxId: String,
        text: String,
        transport: TransportType,
        destinationPhone: String?,
        replyToMessageId: String?,
        isScheduledDispatch: Boolean
    ): Result<Message> = sendMessage(recipientNxId, text, transport, destinationPhone, replyToMessageId)

    suspend fun sendMessage(
        recipientNxId: String,
        text: String,
        transport: TransportType,
        destinationPhone: String?,
        replyToMessageId: String?,
        isScheduledDispatch: Boolean,
        isForwarded: Boolean
    ): Result<Message> = sendMessage(recipientNxId, text, transport, destinationPhone, replyToMessageId, isScheduledDispatch)

    suspend fun sendMessageWithQuote(
        recipientNxId: String,
        text: String,
        transport: TransportType,
        destinationPhone: String?,
        replyToMessageId: String?,
        replyQuoteSender: String?,
        replyQuoteSnippet: String?,
        isScheduledDispatch: Boolean = false,
        isForwarded: Boolean = false
    ): Result<Message> = sendMessage(
        recipientNxId = recipientNxId,
        text = text,
        transport = transport,
        destinationPhone = destinationPhone,
        replyToMessageId = replyToMessageId,
        isScheduledDispatch = isScheduledDispatch,
        isForwarded = isForwarded
    )

    suspend fun sendMessageWithPolicy(
        recipientNxId: String,
        text: String,
        transport: TransportType,
        destinationPhone: String?,
        replyToMessageId: String?,
        replyQuoteSender: String?,
        replyQuoteSnippet: String?,
        isScheduledDispatch: Boolean = false,
        isForwarded: Boolean = false,
        allowAutoSmsToMeshFallback: Boolean = false
    ): Result<Message> = sendMessageWithQuote(
        recipientNxId = recipientNxId,
        text = text,
        transport = transport,
        destinationPhone = destinationPhone,
        replyToMessageId = replyToMessageId,
        replyQuoteSender = replyQuoteSender,
        replyQuoteSnippet = replyQuoteSnippet,
        isScheduledDispatch = isScheduledDispatch,
        isForwarded = isForwarded
    )

    suspend fun fallbackAutoSmsFailureToMesh(packetId: String): Boolean = false
    suspend fun retryFailedMessage(
        packetId: String,
        transport: TransportType,
        destinationPhone: String? = null
    ): Result<Message> = Result.failure(UnsupportedOperationException())
    suspend fun markConversationRead(conversationId: String)
    suspend fun markConversationUnread(conversationId: String) {}
    suspend fun drainOutboxQueue(): Int = 0
    suspend fun createOrGetConversation(participantNxId: String, participantName: String? = null): ChatConversation
    suspend fun ensurePendingOutgoingConversation(
        participantNxId: String,
        participantName: String? = null,
        avatarUrl: String? = null,
        previewText: String = "Request sent · Waiting for acceptance"
    ): ChatConversation = createOrGetConversation(participantNxId, participantName)
    fun startConnection()
    fun stopConnection()
    fun getConnectionState(): StateFlow<ConnectionState>
    suspend fun handleIncomingDataSmsPacket(packet: NexaWirePacket)

    /**
     * Module 3: sends this device's SMS provisioning public key over the existing authenticated
     * E2EE control channel. No secret is transmitted; only the public half.
     */
    suspend fun sendSmsKeyProvisioning(recipientNxId: String): Result<Unit> =
        Result.failure(UnsupportedOperationException("SMS provisioning unavailable"))
    fun sendTypingIndicator(recipientNxId: String, conversationId: String, isTyping: Boolean)
    fun sendTypingIndicator(
        recipientNxId: String,
        conversationId: String,
        action: com.nexa.app.core.proto.TypingAction,
        isGroup: Boolean = conversationId.startsWith("GRP-", ignoreCase = true) || recipientNxId.startsWith("GRP-", ignoreCase = true)
    ) {
        sendTypingIndicator(recipientNxId, conversationId, action.isActive)
    }
    fun getTypingEvents(): Flow<Pair<String, Boolean>>
    fun getTypingActivityEvents(): Flow<com.nexa.app.core.presence.PeerTypingState> = kotlinx.coroutines.flow.emptyFlow()
    fun sendPresenceStatus(status: com.nexa.app.core.proto.PresenceStatus) {}
    fun queryPeerPresence(peerNxId: String) {}
    fun getPresenceEvents(): Flow<Pair<String, Boolean>> = kotlinx.coroutines.flow.emptyFlow()
    fun getPinnedMessages(conversationId: String): Flow<List<Message>> = kotlinx.coroutines.flow.emptyFlow()
    suspend fun pinMessage(packetId: String, conversationId: String, recipientNxId: String, durationMillis: Long?): Result<Unit> = Result.success(Unit)
    suspend fun unpinMessage(packetId: String, conversationId: String, recipientNxId: String): Result<Unit> = Result.success(Unit)
    suspend fun clearExpiredPins(conversationId: String) {}
    suspend fun clearChatMessages(conversationId: String): Result<Unit> = Result.success(Unit)
    suspend fun deleteChat(conversationId: String): Result<Unit> = Result.success(Unit)
    suspend fun getMessageById(packetId: String): Message? = null
    suspend fun searchMessagesInConversation(conversationId: String, query: String): List<Message> = emptyList()
    suspend fun getFirstMessageOnDate(conversationId: String, startOfDay: Long, endOfDay: Long): Message? = null
    suspend fun getMessagesOnDate(conversationId: String, startOfDay: Long, endOfDay: Long): List<Message> = emptyList()
    suspend fun loadMessagesUntilId(conversationId: String, targetPacketId: String): List<Message> {
        val current = getMessages(conversationId).firstOrNull().orEmpty()
        if (current.any { it.packetId == targetPacketId }) return current
        val single = getMessageById(targetPacketId)
        return if (single != null) listOf(single) + current else current
    }

    // --- Conversation Organization ---
    suspend fun pinConversation(conversationId: String, isPinned: Boolean, pinPosition: Int = 0) {}
    suspend fun archiveConversation(conversationId: String, isArchived: Boolean) {}
    suspend fun muteConversation(conversationId: String, isMuted: Boolean, mutedUntil: Long = 0L) {}
    suspend fun setConversationPriorityBackup(conversationId: String, isPriority: Boolean) {}
    fun getArchivedConversations(): Flow<List<ChatConversation>> = kotlinx.coroutines.flow.emptyFlow()
    fun getPriorityConversations(): Flow<List<ChatConversation>> = kotlinx.coroutines.flow.emptyFlow()

    // --- Message Drafts ---
    fun getDraftFlow(conversationId: String): Flow<com.nexa.app.data.local.entity.ChatDraftEntity?> = kotlinx.coroutines.flow.emptyFlow()
    suspend fun getDraft(conversationId: String): com.nexa.app.data.local.entity.ChatDraftEntity? = null
    suspend fun saveDraft(conversationId: String, draftText: String, replyToMessageId: String? = null, attachmentDraftReference: String? = null) {}
    suspend fun saveDraftWithReplyPreview(
        conversationId: String,
        draftText: String,
        replyToMessageId: String? = null,
        replyPreviewTitle: String? = null,
        replyPreviewSnippet: String? = null,
        attachmentDraftReference: String? = null
    ) {
        saveDraft(conversationId, draftText, replyToMessageId, attachmentDraftReference)
    }

    suspend fun saveDraftWithRichReplyPreview(
        conversationId: String,
        draftText: String,
        replyToMessageId: String? = null,
        replyPreviewTitle: String? = null,
        replyPreviewSnippet: String? = null,
        replyMediaType: String? = null,
        replyThumbnailUri: String? = null,
        attachmentDraftReference: String? = null
    ) {
        saveDraftWithReplyPreview(
            conversationId = conversationId,
            draftText = draftText,
            replyToMessageId = replyToMessageId,
            replyPreviewTitle = replyPreviewTitle,
            replyPreviewSnippet = replyPreviewSnippet,
            attachmentDraftReference = attachmentDraftReference
        )
    }
    suspend fun clearDraft(conversationId: String) {}

    // --- Message Reactions ---
    fun getReactionsForMessage(messageId: String): Flow<List<com.nexa.app.data.local.entity.MessageReactionEntity>> = kotlinx.coroutines.flow.emptyFlow()
    fun getReactionsForConversation(conversationId: String): Flow<List<com.nexa.app.data.local.entity.MessageReactionEntity>> = kotlinx.coroutines.flow.emptyFlow()
    suspend fun addReaction(messageId: String, reaction: String): Result<Unit> = Result.success(Unit)
    suspend fun removeReaction(messageId: String): Result<Unit> = Result.success(Unit)

    // --- Message Editing & Deletion ---
    suspend fun editMessage(packetId: String, newContent: String): Result<Unit> = Result.success(Unit)
    suspend fun deleteMessageForEveryone(packetId: String): Result<Unit> = Result.success(Unit)

    // --- Soft Delete & Starring ---
    suspend fun softDeleteMessage(packetId: String): Result<Unit> = Result.success(Unit)
    suspend fun starMessage(packetId: String, isStarred: Boolean): Result<Unit> = Result.success(Unit)

    // --- GIF / Meme / Media / Voice Messaging ---
    suspend fun sendMediaMessage(
        recipientNxId: String,
        localPath: String,
        messageType: com.nexa.app.domain.model.MessageType,
        caption: String = "",
        replyToMessageId: String? = null,
        durationMs: Long? = null,
        waveform: List<Float> = emptyList(),
        isForwarded: Boolean = false
    ): Result<Message> = Result.failure(UnsupportedOperationException())

    suspend fun isUserBlocked(targetNxId: String): Boolean = false
}
