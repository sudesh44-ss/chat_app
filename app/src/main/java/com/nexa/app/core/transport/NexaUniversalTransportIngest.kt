package com.nexa.app.core.transport

import android.util.Log
import com.nexa.app.core.crypto.AckDigestHelper
import com.nexa.app.core.crypto.Ed25519Signer
import com.nexa.app.core.crypto.EncryptedEnvelope
import com.nexa.app.core.crypto.SenderKeyDistributionMessage
import com.nexa.app.core.group.GroupKeyHex
import com.nexa.app.core.group.GroupMembershipCryptoCoordinator
import com.nexa.app.core.proto.GroupEnvelope
import com.nexa.app.core.proto.GroupEnvelopeCodec
import com.nexa.app.core.proto.GroupEnvelopeKind
import com.nexa.app.core.dtn.BlindTokenGenerator
import com.nexa.app.core.dtn.CustodyState
import com.nexa.app.core.dtn.DtnConstants
import com.nexa.app.core.dtn.DtnEnvelope
import com.nexa.app.core.dtn.PairwiseRoutingTokenGenerator
import com.nexa.app.core.ordering.ChatOutboxQueueManager
import com.nexa.app.core.ordering.IncomingSequenceReorderBuffer
import com.nexa.app.core.ordering.OrderedIncomingItem
import com.nexa.app.data.local.entity.ReorderBufferEntity
import com.nexa.app.core.ghost.GhostSessionManager
import com.nexa.app.core.notification.NexaNotificationDispatcher
import com.nexa.app.core.presence.DefaultPresenceRepository
import com.nexa.app.core.presence.OfflineStatusMode
import com.nexa.app.core.proto.AckStatus
import com.nexa.app.core.proto.CustodyAckPayload
import com.nexa.app.core.proto.CustodyStatus
import com.nexa.app.core.proto.DeliveryAckPayload
import com.nexa.app.core.proto.EncryptedMessagePayload
import com.nexa.app.core.proto.NexaWirePacket
import com.nexa.app.core.proto.PacketType
import com.nexa.app.core.proto.PresenceStatus
import com.nexa.app.core.crypto.DoubleRatchetEngine
import com.nexa.app.core.security.CryptoKeystoreManager
import com.nexa.app.core.security.SecureStorage
import com.nexa.app.data.local.dao.ChatDao
import com.nexa.app.data.local.dao.ContactDao
import com.nexa.app.data.local.dao.getAllContactsList
import com.nexa.app.data.local.dao.DtnEnvelopeDao
import com.nexa.app.data.local.dao.MessageDao
import com.nexa.app.data.local.dao.MessageDedupDao
import com.nexa.app.data.local.dao.MessageTransportDao
import com.nexa.app.data.local.dao.UserDao
import com.nexa.app.data.local.entity.ChatEntity
import com.nexa.app.data.local.entity.DtnEnvelopeEntity
import com.nexa.app.data.local.entity.MessageEntity
import com.nexa.app.data.local.entity.MessageDedupEntity
import com.nexa.app.data.local.entity.MessageTransportEntity
import com.nexa.app.domain.model.MessageStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Universal Inbound Message Ingestion Pipeline.
 *
 * Ingests incoming wire packets across all three NEXA transports:
 * - Internet WebSocket (INTERNET_WS)
 * - Cellular Binary Data SMS Port 8901 (CELLULAR_DATA_SMS)
 * - Offline Delay-Tolerant Networking Mesh (OFFLINE_MESH)
 *
 * Enforces:
 * 1. Wire envelope validation & magic bytes verification.
 * 2. Persistent pre-decryption cross-transport deduplication gate.
 * 3. Double Ratchet AEAD decryption & Poly1305 MAC identity verification.
 * 4. Local encrypted SQLCipher Room DB atomic persistence with original transport metadata.
 * 5. Multi-Hop DTN Store-and-Forward relay custody for un-owned packets.
 * 6. Local privacy-preserving notification dispatch.
 * 7. Delivery ACK generation and cross-transport routing.
 */
class NexaUniversalTransportIngest(
    private val messageDao: MessageDao,
    private val chatDao: ChatDao,
    private val userDao: UserDao,
    private val contactDao: ContactDao?,
    private val secureStorage: SecureStorage? = null,
    private val keystoreManager: CryptoKeystoreManager? = null,
    private val doubleRatchetEngine: DoubleRatchetEngine,
    private val envelopeDao: DtnEnvelopeDao? = null,
    private val notificationDispatcher: NexaNotificationDispatcher? = null,
    private val messageDedupDao: MessageDedupDao? = null,
    private val messageTransportDao: MessageTransportDao? = null,
    private val ackDispatcher: (suspend (NexaWirePacket, TransportMedium) -> Unit)? = null,
    private val incomingReorderBuffer: IncomingSequenceReorderBuffer? = null,
    private val groupCoordinator: GroupMembershipCryptoCoordinator =
        GroupMembershipCryptoCoordinator.getInstance()
) {

    var outboxQueueManager: ChatOutboxQueueManager? = null
    var messageStatusDao: com.nexa.app.data.local.dao.MessageStatusDao? = null
    var fileTransferDao: com.nexa.app.data.local.dao.FileTransferDao? = null
    var r2FallbackPayloadHandler: (suspend (senderNxId: String, payloadJson: String) -> Unit)? = null

    /**
     * Receives decrypted group control payloads (delete-for-everyone, member removed/left, late
     * silent P2P pull). Wired by the app layer to wipe local vault rows / trigger re-downloads.
     */
    var groupEnvelopeHandler: (suspend (GroupEnvelope, ByteArray) -> Unit)? = null

    init {
        incomingReorderBuffer?.registerDefaultCommitHandler(ReorderBufferEntity.TYPE_MESSAGE) { item ->
            if (item is OrderedIncomingItem.MessageItem) {
                commitOrderedMessage(item)
            }
        }
    }

    private val _typingEvents = MutableSharedFlow<Pair<String, Boolean>>(replay = 1, extraBufferCapacity = 64)
    val typingEvents: SharedFlow<Pair<String, Boolean>> = _typingEvents.asSharedFlow()

    private val _typingActivityEvents = MutableSharedFlow<com.nexa.app.core.presence.PeerTypingState>(extraBufferCapacity = 64)
    val typingActivityEvents: SharedFlow<com.nexa.app.core.presence.PeerTypingState> = _typingActivityEvents.asSharedFlow()

    private val _presenceEvents = MutableSharedFlow<Pair<String, Boolean>>(replay = 1, extraBufferCapacity = 64)
    val presenceEvents: SharedFlow<Pair<String, Boolean>> = _presenceEvents.asSharedFlow()

    var peerSyncHandler: (suspend (NexaWirePacket, TransportMedium) -> Unit)? = null

    /** Module 3: receives the peer's SMS provisioning public key (public value only). */
    var smsProvisioningHandler: (suspend (peerNxId: String, peerProvisioningPublicKeyHex: String) -> Unit)? = null

    /**
     * Invoked when an incoming packet fails Double Ratchet AEAD/MAC verification, i.e. the peer's
     * identity key likely changed (reinstall / new device). Wired to the automatic key resync.
     */
    var onDecryptionFailure: (suspend (peerNxId: String) -> Unit)? = null

    /**
     * Ingest a decoded NexaWirePacket from any transport medium.
     */
    suspend fun ingestWirePacket(
        packet: NexaWirePacket,
        medium: TransportMedium
    ): Boolean = withContext(Dispatchers.IO) {
        if (!validatePacket(packet)) {
            Log.w(TAG, "[$medium] Dropped malformed packet with missing packetId or type")
            return@withContext false
        }

        val myNxId = getMyNxId()
        if (!validateRoutingContext(packet, myNxId)) {
            Log.w(TAG, "[$medium] Dropped packet ${packet.packetId}: route validation failed for local recipient $myNxId")
            return@withContext false
        }

        // Blocking Enforcement: Drop incoming packet if sender is blocked by user
        // (Sealed-sender packets omit outer sender identity and enforce blocklist after certificate unseal)
        if (packet.type != PacketType.PACKET_GROUP_SEALED_TEXT &&
            contactDao?.isUserBlocked(packet.senderNxId) == true
        ) {
            Log.d(TAG, "[$medium] Ingestion dropped packet ${packet.packetId}: sender ${packet.senderNxId} is blocked by user")
            return@withContext false
        }

        when (packet.type) {
            PacketType.PACKET_ACK -> handleAckPacket(packet, medium)
            PacketType.PACKET_CUSTODY_ACK -> handleCustodyAckPacket(packet, medium)
            PacketType.PACKET_TYPING -> handleTypingPacket(packet, medium)
            PacketType.PACKET_PRESENCE -> handlePresencePacket(packet, medium)
            PacketType.PACKET_PING -> true
            PacketType.PACKET_MESSAGE -> handleMessagePacket(packet, medium)
            PacketType.PACKET_PEER_SYNC -> handlePeerSyncPacket(packet, medium)
            PacketType.PACKET_GHOST_MSG -> {
                val resolvedConv = chatDao.getChatByParticipant(packet.senderNxId)
                val resolvedContact = contactDao?.getContact(packet.senderNxId)
                val convId = resolvedConv?.conversationId ?: "conv_${packet.senderNxId}"
                val peerName = resolvedContact?.displayName?.takeIf { it.isNotBlank() }
                    ?: resolvedConv?.participantName?.takeIf { it.isNotBlank() }
                    ?: packet.senderNxId
                GhostSessionManager.getInstance().onReceiveGhostMessage(
                    packet = packet,
                    resolvedConversationId = convId,
                    resolvedPeerName = peerName
                )
                true
            }
            PacketType.PACKET_GHOST_TYPING -> {
                GhostSessionManager.getInstance().onReceiveGhostTyping(packet.senderNxId)
                true
            }
            PacketType.PACKET_GHOST_RECEIPT -> {
                GhostSessionManager.getInstance().onReceiveGhostReceipt(packet)
                true
            }
            PacketType.PACKET_GHOST_SCREENSHOT -> {
                val resolvedConv = chatDao.getChatByParticipant(packet.senderNxId)
                val resolvedContact = contactDao?.getContact(packet.senderNxId)
                val convId = resolvedConv?.conversationId ?: "conv_${packet.senderNxId}"
                val peerName = resolvedContact?.displayName?.takeIf { it.isNotBlank() }
                    ?: resolvedConv?.participantName?.takeIf { it.isNotBlank() }
                    ?: packet.senderNxId
                GhostSessionManager.getInstance().onReceiveGhostScreenshot(
                    senderNxId = packet.senderNxId,
                    senderName = peerName,
                    conversationId = convId,
                    timestamp = packet.timestamp
                )
                runCatching {
                    com.nexa.app.NexaApplication.instance.activityNotificationRepository.recordGhostScreenshotAlert(
                        peerNxId = packet.senderNxId,
                        peerName = peerName,
                        isGhost = true
                    )
                }
                true
            }
            PacketType.PACKET_NORMAL_SCREENSHOT -> {
                val notificationsEnabled = runCatching {
                    com.nexa.app.NexaApplication.instance.chatPrivacyPrefs.screenshotNotificationEnabled
                }.getOrDefault(true)
                if (!notificationsEnabled) {
                    Log.d(TAG, "[$medium] Normal screenshot alert suppressed by user privacy toggle")
                    return@withContext true
                }
                val resolvedConv = chatDao.getChatByParticipant(packet.senderNxId)
                val resolvedContact = contactDao?.getContact(packet.senderNxId)
                val convId = resolvedConv?.conversationId ?: "conv_${packet.senderNxId}"
                val peerName = resolvedContact?.displayName?.takeIf { it.isNotBlank() }
                    ?: resolvedConv?.participantName?.takeIf { it.isNotBlank() }
                    ?: packet.senderNxId
                val formattedTime = java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault())
                    .format(java.util.Date(packet.timestamp))
                val noticeText = "📸 $peerName took a screenshot · $formattedTime"
                val sysMsg = MessageEntity(
                    packetId = "normal_ss_${packet.packetId}",
                    conversationId = convId,
                    senderNxId = packet.senderNxId,
                    recipientNxId = packet.recipientNxId,
                    plainTextContent = noticeText,
                    status = MessageStatus.READ.name,
                    timestamp = packet.timestamp,
                    isOutgoing = false,
                    transportType = "INTERNET",
                    messageType = "SYSTEM"
                )
                messageDao.insertMessageIfNotExists(sysMsg)
                runCatching {
                    com.nexa.app.NexaApplication.instance.activityNotificationRepository.recordGhostScreenshotAlert(
                        peerNxId = packet.senderNxId,
                        peerName = peerName,
                        isGhost = false
                    )
                }
                true
            }
            PacketType.PACKET_GROUP_SEALED_TEXT -> handleSealedGroupPacket(packet, medium)
            PacketType.PACKET_GROUP_EXPENSE_SETTLE,
            PacketType.PACKET_GROUP_TASK_TOGGLE,
            PacketType.PACKET_GROUP_CONSENSUS_SIGN -> handleGroupDifferentiatorControlPacket(packet)
            PacketType.PACKET_STATUS_VIEWED_ACK,
            PacketType.PACKET_STATUS_REVOKE -> handleStatusControlPacket(packet)
            else -> {
                Log.d(TAG, "[$medium] Ignored non-chat packet type: ${packet.type}")
                false
            }
        }
    }

    private suspend fun handlePeerSyncPacket(packet: NexaWirePacket, medium: TransportMedium): Boolean {
        return peerSyncHandler?.let {
            it.invoke(packet, medium)
            true
        } ?: false
    }

    /**
     * Ingest raw binary bytes from any transport medium. Automatically detects whether the
     * payload is a DtnEnvelope, a Protobuf NexaWirePacket, or an EncryptedEnvelope.
     */
    suspend fun ingestRawBytes(
        rawBytes: ByteArray,
        medium: TransportMedium
    ): Boolean = withContext(Dispatchers.IO) {
        if (rawBytes.isEmpty()) return@withContext false

        // 1. Check if payload is a sealed DtnEnvelope
        val isNxdtMagic = rawBytes.size >= 4 &&
                rawBytes[0] == 0x4E.toByte() &&
                rawBytes[1] == 0x58.toByte() &&
                rawBytes[2] == 0x44.toByte() &&
                rawBytes[3] == 0x54.toByte()

        if (isNxdtMagic) {
            val dtnEnvelope = DtnEnvelope.deserialize(rawBytes)
            return@withContext if (dtnEnvelope != null) {
                processDtnEnvelope(dtnEnvelope, medium)
            } else {
                Log.w(TAG, "[$medium] Ingestion dropped: Malformed or invalid NXDT envelope")
                false
            }
        }

        val dtnEnvelope = DtnEnvelope.deserialize(rawBytes)
        if (dtnEnvelope != null) {
            return@withContext processDtnEnvelope(dtnEnvelope, medium)
        }

        // 2. Check if payload is a Protobuf NexaWirePacket
        try {
            val wirePacket = NexaWirePacket.decode(rawBytes)
            if (wirePacket.type != null && wirePacket.packetId.isNotBlank()) {
                return@withContext ingestWirePacket(wirePacket, medium)
            }
        } catch (_: Exception) {
            // Not a Protobuf wire packet, attempt next decoder
        }

        // 3. Check if payload is a raw 49-byte overhead EncryptedEnvelope
        val encEnvelope = EncryptedEnvelope.deserialize(rawBytes)
        if (encEnvelope != null) {
            val myNxId = getMyNxId()
            val synthesizedPacket = NexaWirePacket(
                packetId = UUID.randomUUID().toString(),
                type = PacketType.PACKET_MESSAGE,
                senderNxId = "UNKNOWN_PEER",
                recipientNxId = myNxId,
                timestamp = System.currentTimeMillis(),
                message = encEnvelope.toProtobufPayload()
            )
            return@withContext ingestWirePacket(synthesizedPacket, medium)
        }

        Log.w(TAG, "[$medium] Ingestion dropped: Unrecognized wire payload format (${rawBytes.size} bytes)")
        false
    }

    private suspend fun handleAckPacket(packet: NexaWirePacket, medium: TransportMedium): Boolean {
        val ack = packet.ack ?: return false
        val targetPacketId = ack.originalPacketId.substringBefore("::peer::")
        if (targetPacketId.isBlank()) return false

        // Security validation for Delivery & Read ACKs
        if (ack.status == AckStatus.ACK_DEVICE_DELIVERED || ack.status == AckStatus.ACK_DEVICE_READ) {
            val existingMsg = messageDao.getMessageByPacketId(targetPacketId)
            if (existingMsg != null) {
                val isGroupMsg = existingMsg.conversationId.startsWith("GRP-", ignoreCase = true) ||
                    existingMsg.conversationId.startsWith("grp_", ignoreCase = true) ||
                    existingMsg.recipientNxId.startsWith("GRP-", ignoreCase = true) ||
                    existingMsg.recipientNxId.startsWith("grp_", ignoreCase = true)
                // Anti-spoofing: Recipient mismatch check for 1-to-1 chats
                if (!isGroupMsg && ack.recipientNxId.isNotBlank() && ack.recipientNxId != existingMsg.recipientNxId) {
                    Log.e(TAG, "[$medium] SECURITY REJECTION: Delivery ACK recipient mismatch! Expected ${existingMsg.recipientNxId}, got ${ack.recipientNxId}")
                    return false
                }
                // Cryptographic Ed25519 signature verification if signature is present and contact is known
                val signerNxId = if (isGroupMsg && ack.recipientNxId.isNotBlank()) ack.recipientNxId else existingMsg.recipientNxId
                if (ack.signature.isNotEmpty() && contactDao != null) {
                    val contact = contactDao.getContact(signerNxId)
                    if (contact != null && contact.publicKeyHex.length == 64) {
                        val digest = AckDigestHelper.computeDeliveryAckDigest(
                            originalPacketId = ack.originalPacketId,
                            recipientNxId = ack.recipientNxId,
                            deviceId = ack.deviceId,
                            status = ack.status,
                            timestamp = ack.timestamp
                        )
                        if (!Ed25519Signer.verify(digest, ack.signature, hexToBytes(contact.publicKeyHex))) {
                            Log.e(TAG, "[$medium] SECURITY REJECTION: Delivery ACK digital signature verification failed for $targetPacketId")
                            return false
                        }
                    }
                }
            }
        }

        val newStatus = when (ack.status) {
            AckStatus.ACK_SERVER_RECEIVED -> MessageStatus.SENT
            AckStatus.ACK_DEVICE_DELIVERED -> MessageStatus.DELIVERED
            AckStatus.ACK_DEVICE_READ -> MessageStatus.READ
            AckStatus.ACK_UNKNOWN -> return false
        }

        val targetRank = MessageStatus.monotonicRank(newStatus)
        if (targetPacketId.startsWith("transfer_")) {
            val transferId = targetPacketId.removePrefix("transfer_").toLongOrNull()
            if (transferId != null) {
                fileTransferDao?.updateTransferStatusMonotonic(transferId, newStatus.name, targetRank)
            }
        } else {
            messageDao.updateMessageStatusMonotonic(targetPacketId, newStatus.name, targetRank)
        }
        if (ack.status == AckStatus.ACK_DEVICE_DELIVERED || ack.status == AckStatus.ACK_DEVICE_READ) {
            val statusDao = messageStatusDao
            if (statusDao != null) {
                val existingMsg = messageDao.getMessageByPacketId(targetPacketId)
                val peerId = ack.recipientNxId.ifBlank { existingMsg?.recipientNxId.orEmpty() }
                if (peerId.isNotBlank()) {
                    val ackTs = if (ack.timestamp > 0L) ack.timestamp else System.currentTimeMillis()
                    val current = statusDao.getReceipt(targetPacketId, peerId)
                    if (current == null) {
                        statusDao.upsertReceipt(
                            com.nexa.app.data.local.entity.MessageStatusEntity(
                                messageId = targetPacketId,
                                userNxId = peerId,
                                deliveredAt = ackTs,
                                readAt = if (ack.status == AckStatus.ACK_DEVICE_READ) ackTs else null
                            )
                        )
                    } else {
                        if (current.deliveredAt == null) {
                            statusDao.markDelivered(targetPacketId, peerId, ackTs)
                        }
                        if (ack.status == AckStatus.ACK_DEVICE_READ && current.readAt == null) {
                            statusDao.markRead(targetPacketId, peerId, ackTs)
                        }
                    }
                }
            }
        }
        if (newStatus != com.nexa.app.domain.model.MessageStatus.PENDING) {
            outboxQueueManager?.notifyServerAck(targetPacketId)
        }
        Log.d(TAG, "[$medium] Updated message $targetPacketId status to $newStatus via validated Delivery ACK")
        return true
    }

    private suspend fun handleCustodyAckPacket(packet: NexaWirePacket, medium: TransportMedium): Boolean {
        val custodyAck = packet.custodyAck ?: return false
        val targetPacketId = custodyAck.originalPacketId
        if (targetPacketId.isBlank()) return false

        // Validate digital signature if contact is known
        if (custodyAck.signature.isNotEmpty() && contactDao != null) {
            val contact = contactDao.getContact(custodyAck.custodianNxId)
            if (contact != null && contact.publicKeyHex.length == 64) {
                val digest = AckDigestHelper.computeCustodyAckDigest(
                    originalPacketId = custodyAck.originalPacketId,
                    custodianNxId = custodyAck.custodianNxId,
                    status = custodyAck.status,
                    timestamp = custodyAck.timestamp
                )
                if (!Ed25519Signer.verify(digest, custodyAck.signature, hexToBytes(contact.publicKeyHex))) {
                    Log.e(TAG, "[$medium] SECURITY REJECTION: Custody ACK signature verification failed from ${custodyAck.custodianNxId}")
                    return false
                }
            }
        }

        // 1. Author's outgoing message custody update
        val outgoingMsg = messageDao.getMessageByPacketId(targetPacketId)
        if (outgoingMsg != null && outgoingMsg.isOutgoing) {
            // Relayed through intermediate custody: MUST NEVER mark as DELIVERED!
            if (outgoingMsg.status == MessageStatus.CREATED.name ||
                outgoingMsg.status == MessageStatus.PENDING.name ||
                outgoingMsg.status == MessageStatus.QUEUED.name ||
                outgoingMsg.status == MessageStatus.SENT.name
            ) {
                messageDao.updateMessageStatus(targetPacketId, MessageStatus.RELAYED.name)
                Log.i(TAG, "[$medium] Outgoing message $targetPacketId custody accepted by ${custodyAck.custodianNxId}. Delivery state: RELAYED")
            }
        }

        // 2. Intermediate relay node custody transfer update
        if (envelopeDao != null) {
            val heldEnvelope = envelopeDao.getEnvelopeById(targetPacketId)
            if (heldEnvelope != null) {
                if (custodyAck.status == CustodyStatus.CUSTODY_ACCEPTED || custodyAck.status == CustodyStatus.CUSTODY_TRANSFERRED) {
                    envelopeDao.markCustodyTransferred(
                        envelopeIdHex = targetPacketId,
                        custodyState = CustodyState.CUSTODY_TRANSFERRED.name,
                        nextHopNodeId = custodyAck.custodianNxId,
                        transferredAt = System.currentTimeMillis()
                    )
                    Log.i(TAG, "[$medium] Custody successfully transferred for DTN envelope $targetPacketId to downstream custodian ${custodyAck.custodianNxId}")
                }
            }
        }

        return true
    }

    private suspend fun handleTypingPacket(packet: NexaWirePacket, medium: TransportMedium): Boolean {
        packet.typing?.let { t ->
            val action = t.resolvedAction
            val isGrp = packet.groupId.isNotBlank() || t.isGroup ||
                t.conversationId.startsWith("GRP-", ignoreCase = true) ||
                packet.recipientNxId.startsWith("GRP-", ignoreCase = true)
            val myNxId = getMyNxId()
            val resolvedConvId = t.conversationId.ifBlank {
                if (isGrp) packet.groupId.ifBlank { packet.recipientNxId }
                else deriveConversationId(myNxId, packet.senderNxId)
            }
            val senderId = packet.senderNxId.ifBlank { if (isGrp) "ANON_ADMIN" else "" }
            if (resolvedConvId.isNotBlank() && senderId.isNotBlank()) {
                DefaultPresenceRepository.getInstance().updateConversationTypingState(
                    conversationId = resolvedConvId,
                    senderNxId = senderId,
                    senderDisplayName = t.senderDisplayName,
                    action = action,
                    isGroup = isGrp
                )
                _typingActivityEvents.tryEmit(
                    com.nexa.app.core.presence.PeerTypingState(
                        conversationId = resolvedConvId,
                        senderNxId = senderId,
                        senderDisplayName = t.senderDisplayName,
                        action = action,
                        isGroup = isGrp
                    )
                )
                _typingEvents.tryEmit(Pair(resolvedConvId, action.isActive))
            }
        }
        return true
    }

    private fun handlePresencePacket(packet: NexaWirePacket, medium: TransportMedium): Boolean {
        val pr = packet.presence ?: return false
        val targetPeer = pr.nxId.takeIf { it.isNotBlank() } ?: packet.senderNxId
        val isOnline = pr.status == PresenceStatus.PRESENCE_ONLINE
        val isHidden = pr.status == PresenceStatus.PRESENCE_HIDDEN
        val offlineMode = OfflineStatusMode.fromWireValue(pr.offlineMode)
        val repo = DefaultPresenceRepository.getInstance()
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
            }
        }
        _presenceEvents.tryEmit(Pair(targetPeer, isOnline))
        return true
    }

    private suspend fun handleMessagePacket(
        packet: NexaWirePacket,
        medium: TransportMedium
    ): Boolean {
        val myNxId = getMyNxId()
        val senderNxId = packet.senderNxId
        val canonicalPacketId = packet.packetId.substringBefore("::peer::")
        val payload = packet.message ?: run {
            Log.w(TAG, "[$medium] Dropped PACKET_MESSAGE with null message payload")
            return false
        }

        // Sender-key group packets are addressed to the group id, so their canonical conversation is
        // the group itself (not a synthetic pairwise id).
        val senderKeyEnvelope: GroupEnvelope? =
            if (packet.groupId.isNotBlank() && GroupEnvelopeCodec.isGroupEnvelope(packet)) {
                GroupEnvelopeCodec.fromWirePacket(packet)
            } else {
                null
            }
        val conversationId = if (senderKeyEnvelope != null) {
            packet.groupId
        } else {
            deriveConversationId(myNxId, senderNxId)
        }
        val payloadHash = computePayloadSha256(payload)

        // --- 1. Persistent Cross-Transport Deduplication & Conflict Gatekeeper ---
        val existingDedup = messageDedupDao?.getDedupEntry(canonicalPacketId)
        if (existingDedup != null) {
            // Check conflict: same packetId, different sender or altered payload hash
            if (existingDedup.senderNxId != senderNxId || existingDedup.payloadHashHex != payloadHash) {
                Log.e(
                    TAG,
                    "[$medium] SECURITY ALERT: Packet collision/conflict detected for packet $canonicalPacketId! Existing (sender=${existingDedup.senderNxId}, hash=${existingDedup.payloadHashHex}) vs incoming (sender=$senderNxId, hash=$payloadHash). Rejecting packet."
                )
                messageDedupDao.updateStatus(canonicalPacketId, MessageDedupEntity.STATUS_CONFLICT)
                return false
            }

            // Valid duplicate: record transport observation
            messageTransportDao?.recordObservation(
                MessageTransportEntity(
                    packetId = canonicalPacketId,
                    transportMedium = medium.name,
                    observedAt = System.currentTimeMillis()
                )
            )

            Log.i(
                TAG,
                "[$medium] Deduplication Gatekeeper: Suppressed duplicate packet $canonicalPacketId (first seen via ${existingDedup.firstTransport})"
            )

            // If already processed, ensure delivery ACK is sent (idempotent ACK) but suppress decryption and UI notification
            if (existingDedup.status == MessageDedupEntity.STATUS_PROCESSED) {
                val deliveryAck = createSignedDeliveryAck(canonicalPacketId, senderNxId)
                ackDispatcher?.invoke(deliveryAck, medium)
            }
            return true
        }

        // Legacy fallback check in messageDao
        val existing = messageDao.getMessageByPacketId(canonicalPacketId)
        if (existing != null) {
            Log.i(
                TAG,
                "[$medium] Deduplication Gatekeeper: Suppressed duplicate packet $canonicalPacketId (already stored via ${existing.transportType})"
            )
            return true
        }

        // --- 2. Atomic Reservation in message_dedup_index ---
        val reservation = MessageDedupEntity(
            packetId = canonicalPacketId,
            senderNxId = senderNxId,
            recipientNxId = myNxId,
            conversationId = conversationId,
            payloadHashHex = payloadHash,
            firstObservedAt = System.currentTimeMillis(),
            firstTransport = medium.name,
            status = MessageDedupEntity.STATUS_RESERVED
        )
        val insertResult = messageDedupDao?.insertDedupEntry(reservation) ?: 1L
        if (insertResult == -1L) {
            // Concurrent race won by another thread; record observation and return
            messageTransportDao?.recordObservation(
                MessageTransportEntity(
                    packetId = canonicalPacketId,
                    transportMedium = medium.name,
                    observedAt = System.currentTimeMillis()
                )
            )
            return true
        }

        // Record initial transport observation
        messageTransportDao?.recordObservation(
            MessageTransportEntity(
                packetId = canonicalPacketId,
                transportMedium = medium.name,
                observedAt = System.currentTimeMillis()
            )
        )

        // --- 3. AEAD Decryption: sender-key group envelope OR pairwise Double Ratchet ---
        var decryptedBytes: ByteArray? = null
        if (senderKeyEnvelope != null) {
            // One sender-key ciphertext is fanned out to every member; each member decrypts it with
            // the sender's distributed chain key and verifies the Ed25519 signature inside decrypt().
            decryptedBytes = groupCoordinator.decrypt(senderKeyEnvelope.ciphertext)
            if (decryptedBytes == null) {
                Log.w(
                    TAG,
                    "[$medium] Sender-key group decryption failed for packet $canonicalPacketId " +
                        "from $senderNxId (group=${packet.groupId}, epoch=${senderKeyEnvelope.ciphertext.epoch})"
                )
            }
        } else {
            val envelope = EncryptedEnvelope.fromProtobufPayload(payload)
            decryptedBytes = doubleRatchetEngine.ratchetDecrypt(senderNxId, envelope)

            if (decryptedBytes == null) {
                Log.w(TAG, "[$medium] Double Ratchet decryption failed for packet $canonicalPacketId from $senderNxId")
                // MAC failure usually means the peer reinstalled / rotated keys: heal the session now.
                runCatching { onDecryptionFailure?.invoke(senderNxId) }
                // Instant recovery: the resync may have just re-initialised the ratchet — retry this
                // packet once before surfacing "[Verification Failed]" to the user.
                decryptedBytes = runCatching { doubleRatchetEngine.ratchetDecrypt(senderNxId, envelope) }.getOrNull()
                if (decryptedBytes != null) {
                    Log.i(TAG, "[$medium] Message $canonicalPacketId decrypted after key resync (peer key rotated)")
                }
            }
        }

        val decryptedText = if (decryptedBytes != null) {
            String(decryptedBytes, StandardCharsets.UTF_8)
        } else {
            "[Encrypted Message - Verification Failed]"
        }

        // --- 3b. Sender-key control envelopes (revoke / membership) ---
        if (senderKeyEnvelope != null &&
            senderKeyEnvelope.kind != GroupEnvelopeKind.TEXT &&
            senderKeyEnvelope.kind != GroupEnvelopeKind.MEDIA_CARD
        ) {
            if (decryptedBytes != null) {
                runCatching { groupEnvelopeHandler?.invoke(senderKeyEnvelope, decryptedBytes) }
            }
            messageDedupDao?.updateStatus(canonicalPacketId, MessageDedupEntity.STATUS_PROCESSED)
            return true
        }

        // --- 4. Remote Control Packets (PIN, PROFILE_UPDATE) ---
        if (decryptedBytes != null) {
            if (decryptedText.startsWith("{") &&
                decryptedText.contains("\"type\":\"GROUP_SENDER_KEY_DIST\"")
            ) {
                handleGroupSenderKeyDistribution(senderNxId, decryptedText)
                messageDedupDao?.updateStatus(canonicalPacketId, MessageDedupEntity.STATUS_PROCESSED)
                return true
            }
            if (decryptedText.startsWith("{") &&
                (decryptedText.contains("\"type\":\"PIN_MESSAGE\"") || decryptedText.contains("\"type\":\"UNPIN_MESSAGE\""))
            ) {
                handlePinControlPacket(decryptedText)
                messageDedupDao?.updateStatus(canonicalPacketId, MessageDedupEntity.STATUS_PROCESSED)
                return true
            }
            if (decryptedText.startsWith("{") && decryptedText.contains("\"type\":\"PROFILE_UPDATE\"")) {
                handleProfileUpdateControlPacket(decryptedText)
                messageDedupDao?.updateStatus(canonicalPacketId, MessageDedupEntity.STATUS_PROCESSED)
                return true
            }
            if (decryptedText.startsWith("{") &&
                decryptedText.contains("\"type\":\"${com.nexa.app.core.sms.SmsProvisioningProtocol.CONTROL_TYPE}\"")
            ) {
                handleSmsProvisioningPacket(senderNxId, decryptedText)
                messageDedupDao?.updateStatus(canonicalPacketId, MessageDedupEntity.STATUS_PROCESSED)
                return true
            }
            if (decryptedText.startsWith("{") &&
                decryptedText.contains("\"type\":\"R2_MEDIA_FALLBACK\"")
            ) {
                r2FallbackPayloadHandler?.invoke(senderNxId, decryptedText)
                messageDedupDao?.updateStatus(canonicalPacketId, MessageDedupEntity.STATUS_PROCESSED)
                return true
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
            com.nexa.app.domain.model.MessageType.VOICE -> "🎤 Voice note"
            com.nexa.app.domain.model.MessageType.AUDIO -> "🎵 Audio"
            else -> parsedMessage.plainText
        }

        val orderedItem = OrderedIncomingItem.MessageItem(
            conversationId = effectiveConversationId,
            senderNxId = senderNxId,
            packetId = canonicalPacketId,
            recipientNxId = myNxId,
            plainTextContent = parsedMessage.plainText,
            status = messageStatus.name,
            timestamp = packet.timestamp,
            transportType = medium.toDomainTransportType().name,
            replyToMessageId = parsedMessage.replyToMessageId,
            replyToSenderNxId = parsedMessage.replyToSenderNxId,
            replyToSnippet = parsedMessage.replyToSnippet,
            messageType = parsedMessage.messageType.name,
            clientSeq = parsedMessage.clientSeq,
            prevMessageId = parsedMessage.prevMessageId,
            displaySummaryText = displaySummaryText,
            shouldNotifyAndAck = (decryptedBytes != null),
            transportMediumName = medium.name,
            isForwarded = parsedMessage.isForwarded
        )

        val reorderBuffer = incomingReorderBuffer
        if (reorderBuffer != null && orderedItem.clientSeq > 0L) {
            reorderBuffer.submit(orderedItem) { readyItem ->
                if (readyItem is OrderedIncomingItem.MessageItem) {
                    commitOrderedMessage(readyItem)
                }
            }
        } else {
            commitOrderedMessage(orderedItem)
        }
        return true
    }

    private suspend fun commitOrderedMessage(item: OrderedIncomingItem.MessageItem) {
        // --- 5. Atomic Local Persistence with Inbound Transport Metadata ---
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
        messageDao.insertMessageIfNotExists(messageEntity)

        // Update reservation to PROCESSED
        messageDedupDao?.updateStatus(item.packetId, MessageDedupEntity.STATUS_PROCESSED)

        // --- 6. Upsert Chat Conversation preserving pin/archive/mute metadata ---
        val existingChat = chatDao.getChatById(item.conversationId)
        val unread = (existingChat?.unreadCount ?: 0) + 1
        val updated = chatDao.updateLastMessage(
            conversationId = item.conversationId,
            text = item.displaySummaryText,
            timestamp = item.timestamp,
            lastMessageId = item.packetId,
            lastSenderNxId = item.senderNxId
        )
        if (updated > 0) {
            chatDao.incrementUnread(item.conversationId)
        } else {
            val isGroupConv = item.conversationId.startsWith("GRP-", ignoreCase = true) ||
                item.conversationId.startsWith("grp_", ignoreCase = true)
            val resolvedPeerContact = if (!isGroupConv) contactDao?.getContact(item.senderNxId) else null
            val resolvedPeerName = when {
                isGroupConv -> existingChat?.participantName?.takeIf { it.isNotBlank() } ?: item.conversationId
                else -> resolvedPeerContact?.effectiveDisplayName
                    ?.takeIf { it.isNotBlank() && !it.equals(item.senderNxId, ignoreCase = true) }
                    ?: existingChat?.participantName?.takeIf { it.isNotBlank() && !it.equals(item.senderNxId, ignoreCase = true) }
                    ?: item.senderNxId
            }
            chatDao.upsertChat(
                ChatEntity(
                    conversationId = item.conversationId,
                    participantNxId = if (isGroupConv) item.conversationId else item.senderNxId,
                    participantName = resolvedPeerName,
                    chatType = if (isGroupConv) "GROUP" else "DIRECT",
                    title = if (isGroupConv) (existingChat?.title ?: item.conversationId) else null,
                    lastMessageText = item.displaySummaryText,
                    lastMessageTimestamp = item.timestamp,
                    lastMessageId = item.packetId,
                    lastMessageSenderNxId = item.senderNxId,
                    unreadCount = unread
                )
            )
        }

        // --- 7. Privacy-Preserving Local Notification (respects mute status) ---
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

            val medium = runCatching { TransportMedium.valueOf(item.transportMediumName) }.getOrDefault(TransportMedium.INTERNET_WS)
            if (medium == TransportMedium.OFFLINE_MESH) {
                notificationDispatcher?.postMeshMessageSound(item.packetId)
            }
        }

        // --- 8. Dispatch Authenticated Delivery ACK (ACK_DEVICE_DELIVERED) even when chat is muted ---
        if (item.shouldNotifyAndAck) {
            val medium = runCatching { TransportMedium.valueOf(item.transportMediumName) }.getOrDefault(TransportMedium.INTERNET_WS)
            val deliveryAck = createSignedDeliveryAck(item.packetId, item.senderNxId)
            ackDispatcher?.invoke(deliveryAck, medium)
        }
    }

    private fun computePayloadSha256(payload: EncryptedMessagePayload): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        if (payload.ciphertext.isNotEmpty()) md.update(payload.ciphertext)
        if (payload.authTag.isNotEmpty()) md.update(payload.authTag)
        if (payload.aeadNonce.isNotEmpty()) md.update(payload.aeadNonce)
        payload.header?.let { h ->
            if (h.ratchetPublicKey.isNotEmpty()) md.update(h.ratchetPublicKey)
            if (h.sessionId.isNotEmpty()) md.update(h.sessionId.toByteArray(StandardCharsets.UTF_8))
        }
        return bytesToHex(md.digest())
    }

    private suspend fun processDtnEnvelope(
        envelope: DtnEnvelope,
        medium: TransportMedium
    ): Boolean {
        val nowSec = System.currentTimeMillis() / 1000L
        if (envelope.hopLimit <= 0) {
            Log.d(TAG, "[$medium] Dropped DTN envelope [${envelope.envelopeIdHex.take(8)}]: Hop limit reached zero")
            return false
        }
        if (envelope.expiresAtEpochSec <= nowSec) {
            Log.d(TAG, "[$medium] Dropped DTN envelope [${envelope.envelopeIdHex.take(8)}]: TTL expired")
            return false
        }

        // Cryptographic integrity check: Reject invalid or tampered NXDT envelopes
        if (envelope.protocolVersion == DtnConstants.PROTOCOL_VERSION_1 && !envelope.verifySignature()) {
            Log.w(TAG, "[$medium] Dropped DTN envelope [${envelope.envelopeIdHex.take(8)}]: Cryptographic signature verification failed")
            return false
        }

        val isForMe = isEnvelopeDestinedForMe(envelope)
        return if (isForMe) {
            Log.i(TAG, "[$medium] DTN Envelope [${envelope.envelopeIdHex.take(8)}] matched local Blind Token! Ingesting...")
            val result = ingestRawBytes(envelope.encryptedPayload, TransportMedium.OFFLINE_MESH)
            envelopeDao?.deleteEnvelope(envelope.envelopeIdHex)
            result
        } else {
            // Not for me -> Store in DTN vault for multi-hop store-and-forward relay custody
            if (envelopeDao != null) {
                val decrementedEnvelope = envelope.withDecrementedHop(nowSec)
                if (decrementedEnvelope == null) {
                    Log.d(TAG, "[$medium] Dropped DTN envelope [${envelope.envelopeIdHex.take(8)}]: Hop limit exhausted or invalid")
                    return false
                }
                val entity = DtnEnvelopeEntity(
                    envelopeIdHex = decrementedEnvelope.envelopeIdHex,
                    blindTokenHex = decrementedEnvelope.blindTokenHex,
                    hopLimit = decrementedEnvelope.hopLimit.toInt(),
                    rawEnvelopeBytes = decrementedEnvelope.serialize(),
                    expiresAtEpochSec = decrementedEnvelope.expiresAtEpochSec,
                    custodyState = CustodyState.CUSTODY_ACCEPTED.name,
                    custodianNodeId = getMyNxId()
                )
                val rowId = envelopeDao.insertEnvelope(entity)
                if (rowId > 0) {
                    Log.i(
                        TAG,
                        "[$medium] Mule Custody: Stored DTN envelope [${decrementedEnvelope.envelopeIdHex.take(8)}] with remaining hops: ${decrementedEnvelope.hopLimit}"
                    )
                    // Persisted successfully: Send signed Custody ACK to relaying peer
                    val custodyAck = createSignedCustodyAck(decrementedEnvelope.envelopeIdHex, CustodyStatus.CUSTODY_ACCEPTED)
                    ackDispatcher?.invoke(custodyAck, medium)
                    return true
                } else {
                    Log.w(
                        TAG,
                        "[$medium] Mule Custody: Persistence failed for DTN envelope [${decrementedEnvelope.envelopeIdHex.take(8)}]. Withholding Custody ACK."
                    )
                    return false
                }
            }
            true
        }
    }

    private suspend fun createSignedDeliveryAck(targetPacketId: String, senderNxId: String): NexaWirePacket {
        val myNxId = getMyNxId()
        val now = System.currentTimeMillis()
        val deviceId = secureStorage?.getDeviceId() ?: "DEV-LOCAL"
        val digest = AckDigestHelper.computeDeliveryAckDigest(
            originalPacketId = targetPacketId,
            recipientNxId = myNxId,
            deviceId = deviceId,
            status = AckStatus.ACK_DEVICE_DELIVERED,
            timestamp = now
        )
        val signature = if (keystoreManager != null && secureStorage != null) {
            try {
                val idKeyPair = keystoreManager.getOrCreateIdentityKeyPair(secureStorage)
                keystoreManager.withDecryptedPrivateKey(idKeyPair) { rawPriv ->
                    Ed25519Signer.sign(digest, rawPriv)
                }
            } catch (_: Exception) {
                ByteArray(0)
            }
        } else ByteArray(0)

        return NexaWirePacket(
            packetId = UUID.randomUUID().toString(),
            type = PacketType.PACKET_ACK,
            senderNxId = myNxId,
            recipientNxId = senderNxId,
            timestamp = now,
            ack = DeliveryAckPayload(
                originalPacketId = targetPacketId,
                status = AckStatus.ACK_DEVICE_DELIVERED,
                recipientNxId = myNxId,
                deviceId = deviceId,
                timestamp = now,
                signature = signature
            )
        )
    }

    private suspend fun createSignedCustodyAck(originalEnvelopeId: String, status: CustodyStatus): NexaWirePacket {
        val myNxId = getMyNxId()
        val now = System.currentTimeMillis()
        val digest = AckDigestHelper.computeCustodyAckDigest(
            originalPacketId = originalEnvelopeId,
            custodianNxId = myNxId,
            status = status,
            timestamp = now
        )
        val signature = if (keystoreManager != null && secureStorage != null) {
            try {
                val idKeyPair = keystoreManager.getOrCreateIdentityKeyPair(secureStorage)
                keystoreManager.withDecryptedPrivateKey(idKeyPair) { rawPriv ->
                    Ed25519Signer.sign(digest, rawPriv)
                }
            } catch (_: Exception) {
                ByteArray(0)
            }
        } else ByteArray(0)

        return NexaWirePacket(
            packetId = UUID.randomUUID().toString(),
            type = PacketType.PACKET_CUSTODY_ACK,
            senderNxId = myNxId,
            recipientNxId = "PEER",
            timestamp = now,
            custodyAck = CustodyAckPayload(
                originalPacketId = originalEnvelopeId,
                custodianNxId = myNxId,
                status = status,
                timestamp = now,
                signature = signature
            )
        )
    }

    private suspend fun isEnvelopeDestinedForMe(envelope: DtnEnvelope): Boolean {
        val user = userDao.getLocalProfile() ?: return false
        val myNxId = user.nxId
        val blindToken = envelope.blindToken
        val nowSec = System.currentTimeMillis() / 1000L

        // 1. Check Pairwise Rotating Routing Tokens (Phase C)
        if (contactDao != null && keystoreManager != null && secureStorage != null) {
            try {
                val dhKeys = keystoreManager.getOrCreateDhIdentityKeyPair(secureStorage)
                val myPriv = keystoreManager.decryptWithMasterKey(dhKeys.iv, dhKeys.encryptedPrivateKey)
                val contacts = contactDao.getAllContactsList()
                for (contact in contacts) {
                    if (contact.publicKeyHex.length == 64) {
                        val contactPub = hexToBytes(contact.publicKeyHex)
                        val pairwiseSecret = PairwiseRoutingTokenGenerator.derivePairwiseDhSecret(myPriv, contactPub)
                        val routingKey = PairwiseRoutingTokenGenerator.deriveRoutingKey(pairwiseSecret, contact.nxId, myNxId)
                        val inWindow = PairwiseRoutingTokenGenerator.isTokenInWindowForEnvelope(
                            candidateToken = blindToken,
                            routingKey = routingKey,
                            createdAtEpochSec = envelope.createdAtEpochSec,
                            expiresAtEpochSec = envelope.expiresAtEpochSec,
                            nowSec = nowSec
                        )
                        if (inWindow) {
                            java.util.Arrays.fill(pairwiseSecret, 0.toByte())
                            java.util.Arrays.fill(myPriv, 0.toByte())

                            // Authenticate Sender Identity (Phase B Security Enforcement)
                            if (envelope.protocolVersion == DtnConstants.PROTOCOL_VERSION_1) {
                                val senderPub = envelope.senderPublicKey
                                if (senderPub == null || senderPub.size != 32) {
                                    Log.w(TAG, "Security Rejection: Inbound NXDT envelope missing senderPublicKey")
                                    return false
                                }
                                if (!bytesToHex(senderPub).equals(contact.publicKeyHex, ignoreCase = true)) {
                                    Log.e(
                                        TAG,
                                        "SECURITY ALERT: Inbound envelope sender key mismatch! Claimed routing peer: ${contact.nxId}. Dropping spoofed envelope."
                                    )
                                    return false
                                }
                            }
                            return true
                        }
                        java.util.Arrays.fill(pairwiseSecret, 0.toByte())
                    }
                }
                java.util.Arrays.fill(myPriv, 0.toByte())
            } catch (e: Exception) {
                Log.w(TAG, "Error checking pairwise routing tokens in ingest: ${e.message}")
            }
        }

        // 2. Legacy fallback
        val pkHex = user.publicKeyHex
        if (pkHex.isNotBlank()) {
            val pkBytes = hexToBytes(pkHex)
            val currentDay = BlindTokenGenerator.currentEpochDay()
            val todayToken = BlindTokenGenerator.generateToken(pkBytes, currentDay)
            val yesterdayToken = BlindTokenGenerator.generateToken(pkBytes, currentDay - 1)
            if (blindToken.contentEquals(todayToken) || blindToken.contentEquals(yesterdayToken)) {
                return true
            }
        }

        return false
    }

    private fun bytesToHex(bytes: ByteArray): String {
        val hexChars = "0123456789abcdef"
        val result = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val i = b.toInt() and 0xFF
            result.append(hexChars[i ushr 4])
            result.append(hexChars[i and 0x0F])
        }
        return result.toString()
    }

    private suspend fun handlePinControlPacket(jsonString: String) {
        try {
            val json = JSONObject(jsonString)
            when (json.optString("type")) {
                "PIN_MESSAGE" -> {
                    val targetMessageId = json.getString("targetMessageId")
                    val expiresAtRaw = json.optLong("expiresAt", -1L)
                    val expiresAt = if (expiresAtRaw > 0L) expiresAtRaw else null
                    val pinnedAt = json.optLong("pinnedAt", System.currentTimeMillis())
                    messageDao.updatePinStatus(
                        targetMessageId,
                        isPinned = true,
                        pinnedExpiresAt = expiresAt,
                        pinnedAt = pinnedAt
                    )
                    Log.d(TAG, "Processed remote PIN_MESSAGE for message $targetMessageId")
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

    /**
     * Independent SMS session provisioning: stores only the peer's public provisioning key.
     * The sender is the authenticated E2EE peer, never a client-supplied identifier.
     */
    private suspend fun handleSmsProvisioningPacket(senderNxId: String, jsonString: String) {
        try {
            val json = JSONObject(jsonString)
            if (json.optInt("v", 0) != com.nexa.app.core.sms.SmsProvisioningProtocol.VERSION) {
                Log.w(TAG, "Ignored unsupported SMS provisioning version")
                return
            }
            val addressedTo = json.optString("peer")
            if (addressedTo.isNotBlank() && addressedTo != getMyNxId()) {
                Log.w(TAG, "Ignored SMS provisioning packet addressed to another account")
                return
            }
            val publicKeyHex = json.optString("pub")
            if (publicKeyHex.length != 64) {
                Log.w(TAG, "Ignored malformed SMS provisioning public key")
                return
            }
            smsProvisioningHandler?.invoke(senderNxId, publicKeyHex)
            Log.d(TAG, "Stored SMS provisioning key for authenticated peer $senderNxId")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse SMS provisioning packet: ${e.javaClass.simpleName}")
        }
    }

    private suspend fun handleProfileUpdateControlPacket(jsonString: String) {
        try {
            val json = JSONObject(jsonString)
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

    /**
     * Accepts a pairwise sender-key distribution control payload. The sender identity is taken from
     * the authenticated wire packet, never from the JSON body, so a member cannot impersonate another.
     */
    private fun handleGroupSenderKeyDistribution(senderNxId: String, payloadJson: String) {
        try {
            val json = JSONObject(payloadJson)
            val groupId = json.optString("groupId").ifBlank { json.optString("group_id") }
            val epoch = json.optLong("epoch", -1L)
            val iteration = json.optInt("iteration", 0)
            val chainKey = GroupKeyHex.decode(json.optString("chainKey"))
            val signingPublicKey = GroupKeyHex.decode(json.optString("signingPublicKey"))
            if (groupId.isBlank() || epoch < 0L || chainKey == null || signingPublicKey == null) {
                Log.w(TAG, "Ignored malformed GROUP_SENDER_KEY_DIST from $senderNxId")
                return
            }
            val accepted = groupCoordinator.acceptDistribution(
                SenderKeyDistributionMessage(
                    groupId = groupId,
                    senderNxId = senderNxId,
                    epoch = epoch,
                    iteration = iteration,
                    chainKey = chainKey,
                    signingPublicKey = signingPublicKey
                )
            )
            Log.d(TAG, "GROUP_SENDER_KEY_DIST from $senderNxId for $groupId epoch=$epoch accepted=$accepted")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse GROUP_SENDER_KEY_DIST: ${e.message}")
        }
    }

    private suspend fun handleGroupDifferentiatorControlPacket(packet: NexaWirePacket): Boolean {
        val raw = packet.message?.ciphertext ?: return false
        val json = runCatching { JSONObject(String(raw, StandardCharsets.UTF_8)) }.getOrNull() ?: return false
        val app = runCatching { com.nexa.app.NexaApplication.instance }.getOrNull() ?: return false
        when (packet.type) {
            PacketType.PACKET_GROUP_EXPENSE_SETTLE -> {
                val expenseId = json.optString("expense_id")
                val nxId = json.optString("nx_id").ifBlank { packet.senderNxId }
                val paid = json.optBoolean("paid", true)
                if (expenseId.isNotBlank() && nxId.isNotBlank()) {
                    app.groupExpenseLedger.markPaid(expenseId, nxId, paid)
                }
            }
            PacketType.PACKET_GROUP_TASK_TOGGLE -> {
                val checklistId = json.optString("checklist_id")
                val taskId = json.optString("task_id")
                val action = json.optString("action", "TOGGLE")
                val actor = json.optString("actor_nx_id").ifBlank { packet.senderNxId }
                if (checklistId.isBlank() || taskId.isBlank()) return false
                if (app.groupChecklistStore.get(checklistId) == null) {
                    app.groupChecklistStore.create(checklistId, json.optString("title", "Group Checklist"))
                }
                when (action) {
                    "ADD" -> app.groupChecklistStore.addTask(checklistId, taskId, json.optString("text"), actor)
                    "CLAIM" -> app.groupChecklistStore.claimTask(checklistId, taskId, actor)
                    else -> app.groupChecklistStore.toggleTask(checklistId, taskId, json.optBoolean("done", true), actor)
                }
            }
            PacketType.PACKET_GROUP_CONSENSUS_SIGN -> {
                val proposalId = json.optString("proposal_id")
                val signer = json.optString("signer_nx_id").ifBlank { packet.senderNxId }
                val pubHex = json.optString("pub_hex")
                val sigHex = json.optString("sig_hex")
                if (proposalId.isBlank() || signer.isBlank() || pubHex.isBlank() || sigHex.isBlank()) return false
                val list = app.groupConsensusSignatures.getOrPut(proposalId) { java.util.Collections.synchronizedList(mutableListOf()) }
                if (list.none { it.nxId == signer }) {
                    list.add(
                        com.nexa.app.core.group.nexa.ConsensusSignature(
                            nxId = signer,
                            publicKey = hexToBytes(pubHex),
                            signature = hexToBytes(sigHex)
                        )
                    )
                }
            }
            else -> return false
        }
        return true
    }

    private suspend fun handleStatusControlPacket(packet: NexaWirePacket): Boolean {
        val raw = packet.message?.ciphertext ?: return false
        val json = runCatching { JSONObject(String(raw, StandardCharsets.UTF_8)) }.getOrNull() ?: return false
        val statusId = json.optString("status_id")
        if (statusId.isBlank()) return false
        val app = runCatching { com.nexa.app.NexaApplication.instance }.getOrNull() ?: return false
        return when (packet.type) {
            PacketType.PACKET_STATUS_VIEWED_ACK -> {
                app.statusRepository.recordPeerStatusView(statusId, packet.senderNxId)
                true
            }
            PacketType.PACKET_STATUS_REVOKE -> {
                app.statusRepository.deleteStatus(statusId)
                val gid = packet.groupId.ifBlank { json.optString("group_id") }
                if (gid.isNotBlank()) {
                    com.nexa.app.core.group.GroupStatusManager.getInstance()
                        .revokeGroupStatus(gid, statusId, packet.senderNxId, isAdmin = true)
                }
                true
            }
            else -> false
        }
    }

    private suspend fun handleSealedGroupPacket(packet: NexaWirePacket, medium: TransportMedium): Boolean {
        val myNxId = getMyNxId()
        val canonicalPacketId = packet.packetId.substringBefore("::peer::")
        val payload = packet.message ?: run {
            Log.w(TAG, "[$medium] Dropped SEALED packet with null payload")
            return false
        }
        val payloadHash = computePayloadSha256(payload)
        if (messageDedupDao?.getDedupEntry(canonicalPacketId) != null ||
            messageDao.getMessageByPacketId(canonicalPacketId) != null
        ) {
            return true
        }

        val claimedSenderNxId = runCatching {
            JSONObject(String(payload.ciphertext, StandardCharsets.UTF_8)).optString("sender_nx_id")
        }.getOrNull().orEmpty()
        val trustedKeyHex = if (claimedSenderNxId.isNotBlank()) {
            contactDao?.getContact(claimedSenderNxId)?.publicKeyHex
        } else {
            null
        }
        val unsealed = com.nexa.app.core.crypto.SealedSenderEngine.unsealAndVerifyGroupPacket(
            packet = packet,
            trustedPublicKeyHexProvider = { trustedKeyHex }
        ) ?: run {
            Log.w(TAG, "[$medium] Dropped malformed SEALED group packet $canonicalPacketId")
            return false
        }
        if (!unsealed.isCertificateValid) {
            Log.w(TAG, "[$medium] SECURITY ALERT: Invalid Sealed Sender certificate/signature on packet $canonicalPacketId")
            return false
        }
        if (contactDao?.isUserBlocked(unsealed.verifiedSenderNxId) == true) {
            Log.d(TAG, "[$medium] Dropped SEALED group packet $canonicalPacketId: unsealed sender ${unsealed.verifiedSenderNxId} is blocked")
            return false
        }

        val reservation = MessageDedupEntity(
            packetId = canonicalPacketId,
            senderNxId = unsealed.verifiedSenderNxId,
            recipientNxId = myNxId,
            conversationId = unsealed.groupId,
            payloadHashHex = payloadHash,
            firstObservedAt = System.currentTimeMillis(),
            firstTransport = medium.name,
            status = MessageDedupEntity.STATUS_RESERVED
        )
        if ((messageDedupDao?.insertDedupEntry(reservation) ?: 1L) == -1L) {
            return true
        }

        val parsed = com.nexa.app.core.util.SafeMessageParser.parseIncomingPayload(unsealed.plaintext)
        val item = OrderedIncomingItem.MessageItem(
            conversationId = unsealed.groupId,
            senderNxId = unsealed.verifiedSenderNxId,
            packetId = canonicalPacketId,
            recipientNxId = myNxId,
            plainTextContent = parsed.plainText,
            status = MessageStatus.DELIVERED.name,
            timestamp = packet.timestamp,
            transportType = medium.toDomainTransportType().name,
            replyToMessageId = parsed.replyToMessageId,
            replyToSenderNxId = parsed.replyToSenderNxId,
            replyToSnippet = parsed.replyToSnippet,
            messageType = parsed.messageType.name,
            clientSeq = parsed.clientSeq,
            prevMessageId = parsed.prevMessageId,
            displaySummaryText = parsed.plainText,
            shouldNotifyAndAck = false,
            transportMediumName = medium.name,
            isForwarded = parsed.isForwarded
        )
        commitOrderedMessage(item)
        return true
    }

    private fun validatePacket(packet: NexaWirePacket): Boolean {
        return packet.packetId.isNotBlank() && packet.type != null
    }

    private fun validateRoutingContext(packet: NexaWirePacket, myNxId: String): Boolean {
        val isSealedGroup = packet.type == PacketType.PACKET_GROUP_SEALED_TEXT &&
            (packet.groupId.isNotBlank() || packet.recipientNxId.isNotBlank())
        if (!isSealedGroup && packet.senderNxId.isBlank()) {
            Log.w(TAG, "Rejected packet with blank sender_nx_id (recipient=$myNxId)")
            return false
        }

        // Sender-key group packets are deliberately addressed to the group id so one ciphertext can
        // be fanned out to every member. Membership is still enforced cryptographically: a non-member
        // has no sender key and cannot decrypt the envelope.
        val isGroupTyping = packet.type == PacketType.PACKET_TYPING &&
            (packet.groupId.isNotBlank() || packet.typing?.isGroup == true ||
                packet.typing?.conversationId?.startsWith("GRP-", ignoreCase = true) == true ||
                packet.recipientNxId.startsWith("GRP-", ignoreCase = true))
        val isGroupAddressed = (packet.groupId.isNotBlank() && packet.recipientNxId == packet.groupId) || isSealedGroup || isGroupTyping
        if (!isGroupAddressed &&
            packet.recipientNxId.isNotBlank() &&
            packet.recipientNxId != myNxId &&
            packet.recipientNxId != "PEER" &&
            packet.recipientNxId != "BROADCAST"
        ) {
            Log.w(TAG, "SECURITY REJECTION: Packet ${packet.packetId} is intended for ${packet.recipientNxId}, but local account is $myNxId")
            return false
        }

        if (packet.type == PacketType.PACKET_TYPING && !isGroupTyping) {
            val expectedConversationId = deriveConversationId(myNxId, packet.senderNxId)
            val claimedConversationId = packet.typing?.conversationId
            if (!claimedConversationId.isNullOrBlank() && claimedConversationId != expectedConversationId) {
                Log.w(TAG, "SECURITY REJECTION: Typing packet ${packet.packetId} claimed conversation '$claimedConversationId' but expected '$expectedConversationId'")
                return false
            }
        }

        return true
    }

    private suspend fun getMyNxId(): String {
        return secureStorage?.getActiveNxId() ?: userDao.getActiveNxId() ?: "NX-ANONYMOUS"
    }

    private fun deriveConversationId(id1: String, id2: String): String {
        return if (id1 < id2) "${id1}_$id2" else "${id2}_$id1"
    }

    private fun hexToBytes(hex: String): ByteArray {
        val len = hex.length
        val data = ByteArray(len / 2)
        var i = 0
        while (i < len) {
            data[i / 2] = ((Character.digit(hex[i], 16) shl 4) + Character.digit(hex[i + 1], 16)).toByte()
            i += 2
        }
        return data
    }

    companion object {
        private const val TAG = "NexaUniversalIngest"
    }
}
