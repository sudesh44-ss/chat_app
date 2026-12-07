package com.nexa.app

import com.nexa.app.core.network.ConnectionState
import com.nexa.app.core.proto.NexaWirePacket
import com.nexa.app.core.util.SafeMessageParser
import com.nexa.app.data.local.entity.ChatDraftEntity
import com.nexa.app.data.local.entity.TransferEntity
import com.nexa.app.domain.model.ChatConversation
import com.nexa.app.domain.model.Message
import com.nexa.app.domain.model.MessageStatus
import com.nexa.app.domain.model.MessageType
import com.nexa.app.domain.model.TransportType
import com.nexa.app.domain.repository.ChatRepository
import com.nexa.app.presentation.chat.ChatTimelineItem
import com.nexa.app.presentation.chat.ChatUiEvent
import com.nexa.app.presentation.chat.ChatViewModel
import com.nexa.app.presentation.chat.components.QuotedMessageHelper
import com.nexa.app.presentation.chat.components.ReplyQuoteFormatter
import com.nexa.app.presentation.chat.components.ReplyQuoteMediaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MediaAndFileReplyUnitTests {

    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun sampleTransfer(
        id: Long = 101L,
        fileName: String = "NEXA_Protocol_Architecture.pdf",
        sizeBytes: Long = 4_823_449L, // ~4.6 MB
        isIncoming: Boolean = true,
        status: String = "COMPLETED",
        securityState: String = "SAFE",
        localUri: String = ""
    ) = TransferEntity(
        transferId = id,
        conversationId = "conv_rohit",
        fileName = fileName,
        fileSizeBytes = sizeBytes,
        localUri = localUri,
        fileHash = "sha256-test",
        chunksCompleted = 10,
        totalChunks = 10,
        status = status,
        isIncoming = isIncoming,
        timestamp = 1_700_000_000_000L,
        securityState = securityState
    )

    @Test
    fun `document transfer builds formatted ReplyQuoteModel with filename and size`() {
        val pdfTransfer = sampleTransfer()
        val quote = ReplyQuoteFormatter.fromTransfer(
            transfer = pdfTransfer,
            participantNxId = "NX-ROHIT",
            participantName = "Rohit",
            checkLocalFile = false
        )

        assertEquals("transfer_101", quote.replyToMessageId)
        assertEquals("Rohit", quote.senderDisplayName)
        assertEquals(ReplyQuoteMediaType.DOCUMENT, quote.mediaType)
        assertTrue(quote.previewSnippet.startsWith("📄 NEXA_Protocol_Architecture.pdf · "))
        assertNull(quote.thumbnailUri)
    }

    @Test
    fun `quarantined or blocked transfer quotes safely without exposing purged thumbnail bytes`() {
        val blockedImg = sampleTransfer(
            id = 202L,
            fileName = "payload_exploit.png",
            securityState = "BLOCKED",
            status = "SCAN_FAILED",
            localUri = "/data/user/0/com.nexa.app/cache/quarantine/payload_exploit.png"
        )
        val quote = ReplyQuoteFormatter.fromTransfer(
            transfer = blockedImg,
            participantNxId = "NX-ROHIT",
            participantName = "Rohit",
            checkLocalFile = false
        )

        assertEquals(ReplyQuoteMediaType.IMAGE, quote.mediaType)
        assertTrue(quote.previewSnippet.contains("payload_exploit.png"))
        assertTrue(quote.previewSnippet.contains("Blocked / Purged"))
        assertNull(quote.thumbnailUri)
    }

    @Test
    fun `verified image and video transfers populate thumbnailUri cleanly`() {
        val safeImage = sampleTransfer(
            id = 301L,
            fileName = "sunset.jpg",
            localUri = "/storage/emulated/0/Pictures/sunset.jpg",
            isIncoming = false
        )
        val imageQuote = ReplyQuoteFormatter.fromTransfer(
            transfer = safeImage,
            participantNxId = "NX-ROHIT",
            participantName = "Rohit",
            checkLocalFile = false
        )
        assertEquals(ReplyQuoteMediaType.IMAGE, imageQuote.mediaType)
        assertEquals("You", imageQuote.senderDisplayName)
        assertEquals("🖼️ Photo · sunset.jpg", imageQuote.previewSnippet)
        assertEquals("/storage/emulated/0/Pictures/sunset.jpg", imageQuote.thumbnailUri)

        val safeVideo = sampleTransfer(
            id = 302L,
            fileName = "demo_clip.mp4",
            localUri = "/storage/emulated/0/Movies/demo_clip.mp4"
        )
        val videoQuote = ReplyQuoteFormatter.fromTransfer(
            transfer = safeVideo,
            participantNxId = "NX-ROHIT",
            participantName = "Rohit",
            checkLocalFile = false
        )
        assertEquals(ReplyQuoteMediaType.VIDEO, videoQuote.mediaType)
        assertEquals("🎬 Video · demo_clip.mp4", videoQuote.previewSnippet)
        assertEquals("/storage/emulated/0/Movies/demo_clip.mp4", videoQuote.thumbnailUri)
    }

    @Test
    fun `voice note and audio message populate Voice Note duration and Audio track quotes`() {
        val voiceMsg = Message(
            packetId = "pkt-v1",
            conversationId = "conv_rohit",
            senderNxId = "NX-ROHIT",
            recipientNxId = "NX-ME",
            plainTextContent = """{"type":"VOICE_NOTE","filePath":"/tmp/vn.m4a","durationMs":14500,"waveform":[0.4,0.8]}""",
            status = MessageStatus.DELIVERED,
            timestamp = 1_700_000_010_000L,
            isOutgoing = false,
            messageType = MessageType.VOICE
        )
        val voiceQuote = ReplyQuoteFormatter.fromMessage(voiceMsg, "Rohit")
        assertEquals(ReplyQuoteMediaType.VOICE_NOTE, voiceQuote.mediaType)
        assertEquals("🎙️ Voice Note (0:14)", voiceQuote.previewSnippet)

        val audioMsg = Message(
            packetId = "pkt-a1",
            conversationId = "conv_rohit",
            senderNxId = "NX-ROHIT",
            recipientNxId = "NX-ME",
            plainTextContent = """{"type":"AUDIO_FILE","filePath":"/tmp/lofi.mp3","durationMs":180000,"isAudioFile":true,"fileName":"lofi_beats.mp3"}""",
            status = MessageStatus.DELIVERED,
            timestamp = 1_700_000_020_000L,
            isOutgoing = false,
            messageType = MessageType.AUDIO
        )
        val audioQuote = ReplyQuoteFormatter.fromMessage(audioMsg, "Rohit")
        assertEquals(ReplyQuoteMediaType.AUDIO, audioQuote.mediaType)
        assertEquals("🎵 lofi_beats.mp3", audioQuote.previewSnippet)
    }

    @Test
    fun `file reply persists across ChatDraftEntity and sends replyToMessageId with E2EE quote metadata`() = testScope.runTest {
        val repo = FakeMediaReplyChatRepository()
        val vm = ChatViewModel(chatRepository = repo, ioDispatcher = testDispatcher)

        vm.onEvent(ChatUiEvent.Init("conv_rohit", "NX-ROHIT", "Rohit"))
        advanceUntilIdle()

        val pdfTransfer = sampleTransfer()
        vm.onEvent(ChatUiEvent.SetReplyingMessage(message = null, transfer = pdfTransfer))
        vm.onEvent(ChatUiEvent.OnInputTextChanged("Check page 3 of this PDF"))
        advanceUntilIdle()

        val savedDraft = repo.getDraft("conv_rohit")
        assertNotNull(savedDraft)
        assertEquals("transfer_101", savedDraft!!.replyToMessageId)
        assertEquals("Rohit", savedDraft.replyPreviewTitle)
        assertTrue(savedDraft.replyPreviewSnippet!!.contains("NEXA_Protocol_Architecture.pdf"))
        assertEquals(ReplyQuoteMediaType.DOCUMENT.name, savedDraft.replyMediaType)

        // Simulate app restart with fresh ViewModel -> draft + file quote banner restored
        val restoredVm = ChatViewModel(chatRepository = repo, ioDispatcher = testDispatcher)
        restoredVm.onEvent(ChatUiEvent.Init("conv_rohit", "NX-ROHIT", "Rohit"))
        advanceUntilIdle()

        val restoredState = restoredVm.uiState.value
        assertEquals("Check page 3 of this PDF", restoredState.inputText)
        assertNotNull(restoredState.activeReplyQuote)
        assertEquals("transfer_101", restoredState.activeReplyQuote!!.replyToMessageId)
        assertEquals(ReplyQuoteMediaType.DOCUMENT, restoredState.activeReplyQuote!!.mediaType)

        // Send reply -> sends replyToMessageId & quote metadata cleanly
        restoredVm.onEvent(ChatUiEvent.SendMessage)
        advanceUntilIdle()

        assertEquals("transfer_101", repo.lastSentReplyToId)
        assertTrue(repo.lastSentQuoteSnippet!!.contains("NEXA_Protocol_Architecture.pdf"))

        // Verify E2EE wire payload preserves file quote metadata
        val wire = SafeMessageParser.formatOutgoingPayload(
            text = "Check page 3 of this PDF",
            replyToMessageId = repo.lastSentReplyToId,
            replyToSenderNxId = repo.lastSentQuoteSender,
            replyToSnippet = repo.lastSentQuoteSnippet
        )
        val parsed = SafeMessageParser.parseIncomingPayload(wire)
        assertEquals("transfer_101", parsed.replyToMessageId)
        assertEquals("Rohit", parsed.replyToSenderNxId)
        assertTrue(parsed.replyToSnippet!!.contains("NEXA_Protocol_Architecture.pdf"))

        // Verify tap-to-jump resolves MediaTransferItem in timeline & QuotedMessageHelper renders card
        val timeline = listOf<ChatTimelineItem>(
            ChatTimelineItem.MediaTransferItem(pdfTransfer),
            ChatTimelineItem.TextMessageItem(
                Message(
                    packetId = "msg-reply",
                    conversationId = "conv_rohit",
                    senderNxId = "NX-ME",
                    recipientNxId = "NX-ROHIT",
                    plainTextContent = "Check page 3 of this PDF",
                    status = MessageStatus.SENT,
                    timestamp = 1_700_000_005_000L,
                    isOutgoing = true,
                    replyToMessageId = "transfer_101",
                    replyToSenderNxId = "Rohit",
                    replyToSnippet = parsed.replyToSnippet
                )
            )
        )
        val jumpIdx = timeline.indexOfFirst { item ->
            (item is ChatTimelineItem.TextMessageItem && item.message.packetId == parsed.replyToMessageId) ||
                (item is ChatTimelineItem.MediaTransferItem && item.timelineId == parsed.replyToMessageId)
        }
        assertEquals(0, jumpIdx)

        val resolvedCard = QuotedMessageHelper.resolveDisplayInfo(
            originalMessage = null,
            fallbackSenderName = "Rohit",
            fallbackSnippet = parsed.replyToSnippet,
            originalTransfer = pdfTransfer
        )
        assertTrue(resolvedCard.previewText.contains("NEXA_Protocol_Architecture.pdf"))
    }

    private class FakeMediaReplyChatRepository : ChatRepository {
        private val drafts = mutableMapOf<String, ChatDraftEntity>()
        private val messagesFlow = MutableStateFlow<List<Message>>(emptyList())
        private val connectionFlow = MutableStateFlow<ConnectionState>(ConnectionState.Connected)
        var lastSentReplyToId: String? = null
        var lastSentQuoteSender: String? = null
        var lastSentQuoteSnippet: String? = null

        override fun getMessages(conversationId: String): Flow<List<Message>> = messagesFlow
        override fun getConversations(): Flow<List<ChatConversation>> = flowOf(emptyList())
        override suspend fun sendMessage(recipientNxId: String, text: String, transport: TransportType, destinationPhone: String?): Result<Message> =
            Result.success(
                Message("id", "conv_rohit", "NX-ME", recipientNxId, text, MessageStatus.SENT, 1L, true)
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
        ): Result<Message> {
            lastSentReplyToId = replyToMessageId
            lastSentQuoteSender = replyQuoteSender
            lastSentQuoteSnippet = replyQuoteSnippet
            return sendMessage(recipientNxId, text, transport, destinationPhone)
        }

        override suspend fun markConversationRead(conversationId: String) {}
        override suspend fun createOrGetConversation(participantNxId: String, participantName: String?) =
            ChatConversation("conv_rohit", participantNxId, participantName ?: participantNxId)
        override fun startConnection() {}
        override fun stopConnection() {}
        override fun getConnectionState(): StateFlow<ConnectionState> = connectionFlow
        override suspend fun handleIncomingDataSmsPacket(packet: NexaWirePacket) {}
        override fun sendTypingIndicator(recipientNxId: String, conversationId: String, isTyping: Boolean) {}
        override fun getTypingEvents(): Flow<Pair<String, Boolean>> = flowOf()

        override suspend fun getDraft(conversationId: String): ChatDraftEntity? = drafts[conversationId]
        override suspend fun saveDraftWithRichReplyPreview(
            conversationId: String,
            draftText: String,
            replyToMessageId: String?,
            replyPreviewTitle: String?,
            replyPreviewSnippet: String?,
            replyMediaType: String?,
            replyThumbnailUri: String?,
            attachmentDraftReference: String?
        ) {
            drafts[conversationId] = ChatDraftEntity(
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

        override suspend fun clearDraft(conversationId: String) {
            drafts.remove(conversationId)
        }
    }
}
