package com.nexa.app

import com.nexa.app.core.ghost.GhostSessionManager
import com.nexa.app.core.ordering.ChatOutboxQueueManager
import com.nexa.app.core.ordering.IncomingSequenceReorderBuffer
import com.nexa.app.core.ordering.OrderedIncomingItem
import com.nexa.app.core.proto.EncryptedMessagePayload
import com.nexa.app.core.proto.NexaWirePacket
import com.nexa.app.core.proto.PacketType
import com.nexa.app.core.util.SafeMessageParser
import com.nexa.app.data.local.dao.SequenceOrderingDao
import com.nexa.app.data.local.entity.ConversationSequenceEntity
import com.nexa.app.data.local.entity.ReorderBufferEntity
import com.nexa.app.data.local.entity.TransferEntity
import com.nexa.app.data.remote.signaling.SignalingMessage
import com.nexa.app.domain.model.Message
import com.nexa.app.domain.model.MessageStatus
import com.nexa.app.domain.model.MessageType
import com.nexa.app.domain.model.TransportType
import com.nexa.app.presentation.chat.ChatTimelineItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList

class CausalMessageOrderingUnitTests {

    private class FakeSequenceOrderingDao : SequenceOrderingDao {
        private val seqStates = mutableMapOf<Pair<String, String>, ConversationSequenceEntity>()
        private val reorderRows = mutableMapOf<Triple<String, String, Long>, ReorderBufferEntity>()

        override suspend fun getSequenceState(conversationId: String, peerNxId: String): ConversationSequenceEntity? {
            return seqStates[conversationId to peerNxId]
        }

        override suspend fun upsertSequenceState(state: ConversationSequenceEntity): Long {
            seqStates[state.conversationId to state.peerNxId] = state
            return 1L
        }

        override suspend fun getMaxMessageClientSeq(conversationId: String): Long = 0L

        override suspend fun getMaxTransferClientSeq(conversationId: String): Long = 0L

        override suspend fun getLatestOutgoingMessageId(conversationId: String): String? = null

        override suspend fun upsertReorderEntry(entry: ReorderBufferEntity): Long {
            reorderRows[Triple(entry.conversationId, entry.senderNxId, entry.clientSeq)] = entry
            return 1L
        }

        override suspend fun getReorderEntries(conversationId: String, senderNxId: String): List<ReorderBufferEntity> {
            return reorderRows.values
                .filter { it.conversationId == conversationId && it.senderNxId == senderNxId }
                .sortedBy { it.clientSeq }
        }

        override suspend fun getStaleReorderEntries(cutoffTimestamp: Long): List<ReorderBufferEntity> {
            return reorderRows.values.filter { it.receivedAt <= cutoffTimestamp }.sortedBy { it.clientSeq }
        }

        override suspend fun deleteReorderEntry(conversationId: String, senderNxId: String, clientSeq: Long): Int {
            return if (reorderRows.remove(Triple(conversationId, senderNxId, clientSeq)) != null) 1 else 0
        }

        override suspend fun getBufferedCount(conversationId: String, senderNxId: String): Int {
            return reorderRows.values.count { it.conversationId == conversationId && it.senderNxId == senderNxId }
        }
    }

    @Test
    fun senderOutbox_largeMediaFollowedByText_preservesStrictFifoAndBlocksSecondDispatch() = runBlocking {
        val dao = FakeSequenceOrderingDao()
        val outbox = ChatOutboxQueueManager(sequenceOrderingDao = dao)
        val events = CopyOnWriteArrayList<String>()
        val reservedOrder = CopyOnWriteArrayList<Pair<String, Long>>()

        val videoStarted = CompletableDeferred<Unit>()
        val allowVideoFinish = CompletableDeferred<Unit>()

        val videoJob = async {
            outbox.reserveAndEnqueue(
                conversationId = "conv_1",
                messageId = "transfer_video_20mb",
                onReserved = { seq ->
                    reservedOrder.add("video" to seq.clientSeq)
                    assertNull(seq.prevMessageId)
                },
                onDispatch = { seq ->
                    events.add("dispatch_start:video:seq=${seq.clientSeq}")
                    videoStarted.complete(Unit)
                    allowVideoFinish.await()
                    events.add("dispatch_end:video:seq=${seq.clientSeq}")
                    "video_done"
                }
            )
        }

        videoStarted.await()

        val textJob = async {
            outbox.reserveAndEnqueue(
                conversationId = "conv_1",
                messageId = "msg_hii",
                onReserved = { seq ->
                    reservedOrder.add("hii" to seq.clientSeq)
                    assertEquals("transfer_video_20mb", seq.prevMessageId)
                },
                onDispatch = { seq ->
                    events.add("dispatch_start:hii:seq=${seq.clientSeq}")
                    events.add("dispatch_end:hii:seq=${seq.clientSeq}")
                    "hii_done"
                }
            )
        }

        delay(60)
        // "Hii" is already reserved at seq=2, but MUST NOT start dispatching while video seq=1 is running
        assertEquals(listOf("video" to 1L, "hii" to 2L), reservedOrder.toList())
        assertEquals(listOf("dispatch_start:video:seq=1"), events.toList())

        allowVideoFinish.complete(Unit)
        assertEquals("video_done", videoJob.await())
        assertEquals("hii_done", textJob.await())

        assertEquals(
            listOf(
                "dispatch_start:video:seq=1",
                "dispatch_end:video:seq=1",
                "dispatch_start:hii:seq=2",
                "dispatch_end:hii:seq=2"
            ),
            events.toList()
        )
    }

    @Test
    fun senderOutbox_chatAUpload_doesNotBlockChatB() = runBlocking {
        val dao = FakeSequenceOrderingDao()
        val outbox = ChatOutboxQueueManager(sequenceOrderingDao = dao)
        val chatAStarted = CompletableDeferred<Unit>()
        val chatARelease = CompletableDeferred<Unit>()

        val chatAJob = launch {
            outbox.reserveAndEnqueue(
                conversationId = "conv_A",
                messageId = "vid_A",
                onReserved = {},
                onDispatch = {
                    chatAStarted.complete(Unit)
                    chatARelease.await()
                }
            )
        }

        chatAStarted.await()

        val chatBSeq = outbox.reserveAndEnqueue(
            conversationId = "conv_B",
            messageId = "msg_B",
            onReserved = {},
            onDispatch = { seq -> seq.clientSeq }
        )

        assertEquals(1L, chatBSeq)
        chatARelease.complete(Unit)
        chatAJob.join()
    }

    @Test
    fun receiverReorderBuffer_outOfOrderTextBeforeVideo_holdsTextAndFlushesInExactOrder() = runBlocking {
        val dao = FakeSequenceOrderingDao()
        val buffer = IncomingSequenceReorderBuffer(sequenceOrderingDao = dao, gapTimeoutMs = 5_000L)
        val committedTimeline = CopyOnWriteArrayList<OrderedIncomingItem>()

        buffer.registerDefaultCommitHandler(ReorderBufferEntity.TYPE_MESSAGE) { item ->
            committedTimeline.add(item)
        }
        buffer.registerDefaultCommitHandler(ReorderBufferEntity.TYPE_TRANSFER) { item ->
            committedTimeline.add(item)
        }

        val textSeq2 = OrderedIncomingItem.MessageItem(
            conversationId = "NX-ALICE_NX-BOB",
            senderNxId = "NX-ALICE",
            packetId = "pkt_hii",
            recipientNxId = "NX-BOB",
            plainTextContent = "Hii",
            status = MessageStatus.DELIVERED.name,
            timestamp = 1002L,
            transportType = TransportType.INTERNET.name,
            clientSeq = 2L,
            prevMessageId = "transfer_1001"
        )

        val videoSeq1 = OrderedIncomingItem.TransferOfferItem(
            conversationId = "NX-ALICE_NX-BOB",
            senderNxId = "NX-ALICE",
            transferId = 1001L,
            recipientNxId = "NX-BOB",
            fileName = "clip.mp4",
            fileSizeBytes = 20_971_520L,
            fileHash = "a".repeat(64),
            totalChunks = 320,
            senderScanReported = "PASSED",
            clientSeq = 1L,
            prevMessageId = null,
            timestamp = 1001L
        )

        // Small text seq=2 arrives FIRST before large video seq=1
        val outcome1 = buffer.submit(textSeq2) { committedTimeline.add(it) }
        assertTrue(outcome1.heldInBuffer)
        assertTrue(committedTimeline.isEmpty())
        assertEquals(1, buffer.getBufferedCount("NX-ALICE_NX-BOB", "NX-ALICE"))

        // Video seq=1 arrives later -> commits Video (seq=1), then immediately flushes "Hii" (seq=2)
        val outcome2 = buffer.submit(videoSeq1) { committedTimeline.add(it) }
        assertFalse(outcome2.heldInBuffer)
        assertEquals(0, buffer.getBufferedCount("NX-ALICE_NX-BOB", "NX-ALICE"))
        assertEquals(2L, buffer.getLastCommittedSequence("NX-ALICE_NX-BOB", "NX-ALICE"))

        assertEquals(2, committedTimeline.size)
        assertEquals("transfer_1001", committedTimeline[0].packetId)
        assertEquals(1L, committedTimeline[0].clientSeq)
        assertEquals("pkt_hii", committedTimeline[1].packetId)
        assertEquals(2L, committedTimeline[1].clientSeq)
    }

    @Test
    fun receiverReorderBuffer_rapidTexts_outOfOrder312_flushes123() = runBlocking {
        val dao = FakeSequenceOrderingDao()
        val buffer = IncomingSequenceReorderBuffer(sequenceOrderingDao = dao, gapTimeoutMs = 5_000L)
        val committed = CopyOnWriteArrayList<Long>()

        fun mkMsg(seq: Long, text: String) = OrderedIncomingItem.MessageItem(
            conversationId = "conv_rapid",
            senderNxId = "NX-PEER",
            packetId = "pkt_$seq",
            recipientNxId = "NX-ME",
            plainTextContent = text,
            status = MessageStatus.DELIVERED.name,
            timestamp = 1000L + seq,
            transportType = TransportType.INTERNET.name,
            clientSeq = seq
        )

        // Arrival order: 3, 1, 2
        val out3 = buffer.submit(mkMsg(3, "3")) { committed.add(it.clientSeq) }
        assertTrue(out3.heldInBuffer)
        assertEquals(emptyList<Long>(), committed.toList())

        val out1 = buffer.submit(mkMsg(1, "1")) { committed.add(it.clientSeq) }
        assertFalse(out1.heldInBuffer)
        assertEquals(listOf(1L), committed.toList())

        val out2 = buffer.submit(mkMsg(2, "2")) { committed.add(it.clientSeq) }
        assertFalse(out2.heldInBuffer)
        assertEquals(listOf(1L, 2L, 3L), committed.toList())
    }

    @Test
    fun receiverReorderBuffer_permanentGapTimeout_flushesHeldMessageSafely() = runBlocking {
        val dao = FakeSequenceOrderingDao()
        val committed = CopyOnWriteArrayList<Long>()
        val buffer = IncomingSequenceReorderBuffer(sequenceOrderingDao = dao, gapTimeoutMs = 80L)
        buffer.registerDefaultCommitHandler(ReorderBufferEntity.TYPE_MESSAGE) { item ->
            committed.add(item.clientSeq)
        }

        val msgSeq2 = OrderedIncomingItem.MessageItem(
            conversationId = "conv_timeout",
            senderNxId = "NX-PEER",
            packetId = "pkt_2",
            recipientNxId = "NX-ME",
            plainTextContent = "After dropped packet",
            status = MessageStatus.DELIVERED.name,
            timestamp = 2000L,
            transportType = TransportType.INTERNET.name,
            clientSeq = 2L
        )

        val outcome = buffer.submit(msgSeq2) { committed.add(it.clientSeq) }
        assertTrue(outcome.heldInBuffer)
        assertEquals(emptyList<Long>(), committed.toList())

        delay(220L)
        assertEquals(listOf(2L), committed.toList())
        assertEquals(2L, buffer.getLastCommittedSequence("conv_timeout", "NX-PEER"))
        assertEquals(0, buffer.getBufferedCount("conv_timeout", "NX-PEER"))
    }

    @Test
    fun wirePayloadAndSignaling_preserveClientSeqAndPrevMessageId() {
        val encodedText = SafeMessageParser.formatOutgoingPayload(
            text = "Hii",
            replyToMessageId = null,
            clientSeq = 7L,
            prevMessageId = "pkt_6"
        )
        val decodedText = SafeMessageParser.parseIncomingPayload(encodedText)
        assertEquals("Hii", decodedText.plainText)
        assertEquals(7L, decodedText.clientSeq)
        assertEquals("pkt_6", decodedText.prevMessageId)

        val encodedMedia = SafeMessageParser.formatOutgoingMediaPayload(
            content = "/data/user/0/meme.webp",
            messageType = MessageType.MEME,
            clientSeq = 8L,
            prevMessageId = "pkt_7"
        )
        val decodedMedia = SafeMessageParser.parseIncomingPayload(encodedMedia)
        assertEquals("/data/user/0/meme.webp", decodedMedia.plainText)
        assertEquals(MessageType.MEME, decodedMedia.messageType)
        assertEquals(8L, decodedMedia.clientSeq)
        assertEquals("pkt_7", decodedMedia.prevMessageId)

        val offer = SignalingMessage.OfferTransfer(
            transferId = 999L,
            fileName = "big_video.mp4",
            fileSizeBytes = 20_000_000L,
            fileHash = "b".repeat(64),
            senderNxId = "NX-A",
            recipientNxId = "NX-B",
            senderScanStatus = "PASSED",
            caption = "Watch this",
            clientSeq = 9L,
            prevMessageId = "pkt_8",
            conversationId = "NX-A_NX-B"
        )
        val parsedOffer = SignalingMessage.fromJson(offer.toJson().toString()) as? SignalingMessage.OfferTransfer
        assertNotNull(parsedOffer)
        assertEquals(9L, parsedOffer!!.clientSeq)
        assertEquals("pkt_8", parsedOffer.prevMessageId)
        assertEquals("NX-A_NX-B", parsedOffer.conversationId)
    }

    @Test
    fun ghostChat_enforcesEphemeralFifoOrderingAndShredsStateOnLeave() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val sentPackets = mutableListOf<NexaWirePacket>()
        val manager = GhostSessionManager(
            scope = scope,
            ghostGapTimeoutMs = 5_000L,
            packetSender = { pkt ->
                sentPackets.add(pkt)
                true
            },
            localNxIdProvider = { "NX-ME" }
        )

        val peerNxId = "NX-GHOST-PEER"
        manager.enterGhostChat(peerNxId, "Ghost Peer", "conv_ghost")

        val g1 = manager.sendGhostMessage(peerNxId, "First ghost media", mediaType = "VIDEO", fileSizeBytes = 20_000_000L)
        val g2 = manager.sendGhostMessage(peerNxId, "Hii")
        assertEquals(1L, g1.clientSeq)
        assertEquals(2L, g2.clientSeq)
        assertEquals(g1.id, g2.prevMessageId)

        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(2, sentPackets.size)
        assertEquals(1L, sentPackets[0].message?.conversationSeq)
        assertEquals(2L, sentPackets[1].message?.conversationSeq)

        // Incoming out-of-order ghost messages from peer: seq=2 arrives before seq=1
        val pkt2 = NexaWirePacket(
            packetId = "ghost_in_2",
            type = PacketType.PACKET_GHOST_MSG,
            senderNxId = peerNxId,
            recipientNxId = "NX-ME",
            timestamp = 5002L,
            message = EncryptedMessagePayload(
                conversationSeq = 2L,
                ciphertext = JSONObject().apply {
                    put("id", "ghost_in_2")
                    put("text", "Hii")
                    put("client_seq", 2L)
                    put("prev_message_id", "ghost_in_1")
                }.toString().toByteArray(Charsets.UTF_8)
            )
        )
        val pkt1 = NexaWirePacket(
            packetId = "ghost_in_1",
            type = PacketType.PACKET_GHOST_MSG,
            senderNxId = peerNxId,
            recipientNxId = "NX-ME",
            timestamp = 5001L,
            message = EncryptedMessagePayload(
                conversationSeq = 1L,
                ciphertext = JSONObject().apply {
                    put("id", "ghost_in_1")
                    put("text", "Video")
                    put("media_type", "VIDEO")
                    put("client_seq", 1L)
                }.toString().toByteArray(Charsets.UTF_8)
            )
        )

        manager.onReceiveGhostMessage(pkt2)
        // Seq=2 is held until seq=1 arrives; only local g1 and g2 exist
        assertEquals(2, manager.getSession(peerNxId)?.messages?.size)

        manager.onReceiveGhostMessage(pkt1)
        val allMsgs = manager.getSession(peerNxId)?.messages.orEmpty()
        assertEquals(4, allMsgs.size)
        val incoming = allMsgs.filter { !it.isOutgoing }
        assertEquals(listOf("ghost_in_1", "ghost_in_2"), incoming.map { it.id })

        manager.leaveGhostChat(null, peerNxId)
        assertNull(manager.getSession(peerNxId))
    }

    @Test
    fun timelineComparator_sortsMixedMessagesAndTransfersByClientSeqEvenWithSkewedTimestamps() {
        val transfer = TransferEntity(
            transferId = 100L,
            conversationId = "conv_1",
            fileName = "big.mp4",
            fileSizeBytes = 20_000_000L,
            localUri = "",
            fileHash = "c".repeat(64),
            chunksCompleted = 0,
            totalChunks = 100,
            status = "PENDING",
            isIncoming = false,
            timestamp = 9_999L, // intentionally larger timestamp
            clientSeq = 1L
        )
        val text = Message(
            packetId = "pkt_hii",
            conversationId = "conv_1",
            senderNxId = "NX-A",
            recipientNxId = "NX-B",
            plainTextContent = "Hii",
            status = MessageStatus.PENDING,
            timestamp = 1_000L, // intentionally smaller timestamp
            isOutgoing = true,
            transportType = TransportType.INTERNET,
            localSequence = 2L,
            clientSeq = 2L
        )

        val sorted = listOf(
            ChatTimelineItem.TextMessageItem(text),
            ChatTimelineItem.MediaTransferItem(transfer)
        ).sortedWith(
            compareBy<ChatTimelineItem>(
                { if (it.clientSeq > 0L) 1 else 0 },
                { it.clientSeq },
                { it.timestamp },
                { it.tieBreakerSeq }
            )
        )

        assertTrue(sorted[0] is ChatTimelineItem.MediaTransferItem)
        assertTrue(sorted[1] is ChatTimelineItem.TextMessageItem)
    }

    @Test
    fun preCompressedVideo_reservesSequenceBeforeTranscodeAndHoldsLaterTextInFifoAndReleasesOnCancel() = runBlocking {
        val outbox = ChatOutboxQueueManager()
        val timeline = Collections.synchronizedList(mutableListOf<String>())
        val videoCompressing = CompletableDeferred<Unit>()
        val dispatchOrder = Collections.synchronizedList(mutableListOf<String>())

        // 1. User picks 20 MB video: slot reserves seq = 1 BEFORE heavy transcode finishes
        val videoSlot = outbox.reserveDeferredEnqueue(
            conversationId = "chat_video_fifo",
            transferId = 1001L,
            messageId = "transfer_1001"
        ) { allocated ->
            assertEquals(1L, allocated.clientSeq)
            assertNull(allocated.prevMessageId)
            timeline += "video_reserved_seq_${allocated.clientSeq}"
        }

        // 2. While video is still transcoding, user immediately sends "Hii"
        val textDeferred = async(Dispatchers.IO) {
            outbox.reserveAndEnqueue(
                conversationId = "chat_video_fifo",
                messageId = "msg_hii",
                onReserved = { allocated ->
                    assertEquals(2L, allocated.clientSeq)
                    assertEquals("transfer_1001", allocated.prevMessageId)
                    timeline += "hii_reserved_seq_${allocated.clientSeq}"
                },
                onDispatch = {
                    dispatchOrder += "hii_dispatched"
                }
            )
        }

        // Give text coroutine time to reserve seq=2 and wait behind the transcoding video lane head
        delay(80)
        assertTrue(dispatchOrder.isEmpty())
        assertTrue(outbox.hasActiveWork("chat_video_fifo"))

        // 3. Video finishes compression and dispatches through the exact reserved lane slot
        val videoDeferred = async(Dispatchers.IO) {
            videoSlot.completeAndAwaitDispatch { allocated ->
                assertEquals(1L, allocated.clientSeq)
                videoCompressing.complete(Unit)
                delay(40)
                dispatchOrder += "video_dispatched"
                "ok"
            }
        }

        videoCompressing.await()
        videoDeferred.await()
        textDeferred.await()

        assertEquals(listOf("video_dispatched", "hii_dispatched"), dispatchOrder)
        assertEquals(listOf("video_reserved_seq_1", "hii_reserved_seq_2"), timeline)

        // 4. Verify cancellation of a deferred slot unblocks subsequent FIFO messages cleanly
        val cancelledSlot = outbox.reserveDeferredEnqueue(
            conversationId = "chat_video_cancel",
            transferId = 2001L,
            messageId = "transfer_2001"
        )
        val afterCancelDispatched = Collections.synchronizedList(mutableListOf<String>())
        val afterCancelJob = async(Dispatchers.IO) {
            outbox.reserveAndEnqueue(
                conversationId = "chat_video_cancel",
                messageId = "msg_after_cancel",
                onReserved = { allocated ->
                    assertEquals(2L, allocated.clientSeq)
                },
                onDispatch = {
                    afterCancelDispatched += "dispatched_after_cancel"
                }
            )
        }
        delay(60)
        assertTrue(afterCancelDispatched.isEmpty())
        cancelledSlot.cancelOrFail(CancellationException("User cancelled transcode"))
        afterCancelJob.await()
        assertEquals(listOf("dispatched_after_cancel"), afterCancelDispatched)
    }
}
