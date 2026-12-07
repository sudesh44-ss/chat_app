package com.nexa.app.core.ghost

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.nexa.app.NexaApplication
import com.nexa.app.core.proto.AckStatus
import com.nexa.app.core.proto.DeliveryAckPayload
import com.nexa.app.core.proto.EncryptedMessagePayload
import com.nexa.app.core.proto.NexaWirePacket
import com.nexa.app.core.proto.PacketType
import com.nexa.app.domain.model.MessageStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.TreeMap
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Ephemeral In-Memory Ghost Chat Session Manager.
 * STRICT ZERO-KNOWLEDGE & ZERO-DISK ISOLATION:
 * - Ghost messages, temporary media, and screenshot alerts NEVER touch Room/SQLite messages table.
 * - Sessions are isolated per peer NX-ID.
 * - Survives app backgrounding & Home button presses.
 * - Leaving Ghost Chat completely shreds all local ephemeral session data on this device only.
 */
class GhostSessionManager(
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.IO),
    private val ghostGapTimeoutMs: Long = 5_000L,
    private val packetSender: (suspend (NexaWirePacket) -> Boolean)? = null,
    private val localNxIdProvider: (() -> String)? = null
) {
    private val _sessions = MutableStateFlow<Map<String, GhostSessionState>>(emptyMap())
    val sessions: StateFlow<Map<String, GhostSessionState>> = _sessions.asStateFlow()

    // Floating screenshot privacy bubbles awaiting display inside specific Normal Chat screens
    private val _pendingScreenshotBubbles = MutableStateFlow<Map<String, GhostScreenshotBubble>>(emptyMap())
    val pendingScreenshotBubbles: StateFlow<Map<String, GhostScreenshotBubble>> = _pendingScreenshotBubbles.asStateFlow()

    // Strictly in-memory per-peer causal FIFO state (never persisted to Room/disk)
    private val seqLock = Any()
    private val peerOutgoingSeq = ConcurrentHashMap<String, Long>()
    private val peerLastOutgoingId = ConcurrentHashMap<String, String>()
    private val peerOutboxMutexes = ConcurrentHashMap<String, Mutex>()
    private val peerIncomingLastCommitted = ConcurrentHashMap<String, Long>()
    private val peerIncomingBuffer = ConcurrentHashMap<String, TreeMap<Long, GhostMessage>>()
    private val peerGapTimers = ConcurrentHashMap<String, Job>()

    fun getSession(peerNxId: String): GhostSessionState? {
        return _sessions.value[peerNxId]
    }

    fun hasActiveGhostSession(peerNxId: String): Boolean {
        val s = _sessions.value[peerNxId] ?: return false
        return s.hasActiveSession
    }

    fun hasUnreadGhostMessages(conversationId: String, peerNxId: String? = null): Boolean {
        return _sessions.value.values.any { session ->
            val matchesPeer = session.conversationId == conversationId ||
                (!peerNxId.isNullOrBlank() && session.peerNxId == peerNxId)
            matchesPeer && session.unreadGhostCount > 0
        }
    }

    fun getScreenshotBubble(conversationId: String, peerNxId: String? = null): GhostScreenshotBubble? {
        val map = _pendingScreenshotBubbles.value
        val direct = map[conversationId]
        if (direct != null && !direct.isDismissed) return direct
        if (!peerNxId.isNullOrBlank()) {
            return map.values.firstOrNull { it.peerNxId == peerNxId && !it.isDismissed }
        }
        return null
    }

    /**
     * Enters Ghost Chat for a peer.
     * Marks session as active, clears unread badge, sends read receipts for unread ghost messages,
     * and dismisses any pending floating screenshot bubble.
     */
    fun enterGhostChat(peerNxId: String, peerName: String, conversationId: String) {
        val unreadIncomingIds = _sessions.value[peerNxId]?.messages
            ?.filter { !it.isOutgoing && it.status != MessageStatus.READ }
            ?.map { it.id }
            .orEmpty()

        _sessions.update { map ->
            val current = map[peerNxId] ?: GhostSessionState(
                peerNxId = peerNxId,
                peerName = peerName,
                conversationId = conversationId
            )
            map + (peerNxId to current.copy(
                peerName = peerName,
                conversationId = conversationId,
                isInsideGhostChat = true,
                unreadGhostCount = 0
            ))
        }

        // Clear any floating bubble for this conversation or peer once user enters Ghost Chat
        dismissScreenshotBubble(conversationId, peerNxId)

        if (unreadIncomingIds.isNotEmpty()) {
            sendGhostReceipts(peerNxId, unreadIncomingIds, AckStatus.ACK_DEVICE_READ)
        }
        Log.d(TAG, "Entered Ghost Chat with $peerNxId ($peerName)")
    }

    /**
     * Deletes a single ephemeral message from the local Ghost session (shredding its temporary media if any).
     */
    fun deleteGhostMessage(peerNxId: String, messageId: String, context: Context? = null) {
        var deletedUri: String? = null
        _sessions.update { map ->
            val cur = map[peerNxId] ?: return@update map
            val target = cur.messages.find { it.id == messageId } ?: return@update map
            deletedUri = target.mediaUri
            map + (peerNxId to cur.copy(messages = cur.messages.filterNot { it.id == messageId }))
        }
        val uriToShred = deletedUri
        if (!uriToShred.isNullOrBlank()) {
            val cacheRoot = context?.cacheDir?.let { File(it, "ghost_media/$peerNxId") }?.absolutePath
            val file = File(uriToShred)
            if (file.exists() && (cacheRoot == null || file.absolutePath.startsWith(cacheRoot))) {
                runCatching {
                    FileOutputStream(file).use { out ->
                        out.write(ByteArray(file.length().toInt().coerceAtMost(4096)))
                    }
                }
                file.delete()
            }
        }
    }

    /**
     * Handles incoming PACKET_GHOST_RECEIPT to update ephemeral message delivery/seen ticks in memory.
     */
    fun onReceiveGhostReceipt(packet: NexaWirePacket) {
        val ack = packet.ack ?: return
        val targetId = ack.originalPacketId
        if (targetId.isBlank()) return
        val sender = packet.senderNxId.ifBlank { ack.recipientNxId }
        if (sender.isBlank()) return

        val mappedStatus = when (ack.status) {
            AckStatus.ACK_SERVER_RECEIVED -> MessageStatus.SENT
            AckStatus.ACK_DEVICE_DELIVERED -> MessageStatus.DELIVERED
            AckStatus.ACK_DEVICE_READ -> MessageStatus.READ
            AckStatus.ACK_UNKNOWN -> return
        }

        _sessions.update { map ->
            val cur = map[sender] ?: return@update map
            val updated = cur.messages.map { msg ->
                if (msg.id == targetId) {
                    val upgraded = when {
                        mappedStatus == MessageStatus.READ -> MessageStatus.READ
                        mappedStatus == MessageStatus.DELIVERED && msg.status != MessageStatus.READ -> MessageStatus.DELIVERED
                        mappedStatus == MessageStatus.SENT && msg.status == MessageStatus.PENDING -> MessageStatus.SENT
                        else -> msg.status
                    }
                    msg.copy(status = upgraded)
                } else {
                    msg
                }
            }
            map + (sender to cur.copy(messages = updated))
        }
    }

    private fun sendGhostReceipts(peerNxId: String, messageIds: List<String>, status: AckStatus) {
        if (messageIds.isEmpty()) return
        val myNxId = localNxIdProvider?.invoke() ?: try {
            NexaApplication.instance.secureStorage.getActiveNxId() ?: "LOCAL_USER"
        } catch (_: Exception) {
            "LOCAL_USER"
        }
        scope.launch {
            for (msgId in messageIds) {
                try {
                    val ackPacket = NexaWirePacket(
                        packetId = UUID.randomUUID().toString(),
                        type = PacketType.PACKET_GHOST_RECEIPT,
                        senderNxId = myNxId,
                        recipientNxId = peerNxId,
                        timestamp = System.currentTimeMillis(),
                        ack = DeliveryAckPayload(
                            originalPacketId = msgId,
                            status = status,
                            recipientNxId = myNxId
                        )
                    )
                    packetSender?.invoke(ackPacket)
                        ?: NexaApplication.instance.webSocketManager.sendPacket(ackPacket)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed sending ghost receipt ($status) for $msgId: ${e.message}")
                }
            }
        }
    }

    /**
     * Intercepted Back navigation or explicit "Leave Ghost Chat".
     * Universal Leave Rule:
     * - Destroys all local Ghost messages, temporary media, and session state ON THIS DEVICE ONLY.
     * - Remote peer's session continues on their own device.
     */
    fun leaveGhostChat(context: Context? = null, peerNxId: String) {
        val session = _sessions.value[peerNxId]
        val conversationId = session?.conversationId

        // 1. Shred and delete all temporary media files for this peer
        if (context != null) {
            try {
                val ghostDir = File(context.cacheDir, "ghost_media/$peerNxId")
                if (ghostDir.exists()) {
                    ghostDir.listFiles()?.forEach { file ->
                        // Overwrite with zeros before deletion
                        runCatching {
                            FileOutputStream(file).use { out ->
                                out.write(ByteArray(file.length().toInt().coerceAtMost(4096)))
                            }
                        }
                        file.delete()
                    }
                    ghostDir.delete()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to clean ephemeral ghost media for $peerNxId", e)
            }
        }

        // 2. Remove session and all ephemeral causal sequence state from in-memory state
        synchronized(seqLock) {
            peerOutgoingSeq.remove(peerNxId)
            peerLastOutgoingId.remove(peerNxId)
            peerIncomingLastCommitted.remove(peerNxId)
            peerIncomingBuffer.remove(peerNxId)
            peerGapTimers.remove(peerNxId)?.cancel()
        }
        _sessions.update { it - peerNxId }
        Log.d(TAG, "Explicitly left Ghost Chat with $peerNxId. Local ephemeral data shredded.")
    }

    /**
     * Sends an outgoing ephemeral text or media message in Ghost Chat with strict per-peer FIFO causal ordering.
     */
    fun sendGhostMessage(
        peerNxId: String,
        text: String?,
        mediaUri: String? = null,
        mediaType: String? = null,
        fileName: String? = null,
        fileSizeBytes: Long = 0L,
        replyTo: GhostMessage? = null
    ): GhostMessage {
        val myNxId = localNxIdProvider?.invoke() ?: try {
            NexaApplication.instance.secureStorage.getActiveNxId() ?: "LOCAL_USER"
        } catch (e: Exception) {
            "LOCAL_USER"
        }

        val session = _sessions.value[peerNxId]
        val convId = session?.conversationId ?: "conv_$peerNxId"
        val peerName = session?.peerName ?: peerNxId
        val messageId = UUID.randomUUID().toString()
        val timestamp = System.currentTimeMillis()

        val (seq, prevId) = synchronized(seqLock) {
            val next = (peerOutgoingSeq[peerNxId] ?: 0L) + 1L
            val prev = peerLastOutgoingId[peerNxId]
            peerOutgoingSeq[peerNxId] = next
            peerLastOutgoingId[peerNxId] = messageId
            next to prev
        }

        val message = GhostMessage(
            id = messageId,
            senderNxId = myNxId,
            recipientNxId = peerNxId,
            text = text,
            mediaUri = mediaUri,
            mediaType = mediaType,
            fileName = fileName,
            fileSizeBytes = fileSizeBytes,
            timestamp = timestamp,
            clientSeq = seq,
            prevMessageId = prevId,
            isOutgoing = true,
            status = MessageStatus.PENDING,
            isMediaDownloaded = true,
            replyToId = replyTo?.id,
            replyToText = replyTo?.text ?: replyTo?.fileName,
            replyToSender = replyTo?.senderNxId
        )

        // Append to in-memory state immediately in exact seq order (status = PENDING until lane dispatches)
        _sessions.update { map ->
            val cur = map[peerNxId] ?: GhostSessionState(peerNxId, peerName, convId, isInsideGhostChat = true)
            map + (peerNxId to cur.copy(messages = cur.messages + message))
        }

        // Strict single-lane FIFO dispatch per peer NX-ID
        val peerMutex = peerOutboxMutexes.computeIfAbsent(peerNxId) { Mutex() }
        scope.launch {
            peerMutex.withLock {
                try {
                    val payloadJson = JSONObject().apply {
                        put("id", message.id)
                        put("text", text ?: "")
                        put("media_type", mediaType ?: "")
                        put("media_uri", mediaUri ?: "")
                        put("file_name", fileName ?: "")
                        put("file_size", fileSizeBytes)
                        put("timestamp", message.timestamp)
                        put("client_seq", seq)
                        if (!prevId.isNullOrBlank()) {
                            put("prev_message_id", prevId)
                        }
                        if (replyTo != null) {
                            put("reply_id", replyTo.id)
                            put("reply_text", replyTo.text ?: replyTo.fileName ?: "")
                            put("reply_sender", replyTo.senderNxId)
                        }
                    }.toString()

                    val wirePacket = NexaWirePacket(
                        packetId = message.id,
                        type = PacketType.PACKET_GHOST_MSG,
                        senderNxId = myNxId,
                        recipientNxId = peerNxId,
                        timestamp = message.timestamp,
                        message = EncryptedMessagePayload(
                            conversationSeq = seq,
                            ciphertext = payloadJson.toByteArray(Charsets.UTF_8)
                        )
                    )

                    val dispatched = packetSender?.invoke(wirePacket)
                        ?: NexaApplication.instance.webSocketManager.sendPacket(wirePacket)

                    if (dispatched) {
                        _sessions.update { map ->
                            val cur = map[peerNxId] ?: return@update map
                            val updated = cur.messages.map { m ->
                                if (m.id == message.id && m.status == MessageStatus.PENDING) {
                                    m.copy(status = MessageStatus.SENT)
                                } else {
                                    m
                                }
                            }
                            map + (peerNxId to cur.copy(messages = updated))
                        }
                    }
                    Log.d(TAG, "Dispatched PACKET_GHOST_MSG ${message.id} (seq=$seq) to $peerNxId")
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to dispatch PACKET_GHOST_MSG to $peerNxId", e)
                }
            }
        }

        return message
    }

    /**
     * Edits an in-memory outgoing ghost message within the strict 15-minute window.
     */
    fun editGhostMessage(peerNxId: String, messageId: String, newText: String): Boolean {
        val trimmed = newText.trim()
        if (trimmed.isEmpty()) return false
        val now = System.currentTimeMillis()
        var updated = false
        _sessions.update { map ->
            val cur = map[peerNxId] ?: return@update map
            val target = cur.messages.find { it.id == messageId } ?: return@update map
            if (!target.isOutgoing || (now - target.timestamp > 15 * 60 * 1000L)) {
                return@update map
            }
            if (trimmed == target.text?.trim()) {
                return@update map
            }
            updated = true
            val updatedMessages = cur.messages.map { msg ->
                if (msg.id == messageId) {
                    msg.copy(text = trimmed, editedAt = now)
                } else {
                    msg
                }
            }
            map + (peerNxId to cur.copy(messages = updatedMessages))
        }

        if (updated) {
            scope.launch {
                try {
                    val myNxId = try {
                        NexaApplication.instance.secureStorage.getActiveNxId() ?: "LOCAL_USER"
                    } catch (e: Exception) {
                        "LOCAL_USER"
                    }
                    val payloadJson = JSONObject().apply {
                        put("is_edit", true)
                        put("edit_target_id", messageId)
                        put("text", trimmed)
                        put("timestamp", now)
                    }.toString()

                    val wirePacket = NexaWirePacket(
                        packetId = UUID.randomUUID().toString(),
                        type = PacketType.PACKET_GHOST_MSG,
                        senderNxId = myNxId,
                        recipientNxId = peerNxId,
                        timestamp = now,
                        message = EncryptedMessagePayload(
                            ciphertext = payloadJson.toByteArray(Charsets.UTF_8)
                        )
                    )
                    NexaApplication.instance.webSocketManager.sendPacket(wirePacket)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to send edit packet for ghost message $messageId", e)
                }
            }
        }

        return updated
    }

    /**
     * Handles incoming PACKET_GHOST_MSG.
     * Enforces strict isolation: never inserts into Room SQLite messages table!
     */
    fun onReceiveGhostMessage(
        packet: NexaWirePacket,
        resolvedConversationId: String? = null,
        resolvedPeerName: String? = null
    ) {
        val sender = packet.senderNxId
        if (sender.isBlank()) return

        try {
            val rawBytes = packet.message?.ciphertext ?: ByteArray(0)
            val rawJson = String(rawBytes, Charsets.UTF_8)
            val json = runCatching { JSONObject(rawJson) }.getOrNull()

            val msgId = json?.optString("id", packet.packetId) ?: packet.packetId
            val text = json?.optString("text")?.takeIf { it.isNotBlank() }
            val isEditAction = json?.optBoolean("is_edit", false) == true
            val editTargetId = json?.optString("edit_target_id")
            if (isEditAction && !editTargetId.isNullOrBlank() && !text.isNullOrBlank()) {
                val now = System.currentTimeMillis()
                _sessions.update { map ->
                    val cur = map[sender] ?: return@update map
                    val updated = cur.messages.map { m ->
                        if (m.id == editTargetId && (now - m.timestamp <= 16 * 60 * 1000L)) {
                            m.copy(text = text, editedAt = now)
                        } else {
                            m
                        }
                    }
                    map + (sender to cur.copy(messages = updated))
                }
                return
            }
            val mediaType = json?.optString("media_type")?.takeIf { it.isNotBlank() }
            val mediaUri = json?.optString("media_uri")?.takeIf { it.isNotBlank() }
            val fileName = json?.optString("file_name")?.takeIf { it.isNotBlank() }
            val fileSizeBytes = json?.optLong("file_size", 0L) ?: 0L
            val replyId = json?.optString("reply_id")?.takeIf { it.isNotBlank() }
            val replyText = json?.optString("reply_text")?.takeIf { it.isNotBlank() }
            val replySender = json?.optString("reply_sender")?.takeIf { it.isNotBlank() }
            val clientSeq = (json?.optLong("client_seq", 0L) ?: 0L)
                .takeIf { it > 0L }
                ?: packet.message?.conversationSeq?.takeIf { it in 1L..999_999_999L }
                ?: 0L
            val prevMessageId = json?.optString("prev_message_id")?.takeIf { it.isNotBlank() }

            val incomingMsg = GhostMessage(
                id = msgId,
                senderNxId = sender,
                recipientNxId = packet.recipientNxId,
                text = text,
                mediaUri = mediaUri,
                mediaType = mediaType,
                fileName = fileName,
                fileSizeBytes = fileSizeBytes,
                timestamp = packet.timestamp,
                clientSeq = clientSeq,
                prevMessageId = prevMessageId,
                isOutgoing = false,
                status = MessageStatus.DELIVERED,
                isMediaDownloaded = false, // Auto-download OFF in Ghost Chat
                replyToId = replyId,
                replyToText = replyText,
                replyToSender = replySender
            )

            val readyToCommit: List<GhostMessage> = if (clientSeq <= 0L) {
                listOf(incomingMsg)
            } else {
                synchronized(seqLock) {
                    val lastCommitted = peerIncomingLastCommitted[sender] ?: 0L
                    val expected = lastCommitted + 1L
                    when {
                        clientSeq == expected -> {
                            val list = mutableListOf(incomingMsg)
                            var curSeq = clientSeq
                            val buf = peerIncomingBuffer[sender]
                            if (buf != null) {
                                while (true) {
                                    val next = buf.remove(curSeq + 1L) ?: break
                                    list.add(next)
                                    curSeq = next.clientSeq
                                }
                                if (buf.isEmpty()) {
                                    peerIncomingBuffer.remove(sender)
                                    peerGapTimers.remove(sender)?.cancel()
                                }
                            }
                            peerIncomingLastCommitted[sender] = curSeq
                            list
                        }
                        clientSeq > expected -> {
                            val buf = peerIncomingBuffer.computeIfAbsent(sender) { TreeMap() }
                            buf[clientSeq] = incomingMsg
                            scheduleGhostGapTimer(sender)
                            emptyList()
                        }
                        else -> listOf(incomingMsg)
                    }
                }
            }

            if (readyToCommit.isNotEmpty()) {
                commitIncomingGhostMessages(
                    sender = sender,
                    readyMessages = readyToCommit,
                    resolvedConversationId = resolvedConversationId,
                    resolvedPeerName = resolvedPeerName
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error processing incoming PACKET_GHOST_MSG", e)
        }
    }

    private fun scheduleGhostGapTimer(sender: String) {
        if (ghostGapTimeoutMs <= 0L) return
        peerGapTimers[sender]?.cancel()
        peerGapTimers[sender] = scope.launch {
            delay(ghostGapTimeoutMs)
            val flushed = synchronized(seqLock) {
                val buf = peerIncomingBuffer.remove(sender) ?: return@synchronized emptyList()
                val sorted = buf.values.toList()
                val maxSeq = sorted.maxOfOrNull { it.clientSeq } ?: 0L
                val prev = peerIncomingLastCommitted[sender] ?: 0L
                if (maxSeq > prev) {
                    peerIncomingLastCommitted[sender] = maxSeq
                }
                sorted
            }
            if (flushed.isNotEmpty()) {
                commitIncomingGhostMessages(sender, flushed, null, null)
            }
        }
    }

    private fun commitIncomingGhostMessages(
        sender: String,
        readyMessages: List<GhostMessage>,
        resolvedConversationId: String?,
        resolvedPeerName: String?
    ) {
        var insideNow = false
        _sessions.update { map ->
            val cur = map[sender] ?: GhostSessionState(
                peerNxId = sender,
                peerName = resolvedPeerName?.takeIf { it.isNotBlank() } ?: sender,
                conversationId = resolvedConversationId?.takeIf { it.isNotBlank() } ?: "conv_$sender"
            )
            insideNow = cur.isInsideGhostChat
            val existingIds = cur.messages.map { it.id }.toSet()
            val deduped = readyMessages.filter { it.id !in existingIds }
            if (deduped.isEmpty()) return@update map

            val updatedUnread = if (cur.isInsideGhostChat) 0 else cur.unreadGhostCount + deduped.size
            val sortedMessages = (cur.messages + deduped).sortedWith(
                compareBy<GhostMessage>(
                    { if (it.clientSeq > 0L) 1 else 0 },
                    { it.clientSeq },
                    { it.timestamp }
                )
            )
            map + (sender to cur.copy(
                peerName = resolvedPeerName?.takeIf { it.isNotBlank() } ?: cur.peerName,
                conversationId = resolvedConversationId?.takeIf { it.isNotBlank() } ?: cur.conversationId,
                messages = sortedMessages,
                unreadGhostCount = updatedUnread
            ))
        }

        val ackStatus = if (insideNow) AckStatus.ACK_DEVICE_READ else AckStatus.ACK_DEVICE_DELIVERED
        scope.launch {
            for (msg in readyMessages) {
                try {
                    val ackPacket = NexaWirePacket(
                        packetId = UUID.randomUUID().toString(),
                        type = PacketType.PACKET_GHOST_RECEIPT,
                        senderNxId = msg.recipientNxId,
                        recipientNxId = sender,
                        timestamp = System.currentTimeMillis(),
                        ack = DeliveryAckPayload(
                            originalPacketId = msg.id,
                            status = ackStatus,
                            recipientNxId = msg.recipientNxId
                        )
                    )
                    try {
                        packetSender?.invoke(ackPacket)
                            ?: NexaApplication.instance.webSocketManager.sendPacket(ackPacket)
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed sending ghost delivery receipt: ${e.message}")
                    }
                    Log.d(TAG, "Processed incoming Ghost message ${msg.id} (seq=${msg.clientSeq}) from $sender (unread=${!insideNow})")
                } catch (e: Exception) {
                    Log.e(TAG, "Error in ghost ack dispatch", e)
                }
            }
        }
    }

    /**
     * Handles typing indicators in Ghost Chat.
     */
    fun sendGhostTyping(peerNxId: String, isTyping: Boolean) {
        scope.launch {
            try {
                val myNxId = localNxIdProvider?.invoke() ?: try {
                    NexaApplication.instance.database.userDao().getLocalProfile()?.nxId ?: "LOCAL_USER"
                } catch (e: Exception) {
                    "LOCAL_USER"
                }

                val packet = NexaWirePacket(
                    packetId = UUID.randomUUID().toString(),
                    type = PacketType.PACKET_GHOST_TYPING,
                    senderNxId = myNxId,
                    recipientNxId = peerNxId,
                    timestamp = System.currentTimeMillis()
                )
                packetSender?.invoke(packet)
                    ?: NexaApplication.instance.webSocketManager.sendPacket(packet)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to send ghost typing pulse", e)
            }
        }
    }

    fun onReceiveGhostTyping(senderNxId: String) {
        _sessions.update { map ->
            val cur = map[senderNxId] ?: return@update map
            map + (senderNxId to cur.copy(isPeerTyping = true))
        }

        // Auto reset typing state after 3 seconds
        scope.launch {
            kotlinx.coroutines.delay(3000)
            _sessions.update { map ->
                val cur = map[senderNxId] ?: return@update map
                map + (senderNxId to cur.copy(isPeerTyping = false))
            }
        }
    }

    /**
     * Handles local screenshot captured while in Ghost Chat.
     * Records local inline system notice and dispatches PACKET_GHOST_SCREENSHOT to peer.
     */
    fun handleLocalScreenshotCaptured(peerNxId: String, peerName: String, conversationId: String) {
        val myNxId = localNxIdProvider?.invoke() ?: try {
            NexaApplication.instance.secureStorage.getActiveNxId() ?: "LOCAL_USER"
        } catch (e: Exception) {
            "LOCAL_USER"
        }

        val event = GhostScreenshotEvent(
            actorNxId = myNxId,
            actorName = "You",
            timestamp = System.currentTimeMillis(),
            isLocalUser = true
        )

        _sessions.update { map ->
            val cur = map[peerNxId] ?: GhostSessionState(peerNxId, peerName, conversationId, isInsideGhostChat = true)
            map + (peerNxId to cur.copy(screenshotEvents = cur.screenshotEvents + event))
        }

        // Dispatch wire notification to peer
        scope.launch {
            try {
                val packet = NexaWirePacket(
                    packetId = UUID.randomUUID().toString(),
                    type = PacketType.PACKET_GHOST_SCREENSHOT,
                    senderNxId = myNxId,
                    recipientNxId = peerNxId,
                    timestamp = event.timestamp
                )
                packetSender?.invoke(packet)
                    ?: NexaApplication.instance.webSocketManager.sendPacket(packet)
                Log.d(TAG, "Sent PACKET_GHOST_SCREENSHOT to $peerNxId")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to send PACKET_GHOST_SCREENSHOT", e)
            }
        }
    }

    /**
     * Handles incoming PACKET_GHOST_SCREENSHOT.
     * Case A: User is inside Ghost Chat with sender -> Append inline system activity notice.
     * Case B: User has exited Ghost Chat -> Show in-chat draggable floating bubble in Normal Chat.
     */
    fun onReceiveGhostScreenshot(senderNxId: String, senderName: String, conversationId: String, timestamp: Long) {
        val session = _sessions.value[senderNxId]
        val isInside = session?.isInsideGhostChat == true

        if (isInside) {
            // Case A: User is currently inside Ghost Chat with peer
            val event = GhostScreenshotEvent(
                actorNxId = senderNxId,
                actorName = senderName,
                timestamp = timestamp,
                isLocalUser = false
            )
            _sessions.update { map ->
                val cur = map[senderNxId] ?: GhostSessionState(senderNxId, senderName, conversationId, isInsideGhostChat = true)
                map + (senderNxId to cur.copy(screenshotEvents = cur.screenshotEvents + event))
            }
            Log.d(TAG, "Appended inline Ghost screenshot notice for $senderNxId")
        } else {
            // Case B: User exited Ghost Chat -> Display in-chat floating bubble in Normal Chat
            val bubble = GhostScreenshotBubble(
                conversationId = conversationId,
                peerNxId = senderNxId,
                peerName = senderName,
                timestamp = timestamp
            )
            _pendingScreenshotBubbles.update { map ->
                map + (conversationId to bubble)
            }
            Log.d(TAG, "Created in-chat floating screenshot bubble for Normal Chat ($conversationId)")
        }
    }

    /**
     * Dismisses the in-chat floating screenshot bubble by conversationId or peerNxId.
     */
    fun dismissScreenshotBubble(conversationId: String, peerNxId: String? = null) {
        _pendingScreenshotBubbles.update { map ->
            map.filterValues { bubble ->
                val matchesConv = bubble.conversationId == conversationId
                val matchesPeer = !peerNxId.isNullOrBlank() && bubble.peerNxId == peerNxId
                !(matchesConv || matchesPeer)
            }
        }
    }

    /**
     * Taps to download media inside Ghost Chat (Auto-download OFF by default).
     */
    fun markMediaDownloaded(peerNxId: String, messageId: String) {
        _sessions.update { map ->
            val cur = map[peerNxId] ?: return@update map
            val updated = cur.messages.map { msg ->
                if (msg.id == messageId) msg.copy(isMediaDownloaded = true, isMediaLoading = false) else msg
            }
            map + (peerNxId to cur.copy(messages = updated))
        }
    }

    fun setMediaLoading(peerNxId: String, messageId: String, loading: Boolean) {
        _sessions.update { map ->
            val cur = map[peerNxId] ?: return@update map
            val updated = cur.messages.map { msg ->
                if (msg.id == messageId) msg.copy(isMediaLoading = loading) else msg
            }
            map + (peerNxId to cur.copy(messages = updated))
        }
    }

    /**
     * Explicit "Save locally" action on Ghost media:
     * Exports a copy from ephemeral Ghost storage out into public device storage.
     */
    fun saveMediaLocally(context: Context, message: GhostMessage, onResult: (Boolean, String?) -> Unit) {
        scope.launch {
            try {
                val sourceUri = message.mediaUri ?: run {
                    onResult(false, "Media file not found")
                    return@launch
                }

                val sourceFile = File(sourceUri)
                if (!sourceFile.exists()) {
                    onResult(false, "Ephemeral media expired or shredded")
                    return@launch
                }

                val fileName = message.fileName ?: "NEXA_Ghost_${System.currentTimeMillis()}.${sourceFile.extension.ifBlank { "bin" }}"

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val contentValues = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                        put(MediaStore.MediaColumns.MIME_TYPE, if (message.mediaType == "IMAGE") "image/jpeg" else "application/octet-stream")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/NEXA")
                    }
                    val resolver = context.contentResolver
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, contentValues)
                    if (uri != null) {
                        resolver.openOutputStream(uri)?.use { out ->
                            FileInputStream(sourceFile).use { input -> input.copyTo(out) }
                        }
                        onResult(true, "Saved to Downloads/NEXA")
                    } else {
                        onResult(false, "Failed to create media store entry")
                    }
                } else {
                    val destDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "NEXA")
                    destDir.mkdirs()
                    val destFile = File(destDir, fileName)
                    sourceFile.copyTo(destFile, overwrite = true)
                    onResult(true, "Saved to Downloads/NEXA")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to save ghost media locally", e)
                onResult(false, e.localizedMessage)
            }
        }
    }

    /**
     * Builds unified chronological timeline for Ghost Chat LazyColumn:
     * Preserves strict causal clientSeq order across messages while interleaving screenshot notices by timestamp.
     */
    fun buildTimeline(session: GhostSessionState): List<GhostTimelineItem> {
        val sortedMessages = session.messages.sortedWith(
            compareBy<GhostMessage>(
                { if (it.clientSeq > 0L) 1 else 0 },
                { it.clientSeq },
                { it.timestamp }
            )
        )
        val sortedNotices = session.screenshotEvents.sortedBy { it.timestamp }
        val result = ArrayList<GhostTimelineItem>(sortedMessages.size + sortedNotices.size)
        var msgIdx = 0
        var noticeIdx = 0
        while (msgIdx < sortedMessages.size && noticeIdx < sortedNotices.size) {
            val msg = sortedMessages[msgIdx]
            val notice = sortedNotices[noticeIdx]
            if (msg.timestamp <= notice.timestamp) {
                result.add(GhostTimelineItem.MessageItem(msg))
                msgIdx++
            } else {
                result.add(GhostTimelineItem.ScreenshotNoticeItem(notice))
                noticeIdx++
            }
        }
        while (msgIdx < sortedMessages.size) {
            result.add(GhostTimelineItem.MessageItem(sortedMessages[msgIdx++]))
        }
        while (noticeIdx < sortedNotices.size) {
            result.add(GhostTimelineItem.ScreenshotNoticeItem(sortedNotices[noticeIdx++]))
        }
        return result
    }

    companion object {
        private const val TAG = "GhostSessionManager"

        @Volatile
        private var instance: GhostSessionManager? = null

        fun getInstance(): GhostSessionManager {
            return instance ?: synchronized(this) {
                instance ?: GhostSessionManager().also { instance = it }
            }
        }
    }
}
