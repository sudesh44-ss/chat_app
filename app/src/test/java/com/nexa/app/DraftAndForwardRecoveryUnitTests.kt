package com.nexa.app

import com.nexa.app.core.forwarding.InMemoryForwardStateStorage
import com.nexa.app.core.forwarding.PendingForwardStateStore
import com.nexa.app.core.network.ConnectionState
import com.nexa.app.data.local.entity.ChatDraftEntity
import com.nexa.app.domain.model.ChatConversation
import com.nexa.app.domain.model.Message
import com.nexa.app.domain.model.MessageStatus
import com.nexa.app.domain.model.MessageType
import com.nexa.app.domain.model.TransportType
import com.nexa.app.domain.repository.ChatRepository
import com.nexa.app.presentation.chat.ChatUiEvent
import com.nexa.app.presentation.chat.ChatViewModel
import com.nexa.app.presentation.chat.ForwardPayload
import com.nexa.app.presentation.chat.components.ForwardTargetItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DraftAndForwardRecoveryUnitTests {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class InMemoryDraftChatRepository(
        private val conversations: List<ChatConversation>,
        initialMessagesByConv: Map<String, List<Message>> = emptyMap()
    ) : ChatRepository {
        val drafts = MutableStateFlow<Map<String, ChatDraftEntity>>(emptyMap())
        private val messagesByConv = initialMessagesByConv.toMutableMap()
        val sentMessages = mutableListOf<Message>()

        override fun getMessages(conversationId: String): Flow<List<Message>> =
            flowOf(messagesByConv[conversationId].orEmpty())

        override fun getConversations(): Flow<List<ChatConversation>> = flowOf(conversations)

        override fun getDraftFlow(conversationId: String): Flow<ChatDraftEntity?> =
            drafts.map { it[conversationId] }

        override suspend fun getDraft(conversationId: String): ChatDraftEntity? {
            if (conversationId.startsWith("ghost_", ignoreCase = true)) return null
            return drafts.value[conversationId]
        }

        override suspend fun saveDraft(
            conversationId: String,
            draftText: String,
            replyToMessageId: String?,
            attachmentDraftReference: String?
        ) {
            saveDraftWithReplyPreview(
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
        ) {
            if (conversationId.isBlank() || conversationId.startsWith("ghost_", ignoreCase = true)) return
            val updated = drafts.value.toMutableMap()
            if (draftText.isBlank() && replyToMessageId.isNullOrBlank() && attachmentDraftReference.isNullOrBlank()) {
                updated.remove(conversationId)
            } else {
                updated[conversationId] = ChatDraftEntity(
                    conversationId = conversationId,
                    draftText = draftText,
                    attachmentDraftReference = attachmentDraftReference,
                    replyToMessageId = replyToMessageId,
                    replyPreviewTitle = replyPreviewTitle,
                    replyPreviewSnippet = replyPreviewSnippet,
                    updatedAt = System.currentTimeMillis()
                )
            }
            drafts.value = updated
        }

        override suspend fun clearDraft(conversationId: String) {
            if (conversationId.startsWith("ghost_", ignoreCase = true)) return
            val updated = drafts.value.toMutableMap()
            updated.remove(conversationId)
            drafts.value = updated
        }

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
            val convId = conversations.firstOrNull {
                it.conversationId == recipientNxId || it.participantNxId == recipientNxId
            }?.conversationId ?: "conv_$recipientNxId"
            val msg = Message(
                packetId = "msg_${sentMessages.size + 1}",
                conversationId = convId,
                senderNxId = "NX-ME",
                recipientNxId = recipientNxId,
                plainTextContent = text,
                status = MessageStatus.SENT,
                timestamp = System.currentTimeMillis(),
                isOutgoing = true,
                replyToMessageId = replyToMessageId,
                isForwarded = isForwarded
            )
            sentMessages.add(msg)
            return Result.success(msg)
        }

        override suspend fun markConversationRead(conversationId: String) {}
        override suspend fun createOrGetConversation(participantNxId: String, participantName: String?): ChatConversation {
            return conversations.firstOrNull { it.participantNxId == participantNxId }
                ?: ChatConversation("conv_$participantNxId", participantNxId, participantName ?: participantNxId)
        }
        override fun startConnection() {}
        override fun stopConnection() {}
        override fun getConnectionState(): StateFlow<ConnectionState> =
            MutableStateFlow(ConnectionState.Connected)
        override suspend fun handleIncomingDataSmsPacket(packet: com.nexa.app.core.proto.NexaWirePacket) {}
        override fun sendTypingIndicator(recipientNxId: String, conversationId: String, isTyping: Boolean) {}
        override fun getTypingEvents(): Flow<Pair<String, Boolean>> = flowOf()
    }

    @Test
    fun draftTextPersistsAcrossReopenAndClearsOnSend() = runTest {
        val conv = ChatConversation(
            conversationId = "conv_alice",
            participantNxId = "NX-ALICE",
            participantName = "Alice",
            lastMessageText = "Earlier msg",
            lastMessageTimestamp = 1000L
        )
        val repo = InMemoryDraftChatRepository(listOf(conv))

        val vm1 = ChatViewModel(chatRepository = repo, ioDispatcher = testDispatcher)
        vm1.onEvent(ChatUiEvent.Init("conv_alice", "NX-ALICE", "Alice"))
        advanceUntilIdle()

        vm1.onEvent(ChatUiEvent.OnInputTextChanged("Hey Alice, let's meet at 7"))
        advanceTimeBy(300)
        advanceUntilIdle()

        val savedDraft = repo.getDraft("conv_alice")
        assertNotNull(savedDraft)
        assertEquals("Hey Alice, let's meet at 7", savedDraft?.draftText)

        // Simulate process death / reopen with fresh ViewModel
        val vm2 = ChatViewModel(chatRepository = repo, ioDispatcher = testDispatcher)
        vm2.onEvent(ChatUiEvent.Init("conv_alice", "NX-ALICE", "Alice"))
        advanceUntilIdle()

        assertEquals("Hey Alice, let's meet at 7", vm2.uiState.value.inputText)

        // Sending clears the draft cleanly
        vm2.onEvent(ChatUiEvent.SendMessage)
        advanceUntilIdle()

        assertEquals("", vm2.uiState.value.inputText)
        assertNull(repo.getDraft("conv_alice"))
    }

    @Test
    fun replyQuoteAndDraftTextBothRestoreAfterRestart() = runTest {
        val conv = ChatConversation(
            conversationId = "group_team",
            participantNxId = "group_team",
            participantName = "Core Team",
            chatType = "GROUP",
            lastMessageText = "Check build",
            lastMessageTimestamp = 2000L
        )
        val originalMsg = Message(
            packetId = "pkt_reply_99",
            conversationId = "group_team",
            senderNxId = "NX-BOB",
            recipientNxId = "group_team",
            plainTextContent = "Did tests pass?",
            status = MessageStatus.DELIVERED,
            timestamp = 1900L,
            isOutgoing = false
        )
        val repo = InMemoryDraftChatRepository(
            conversations = listOf(conv),
            initialMessagesByConv = mapOf("group_team" to listOf(originalMsg))
        )

        val vm1 = ChatViewModel(chatRepository = repo, ioDispatcher = testDispatcher)
        vm1.onEvent(ChatUiEvent.Init("group_team", "group_team", "Core Team"))
        advanceUntilIdle()

        vm1.onEvent(ChatUiEvent.SetReplyingMessage(originalMsg))
        vm1.onEvent(ChatUiEvent.OnInputTextChanged("All green!"))
        advanceTimeBy(300)
        advanceUntilIdle()

        val draft = repo.getDraft("group_team")
        assertNotNull(draft)
        assertEquals("pkt_reply_99", draft?.replyToMessageId)
        assertEquals("Did tests pass?", draft?.replyPreviewSnippet)
        assertEquals("All green!", draft?.draftText)

        // Fresh ViewModel restores BOTH quoted reply banner + draft text
        val vm2 = ChatViewModel(chatRepository = repo, ioDispatcher = testDispatcher)
        vm2.onEvent(ChatUiEvent.Init("group_team", "group_team", "Core Team"))
        advanceUntilIdle()

        assertEquals("All green!", vm2.uiState.value.inputText)
        assertEquals("pkt_reply_99", vm2.uiState.value.replyingToMessage?.packetId)
        assertEquals("Did tests pass?", vm2.uiState.value.restoredReplySnippet)

        // Cancelling reply removes reply quote from persistent draft
        vm2.onEvent(ChatUiEvent.CancelReply)
        advanceUntilIdle()

        val updatedDraft = repo.getDraft("group_team")
        assertNull(updatedDraft?.replyToMessageId)
        assertEquals("All green!", updatedDraft?.draftText)
    }

    @Test
    fun interruptedForwardRestoresPickerAndSelectionAndClearsOnSendOrDismiss() = runTest {
        val conv1 = ChatConversation("conv_alice", "NX-ALICE", "Alice", lastMessageTimestamp = 3000L)
        val conv2 = ChatConversation("conv_bob", "NX-BOB", "Bob", lastMessageTimestamp = 2000L)
        val group1 = ChatConversation("group_dev", "group_dev", "Devs", chatType = "GROUP", lastMessageTimestamp = 1500L)
        val targetMsg = Message(
            packetId = "pkt_fwd_1",
            conversationId = "conv_alice",
            senderNxId = "NX-ALICE",
            recipientNxId = "NX-ME",
            plainTextContent = "Important spec doc",
            status = MessageStatus.DELIVERED,
            timestamp = 2500L,
            isOutgoing = false,
            messageType = MessageType.TEXT
        )
        val repo = InMemoryDraftChatRepository(
            conversations = listOf(conv1, conv2, group1),
            initialMessagesByConv = mapOf("conv_alice" to listOf(targetMsg))
        )
        val store = PendingForwardStateStore(InMemoryForwardStateStorage())

        // Session 1: Open forward picker & select Bob + Devs, then kill app before tapping Send
        val vm1 = ChatViewModel(chatRepository = repo, pendingForwardStateStore = store, ioDispatcher = testDispatcher)
        vm1.onEvent(ChatUiEvent.Init("conv_alice", "NX-ALICE", "Alice"))
        advanceUntilIdle()

        vm1.onEvent(ChatUiEvent.OpenForwardPicker(ForwardPayload.TextMessage(targetMsg)))
        advanceUntilIdle()
        vm1.onEvent(ChatUiEvent.UpdateForwardSelection(setOf("conv_bob", "group_dev")))
        advanceUntilIdle()

        // Session 2: App restarts and reopens conv_alice -> Forward picker & selections auto-restore
        val vm2 = ChatViewModel(chatRepository = repo, pendingForwardStateStore = store, ioDispatcher = testDispatcher)
        vm2.onEvent(ChatUiEvent.Init("conv_alice", "NX-ALICE", "Alice"))
        advanceUntilIdle()

        assertTrue(vm2.uiState.value.showForwardPicker)
        assertEquals(setOf("conv_bob", "group_dev"), vm2.uiState.value.selectedForwardTargetIds)
        val restoredPayload = vm2.uiState.value.pendingForwardPayload as? ForwardPayload.TextMessage
        assertNotNull(restoredPayload)
        assertEquals("pkt_fwd_1", restoredPayload?.message?.packetId)

        // Dismiss clears persisted state so next reopen stays clean
        vm2.onEvent(ChatUiEvent.DismissForwardPicker)
        advanceUntilIdle()
        assertFalse(vm2.uiState.value.showForwardPicker)
        assertNull(store.getPendingForward("conv_alice"))

        // Re-open, select Bob, and ConfirmForward -> delivers & clears persisted forward state
        vm2.onEvent(ChatUiEvent.OpenForwardPicker(ForwardPayload.TextMessage(targetMsg)))
        advanceUntilIdle()
        vm2.onEvent(
            ChatUiEvent.ConfirmForward(
                listOf(ForwardTargetItem(conversationId = "conv_bob", targetNxId = "NX-BOB", displayName = "Bob"))
            )
        )
        advanceUntilIdle()
        assertNull(store.getPendingForward("conv_alice"))
        assertTrue(repo.sentMessages.any { it.recipientNxId == "NX-BOB" && it.isForwarded })
    }

    @Test
    fun ghostChatNeverPersistsDraftsOrPendingForwards() = runTest {
        val ghostConv = ChatConversation("ghost_nx_bob", "NX-BOB", "Bob Ghost", lastMessageTimestamp = 4000L)
        val ghostMsg = Message(
            packetId = "ghost_pkt_1",
            conversationId = "ghost_nx_bob",
            senderNxId = "NX-BOB",
            recipientNxId = "NX-ME",
            plainTextContent = "Burn after reading",
            status = MessageStatus.DELIVERED,
            timestamp = 3900L,
            isOutgoing = false
        )
        val repo = InMemoryDraftChatRepository(
            conversations = listOf(ghostConv),
            initialMessagesByConv = mapOf("ghost_nx_bob" to listOf(ghostMsg))
        )
        val store = PendingForwardStateStore(InMemoryForwardStateStorage())

        val vm = ChatViewModel(chatRepository = repo, pendingForwardStateStore = store, ioDispatcher = testDispatcher)
        vm.onEvent(ChatUiEvent.Init("ghost_nx_bob", "NX-BOB", "Bob Ghost"))
        advanceUntilIdle()

        vm.onEvent(ChatUiEvent.SetReplyingMessage(ghostMsg))
        vm.onEvent(ChatUiEvent.OnInputTextChanged("Secret ghost draft"))
        vm.onEvent(ChatUiEvent.FlushDraft)
        vm.onEvent(ChatUiEvent.OpenForwardPicker(ForwardPayload.TextMessage(ghostMsg)))
        advanceTimeBy(300)
        advanceUntilIdle()

        assertTrue(repo.drafts.value.isEmpty())
        assertNull(store.getPendingForward())
    }
}
