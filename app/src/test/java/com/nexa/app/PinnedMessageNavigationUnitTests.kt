package com.nexa.app

import com.nexa.app.core.network.ConnectionState
import com.nexa.app.core.proto.NexaWirePacket
import com.nexa.app.domain.model.ChatConversation
import com.nexa.app.domain.model.Message
import com.nexa.app.domain.model.MessageStatus
import com.nexa.app.domain.model.MessageType
import com.nexa.app.domain.model.TransportType
import com.nexa.app.domain.repository.ChatRepository
import com.nexa.app.presentation.chat.ChatUiEvent
import com.nexa.app.presentation.chat.ChatViewModel
import com.nexa.app.presentation.chat.components.formatPinnedMessagePreview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PinnedMessageNavigationUnitTests {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun message(
        id: String,
        text: String,
        timestamp: Long,
        clientSeq: Long,
        isPinned: Boolean = false,
        pinnedExpiresAt: Long? = null,
        isDeleted: Boolean = false
    ): Message = Message(
        packetId = id,
        conversationId = "conv_pin_nav",
        senderNxId = "NX-ALICE",
        recipientNxId = "NX-ME",
        plainTextContent = text,
        status = MessageStatus.DELIVERED,
        timestamp = timestamp,
        isOutgoing = false,
        messageType = MessageType.TEXT,
        clientSeq = clientSeq,
        isPinned = isPinned,
        pinnedExpiresAt = pinnedExpiresAt,
        isDeleted = isDeleted
    )

    private class FakePagedPinnedRepository(
        recentWindow: List<Message>,
        private val archiveHistory: List<Message>,
        initialPinned: List<Message>
    ) : ChatRepository {
        private val messagesFlow = MutableStateFlow(recentWindow)
        val pinnedFlow = MutableStateFlow(initialPinned)
        val unpinnedIds = mutableListOf<String>()
        var loadUntilCalls = 0

        override fun getMessages(conversationId: String): Flow<List<Message>> = messagesFlow

        override suspend fun loadMessagesUntilId(conversationId: String, targetPacketId: String): List<Message> {
            loadUntilCalls++
            val all = (archiveHistory + messagesFlow.value).distinctBy { it.packetId }
            val idx = all.indexOfFirst { it.packetId == targetPacketId }
            return if (idx >= 0) {
                val expanded = all.subList(idx, all.size)
                messagesFlow.value = expanded
                expanded
            } else {
                messagesFlow.value
            }
        }

        override suspend fun getMessageById(packetId: String): Message? {
            return (archiveHistory + messagesFlow.value).firstOrNull { it.packetId == packetId }
        }

        override fun getPinnedMessages(conversationId: String): Flow<List<Message>> = pinnedFlow

        override suspend fun unpinMessage(packetId: String, conversationId: String, recipientNxId: String): Result<Unit> {
            unpinnedIds.add(packetId)
            pinnedFlow.value = pinnedFlow.value.filterNot { it.packetId == packetId }
            return Result.success(Unit)
        }

        override fun getConversations(): Flow<List<ChatConversation>> = flowOf(emptyList())
        override suspend fun sendMessage(recipientNxId: String, text: String, transport: TransportType, destinationPhone: String?): Result<Message> =
            Result.failure(UnsupportedOperationException())
        override suspend fun markConversationRead(conversationId: String) {}
        override suspend fun createOrGetConversation(participantNxId: String, participantName: String?): ChatConversation =
            ChatConversation("conv_pin_nav", participantNxId, participantName ?: participantNxId)
        override fun startConnection() {}
        override fun stopConnection() {}
        override fun getConnectionState(): StateFlow<ConnectionState> = MutableStateFlow(ConnectionState.Connected)
        override suspend fun handleIncomingDataSmsPacket(packet: NexaWirePacket) {}
        override fun sendTypingIndicator(recipientNxId: String, conversationId: String, isTyping: Boolean) {}
        override fun getTypingEvents(): Flow<Pair<String, Boolean>> = flowOf()
    }

    @Test
    fun bannerTapAutoLoadsOlderHistorySent7DaysAgoAndHighlights() = runTest {
        val now = System.currentTimeMillis()
        val sevenDaysAgo = now - 7L * 24L * 60L * 60L * 1000L

        val oldPinnedMsg = message("old_pin_7d", "Flight confirmation from last week", sevenDaysAgo, clientSeq = 1L, isPinned = true)
        val recentMsg = message("recent_50", "See you today", now - 60_000L, clientSeq = 50L)

        val repo = FakePagedPinnedRepository(
            recentWindow = listOf(recentMsg),
            archiveHistory = listOf(oldPinnedMsg),
            initialPinned = listOf(oldPinnedMsg)
        )
        val vm = ChatViewModel(chatRepository = repo, ioDispatcher = testDispatcher)
        val jumpedIds = mutableListOf<String>()
        val collectJob = launch { vm.navigateToMessageFlow.collect { jumpedIds.add(it) } }

        vm.onEvent(ChatUiEvent.Init("conv_pin_nav", "NX-ALICE", "Alice"))
        advanceUntilIdle()

        // Confirm older message is not in initial window yet
        assertTrue(vm.uiState.value.messages.none { it.packetId == "old_pin_7d" })

        vm.onEvent(ChatUiEvent.OnPinnedBannerClicked)
        advanceTimeBy(100)

        assertEquals(1, repo.loadUntilCalls)
        assertTrue(vm.uiState.value.messages.any { it.packetId == "old_pin_7d" })
        assertEquals(listOf("old_pin_7d"), jumpedIds)
        assertEquals("old_pin_7d", vm.uiState.value.highlightedMessageId)

        // Highlight fades out after 1.2s
        advanceTimeBy(1300)
        assertNull(vm.uiState.value.highlightedMessageId)
        collectJob.cancel()
    }

    @Test
    fun repeatedBannerTapsCycleThrough4PinsAndWrapAround() = runTest {
        val now = System.currentTimeMillis()
        val p1 = message("pin_1", "First pin", now - 40_000L, 1L, isPinned = true)
        val p2 = message("pin_2", "Second pin", now - 30_000L, 2L, isPinned = true)
        val p3 = message("pin_3", "Third pin", now - 20_000L, 3L, isPinned = true)
        val p4 = message("pin_4", "Fourth pin", now - 10_000L, 4L, isPinned = true)

        val allMsgs = listOf(p1, p2, p3, p4)
        val repo = FakePagedPinnedRepository(allMsgs, allMsgs, allMsgs)
        val vm = ChatViewModel(chatRepository = repo, ioDispatcher = testDispatcher)
        val jumpedIds = mutableListOf<String>()
        val collectJob = launch { vm.navigateToMessageFlow.collect { jumpedIds.add(it) } }

        vm.onEvent(ChatUiEvent.Init("conv_pin_nav", "NX-ALICE", "Alice"))
        advanceUntilIdle()

        // Tap 5 times -> cycles 0 -> 1 -> 2 -> 3 -> 0
        repeat(5) {
            vm.onEvent(ChatUiEvent.OnPinnedBannerClicked)
            advanceTimeBy(50)
        }

        assertEquals(listOf("pin_1", "pin_2", "pin_3", "pin_4", "pin_1"), jumpedIds)
        assertEquals(1, vm.uiState.value.activePinCursorIndex)
        collectJob.cancel()
    }

    @Test
    fun expiredOrDeletedPinnedMessagesAreAutomaticallyPruned() = runTest {
        val now = System.currentTimeMillis()
        val expiredPin = message(
            id = "pin_expired",
            text = "Expired announcement",
            timestamp = now - 100_000L,
            clientSeq = 1L,
            isPinned = true,
            pinnedExpiresAt = now - 1_000L
        )
        val deletedPin = message(
            id = "pin_deleted",
            text = "Deleted for everyone",
            timestamp = now - 80_000L,
            clientSeq = 2L,
            isPinned = true,
            isDeleted = true
        )
        val validPin = message(
            id = "pin_valid",
            text = "Still active pin",
            timestamp = now - 50_000L,
            clientSeq = 3L,
            isPinned = true,
            pinnedExpiresAt = now + 86_400_000L
        )

        val repo = FakePagedPinnedRepository(
            recentWindow = listOf(validPin),
            archiveHistory = listOf(expiredPin, deletedPin, validPin),
            initialPinned = listOf(expiredPin, deletedPin, validPin)
        )
        val vm = ChatViewModel(chatRepository = repo, ioDispatcher = testDispatcher)
        val jumpedIds = mutableListOf<String>()
        val collectJob = launch { vm.navigateToMessageFlow.collect { jumpedIds.add(it) } }

        vm.onEvent(ChatUiEvent.Init("conv_pin_nav", "NX-ALICE", "Alice"))
        advanceUntilIdle()

        // Expired & deleted pins filtered cleanly on observe
        assertEquals(listOf("pin_valid"), vm.uiState.value.pinnedMessages.map { it.packetId })

        vm.onEvent(ChatUiEvent.OnPinnedBannerClicked)
        advanceUntilIdle()
        assertEquals(listOf("pin_valid"), jumpedIds)

        // Now mark validPin deleted in history while still in pinned list and tap again -> pruned cleanly without crash
        val deletedLater = validPin.copy(isDeleted = true)
        repo.pinnedFlow.value = listOf(deletedLater.copy(isDeleted = false))
        val vm2Repo = FakePagedPinnedRepository(
            recentWindow = emptyList(),
            archiveHistory = listOf(deletedLater),
            initialPinned = listOf(validPin)
        )
        val vm2 = ChatViewModel(chatRepository = vm2Repo, ioDispatcher = testDispatcher)
        vm2.onEvent(ChatUiEvent.Init("conv_pin_nav", "NX-ALICE", "Alice"))
        advanceUntilIdle()

        vm2.onEvent(ChatUiEvent.OnPinnedBannerClicked)
        advanceUntilIdle()
        assertTrue(vm2.uiState.value.pinnedMessages.isEmpty())
        assertTrue(vm2Repo.unpinnedIds.contains("pin_valid"))
        collectJob.cancel()
    }

    @Test
    fun formatPinnedPreviewHandlesTextMediaAndVoiceNotes() {
        val textMsg = message("m1", "Line 1\nLine 2", 1000L, 1L)
        assertEquals("Line 1 Line 2", formatPinnedMessagePreview(textMsg))

        val docMsg = textMsg.copy(messageType = MessageType.DOCUMENT, plainTextContent = "/sdcard/Download/spec.pdf")
        assertEquals("spec.pdf", formatPinnedMessagePreview(docMsg))

        val voiceJson = com.nexa.app.core.audio.VoiceNoteMetadata(
            filePath = "/tmp/v.m4a",
            durationMs = 14000L,
            waveform = emptyList()
        ).toJson()
        val voiceMsg = textMsg.copy(messageType = MessageType.VOICE, plainTextContent = voiceJson)
        assertEquals("Voice message (0:14)", formatPinnedMessagePreview(voiceMsg))
    }
}
