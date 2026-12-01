package com.nexa.app

import com.nexa.app.core.network.ConnectionState
import com.nexa.app.core.proto.NexaWirePacket
import com.nexa.app.data.local.entity.TransferEntity
import com.nexa.app.domain.model.ChatConversation
import com.nexa.app.domain.model.Message
import com.nexa.app.domain.model.MessageStatus
import com.nexa.app.domain.model.MessageType
import com.nexa.app.domain.model.TransportType
import com.nexa.app.domain.repository.ChatRepository
import com.nexa.app.presentation.chat.ChatDateSearchResolver
import com.nexa.app.presentation.chat.ChatUiEvent
import com.nexa.app.presentation.chat.ChatViewModel
import com.nexa.app.presentation.chat.DateSearchResolution
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class DateJumpSearchUnitTests {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun msg(
        id: String,
        timestamp: Long,
        clientSeq: Long = 0L
    ): Message = Message(
        packetId = id,
        conversationId = "conv_date_test",
        senderNxId = "NX-ALICE",
        recipientNxId = "NX-ME",
        plainTextContent = "Message $id",
        status = MessageStatus.DELIVERED,
        timestamp = timestamp,
        isOutgoing = false,
        messageType = MessageType.TEXT,
        clientSeq = clientSeq
    )

    private class FakeDateChatRepository(
        private val messages: List<Message>
    ) : ChatRepository {
        override fun getMessages(conversationId: String): Flow<List<Message>> = flowOf(messages)
        override fun getConversations(): Flow<List<ChatConversation>> = flowOf(emptyList())
        override suspend fun sendMessage(recipientNxId: String, text: String, transport: TransportType, destinationPhone: String?): Result<Message> =
            Result.failure(UnsupportedOperationException())
        override suspend fun markConversationRead(conversationId: String) {}
        override suspend fun createOrGetConversation(participantNxId: String, participantName: String?): ChatConversation =
            ChatConversation("conv_date_test", participantNxId, participantName ?: participantNxId)
        override fun startConnection() {}
        override fun stopConnection() {}
        override fun getConnectionState(): StateFlow<ConnectionState> = MutableStateFlow(ConnectionState.Connected)
        override suspend fun handleIncomingDataSmsPacket(packet: NexaWirePacket) {}
        override fun sendTypingIndicator(recipientNxId: String, conversationId: String, isTyping: Boolean) {}
        override fun getTypingEvents(): Flow<Pair<String, Boolean>> = flowOf()
    }

    @Test
    fun exactDateMatchSelectsFirstMessageOfChosenDate() {
        val zone = ZoneId.of("Asia/Kolkata")
        val oct30 = LocalDate.of(2026, 10, 30)
        val nov2 = LocalDate.of(2026, 11, 2)

        val messages = listOf(
            msg("oct30_1", oct30.atTime(9, 0).atZone(zone).toInstant().toEpochMilli(), clientSeq = 1L),
            msg("nov2_2_later", nov2.atTime(18, 30).atZone(zone).toInstant().toEpochMilli(), clientSeq = 3L),
            msg("nov2_1_first", nov2.atTime(10, 15).atZone(zone).toInstant().toEpochMilli(), clientSeq = 2L)
        )

        val resolution = ChatDateSearchResolver.resolveNearestDateTarget(
            selectedDate = nov2,
            messages = messages,
            zoneId = zone
        ) as DateSearchResolution.Matched

        assertTrue(resolution.isExactMatch)
        assertEquals(nov2, resolution.matchedDate)
        assertEquals("nov2_1_first", resolution.targetId)
    }

    @Test
    fun missingSelectedDateBetweenDatesJumpsForwardToNearestNextDateFirstItem() {
        val zone = ZoneId.of("Asia/Kolkata")
        val oct30 = LocalDate.of(2026, 10, 30)
        val nov1 = LocalDate.of(2026, 11, 1)
        val nov2 = LocalDate.of(2026, 11, 2)
        val nov5 = LocalDate.of(2026, 11, 5)

        val messages = listOf(
            msg("oct30_1", oct30.atTime(11, 0).atZone(zone).toInstant().toEpochMilli(), clientSeq = 1L),
            msg("nov2_first", nov2.atTime(8, 0).atZone(zone).toInstant().toEpochMilli(), clientSeq = 2L),
            msg("nov2_second", nov2.atTime(19, 0).atZone(zone).toInstant().toEpochMilli(), clientSeq = 3L),
            msg("nov5_first", nov5.atTime(12, 0).atZone(zone).toInstant().toEpochMilli(), clientSeq = 4L)
        )

        val resolution = ChatDateSearchResolver.resolveNearestDateTarget(
            selectedDate = nov1,
            messages = messages,
            zoneId = zone
        ) as DateSearchResolution.Matched

        assertFalse(resolution.isExactMatch)
        assertEquals(nov1, resolution.selectedDate)
        assertEquals(nov2, resolution.matchedDate)
        assertEquals("nov2_first", resolution.targetId)
        assertEquals(
            "No messages on 1 Nov \u00b7 Jumped to 2 Nov",
            ChatDateSearchResolver.formatJumpPillMessage(resolution.selectedDate, resolution.matchedDate)
        )
    }

    @Test
    fun dateAfterLastMessageFallsBackToFirstMessageOfNearestPrecedingDate() {
        val zone = ZoneId.of("Asia/Kolkata")
        val oct25 = LocalDate.of(2026, 10, 25)
        val oct30 = LocalDate.of(2026, 10, 30)
        val nov10 = LocalDate.of(2026, 11, 10)

        val messages = listOf(
            msg("oct25_1", oct25.atTime(14, 0).atZone(zone).toInstant().toEpochMilli(), clientSeq = 1L),
            msg("oct30_1_first", oct30.atTime(9, 10).atZone(zone).toInstant().toEpochMilli(), clientSeq = 2L),
            msg("oct30_2_last", oct30.atTime(22, 45).atZone(zone).toInstant().toEpochMilli(), clientSeq = 3L)
        )

        val resolution = ChatDateSearchResolver.resolveNearestDateTarget(
            selectedDate = nov10,
            messages = messages,
            zoneId = zone
        ) as DateSearchResolution.Matched

        assertFalse(resolution.isExactMatch)
        assertEquals(nov10, resolution.selectedDate)
        assertEquals(oct30, resolution.matchedDate)
        assertEquals("oct30_1_first", resolution.targetId)
        assertEquals(
            "No messages on 10 Nov \u00b7 Jumped to 30 Oct",
            ChatDateSearchResolver.formatJumpPillMessage(resolution.selectedDate, resolution.matchedDate)
        )
    }

    @Test
    fun timezoneMidnightBoundary2359Vs0001SeparatesCalendarDaysAccurately() {
        val istZone = ZoneId.of("Asia/Kolkata")
        val utcZone = ZoneId.of("UTC")

        // 2026-10-31 23:59:00 IST == 2026-10-31 18:29:00 UTC
        val beforeMidnightIst = LocalDateTime.of(2026, 10, 31, 23, 59).atZone(istZone).toInstant().toEpochMilli()
        // 2026-11-01 00:01:00 IST == 2026-10-31 18:31:00 UTC (same UTC day, next IST day!)
        val afterMidnightIst = LocalDateTime.of(2026, 11, 1, 0, 1).atZone(istZone).toInstant().toEpochMilli()

        val items = listOf(
            msg("msg_2359", beforeMidnightIst, clientSeq = 1L),
            msg("msg_0001", afterMidnightIst, clientSeq = 2L)
        )

        val nov1IstResolution = ChatDateSearchResolver.resolveNearestDateTarget(
            selectedDate = LocalDate.of(2026, 11, 1),
            messages = items,
            zoneId = istZone
        ) as DateSearchResolution.Matched
        assertTrue(nov1IstResolution.isExactMatch)
        assertEquals("msg_0001", nov1IstResolution.targetId)

        val oct31IstResolution = ChatDateSearchResolver.resolveNearestDateTarget(
            selectedDate = LocalDate.of(2026, 10, 31),
            messages = items,
            zoneId = istZone
        ) as DateSearchResolution.Matched
        assertTrue(oct31IstResolution.isExactMatch)
        assertEquals("msg_2359", oct31IstResolution.targetId)

        // Under UTC, both fall on Oct 31, so searching Nov 1 in UTC jumps back to first message on Oct 31
        val nov1UtcResolution = ChatDateSearchResolver.resolveNearestDateTarget(
            selectedDate = LocalDate.of(2026, 11, 1),
            messages = items,
            zoneId = utcZone
        ) as DateSearchResolution.Matched
        assertFalse(nov1UtcResolution.isExactMatch)
        assertEquals(LocalDate.of(2026, 10, 31), nov1UtcResolution.matchedDate)
        assertEquals("msg_2359", nov1UtcResolution.targetId)
    }

    @Test
    fun transferItemsParticipateInNearestDateResolution() {
        val zone = ZoneId.of("Asia/Kolkata")
        val nov2 = LocalDate.of(2026, 11, 2)
        val nov1 = LocalDate.of(2026, 11, 1)

        val transfer = TransferEntity(
            transferId = 77L,
            conversationId = "conv_date_test",
            fileName = "report.pdf",
            fileSizeBytes = 1024L,
            localUri = "content://test/77",
            fileHash = "hash77",
            chunksCompleted = 1,
            totalChunks = 1,
            status = "COMPLETED",
            isIncoming = false,
            timestamp = nov2.atTime(9, 0).atZone(zone).toInstant().toEpochMilli(),
            clientSeq = 1L
        )

        val resolution = ChatDateSearchResolver.resolveNearestDateTarget(
            selectedDate = nov1,
            messages = emptyList(),
            transfers = listOf(transfer),
            zoneId = zone
        ) as DateSearchResolution.Matched

        assertFalse(resolution.isExactMatch)
        assertEquals("transfer_77", resolution.targetId)
        assertEquals(nov2, resolution.matchedDate)
    }

    @Test
    fun viewModelSelectDateEmitsJumpNoticeHighlightsAndHandlesEmptyChat() = runTest {
        val zone = ZoneId.systemDefault()
        val nov1 = LocalDate.of(2026, 11, 1)
        val nov2 = LocalDate.of(2026, 11, 2)
        val nov2Msg = msg("pkt_nov2_first", nov2.atTime(10, 0).atZone(zone).toInstant().toEpochMilli(), clientSeq = 1L)

        val vm = ChatViewModel(
            chatRepository = FakeDateChatRepository(listOf(nov2Msg)),
            ioDispatcher = testDispatcher
        )
        vm.onEvent(ChatUiEvent.Init("conv_date_test", "NX-ALICE", "Alice"))
        advanceUntilIdle()

        val navDeferred = async { vm.navigateToMessageFlow.first() }
        val nov1Epoch = nov1.atStartOfDay(zone).toInstant().toEpochMilli()
        vm.onEvent(ChatUiEvent.SelectDate(nov1Epoch))
        advanceTimeBy(100)

        assertEquals("pkt_nov2_first", navDeferred.await())
        assertEquals("pkt_nov2_first", vm.uiState.value.highlightedMessageId)
        assertEquals(
            ChatDateSearchResolver.formatJumpPillMessage(nov1, nov2),
            vm.uiState.value.dateJumpNotice
        )

        // Highlight clears after ~1.2s
        advanceTimeBy(1300)
        assertNull(vm.uiState.value.highlightedMessageId)

        // Auto-dismissing jump notice clears cleanly
        advanceUntilIdle()
        assertNull(vm.uiState.value.dateJumpNotice)

        // Empty chat guard
        val emptyVm = ChatViewModel(
            chatRepository = FakeDateChatRepository(emptyList()),
            ioDispatcher = testDispatcher
        )
        emptyVm.onEvent(ChatUiEvent.Init("conv_empty", "NX-BOB", "Bob"))
        advanceUntilIdle()

        emptyVm.onEvent(ChatUiEvent.SelectDate(nov1Epoch))
        advanceUntilIdle()
        assertEquals("No messages in this chat yet.", emptyVm.uiState.value.errorMessage)
    }
}
