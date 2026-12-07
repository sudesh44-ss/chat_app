package com.nexa.app

import com.google.crypto.tink.subtle.X25519
import com.nexa.app.core.crypto.AckDigestHelper
import com.nexa.app.core.crypto.DoubleRatchetEngine
import com.nexa.app.core.crypto.Ed25519Signer
import com.nexa.app.core.network.NetworkReconnectFlushObserver
import com.nexa.app.core.ordering.ChatOutboxQueueManager
import com.nexa.app.core.proto.AckStatus
import com.nexa.app.core.proto.DeliveryAckPayload
import com.nexa.app.core.proto.NexaWirePacket
import com.nexa.app.core.proto.PacketType
import com.nexa.app.core.transport.NexaUniversalTransportIngest
import com.nexa.app.core.transport.TransportMedium
import com.nexa.app.data.local.dao.ChatDao
import com.nexa.app.data.local.dao.ContactDao
import com.nexa.app.data.local.dao.FileTransferDao
import com.nexa.app.data.local.dao.MessageDao
import com.nexa.app.data.local.dao.RatchetDao
import com.nexa.app.data.local.dao.UserDao
import com.nexa.app.data.local.entity.ChatEntity
import com.nexa.app.data.local.entity.ContactEntity
import com.nexa.app.data.local.entity.ContactStatus
import com.nexa.app.data.local.entity.MessageEntity
import com.nexa.app.data.local.entity.RatchetStateEntity
import com.nexa.app.data.local.entity.SkippedKeyEntity
import com.nexa.app.data.local.entity.TransferEntity
import com.nexa.app.data.local.entity.UserEntity
import com.nexa.app.domain.model.MessageStatus
import com.nexa.app.domain.model.MessageType
import com.nexa.app.domain.model.TransferStage
import com.nexa.app.domain.model.TransportType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * End-to-End 4-State Delivery & Read Receipt Lifecycle Unit Tests:
 * 1. Offline Send persists PENDING (`Clock`) without marking FAILED.
 * 2. Validated Reconnect & Auth wakes NetworkReconnectFlushObserver -> FIFO drain -> `SENT` (`Single Tick`).
 * 3. Recipient device receipt emits `ACK_DEVICE_DELIVERED` (including Muted chats) -> `DELIVERED` (`Double Grey`).
 * 4. Recipient foreground read emits `ACK_DEVICE_READ` -> `READ`/`SEEN` (`Double Blue`) & monotonic non-downgrade.
 */
class DeliveryReceiptLifecycleUnitTests {

    @Test
    fun offlineSend_persistsPendingClockNeverFailed_withStrictMonotonicClientSeq() = runTest {
        val messageDao = LifecycleMessageDao()
        val transferDao = LifecycleTransferDao()
        val convId = "NX-ALICE_NX-VIKRAM"

        val outbox = ChatOutboxQueueManager()
        val seq1 = outbox.allocateSequenceOnly(convId, "msg-text-1")
        val seq2 = outbox.allocateSequenceOnly(convId, "msg-voice-2")
        val seq3 = outbox.allocateSequenceOnly(convId, "transfer-1001")

        // Offline Text Message -> PENDING
        messageDao.insertMessage(
            MessageEntity(
                packetId = "msg-text-1",
                conversationId = convId,
                senderNxId = "NX-ALICE",
                recipientNxId = "NX-VIKRAM",
                plainTextContent = "Offline hello",
                status = MessageStatus.PENDING.name,
                timestamp = 1_000L,
                isOutgoing = true,
                transportType = TransportType.INTERNET.name,
                messageType = MessageType.TEXT.name,
                clientSeq = seq1.clientSeq,
                prevMessageId = seq1.prevMessageId
            )
        )
        // Offline Voice Note -> PENDING
        messageDao.insertMessage(
            MessageEntity(
                packetId = "msg-voice-2",
                conversationId = convId,
                senderNxId = "NX-ALICE",
                recipientNxId = "NX-VIKRAM",
                plainTextContent = "{\"durationMs\":2500}",
                status = MessageStatus.PENDING.name,
                timestamp = 2_000L,
                isOutgoing = true,
                transportType = TransportType.INTERNET.name,
                messageType = MessageType.VOICE.name,
                clientSeq = seq2.clientSeq,
                prevMessageId = seq2.prevMessageId
            )
        )
        // Offline Verified File/Media -> QUEUED_OFFLINE (Rank 1 = Clock)
        transferDao.insertTransfer(
            TransferEntity(
                transferId = 1001L,
                conversationId = convId,
                fileName = "clip.mp4",
                fileSizeBytes = 2_048L,
                localUri = "/vault/clip.mp4",
                fileHash = "a".repeat(64),
                chunksCompleted = 0,
                totalChunks = 1,
                status = "QUEUED_OFFLINE",
                isIncoming = false,
                timestamp = 3_000L,
                clientSeq = seq3.clientSeq,
                prevMessageId = seq3.prevMessageId,
                securityState = "VERIFIED_OFFLINE_QUEUED",
                scanResult = "SAFE",
                transferStage = TransferStage.QUEUED_OFFLINE.name,
                progressPercent = 100,
                scanProgressPercent = 100
            )
        )

        val pending = messageDao.getPendingOutgoingMessages()
        assertEquals(listOf("msg-text-1", "msg-voice-2"), pending.map { it.packetId })
        assertTrue(pending.none { it.status == MessageStatus.FAILED.name })
        assertEquals(1, MessageStatus.monotonicRank(pending[0].status))
        assertEquals(1, MessageStatus.monotonicRank(pending[1].status))

        val queuedTransfers = transferDao.getQueuedOfflineTransfers()
        assertEquals(listOf(1001L), queuedTransfers.map { it.transferId })
        assertEquals(1, MessageStatus.monotonicRank(queuedTransfers[0].status))
        assertEquals(1L, seq1.clientSeq)
        assertEquals(2L, seq2.clientSeq)
        assertEquals(3L, seq3.clientSeq)
    }

    @Test
    fun reconnectAutoFlush_dispatchesFifoWithoutRetry_andServerAckAdvancesToSent() = runTest {
        val messageDao = LifecycleMessageDao()
        val transferDao = LifecycleTransferDao()
        val convId = "NX-ALICE_NX-VIKRAM"

        messageDao.insertMessage(
            MessageEntity(
                packetId = "msg-offline-1",
                conversationId = convId,
                senderNxId = "NX-ALICE",
                recipientNxId = "NX-VIKRAM",
                plainTextContent = "First",
                status = MessageStatus.PENDING.name,
                timestamp = 1_000L,
                isOutgoing = true,
                transportType = TransportType.INTERNET.name,
                clientSeq = 1L
            )
        )
        messageDao.insertMessage(
            MessageEntity(
                packetId = "msg-offline-2",
                conversationId = convId,
                senderNxId = "NX-ALICE",
                recipientNxId = "NX-VIKRAM",
                plainTextContent = "Voice",
                status = MessageStatus.PENDING.name,
                timestamp = 2_000L,
                isOutgoing = true,
                transportType = TransportType.INTERNET.name,
                messageType = MessageType.VOICE.name,
                clientSeq = 2L
            )
        )
        transferDao.insertTransfer(
            TransferEntity(
                transferId = 2001L,
                conversationId = convId,
                fileName = "photo.jpg",
                fileSizeBytes = 1_024L,
                localUri = "/vault/photo.jpg",
                fileHash = "b".repeat(64),
                chunksCompleted = 0,
                totalChunks = 1,
                status = "QUEUED_OFFLINE",
                isIncoming = false,
                timestamp = 3_000L,
                clientSeq = 3L,
                transferStage = TransferStage.QUEUED_OFFLINE.name
            )
        )

        val dispatchedOrder = mutableListOf<String>()
        var reconnectWakeCount = 0
        var workManagerScheduledCount = 0

        val observer = NetworkReconnectFlushObserver(
            flushMessages = {
                val pending = messageDao.getPendingOutgoingMessages()
                pending.forEach { msg ->
                    dispatchedOrder.add(msg.packetId)
                    messageDao.updateMessageStatusMonotonic(
                        msg.packetId,
                        MessageStatus.SENT.name,
                        MessageStatus.monotonicRank(MessageStatus.SENT)
                    )
                }
                pending.size
            },
            flushMediaTransfers = {
                val queued = transferDao.getQueuedOfflineTransfers()
                queued.forEach { t ->
                    dispatchedOrder.add("transfer_${t.transferId}")
                    transferDao.updateTransferStatusMonotonic(
                        t.transferId,
                        "SENT",
                        MessageStatus.monotonicRank("SENT")
                    )
                }
                queued.size
            },
            reconnectRelay = { reconnectWakeCount++ },
            scheduleBackgroundFallback = { workManagerScheduledCount++ },
            scope = this
        )

        // Simulate OS ConnectivityManager reporting validated internet restoration -> auto-flushes FIFO queue without user Retry
        observer.onValidatedNetworkAvailable("unit_test_validated")
        testScheduler.advanceUntilIdle()
        // Re-running triggerFlushNow is idempotent (0 remaining pending items)
        val remainingFlushed = observer.triggerFlushNow("unit_test_ws_auth")

        assertEquals(0, remainingFlushed)
        assertEquals(1, reconnectWakeCount)
        assertEquals(1, workManagerScheduledCount)
        assertEquals(listOf("msg-offline-1", "msg-offline-2", "transfer_2001"), dispatchedOrder)
        assertEquals(MessageStatus.SENT.name, messageDao.getMessageByPacketId("msg-offline-1")?.status)
        assertEquals(MessageStatus.SENT.name, messageDao.getMessageByPacketId("msg-offline-2")?.status)
        assertEquals("SENT", transferDao.getTransferById(2001L)?.status)
    }

    @Test
    fun recipientIngest_emitsDeliveryAckEvenWhenMuted_andAdvancesSenderToDelivered() = runTest {
        val aliceIdPriv = ByteArray(32) { 0x11.toByte() }
        val aliceIdPub = Ed25519Signer.derivePublicKey(aliceIdPriv)
        val aliceDhPriv = X25519.generatePrivateKey()
        val aliceDhPub = X25519.publicFromPrivate(aliceDhPriv)

        val bobDhPriv = X25519.generatePrivateKey()
        val bobDhPub = X25519.publicFromPrivate(bobDhPriv)

        val aliceRatchet = DoubleRatchetEngine(LifecycleRatchetDao()) { aliceDhPriv to aliceDhPub }
        val bobRatchet = DoubleRatchetEngine(LifecycleRatchetDao()) { bobDhPriv to bobDhPub }

        val aliceMsgDao = LifecycleMessageDao()
        val aliceTransferDao = LifecycleTransferDao()
        val bobMsgDao = LifecycleMessageDao()
        val bobChatDao = LifecycleChatDao()

        val convId = "NX-ALICE_NX-BOB"
        // Recipient muted Alice's chat — notification should be muted, NOT the Delivery ACK!
        bobChatDao.upsertChat(
            ChatEntity(
                conversationId = convId,
                participantNxId = "NX-ALICE",
                participantName = "Alice",
                isMuted = true,
                mutedUntil = 0L
            )
        )

        val bobDispatchedAcks = mutableListOf<NexaWirePacket>()
        val bobIngest = NexaUniversalTransportIngest(
            messageDao = bobMsgDao,
            chatDao = bobChatDao,
            userDao = LifecycleUserDao(
                UserEntity("NX-BOB", "Bob", "+910002", age = null, gender = null, bio = null, publicKeyHex = "pub_bob", isVerified = true)
            ),
            contactDao = LifecycleContactDao(
                ContactEntity("NX-ALICE", "Alice", aliceIdPub.toHex(), status = ContactStatus.MUTUAL_FRIEND)
            ),
            doubleRatchetEngine = bobRatchet,
            ackDispatcher = { ack, _ -> bobDispatchedAcks.add(ack) }
        )

        val aliceIngest = NexaUniversalTransportIngest(
            messageDao = aliceMsgDao,
            chatDao = LifecycleChatDao(),
            userDao = LifecycleUserDao(
                UserEntity("NX-ALICE", "Alice", "+910001", age = null, gender = null, bio = null, publicKeyHex = aliceIdPub.toHex(), isVerified = true)
            ),
            contactDao = null,
            doubleRatchetEngine = aliceRatchet
        ).also { it.fileTransferDao = aliceTransferDao }

        val packetId = UUID.randomUUID().toString()
        aliceMsgDao.insertMessage(
            MessageEntity(
                packetId = packetId,
                conversationId = convId,
                senderNxId = "NX-ALICE",
                recipientNxId = "NX-BOB",
                plainTextContent = "Muted chat still delivers!",
                status = MessageStatus.SENT.name,
                timestamp = System.currentTimeMillis(),
                isOutgoing = true,
                transportType = TransportType.INTERNET.name,
                clientSeq = 1L
            )
        )
        aliceTransferDao.insertTransfer(
            TransferEntity(
                transferId = 3001L,
                conversationId = convId,
                fileName = "invoice.pdf",
                fileSizeBytes = 4096L,
                localUri = "/vault/invoice.pdf",
                fileHash = "c".repeat(64),
                chunksCompleted = 1,
                totalChunks = 1,
                status = "SENT",
                isIncoming = false,
                timestamp = System.currentTimeMillis(),
                clientSeq = 2L,
                transferStage = TransferStage.TRANSFERRING.name
            )
        )

        val env = aliceRatchet.ratchetEncrypt("NX-BOB", "Muted chat still delivers!".toByteArray(StandardCharsets.UTF_8), bobDhPub)
        val wirePacket = NexaWirePacket(
            packetId = packetId,
            type = PacketType.PACKET_MESSAGE,
            senderNxId = "NX-ALICE",
            recipientNxId = "NX-BOB",
            timestamp = System.currentTimeMillis(),
            message = env.toProtobufPayload(clientSeq = 1L)
        )

        assertTrue(bobIngest.ingestWirePacket(wirePacket, TransportMedium.INTERNET_WS))
        assertNotNull(bobMsgDao.getMessageByPacketId(packetId))
        assertEquals("Muted chat MUST still dispatch ACK_DEVICE_DELIVERED", 1, bobDispatchedAcks.size)
        assertEquals(AckStatus.ACK_DEVICE_DELIVERED, bobDispatchedAcks.first().ack?.status)

        // Feed Bob's Delivery ACK + transfer Delivery ACK back to Alice
        assertTrue(aliceIngest.ingestWirePacket(bobDispatchedAcks.first(), TransportMedium.INTERNET_WS))
        val transferDeliveryAck = NexaWirePacket(
            packetId = UUID.randomUUID().toString(),
            type = PacketType.PACKET_ACK,
            senderNxId = "NX-BOB",
            recipientNxId = "NX-ALICE",
            timestamp = System.currentTimeMillis(),
            ack = DeliveryAckPayload(
                originalPacketId = "transfer_3001",
                recipientNxId = "NX-BOB",
                timestamp = System.currentTimeMillis(),
                status = AckStatus.ACK_DEVICE_DELIVERED
            )
        )
        assertTrue(aliceIngest.ingestWirePacket(transferDeliveryAck, TransportMedium.INTERNET_WS))

        assertEquals(MessageStatus.DELIVERED.name, aliceMsgDao.getMessageByPacketId(packetId)?.status)
        assertEquals("DELIVERED", aliceTransferDao.getTransferById(3001L)?.status)
    }

    @Test
    fun recipientReadReceipt_advancesToReadBlue_andMonotonicGuardBlocksOutOfOrderDowngrades() = runTest {
        val messageDao = LifecycleMessageDao()
        val transferDao = LifecycleTransferDao()
        val convId = "NX-ALICE_NX-BOB"

        val ratPriv = X25519.generatePrivateKey()
        val ratPub = X25519.publicFromPrivate(ratPriv)
        val ratchetEngine = DoubleRatchetEngine(LifecycleRatchetDao()) { ratPriv to ratPub }

        val ingest = NexaUniversalTransportIngest(
            messageDao = messageDao,
            chatDao = LifecycleChatDao(),
            userDao = LifecycleUserDao(
                UserEntity("NX-ALICE", "Alice", "+910001", age = null, gender = null, bio = null, publicKeyHex = "pub_alice", isVerified = true)
            ),
            contactDao = null,
            doubleRatchetEngine = ratchetEngine
        ).also { it.fileTransferDao = transferDao }

        messageDao.insertMessage(
            MessageEntity(
                packetId = "msg-read-1",
                conversationId = convId,
                senderNxId = "NX-ALICE",
                recipientNxId = "NX-BOB",
                plainTextContent = "See you at 5",
                status = MessageStatus.DELIVERED.name,
                timestamp = 5_000L,
                isOutgoing = true,
                transportType = TransportType.INTERNET.name,
                clientSeq = 1L
            )
        )
        transferDao.insertTransfer(
            TransferEntity(
                transferId = 4001L,
                conversationId = convId,
                fileName = "ticket.pdf",
                fileSizeBytes = 2048L,
                localUri = "/vault/ticket.pdf",
                fileHash = "d".repeat(64),
                chunksCompleted = 1,
                totalChunks = 1,
                status = "DELIVERED",
                isIncoming = false,
                timestamp = 6_000L,
                clientSeq = 2L,
                transferStage = TransferStage.VERIFIED_COMPLETE.name
            )
        )

        // 1. Advance to READ (Double Blue Tick #38BDF8)
        ingest.ingestWirePacket(
            NexaWirePacket(
                packetId = "ack-read-msg",
                type = PacketType.PACKET_ACK,
                senderNxId = "NX-BOB",
                recipientNxId = "NX-ALICE",
                timestamp = 7_000L,
                ack = DeliveryAckPayload(
                    originalPacketId = "msg-read-1",
                    recipientNxId = "NX-BOB",
                    timestamp = 7_000L,
                    status = AckStatus.ACK_DEVICE_READ
                )
            ),
            TransportMedium.INTERNET_WS
        )
        ingest.ingestWirePacket(
            NexaWirePacket(
                packetId = "ack-read-transfer",
                type = PacketType.PACKET_ACK,
                senderNxId = "NX-BOB",
                recipientNxId = "NX-ALICE",
                timestamp = 7_001L,
                ack = DeliveryAckPayload(
                    originalPacketId = "transfer_4001",
                    recipientNxId = "NX-BOB",
                    timestamp = 7_001L,
                    status = AckStatus.ACK_DEVICE_READ
                )
            ),
            TransportMedium.INTERNET_WS
        )

        assertEquals(MessageStatus.READ.name, messageDao.getMessageByPacketId("msg-read-1")?.status)
        assertEquals("READ", transferDao.getTransferById(4001L)?.status)

        // 2. Late / Out-of-order stale DELIVERED and SENT ACKs must NEVER downgrade READ!
        ingest.ingestWirePacket(
            NexaWirePacket(
                packetId = "ack-stale-deliv",
                type = PacketType.PACKET_ACK,
                senderNxId = "NX-BOB",
                recipientNxId = "NX-ALICE",
                timestamp = 6_500L,
                ack = DeliveryAckPayload(
                    originalPacketId = "msg-read-1",
                    recipientNxId = "NX-BOB",
                    timestamp = 6_500L,
                    status = AckStatus.ACK_DEVICE_DELIVERED
                )
            ),
            TransportMedium.INTERNET_WS
        )
        ingest.ingestWirePacket(
            NexaWirePacket(
                packetId = "ack-stale-sent",
                type = PacketType.PACKET_ACK,
                senderNxId = "SERVER",
                recipientNxId = "NX-ALICE",
                timestamp = 6_200L,
                ack = DeliveryAckPayload(
                    originalPacketId = "transfer_4001",
                    timestamp = 6_200L,
                    status = AckStatus.ACK_SERVER_RECEIVED
                )
            ),
            TransportMedium.INTERNET_WS
        )

        assertEquals(MessageStatus.READ.name, messageDao.getMessageByPacketId("msg-read-1")?.status)
        assertEquals("READ", transferDao.getTransferById(4001L)?.status)
        assertFalse(MessageStatus.canAdvance(MessageStatus.READ, MessageStatus.DELIVERED))
        assertTrue(MessageStatus.canAdvance(MessageStatus.SENT, MessageStatus.DELIVERED))
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    // --- Minimal In-Memory DAOs ---

    private class LifecycleMessageDao : MessageDao {
        override suspend fun deleteMessagesOlderThan(conversationId: String, cutoff: Long): Int = 0
        override suspend fun countLinkMessages(conversationId: String): Int = 0
        private val map = linkedMapOf<String, MessageEntity>()

        override fun getMessagesFlow(conversationId: String): Flow<List<MessageEntity>> =
            flowOf(map.values.filter { it.conversationId == conversationId && !it.isDeleted })

        override suspend fun getMessagesPaged(conversationId: String, limit: Int, offset: Int): List<MessageEntity> =
            map.values.filter { it.conversationId == conversationId && !it.isDeleted }.drop(offset).take(limit)

        override suspend fun getNextLocalSequence(conversationId: String): Long =
            (map.values.filter { it.conversationId == conversationId }.maxOfOrNull { it.localSequence } ?: 0L) + 1L

        override suspend fun insertMessage(message: MessageEntity): Long {
            map[message.packetId] = message
            return 1L
        }

        override suspend fun insertMessageIfNotExists(message: MessageEntity): Long {
            if (map.containsKey(message.packetId)) return -1L
            map[message.packetId] = message
            return 1L
        }

        override suspend fun updateMessageStatus(packetId: String, status: String): Int {
            val cur = map[packetId] ?: return 0
            map[packetId] = cur.copy(status = status)
            return 1
        }

        override suspend fun updateMessageStatusMonotonic(packetId: String, targetStatus: String, targetRank: Int): Int {
            val cur = map[packetId] ?: return 0
            if (MessageStatus.monotonicRank(cur.status) < targetRank) {
                map[packetId] = cur.copy(status = targetStatus)
                return 1
            }
            return 0
        }

        override suspend fun updateMessageContent(packetId: String, newContent: String, editedAt: Long): Int = 0
        override suspend fun tombstoneMessage(packetId: String, tombstoneText: String): Int = 0
        override suspend fun getUnreadIncomingPacketIds(conversationId: String): List<String> =
            getUnreadIncomingMessages(conversationId).map { it.packetId }

        override suspend fun getUnreadIncomingMessages(conversationId: String): List<MessageEntity> =
            map.values.filter { it.conversationId == conversationId && !it.isOutgoing && it.status.uppercase() !in setOf("READ", "SEEN") }

        override suspend fun softDeleteMessage(packetId: String): Int = 0
        override suspend fun updateStarredStatus(packetId: String, isStarred: Boolean): Int = 0

        override suspend fun getPendingOutgoingMessages(): List<MessageEntity> =
            map.values.filter { it.isOutgoing && it.status == MessageStatus.PENDING.name }
                .sortedWith(compareBy<MessageEntity>({ if (it.clientSeq > 0L) 1 else 0 }, { it.clientSeq }, { it.timestamp }))

        override suspend fun markMessagesAsRead(conversationId: String): Int {
            var count = 0
            map.values.filter { it.conversationId == conversationId && !it.isOutgoing }.forEach {
                map[it.packetId] = it.copy(status = MessageStatus.READ.name)
                count++
            }
            return count
        }

        override suspend fun getMessageByPacketId(packetId: String): MessageEntity? = map[packetId]
        override suspend fun getLatestMessage(conversationId: String): MessageEntity? =
            map.values.filter { it.conversationId == conversationId }.maxByOrNull { it.clientSeq }

        override fun getPinnedMessagesFlow(conversationId: String, currentTimeMillis: Long): Flow<List<MessageEntity>> = flowOf(emptyList())
        override suspend fun getPinnedMessages(conversationId: String, currentTimeMillis: Long): List<MessageEntity> = emptyList()
        override suspend fun getPinnedMessagesCount(conversationId: String, currentTimeMillis: Long): Int = 0
        override suspend fun updatePinStatus(packetId: String, isPinned: Boolean, pinnedExpiresAt: Long?, pinnedAt: Long?): Int = 0
        override suspend fun unpinMessage(packetId: String): Int = 0
        override suspend fun clearExpiredPins(conversationId: String, currentTimeMillis: Long): Int = 0
        override suspend fun deleteMessagesForConversation(conversationId: String): Int = 0
        override suspend fun getMessageIdsAfterTimestamp(conversationId: String, afterTimestamp: Long, limit: Int): List<String> = emptyList()
        override suspend fun getMessagesAfterTimestamp(conversationId: String, afterTimestamp: Long, limit: Int): List<MessageEntity> = emptyList()
        override suspend fun searchMessagesInConversation(conversationId: String, query: String): List<MessageEntity> = emptyList()
        override suspend fun getFirstMessageOnDate(conversationId: String, startOfDay: Long, endOfDay: Long): MessageEntity? = null
        override suspend fun getMessagesOnDate(conversationId: String, startOfDay: Long, endOfDay: Long): List<MessageEntity> = emptyList()
        override suspend fun countMessagesOnDate(conversationId: String, startOfDay: Long, endOfDay: Long): Int = 0
        override suspend fun countMessagesBeforeTimestamp(conversationId: String, timestamp: Long): Int = 0
    }

    private class LifecycleTransferDao : FileTransferDao {
        override suspend fun countDownloadedFilesForConversation(conversationId: String): Int = 0
        private val state = MutableStateFlow<Map<Long, TransferEntity>>(emptyMap())

        override suspend fun insertTransfer(transfer: TransferEntity): Long {
            state.value = state.value + (transfer.transferId to transfer)
            return 1L
        }

        override suspend fun updateTransferProgress(transferId: Long, chunksCompleted: Int, status: String): Int = 0
        override suspend fun updateStatus(transferId: Long, status: String): Int {
            val cur = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to cur.copy(status = status))
            return 1
        }

        override suspend fun updateTransferStatusMonotonic(transferId: Long, targetStatus: String, targetRank: Int): Int {
            val cur = state.value[transferId] ?: return 0
            if (MessageStatus.monotonicRank(cur.status) < targetRank) {
                state.value = state.value + (transferId to cur.copy(status = targetStatus))
                return 1
            }
            return 0
        }

        override suspend fun getUnreadIncomingTransfers(conversationId: String): List<TransferEntity> =
            state.value.values.filter { it.conversationId == conversationId && it.isIncoming && it.status.uppercase() !in setOf("READ", "SEEN") }

        override suspend fun markIncomingTransfersAsRead(conversationId: String): Int {
            var count = 0
            getUnreadIncomingTransfers(conversationId).forEach {
                state.value = state.value + (it.transferId to it.copy(status = "READ"))
                count++
            }
            return count
        }

        override suspend fun updateStageProgress(transferId: Long, stage: String, progressPercent: Int, transferredBytes: Long, status: String): Int = 0
        override suspend fun updateScanProgress(transferId: Long, stage: String, scanProgressPercent: Int): Int = 0
        override suspend fun updateTransferStage(transferId: Long, stage: String): Int = 0
        override suspend fun updateLocalUriAndStatus(transferId: Long, localUri: String, status: String): Int = 0
        override suspend fun updateSecurityState(transferId: Long, securityState: String): Int = 0
        override suspend fun markScanning(transferId: Long): Int = 0
        override suspend fun updateScanResult(transferId: Long, securityState: String, scanResult: String, threatDetails: String?): Int = 0
        override suspend fun updateFileClassification(transferId: Long, classification: String): Int = 0
        override suspend fun updateExplicitAcceptance(transferId: Long, accepted: Boolean, securityState: String): Int = 0
        override suspend fun updateQuarantinePath(transferId: Long, quarantinePath: String?): Int = 0
        override suspend fun markReleased(transferId: Long, localUri: String): Int = 0
        override suspend fun getTransfersBySecurityState(securityState: String): List<TransferEntity> = emptyList()
        override suspend fun getTransferById(transferId: Long): TransferEntity? = state.value[transferId]
        override suspend fun getActiveTransfers(): List<TransferEntity> = emptyList()
        override suspend fun getAutoRecoverableDownloads(): List<TransferEntity> =
            state.value.values.filter {
                it.isIncoming &&
                    it.status in setOf("PAUSED_DOWNLOAD", "RECONNECTING_DOWNLOAD") &&
                    it.securityState.startsWith("PARTIAL_DOWNLOAD")
            }.sortedBy { it.transferId }
        override suspend fun countDownloadedMediaForConversation(conversationId: String): Int =
            state.value.values.count {
                it.conversationId == conversationId && it.isIncoming && it.status == "COMPLETED"
            }
        override fun observeTransfer(transferId: Long): Flow<TransferEntity?> = state.map { it[transferId] }
        override suspend fun updateStageAndSecurity(transferId: Long, stage: String, progressPercent: Int, transferredBytes: Long, status: String, securityState: String): Int = 0
        override suspend fun getQueuedOfflineTransfers(): List<TransferEntity> =
            state.value.values.filter { it.status == "QUEUED_OFFLINE" && !it.isIncoming }.sortedBy { it.clientSeq }

        override suspend fun getInterruptedTransfers(): List<TransferEntity> = emptyList()

        override fun observeTransfersForConversation(conversationId: String): Flow<List<TransferEntity>> =
            state.map { map -> map.values.filter { it.conversationId == conversationId }.sortedBy { it.clientSeq } }

        override suspend fun getTransfersForConversation(conversationId: String): List<TransferEntity> =
            state.value.values.filter { it.conversationId == conversationId }.sortedBy { it.clientSeq }

        override suspend fun deleteTransfer(transferId: Long): Int = 0
    }

    private class LifecycleChatDao : ChatDao {
        override suspend fun setDisappearingSeconds(conversationId: String, seconds: Long): Int = 0
        override suspend fun getDisappearingSeconds(conversationId: String): Long? = null
        override suspend fun getDisappearingConversationIds(): List<String> = emptyList()
        private val chats = linkedMapOf<String, ChatEntity>()
        override fun getChatsFlow(): Flow<List<ChatEntity>> = flowOf(chats.values.filter { !it.isArchived })
        override fun getArchivedChatsFlow(): Flow<List<ChatEntity>> = flowOf(chats.values.filter { it.isArchived })
        override fun getChatsByTypeFlow(chatType: String): Flow<List<ChatEntity>> = flowOf(emptyList())
        override suspend fun upsertChat(chat: ChatEntity): Long { chats[chat.conversationId] = chat; return 1L }
        override suspend fun getChatByParticipant(nxId: String): ChatEntity? = chats.values.find { it.participantNxId == nxId }
        override suspend fun getChatById(conversationId: String): ChatEntity? = chats[conversationId]
        override suspend fun resetUnreadCount(conversationId: String): Int = 1
        override suspend fun markConversationUnread(conversationId: String, updatedAt: Long): Int = 1
        override suspend fun deleteChat(conversationId: String): Int = 0
        override suspend fun updateParticipantName(nxId: String, newName: String): Int = 0
        override suspend fun clearLastMessageText(conversationId: String): Int = 0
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

    private class LifecycleUserDao(private val user: UserEntity) : UserDao {
        override suspend fun saveUserProfile(user: UserEntity): Long = 1L
        override fun getProfileByNxIdFlow(nxId: String): Flow<UserEntity?> = flowOf(user)
        override suspend fun getProfileByNxId(nxId: String): UserEntity? = user
        override suspend fun getLocalProfile(): UserEntity? = user
        override fun getActiveUserFlow(): Flow<UserEntity?> = flowOf(user)
        override suspend fun getActiveNxId(): String = user.nxId
        override suspend fun countVerifiedUsers(): Int = 1
        override suspend fun updateFullName(nxId: String, fullName: String): Int = 1
        override suspend fun updatePhoneNumber(nxId: String, phoneNumber: String): Int = 1
        override suspend fun deleteDemoProfile(): Int = 0
        override suspend fun deleteProfileByNxId(nxId: String): Int = 0
        override suspend fun clearProfile(): Int = 1
    }

    private class LifecycleContactDao(private var contact: ContactEntity?) : ContactDao {
        override suspend fun upsertContact(contact: ContactEntity): Long { this.contact = contact; return 1L }
        override fun getContactsByStatus(status: ContactStatus): Flow<List<ContactEntity>> = flowOf(listOfNotNull(contact))
        override suspend fun getContact(nxId: String): ContactEntity? = contact?.takeIf { it.nxId == nxId }
        override suspend fun updateStatus(nxId: String, newStatus: ContactStatus): Int = 1
        override suspend fun updateStatusMuted(nxId: String, isMuted: Boolean): Int = 1
        override suspend fun deleteContact(nxId: String): Int = 1
        override fun getPendingReceivedCount(): Flow<Int> = flowOf(0)
        override fun getAllContacts(): Flow<List<ContactEntity>> = flowOf(listOfNotNull(contact))
        override suspend fun updateNickname(nxId: String, nickname: String?): Int = 1
        override suspend fun updateDeviceContactName(nxId: String, deviceContactName: String?): Int = 1
        override fun searchContacts(query: String): Flow<List<ContactEntity>> = flowOf(listOfNotNull(contact))
        override suspend fun updatePeerPhoneSharing(nxId: String, isShared: Boolean, phone: String?): Int = 1
        override suspend fun updateAvatarUrl(nxId: String, avatarUrl: String?): Int = 1
        override suspend fun updateDeviceContactPhotoUri(nxId: String, photoUri: String?): Int = 1
        override suspend fun isUserBlocked(nxId: String): Boolean = false
        override fun isUserBlockedSync(nxId: String): Boolean = false
        override suspend fun getBlockedContactsList(): List<ContactEntity> = emptyList()
    }

    private class LifecycleRatchetDao : RatchetDao {
        private val sessions = linkedMapOf<String, RatchetStateEntity>()
        private val skipped = linkedMapOf<String, SkippedKeyEntity>()
        override suspend fun upsertSession(session: RatchetStateEntity): Long { sessions[session.contactNxId] = session; return 1L }
        override suspend fun getSession(contactNxId: String): RatchetStateEntity? = sessions[contactNxId]
        override suspend fun getSessionById(sessionId: String): RatchetStateEntity? = sessions.values.find { it.sessionId == sessionId }
        override suspend fun deleteSession(contactNxId: String): Int = if (sessions.remove(contactNxId) != null) 1 else 0
        override suspend fun insertSkippedKey(key: SkippedKeyEntity): Long {
            skipped["${key.contactNxId}_${key.sequenceNumber}"] = key
            if (key.ratchetPublicKeyHex.isNotBlank()) skipped["${key.contactNxId}_${key.ratchetPublicKeyHex}_${key.messageIndex}"] = key
            return 1L
        }
        override suspend fun getSkippedKey(contactNxId: String, seq: Int): SkippedKeyEntity? = skipped["${contactNxId}_$seq"]
        override suspend fun getSkippedKeyByHeader(contactNxId: String, ratchetPubHex: String, msgIdx: Int): SkippedKeyEntity? =
            skipped["${contactNxId}_${ratchetPubHex}_$msgIdx"] ?: skipped["${contactNxId}_$msgIdx"]
        override suspend fun deleteSkippedKey(contactNxId: String, seq: Int): Int = if (skipped.remove("${contactNxId}_$seq") != null) 1 else 0
        override suspend fun deleteSkippedKeyByHeader(contactNxId: String, ratchetPubHex: String, msgIdx: Int): Int {
            val k1 = skipped.remove("${contactNxId}_${ratchetPubHex}_$msgIdx")
            val k2 = skipped.remove("${contactNxId}_$msgIdx")
            return if (k1 != null || k2 != null) 1 else 0
        }
        override suspend fun purgeOldSkippedKeys(thresholdTimestamp: Long): Int = 0
        override suspend fun countSkippedKeys(contactNxId: String): Int = skipped.values.count { it.contactNxId == contactNxId }
    }
}
