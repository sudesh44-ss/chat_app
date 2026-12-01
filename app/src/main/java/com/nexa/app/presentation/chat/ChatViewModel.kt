package com.nexa.app.presentation.chat

import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexa.app.core.identity.PeerIdentityResolver
import com.nexa.app.core.media.CompressionProgress
import com.nexa.app.core.media.VideoMetadata
import com.nexa.app.core.media.VideoMetadataProbe
import com.nexa.app.core.network.ConnectionState
import com.nexa.app.core.telemetry.NexaTelemetryEngine
import com.nexa.app.core.util.SafeMessageParser
import com.nexa.app.data.local.preferences.ChatPrivacyPrefs
import com.nexa.app.data.local.preferences.DefaultVideoQuality
import com.nexa.app.data.local.preferences.MediaPrefs
import com.nexa.app.data.local.preferences.OnlinePrivacyMode
import com.nexa.app.data.local.preferences.TransportRouteMode
import com.nexa.app.data.local.preferences.TypingPrivacyMode
import com.nexa.app.domain.manager.ScheduledMessageManager
import com.nexa.app.domain.model.Message
import com.nexa.app.domain.model.MessageStatus
import com.nexa.app.domain.model.MessageType
import com.nexa.app.domain.model.ScheduledMessage
import com.nexa.app.core.sms.SmsComposerRequest
import com.nexa.app.core.sms.SmsEligibility
import com.nexa.app.core.sms.SmsFallbackState
import com.nexa.app.core.sms.SmsImportOutcome
import com.nexa.app.core.sms.SmsOutboundPlan
import com.nexa.app.core.sms.SmsPrepareOutcome
import com.nexa.app.domain.repository.SmsFallbackRepository
import com.nexa.app.presentation.chat.components.SmsFallbackUiState
import com.nexa.app.domain.model.TransportType
import com.nexa.app.domain.repository.ChatRepository
import com.nexa.app.domain.repository.ContactRepository
import com.nexa.app.domain.repository.MediaProcessingRepository
import com.nexa.app.domain.repository.P2PTransferRepository
import com.nexa.app.domain.repository.VideoSendMode
import com.nexa.app.presentation.chat.components.ForwardTargetItem
import com.nexa.app.presentation.chat.components.PinDuration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

data class VideoCandidate(
    val uri: Uri,
    val metadata: VideoMetadata,
    val estimatedCompressedBytes: Long
)

data class TranscodeState(
    val isTranscoding: Boolean = false,
    val progressPercent: Int = 0,
    val currentUri: Uri? = null
)

sealed interface ForwardPayload {
    data class TextMessage(val message: Message) : ForwardPayload
    data class MediaTransfer(val transfer: com.nexa.app.data.local.entity.TransferEntity) : ForwardPayload
    data class MultiSelection(val messages: List<Message>) : ForwardPayload
}

data class VideoReadyForTransfer(
    val conversationId: String,
    val recipientNxId: String,
    val file: File,
    val fileName: String,
    val fileSizeBytes: Long
)

data class ChatUiState(
    val conversationId: String = "",
    val participantNxId: String = "",
    val participantName: String = "",
    val destinationPhone: String = "",
    val inputText: String = "",
    val messages: List<Message> = emptyList(),
    val connectionState: ConnectionState = ConnectionState.Disconnected,
    val selectedTransport: TransportType = TransportType.INTERNET,
    val selectedRouteMode: TransportRouteMode = TransportRouteMode.AUTO,
    val showTransportBadges: Boolean = true,
    val showSmsFailureSheet: Boolean = false,
    val failedMessageCandidate: Message? = null,
    val isPeerOnline: Boolean = false,
    val peerPresenceUiState: com.nexa.app.core.presence.PeerPresenceUiState = com.nexa.app.core.presence.PeerPresenceUiState.OFFLINE,
    val customNickname: String? = null,
    val deviceContactName: String? = null,
    val originalProfileName: String = "",
    val participantAvatarUrl: String? = null,
    val deviceContactPhotoUri: String? = null,
    val showNicknameDialog: Boolean = false,
    val showProfileDialog: Boolean = false,
    val isSending: Boolean = false,
    val showPhoneDialog: Boolean = false,
    val errorMessage: String? = null,
    val isPeerTyping: Boolean = false,
    // Video compression & quality selection state
    val pendingVideoCandidate: VideoCandidate? = null,
    val showVideoQualityDialog: Boolean = false,
    val transcodeState: TranscodeState = TranscodeState(),
    // Pinned messages state
    val pinnedMessages: List<Message> = emptyList(),
    val currentPinnedIndex: Int = 0,
    val activePinCursorIndex: Int = 0,
    val showAllPinsSheet: Boolean = false,
    val highlightedMessageId: String? = null,
    val showPinDurationDialog: Boolean = false,
    val candidateMessageToPin: Message? = null,
    val pinLimitReachedSnackbar: Boolean = false,
    val selectedMessageForAction: Message? = null,
    // Reply to message state
    val replyingToMessage: Message? = null,
    val restoredReplyTitle: String? = null,
    val restoredReplySnippet: String? = null,
    // Scheduled messages state
    val scheduledMessages: List<ScheduledMessage> = emptyList(),
    val showScheduleDialog: Boolean = false,
    val showScheduledMessagesSheet: Boolean = false,
    // Find in chat & search state
    val isSearchActive: Boolean = false,
    val searchQuery: String = "",
    val searchResults: List<Message> = emptyList(),
    val isSearching: Boolean = false,
    val searchMatchIndex: Int = 0,
    val showDatePickerDialog: Boolean = false,
    val dateJumpNotice: String? = null,
    // Encrypted SMS fallback (Module 3)
    val smsFallback: SmsFallbackUiState = SmsFallbackUiState(),
    val smsFallbackState: SmsFallbackState? = null,
    // Blocked contact state
    val isContactBlocked: Boolean = false,
    val showBlockContactDialog: Boolean = false,
    val showUnblockContactDialog: Boolean = false,
    // Group permissions & role state
    val isGroup: Boolean = false,
    val isCurrentUserAdmin: Boolean = false,
    val sendPermission: String = com.nexa.app.core.group.GroupConfig.PERMISSION_EVERYONE,
    val replyPermission: String = com.nexa.app.core.group.GroupConfig.PERMISSION_EVERYONE,
    val isSendLockedForNonAdmin: Boolean = false,
    val isReplyLockedForNonAdmin: Boolean = false,
    val groupMemberCount: Int = 0,
    // Unified Forward Picker state
    val showForwardPicker: Boolean = false,
    val pendingForwardPayload: ForwardPayload? = null,
    val forwardTargets: List<ForwardTargetItem> = emptyList(),
    val selectedForwardTargetIds: Set<String> = emptySet()
)

sealed interface ChatUiEvent {
    data class Init(
        val conversationId: String,
        val participantNxId: String,
        val participantName: String,
        val destinationPhone: String? = null
    ) : ChatUiEvent
    data class OnInputTextChanged(val text: String) : ChatUiEvent
    data class SetTransport(val transport: TransportType) : ChatUiEvent
    data class SetRouteMode(val mode: TransportRouteMode) : ChatUiEvent
    data class SetShowTransportBadges(val show: Boolean) : ChatUiEvent
    data object ToggleTransport : ChatUiEvent
    data class SetDestinationPhone(val phone: String) : ChatUiEvent
    data class SetPhoneDialogVisible(val visible: Boolean) : ChatUiEvent
    data object SendMessage : ChatUiEvent
    data object MarkAsRead : ChatUiEvent
    data object ClearError : ChatUiEvent

    // Carrier SMS & transport failure remediation events
    data class OnFailedMessageClicked(val message: Message) : ChatUiEvent
    data object DismissSmsFailureSheet : ChatUiEvent
    data class RetryFailedMessage(val targetTransport: TransportType) : ChatUiEvent

    // Client-side contact nickname & identity profile events
    data class SetNicknameDialogVisible(val visible: Boolean) : ChatUiEvent
    data class SetProfileDialogVisible(val visible: Boolean) : ChatUiEvent
    data class SaveNickname(val nickname: String?) : ChatUiEvent

    // Video transcode & dispatch events
    data class OnVideoSelected(val uri: Uri) : ChatUiEvent
    data class OnSelectVideoQuality(val mode: VideoSendMode, val rememberPreference: Boolean) : ChatUiEvent
    data object DismissVideoQualityDialog : ChatUiEvent
    data object CancelVideoTranscode : ChatUiEvent

    // Pinned message events
    data class RequestPinMessage(val message: Message) : ChatUiEvent
    data class ConfirmPinMessage(val duration: PinDuration) : ChatUiEvent
    data class RequestUnpinMessage(val message: Message) : ChatUiEvent
    data object DismissPinDurationDialog : ChatUiEvent
    data object OnPinnedBannerClicked : ChatUiEvent
    data class JumpToPinnedMessage(val packetId: String) : ChatUiEvent
    data class SetAllPinsSheetVisible(val visible: Boolean) : ChatUiEvent
    data object DismissPinLimitSnackbar : ChatUiEvent
    data class SetSelectedMessageForAction(val message: Message?) : ChatUiEvent

    // Reply-to-message & Draft events
    data class SetReplyingMessage(val message: Message?) : ChatUiEvent
    data object CancelReply : ChatUiEvent
    data object FlushDraft : ChatUiEvent
    data class HighlightMessage(val packetId: String) : ChatUiEvent

    // Scheduled message events
    data class SetScheduleDialogVisible(val visible: Boolean) : ChatUiEvent
    data class SetScheduledMessagesSheetVisible(val visible: Boolean) : ChatUiEvent
    data class ScheduleCurrentMessage(val scheduledAtUtcMillis: Long) : ChatUiEvent
    data class CancelScheduledMessage(val id: String) : ChatUiEvent

    // Find in chat & date navigation events
    data class SetSearchActive(val active: Boolean) : ChatUiEvent
    data class OnSearchQueryChanged(val query: String) : ChatUiEvent
    data object ClearSearchQuery : ChatUiEvent
    data object NextSearchMatch : ChatUiEvent
    data object PreviousSearchMatch : ChatUiEvent
    data class SelectSearchResult(val message: Message) : ChatUiEvent
    data class SetDatePickerVisible(val visible: Boolean) : ChatUiEvent
    data class SelectDate(val epochDayMillis: Long) : ChatUiEvent
    data object DismissDateJumpNotice : ChatUiEvent

    // GIF, Meme & Media messaging events
    data class SendGifMeme(val content: String, val messageType: MessageType = MessageType.GIF) : ChatUiEvent

    // Reactions & Message Management events
    data class ToggleReaction(val messageId: String, val emoji: String) : ChatUiEvent
    data class EditMessage(val packetId: String, val newContent: String) : ChatUiEvent
    data class DeleteMessage(val message: Message) : ChatUiEvent
    data class ToggleStarMessage(val message: Message) : ChatUiEvent

    // Encrypted SMS fallback (Module 3)
    data object OpenSmsFallback : ChatUiEvent
    data object CloseSmsFallback : ChatUiEvent
    data object PrepareSmsFallback : ChatUiEvent
    data object ConfirmSmsFallbackHandoff : ChatUiEvent
    data object MarkSmsFallbackSent : ChatUiEvent
    data class SetSmsImportSender(val sender: String) : ChatUiEvent
    data class SetSmsImportBody(val body: String) : ChatUiEvent
    data object ImportSmsPacket : ChatUiEvent
    data object ClearSmsAck : ChatUiEvent

    // Block / unblock contact events
    data class BlockContact(val alsoReport: Boolean, val deleteChat: Boolean) : ChatUiEvent
    data object UnblockContact : ChatUiEvent
    data class SetBlockDialogVisible(val visible: Boolean) : ChatUiEvent
    data class SetUnblockDialogVisible(val visible: Boolean) : ChatUiEvent

    // Voice Note & Audio events
    data class SendVoiceNote(
        val filePath: String,
        val durationMs: Long,
        val waveform: List<Float> = emptyList()
    ) : ChatUiEvent

    // Unified Forward Picker events
    data class OpenForwardPicker(val payload: ForwardPayload) : ChatUiEvent
    data class UpdateForwardSelection(val selectedConversationIds: Set<String>) : ChatUiEvent
    data object DismissForwardPicker : ChatUiEvent
    data class ConfirmForward(val selectedTargets: List<ForwardTargetItem>) : ChatUiEvent
}

class ChatViewModel(
    private val chatRepository: ChatRepository,
    private val mediaProcessingRepository: MediaProcessingRepository? = null,
    private val mediaPrefs: MediaPrefs? = null,
    private val chatPrivacyPrefs: ChatPrivacyPrefs? = null,
    private val contactRepository: ContactRepository? = null,
    private val scheduledMessageManager: ScheduledMessageManager? = null,
    private val smsFallbackRepository: SmsFallbackRepository? = null,
    private val chatDao: com.nexa.app.data.local.dao.ChatDao? = null,
    private val chatMemberDao: com.nexa.app.data.local.dao.ChatMemberDao? = null,
    private val userDao: com.nexa.app.data.local.dao.UserDao? = null,
    private val messageStatusDao: com.nexa.app.data.local.dao.MessageStatusDao? = null,
    private val p2pTransferRepository: P2PTransferRepository? = null,
    private val pendingForwardStateStore: com.nexa.app.core.forwarding.PendingForwardStateStore? = null,
    private val ioDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO
) : ViewModel() {

    companion object {
        private const val TAG = "ChatViewModel"
    }

    private val draftWriteMutex = kotlinx.coroutines.sync.Mutex()

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private val _videoReadyFlow = MutableSharedFlow<VideoReadyForTransfer>(extraBufferCapacity = 8)
    val videoReadyFlow: SharedFlow<VideoReadyForTransfer> = _videoReadyFlow.asSharedFlow()

    private val _navigateToMessageFlow = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val navigateToMessageFlow: SharedFlow<String> = _navigateToMessageFlow.asSharedFlow()

    private val _smsComposerRequests = MutableSharedFlow<SmsComposerRequest>(extraBufferCapacity = 4)
    val smsComposerRequests: SharedFlow<SmsComposerRequest> = _smsComposerRequests.asSharedFlow()

    private val _forwardConfirmationFlow = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val forwardConfirmationFlow: SharedFlow<String> = _forwardConfirmationFlow.asSharedFlow()

    private var messagesJob: Job? = null
    private var connectionJob: Job? = null
    private var transportHandoffJob: Job? = null
    private var transcodeJob: Job? = null
    private var typingJob: Job? = null
    private var typingExpiryJob: Job? = null
    private var typingDebounceJob: Job? = null
    private var pinnedMessagesJob: Job? = null
    private var scheduledMessagesJob: Job? = null
    private var searchJob: Job? = null
    private var draftSaveJob: Job? = null
    private var dateJumpNoticeJob: Job? = null
    private var highlightJob: Job? = null
    private var blockStatusJob: Job? = null
    private var isCurrentlyTypingSent = false
    private var lastTypingSentMs: Long = 0L

    init {
        chatPrivacyPrefs?.let { prefs ->
            val route = prefs.preferredTransportRoute
            val showBadges = prefs.showTransportBadges
            val initialTransport = when (route) {
                TransportRouteMode.AUTO -> TransportType.INTERNET
                TransportRouteMode.INTERNET -> TransportType.INTERNET
                TransportRouteMode.MESH -> TransportType.DTN_MESH
                TransportRouteMode.SMS -> TransportType.DATA_SMS
            }
            _uiState.update {
                it.copy(
                    selectedRouteMode = route,
                    showTransportBadges = showBadges,
                    selectedTransport = initialTransport
                )
            }
        }
        observeConnection()
    }

    fun onEvent(event: ChatUiEvent) {
        when (event) {
            is ChatUiEvent.Init -> initializeConversation(event)
            is ChatUiEvent.OnInputTextChanged -> handleInputTextChanged(event.text)
            is ChatUiEvent.SetTransport -> _uiState.update { it.copy(selectedTransport = event.transport) }
            is ChatUiEvent.SetRouteMode -> {
                _uiState.update { current ->
                    val resolvedTransport = when (event.mode) {
                        TransportRouteMode.AUTO -> {
                            if (current.connectionState is ConnectionState.Connected) {
                                TransportType.INTERNET
                            } else {
                                current.selectedTransport
                            }
                        }
                        TransportRouteMode.INTERNET -> TransportType.INTERNET
                        TransportRouteMode.MESH -> TransportType.DTN_MESH
                        TransportRouteMode.SMS -> TransportType.DATA_SMS
                    }
                    current.copy(
                        selectedRouteMode = event.mode,
                        selectedTransport = resolvedTransport
                    )
                }
                chatPrivacyPrefs?.preferredTransportRoute = event.mode
            }
            is ChatUiEvent.SetShowTransportBadges -> {
                _uiState.update { it.copy(showTransportBadges = event.show) }
                chatPrivacyPrefs?.showTransportBadges = event.show
            }
            is ChatUiEvent.ToggleTransport -> {
                _uiState.update {
                    val next = when (it.selectedTransport) {
                        TransportType.INTERNET -> TransportType.DATA_SMS
                        TransportType.DATA_SMS -> TransportType.DTN_MESH
                        TransportType.DTN_MESH -> TransportType.INTERNET
                    }
                    it.copy(selectedTransport = next)
                }
            }
            is ChatUiEvent.SetDestinationPhone -> _uiState.update { it.copy(destinationPhone = event.phone) }
            is ChatUiEvent.SetPhoneDialogVisible -> _uiState.update { it.copy(showPhoneDialog = event.visible) }
            is ChatUiEvent.SendMessage -> dispatchMessage()
            is ChatUiEvent.MarkAsRead -> markConversationAsRead()
            is ChatUiEvent.ClearError -> _uiState.update { it.copy(errorMessage = null) }

            // Carrier SMS & transport failure remediation events
            is ChatUiEvent.OnFailedMessageClicked -> _uiState.update {
                it.copy(showSmsFailureSheet = true, failedMessageCandidate = event.message)
            }
            is ChatUiEvent.DismissSmsFailureSheet -> _uiState.update {
                it.copy(showSmsFailureSheet = false, failedMessageCandidate = null)
            }
            is ChatUiEvent.RetryFailedMessage -> retryFailedMessage(event.targetTransport)

            // Client-side contact nickname & identity profile events
            is ChatUiEvent.SetNicknameDialogVisible -> _uiState.update { it.copy(showNicknameDialog = event.visible) }
            is ChatUiEvent.SetProfileDialogVisible -> _uiState.update { it.copy(showProfileDialog = event.visible) }
            is ChatUiEvent.SaveNickname -> saveNickname(event.nickname)

            // Video compression & quality flow
            is ChatUiEvent.OnVideoSelected -> handleVideoSelected(event.uri)
            is ChatUiEvent.OnSelectVideoQuality -> handleVideoQualitySelected(event.mode, event.rememberPreference)
            is ChatUiEvent.DismissVideoQualityDialog -> _uiState.update {
                it.copy(showVideoQualityDialog = false, pendingVideoCandidate = null)
            }
            is ChatUiEvent.CancelVideoTranscode -> cancelVideoTranscode()

            // Pinned message events
            is ChatUiEvent.RequestPinMessage -> {
                if (_uiState.value.pinnedMessages.size >= 4) {
                    _uiState.update { it.copy(pinLimitReachedSnackbar = true, selectedMessageForAction = null) }
                } else {
                    _uiState.update {
                        it.copy(
                            showPinDurationDialog = true,
                            candidateMessageToPin = event.message,
                            selectedMessageForAction = null
                        )
                    }
                }
            }
            is ChatUiEvent.ConfirmPinMessage -> {
                val candidate = _uiState.value.candidateMessageToPin
                val convId = _uiState.value.conversationId
                val peerId = _uiState.value.participantNxId
                if (candidate != null && convId.isNotBlank()) {
                    val durationMs = event.duration.durationMillis
                    viewModelScope.launch {
                        chatRepository.pinMessage(
                            conversationId = convId,
                            packetId = candidate.packetId,
                            durationMillis = durationMs,
                            recipientNxId = peerId
                        )
                    }
                }
                _uiState.update { it.copy(showPinDurationDialog = false, candidateMessageToPin = null) }
            }
            is ChatUiEvent.RequestUnpinMessage -> {
                val convId = _uiState.value.conversationId
                val peerId = _uiState.value.participantNxId
                viewModelScope.launch {
                    chatRepository.unpinMessage(
                        conversationId = convId,
                        packetId = event.message.packetId,
                        recipientNxId = peerId
                    )
                }
                _uiState.update { it.copy(selectedMessageForAction = null) }
            }
            is ChatUiEvent.DismissPinDurationDialog -> _uiState.update {
                it.copy(showPinDurationDialog = false, candidateMessageToPin = null)
            }
            is ChatUiEvent.DismissPinLimitSnackbar -> _uiState.update {
                it.copy(pinLimitReachedSnackbar = false)
            }
            is ChatUiEvent.SetSelectedMessageForAction -> _uiState.update {
                it.copy(selectedMessageForAction = event.message)
            }
            is ChatUiEvent.OnPinnedBannerClicked -> {
                handlePinnedJump()
            }
            is ChatUiEvent.JumpToPinnedMessage -> {
                handlePinnedJump(explicitPacketId = event.packetId)
            }
            is ChatUiEvent.SetAllPinsSheetVisible -> {
                _uiState.update { it.copy(showAllPinsSheet = event.visible) }
            }
            is ChatUiEvent.SetReplyingMessage -> {
                if (_uiState.value.isReplyLockedForNonAdmin && event.message != null) {
                    _uiState.update { it.copy(errorMessage = "Only group admins can reply to messages in this group.") }
                } else {
                    val preview = event.message?.let { resolveReplyPreview(it) }
                    _uiState.update {
                        it.copy(
                            replyingToMessage = event.message,
                            restoredReplyTitle = preview?.first,
                            restoredReplySnippet = preview?.second
                        )
                    }
                    flushDraftNow()
                }
            }
            is ChatUiEvent.CancelReply -> {
                _uiState.update {
                    it.copy(
                        replyingToMessage = null,
                        restoredReplyTitle = null,
                        restoredReplySnippet = null
                    )
                }
                flushDraftNow()
            }
            is ChatUiEvent.FlushDraft -> flushDraftNow()
            is ChatUiEvent.HighlightMessage -> highlightMessage(event.packetId)

            // Scheduled message events
            is ChatUiEvent.SetScheduleDialogVisible -> _uiState.update { it.copy(showScheduleDialog = event.visible) }
            is ChatUiEvent.SetScheduledMessagesSheetVisible -> _uiState.update { it.copy(showScheduledMessagesSheet = event.visible) }
            is ChatUiEvent.ScheduleCurrentMessage -> scheduleCurrentMessage(event.scheduledAtUtcMillis)
            is ChatUiEvent.CancelScheduledMessage -> cancelScheduledMessage(event.id)

            // Find in chat & date navigation events
            is ChatUiEvent.SetSearchActive -> {
                searchJob?.cancel()
                _uiState.update {
                    it.copy(
                        isSearchActive = event.active,
                        searchQuery = if (event.active) it.searchQuery else "",
                        searchResults = if (event.active) it.searchResults else emptyList(),
                        isSearching = false,
                        searchMatchIndex = 0
                    )
                }
            }
            is ChatUiEvent.OnSearchQueryChanged -> handleSearchQueryChanged(event.query)
            is ChatUiEvent.ClearSearchQuery -> {
                searchJob?.cancel()
                _uiState.update {
                    it.copy(
                        searchQuery = "",
                        searchResults = emptyList(),
                        isSearching = false,
                        searchMatchIndex = 0
                    )
                }
            }
            is ChatUiEvent.NextSearchMatch -> {
                val results = _uiState.value.searchResults
                if (results.isNotEmpty()) {
                    val nextIdx = (_uiState.value.searchMatchIndex + 1) % results.size
                    _uiState.update { it.copy(searchMatchIndex = nextIdx) }
                    viewModelScope.launch {
                        _navigateToMessageFlow.emit(results[nextIdx].packetId)
                        highlightMessage(results[nextIdx].packetId)
                    }
                }
            }
            is ChatUiEvent.PreviousSearchMatch -> {
                val results = _uiState.value.searchResults
                if (results.isNotEmpty()) {
                    val prevIdx = if (_uiState.value.searchMatchIndex <= 0) results.lastIndex else _uiState.value.searchMatchIndex - 1
                    _uiState.update { it.copy(searchMatchIndex = prevIdx) }
                    viewModelScope.launch {
                        _navigateToMessageFlow.emit(results[prevIdx].packetId)
                        highlightMessage(results[prevIdx].packetId)
                    }
                }
            }
            is ChatUiEvent.SelectSearchResult -> {
                _uiState.update { it.copy(isSearchActive = false) }
                viewModelScope.launch {
                    _navigateToMessageFlow.emit(event.message.packetId)
                    highlightMessage(event.message.packetId)
                }
            }
            is ChatUiEvent.SetDatePickerVisible -> _uiState.update { it.copy(showDatePickerDialog = event.visible) }
            is ChatUiEvent.SelectDate -> handleDateSelected(event.epochDayMillis)
            is ChatUiEvent.DismissDateJumpNotice -> {
                dateJumpNoticeJob?.cancel()
                _uiState.update { it.copy(dateJumpNotice = null) }
            }

            // GIF, Meme & Reactions
            is ChatUiEvent.SendGifMeme -> sendGifMeme(event.content, event.messageType)
            is ChatUiEvent.SendVoiceNote -> sendVoiceNote(event.filePath, event.durationMs, event.waveform)
            is ChatUiEvent.ToggleReaction -> toggleReaction(event.messageId, event.emoji)
            is ChatUiEvent.EditMessage -> editMessage(event.packetId, event.newContent)
            is ChatUiEvent.DeleteMessage -> deleteMessage(event.message)
            is ChatUiEvent.ToggleStarMessage -> toggleStarMessage(event.message)

            // Encrypted SMS fallback (Module 3)
            is ChatUiEvent.OpenSmsFallback -> openSmsFallback()
            is ChatUiEvent.CloseSmsFallback -> _uiState.update {
                it.copy(smsFallback = it.smsFallback.copy(isOpen = false))
            }
            is ChatUiEvent.PrepareSmsFallback -> prepareSmsFallback()
            is ChatUiEvent.ConfirmSmsFallbackHandoff -> confirmSmsFallbackHandoff()
            is ChatUiEvent.MarkSmsFallbackSent -> markSmsFallbackSent()
            is ChatUiEvent.SetSmsImportSender -> _uiState.update {
                it.copy(smsFallback = it.smsFallback.copy(importSender = event.sender))
            }
            is ChatUiEvent.SetSmsImportBody -> _uiState.update {
                it.copy(smsFallback = it.smsFallback.copy(importBody = event.body))
            }
            is ChatUiEvent.ImportSmsPacket -> importSmsPacket()
            is ChatUiEvent.ClearSmsAck -> _uiState.update {
                it.copy(smsFallback = it.smsFallback.copy(ackToken = null))
            }

            // Block / unblock contact events
            is ChatUiEvent.BlockContact -> blockCurrentContact(event.alsoReport, event.deleteChat)
            is ChatUiEvent.UnblockContact -> unblockCurrentContact()
            is ChatUiEvent.SetBlockDialogVisible -> _uiState.update { it.copy(showBlockContactDialog = event.visible) }
            is ChatUiEvent.SetUnblockDialogVisible -> _uiState.update { it.copy(showUnblockContactDialog = event.visible) }

            // Unified Forward Picker events
            is ChatUiEvent.OpenForwardPicker -> openForwardPicker(event.payload)
            is ChatUiEvent.UpdateForwardSelection -> updateForwardSelection(event.selectedConversationIds)
            is ChatUiEvent.DismissForwardPicker -> dismissForwardPicker()
            is ChatUiEvent.ConfirmForward -> {
                val payload = _uiState.value.pendingForwardPayload
                pendingForwardStateStore?.clearPendingForward()
                _uiState.update {
                    it.copy(
                        showForwardPicker = false,
                        pendingForwardPayload = null,
                        selectedForwardTargetIds = emptySet()
                    )
                }
                if (payload != null && event.selectedTargets.isNotEmpty()) {
                    viewModelScope.launch {
                        forwardItemsToTargets(event.selectedTargets, payload)
                    }
                }
            }
        }
    }

    private fun highlightMessage(packetId: String) {
        highlightJob?.cancel()
        _uiState.update { it.copy(highlightedMessageId = packetId) }
        highlightJob = viewModelScope.launch {
            kotlinx.coroutines.delay(1200)
            _uiState.update { current ->
                if (current.highlightedMessageId == packetId) {
                    current.copy(highlightedMessageId = null)
                } else current
            }
        }
    }

    private fun handleSearchQueryChanged(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        searchJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.isBlank()) {
            _uiState.update { it.copy(searchResults = emptyList(), isSearching = false, searchMatchIndex = 0) }
            return
        }
        val convId = _uiState.value.conversationId
        if (convId.isBlank()) return

        searchJob = viewModelScope.launch {
            kotlinx.coroutines.delay(250)
            _uiState.update { it.copy(isSearching = true) }
            val results = chatRepository.searchMessagesInConversation(convId, trimmed)
            _uiState.update {
                it.copy(
                    searchResults = results,
                    isSearching = false,
                    searchMatchIndex = 0
                )
            }
            if (results.isNotEmpty()) {
                _navigateToMessageFlow.emit(results[0].packetId)
                highlightMessage(results[0].packetId)
            }
        }
    }

    private fun handleDateSelected(epochDayMillis: Long) {
        val convId = _uiState.value.conversationId
        if (convId.isBlank()) return
        val zoneId = java.time.ZoneId.systemDefault()

        _uiState.update { it.copy(showDatePickerDialog = false) }
        viewModelScope.launch {
            val messages = _uiState.value.messages.ifEmpty {
                runCatching { chatRepository.getMessages(convId).firstOrNull().orEmpty() }
                    .getOrDefault(emptyList())
            }
            val transfers = runCatching {
                p2pTransferRepository?.observeTransfersForConversation(convId)?.firstOrNull().orEmpty()
            }.getOrDefault(emptyList())

            when (
                val resolution = ChatDateSearchResolver.resolveNearestDateTargetFromEpochMillis(
                    epochMillis = epochDayMillis,
                    messages = messages,
                    transfers = transfers,
                    zoneId = zoneId
                )
            ) {
                is DateSearchResolution.EmptyChat -> {
                    dateJumpNoticeJob?.cancel()
                    _uiState.update {
                        it.copy(
                            dateJumpNotice = null,
                            errorMessage = "No messages in this chat yet."
                        )
                    }
                }
                is DateSearchResolution.Matched -> {
                    val notice = if (resolution.isExactMatch) {
                        null
                    } else {
                        ChatDateSearchResolver.formatJumpPillMessage(
                            selectedDate = resolution.selectedDate,
                            matchedDate = resolution.matchedDate
                        )
                    }
                    dateJumpNoticeJob?.cancel()
                    _uiState.update {
                        it.copy(
                            isSearchActive = false,
                            dateJumpNotice = notice
                        )
                    }
                    if (notice != null) {
                        dateJumpNoticeJob = viewModelScope.launch {
                            kotlinx.coroutines.delay(3500)
                            _uiState.update { current ->
                                if (current.dateJumpNotice == notice) {
                                    current.copy(dateJumpNotice = null)
                                } else current
                            }
                        }
                    }
                    _navigateToMessageFlow.emit(resolution.targetId)
                    highlightMessage(resolution.targetId)
                }
            }
        }
    }

    private fun initializeConversation(event: ChatUiEvent.Init) {
        if (event.conversationId.isBlank() || event.participantNxId.isBlank()) {
            _uiState.update {
                it.copy(
                    errorMessage = "Unable to open this conversation. Please try again.",
                    conversationId = event.conversationId,
                    participantNxId = event.participantNxId,
                    participantName = event.participantName.ifBlank { "Unknown contact" }
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                conversationId = event.conversationId,
                participantNxId = event.participantNxId,
                participantName = event.participantName.ifBlank { "Unknown contact" },
                originalProfileName = event.participantName.ifBlank { "Unknown contact" },
                destinationPhone = event.destinationPhone ?: it.destinationPhone
            )
        }

        viewModelScope.launch {
            try {
                val contact = contactRepository?.getContact(event.participantNxId)
                if (contact != null) {
                    _uiState.update {
                        it.copy(
                            participantName = contact.effectiveDisplayName,
                            originalProfileName = contact.displayName,
                            customNickname = contact.customNickname,
                            deviceContactName = contact.deviceContactName,
                            participantAvatarUrl = contact.effectiveAvatarUrl,
                            deviceContactPhotoUri = contact.deviceContactPhotoUri
                        )
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error querying contact info for ${event.participantNxId}", e)
            }
        }

        viewModelScope.launch {
            try {
                val isGroup = event.conversationId.contains("group", ignoreCase = true) ||
                              event.participantNxId.contains("group", ignoreCase = true)

                if (chatDao != null) {
                    val chat = chatDao.getChatById(event.conversationId)
                        ?: chatDao.getChatByParticipant(event.participantNxId)
                    val actualIsGroup = isGroup || chat?.chatType == "GROUP"
                    if (actualIsGroup) {
                        val sendPerm = chat?.sendPermission ?: com.nexa.app.core.group.GroupConfig.PERMISSION_EVERYONE
                        val replyPerm = chat?.replyPermission ?: com.nexa.app.core.group.GroupConfig.PERMISSION_EVERYONE
                        val myProfile = userDao?.getLocalProfile()
                        val myNxId = myProfile?.nxId ?: "NX-DEV-USER"
                        val myMember = chatMemberDao?.getMember(event.conversationId, myNxId)
                        val isAdmin = myMember?.role == com.nexa.app.core.group.GroupConfig.ROLE_ADMIN
                        val activeMembers = chatMemberDao?.getActiveMembers(event.conversationId).orEmpty()
                        val memberCount = if (activeMembers.isNotEmpty()) activeMembers.size else 4

                        val isSendLocked = (sendPerm == com.nexa.app.core.group.GroupConfig.PERMISSION_ADMINS_ONLY && !isAdmin)
                        val isReplyLocked = (replyPerm == com.nexa.app.core.group.GroupConfig.PERMISSION_ADMINS_ONLY && !isAdmin)

                        _uiState.update {
                            it.copy(
                                isGroup = true,
                                isCurrentUserAdmin = isAdmin,
                                sendPermission = sendPerm,
                                replyPermission = replyPerm,
                                isSendLockedForNonAdmin = isSendLocked,
                                isReplyLockedForNonAdmin = isReplyLocked,
                                groupMemberCount = memberCount
                            )
                        }
                    }
                } else if (isGroup) {
                    _uiState.update {
                        it.copy(
                            isGroup = true,
                            isCurrentUserAdmin = true,
                            groupMemberCount = 4
                        )
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error checking group permissions for ${event.conversationId}", e)
            }
        }

        viewModelScope.launch {
            try {
                if (!isGhostConversation(event.conversationId)) {
                    val draft = chatRepository.getDraft(event.conversationId)
                    if (draft != null && (draft.draftText.isNotBlank() || !draft.replyToMessageId.isNullOrBlank())) {
                        val restoredReply = buildRestoredReplyMessage(
                            conversationId = event.conversationId,
                            participantNxId = event.participantNxId,
                            draft = draft
                        )
                        _uiState.update { state ->
                            state.copy(
                                inputText = if (draft.draftText.isNotBlank()) draft.draftText else state.inputText,
                                replyingToMessage = restoredReply ?: state.replyingToMessage,
                                restoredReplyTitle = draft.replyPreviewTitle ?: state.restoredReplyTitle,
                                restoredReplySnippet = draft.replyPreviewSnippet ?: state.restoredReplySnippet
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to restore draft: ${e.message}")
            }
        }

        viewModelScope.launch {
            restorePendingForwardIfPresent(event.conversationId, _uiState.value.messages)
        }

        messagesJob?.cancel()
        messagesJob = viewModelScope.launch {
            try {
                chatRepository.getMessages(event.conversationId).collect { list ->
                    _uiState.update { current ->
                        val pendingReplyId = current.replyingToMessage?.packetId
                        val resolvedReply = if (!pendingReplyId.isNullOrBlank()) {
                            list.firstOrNull { it.packetId == pendingReplyId } ?: current.replyingToMessage
                        } else {
                            current.replyingToMessage
                        }
                        current.copy(messages = list, replyingToMessage = resolvedReply)
                    }
                    if (!_uiState.value.showForwardPicker &&
                        pendingForwardStateStore?.getPendingForward(event.conversationId) != null
                    ) {
                        restorePendingForwardIfPresent(event.conversationId, list)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error collecting messages for ${event.conversationId}", e)
            }
        }

        observePinnedMessages(event.conversationId)
        observeTyping(event.conversationId)
        observePresence(event.participantNxId)
        observeScheduledMessages(event.conversationId)
        observeBlockStatus(event.participantNxId)
        markConversationAsRead()
    }

    private fun observeScheduledMessages(conversationId: String) {
        scheduledMessagesJob?.cancel()
        scheduledMessagesJob = viewModelScope.launch {
            try {
                scheduledMessageManager?.observeActiveSchedulesForChat(conversationId)?.collect { list ->
                    _uiState.update { it.copy(scheduledMessages = list) }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error observing scheduled messages for $conversationId", e)
            }
        }
    }

    private fun scheduleCurrentMessage(scheduledAtUtcMillis: Long) {
        val state = _uiState.value
        val text = SafeMessageParser.sanitizeInputText(state.inputText.trim())
        if (text.isBlank() || state.participantNxId.isBlank() || state.conversationId.isBlank()) return

        val replyTarget = state.replyingToMessage
        _uiState.update { it.copy(inputText = "", replyingToMessage = null, showScheduleDialog = false) }

        viewModelScope.launch {
            val result = scheduledMessageManager?.scheduleMessage(
                chatId = state.conversationId,
                recipientId = state.participantNxId,
                content = text,
                scheduledAtUtcMillis = scheduledAtUtcMillis,
                replyToMessageId = replyTarget?.packetId,
                transportType = state.selectedTransport,
                destinationPhone = state.destinationPhone
            )
            result?.onFailure { error ->
                Log.e(TAG, "Failed to schedule message", error)
                _uiState.update { it.copy(errorMessage = error.message ?: "Failed to schedule message") }
            }
        }
    }

    private fun cancelScheduledMessage(id: String) {
        viewModelScope.launch {
            scheduledMessageManager?.cancelScheduledMessage(id)
        }
    }

    private fun observePinnedMessages(conversationId: String) {
        pinnedMessagesJob?.cancel()
        pinnedMessagesJob = viewModelScope.launch {
            try {
                chatRepository.clearExpiredPins(conversationId)
                chatRepository.getPinnedMessages(conversationId).collect { pinned ->
                    val now = System.currentTimeMillis()
                    val validPins = pruneInvalidPins(pinned, now)
                    _uiState.update { current ->
                        val newIndex = if (validPins.isNotEmpty()) current.activePinCursorIndex.coerceIn(0, validPins.lastIndex) else 0
                        current.copy(
                            pinnedMessages = validPins,
                            currentPinnedIndex = newIndex,
                            activePinCursorIndex = newIndex
                        )
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error observing pinned messages for $conversationId", e)
            }
        }
    }

    private fun isPinValidAt(message: Message, nowMillis: Long): Boolean {
        if (message.isDeleted) return false
        val expiresAt = message.pinnedExpiresAt
        if (expiresAt != null && expiresAt <= nowMillis) return false
        return true
    }

    private fun pruneInvalidPins(pins: List<Message>, nowMillis: Long): List<Message> {
        return pins.filter { isPinValidAt(it, nowMillis) }.take(4)
    }

    private fun handlePinnedJump(explicitPacketId: String? = null) {
        val convId = _uiState.value.conversationId
        val peerId = _uiState.value.participantNxId
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val initialPins = _uiState.value.pinnedMessages
            if (initialPins.isEmpty()) return@launch

            val staleIds = initialPins.filter { !isPinValidAt(it, now) }.map { it.packetId }.toMutableSet()
            var remainingValid = pruneInvalidPins(initialPins, now)

            if (staleIds.isNotEmpty() && convId.isNotBlank()) {
                runCatching { chatRepository.clearExpiredPins(convId) }
                for (staleId in staleIds) {
                    runCatching { chatRepository.unpinMessage(staleId, convId, peerId) }
                }
            }

            if (remainingValid.isEmpty()) {
                _uiState.update {
                    it.copy(
                        pinnedMessages = emptyList(),
                        currentPinnedIndex = 0,
                        activePinCursorIndex = 0,
                        showAllPinsSheet = false
                    )
                }
                return@launch
            }

            var cursor = if (explicitPacketId != null) {
                remainingValid.indexOfFirst { it.packetId == explicitPacketId }.takeIf { it >= 0 }
                    ?: _uiState.value.activePinCursorIndex.coerceIn(0, remainingValid.lastIndex)
            } else {
                _uiState.value.activePinCursorIndex.coerceIn(0, remainingValid.lastIndex)
            }

            while (remainingValid.isNotEmpty()) {
                val safeCursor = cursor.coerceIn(0, remainingValid.lastIndex)
                val targetPin = remainingValid[safeCursor]

                // Ensure older history (e.g., 7+ days ago) is paged into memory before scrolling
                var loadedMessages = _uiState.value.messages
                val inMemory = loadedMessages.firstOrNull { it.packetId == targetPin.packetId }
                val targetFromHistory = if (inMemory != null) {
                    inMemory
                } else {
                    val expanded = if (convId.isNotBlank()) {
                        withContext(ioDispatcher) {
                            runCatching { chatRepository.loadMessagesUntilId(convId, targetPin.packetId) }
                                .getOrDefault(emptyList())
                        }
                    } else {
                        emptyList()
                    }
                    if (expanded.isNotEmpty()) {
                        loadedMessages = (expanded + loadedMessages)
                            .distinctBy { it.packetId }
                            .filter { !it.isDeleted }
                            .sortedWith(
                                compareBy<Message>(
                                    { if (it.clientSeq > 0L) 0 else 1 },
                                    { it.clientSeq },
                                    { it.timestamp },
                                    { it.localSequence }
                                )
                            )
                        _uiState.update { it.copy(messages = loadedMessages) }
                    }
                    expanded.firstOrNull { it.packetId == targetPin.packetId }
                        ?: loadedMessages.firstOrNull { it.packetId == targetPin.packetId }
                        ?: runCatching {
                            withContext(ioDispatcher) { chatRepository.getMessageById(targetPin.packetId) }
                        }.getOrNull()
                }

                // Prune if target message was deleted or removed from history
                val currentNow = System.currentTimeMillis()
                val isTargetDeletedOrMissing = targetFromHistory == null || !isPinValidAt(targetFromHistory, currentNow)
                if (isTargetDeletedOrMissing) {
                    if (convId.isNotBlank()) {
                        runCatching { chatRepository.unpinMessage(targetPin.packetId, convId, peerId) }
                    }
                    remainingValid = remainingValid.filterNot { it.packetId == targetPin.packetId }
                    if (remainingValid.isEmpty()) {
                        _uiState.update {
                            it.copy(
                                pinnedMessages = emptyList(),
                                currentPinnedIndex = 0,
                                activePinCursorIndex = 0,
                                showAllPinsSheet = false
                            )
                        }
                        return@launch
                    }
                    cursor = safeCursor % remainingValid.size
                    continue
                }

                val nextIndex = (safeCursor + 1) % remainingValid.size
                _uiState.update {
                    it.copy(
                        pinnedMessages = remainingValid,
                        currentPinnedIndex = nextIndex,
                        activePinCursorIndex = nextIndex,
                        showAllPinsSheet = false
                    )
                }
                highlightMessage(targetPin.packetId)
                _navigateToMessageFlow.emit(targetPin.packetId)
                return@launch
            }
        }
    }

    private fun evaluateChatPresenceUiState(
        record: com.nexa.app.core.presence.PeerPresenceRecord,
        isTyping: Boolean,
        current: ChatUiState,
        myNxId: String,
        isContact: Boolean
    ): com.nexa.app.core.presence.PeerPresenceUiState {
        val viewerReciprocityAllows = (chatPrivacyPrefs?.showOnlineStatus ?: true) &&
            (chatPrivacyPrefs?.onlinePresenceMode ?: OnlinePrivacyMode.EVERYONE) != OnlinePrivacyMode.NOBODY
        val canPeerAllow = com.nexa.app.core.presence.PresencePolicyEvaluator.canViewerSeeOnlineStatus(
            showOnlineStatus = record.showOnlineStatus,
            mode = record.onlinePrivacyMode,
            viewerNxId = myNxId,
            isViewerInContacts = isContact,
            selectedAllowedNxIds = record.allowedViewerNxIds
        )
        return com.nexa.app.core.presence.PresencePolicyEvaluator.resolvePresenceDisplay(
            isPeerOnline = record.isOnline,
            isPeerTyping = isTyping,
            canViewOnline = canPeerAllow && viewerReciprocityAllows,
            offlineMode = record.offlineMode,
            peerDisplayName = current.participantName.ifBlank { current.participantNxId },
            isNearbyMesh = current.selectedRouteMode == TransportRouteMode.MESH,
            isEncryptedSms = current.selectedRouteMode == TransportRouteMode.SMS
        )
    }

    private fun observeTyping(conversationId: String) {
        typingJob?.cancel()
        typingJob = viewModelScope.launch {
            chatRepository.getTypingEvents().collect { (convId, isTyping) ->
                if (convId == conversationId) {
                    typingExpiryJob?.cancel()
                    val targetNxId = _uiState.value.participantNxId
                    if (targetNxId.isNotBlank()) {
                        com.nexa.app.core.presence.DefaultPresenceRepository.getInstance().updatePeerTyping(targetNxId, isTyping)
                    }
                    val myNxId = if (userDao != null) withContext(Dispatchers.IO) { userDao.getLocalProfile()?.nxId }.orEmpty() else ""
                    val isContact = if (contactRepository != null && targetNxId.isNotBlank()) {
                        withContext(Dispatchers.IO) { contactRepository.getContact(targetNxId) != null }
                    } else {
                        false
                    }
                    _uiState.update { current ->
                        val record = com.nexa.app.core.presence.DefaultPresenceRepository.getInstance().getPeerPresence(targetNxId)
                        val presenceUi = evaluateChatPresenceUiState(record, isTyping, current, myNxId, isContact)
                        current.copy(
                            isPeerTyping = isTyping,
                            isPeerOnline = presenceUi.isGreenDotVisible,
                            peerPresenceUiState = presenceUi
                        )
                    }
                    if (isTyping) {
                        typingExpiryJob = viewModelScope.launch {
                            kotlinx.coroutines.delay(3500)
                            if (targetNxId.isNotBlank()) {
                                com.nexa.app.core.presence.DefaultPresenceRepository.getInstance().updatePeerTyping(targetNxId, false)
                            }
                            _uiState.update { current ->
                                val record = com.nexa.app.core.presence.DefaultPresenceRepository.getInstance().getPeerPresence(targetNxId)
                                val presenceUi = evaluateChatPresenceUiState(record, false, current, myNxId, isContact)
                                current.copy(
                                    isPeerTyping = false,
                                    isPeerOnline = presenceUi.isGreenDotVisible,
                                    peerPresenceUiState = presenceUi
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private var presenceJob: kotlinx.coroutines.Job? = null

    private fun observePresence(participantNxId: String) {
        presenceJob?.cancel()
        if (participantNxId.isBlank()) return
        presenceJob = viewModelScope.launch {
            val myNxId = if (userDao != null) withContext(Dispatchers.IO) { userDao.getLocalProfile()?.nxId }.orEmpty() else ""
            val isContact = if (contactRepository != null) {
                withContext(Dispatchers.IO) { contactRepository.getContact(participantNxId) != null }
            } else {
                false
            }
            launch {
                chatRepository.getPresenceEvents().collect { (nxId, isOnline) ->
                    if (nxId == participantNxId) {
                        val repo = com.nexa.app.core.presence.DefaultPresenceRepository.getInstance()
                        val existing = repo.getPeerPresence(nxId)
                        if (existing.isOnline != isOnline) {
                            repo.updatePeerPresence(
                                peerNxId = nxId,
                                isOnline = isOnline,
                                offlineMode = existing.offlineMode,
                                showOnlineStatus = existing.showOnlineStatus,
                                onlinePrivacyMode = existing.onlinePrivacyMode,
                                allowedViewerNxIds = existing.allowedViewerNxIds
                            )
                        }
                        val updatedRecord = repo.getPeerPresence(nxId).copy(isOnline = isOnline)
                        _uiState.update { current ->
                            val presenceUi = evaluateChatPresenceUiState(updatedRecord, current.isPeerTyping || updatedRecord.isTyping, current, myNxId, isContact)
                            current.copy(
                                isPeerOnline = presenceUi.isGreenDotVisible,
                                isPeerTyping = presenceUi.isTyping,
                                peerPresenceUiState = presenceUi
                            )
                        }
                    }
                }
            }
            launch {
                com.nexa.app.core.presence.DefaultPresenceRepository.getInstance()
                    .observePeerPresence(participantNxId)
                    .collect { record ->
                        _uiState.update { current ->
                            val presenceUi = evaluateChatPresenceUiState(record, record.isTyping, current, myNxId, isContact)
                            current.copy(
                                isPeerOnline = presenceUi.isGreenDotVisible,
                                isPeerTyping = presenceUi.isTyping,
                                peerPresenceUiState = presenceUi
                            )
                        }
                    }
            }
        }
    }

    private fun observeBlockStatus(participantNxId: String) {
        blockStatusJob?.cancel()
        if (participantNxId.isBlank()) return
        blockStatusJob = viewModelScope.launch {
            val initialBlocked = contactRepository?.isUserBlocked(participantNxId)
                ?: chatRepository.isUserBlocked(participantNxId)
            _uiState.update { it.copy(isContactBlocked = initialBlocked) }

            contactRepository?.getBlockedContactsFlow()?.collect { blockedList ->
                val isBlocked = blockedList.any { it.nxId.equals(participantNxId, ignoreCase = true) }
                _uiState.update { it.copy(isContactBlocked = isBlocked) }
            }
        }
    }

    private fun blockCurrentContact(alsoReport: Boolean, deleteChat: Boolean) {
        val peerId = _uiState.value.participantNxId
        val convId = _uiState.value.conversationId
        if (peerId.isBlank()) return

        viewModelScope.launch {
            try {
                contactRepository?.blockUser(peerId)
                if (deleteChat && convId.isNotBlank()) {
                    chatRepository.deleteChat(convId)
                    _uiState.update { it.copy(messages = emptyList(), inputText = "") }
                }
                _uiState.update {
                    it.copy(
                        isContactBlocked = true,
                        showBlockContactDialog = false
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to block contact $peerId", e)
            }
        }
    }

    private fun unblockCurrentContact() {
        val peerId = _uiState.value.participantNxId
        if (peerId.isBlank()) return

        viewModelScope.launch {
            try {
                contactRepository?.unblockUser(peerId)
                _uiState.update {
                    it.copy(
                        isContactBlocked = false,
                        showUnblockContactDialog = false
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to unblock contact $peerId", e)
            }
        }
    }

    private fun observeConnection() {
        connectionJob?.cancel()
        connectionJob = viewModelScope.launch {
            chatRepository.getConnectionState().collect { state ->
                val isConnected = state is ConnectionState.Connected

                if (isConnected) {
                    // Instant Internet Binding: Cancel any pending fallback downgrade timer immediately
                    transportHandoffJob?.cancel()
                    transportHandoffJob = null

                    _uiState.update { current ->
                        val updatedTransport = if (current.selectedRouteMode == TransportRouteMode.AUTO) {
                            TransportType.INTERNET
                        } else {
                            current.selectedTransport
                        }
                        current.copy(
                            connectionState = state,
                            selectedTransport = updatedTransport
                        )
                    }
                } else {
                    // Update connection state immediately so connection banners / status reflect accurately
                    _uiState.update { current ->
                        current.copy(connectionState = state)
                    }

                    // Hysteresis window (5000ms): Only degrade to DTN_MESH if disconnected continuously for 5 seconds.
                    // This prevents rapid flapping caused by WebSocket ping/pong timeouts, reconnects, or cellular handovers.
                    if (transportHandoffJob == null || !transportHandoffJob!!.isActive) {
                        transportHandoffJob = viewModelScope.launch {
                            kotlinx.coroutines.delay(5000)
                            _uiState.update { current ->
                                val updatedTransport = if (current.selectedRouteMode == TransportRouteMode.AUTO) {
                                    TransportType.DTN_MESH
                                } else {
                                    current.selectedTransport
                                }
                                val offlineUi = com.nexa.app.core.presence.PresencePolicyEvaluator.resolvePresenceDisplay(
                                    isPeerOnline = false,
                                    isPeerTyping = false,
                                    canViewOnline = false,
                                    peerDisplayName = current.participantName.ifBlank { current.participantNxId },
                                    isNearbyMesh = updatedTransport == TransportType.DTN_MESH,
                                    isEncryptedSms = updatedTransport == TransportType.DATA_SMS
                                )
                                current.copy(
                                    selectedTransport = updatedTransport,
                                    isPeerOnline = false,
                                    isPeerTyping = false,
                                    peerPresenceUiState = offlineUi
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private fun handleInputTextChanged(text: String) {
        val boundedText = SafeMessageParser.sanitizeInputText(text)
        _uiState.update { it.copy(inputText = boundedText) }

        val stateSnapshot = _uiState.value
        val convId = stateSnapshot.conversationId
        if (convId.isNotBlank() && !isGhostConversation(convId)) {
            draftSaveJob?.cancel()
            draftSaveJob = viewModelScope.launch {
                kotlinx.coroutines.delay(250)
                draftWriteMutex.withLock {
                    val latest = _uiState.value
                    if (latest.conversationId == convId) {
                        persistDraftSnapshot(
                            conversationId = convId,
                            draftText = latest.inputText,
                            replyMessage = latest.replyingToMessage,
                            replyTitle = latest.restoredReplyTitle,
                            replySnippet = latest.restoredReplySnippet
                        )
                    }
                }
            }
        }

        val typingMode = chatPrivacyPrefs?.typingIndicatorMode ?: TypingPrivacyMode.EVERYONE
        if (typingMode == TypingPrivacyMode.NOBODY) return

        val state = _uiState.value
        val participantNxId = state.participantNxId
        val conversationId = state.conversationId
        if (participantNxId.isBlank() || conversationId.isBlank()) return

        if (boundedText.isBlank()) {
            // Text cleared: immediately dismiss typing indicator on peer
            typingDebounceJob?.cancel()
            if (isCurrentlyTypingSent) {
                isCurrentlyTypingSent = false
                chatRepository.sendTypingIndicator(participantNxId, conversationId, false)
            }
            return
        }

        val now = System.currentTimeMillis()
        // First keystroke: immediate typing_start event!
        // Continuous typing: heartbeat pulse dispatched every ~3000ms
        if (!isCurrentlyTypingSent || now - lastTypingSentMs > 3000) {
            isCurrentlyTypingSent = true
            lastTypingSentMs = now
            chatRepository.sendTypingIndicator(participantNxId, conversationId, true)
        }

        // Smart Debounce: 1800ms of inactivity automatically sends typing_stop
        typingDebounceJob?.cancel()
        typingDebounceJob = viewModelScope.launch {
            kotlinx.coroutines.delay(1800)
            if (isCurrentlyTypingSent) {
                isCurrentlyTypingSent = false
                chatRepository.sendTypingIndicator(participantNxId, conversationId, false)
            }
        }
    }

    // --- Encrypted SMS fallback (Module 3) ---

    private fun openSmsFallback() {
        val state = _uiState.value
        _uiState.update {
            it.copy(smsFallback = it.smsFallback.copy(isOpen = true, errorMessage = null, statusMessage = null))
        }
        val repo = smsFallbackRepository
        if (repo == null) {
            _uiState.update {
                it.copy(smsFallback = it.smsFallback.copy(errorMessage = "Encrypted SMS fallback is unavailable in this build."))
            }
            return
        }
        val peerNxId = state.participantNxId
        if (peerNxId.isBlank()) return
        viewModelScope.launch {
            try {
                val eligibility = repo.eligibilityFor(
                    peerNxId = peerNxId,
                    conversationId = state.conversationId,
                    destinationPhone = state.destinationPhone.ifBlank { null }
                )
                var status: String? = null
                if (!eligibility.eligible &&
                    eligibility.reason == com.nexa.app.core.sms.SmsBlockReason.SESSION_MISSING &&
                    state.connectionState is ConnectionState.Connected
                ) {
                    // Provisioning is a public-key exchange inside the authenticated E2EE channel.
                    val sent = chatRepository.sendSmsKeyProvisioning(peerNxId)
                    status = if (sent.isSuccess) {
                        "Sent a secure SMS key request. Keep NEXA open on both devices once, then try again."
                    } else {
                        "Encrypted SMS provisioning could not be sent right now."
                    }
                }
                _uiState.update {
                    it.copy(
                        smsFallback = it.smsFallback.copy(eligibility = eligibility, statusMessage = status),
                        smsFallbackState = eligibility.state
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to evaluate encrypted SMS eligibility", e)
                _uiState.update {
                    it.copy(smsFallback = it.smsFallback.copy(errorMessage = "Could not evaluate encrypted SMS availability."))
                }
            }
        }
    }

    private fun prepareSmsFallback() {
        val repo = smsFallbackRepository ?: return
        val state = _uiState.value
        val text = SafeMessageParser.sanitizeInputText(state.inputText.trim())
        if (text.isBlank()) {
            _uiState.update {
                it.copy(smsFallback = it.smsFallback.copy(errorMessage = "Type a text message first. SMS fallback is text only."))
            }
            return
        }
        _uiState.update {
            it.copy(smsFallback = it.smsFallback.copy(isPreparing = true, errorMessage = null, statusMessage = null))
        }
        viewModelScope.launch {
            try {
                when (val outcome = repo.prepareOutbound(
                    peerNxId = state.participantNxId,
                    text = text,
                    destinationPhone = state.destinationPhone.ifBlank { null },
                    requestedConversationId = state.conversationId
                )) {
                    is SmsPrepareOutcome.Ready -> {
                        val plan: SmsOutboundPlan = outcome.plan
                        _uiState.update {
                            it.copy(
                                inputText = "",
                                smsFallback = it.smsFallback.copy(
                                    isPreparing = false,
                                    plan = plan,
                                    segmentCount = plan.segmentCount,
                                    statusMessage = "Packet encrypted locally. Your SMS app will send it."
                                ),
                                smsFallbackState = SmsFallbackState.SMS_READY
                            )
                        }
                    }
                    is SmsPrepareOutcome.Blocked -> _uiState.update {
                        it.copy(
                            smsFallback = it.smsFallback.copy(
                                isPreparing = false,
                                eligibility = outcome.eligibility,
                                errorMessage = outcome.eligibility.userMessage
                            ),
                            smsFallbackState = outcome.eligibility.state
                        )
                    }
                    is SmsPrepareOutcome.Failed -> _uiState.update {
                        it.copy(
                            smsFallback = it.smsFallback.copy(isPreparing = false, errorMessage = outcome.userMessage),
                            smsFallbackState = SmsFallbackState.SMS_FAILED
                        )
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to prepare encrypted SMS fallback", e)
                _uiState.update {
                    it.copy(
                        smsFallback = it.smsFallback.copy(isPreparing = false, errorMessage = "Could not prepare the encrypted SMS packet."),
                        smsFallbackState = SmsFallbackState.SMS_FAILED
                    )
                }
            }
        }
    }

    private fun confirmSmsFallbackHandoff() {
        val plan = _uiState.value.smsFallback.plan ?: return
        val repo = smsFallbackRepository ?: return
        _smsComposerRequests.tryEmit(
            SmsComposerRequest(
                destinationNumber = plan.destinationNumber,
                bodyText = plan.bodyText,
                segmentCount = plan.segmentCount
            )
        )
        viewModelScope.launch {
            repo.markHandedOffToSmsApp(plan.packetId)
        }
        _uiState.update {
            it.copy(
                smsFallback = it.smsFallback.copy(
                    statusMessage = "Handed to your SMS app. NEXA cannot confirm whether the carrier sent it."
                ),
                smsFallbackState = SmsFallbackState.SMS_SENDING
            )
        }
    }

    private fun markSmsFallbackSent() {
        val plan = _uiState.value.smsFallback.plan ?: return
        val repo = smsFallbackRepository ?: return
        viewModelScope.launch {
            repo.markSentUnconfirmed(plan.packetId)
        }
        _uiState.update {
            it.copy(
                smsFallback = it.smsFallback.copy(statusMessage = "SMS sent — delivery confirmation unavailable."),
                smsFallbackState = SmsFallbackState.SMS_SENT_UNCONFIRMED
            )
        }
    }

    private fun importSmsPacket() {
        val repo = smsFallbackRepository ?: return
        val state = _uiState.value
        val sender = state.smsFallback.importSender.trim()
        val body = state.smsFallback.importBody.trim()
        if (sender.isBlank() || body.isBlank()) {
            _uiState.update {
                it.copy(smsFallback = it.smsFallback.copy(errorMessage = "Enter the sender number and the NX1 packet."))
            }
            return
        }
        _uiState.update {
            it.copy(smsFallback = it.smsFallback.copy(isImporting = true, errorMessage = null, statusMessage = null))
        }
        viewModelScope.launch {
            try {
                val outcomes = repo.importBody(sender, body)
                val notes = ArrayList<String>(outcomes.size)
                var ackToken: String? = state.smsFallback.ackToken
                var nextState = _uiState.value.smsFallbackState
                outcomes.forEach { outcome ->
                    when (outcome) {
                        is SmsImportOutcome.NotNx1 -> notes.add("No NX1 packet found in that SMS.")
                        is SmsImportOutcome.Incomplete -> notes.add(
                            "Waiting for ${(outcome.totalParts - outcome.receivedParts).coerceAtLeast(1)} more SMS part(s)."
                        )
                        is SmsImportOutcome.Rejected -> notes.add(outcome.userMessage)
                        is SmsImportOutcome.Delivered -> {
                            notes.add(if (outcome.duplicate) "Already imported." else "Decrypted and saved to this conversation.")
                            outcome.ackToken?.let { ackToken = it }
                        }
                        is SmsImportOutcome.AckAccepted -> {
                            notes.add(if (outcome.duplicate) "Delivery ACK already recorded." else "Delivery confirmed by authenticated ACK.")
                            nextState = SmsFallbackState.SMS_DELIVERED_APP_ACK
                        }
                        is SmsImportOutcome.AckRejected -> notes.add("ACK rejected: ${outcome.reason}")
                    }
                }
                _uiState.update {
                    it.copy(
                        smsFallback = it.smsFallback.copy(
                            isImporting = false,
                            importBody = "",
                            ackToken = ackToken,
                            statusMessage = notes.joinToString("\n")
                        ),
                        smsFallbackState = nextState
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to import encrypted SMS packet", e)
                _uiState.update {
                    it.copy(smsFallback = it.smsFallback.copy(isImporting = false, errorMessage = "Could not import that SMS."))
                }
            }
        }
    }

    private fun retryFailedMessage(targetTransport: TransportType) {
        val failed = _uiState.value.failedMessageCandidate ?: return
        _uiState.update { it.copy(showSmsFailureSheet = false, failedMessageCandidate = null) }
        NexaTelemetryEngine.recordMessageRetry()

        if (targetTransport == TransportType.DATA_SMS && _uiState.value.destinationPhone.isBlank()) {
            _uiState.update { it.copy(showPhoneDialog = true) }
            return
        }

        viewModelScope.launch {
            val result = chatRepository.retryFailedMessage(
                packetId = failed.packetId,
                transport = targetTransport,
                destinationPhone = _uiState.value.destinationPhone
            )
            result.onFailure { error ->
                NexaTelemetryEngine.recordMessageFailed()
                _uiState.update {
                    it.copy(errorMessage = error.localizedMessage ?: "Failed to retry message")
                }
            }
        }
    }

    private fun saveNickname(nickname: String?) {
        val state = _uiState.value
        val nxId = state.participantNxId
        if (nxId.isBlank()) return

        val sanitized = nickname?.trim()?.takeIf { it.isNotBlank() }
        val resolved = PeerIdentityResolver.resolveIdentityDisplay(
            customNickname = sanitized,
            deviceContactName = state.deviceContactName,
            originalRegisteredName = state.originalProfileName,
            nxId = nxId
        )

        _uiState.update {
            it.copy(
                customNickname = sanitized,
                participantName = resolved.primaryDisplayName,
                showNicknameDialog = false
            )
        }

        viewModelScope.launch {
            contactRepository?.setContactNickname(nxId, sanitized)
        }
    }

    private fun dispatchMessage() {
        val state = _uiState.value
        if (state.isSendLockedForNonAdmin) {
            _uiState.update { it.copy(errorMessage = "Only group admins can send messages to this group.") }
            return
        }
        if (state.isContactBlocked) {
            _uiState.update { it.copy(errorMessage = "Cannot send message to a blocked contact.") }
            return
        }
        val text = SafeMessageParser.sanitizeInputText(state.inputText.trim())
        if (text.isBlank() || state.participantNxId.isBlank()) return

        // Resolve authoritative transport strictly according to selectedRouteMode
        val effectiveTransport = when (state.selectedRouteMode) {
            TransportRouteMode.INTERNET -> TransportType.INTERNET
            TransportRouteMode.MESH -> TransportType.DTN_MESH
            TransportRouteMode.SMS -> TransportType.DATA_SMS
            TransportRouteMode.AUTO -> {
                if (state.connectionState is ConnectionState.Connected) {
                    TransportType.INTERNET
                } else {
                    state.selectedTransport
                }
            }
        }

        // If Data SMS mode is selected and destination phone is empty, prompt user for phone
        if (effectiveTransport == TransportType.DATA_SMS && state.destinationPhone.isBlank()) {
            _uiState.update { it.copy(showPhoneDialog = true) }
            return
        }

        // Message dispatched: dismiss sender typing state immediately
        typingDebounceJob?.cancel()
        if (isCurrentlyTypingSent) {
            isCurrentlyTypingSent = false
            chatRepository.sendTypingIndicator(state.participantNxId, state.conversationId, false)
        }

        val replyTarget = state.replyingToMessage
        _uiState.update {
            it.copy(
                inputText = "",
                replyingToMessage = null,
                restoredReplyTitle = null,
                restoredReplySnippet = null,
                selectedTransport = effectiveTransport
            )
        }
        NexaTelemetryEngine.recordMessageSent(effectiveTransport)

        val convId = state.conversationId
        if (convId.isNotBlank()) {
            draftSaveJob?.cancel()
            viewModelScope.launch {
                chatRepository.clearDraft(convId)
            }
        }

        viewModelScope.launch {
            val result = chatRepository.sendMessage(
                recipientNxId = state.participantNxId,
                text = text,
                transport = effectiveTransport,
                destinationPhone = state.destinationPhone,
                replyToMessageId = replyTarget?.packetId
            )
            result.onSuccess {
                NexaTelemetryEngine.recordMessageDelivered()
            }.onFailure { error ->
                NexaTelemetryEngine.recordMessageFailed()
                _uiState.update {
                    it.copy(errorMessage = error.localizedMessage ?: "Failed to send message")
                }
            }
        }
    }

    private fun markConversationAsRead() {
        val cid = _uiState.value.conversationId
        if (cid.isNotBlank()) {
            viewModelScope.launch {
                chatRepository.markConversationRead(cid)
            }
        }
    }

    private fun handleVideoSelected(uri: Uri) {
        val repo = mediaProcessingRepository
        if (repo == null) {
            Log.w(TAG, "mediaProcessingRepository is null, skipping video probe")
            return
        }

        viewModelScope.launch {
            val metadata = repo.probeMetadata(uri)
            if (metadata == null) {
                _uiState.update { it.copy(errorMessage = "Unable to read video metadata") }
                return@launch
            }

            val estimatedBytes = VideoMetadataProbe.calculateEstimatedSizeBytes(metadata.durationMs)
            val candidate = VideoCandidate(
                uri = uri,
                metadata = metadata,
                estimatedCompressedBytes = estimatedBytes
            )

            val preference = mediaPrefs?.defaultVideoQuality ?: DefaultVideoQuality.ALWAYS_ASK

            when (preference) {
                DefaultVideoQuality.ALWAYS_ASK -> {
                    _uiState.update {
                        it.copy(
                            pendingVideoCandidate = candidate,
                            showVideoQualityDialog = true
                        )
                    }
                }
                DefaultVideoQuality.COMPRESSED_HD -> {
                    if (repo.shouldCompress(metadata)) {
                        startVideoTranscode(candidate, VideoSendMode.COMPRESSED_HD)
                    } else {
                        // Video is already light (<= 15MB, <= 720p, <= 30 FPS)
                        startVideoTranscode(candidate, VideoSendMode.ORIGINAL_RAW)
                    }
                }
                DefaultVideoQuality.ORIGINAL_RAW -> {
                    startVideoTranscode(candidate, VideoSendMode.ORIGINAL_RAW)
                }
            }
        }
    }

    private fun handleVideoQualitySelected(mode: VideoSendMode, rememberPreference: Boolean) {
        val candidate = _uiState.value.pendingVideoCandidate
        _uiState.update { it.copy(showVideoQualityDialog = false, pendingVideoCandidate = null) }

        if (candidate == null) return

        if (rememberPreference && mediaPrefs != null) {
            mediaPrefs.defaultVideoQuality = when (mode) {
                VideoSendMode.COMPRESSED_HD -> DefaultVideoQuality.COMPRESSED_HD
                VideoSendMode.ORIGINAL_RAW -> DefaultVideoQuality.ORIGINAL_RAW
            }
        }

        val repo = mediaProcessingRepository
        if (repo != null && mode == VideoSendMode.COMPRESSED_HD && !repo.shouldCompress(candidate.metadata)) {
            // Already light enough -> bypass compressor directly
            startVideoTranscode(candidate, VideoSendMode.ORIGINAL_RAW)
        } else {
            startVideoTranscode(candidate, mode)
        }
    }

    private fun startVideoTranscode(candidate: VideoCandidate, mode: VideoSendMode) {
        val repo = mediaProcessingRepository ?: return
        val currentCid = _uiState.value.conversationId
        val currentRecipient = _uiState.value.participantNxId

        transcodeJob?.cancel()
        _uiState.update {
            it.copy(
                transcodeState = TranscodeState(
                    isTranscoding = true,
                    progressPercent = 0,
                    currentUri = candidate.uri
                )
            )
        }

        transcodeJob = viewModelScope.launch {
            try {
                repo.processVideo(candidate.uri, mode).collect { progress ->
                    when (progress) {
                        is CompressionProgress.InProgress -> {
                            _uiState.update {
                                it.copy(
                                    transcodeState = it.transcodeState.copy(
                                        isTranscoding = true,
                                        progressPercent = progress.percent
                                    )
                                )
                            }
                        }
                        is CompressionProgress.Completed -> {
                            _uiState.update {
                                it.copy(transcodeState = TranscodeState(isTranscoding = false))
                            }

                            val outputFile = progress.outputFile
                            val fileName = if (mode == VideoSendMode.COMPRESSED_HD) {
                                "VID_HD_${System.currentTimeMillis()}.mp4"
                            } else {
                                "VID_RAW_${System.currentTimeMillis()}.mp4"
                            }

                            Log.i(
                                TAG,
                                "Video ready for P2P dispatch: ${outputFile.absolutePath} (${outputFile.length()} bytes)"
                            )

                            _videoReadyFlow.emit(
                                VideoReadyForTransfer(
                                    conversationId = currentCid,
                                    recipientNxId = currentRecipient,
                                    file = outputFile,
                                    fileName = fileName,
                                    fileSizeBytes = outputFile.length()
                                )
                            )
                        }
                        is CompressionProgress.Failed -> {
                            Log.e(TAG, "Video transcode failed", progress.exception)
                            _uiState.update {
                                it.copy(
                                    transcodeState = TranscodeState(isTranscoding = false),
                                    errorMessage = "Video optimization failed: ${progress.exception.localizedMessage ?: "Unknown error"}"
                                )
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error in transcode flow", e)
                _uiState.update {
                    it.copy(
                        transcodeState = TranscodeState(isTranscoding = false),
                        errorMessage = "Optimization cancelled or failed: ${e.localizedMessage ?: ""}"
                    )
                }
            }
        }
    }

    private fun cancelVideoTranscode() {
        Log.i(TAG, "Cancelling active video transcode by user request")
        transcodeJob?.cancel()
        transcodeJob = null
        _uiState.update {
            it.copy(
                transcodeState = TranscodeState(isTranscoding = false, progressPercent = 0)
            )
        }
    }

    private fun sendGifMeme(content: String, messageType: MessageType) {
        val state = _uiState.value
        if (state.isSendLockedForNonAdmin) {
            _uiState.update { it.copy(errorMessage = "Only group admins can send messages to this group.") }
            return
        }
        if (state.participantNxId.isBlank()) return
        val replyTarget = state.replyingToMessage
        _uiState.update {
            it.copy(
                replyingToMessage = null,
                restoredReplyTitle = null,
                restoredReplySnippet = null
            )
        }
        flushDraftNow()
        viewModelScope.launch {
            chatRepository.sendMediaMessage(
                recipientNxId = state.participantNxId,
                localPath = content,
                messageType = messageType,
                caption = "",
                replyToMessageId = replyTarget?.packetId
            )
        }
    }

    private fun sendVoiceNote(filePath: String, durationMs: Long, waveform: List<Float>) {
        val state = _uiState.value
        if (state.isSendLockedForNonAdmin) {
            _uiState.update { it.copy(errorMessage = "Only group admins can send messages to this group.") }
            return
        }
        if (state.participantNxId.isBlank()) return
        val replyTarget = state.replyingToMessage
        _uiState.update {
            it.copy(
                replyingToMessage = null,
                restoredReplyTitle = null,
                restoredReplySnippet = null
            )
        }
        flushDraftNow()
        viewModelScope.launch {
            chatRepository.sendMediaMessage(
                recipientNxId = state.participantNxId,
                localPath = filePath,
                messageType = MessageType.VOICE,
                caption = "",
                replyToMessageId = replyTarget?.packetId,
                durationMs = durationMs,
                waveform = waveform
            )
        }
    }

    private fun toggleReaction(messageId: String, emoji: String) {
        viewModelScope.launch {
            chatRepository.addReaction(messageId, emoji)
        }
    }

    private fun editMessage(packetId: String, newContent: String) {
        val trimmed = newContent.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            try {
                chatRepository.editMessage(packetId, trimmed)
            } catch (e: Exception) {
                Log.e(TAG, "Error editing message: $packetId", e)
            }
        }
    }

    private fun deleteMessage(message: Message) {
        viewModelScope.launch {
            chatRepository.softDeleteMessage(message.packetId)
        }
    }

    private fun toggleStarMessage(message: Message) {
        viewModelScope.launch {
            chatRepository.starMessage(message.packetId, !message.isStarred)
        }
    }

    /**
     * Loads all active unblocked 1-to-1 personal chats and groups from the user's Chat List,
     * resolves 3-tier display names, live presence green-dot state, group member counts, and
     * Admins-Only group posting locks, then opens the Forward recipient picker sheet.
     */
    fun openForwardPicker(payload: ForwardPayload) {
        val convId = _uiState.value.conversationId
        if (convId.isNotBlank() && !isGhostConversation(convId)) {
            val messageIds = when (payload) {
                is ForwardPayload.TextMessage -> listOf(payload.message.packetId)
                is ForwardPayload.MultiSelection -> payload.messages.map { it.packetId }
                is ForwardPayload.MediaTransfer -> emptyList()
            }
            val transferIds = when (payload) {
                is ForwardPayload.MediaTransfer -> listOf(payload.transfer.transferId)
                else -> emptyList()
            }
            pendingForwardStateStore?.savePendingForward(
                sourceChatId = convId,
                forwardedMessageIds = messageIds,
                forwardedTransferIds = transferIds,
                selectedTargetChatIds = emptyList(),
                isGhostChat = false
            )
        }
        viewModelScope.launch {
            val loadedTargets = loadForwardTargets()
            _uiState.update {
                it.copy(
                    forwardTargets = loadedTargets,
                    pendingForwardPayload = payload,
                    selectedForwardTargetIds = emptySet(),
                    showForwardPicker = true
                )
            }
        }
    }

    private fun updateForwardSelection(selectedIds: Set<String>) {
        _uiState.update { it.copy(selectedForwardTargetIds = selectedIds) }
        val convId = _uiState.value.conversationId
        if (convId.isNotBlank() && !isGhostConversation(convId)) {
            pendingForwardStateStore?.updateSelectedTargets(
                sourceChatId = convId,
                selectedTargetChatIds = selectedIds.toList(),
                isGhostChat = false
            )
        }
    }

    private fun dismissForwardPicker() {
        pendingForwardStateStore?.clearPendingForward()
        _uiState.update {
            it.copy(
                showForwardPicker = false,
                pendingForwardPayload = null,
                selectedForwardTargetIds = emptySet()
            )
        }
    }

    private suspend fun restorePendingForwardIfPresent(
        conversationId: String,
        loadedMessages: List<Message>
    ) {
        val store = pendingForwardStateStore ?: return
        if (conversationId.isBlank() || isGhostConversation(conversationId)) return
        val pending = store.getPendingForward(conversationId) ?: return

        val restoredPayload: ForwardPayload? = when {
            pending.forwardedTransferIds.isNotEmpty() -> {
                val transferId = pending.forwardedTransferIds.first()
                val transfer = runCatching {
                    p2pTransferRepository?.observeTransfer(transferId)?.firstOrNull()
                }.getOrNull()
                transfer?.let { ForwardPayload.MediaTransfer(it) }
            }
            pending.forwardedMessageIds.isNotEmpty() -> {
                val msgsById = loadedMessages.associateBy { it.packetId }
                val matched = pending.forwardedMessageIds.mapNotNull { msgsById[it] }
                when {
                    matched.size > 1 -> ForwardPayload.MultiSelection(matched)
                    matched.size == 1 -> ForwardPayload.TextMessage(matched.first())
                    else -> null
                }
            }
            else -> null
        }

        if (restoredPayload == null) return
        val loadedTargets = loadForwardTargets()
        val validTargetIds = loadedTargets.map { it.conversationId }.toSet()
        val restoredSelection = pending.selectedTargetChatIds.filter { it in validTargetIds }.toSet()
        _uiState.update {
            it.copy(
                forwardTargets = loadedTargets,
                pendingForwardPayload = restoredPayload,
                selectedForwardTargetIds = restoredSelection,
                showForwardPicker = true
            )
        }
    }

    private fun isGhostConversation(conversationId: String): Boolean {
        return conversationId.startsWith("ghost_", ignoreCase = true)
    }

    private fun resolveReplyPreview(message: Message): Pair<String, String> {
        val title = if (message.isOutgoing) {
            "You"
        } else {
            _uiState.value.participantName.ifBlank { message.senderNxId }
        }
        val snippet = when (message.messageType) {
            MessageType.IMAGE -> "Photo"
            MessageType.VIDEO -> "Video"
            MessageType.VOICE, MessageType.AUDIO -> "Voice message"
            MessageType.GIF -> "GIF"
            MessageType.MEME -> "Meme"
            MessageType.DOCUMENT, MessageType.FILE -> message.plainTextContent.ifBlank { "Document" }
            else -> message.plainTextContent.ifBlank { message.replyToSnippet.orEmpty() }
        }
        return title to snippet
    }

    private fun buildRestoredReplyMessage(
        conversationId: String,
        participantNxId: String,
        draft: com.nexa.app.data.local.entity.ChatDraftEntity
    ): Message? {
        val replyId = draft.replyToMessageId?.takeIf { it.isNotBlank() } ?: return null
        val existing = _uiState.value.messages.firstOrNull { it.packetId == replyId }
        if (existing != null) return existing
        val isOutgoing = draft.replyPreviewTitle.equals("You", ignoreCase = true)
        return Message(
            packetId = replyId,
            conversationId = conversationId,
            senderNxId = if (isOutgoing) "me" else participantNxId,
            recipientNxId = if (isOutgoing) participantNxId else "me",
            plainTextContent = draft.replyPreviewSnippet.orEmpty(),
            status = MessageStatus.SENT,
            timestamp = draft.updatedAt,
            isOutgoing = isOutgoing,
            replyToSnippet = draft.replyPreviewSnippet
        )
    }

    fun flushDraftNow(fromOnCleared: Boolean = false) {
        val state = _uiState.value
        val convId = state.conversationId
        if (convId.isBlank() || isGhostConversation(convId)) return
        draftSaveJob?.cancel()
        if (fromOnCleared) {
            val draftText = state.inputText
            val replyMsg = state.replyingToMessage
            val replyTitle = state.restoredReplyTitle
            val replySnippet = state.restoredReplySnippet
            kotlinx.coroutines.CoroutineScope(ioDispatcher + kotlinx.coroutines.SupervisorJob()).launch {
                draftWriteMutex.withLock {
                    persistDraftSnapshot(
                        conversationId = convId,
                        draftText = draftText,
                        replyMessage = replyMsg,
                        replyTitle = replyTitle,
                        replySnippet = replySnippet
                    )
                }
            }
        } else {
            viewModelScope.launch {
                draftWriteMutex.withLock {
                    val latest = _uiState.value
                    if (latest.conversationId == convId) {
                        persistDraftSnapshot(
                            conversationId = convId,
                            draftText = latest.inputText,
                            replyMessage = latest.replyingToMessage,
                            replyTitle = latest.restoredReplyTitle,
                            replySnippet = latest.restoredReplySnippet
                        )
                    }
                }
            }
        }
    }

    private suspend fun persistDraftSnapshot(
        conversationId: String,
        draftText: String,
        replyMessage: Message?,
        replyTitle: String?,
        replySnippet: String?
    ) {
        if (conversationId.isBlank() || isGhostConversation(conversationId)) return
        val replyId = replyMessage?.packetId?.takeIf { it.isNotBlank() }
        if (draftText.isBlank() && replyId == null) {
            chatRepository.clearDraft(conversationId)
            return
        }
        val resolvedPreview = replyMessage?.let { resolveReplyPreview(it) }
        val finalTitle = replyTitle?.takeIf { it.isNotBlank() } ?: resolvedPreview?.first
        val finalSnippet = replySnippet?.takeIf { it.isNotBlank() } ?: resolvedPreview?.second
        chatRepository.saveDraftWithReplyPreview(
            conversationId = conversationId,
            draftText = draftText,
            replyToMessageId = replyId,
            replyPreviewTitle = finalTitle,
            replyPreviewSnippet = finalSnippet
        )
    }

    override fun onCleared() {
        flushDraftNow(fromOnCleared = true)
        super.onCleared()
    }

    suspend fun loadForwardTargets(): List<ForwardTargetItem> = withContext(ioDispatcher) {
        val conversations = runCatching {
            chatRepository.getConversations().firstOrNull().orEmpty()
        }.getOrDefault(emptyList())

        val myProfile = runCatching { userDao?.getLocalProfile() }.getOrNull()
        val myNxId = myProfile?.nxId.orEmpty()
        val presenceRepo = com.nexa.app.core.presence.DefaultPresenceRepository.getInstance()
        val viewerReciprocityAllows = (chatPrivacyPrefs?.showOnlineStatus ?: true) &&
            (chatPrivacyPrefs?.onlinePresenceMode ?: OnlinePrivacyMode.EVERYONE) != OnlinePrivacyMode.NOBODY

        val sorted = conversations
            .filter { !it.isArchived }
            .sortedWith(
                compareByDescending<com.nexa.app.domain.model.ChatConversation> { it.isPinned }
                    .thenBy { it.pinPosition }
                    .thenByDescending { it.lastMessageTimestamp }
                    .thenBy { it.conversationId }
            )

        val result = ArrayList<ForwardTargetItem>(sorted.size)
        for (conv in sorted) {
            if (!conv.isGroup) {
                val isBlocked = runCatching {
                    contactRepository?.isUserBlocked(conv.participantNxId)
                        ?: chatRepository.isUserBlocked(conv.participantNxId)
                }.getOrDefault(false)
                if (isBlocked) continue

                val contact = runCatching { contactRepository?.getContact(conv.participantNxId) }.getOrNull()
                val resolvedName = contact?.effectiveDisplayName?.takeIf { it.isNotBlank() }
                    ?: conv.participantName.takeIf { it.isNotBlank() }
                    ?: conv.participantNxId
                val avatarUrl = contact?.effectiveAvatarUrl ?: conv.avatarUrl

                val record = presenceRepo.getPeerPresence(conv.participantNxId)
                val canPeerAllow = com.nexa.app.core.presence.PresencePolicyEvaluator.canViewerSeeOnlineStatus(
                    showOnlineStatus = record.showOnlineStatus,
                    mode = record.onlinePrivacyMode,
                    viewerNxId = myNxId,
                    isViewerInContacts = (contact != null),
                    selectedAllowedNxIds = record.allowedViewerNxIds
                )
                val displayPresence = com.nexa.app.core.presence.PresencePolicyEvaluator.resolvePresenceDisplay(
                    isPeerOnline = record.isOnline,
                    isPeerTyping = record.isTyping,
                    canViewOnline = canPeerAllow && viewerReciprocityAllows,
                    offlineMode = record.offlineMode,
                    peerDisplayName = resolvedName
                )

                result.add(
                    ForwardTargetItem(
                        conversationId = conv.conversationId,
                        targetNxId = conv.participantNxId,
                        displayName = resolvedName,
                        avatarUrl = avatarUrl,
                        isGroup = false,
                        memberCount = 0,
                        isPinned = conv.isPinned,
                        lastMessageTimestamp = conv.lastMessageTimestamp,
                        isOnline = displayPresence.isGreenDotVisible,
                        isOnlineGreenDotVisible = displayPresence.isGreenDotVisible,
                        isTyping = displayPresence.isTyping,
                        isPostingRestricted = false
                    )
                )
            } else {
                val chatRow = runCatching {
                    chatDao?.getChatById(conv.conversationId) ?: chatDao?.getChatByParticipant(conv.participantNxId)
                }.getOrNull()
                val sendPerm = chatRow?.sendPermission ?: com.nexa.app.core.group.GroupConfig.PERMISSION_EVERYONE
                val myMember = if (myNxId.isNotBlank()) {
                    runCatching { chatMemberDao?.getMember(conv.conversationId, myNxId) }.getOrNull()
                } else {
                    null
                }
                val isAdmin = myMember?.role == com.nexa.app.core.group.GroupConfig.ROLE_ADMIN
                val activeMembers = runCatching { chatMemberDao?.getActiveMembers(conv.conversationId).orEmpty() }.getOrDefault(emptyList())
                val memberCount = if (activeMembers.isNotEmpty()) activeMembers.size else 4
                val isRestricted = sendPerm == com.nexa.app.core.group.GroupConfig.PERMISSION_ADMINS_ONLY && !isAdmin
                val groupTitle = conv.title?.takeIf { it.isNotBlank() }
                    ?: chatRow?.title?.takeIf { it.isNotBlank() }
                    ?: conv.participantName.takeIf { it.isNotBlank() }
                    ?: "Group Chat"

                result.add(
                    ForwardTargetItem(
                        conversationId = conv.conversationId,
                        targetNxId = conv.participantNxId.ifBlank { conv.conversationId },
                        displayName = groupTitle,
                        avatarUrl = conv.avatarUrl ?: chatRow?.avatarUrl,
                        isGroup = true,
                        memberCount = memberCount,
                        isPinned = conv.isPinned,
                        lastMessageTimestamp = conv.lastMessageTimestamp,
                        isOnline = false,
                        isOnlineGreenDotVisible = false,
                        isTyping = false,
                        isPostingRestricted = isRestricted,
                        restrictionLabel = if (isRestricted) "Only admins can send messages" else null
                    )
                )
            }
        }
        result
    }

    /**
     * Forwards the given [payload] to every permitted target in [targets], preserving E2EE,
     * `isForwarded = true`, per-chat monotonic `clientSeq`, FIFO ordering, and Group Admins-Only locks.
     *
     * Returns the count of chats/groups successfully dispatched to.
     */
    suspend fun forwardItemsToTargets(
        targets: List<ForwardTargetItem>,
        payload: ForwardPayload
    ): Int = withContext(ioDispatcher) {
        val allowedTargets = targets.filter { !it.isPostingRestricted }
        if (allowedTargets.isEmpty()) return@withContext 0

        var successCount = 0
        val effectiveTransport = _uiState.value.selectedTransport

        for (target in allowedTargets) {
            // Double-check live group admin permission lock before dispatching
            if (target.isGroup && chatDao != null) {
                val chatRow = runCatching { chatDao.getChatById(target.conversationId) }.getOrNull()
                if (chatRow?.sendPermission == com.nexa.app.core.group.GroupConfig.PERMISSION_ADMINS_ONLY) {
                    val myNxId = runCatching { userDao?.getLocalProfile()?.nxId }.getOrNull().orEmpty()
                    val role = if (myNxId.isNotBlank()) {
                        runCatching { chatMemberDao?.getMember(target.conversationId, myNxId)?.role }.getOrNull()
                    } else null
                    if (role != com.nexa.app.core.group.GroupConfig.ROLE_ADMIN) {
                        Log.w(TAG, "Skipped forwarding to Admins-Only group ${target.conversationId}")
                        continue
                    }
                }
            }

            val forwardedToThisTarget = when (payload) {
                is ForwardPayload.TextMessage -> forwardSingleMessageToTarget(payload.message, target, effectiveTransport)
                is ForwardPayload.MultiSelection -> {
                    var allOk = payload.messages.isNotEmpty()
                    for (msg in payload.messages) {
                        if (!forwardSingleMessageToTarget(msg, target, effectiveTransport)) {
                            allOk = false
                        }
                    }
                    allOk
                }
                is ForwardPayload.MediaTransfer -> forwardTransferToTarget(payload.transfer, target)
            }
            if (forwardedToThisTarget) {
                successCount++
            }
        }

        if (successCount > 0) {
            val confirmation = if (successCount == 1 && allowedTargets.size == 1) {
                "Forwarded to ${allowedTargets.first().displayName}"
            } else {
                "Forwarded to $successCount chats"
            }
            _forwardConfirmationFlow.tryEmit(confirmation)
        }
        successCount
    }

    private suspend fun forwardSingleMessageToTarget(
        msg: Message,
        target: ForwardTargetItem,
        transport: TransportType
    ): Boolean {
        return when (msg.messageType) {
            MessageType.VOICE, MessageType.AUDIO -> {
                val meta = com.nexa.app.core.audio.VoiceNoteMetadata.fromMessage(msg)
                if (meta.filePath.isBlank()) return false
                chatRepository.sendMediaMessage(
                    recipientNxId = target.targetNxId,
                    localPath = meta.filePath,
                    messageType = msg.messageType,
                    caption = "",
                    replyToMessageId = null,
                    durationMs = meta.durationMs,
                    waveform = meta.waveform,
                    isForwarded = true
                ).isSuccess
            }
            MessageType.GIF, MessageType.MEME, MessageType.IMAGE, MessageType.VIDEO -> {
                val content = msg.plainTextContent.trim()
                if (content.startsWith("/") || content.startsWith("content://") || content.startsWith("file://")) {
                    chatRepository.sendMediaMessage(
                        recipientNxId = target.targetNxId,
                        localPath = content,
                        messageType = msg.messageType,
                        caption = "",
                        replyToMessageId = null,
                        isForwarded = true
                    ).isSuccess
                } else {
                    chatRepository.sendMessage(
                        recipientNxId = target.targetNxId,
                        text = msg.plainTextContent,
                        transport = transport,
                        destinationPhone = null,
                        replyToMessageId = null,
                        isScheduledDispatch = false,
                        isForwarded = true
                    ).isSuccess
                }
            }
            else -> {
                chatRepository.sendMessage(
                    recipientNxId = target.targetNxId,
                    text = msg.plainTextContent,
                    transport = transport,
                    destinationPhone = null,
                    replyToMessageId = null,
                    isScheduledDispatch = false,
                    isForwarded = true
                ).isSuccess
            }
        }
    }

    private suspend fun forwardTransferToTarget(
        transfer: com.nexa.app.data.local.entity.TransferEntity,
        target: ForwardTargetItem
    ): Boolean {
        val repo = p2pTransferRepository ?: return false
        val pathOrUri = transfer.localUri.ifBlank { transfer.quarantinePath.orEmpty() }
        if (pathOrUri.isBlank()) return false
        val normalized = if (pathOrUri.startsWith("/")) "file://$pathOrUri" else pathOrUri
        val parsedUri = runCatching { Uri.parse(normalized) }.getOrNull() ?: return false
        return repo.initiateTransfer(
            conversationId = target.conversationId,
            recipientNxId = target.targetNxId,
            fileUri = parsedUri,
            fileName = transfer.fileName,
            fileSizeBytes = transfer.fileSizeBytes,
            caption = transfer.caption,
            isOriginalQuality = true,
            isForwarded = true
        ).isSuccess
    }
}
