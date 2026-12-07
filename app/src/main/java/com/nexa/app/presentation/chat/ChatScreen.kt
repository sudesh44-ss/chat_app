package com.nexa.app.presentation.chat

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.nexa.app.R
import com.nexa.app.NexaApplication
import com.nexa.app.core.ghost.GhostSessionManager
import com.nexa.app.core.group.GroupHistoryPrivacyManager
import com.nexa.app.core.network.ConnectionState
import com.nexa.app.presentation.chat.components.GhostScreenshotFloatingBubble
import com.nexa.app.core.theme.NexaBadgeMonospace
import com.nexa.app.core.theme.NexaVerifiedGreen
import com.nexa.app.core.theme.NexaWarningOrange
import com.nexa.app.domain.model.Message
import com.nexa.app.domain.model.TransportType
import com.nexa.app.presentation.chat.components.AttachmentType
import com.nexa.app.presentation.chat.components.ChatOverflowAction
import com.nexa.app.core.group.events.EventRsvp
import com.nexa.app.core.group.events.GroupEvent
import com.nexa.app.core.group.power.GroupPowerWireCodec
import com.nexa.app.core.group.power.GroupSlashCommand
import com.nexa.app.core.group.power.GroupTopic
import com.nexa.app.data.worker.GroupEventReminderWorker
import com.nexa.app.presentation.chat.components.ContextMenuAction
import com.nexa.app.presentation.chat.components.CreatePollDialog
import com.nexa.app.presentation.chat.components.CreateTopicDialog
import com.nexa.app.presentation.chat.components.GroupEventBanner
import com.nexa.app.presentation.chat.components.GroupEventCreateDialog
import com.nexa.app.presentation.chat.components.GroupMemberFilterBanner
import com.nexa.app.presentation.chat.components.GroupSlashCommandMenu
import com.nexa.app.presentation.chat.components.GroupTopicTabStrip
import com.nexa.app.presentation.chat.components.NexaAttachmentMenu
import com.nexa.app.presentation.chat.components.NexaChatHeader
import com.nexa.app.presentation.chat.components.NexaChatOverflowMenu
import com.nexa.app.presentation.chat.components.NexaDeleteMessageDialog
import com.nexa.app.presentation.chat.components.NexaEmojiPicker
import com.nexa.app.presentation.chat.components.NexaMessageBubble
import com.nexa.app.presentation.chat.components.NexaVoiceNoteBubble
import com.nexa.app.presentation.chat.components.VoiceRecorderBar
import com.nexa.app.presentation.chat.components.NexaMessageComposer
import com.nexa.app.core.audio.VoiceRecorderEngine
import com.nexa.app.presentation.chat.components.NexaMessageContextMenu
import com.nexa.app.presentation.chat.components.NexaReactionPicker
import com.nexa.app.data.local.preferences.TransportRouteMode
import com.nexa.app.presentation.chat.components.NexaTransportOption
import com.nexa.app.presentation.chat.components.NexaTransportSelector
import com.nexa.app.presentation.chat.components.TransportModeSelectorSheet
import com.nexa.app.presentation.chat.components.PinDurationDialog
import com.nexa.app.presentation.chat.components.PinnedMessageBanner
import com.nexa.app.presentation.chat.components.PinnedMessagesBottomSheet
import com.nexa.app.presentation.chat.components.PinnedMessageUiModel
import com.nexa.app.presentation.chat.components.formatPinnedMessagePreview
import com.nexa.app.presentation.chat.components.ScheduleMessageDialog
import com.nexa.app.presentation.chat.components.ScheduledMessagesSheet
import com.nexa.app.presentation.chat.components.SmsFailureBottomSheet
import com.nexa.app.presentation.chat.components.SmsFallbackSheet
import com.nexa.app.data.remote.sms.SmsComposerLauncher
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import com.nexa.app.presentation.chat.components.SwipeToReplyContainer
import com.nexa.app.presentation.chat.components.VideoQualityDialog
import com.nexa.app.presentation.chat.components.VideoTranscodeProgressOverlay
import com.nexa.app.presentation.chat.components.FindInChatBar
import com.nexa.app.presentation.chat.components.SearchResultsListSheet
import com.nexa.app.presentation.chat.components.ChatDatePickerDialog
import com.nexa.app.presentation.chat.components.ChatDateSeparator
import com.nexa.app.presentation.chat.components.isSameCalendarDay
import com.nexa.app.presentation.chat.components.rememberCurrentLocalDate
import com.nexa.app.presentation.chat.components.rememberCurrentLocalDateState
import com.nexa.app.presentation.common.glass.NexaGlassSurface
import com.nexa.app.presentation.common.viewer.ProfileImageViewerDialog
import com.nexa.app.presentation.common.viewer.QuickContactAvatarPopover
import com.nexa.app.presentation.common.viewer.FullScreenProfilePhotoViewerDialog
import com.nexa.app.presentation.contacts.components.EditNicknameDialog
import com.nexa.app.presentation.contacts.components.PeerProfileDialog
import com.nexa.app.presentation.transfer.TransferUiEvent
import com.nexa.app.presentation.transfer.TransferViewModel
import com.nexa.app.presentation.transfer.components.FilePreSharePreviewDialog
import com.nexa.app.presentation.transfer.components.IncomingTransferDialog
import com.nexa.app.presentation.transfer.components.TransferProgressCard
import com.nexa.app.presentation.chat.components.MediaTransferBubble
import com.nexa.app.presentation.chat.components.ForwardRecipientPickerSheet
import com.nexa.app.presentation.chat.components.NexaTransferContextMenu
import com.nexa.app.presentation.chat.components.TransferContextMenuAction
import com.nexa.app.presentation.chat.components.TextMessageInfoDialog
import com.nexa.app.presentation.chat.components.MediaTransferInfoDialog
import com.nexa.app.presentation.chat.components.NexaDeleteTransferDialog
import com.nexa.app.domain.model.MessageStatus
import com.nexa.app.domain.model.MessageType
import com.nexa.app.presentation.camera.CollageGridLayout
import com.nexa.app.presentation.camera.NexaCollageCameraScreen
import com.nexa.app.presentation.chat.components.ComposerMediaType
import com.nexa.app.presentation.chat.components.MediaComposerPayload
import com.nexa.app.presentation.chat.components.MediaComposerScreen
import com.nexa.app.data.local.entity.TransferEntity
import com.nexa.app.presentation.settings.privacy.BlockContactConfirmationDialog
import com.nexa.app.presentation.settings.privacy.UnblockContactConfirmationDialog
import java.io.File
import kotlinx.coroutines.launch

sealed interface ChatTimelineItem {
    val timelineId: String
    val timestamp: Long
    val clientSeq: Long
    val tieBreakerSeq: Long

    data class TextMessageItem(val message: Message) : ChatTimelineItem {
        override val timelineId: String get() = message.packetId.ifBlank { "${message.conversationId}:${message.localSequence}:${message.timestamp}" }
        override val timestamp: Long get() = message.timestamp
        override val clientSeq: Long get() = message.clientSeq
        override val tieBreakerSeq: Long get() = message.localSequence
    }

    data class MediaTransferItem(val transfer: TransferEntity) : ChatTimelineItem {
        override val timelineId: String get() = "transfer_${transfer.transferId}"
        override val timestamp: Long get() = transfer.timestamp
        override val clientSeq: Long get() = transfer.clientSeq
        override val tieBreakerSeq: Long get() = transfer.transferId
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    transferViewModel: TransferViewModel? = null,
    conversationId: String,
    participantNxId: String,
    participantName: String,
    onBack: () -> Unit,
    onNavigateToProfile: ((nxId: String, conversationId: String) -> Unit)? = null,
    onNavigateToMediaExplorer: ((conversationId: String, name: String) -> Unit)? = null,
    onNavigateToWallpaper: ((conversationId: String) -> Unit)? = null,
    onNavigateToPinnedMessages: ((conversationId: String) -> Unit)? = null,
    /** Group chats: open a 1-to-1 chat with the sender, quoting the tapped message. */
    onReplyPrivately: ((nxId: String, name: String, quoted: Message) -> Unit)? = null
) {
    val uiState by viewModel.uiState.collectAsState()
    // Group chats only: NX-ID -> display name for the sender eyebrow above incoming bubbles.
    val groupMemberNames by viewModel.groupMemberNames.collectAsState()
    LaunchedEffect(conversationId, uiState.isGroup) {
        if (uiState.isGroup) viewModel.observeGroupMemberNames(conversationId)
    }
    val transferUiState = transferViewModel?.uiState?.collectAsState()?.value
    val context = LocalContext.current
    val hasValidConversation = conversationId.isNotBlank() && participantNxId.isNotBlank()
    val nexaApp = context.applicationContext as NexaApplication
    val chatsSettings by nexaApp.chatsPrefs.state.collectAsState()
    val accessibilitySettings by nexaApp.accessibilityPrefs.state.collectAsState()
    // Per-chat media visibility (Group Info toggle); revision re-reads it without recreating chat.
    val mediaVisibilityRevision by nexaApp.conversationPrefs.mediaVisibilityRevision.collectAsState()
    val mediaVisible = remember(conversationId, mediaVisibilityRevision) {
        nexaApp.conversationPrefs.isMediaVisible(conversationId)
    }

    // WhatsApp-style group events: cards with Going / Maybe / Can't go, stored locally.
    val groupEventStore = nexaApp.groupEventStore
    val groupEvents by groupEventStore.observe(conversationId).collectAsState()
    val myEventNxId = remember(conversationId) {
        runCatching { nexaApp.secureStorage.getActiveNxId() }.getOrNull().orEmpty()
    }
    var showCreateEventDialog by remember { mutableStateOf(false) }

    // Disappearing messages: per-conversation TTL, purged locally when it elapses.
    var disappearingSeconds by remember(conversationId) { mutableStateOf(0L) }
    var showDisappearingDialog by remember { mutableStateOf(false) }
    LaunchedEffect(conversationId) {
        runCatching {
            disappearingSeconds = nexaApp.database.chatDao()
                .getDisappearingSeconds(conversationId) ?: 0L
            if (disappearingSeconds > 0L) {
                nexaApp.database.messageDao().deleteMessagesOlderThan(
                    conversationId,
                    System.currentTimeMillis() - disappearingSeconds * 1000L
                )
            }
        }
    }

    // Slow Mode: per-member cooldown between messages. Admins are exempt, like WhatsApp.
    var slowModeSeconds by remember(conversationId) { mutableStateOf(0L) }
    LaunchedEffect(conversationId, uiState.isGroup) {
        if (uiState.isGroup) {
            slowModeSeconds = runCatching {
                nexaApp.groupSyncRepository.fetchGroupRemote(conversationId)?.slowModeSeconds ?: 0L
            }.getOrDefault(0L)
        }
    }
    var slowModeNow by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(slowModeSeconds) {
        while (slowModeSeconds > 0L) {
            kotlinx.coroutines.delay(1000)
            slowModeNow = System.currentTimeMillis()
        }
    }
    val slowModeRemainingSeconds = remember(uiState.messages, slowModeSeconds, slowModeNow) {
        if (slowModeSeconds <= 0L) {
            0L
        } else {
            val lastOwn = uiState.messages.lastOrNull { it.isOutgoing }?.timestamp ?: 0L
            if (lastOwn <= 0L) 0L
            else (((lastOwn + slowModeSeconds * 1000L) - slowModeNow) / 1000L).coerceAtLeast(0L)
        }
    }
    val activeConversations by nexaApp.chatRepository.getConversations().collectAsState(initial = emptyList())
    val currentConversation = activeConversations.firstOrNull { it.conversationId == conversationId }
    val keyboardController = LocalSoftwareKeyboardController.current
    val snackbarHostState = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val clipboardManager = LocalClipboardManager.current
    val isDark = isSystemInDarkTheme()

    // Encrypted SMS fallback: hand the NX1 packet to the user's own SMS app (Mode A, zero SMS permissions).
    LaunchedEffect(Unit) {
        viewModel.smsComposerRequests.collect { request ->
            val launched = SmsComposerLauncher.launch(context, request)
            if (!launched) {
                snackbarHostState.showSnackbar("No SMS application is available on this device.")
            }
        }
    }
    val currentLocalDate by rememberCurrentLocalDateState()

    var phoneInputText by remember { mutableStateOf(uiState.destinationPhone) }
    var activeViewerImageModel by remember { mutableStateOf<Any?>(null) }
    var showQuickProfilePopover by remember { mutableStateOf(false) }
    var showFullScreenPhotoViewer by remember { mutableStateOf(false) }

    // Coordinated UI state
    var isOverflowMenuOpen by remember { mutableStateOf(false) }
    var isAttachmentMenuOpen by remember { mutableStateOf(false) }
    var isEmojiPanelOpen by remember { mutableStateOf(false) }
    var showDeleteChatDialog by remember { mutableStateOf(false) }
    var showClearChatDialog by remember { mutableStateOf(false) }
    var showBackupPolicyDialog by remember { mutableStateOf(false) }
    var isGhostModeActive by androidx.compose.runtime.saveable.rememberSaveable(conversationId, participantNxId) {
        mutableStateOf(GhostSessionManager.getInstance().getSession(participantNxId)?.isInsideGhostChat == true)
    }

    var selectedMessageForMenu by remember { mutableStateOf<Message?>(null) }
    var selectedTransferForMenu by remember { mutableStateOf<TransferEntity?>(null) }
    var showMessageInfoDialog by remember { mutableStateOf<Message?>(null) }
    var showExitGroupDialog by remember { mutableStateOf(false) }
    var showTransferInfoDialog by remember { mutableStateOf<TransferEntity?>(null) }
    var transferToDelete by remember { mutableStateOf<TransferEntity?>(null) }
    var messageToDelete by remember { mutableStateOf<Message?>(null) }
    var replyingMessage by remember { mutableStateOf<Message?>(null) }
    var editingMessage by remember { mutableStateOf<Message?>(null) }
    var isVoiceRecording by remember { mutableStateOf(false) }
    var showSearchResultsSheet by remember { mutableStateOf(false) }
    var activeMediaComposerPayload by remember { mutableStateOf<MediaComposerPayload?>(null) }
    var showCollageCamera by remember { mutableStateOf(false) }
    var showCreatePollDialog by remember { mutableStateOf(false) }
    var showCreateTopicDialog by remember { mutableStateOf(false) }
    var showGroupRulesDialog by remember { mutableStateOf(false) }
    var showPeerSafetyDialog by remember { mutableStateOf(false) }
    var showSplitExpenseDialog by remember { mutableStateOf(false) }
    var showChecklistDialog by remember { mutableStateOf(false) }
    var showConsensusDialog by remember { mutableStateOf(false) }
    var showTimeLockDialog by remember { mutableStateOf(false) }
    var timeLockDelayMinutes by remember { mutableStateOf<Int?>(null) }
    var burnAfterReadingArmed by remember { mutableStateOf(false) }
    var focusDigestDismissed by remember(conversationId) { mutableStateOf(false) }
    var consensusSignRefresh by remember { mutableIntStateOf(0) }
    var expandedNoiseKeys by remember(conversationId) { mutableStateOf<Set<String>>(emptySet()) }
    val networkOnline by nexaApp.networkMonitor.isOnline.collectAsState()

    // Signal Screen Security: hide Recent Apps preview using FLAG_SECURE when enabled
    val screenSecurityActive = nexaApp.chatPrivacyPrefs.screenSecurityEnabled
    DisposableEffect(screenSecurityActive) {
        val window = (context as? Activity)?.window
        val hadFlagSecureBefore = window != null &&
            (window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE) != 0
        if (screenSecurityActive && window != null) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        }
        onDispose {
            if (screenSecurityActive && window != null && !hadFlagSecureBefore) {
                window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }
    var showVideoSizeLimitDialog by remember { mutableStateOf(false) }
    var isBannerDismissed by remember { mutableStateOf(false) }

    // "Reply privately" from this group pre-quotes the message in the destination 1-to-1 chat.
    LaunchedEffect(conversationId) {
        val pendingPrivateReply = ReplyPrivatelyHandoff.consume(conversationId)
        if (pendingPrivateReply != null) {
            replyingMessage = pendingPrivateReply
            viewModel.onEvent(ChatUiEvent.SetReplyingMessage(pendingPrivateReply))
        }
    }

    if (showDisappearingDialog) {
        DisappearingMessagesDialog(
            currentSeconds = disappearingSeconds,
            onSelect = { seconds ->
                disappearingSeconds = seconds
                coroutineScope.launch {
                    runCatching {
                        nexaApp.database.chatDao().setDisappearingSeconds(conversationId, seconds)
                        if (seconds > 0L) {
                            nexaApp.database.messageDao().deleteMessagesOlderThan(
                                conversationId,
                                System.currentTimeMillis() - seconds * 1000L
                            )
                        }
                    }
                    snackbarHostState.showSnackbar(
                        if (seconds > 0L) "New messages disappear after ${disappearingLabel(seconds)}"
                        else "Disappearing messages turned off"
                    )
                }
            },
            onDismiss = { showDisappearingDialog = false }
        )
    }

    if (showCreateEventDialog) {
        GroupEventCreateDialog(
            onCreate = { title, description, startsAtEpochMs, location ->
                val event = GroupEvent(
                    eventId = groupEventStore.newEventId(),
                    groupId = conversationId,
                    title = title,
                    description = description,
                    startsAtEpochMs = startsAtEpochMs,
                    locationOrLink = location,
                    createdByNxId = myEventNxId,
                    createdByName = participantName,
                    createdAtMs = System.currentTimeMillis()
                )
                groupEventStore.createEvent(event)
                // The creator is going by default, so they get the 30-minute reminder too.
                groupEventStore.setRsvp(conversationId, event.eventId, myEventNxId, EventRsvp.GOING)
                GroupEventReminderWorker.schedule(context, event, EventRsvp.GOING)
            },
            onDismiss = { showCreateEventDialog = false }
        )
    }

    // Client-side message reactions state map: packetId -> List<String>
    val messageReactions = remember { mutableStateMapOf<String, MutableList<String>>() }

    if (!hasValidConversation) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "Unable to open this conversation.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }

    // Ghost Chat Mode: Dedicated Ephemeral Chat Screen with Zero-Storage & Incognito IME
    if (isGhostModeActive) {
        GhostChatScreen(
            peerNxId = participantNxId,
            peerName = uiState.participantName.ifBlank { participantName },
            conversationId = conversationId,
            onExitGhostMode = { isGhostModeActive = false }
        )
        return
    }

    // Back button handling hierarchy:
    // 0) Dismiss full-screen media composer
    // 1) Dismiss context menu / reaction bar
    // 2) Dismiss search mode / search results
    // 3) Dismiss attachment / emoji / transport panel
    // 4) Pop back stack (onBack)
    BackHandler(
        enabled = showCollageCamera ||
                activeMediaComposerPayload != null ||
                selectedMessageForMenu != null ||
                selectedTransferForMenu != null ||
                showMessageInfoDialog != null ||
                showTransferInfoDialog != null ||
                transferToDelete != null ||
                showSearchResultsSheet ||
                uiState.isSearchActive ||
                isEmojiPanelOpen ||
                isAttachmentMenuOpen ||
                isOverflowMenuOpen ||
                uiState.showScheduleDialog ||
                uiState.showScheduledMessagesSheet ||
                uiState.showForwardPicker
    ) {
        when {
            uiState.showForwardPicker -> viewModel.onEvent(ChatUiEvent.DismissForwardPicker)
            showCollageCamera -> showCollageCamera = false
            activeMediaComposerPayload != null -> activeMediaComposerPayload = null
            selectedMessageForMenu != null -> selectedMessageForMenu = null
            selectedTransferForMenu != null -> selectedTransferForMenu = null
            showMessageInfoDialog != null -> showMessageInfoDialog = null
            showTransferInfoDialog != null -> showTransferInfoDialog = null
            transferToDelete != null -> transferToDelete = null
            showSearchResultsSheet -> showSearchResultsSheet = false
            uiState.isSearchActive -> viewModel.onEvent(ChatUiEvent.SetSearchActive(false))
            uiState.showScheduleDialog -> viewModel.onEvent(ChatUiEvent.SetScheduleDialogVisible(false))
            uiState.showScheduledMessagesSheet -> viewModel.onEvent(ChatUiEvent.SetScheduledMessagesSheetVisible(false))
            isOverflowMenuOpen -> isOverflowMenuOpen = false
            isEmojiPanelOpen -> isEmojiPanelOpen = false
            isAttachmentMenuOpen -> isAttachmentMenuOpen = false
        }
    }

    LaunchedEffect(conversationId, participantNxId, participantName) {
        if (!hasValidConversation) {
            viewModel.onEvent(ChatUiEvent.ClearError)
            return@LaunchedEffect
        }
        viewModel.onEvent(
            ChatUiEvent.Init(
                conversationId = conversationId,
                participantNxId = participantNxId,
                participantName = participantName
            )
        )
        transferViewModel?.bindConversation(conversationId)
    }

    LaunchedEffect(viewModel) {
        viewModel.forwardConfirmationFlow.collect { confirmationMsg ->
            snackbarHostState.showSnackbar(confirmationMsg)
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel, conversationId) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                viewModel.onEvent(ChatUiEvent.FlushDraft)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.onEvent(ChatUiEvent.FlushDraft)
        }
    }

    val cameraCaptureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicturePreview()
    ) { bitmap: Bitmap? ->
        if (bitmap == null) return@rememberLauncherForActivityResult

        val tempFile = File(context.cacheDir, "nexa_camera_${System.currentTimeMillis()}.png")
        tempFile.outputStream().use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
        }

        val uri = Uri.fromFile(tempFile)
        activeMediaComposerPayload = MediaComposerPayload(
            uri = uri,
            fileName = tempFile.name,
            fileSizeBytes = tempFile.length(),
            mimeType = "image/png",
            mediaType = ComposerMediaType.IMAGE,
            recipientNxId = participantNxId,
            conversationId = conversationId
        )
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            showCollageCamera = true
        } else {
            val activity = context as? Activity
            val shouldExplain = activity != null && ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.CAMERA)
            val message = if (shouldExplain) {
                "Camera permission is required to capture a photo."
            } else {
                "Camera access was denied. Enable camera permission in Settings to use the camera."
            }
            coroutineScope.launch { snackbarHostState.showSnackbar(message) }
        }
    }

    val launchCameraCapture: () -> Unit = {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            showCollageCamera = true
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    // Image-only picker for chat attachments.
    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 10)
    ) { uris: List<Uri> ->
        val firstUri = uris.firstOrNull() ?: return@rememberLauncherForActivityResult
        val (name, size) = queryFileInfo(context, firstUri)
        val mime = context.contentResolver.getType(firstUri) ?: "image/jpeg"
        activeMediaComposerPayload = MediaComposerPayload(
            uri = firstUri,
            fileName = name,
            fileSizeBytes = size,
            mimeType = mime,
            mediaType = ComposerMediaType.IMAGE,
            recipientNxId = participantNxId,
            conversationId = conversationId
        )
    }

    // Hardware-Accelerated Video Picker
    val videoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            val (name, size) = queryFileInfo(context, uri)
            if (size > com.nexa.app.core.security.LocalMediaSandboxManager.MAX_VIDEO_SIZE_BYTES) {
                showVideoSizeLimitDialog = true
                return@rememberLauncherForActivityResult
            }
            val mime = context.contentResolver.getType(uri) ?: "video/mp4"
            activeMediaComposerPayload = MediaComposerPayload(
                uri = uri,
                fileName = name,
                fileSizeBytes = size,
                mimeType = mime,
                mediaType = ComposerMediaType.VIDEO,
                recipientNxId = participantNxId,
                conversationId = conversationId
            )
        }
    }

    // Direct P2P File Picker via Storage Access Framework (SAF)
    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            val (name, size) = queryFileInfo(context, uri)
            val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
            val isVideo = isVideoUri(context, uri)
            if (isVideo && size > com.nexa.app.core.security.LocalMediaSandboxManager.MAX_VIDEO_SIZE_BYTES) {
                showVideoSizeLimitDialog = true
                return@rememberLauncherForActivityResult
            }
            activeMediaComposerPayload = MediaComposerPayload(
                uri = uri,
                fileName = name,
                fileSizeBytes = size,
                mimeType = mime,
                mediaType = if (isVideo) ComposerMediaType.VIDEO else ComposerMediaType.DOCUMENT,
                recipientNxId = participantNxId,
                conversationId = conversationId
            )
        }
    }

    val audioPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            val (name, size) = queryFileInfo(context, uri)
            val mime = context.contentResolver.getType(uri) ?: "audio/mpeg"
            activeMediaComposerPayload = MediaComposerPayload(
                uri = uri,
                fileName = name,
                fileSizeBytes = size,
                mimeType = mime,
                mediaType = ComposerMediaType.AUDIO,
                recipientNxId = participantNxId,
                conversationId = conversationId
            )
        }
    }

    // Zero-Leakage Local GIF / Meme Picker via SAF
    val gifPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.onEvent(ChatUiEvent.SendGifMeme(uri.toString(), com.nexa.app.domain.model.MessageType.GIF))
        }
    }

    var pendingCallIsVideo by remember { mutableStateOf(false) }
    val callPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val audioGranted = permissions[android.Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val cameraGranted = !pendingCallIsVideo ||
            permissions[android.Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

        val targetNxId = uiState.participantNxId.ifBlank { conversationId }
        if (audioGranted && cameraGranted && targetNxId.isNotBlank()) {
            val app = context.applicationContext as? NexaApplication
            app?.callManager?.startCall(peerNxId = targetNxId, isVideo = pendingCallIsVideo)
        } else {
            coroutineScope.launch {
                snackbarHostState.showSnackbar("Call permissions are required to place a call.")
            }
        }
    }

    val initiateCall: (Boolean) -> Unit = { isVideo ->
        val targetNxId = uiState.participantNxId.ifBlank { conversationId }
        if (targetNxId.isNotBlank()) {
            val audioGranted = ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            val cameraGranted = !isVideo || ContextCompat.checkSelfPermission(context, android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

            if (audioGranted && cameraGranted) {
                val app = context.applicationContext as? NexaApplication
                app?.callManager?.startCall(peerNxId = targetNxId, isVideo = isVideo)
            } else {
                pendingCallIsVideo = isVideo
                val perms = mutableListOf(android.Manifest.permission.RECORD_AUDIO)
                if (isVideo) perms.add(android.Manifest.permission.CAMERA)
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                    if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                        perms.add(android.Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
                callPermissionLauncher.launch(perms.toTypedArray())
            }
        }
    }

    val transportPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        if (uiState.selectedRouteMode == TransportRouteMode.MESH) {
            val anyMeshGranted = permissions.values.any { it }
            if (anyMeshGranted) {
                (context.applicationContext as? NexaApplication)?.dtnRepository?.startMesh()
            }
        }
    }

    val voiceRecorderEngine = remember { VoiceRecorderEngine(context) }
    LaunchedEffect(isVoiceRecording) {
        viewModel.onEvent(ChatUiEvent.OnVoiceRecordingStateChanged(isVoiceRecording))
    }
    DisposableEffect(conversationId) {
        onDispose {
            viewModel.onEvent(ChatUiEvent.SetTypingIdleNow)
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            voiceRecorderEngine.cancelRecording()
        }
    }

    // Normal Chat Screenshot Detection: Screenshots are never blocked; dispatch PACKET_NORMAL_SCREENSHOT
    // to peer when in Normal Chat (recipient's Screenshot Notification [ON/OFF] toggle gates display).
    DisposableEffect(participantNxId, uiState.isGroup, isGhostModeActive) {
        val activity = context as? Activity
        val detector = if (!isGhostModeActive && !uiState.isGroup && participantNxId.isNotBlank() && activity != null) {
            com.nexa.app.core.security.ScreenshotDetector(activity) {
                val app = context.applicationContext as? NexaApplication ?: return@ScreenshotDetector
                coroutineScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    val myNxId = runCatching { app.secureStorage.getActiveNxId() }.getOrNull().orEmpty()
                    if (myNxId.isNotBlank()) {
                        val packet = com.nexa.app.core.proto.NexaWirePacket(
                            packetId = java.util.UUID.randomUUID().toString(),
                            type = com.nexa.app.core.proto.PacketType.PACKET_NORMAL_SCREENSHOT,
                            senderNxId = myNxId,
                            recipientNxId = participantNxId,
                            timestamp = System.currentTimeMillis()
                        )
                        app.webSocketManager.sendPacket(packet)
                    }
                }
            }
        } else {
            null
        }
        detector?.startListening()
        onDispose {
            detector?.stopListening()
        }
    }

    val recordAudioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            val started = voiceRecorderEngine.startRecording()
            if (started) {
                isVoiceRecording = true
            }
        } else {
            coroutineScope.launch {
                snackbarHostState.showSnackbar("Microphone permission is required to record voice notes.")
            }
        }
    }

    val startVoiceRecording: () -> Unit = {
        val audioGranted = ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (audioGranted) {
            val started = voiceRecorderEngine.startRecording()
            if (started) {
                isVoiceRecording = true
            }
        } else {
            recordAudioPermissionLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
        }
    }

    // Forward transcoded video outputs to P2P Swarm Engine
    LaunchedEffect(Unit) {
        viewModel.videoReadyFlow.collect { ready ->
            if (transferViewModel != null) {
                transferViewModel.onEvent(
                    TransferUiEvent.InitiateTransfer(
                        conversationId = ready.conversationId,
                        recipientNxId = ready.recipientNxId,
                        uri = Uri.fromFile(ready.file),
                        fileName = ready.fileName,
                        fileSizeBytes = ready.fileSizeBytes,
                        reservedTransferId = ready.reservedTransferId
                    )
                )
            }
        }
    }

    // Controlled file release actions
    val openVerifiedFile: (com.nexa.app.data.local.entity.TransferEntity) -> Unit = remember(context) {
        { transfer ->
            val file = File(transfer.localUri)
            if (file.exists()) {
                try {
                    val contentUri = androidx.core.content.FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        file
                    )
                    val ext = transfer.fileName.substringAfterLast('.', "").lowercase()
                    val mimeType = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
                    val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                        setDataAndType(contentUri, mimeType)
                        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(android.content.Intent.createChooser(intent, "Open file with"))
                } catch (e: Exception) {
                    android.widget.Toast.makeText(context, "No app found to open this file", android.widget.Toast.LENGTH_SHORT).show()
                }
            } else {
                android.widget.Toast.makeText(context, "File not available in safe vault", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    val saveVerifiedFileToDevice: (com.nexa.app.data.local.entity.TransferEntity) -> Unit = remember(
        context,
        chatsSettings.mediaVisibilityEnabled
    ) {
        { transfer ->
            if (!chatsSettings.mediaVisibilityEnabled) {
                android.widget.Toast.makeText(
                    context,
                    "Media saving is disabled in Settings → Chats",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            } else {
                val sourceFile = File(transfer.localUri)
                if (sourceFile.exists()) {
                    try {
                        val downloadsDir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
                        val nexaDir = File(downloadsDir, "NEXA").apply { if (!exists()) mkdirs() }
                        val destFile = File(nexaDir, transfer.fileName)
                        sourceFile.copyTo(destFile, overwrite = true)
                        android.widget.Toast.makeText(context, "Saved to Downloads/NEXA/${transfer.fileName}", android.widget.Toast.LENGTH_LONG).show()
                    } catch (e: Exception) {
                        android.widget.Toast.makeText(context, "Failed to save file: ${e.localizedMessage}", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    // Unified causal FIFO timeline shared across date search, jump scroll, and LazyColumn
    val timelineItems = remember(
        uiState.messages,
        transferUiState?.conversationTransfers,
        uiState.isGroup,
        uiState.topicsEnabled,
        uiState.activeTopicId,
        uiState.hideServiceMessages,
        uiState.memberFilterNxId,
        uiState.messageTopicByPacketId
    ) {
        val filteredMsgs = uiState.messages.filter { msg ->
            if (GroupPowerWireCodec.decodePollVote(msg.plainTextContent) != null) return@filter false
            if (uiState.isGroup && uiState.hideServiceMessages && msg.messageType == MessageType.SYSTEM) {
                return@filter false
            }
            if (uiState.isGroup && uiState.topicsEnabled) {
                val msgTopic = uiState.messageTopicByPacketId[msg.packetId]
                    ?: GroupPowerWireCodec.unwrapMessage(msg.plainTextContent).topicId
                if (msgTopic != uiState.activeTopicId) return@filter false
            }
            val memberFilter = uiState.memberFilterNxId
            if (!memberFilter.isNullOrBlank()) {
                val sender = if (msg.isOutgoing) uiState.myNxId.ifBlank { msg.senderNxId } else msg.senderNxId
                if (sender != memberFilter && msg.senderNxId != memberFilter) return@filter false
            }
            true
        }
        val filteredTransfers = transferUiState?.conversationTransfers.orEmpty().filter { transfer ->
            val memberFilter = uiState.memberFilterNxId
            if (!memberFilter.isNullOrBlank()) {
                val sender = if (!transfer.isIncoming) uiState.myNxId else participantNxId
                sender == memberFilter
            } else {
                true
            }
        }
        val msgs = filteredMsgs.map { ChatTimelineItem.TextMessageItem(it) }
        val transfers = filteredTransfers.map { ChatTimelineItem.MediaTransferItem(it) }
        (msgs + transfers).sortedWith(
            compareBy<ChatTimelineItem>(
                { it.timestamp },
                { if (it.clientSeq > 0L) 1 else 0 },
                { it.clientSeq },
                { it.tieBreakerSeq }
            )
        )
    }
    val latestTimelineItems by rememberUpdatedState(timelineItems)

    // Index of the unread divider inside the timeline (-1 when everything was already read).
    val unreadDividerIndex = remember(timelineItems, uiState.firstUnreadPacketId) {
        val target = uiState.firstUnreadPacketId ?: return@remember -1
        timelineItems.indexOfFirst { it.timelineId == target }
    }
    // Floating ↓ appears once the user scrolls past the unread divider.
    val showJumpToUnread = unreadDividerIndex >= 0 &&
        listState.firstVisibleItemIndex > unreadDividerIndex

    // Sequential voice auto-play: publish this conversation's voice notes as a play queue.
    LaunchedEffect(timelineItems) {
        val tracks = timelineItems
            .filterIsInstance<ChatTimelineItem.TextMessageItem>()
            .map { it.message }
            .filter { it.messageType == MessageType.VOICE || it.messageType == MessageType.AUDIO }
            .mapNotNull { msg ->
                val meta = com.nexa.app.core.audio.VoiceNoteMetadata.fromMessage(msg)
                if (meta.filePath.isBlank()) return@mapNotNull null
                com.nexa.app.core.audio.VoiceTrack(
                    mediaId = msg.packetId,
                    pathOrUri = meta.filePath,
                    fallbackDurationMs = meta.durationMs,
                    chatId = msg.conversationId,
                    participantNxId = if (msg.isOutgoing) null else msg.senderNxId,
                    peerName = uiState.participantName,
                    peerAvatarUrl = uiState.participantAvatarUrl,
                    isGroup = uiState.isGroup,
                    isAudioFile = msg.messageType == MessageType.AUDIO
                )
            }
        runCatching {
            com.nexa.app.core.audio.VoiceNotePlayerManager.getInstance(context).prepareQueue(tracks)
        }
    }

    // Navigate and scroll to target message/transfer (and its top date header) from search / date navigation / pinned banner
    LaunchedEffect(viewModel) {
        viewModel.navigateToMessageFlow.collect { targetId ->
            var targetIndex = latestTimelineItems.indexOfFirst { item ->
                item.timelineId == targetId ||
                    (item is ChatTimelineItem.TextMessageItem && item.message.packetId == targetId)
            }
            if (targetIndex < 0) {
                // Allow a brief frame for expanded older history to recompose into latestTimelineItems
                repeat(5) {
                    kotlinx.coroutines.delay(16)
                    targetIndex = latestTimelineItems.indexOfFirst { item ->
                        item.timelineId == targetId ||
                            (item is ChatTimelineItem.TextMessageItem && item.message.packetId == targetId)
                    }
                    if (targetIndex >= 0) return@repeat
                }
            }
            if (targetIndex >= 0) {
                listState.animateScrollToItem(targetIndex)
            } else {
                snackbarHostState.showSnackbar("Message is no longer available in this chat")
            }
        }
    }

    // Auto-scroll to bottom on new message or media transfer
    LaunchedEffect(timelineItems.size) {
        val total = latestTimelineItems.size
        if (total > 0 && uiState.highlightedMessageId == null) {
            listState.animateScrollToItem(total - 1)
        }
    }

    LaunchedEffect(uiState.errorMessage) {
        uiState.errorMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.onEvent(ChatUiEvent.ClearError)
        }
    }

    LaunchedEffect(transferUiState?.errorMessage) {
        transferUiState?.errorMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            transferViewModel?.onEvent(TransferUiEvent.ClearError)
        }
    }

    LaunchedEffect(uiState.pinLimitReachedSnackbar) {
        if (uiState.pinLimitReachedSnackbar) {
            snackbarHostState.showSnackbar(
                message = "Pin limit reached: You can pin up to 4 messages in this chat. Unpin an existing message to pin another one."
            )
            viewModel.onEvent(ChatUiEvent.DismissPinLimitSnackbar)
        }
    }

    // Incoming P2P Transfer Prompt Dialog
    transferUiState?.incomingOffer?.let { offer ->
        IncomingTransferDialog(
            offer = offer,
            onAccept = { transferViewModel?.onEvent(TransferUiEvent.AcceptOffer(it)) },
            onDecline = { transferViewModel?.onEvent(TransferUiEvent.DeclineOffer(it)) }
        )
    }

    // Video > 100 MB Threshold Alert Dialog (Dark-Slate Glass)
    if (showVideoSizeLimitDialog) {
        AlertDialog(
            onDismissRequest = { showVideoSizeLimitDialog = false },
            containerColor = Color(0xF00F172A),
            titleContentColor = Color.White,
            textContentColor = Color(0xFFCBD5E1),
            title = {
                Text(
                    text = "Video Size Limit",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "Video exceeds the 100 MB limit. Please select a video up to 100 MB.",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = { showVideoSizeLimitDialog = false },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                ) {
                    Text("OK", fontWeight = FontWeight.SemiBold)
                }
            }
        )
    }

    // Video Quality Selection Dialog
    if (uiState.showVideoQualityDialog && uiState.pendingVideoCandidate != null) {
        val candidate = uiState.pendingVideoCandidate!!
        VideoQualityDialog(
            originalSizeBytes = candidate.metadata.sizeBytes,
            durationFormatted = candidate.metadata.durationFormatted,
            resolution = "${candidate.metadata.displayWidth}x${candidate.metadata.displayHeight}",
            estimatedCompressedBytes = candidate.estimatedCompressedBytes,
            onSelectMode = { mode, rememberChoice ->
                viewModel.onEvent(ChatUiEvent.OnSelectVideoQuality(mode, rememberChoice))
            },
            onDismiss = {
                viewModel.onEvent(ChatUiEvent.DismissVideoQualityDialog)
            }
        )
    }

    // Recipient Phone Input Dialog for Port 8901 Data SMS
    if (uiState.showPhoneDialog) {
        AlertDialog(
            onDismissRequest = { viewModel.onEvent(ChatUiEvent.SetPhoneDialogVisible(false)) },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Phone,
                        contentDescription = null,
                        tint = NexaWarningOrange,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Recipient Phone Number",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            text = {
                Column {
                    Text(
                        text = "Data SMS routes binary PDUs over Port 8901 directly to this phone number, completely hidden from Google Messages & standard inboxes.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedTextField(
                        value = phoneInputText,
                        onValueChange = { phoneInputText = it },
                        label = { Text("E.164 Phone (e.g. +919876543210)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.onEvent(ChatUiEvent.SetDestinationPhone(phoneInputText.trim()))
                        viewModel.onEvent(ChatUiEvent.SetPhoneDialogVisible(false))
                        if (uiState.inputText.isNotBlank()) {
                            viewModel.onEvent(ChatUiEvent.SendMessage)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = NexaWarningOrange)
                ) {
                    Text("Save & Continue", color = Color.Black)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { viewModel.onEvent(ChatUiEvent.SetPhoneDialogVisible(false)) }
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    // Carrier SMS & Multi-Transport Failure Remediation Sheet
    if (uiState.showSmsFailureSheet && uiState.failedMessageCandidate != null) {
        SmsFailureBottomSheet(
            failedMessage = uiState.failedMessageCandidate!!,
            onRetryTransport = { transport ->
                viewModel.onEvent(ChatUiEvent.RetryFailedMessage(transport))
            },
            onDismiss = {
                viewModel.onEvent(ChatUiEvent.DismissSmsFailureSheet)
            }
        )
    }

    // Encrypted SMS fallback sheet (consent, handoff, manual NX1 import)
    if (uiState.smsFallback.isOpen) {
        SmsFallbackSheet(
            state = uiState.smsFallback,
            draftText = uiState.inputText,
            onDismiss = { viewModel.onEvent(ChatUiEvent.CloseSmsFallback) },
            onPrepare = { viewModel.onEvent(ChatUiEvent.PrepareSmsFallback) },
            onOpenSmsApp = { viewModel.onEvent(ChatUiEvent.ConfirmSmsFallbackHandoff) },
            onMarkSent = { viewModel.onEvent(ChatUiEvent.MarkSmsFallbackSent) },
            onCopyPacket = {
                uiState.smsFallback.plan?.bodyText?.let { clipboardManager.setText(AnnotatedString(it)) }
            },
            onImportSenderChanged = { viewModel.onEvent(ChatUiEvent.SetSmsImportSender(it)) },
            onImportBodyChanged = { viewModel.onEvent(ChatUiEvent.SetSmsImportBody(it)) },
            onImport = { viewModel.onEvent(ChatUiEvent.ImportSmsPacket) },
            onCopyAck = {
                uiState.smsFallback.ackToken?.let { clipboardManager.setText(AnnotatedString(it)) }
            }
        )
    }

    // 3-Tier Identity Profile Dialog
    if (uiState.showProfileDialog) {
        PeerProfileDialog(
            nxId = participantNxId,
            originalRegisteredName = uiState.originalProfileName.ifBlank { participantName },
            customNickname = uiState.customNickname,
            deviceContactName = uiState.deviceContactName,
            avatarUrl = uiState.participantAvatarUrl,
            deviceContactPhotoUri = uiState.deviceContactPhotoUri,
            onEditNickname = {
                viewModel.onEvent(ChatUiEvent.SetProfileDialogVisible(false))
                viewModel.onEvent(ChatUiEvent.SetNicknameDialogVisible(true))
            },
            onDismiss = {
                viewModel.onEvent(ChatUiEvent.SetProfileDialogVisible(false))
            }
        )
    }

    // Client-Side Contact Nickname Dialog
    if (uiState.showNicknameDialog) {
        EditNicknameDialog(
            contactNxId = participantNxId,
            originalProfileName = uiState.originalProfileName.ifBlank { participantName },
            currentNickname = uiState.customNickname,
            onSaveNickname = { newNick ->
                viewModel.onEvent(ChatUiEvent.SaveNickname(newNick))
            },
            onDismiss = {
                viewModel.onEvent(ChatUiEvent.SetNicknameDialogVisible(false))
            }
        )
    }

    // Pin Duration Selection Dialog
    if (uiState.showPinDurationDialog && uiState.candidateMessageToPin != null) {
        PinDurationDialog(
            onDismiss = {
                viewModel.onEvent(ChatUiEvent.DismissPinDurationDialog)
            },
            onConfirmPin = { duration ->
                viewModel.onEvent(ChatUiEvent.ConfirmPinMessage(duration))
            }
        )
    }

    // Schedule Message Dialog
    if (uiState.showScheduleDialog) {
        ScheduleMessageDialog(
            initialText = uiState.inputText,
            onDismiss = {
                viewModel.onEvent(ChatUiEvent.SetScheduleDialogVisible(false))
            },
            onScheduleConfirm = { scheduledEpochMillis ->
                viewModel.onEvent(ChatUiEvent.ScheduleCurrentMessage(scheduledEpochMillis))
            }
        )
    }

    // Scheduled Messages Sheet
    if (uiState.showScheduledMessagesSheet) {
        ScheduledMessagesSheet(
            scheduledMessages = uiState.scheduledMessages,
            onCancelSchedule = { scheduleId ->
                viewModel.onEvent(ChatUiEvent.CancelScheduledMessage(scheduleId))
            },
            onDismiss = {
                viewModel.onEvent(ChatUiEvent.SetScheduledMessagesSheetVisible(false))
            }
        )
    }

    // Find in Chat Results Sheet
    if (showSearchResultsSheet && uiState.searchResults.isNotEmpty()) {
        SearchResultsListSheet(
            query = uiState.searchQuery,
            results = uiState.searchResults,
            participantName = uiState.participantName,
            onSelectMessage = { selectedMsg ->
                showSearchResultsSheet = false
                viewModel.onEvent(ChatUiEvent.SelectSearchResult(selectedMsg))
            },
            onDismiss = { showSearchResultsSheet = false }
        )
    }

    // Date-Based Navigation Dialog
    if (uiState.showDatePickerDialog) {
        ChatDatePickerDialog(
            onDateSelected = { epochDayMillis ->
                viewModel.onEvent(ChatUiEvent.SelectDate(epochDayMillis))
            },
            onDismiss = {
                viewModel.onEvent(ChatUiEvent.SetDatePickerVisible(false))
            }
        )
    }

    // Profile Photo Viewer Dialog
    activeViewerImageModel?.let { photoModel ->
        ProfileImageViewerDialog(
            imageModel = photoModel,
            onDismiss = { activeViewerImageModel = null }
        )
    }

    // Quick Contact Avatar Popover
    if (showQuickProfilePopover) {
        val isGrp = conversationId.contains("group", ignoreCase = true) ||
            participantNxId.startsWith("GRP-") ||
            participantNxId.contains("GROUP", ignoreCase = true)
        val resolvedName = uiState.participantName.ifBlank { participantName }

        QuickContactAvatarPopover(
            contactName = resolvedName,
            avatarUrl = uiState.participantAvatarUrl,
            deviceContactPhotoUri = uiState.deviceContactPhotoUri,
            isGroup = isGrp,
            isFromChatHeader = true,
            isPeerOnline = uiState.peerPresenceUiState.isGreenDotVisible,
            isPeerTyping = uiState.peerPresenceUiState.isTyping,
            onDismiss = { showQuickProfilePopover = false },
            onPhotoClick = {
                showQuickProfilePopover = false
                showFullScreenPhotoViewer = true
            },
            onOpenChat = null,
            onVoiceCall = {
                showQuickProfilePopover = false
                initiateCall(false)
            },
            onVideoCall = {
                showQuickProfilePopover = false
                initiateCall(true)
            },
            onViewContact = {
                showQuickProfilePopover = false
                if (onNavigateToProfile != null) {
                    onNavigateToProfile(participantNxId, conversationId)
                } else {
                    viewModel.onEvent(ChatUiEvent.SetProfileDialogVisible(true))
                }
            }
        )
    }

    // Full-Screen Profile Photo Viewer
    if (showFullScreenPhotoViewer) {
        val isGrp = conversationId.contains("group", ignoreCase = true) ||
            participantNxId.startsWith("GRP-") ||
            participantNxId.contains("GROUP", ignoreCase = true)
        val resolvedName = uiState.participantName.ifBlank { participantName }
        val photoModel = uiState.participantAvatarUrl ?: uiState.deviceContactPhotoUri

        FullScreenProfilePhotoViewerDialog(
            imageModel = photoModel,
            contactName = resolvedName,
            isGroup = isGrp,
            onDismiss = { showFullScreenPhotoViewer = false },
            onOpenChat = null,
            onVoiceCall = {
                showFullScreenPhotoViewer = false
                initiateCall(false)
            },
            onVideoCall = {
                showFullScreenPhotoViewer = false
                initiateCall(true)
            },
            onViewContact = {
                showFullScreenPhotoViewer = false
                if (onNavigateToProfile != null) {
                    onNavigateToProfile(participantNxId, conversationId)
                } else {
                    viewModel.onEvent(ChatUiEvent.SetProfileDialogVisible(true))
                }
            }
        )
    }

    // Delete Message Confirmation Dialog
    if (messageToDelete != null) {
        val msg = messageToDelete!!
        NexaDeleteMessageDialog(
            isOutgoing = msg.isOutgoing,
            onDeleteForMe = {
                viewModel.onEvent(ChatUiEvent.DeleteMessage(msg))
                messageToDelete = null
                coroutineScope.launch {
                    snackbarHostState.showSnackbar("Message deleted")
                }
            },
            onDeleteForEveryone = {
                viewModel.onEvent(ChatUiEvent.DeleteMessage(msg))
                messageToDelete = null
                coroutineScope.launch {
                    snackbarHostState.showSnackbar("Message deleted for everyone")
                }
            },
            onDismiss = { messageToDelete = null }
        )
    }

    if (showDeleteChatDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteChatDialog = false },
            title = { Text("Delete chat?") },
            text = { Text("Are you sure you want to delete this chat and its local messages?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteChatDialog = false
                        coroutineScope.launch {
                            val result = nexaApp.chatRepository.deleteChat(conversationId)
                            if (result.isSuccess) {
                                snackbarHostState.showSnackbar("Chat deleted")
                                onBack()
                            } else {
                                snackbarHostState.showSnackbar(result.exceptionOrNull()?.message ?: "Unable to delete chat")
                            }
                        }
                    }
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteChatDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showClearChatDialog) {
        AlertDialog(
            onDismissRequest = { showClearChatDialog = false },
            title = { Text("Clear chat?") },
            text = { Text("This will remove all messages from this conversation while preserving the chat itself.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearChatDialog = false
                        coroutineScope.launch {
                            val result = nexaApp.chatRepository.clearChatMessages(conversationId)
                            if (result.isSuccess) {
                                snackbarHostState.showSnackbar("Chat cleared")
                            } else {
                                snackbarHostState.showSnackbar(result.exceptionOrNull()?.message ?: "Unable to clear chat")
                            }
                        }
                    }
                ) {
                    Text("Clear")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearChatDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showBackupPolicyDialog) {
        val conv = currentConversation
        com.nexa.app.presentation.backup.components.ConversationBackupPolicyDialog(
            conversationTitle = uiState.participantName.ifBlank { participantName },
            currentPolicy = conv?.backupPolicy ?: com.nexa.app.domain.model.ConversationBackupPolicy.DEFAULT,
            currentCustomCategories = conv?.customBackupCategories,
            onDismiss = { showBackupPolicyDialog = false },
            onSavePolicy = { policy, customCats ->
                coroutineScope.launch {
                    nexaApp.driveBackupRepository.setConversationBackupPolicy(conversationId, policy, customCats)
                    val label = policy.name.lowercase().replaceFirstChar { it.uppercase() }
                    snackbarHostState.showSnackbar("Backup policy set to $label")
                }
            }
        )
    }

    if (uiState.showBlockContactDialog) {
        BlockContactConfirmationDialog(
            contactName = uiState.participantName.ifBlank { participantName },
            onConfirmBlock = { alsoReport, deleteChat ->
                viewModel.onEvent(ChatUiEvent.BlockContact(alsoReport, deleteChat))
                if (alsoReport) {
                    coroutineScope.launch {
                        snackbarHostState.showSnackbar("Contact blocked. Report feature is not supported in this build.")
                    }
                } else {
                    coroutineScope.launch {
                        snackbarHostState.showSnackbar("Contact blocked")
                    }
                }
            },
            onDismiss = { viewModel.onEvent(ChatUiEvent.SetBlockDialogVisible(false)) }
        )
    }

    if (uiState.showCancelRequestDialog) {
        val peerLabel = uiState.participantName.ifBlank { participantName.ifBlank { uiState.participantNxId } }
        AlertDialog(
            onDismissRequest = { viewModel.onEvent(ChatUiEvent.DismissCancelOutgoingRequestDialog) },
            containerColor = if (isDark) Color(0xFF141820) else MaterialTheme.colorScheme.surface,
            title = {
                Text(
                    text = "Cancel Request?",
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "Are you really sure you want to cancel your request to $peerLabel?"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.onEvent(ChatUiEvent.ConfirmCancelOutgoingRequest)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = Color.White
                    )
                ) {
                    Text("Yes, Cancel Request", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { viewModel.onEvent(ChatUiEvent.DismissCancelOutgoingRequestDialog) }
                ) {
                    Text("No, Keep Request")
                }
            }
        )
    }

    if (uiState.showUnblockContactDialog) {
        UnblockContactConfirmationDialog(
            contactName = uiState.participantName.ifBlank { participantName },
            onConfirmUnblock = {
                viewModel.onEvent(ChatUiEvent.UnblockContact)
                coroutineScope.launch {
                    snackbarHostState.showSnackbar("Contact unblocked")
                }
            },
            onDismiss = { viewModel.onEvent(ChatUiEvent.SetUnblockDialogVisible(false)) }
        )
    }

    val backgroundColor = if (isDark) Color.Black else Color.White
    val wallpaperRevision by nexaApp.conversationPrefs.wallpaperRevision.collectAsState()
    val activeWallpaperPreset = remember(conversationId, wallpaperRevision, isDark) {
        val savedId = nexaApp.conversationPrefs.getEffectiveWallpaper(conversationId)
        com.nexa.app.presentation.chat.settings.NexaWallpaperCatalog.resolvePreset(savedId, isDark)
    }

    val isSpotlightActive = selectedMessageForMenu != null || selectedTransferForMenu != null
    val spotlightBlurRadius by animateDpAsState(
        targetValue = if (isSpotlightActive) 16.dp else 0.dp,
        animationSpec = tween(durationMillis = 250),
        label = "spotlightBlur"
    )
    val spotlightScale by animateFloatAsState(
        targetValue = if (isSpotlightActive) 1.02f else 0.96f,
        animationSpec = spring(dampingRatio = 0.82f, stiffness = 420f),
        label = "spotlightScale"
    )
    val spotlightScrimAlpha by animateFloatAsState(
        targetValue = if (isSpotlightActive) 0.50f else 0f,
        animationSpec = tween(durationMillis = 200),
        label = "spotlightScrimAlpha"
    )

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = backgroundColor,
        modifier = Modifier.imePadding()
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            com.nexa.app.presentation.chat.settings.ChatWallpaperBackgroundLayer(
                preset = activeWallpaperPreset,
                isDark = isDark,
                modifier = Modifier.fillMaxSize()
            )
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (spotlightBlurRadius > 0.dp) {
                            Modifier.blur(spotlightBlurRadius)
                        } else Modifier
                    ),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                // 1. Fixed Capsule Glass Header or Find In Chat Bar
                if (uiState.isSearchActive) {
                    FindInChatBar(
                        query = uiState.searchQuery,
                        onQueryChanged = { viewModel.onEvent(ChatUiEvent.OnSearchQueryChanged(it)) },
                        onClearQuery = { viewModel.onEvent(ChatUiEvent.ClearSearchQuery) },
                        matchCount = uiState.searchResults.size,
                        currentMatchIndex = uiState.searchMatchIndex,
                        isSearching = uiState.isSearching,
                        onPreviousMatch = { viewModel.onEvent(ChatUiEvent.PreviousSearchMatch) },
                        onNextMatch = { viewModel.onEvent(ChatUiEvent.NextSearchMatch) },
                        onDatePickerClicked = { viewModel.onEvent(ChatUiEvent.SetDatePickerVisible(true)) },
                        onDismiss = { viewModel.onEvent(ChatUiEvent.SetSearchActive(false)) },
                        onToggleResultsList = { showSearchResultsSheet = true }
                    )
                } else {
                    NexaChatHeader(
                        participantName = uiState.participantName.ifBlank { participantName },
                        participantNxId = participantNxId,
                        isPeerTyping = uiState.isPeerTyping,
                        peerTypingLabel = uiState.peerTypingLabel,
                        isPeerOnline = uiState.isPeerOnline,
                        peerOfflineStatusText = uiState.peerPresenceUiState.statusText.takeIf { !uiState.isPeerOnline },
                        connectionState = uiState.connectionState,
                        selectedTransport = uiState.selectedTransport,
                        selectedRouteMode = uiState.selectedRouteMode,
                        isPeerPhoneAvailable = uiState.destinationPhone.isNotBlank(),
                        isGroup = conversationId.contains("group", ignoreCase = true) || participantNxId.startsWith("GRP-") || participantNxId.contains("GROUP", ignoreCase = true),
                        avatarUrl = uiState.participantAvatarUrl,
                        deviceContactPhotoUri = uiState.deviceContactPhotoUri,
                        onBack = onBack,
                        onAvatarClick = {
                            showQuickProfilePopover = true
                        },
                        onTitleClick = {
                            if (onNavigateToProfile != null) {
                                onNavigateToProfile(participantNxId, conversationId)
                            } else {
                                viewModel.onEvent(ChatUiEvent.SetProfileDialogVisible(true))
                            }
                        },
                        onRouteClick = {
                            isBannerDismissed = false
                        },
                        onRouteModeSelected = { mode ->
                            isBannerDismissed = false
                            val missingPerms = when (mode) {
                                TransportRouteMode.SMS -> listOf(
                                    android.Manifest.permission.SEND_SMS,
                                    android.Manifest.permission.RECEIVE_SMS
                                )
                                TransportRouteMode.MESH -> buildList {
                                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                                        add(android.Manifest.permission.BLUETOOTH_SCAN)
                                        add(android.Manifest.permission.BLUETOOTH_ADVERTISE)
                                        add(android.Manifest.permission.BLUETOOTH_CONNECT)
                                    } else {
                                        add(android.Manifest.permission.ACCESS_FINE_LOCATION)
                                    }
                                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                                        add(android.Manifest.permission.NEARBY_WIFI_DEVICES)
                                    }
                                }
                                else -> emptyList()
                            }.filter { perm ->
                                ContextCompat.checkSelfPermission(context, perm) != PackageManager.PERMISSION_GRANTED
                            }
                            if (missingPerms.isNotEmpty()) {
                                transportPermissionLauncher.launch(missingPerms.toTypedArray())
                            }
                            viewModel.onEvent(ChatUiEvent.SetRouteMode(mode))
                            coroutineScope.launch {
                                snackbarHostState.showSnackbar(
                                    when (mode) {
                                        TransportRouteMode.AUTO -> "Auto Transport Routing Enabled"
                                        TransportRouteMode.INTERNET -> "Switched to Internet (Cloud / P2P)"
                                        TransportRouteMode.MESH -> "Switched to Offline Mesh (Store-Carry-Forward)"
                                        TransportRouteMode.SMS -> "Switched to Encrypted Carrier SMS"
                                    }
                                )
                            }
                        },
                        onVoiceCallClick = { initiateCall(false) },
                        onVideoCallClick = { initiateCall(true) },
                        onOverflowClick = {
                            isOverflowMenuOpen = !isOverflowMenuOpen
                            isAttachmentMenuOpen = false
                            isEmojiPanelOpen = false
                        }
                    )
                }

                // Blocked Contact Banner
                if (uiState.isContactBlocked) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.4f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_nexa_block),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "You blocked this contact. You won't receive messages from this contact while they are blocked.",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                                color = if (isDark) Color(0xFFFFB4AB) else Color(0xFFBA1A1A)
                            )
                        }
                    }
                }

                // Contextual Security & Transport Banner
                val bannerText = when (uiState.selectedRouteMode) {
                    TransportRouteMode.MESH -> "Store-Carry-Forward Mesh • 7 Hops Max • 48h TTL"
                    TransportRouteMode.INTERNET -> "Zero-Disk RAM Relay • End-to-End Encrypted"
                    TransportRouteMode.SMS -> "Encrypted Carrier SMS • End-to-End Encrypted"
                    TransportRouteMode.AUTO -> when (uiState.selectedTransport) {
                        TransportType.DATA_SMS -> "Auto Route: Encrypted SMS • Carrier Fallback"
                        TransportType.DTN_MESH -> "Auto Route: Store-Carry-Forward Mesh • 7 Hops Max"
                        TransportType.INTERNET -> "Auto Route: Zero-Disk RAM Relay • End-to-End Encrypted"
                    }
                }

                // In AUTO mode, show banner for 6 seconds on initial load or route transition, then smoothly auto-fade
                LaunchedEffect(uiState.selectedRouteMode, uiState.selectedTransport) {
                    isBannerDismissed = false
                    if (uiState.selectedRouteMode == TransportRouteMode.AUTO) {
                        kotlinx.coroutines.delay(6000)
                        isBannerDismissed = true
                    }
                }

                val showBanner = uiState.selectedRouteMode != TransportRouteMode.AUTO || !isBannerDismissed

                AnimatedVisibility(
                    visible = showBanner,
                    enter = fadeIn(tween(300)) + expandVertically(),
                    exit = fadeOut(tween(300)) + shrinkVertically(),
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                ) {
                    Surface(
                        color = if (isDark) Color(0x33171B21) else Color(0x10000000),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, if (isDark) Color(0x2234D399) else Color(0x15000000)),
                        modifier = Modifier
                            .padding(horizontal = 16.dp, vertical = 2.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = null,
                                tint = if (isDark) Color(0xFF34D399) else Color(0xFF0F9D58),
                                modifier = Modifier.size(12.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = bannerText,
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                color = if (isDark) Color(0xFFDDDDDD) else Color(0xFF444444)
                            )
                        }
                    }
                }

                // Safety number changed after an automatic E2EE key resync (peer reinstall / new device).
                AnimatedVisibility(
                    visible = uiState.safetyNumberNotice != null,
                    enter = fadeIn(tween(250)) + expandVertically(),
                    exit = fadeOut(tween(250)) + shrinkVertically(),
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                ) {
                    Surface(
                        color = if (isDark) Color(0x33FBBF24) else Color(0x1AFBBF24),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, Color(0x55FBBF24)),
                        modifier = Modifier
                            .padding(horizontal = 16.dp, vertical = 2.dp)
                            .clickable { showPeerSafetyDialog = true }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = null,
                                tint = Color(0xFFFBBF24),
                                modifier = Modifier.size(12.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = uiState.safetyNumberNotice.orEmpty(),
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                color = if (isDark) Color(0xFFFFE9B0) else Color(0xFF7A5B00)
                            )
                        }
                    }
                }

                // Interactive Top Request Action Banner (Request Sent <-> + Follow) directly below Security Pill
                val showRequestBanner = !uiState.isGroup &&
                    !uiState.isContactBlocked &&
                    uiState.contactStatus != com.nexa.app.data.local.entity.ContactStatus.MUTUAL_FRIEND &&
                    uiState.contactStatus != com.nexa.app.data.local.entity.ContactStatus.CONTACT_VERIFIED
                AnimatedVisibility(
                    visible = showRequestBanner,
                    enter = fadeIn(tween(240)) + expandVertically(),
                    exit = fadeOut(tween(240)) + shrinkVertically()
                ) {
                    val peerLabel = uiState.participantName.ifBlank { uiState.participantNxId }
                    val isPendingOutgoing = uiState.isConnectionRequestPending ||
                        uiState.contactStatus == com.nexa.app.data.local.entity.ContactStatus.REQUEST_SENT
                    Surface(
                        color = if (isDark) Color(0xEB151A22) else Color(0xF0F4F7FA),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(
                            1.dp,
                            if (isPendingOutgoing) {
                                Color(0xFFF59E0B).copy(alpha = 0.42f)
                            } else {
                                Color(0xFF34D399).copy(alpha = 0.35f)
                            }
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 4.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 9.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (isPendingOutgoing) {
                                            "Waiting for $peerLabel to accept"
                                        } else {
                                            "Not connected yet"
                                        },
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.SemiBold
                                        ),
                                        color = if (isDark) Color(0xFFE5EAF2) else Color(0xFF1F2937),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = if (isPendingOutgoing) {
                                            "⏳ Connection request sent · Tap Request Sent to cancel"
                                        } else {
                                            "Tap + Follow to send a connection request"
                                        },
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                        color = if (isDark) Color(0xFF9AA5B4) else Color(0xFF5A6577),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Surface(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(20.dp))
                                        .clickable(enabled = !uiState.isRequestActionLoading) {
                                            if (isPendingOutgoing) {
                                                viewModel.onEvent(ChatUiEvent.PromptCancelOutgoingRequest)
                                            } else {
                                                viewModel.onEvent(ChatUiEvent.RequestFollowFromBanner)
                                            }
                                        },
                                    shape = RoundedCornerShape(20.dp),
                                    color = if (isPendingOutgoing) {
                                        Color(0xFFF59E0B).copy(alpha = if (isDark) 0.18f else 0.14f)
                                    } else {
                                        Color(0xFF34D399)
                                    },
                                    border = if (isPendingOutgoing) {
                                        BorderStroke(1.dp, Color(0xFFF59E0B).copy(alpha = 0.45f))
                                    } else {
                                        null
                                    }
                                ) {
                                    Box(
                                        modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (uiState.isRequestActionLoading) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(14.dp),
                                                strokeWidth = 2.dp,
                                                color = if (isPendingOutgoing) Color(0xFFFCD34D) else Color(0xFF061611)
                                            )
                                        } else {
                                            Text(
                                                text = if (isPendingOutgoing) "⏳ Request Sent" else "+ Follow",
                                                style = MaterialTheme.typography.labelMedium.copy(
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Bold
                                                ),
                                                color = if (isPendingOutgoing) {
                                                    if (isDark) Color(0xFFFCD34D) else Color(0xFFB45309)
                                                } else {
                                                    Color(0xFF061611)
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                            if (!uiState.requestActionError.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = uiState.requestActionError!!,
                                    color = MaterialTheme.colorScheme.error,
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }
                }

                // Telegram-Style Top Pinned Messages Banner (Cycles up to 4 pins + auto-loads older history)
                val canManagePins = !uiState.isGroup || uiState.isCurrentUserAdmin
                if (uiState.pinnedMessages.isNotEmpty()) {
                    val pinnedUiModels = remember(uiState.pinnedMessages, timelineItems) {
                        uiState.pinnedMessages.map { pin ->
                            val origIdx = timelineItems.indexOfFirst {
                                it is ChatTimelineItem.TextMessageItem && it.message.packetId == pin.packetId
                            }
                            PinnedMessageUiModel(
                                messageId = pin.packetId,
                                previewText = formatPinnedMessagePreview(pin),
                                originalListIndex = origIdx
                            )
                        }
                    }
                    PinnedMessageBanner(
                        pinnedMessages = pinnedUiModels,
                        currentIndex = uiState.activePinCursorIndex,
                        onBannerClick = {
                            viewModel.onEvent(ChatUiEvent.OnPinnedBannerClicked)
                        },
                        onAllPinsClick = {
                            viewModel.onEvent(ChatUiEvent.SetAllPinsSheetVisible(true))
                        },
                        onUnpinClick = { uiModel ->
                            uiState.pinnedMessages
                                .firstOrNull { it.packetId == uiModel.messageId }
                                ?.let { viewModel.onEvent(ChatUiEvent.RequestUnpinMessage(it)) }
                        },
                        canUnpin = canManagePins,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                    )
                }

                // Scheduled Messages Indicator Banner
                if (uiState.scheduledMessages.isNotEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .padding(horizontal = 16.dp, vertical = 2.dp)
                            .clickable { viewModel.onEvent(ChatUiEvent.SetScheduledMessagesSheetVisible(true)) }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_nexa_clock_fading),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "${uiState.scheduledMessages.size} scheduled message(s) • Tap to view",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                // Nearest-Date Jump Pill ("No messages on 1 Nov · Jumped to 2 Nov")
                AnimatedVisibility(
                    visible = !uiState.dateJumpNotice.isNullOrBlank(),
                    enter = fadeIn(tween(220)) + expandVertically(),
                    exit = fadeOut(tween(220)) + shrinkVertically(),
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                ) {
                    Surface(
                        color = Color(0xEB0F172A),
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(1.dp, Color(0x6634D399)),
                        modifier = Modifier
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .clickable { viewModel.onEvent(ChatUiEvent.DismissDateJumpNotice) }
                    ) {
                        Text(
                            text = uiState.dateJumpNotice.orEmpty(),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            color = Color(0xFFE2E8F0),
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                        )
                    }
                }

                // 2. Vertically Scrollable Message Stream or Cleared Chat Empty State
                if (uiState.isContactBlocked && timelineItems.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(72.dp)
                                    .clip(CircleShape)
                                    .background(if (isDark) Color(0x33262626) else Color(0x33E5E7EB)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_nexa_block),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(32.dp)
                                )
                            }
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                text = "No Chats Available",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onSurface,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "You cleared this conversation. Your previous chat history is no longer available on this device.",
                                style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                } else {
                    val triggerTransferReply: (TransferEntity) -> Unit = { targetTransfer ->
                        val syntheticMsg = com.nexa.app.presentation.chat.components.ReplyQuoteFormatter
                            .transferToReplyingMessage(
                                transfer = targetTransfer,
                                participantNxId = participantNxId,
                                participantName = uiState.participantName.ifBlank { participantName }
                            )
                        replyingMessage = syntheticMsg
                        viewModel.onEvent(
                            ChatUiEvent.SetReplyingMessage(
                                message = syntheticMsg,
                                transfer = targetTransfer
                            )
                        )
                    }

                    LaunchedEffect(uiState.highlightedMessageId, timelineItems.size) {
                        val targetId = uiState.highlightedMessageId ?: return@LaunchedEffect
                        val idx = timelineItems.indexOfFirst { item ->
                            (item is ChatTimelineItem.TextMessageItem && item.message.packetId == targetId) ||
                                (item is ChatTimelineItem.MediaTransferItem &&
                                    (item.timelineId == targetId || "transfer_${item.transfer.transferId}" == targetId))
                        }
                        if (idx >= 0) {
                            listState.animateScrollToItem(idx)
                        }
                    }

                    val scrollToQuotedTarget: (String) -> Unit = { targetPacketId ->
                        val targetIndex = timelineItems.indexOfFirst { item ->
                            (item is ChatTimelineItem.TextMessageItem && item.message.packetId == targetPacketId) ||
                                (item is ChatTimelineItem.MediaTransferItem &&
                                    (item.timelineId == targetPacketId || "transfer_${item.transfer.transferId}" == targetPacketId))
                        }
                        if (targetIndex >= 0) {
                            coroutineScope.launch {
                                listState.animateScrollToItem(targetIndex)
                            }
                            viewModel.onEvent(ChatUiEvent.HighlightMessage(targetPacketId))
                        } else {
                            coroutineScope.launch {
                                val loaded = viewModel.loadHistoryForJump(targetPacketId)
                                if (loaded) {
                                    viewModel.onEvent(ChatUiEvent.HighlightMessage(targetPacketId))
                                } else {
                                    snackbarHostState.showSnackbar("Original message is no longer available")
                                }
                            }
                        }
                    }

                    if (uiState.isGroup) {
                        GroupEventBanner(
                            events = groupEvents,
                            myNxId = myEventNxId,
                            onRsvp = { item, rsvp ->
                                groupEventStore.setRsvp(
                                    conversationId,
                                    item.event.eventId,
                                    myEventNxId,
                                    rsvp
                                )
                                GroupEventReminderWorker.schedule(context, item.event, rsvp)
                            },
                            onCreateEvent = { showCreateEventDialog = true }
                        )
                        if (uiState.topicsEnabled) {
                            GroupTopicTabStrip(
                                topics = uiState.topics,
                                activeTopicId = uiState.activeTopicId,
                                isAdmin = uiState.isCurrentUserAdmin,
                                onSelectTopic = { topicId ->
                                    viewModel.onEvent(ChatUiEvent.SelectTopic(topicId))
                                },
                                onCreateTopicClick = { showCreateTopicDialog = true }
                            )
                        }
                        if (!uiState.memberFilterNxId.isNullOrBlank()) {
                            GroupMemberFilterBanner(
                                memberName = uiState.memberFilterName ?: uiState.memberFilterNxId!!,
                                matchCount = timelineItems.size,
                                onClear = { viewModel.onEvent(ChatUiEvent.SetMemberFilter(null, null)) }
                            )
                        }
                        if (!networkOnline || uiState.selectedTransport == TransportType.DTN_MESH) {
                            com.nexa.app.presentation.chat.components.OfflineMeshGroupBanner(
                                meshPeerCount = groupMemberNames.size.coerceAtLeast(1),
                                hasInternet = networkOnline
                            )
                        }
                        val focusDigest = remember(uiState.unreadCountAtOpen, uiState.messages, focusDigestDismissed) {
                            if (focusDigestDismissed ||
                                !com.nexa.app.core.group.nexa.GroupFocusDigestGenerator.shouldGenerate(uiState.unreadCountAtOpen, false)
                            ) {
                                null
                            } else {
                                val recentUnread = uiState.messages.takeLast(uiState.unreadCountAtOpen.coerceAtMost(60)).map { m ->
                                    val sigs = buildSet {
                                        if (m.plainTextContent.contains("@")) add(com.nexa.app.core.group.nexa.DigestSignal.MENTION)
                                        if (m.plainTextContent.startsWith("[NX_CHECKLIST]:")) add(com.nexa.app.core.group.nexa.DigestSignal.CHECKLIST)
                                        if (m.plainTextContent.contains("#")) add(com.nexa.app.core.group.nexa.DigestSignal.TAGGED_FILE)
                                    }
                                    com.nexa.app.core.group.nexa.FocusDigestMessage(
                                        messageId = m.packetId,
                                        senderNxId = m.senderNxId,
                                        preview = m.plainTextContent.take(64),
                                        signals = sigs
                                    )
                                }
                                com.nexa.app.core.group.nexa.GroupFocusDigestGenerator.generate(recentUnread)
                            }
                        }
                        if (focusDigest != null) {
                            com.nexa.app.presentation.chat.components.GroupFocusDigestBanner(
                                digest = focusDigest,
                                onDismiss = { focusDigestDismissed = true }
                            )
                        }
                    }

                    val hiddenDuplicateIds = remember(timelineItems, uiState.isGroup, expandedNoiseKeys) {
                        if (!uiState.isGroup) emptyMap<String, Int>()
                        else {
                            val collapsible = timelineItems.map { ti ->
                                when (ti) {
                                    is ChatTimelineItem.TextMessageItem -> com.nexa.app.core.group.nexa.CollapsibleGroupMessage(
                                        messageId = ti.timelineId,
                                        senderNxId = ti.message.senderNxId,
                                        text = ti.message.plainTextContent,
                                        timestampMs = ti.timestamp
                                    )
                                    is ChatTimelineItem.MediaTransferItem -> com.nexa.app.core.group.nexa.CollapsibleGroupMessage(
                                        messageId = ti.timelineId,
                                        senderNxId = ti.transfer.conversationId,
                                        fileSha256 = ti.transfer.fileHash,
                                        timestampMs = ti.timestamp
                                    )
                                }
                            }
                            val collapsed = com.nexa.app.core.group.nexa.GroupNoiseCollapser.collapse(collapsible)
                            val meta = LinkedHashMap<String, Int>()
                            for (row in collapsed) {
                                if (row is com.nexa.app.core.group.nexa.CollapsedRow.Stack) {
                                    val stackKey = row.first.messageId
                                    if (stackKey !in expandedNoiseKeys) {
                                        meta[stackKey] = row.count
                                        row.messages.drop(1).forEach { hidden -> meta[hidden.messageId] = -1 }
                                    }
                                }
                            }
                            meta
                        }
                    }

                    LazyColumn(
                        state = listState,
                        verticalArrangement = Arrangement.Bottom,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                    ) {
                        itemsIndexed(
                            items = timelineItems,
                            key = { _, item -> item.timelineId }
                        ) { index, item ->
                            val prevItem = timelineItems.getOrNull(index - 1)
                            val nextItem = timelineItems.getOrNull(index + 1)

                            val duplicateStackCount = hiddenDuplicateIds[item.timelineId]
                            if (duplicateStackCount == -1) {
                                return@itemsIndexed
                            }

                            // Date Separator between different calendar days
                            val isDifferentDay = prevItem == null || !isSameCalendarDay(prevItem.timestamp, item.timestamp)
                            if (isDifferentDay) {
                                ChatDateSeparator(timestamp = item.timestamp, currentDate = currentLocalDate)
                            }

                            // WhatsApp-style unread divider just above the first unread message.
                            if (unreadDividerIndex >= 0 && index == unreadDividerIndex) {
                                UnreadMessagesDivider(count = uiState.unreadCountAtOpen)
                            }

                            when (item) {
                                is ChatTimelineItem.TextMessageItem -> {
                                    val msg = item.message
                                    val myLocalNxId = uiState.myNxId.ifBlank { myEventNxId }
                                    val splitExpense = if (uiState.isGroup) {
                                        com.nexa.app.presentation.chat.components.NexaGroupCardCodec.decodeExpense(msg.plainTextContent)
                                    } else null
                                    val checklistHeader = if (uiState.isGroup) {
                                        com.nexa.app.presentation.chat.components.NexaGroupCardCodec.decodeChecklistHeader(msg.plainTextContent)
                                    } else null
                                    val consensusProp = if (uiState.isGroup) {
                                        com.nexa.app.presentation.chat.components.NexaGroupCardCodec.decodeConsensus(msg.plainTextContent)
                                    } else null
                                    val sosBeacon = if (uiState.isGroup) {
                                        com.nexa.app.presentation.chat.components.NexaGroupCardCodec.decodeSos(msg.plainTextContent)
                                    } else null
                                    val timeLockPair = if (uiState.isGroup) {
                                        com.nexa.app.presentation.chat.components.NexaGroupCardCodec.unwrapTimeLock(msg.plainTextContent)
                                    } else null
                                    val burnBody = if (uiState.isGroup) {
                                        com.nexa.app.presentation.chat.components.NexaGroupCardCodec.unwrapBurnAfterReading(msg.plainTextContent)
                                    } else null

                                    if (splitExpense != null) {
                                        com.nexa.app.presentation.chat.components.NexaSplitExpenseCard(
                                            expense = splitExpense,
                                            myNxId = myLocalNxId,
                                            ledger = nexaApp.groupExpenseLedger,
                                            onMarkPaid = { exp ->
                                                val paidNow = nexaApp.groupExpenseLedger.isPaidBy(exp.expenseId, myLocalNxId)
                                                val payload = org.json.JSONObject().apply {
                                                    put("expense_id", exp.expenseId)
                                                    put("nx_id", myLocalNxId)
                                                    put("paid", paidNow)
                                                }.toString()
                                                coroutineScope.launch {
                                                    (nexaApp.chatRepository as? com.nexa.app.data.repository.ChatRepositoryImpl)
                                                        ?.sendGroupControlPacket(
                                                            targetId = conversationId,
                                                            packetType = com.nexa.app.core.proto.PacketType.PACKET_GROUP_EXPENSE_SETTLE,
                                                            payloadJson = payload
                                                        )
                                                }
                                            }
                                        )
                                    } else if (checklistHeader != null) {
                                        com.nexa.app.presentation.chat.components.NexaChecklistCard(
                                            checklistId = checklistHeader.first,
                                            title = checklistHeader.second,
                                            initialTask = checklistHeader.third,
                                            myNxId = myLocalNxId,
                                            store = nexaApp.groupChecklistStore,
                                            onTaskMutated = { board ->
                                                val lastTask = board.tasks.lastOrNull() ?: return@NexaChecklistCard
                                                val payload = org.json.JSONObject().apply {
                                                    put("checklist_id", board.checklistId)
                                                    put("title", board.title)
                                                    put("task_id", lastTask.taskId)
                                                    put("text", lastTask.text)
                                                    put("done", lastTask.done)
                                                    put("actor_nx_id", myLocalNxId)
                                                }.toString()
                                                coroutineScope.launch {
                                                    (nexaApp.chatRepository as? com.nexa.app.data.repository.ChatRepositoryImpl)
                                                        ?.sendGroupControlPacket(
                                                            targetId = conversationId,
                                                            packetType = com.nexa.app.core.proto.PacketType.PACKET_GROUP_TASK_TOGGLE,
                                                            payloadJson = payload
                                                        )
                                                }
                                            }
                                        )
                                    } else if (consensusProp != null) {
                                        val sigList = remember(consensusProp.proposalId, consensusSignRefresh) {
                                            nexaApp.groupConsensusSignatures[consensusProp.proposalId]?.toList().orEmpty()
                                        }
                                        com.nexa.app.presentation.chat.components.NexaConsensusSignOffCard(
                                            proposal = consensusProp,
                                            signatures = sigList,
                                            onSignClick = { prop ->
                                                coroutineScope.launch {
                                                    val signed = runCatching {
                                                        val idKeys = nexaApp.keystoreManager.getOrCreateIdentityKeyPair(nexaApp.secureStorage)
                                                        val rawSeed = nexaApp.keystoreManager.decryptWithMasterKey(idKeys.iv, idKeys.encryptedPrivateKey)
                                                        try {
                                                            com.nexa.app.core.group.nexa.GroupConsensusSignOff.sign(prop, myLocalNxId, rawSeed)
                                                        } finally {
                                                            java.util.Arrays.fill(rawSeed, 0.toByte())
                                                        }
                                                    }.getOrNull() ?: return@launch
                                                    val list = nexaApp.groupConsensusSignatures.getOrPut(prop.proposalId) {
                                                        java.util.Collections.synchronizedList(mutableListOf())
                                                    }
                                                    if (list.none { it.nxId == signed.nxId }) list.add(signed)
                                                    consensusSignRefresh++
                                                    val payload = org.json.JSONObject().apply {
                                                        put("proposal_id", prop.proposalId)
                                                        put("signer_nx_id", signed.nxId)
                                                        put("pub_hex", signed.publicKey.joinToString("") { "%02x".format(it) })
                                                        put("sig_hex", signed.signature.joinToString("") { "%02x".format(it) })
                                                    }.toString()
                                                    (nexaApp.chatRepository as? com.nexa.app.data.repository.ChatRepositoryImpl)
                                                        ?.sendGroupControlPacket(
                                                            targetId = conversationId,
                                                            packetType = com.nexa.app.core.proto.PacketType.PACKET_GROUP_CONSENSUS_SIGN,
                                                            payloadJson = payload
                                                        )
                                                }
                                            }
                                        )
                                    } else if (sosBeacon != null) {
                                        com.nexa.app.presentation.chat.components.NexaSosBeaconCard(beacon = sosBeacon)
                                    } else if (timeLockPair != null) {
                                        com.nexa.app.presentation.chat.components.NexaTimeLockedCard(
                                            unlockAtEpochMs = timeLockPair.first,
                                            revealedBody = timeLockPair.second
                                        )
                                    } else if (burnBody != null) {
                                        com.nexa.app.presentation.chat.components.NexaBurnAfterReadingCard(
                                            messageId = msg.packetId,
                                            body = burnBody,
                                            tracker = nexaApp.groupBurnTracker,
                                            onBurned = {
                                                viewModel.onEvent(ChatUiEvent.DeleteMessage(msg))
                                            }
                                        )
                                    } else {
                                    val isFirstInGroup = prevItem == null ||
                                            isDifferentDay ||
                                            (prevItem is ChatTimelineItem.TextMessageItem && prevItem.message.isOutgoing != msg.isOutgoing) ||
                                            (prevItem is ChatTimelineItem.MediaTransferItem && prevItem.transfer.isIncoming == msg.isOutgoing) ||
                                            Math.abs(msg.timestamp - prevItem.timestamp) > 120_000

                                    val isLastInGroup = nextItem == null ||
                                            !isSameCalendarDay(nextItem.timestamp, msg.timestamp) ||
                                            (nextItem is ChatTimelineItem.TextMessageItem && nextItem.message.isOutgoing != msg.isOutgoing) ||
                                            (nextItem is ChatTimelineItem.MediaTransferItem && nextItem.transfer.isIncoming == msg.isOutgoing) ||
                                            Math.abs(nextItem.timestamp - msg.timestamp) > 120_000

                                    val reactions = messageReactions[msg.packetId].orEmpty()

                                    val originalQuoted = remember(msg.replyToMessageId, uiState.messages) {
                                        if (msg.replyToMessageId != null) {
                                            uiState.messages.find { it.packetId == msg.replyToMessageId }
                                        } else null
                                    }

                                    val originalQuotedTransfer = remember(msg.replyToMessageId, timelineItems) {
                                        val replyId = msg.replyToMessageId
                                        if (!replyId.isNullOrBlank() && replyId.startsWith("transfer_")) {
                                            timelineItems.filterIsInstance<ChatTimelineItem.MediaTransferItem>()
                                                .firstOrNull { it.timelineId == replyId || "transfer_${it.transfer.transferId}" == replyId }
                                                ?.transfer
                                        } else null
                                    }

                                    val isCallLog = msg.plainTextContent.startsWith("📞") || msg.plainTextContent.startsWith("📹")
                                    if (isCallLog) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 6.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(14.dp))
                                                    .background(if (isDark) Color(0xAA1E2228) else Color(0xEEF1F5F9))
                                                    .border(1.dp, if (isDark) Color(0x22FFFFFF) else Color(0x11000000), RoundedCornerShape(14.dp))
                                                    .padding(horizontal = 14.dp, vertical = 6.dp)
                                            ) {
                                                Text(
                                                    text = msg.plainTextContent,
                                                    style = MaterialTheme.typography.labelSmall.copy(
                                                        fontWeight = FontWeight.Medium,
                                                        fontSize = 12.sp,
                                                        color = if (isDark) Color(0xFFE2E8F0) else Color(0xFF1E293B)
                                                    )
                                                )
                                            }
                                        }
                                    } else {
                                        SwipeToReplyContainer(
                                            isOutgoing = msg.isOutgoing,
                                            onReply = {
                                                if (msg.mediaStage != GroupHistoryPrivacyManager.MEDIA_STAGE_PRE_JOIN) {
                                                    replyingMessage = msg
                                                    viewModel.onEvent(ChatUiEvent.SetReplyingMessage(msg))
                                                }
                                            }
                                        ) {
                                            if ((msg.messageType == MessageType.VOICE || msg.messageType == MessageType.AUDIO) &&
                                                msg.mediaStage != GroupHistoryPrivacyManager.MEDIA_STAGE_PRE_JOIN
                                            ) {
                                                NexaVoiceNoteBubble(
                                                    message = msg,
                                                    isFirstInGroup = isFirstInGroup,
                                                    isLastInGroup = isLastInGroup,
                                                    reactions = reactions,
                                                    isHighlighted = uiState.highlightedMessageId == msg.packetId ||
                                                            selectedMessageForMenu?.packetId == msg.packetId,
                                                    originalQuotedMessage = originalQuoted,
                                                    originalQuotedTransfer = originalQuotedTransfer,
                                                    peerName = uiState.participantName,
                                                    peerAvatarUrl = uiState.participantAvatarUrl,
                                                    participantNxId = uiState.participantNxId,
                                                    isGroup = uiState.isGroup,
                                                    isGhostChat = false,
                                                    onQuotedMessageClick = scrollToQuotedTarget,
                                                    onFailedClick = { failedMsg ->
                                                        viewModel.onEvent(ChatUiEvent.OnFailedMessageClicked(failedMsg))
                                                    },
                                                    onLongClick = {
                                                        selectedMessageForMenu = msg
                                                        isAttachmentMenuOpen = false
                                                        isEmojiPanelOpen = false
                                                    },
                                                    onReactionClick = { reaction ->
                                                        val currentList = messageReactions.getOrPut(msg.packetId) { mutableListOf() }
                                                        if (currentList.contains(reaction)) {
                                                            currentList.remove(reaction)
                                                        } else {
                                                            currentList.add(reaction)
                                                        }
                                                    }
                                                )
                                            } else {
                                                val wireMeta = GroupPowerWireCodec.unwrapMessage(msg.plainTextContent)
                                                val isAnonSender = uiState.isGroup && (wireMeta.isAnonymousAdmin || msg.senderNxId in uiState.anonymousAdminNxIds)
                                                val baseSender = groupMemberNames[msg.senderNxId] ?: msg.senderNxId
                                                val effectiveSenderLabel = if (uiState.isGroup && !msg.isOutgoing) {
                                                    if (isAnonSender) uiState.participantName.ifBlank { "Group Admin" }
                                                    else com.nexa.app.core.group.nexa.GroupPersonaPolicy.resolve(
                                                        groupId = conversationId,
                                                        nxId = msg.senderNxId,
                                                        overrides = nexaApp.groupPersonaOverrides,
                                                        globalName = baseSender
                                                    )
                                                } else null
                                                val effectiveBadge = if (uiState.isGroup && !msg.isOutgoing && !isAnonSender) {
                                                    wireMeta.customAdminTitle ?: uiState.customAdminTitlesByNxId[msg.senderNxId]
                                                } else null
                                                val decodedPoll = GroupPowerWireCodec.decodePoll(msg.plainTextContent, conversationId)?.let { p ->
                                                    uiState.pollsById[p.pollId] ?: p
                                                }
                                                NexaMessageBubble(
                                                    message = msg,
                                                    isFirstInGroup = isFirstInGroup,
                                                    isLastInGroup = isLastInGroup,
                                                    reactions = reactions,
                                                    senderLabel = effectiveSenderLabel,
                                                    senderBadgeTitle = effectiveBadge,
                                                    onSenderHeaderClick = if (uiState.isGroup && !msg.isOutgoing && !isAnonSender) {
                                                        {
                                                            viewModel.onEvent(
                                                                ChatUiEvent.SetMemberFilter(
                                                                    memberNxId = msg.senderNxId,
                                                                    displayName = effectiveSenderLabel
                                                                )
                                                            )
                                                        }
                                                    } else null,
                                                    groupPoll = decodedPoll,
                                                    myNxId = uiState.myNxId.ifBlank { myEventNxId },
                                                    onVotePoll = { pollId, optionIdx ->
                                                        viewModel.onEvent(ChatUiEvent.VoteGroupPoll(pollId, optionIdx))
                                                    },
                                                    isHighlighted = uiState.highlightedMessageId == msg.packetId ||
                                                            selectedMessageForMenu?.packetId == msg.packetId,
                                                    originalQuotedMessage = originalQuoted,
                                                    originalQuotedTransfer = originalQuotedTransfer,
                                                    textScale = chatsSettings.fontSize.scale,
                                                    highContrast = accessibilitySettings.highContrastMessages,
                                                    onQuotedMessageClick = scrollToQuotedTarget,
                                                    onFailedClick = { failedMsg ->
                                                        viewModel.onEvent(ChatUiEvent.OnFailedMessageClicked(failedMsg))
                                                    },
                                                    onLongClick = {
                                                        selectedMessageForMenu = msg
                                                        isAttachmentMenuOpen = false
                                                        isEmojiPanelOpen = false
                                                    },
                                                    onReactionClick = { reaction ->
                                                        val currentList = messageReactions.getOrPut(msg.packetId) { mutableListOf() }
                                                        if (currentList.contains(reaction)) {
                                                            currentList.remove(reaction)
                                                        } else {
                                                            currentList.add(reaction)
                                                        }
                                                    }
                                                )
                                            }
                                        }
                                    }
                                    }
                                    if (duplicateStackCount != null && duplicateStackCount >= com.nexa.app.core.group.nexa.GroupNoiseCollapser.MIN_STACK_SIZE) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 2.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Surface(
                                                shape = RoundedCornerShape(12.dp),
                                                color = Color(0xFF1F2937),
                                                modifier = Modifier.clickable {
                                                    expandedNoiseKeys = expandedNoiseKeys + item.timelineId
                                                }
                                            ) {
                                                Text(
                                                    text = com.nexa.app.core.group.nexa.GroupNoiseCollapser.stackLabel(duplicateStackCount),
                                                    color = Color(0xFF93C5FD),
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                                is ChatTimelineItem.MediaTransferItem -> {
                                    val transfer = item.transfer
                                    val transferKey = "transfer_${transfer.transferId}"
                                    val trReactions = messageReactions[transferKey].orEmpty()
                                    val epochDay = System.currentTimeMillis() / (24L * 3600_000L)
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        if (uiState.isGroup) {
                                            val verifiedSafe = !transfer.scanResult.contains("MALICIOUS", ignoreCase = true) &&
                                                !transfer.scanResult.contains("THREAT", ignoreCase = true)
                                            Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)) {
                                                com.nexa.app.presentation.chat.components.NexaTrustVerifiedMediaBadge(
                                                    isVerifiedSafe = verifiedSafe
                                                )
                                            }
                                        }
                                        SwipeToReplyContainer(
                                            isOutgoing = !transfer.isIncoming,
                                            onReply = {
                                                triggerTransferReply(transfer)
                                            }
                                        ) {
                                            MediaTransferBubble(
                                                transfer = transfer,
                                                speedMBps = transferUiState?.transferSpeeds?.get(transfer.transferId),
                                                mediaTransferState = transferUiState?.transferProgressStates?.get(transfer.transferId),
                                                recipientName = uiState.participantName.ifBlank { participantName },
                                                hiddenPreview = !mediaVisible,
                                                isHighlighted = uiState.highlightedMessageId == transferKey ||
                                                        selectedTransferForMenu?.transferId == transfer.transferId,
                                                reactions = trReactions,
                                                onReactionClick = { emoji ->
                                                    val list = messageReactions.getOrPut(transferKey) { mutableListOf() }
                                                    if (list.contains(emoji)) {
                                                        list.remove(emoji)
                                                    } else {
                                                        list.add(emoji)
                                                    }
                                                },
                                                onAccept = {
                                                    if (uiState.isGroup) {
                                                        val decision = nexaApp.groupDataCap.canDownload(
                                                            groupId = conversationId,
                                                            bytes = transfer.fileSizeBytes,
                                                            epochDay = epochDay
                                                        )
                                                        if (!decision.allowed) {
                                                            coroutineScope.launch {
                                                                val res = snackbarHostState.showSnackbar(
                                                                    message = com.nexa.app.core.group.nexa.GroupDataCapStore.CAP_REACHED_MESSAGE,
                                                                    actionLabel = "Download Anyway"
                                                                )
                                                                if (res == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                                                                    nexaApp.groupDataCap.recordUsage(conversationId, transfer.fileSizeBytes, epochDay)
                                                                    transferViewModel?.onEvent(TransferUiEvent.AcceptOffer(transfer.transferId))
                                                                }
                                                            }
                                                            return@MediaTransferBubble
                                                        }
                                                        nexaApp.groupDataCap.recordUsage(conversationId, transfer.fileSizeBytes, epochDay)
                                                    }
                                                    transferViewModel?.onEvent(TransferUiEvent.AcceptOffer(transfer.transferId))
                                                },
                                                onDecline = { transferViewModel?.onEvent(TransferUiEvent.DeclineOffer(transfer.transferId)) },
                                                onOpenOrSave = {
                                                    if (transfer.isIncoming && transfer.status == "SCAN_PASSED" && transfer.securityState == "WAITING_FOR_USER_ACCEPTANCE") {
                                                        transferViewModel?.onEvent(
                                                            TransferUiEvent.ReleaseTransfer(
                                                                transfer.transferId,
                                                                com.nexa.app.core.security.ReleaseAuthorization.CLEAN_NORMAL
                                                            )
                                                        )
                                                    } else {
                                                        openVerifiedFile(transfer)
                                                    }
                                                },
                                                onPause = { transferViewModel?.onEvent(TransferUiEvent.PauseTransfer(transfer.transferId)) },
                                                onResume = { transferViewModel?.onEvent(TransferUiEvent.ResumeTransfer(transfer.transferId)) },
                                                onCancel = { transferViewModel?.onEvent(TransferUiEvent.CancelTransfer(transfer.transferId)) },
                                                onDelete = { transferViewModel?.onEvent(TransferUiEvent.ShredQuarantine(transfer.transferId)) },
                                                onRetry = { transferViewModel?.onEvent(TransferUiEvent.RetryTransfer(transfer.transferId)) },
                                                onLongClick = {
                                                    selectedTransferForMenu = transfer
                                                    isAttachmentMenuOpen = false
                                                    isEmojiPanelOpen = false
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (uiState.isPeerTyping && !uiState.isGroup) {
                            item(key = "typing_indicator_bubble") {
                                NexaAnimatedTypingBubble(
                                    isRecordingVoice = uiState.isPeerRecordingVoice,
                                    label = uiState.peerTypingLabel
                                )
                            }
                        }
                    }
                }

                // Video Hardware Compression Progress Overlay
                VideoTranscodeProgressOverlay(
                    isVisible = uiState.transcodeState.isTranscoding,
                    progressPercent = uiState.transcodeState.progressPercent,
                    onCancel = { viewModel.onEvent(ChatUiEvent.CancelVideoTranscode) }
                )

                // 3. Bottom Composer & Optional Panels
                val activeReplyingMessage = uiState.replyingToMessage ?: replyingMessage
                val replySenderDisplayName = remember(
                    activeReplyingMessage,
                    uiState.participantName,
                    uiState.restoredReplyTitle
                ) {
                    when {
                        activeReplyingMessage == null -> null
                        !uiState.restoredReplyTitle.isNullOrBlank() -> uiState.restoredReplyTitle
                        activeReplyingMessage.isOutgoing -> "You"
                        else -> uiState.participantName.ifBlank { activeReplyingMessage.senderNxId }
                    }
                }

                if (uiState.isContactBlocked) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        color = if (isDark) Color(0x33262626) else Color(0xFFF3F4F6),
                        shape = RoundedCornerShape(20.dp),
                        border = BorderStroke(1.dp, if (isDark) Color(0x22FFFFFF) else Color(0x15000000))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_nexa_block),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = "You blocked this contact.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Button(
                                onClick = { viewModel.onEvent(ChatUiEvent.SetUnblockDialogVisible(true)) },
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = Color.Black
                                ),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    text = "Unblock",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                } else if (uiState.isSendLockedForNonAdmin) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0xFF171B21))
                            .border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(16.dp))
                            .padding(vertical = 14.dp, horizontal = 16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = null,
                                tint = Color(0xFF94A3B8),
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Only admins can send messages to this group",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    color = Color(0xFF94A3B8),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            )
                        }
                    }
                } else {
                    if (slowModeRemainingSeconds > 0L && !uiState.isCurrentUserAdmin) {
                        Text(
                            text = "Slow mode · ${slowModeRemainingSeconds}s",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFFF59E0B),
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
                        )
                    }

                    // @mention autocomplete: members only, matched on display name or NX-ID.
                    val mentionQuery = if (uiState.isGroup) {
                        com.nexa.app.core.group.MentionAutocomplete.currentQuery(uiState.inputText)
                    } else null
                    if (mentionQuery != null) {
                        val candidates = groupMemberNames.entries
                            .filter { (nxId, name) ->
                                name.contains(mentionQuery.text, ignoreCase = true) ||
                                    nxId.contains(mentionQuery.text, ignoreCase = true)
                            }
                            .take(5)
                            .map { it.value to it.key }
                        if (candidates.isNotEmpty()) {
                            com.nexa.app.presentation.chat.components.MentionSuggestionBar(
                                candidates = candidates,
                                onPick = { displayName ->
                                    viewModel.onEvent(
                                        ChatUiEvent.OnInputTextChanged(
                                            com.nexa.app.core.group.MentionAutocomplete.apply(
                                                uiState.inputText,
                                                mentionQuery,
                                                displayName
                                            )
                                        )
                                    )
                                }
                            )
                        }
                    }
                    val matchingSlashCommands = remember(uiState.inputText, uiState.isGroup) {
                        GroupSlashCommand.matching(uiState.inputText, uiState.isGroup)
                    }
                    if (matchingSlashCommands.isNotEmpty()) {
                        GroupSlashCommandMenu(
                            commands = matchingSlashCommands,
                            onSelectCommand = { cmd ->
                                viewModel.onEvent(ChatUiEvent.OnInputTextChanged(""))
                                when (cmd) {
                                    GroupSlashCommand.RULES -> showGroupRulesDialog = true
                                    GroupSlashCommand.POLL -> showCreatePollDialog = true
                                    GroupSlashCommand.EVENT -> showCreateEventDialog = true
                                    GroupSlashCommand.PINNED -> {
                                        val firstPin = uiState.pinnedMessages.firstOrNull()
                                        if (firstPin != null) {
                                            viewModel.onEvent(ChatUiEvent.JumpToPinnedMessage(firstPin.packetId))
                                        } else {
                                            coroutineScope.launch { snackbarHostState.showSnackbar("No pinned messages in this group") }
                                        }
                                    }
                                    GroupSlashCommand.NOTES -> {
                                        viewModel.onEvent(ChatUiEvent.SelectTopic(GroupTopic.RESOURCES_TOPIC_ID))
                                        if (!uiState.topicsEnabled) {
                                            nexaApp.groupPowerStore.setTopicsEnabled(conversationId, true)
                                        }
                                    }
                                    GroupSlashCommand.MUTE -> {
                                        coroutineScope.launch {
                                            snackbarHostState.showSnackbar("Group notifications muted for 8 hours")
                                        }
                                    }
                                }
                            }
                        )
                    }
                    NexaMessageComposer(
                        text = uiState.inputText,
                        onTextChanged = { viewModel.onEvent(ChatUiEvent.OnInputTextChanged(it)) },
                        onSendClicked = {
                            if (uiState.isGroup && !uiState.isCurrentUserAdmin && slowModeRemainingSeconds > 0L) {
                                coroutineScope.launch {
                                    snackbarHostState.showSnackbar(
                                        "Slow mode is on — wait ${slowModeRemainingSeconds}s before posting again"
                                    )
                                }
                            } else {
                                val editing = editingMessage
                                if (editing != null) {
                                    val trimmed = uiState.inputText.trim()
                                    if (trimmed.isNotBlank() && trimmed != editing.plainTextContent.trim()) {
                                        viewModel.onEvent(ChatUiEvent.EditMessage(editing.packetId, trimmed))
                                    }
                                    editingMessage = null
                                    viewModel.onEvent(ChatUiEvent.OnInputTextChanged(""))
                                } else if (uiState.isGroup && (timeLockDelayMinutes != null || burnAfterReadingArmed) && uiState.inputText.isNotBlank()) {
                                    val rawBody = uiState.inputText.trim()
                                    val wrapped = when {
                                        timeLockDelayMinutes != null -> com.nexa.app.presentation.chat.components.NexaGroupCardCodec.wrapTimeLock(
                                            unlockAtMs = System.currentTimeMillis() + (timeLockDelayMinutes!! * 60_000L),
                                            body = rawBody
                                        )
                                        else -> com.nexa.app.presentation.chat.components.NexaGroupCardCodec.wrapBurnAfterReading(rawBody)
                                    }
                                    timeLockDelayMinutes = null
                                    burnAfterReadingArmed = false
                                    replyingMessage = null
                                    viewModel.onEvent(ChatUiEvent.OnInputTextChanged(""))
                                    coroutineScope.launch {
                                        nexaApp.chatRepository.sendMessageWithPolicy(
                                            recipientNxId = conversationId,
                                            text = wrapped,
                                            transport = uiState.selectedTransport,
                                            destinationPhone = null,
                                            replyToMessageId = null,
                                            replyQuoteSender = null,
                                            replyQuoteSnippet = null
                                        )
                                    }
                                } else {
                                    viewModel.onEvent(ChatUiEvent.SendMessage)
                                    replyingMessage = null
                                }
                            }
                        },
                        onEmojiToggle = {
                            isEmojiPanelOpen = !isEmojiPanelOpen
                            if (isEmojiPanelOpen) {
                                keyboardController?.hide()
                                isAttachmentMenuOpen = false
                                selectedMessageForMenu = null
                            }
                        },
                        isEmojiPanelOpen = isEmojiPanelOpen,
                        onAttachmentToggle = {
                            isAttachmentMenuOpen = !isAttachmentMenuOpen
                            if (isAttachmentMenuOpen) {
                                keyboardController?.hide()
                                isEmojiPanelOpen = false
                                selectedMessageForMenu = null
                            }
                        },
                        isAttachmentMenuOpen = isAttachmentMenuOpen,
                        onCameraClicked = {
                            launchCameraCapture()
                        },
                        selectedTransport = uiState.selectedTransport,
                        replyingMessage = activeReplyingMessage,
                        activeReplyQuote = uiState.activeReplyQuote,
                        replySenderName = replySenderDisplayName,
                        onCancelReply = {
                            replyingMessage = null
                            viewModel.onEvent(ChatUiEvent.CancelReply)
                        },
                        editingMessage = editingMessage,
                        onCancelEdit = {
                            editingMessage = null
                            viewModel.onEvent(ChatUiEvent.OnInputTextChanged(""))
                        },
                        isRecordingVoice = isVoiceRecording,
                        onStartVoiceRecording = { startVoiceRecording() },
                        onCancelVoiceRecording = {
                            isVoiceRecording = false
                            voiceRecorderEngine.cancelRecording()
                        },
                        onSendVoiceRecording = {
                            isVoiceRecording = false
                            val result = voiceRecorderEngine.stopRecording()
                            if (result != null) {
                                viewModel.onEvent(
                                    ChatUiEvent.SendVoiceNote(
                                        filePath = result.audioFile.absolutePath,
                                        durationMs = result.durationMs,
                                        waveform = result.waveform
                                    )
                                )
                            }
                        },
                        voiceRecorderEngine = voiceRecorderEngine,
                        onSendVoiceNote = { file, durationMs, waveform ->
                            isVoiceRecording = false
                            viewModel.onEvent(
                                ChatUiEvent.SendVoiceNote(
                                    filePath = file.absolutePath,
                                    durationMs = durationMs,
                                    waveform = waveform
                                )
                            )
                        },
                        onScheduleClicked = {
                            viewModel.onEvent(ChatUiEvent.SetScheduleDialogVisible(true))
                        },
                        textScale = chatsSettings.fontSize.scale,
                        enterToSend = chatsSettings.enterToSend,
                        incognitoKeyboardEnabled = nexaApp.chatPrivacyPrefs.incognitoKeyboardEnabled
                    )
                }

                // Expandable Emoji Panel
                AnimatedVisibility(
                    visible = isEmojiPanelOpen,
                    enter = expandVertically(),
                    exit = shrinkVertically()
                ) {
                    NexaEmojiPicker(
                        onEmojiSelected = { emoji ->
                            viewModel.onEvent(ChatUiEvent.OnInputTextChanged(uiState.inputText + emoji))
                        },
                        onGifSelected = { gifTag ->
                            isEmojiPanelOpen = false
                            viewModel.onEvent(ChatUiEvent.SendGifMeme(gifTag, com.nexa.app.domain.model.MessageType.GIF))
                        },
                        onPickCustomGif = {
                            isEmojiPanelOpen = false
                            gifPickerLauncher.launch("image/gif")
                        }
                    )
                }

                // Expandable 3x3 Attachment Menu + NEXA Group Differentiator Strip
                AnimatedVisibility(
                    visible = isAttachmentMenuOpen,
                    enter = expandVertically(),
                    exit = shrinkVertically()
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        if (uiState.isGroup) {
                            com.nexa.app.presentation.chat.components.NexaGroupDifferentiatorActionStrip(
                                burnArmed = burnAfterReadingArmed,
                                timeLockMinutes = timeLockDelayMinutes,
                                onSplitExpense = {
                                    isAttachmentMenuOpen = false
                                    showSplitExpenseDialog = true
                                },
                                onChecklist = {
                                    isAttachmentMenuOpen = false
                                    showChecklistDialog = true
                                },
                                onSignOff = {
                                    isAttachmentMenuOpen = false
                                    showConsensusDialog = true
                                },
                                onSosBeacon = {
                                    isAttachmentMenuOpen = false
                                    val bm = context.getSystemService(android.content.Context.BATTERY_SERVICE) as? android.os.BatteryManager
                                    val pct = bm?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)?.coerceIn(0, 100) ?: 100
                                    val myLocalNxId = uiState.myNxId.ifBlank { myEventNxId }
                                    val beacon = com.nexa.app.core.group.nexa.GroupSosBeacon(
                                        groupId = conversationId,
                                        senderNxId = myLocalNxId,
                                        latitude = 28.6139,
                                        longitude = 77.2090,
                                        batteryPercent = pct,
                                        createdAtEpochMs = System.currentTimeMillis(),
                                        note = if (com.nexa.app.core.group.nexa.GroupSosBeaconCodec.isLowBattery(pct)) "Low battery (<5%) SOS" else "Group SOS Beacon"
                                    )
                                    val payload = com.nexa.app.presentation.chat.components.NexaGroupCardCodec.encodeSos(beacon)
                                    val chosenTransport = if (networkOnline) TransportType.INTERNET else TransportType.DTN_MESH
                                    coroutineScope.launch {
                                        nexaApp.chatRepository.sendMessageWithPolicy(
                                            recipientNxId = conversationId,
                                            text = payload,
                                            transport = chosenTransport,
                                            destinationPhone = null,
                                            replyToMessageId = null,
                                            replyQuoteSender = null,
                                            replyQuoteSnippet = null
                                        )
                                        snackbarHostState.showSnackbar("SOS Beacon sent (${chosenTransport.name} · $pct% battery)")
                                    }
                                },
                                onTimeLockClick = {
                                    isAttachmentMenuOpen = false
                                    showTimeLockDialog = true
                                },
                                onBurnToggle = {
                                    burnAfterReadingArmed = !burnAfterReadingArmed
                                    if (burnAfterReadingArmed) timeLockDelayMinutes = null
                                }
                            )
                        }
                        NexaAttachmentMenu(
                        onAttachmentSelected = { type ->
                            isAttachmentMenuOpen = false
                            when (type) {
                                AttachmentType.CAMERA -> launchCameraCapture()
                                AttachmentType.GALLERY -> imagePickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                AttachmentType.AUDIO, AttachmentType.MUSIC -> audioPickerLauncher.launch(arrayOf("audio/*"))
                                AttachmentType.DOCUMENT -> filePickerLauncher.launch(arrayOf("*/*"))
                                AttachmentType.VIDEO -> videoPickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                                AttachmentType.CONTACT -> {
                                    coroutineScope.launch {
                                        snackbarHostState.showSnackbar("Share Contact selected")
                                    }
                                }
                                AttachmentType.LINK -> {
                                    coroutineScope.launch {
                                        snackbarHostState.showSnackbar("Share Secure Link selected")
                                    }
                                }
                                AttachmentType.LOCATION -> {
                                    coroutineScope.launch {
                                        snackbarHostState.showSnackbar("Share Encrypted GPS Location selected")
                                    }
                                }
                            }
                        },
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                    )
                    }
                }
            }

            // In-Chat Floating Bubble for Ghost Screenshot (Case B)
            val pendingBubbles by GhostSessionManager.getInstance().pendingScreenshotBubbles.collectAsState()
            val activeScreenshotBubble = remember(pendingBubbles, conversationId, participantNxId) {
                GhostSessionManager.getInstance().getScreenshotBubble(conversationId, participantNxId)
            }
            if (activeScreenshotBubble != null && !activeScreenshotBubble.isDismissed) {
                GhostScreenshotFloatingBubble(
                    bubble = activeScreenshotBubble,
                    onDismiss = {
                        GhostSessionManager.getInstance().dismissScreenshotBubble(conversationId, participantNxId)
                    },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 76.dp, end = 16.dp)
                )
            }

            // Floating ↓ to jump back to the unread divider.
            if (showJumpToUnread) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 16.dp, bottom = 96.dp)
                        .size(38.dp)
                        .background(Color(0xFF34D399).copy(alpha = 0.22f), CircleShape)
                        .clickable {
                            coroutineScope.launch {
                                listState.animateScrollToItem(unreadDividerIndex)
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "↓",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF34D399)
                    )
                }
            }

            // Floating 3-Dot Overflow Menu
            if (isOverflowMenuOpen) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { isOverflowMenuOpen = false }
                ) {
                    NexaChatOverflowMenu(
                        isGhostModeActive = isGhostModeActive,
                        isContactBlocked = uiState.isContactBlocked,
                        isGroup = uiState.isGroup,
                        disappearingLabel = disappearingLabel(disappearingSeconds),
                        onActionSelected = { action ->
                            isOverflowMenuOpen = false
                            when (action) {
                                ChatOverflowAction.ENTER_GHOST_CHAT -> {
                                    isGhostModeActive = true
                                }
                                ChatOverflowAction.LEAVE_GHOST_CHAT -> {
                                    isGhostModeActive = false
                                }
                                ChatOverflowAction.VIEW_PROFILE -> {
                                    if (onNavigateToProfile != null) {
                                        onNavigateToProfile(participantNxId, conversationId)
                                    } else {
                                        viewModel.onEvent(ChatUiEvent.SetProfileDialogVisible(true))
                                    }
                                }
                                ChatOverflowAction.SEARCH_CHAT -> {
                                    viewModel.onEvent(ChatUiEvent.SetSearchActive(true))
                                }
                                ChatOverflowAction.BACKUP_POLICY -> {
                                    showBackupPolicyDialog = true
                                }
                                ChatOverflowAction.DELETE_CHAT -> {
                                    showDeleteChatDialog = true
                                }
                                ChatOverflowAction.CLEAR_CHAT -> {
                                    showClearChatDialog = true
                                }
                                ChatOverflowAction.SHARED_FILES -> {
                                    if (onNavigateToMediaExplorer != null) {
                                        onNavigateToMediaExplorer(conversationId, uiState.participantName.ifBlank { participantName })
                                    } else {
                                        filePickerLauncher.launch(arrayOf("*/*"))
                                    }
                                }
                                ChatOverflowAction.PINNED_MESSAGES -> {
                                    if (onNavigateToPinnedMessages != null) {
                                        onNavigateToPinnedMessages(conversationId)
                                    } else if (uiState.pinnedMessages.isNotEmpty()) {
                                        viewModel.onEvent(ChatUiEvent.OnPinnedBannerClicked)
                                    } else {
                                        coroutineScope.launch {
                                            snackbarHostState.showSnackbar("No pinned messages in this chat")
                                        }
                                    }
                                }
                                ChatOverflowAction.MUTE_NOTIFICATIONS -> {
                                    val nextMuted = !(currentConversation?.isMuted == true)
                                    coroutineScope.launch {
                                        nexaApp.chatRepository.muteConversation(conversationId, nextMuted)
                                        snackbarHostState.showSnackbar(if (nextMuted) "Notifications muted" else "Notifications unmuted")
                                    }
                                }
                                ChatOverflowAction.ARCHIVE_CHAT -> {
                                    coroutineScope.launch {
                                        nexaApp.chatRepository.archiveConversation(conversationId, true)
                                        snackbarHostState.showSnackbar("Chat archived")
                                        onBack()
                                    }
                                }
                                ChatOverflowAction.GROUP_INFO -> {
                                    onNavigateToProfile?.invoke(participantNxId, conversationId)
                                }
                                ChatOverflowAction.EXIT_GROUP -> {
                                    showExitGroupDialog = true
                                }
                                ChatOverflowAction.DISAPPEARING_MESSAGES -> {
                                    showDisappearingDialog = true
                                }
                                ChatOverflowAction.BLOCK_CONTACT -> {
                                    viewModel.onEvent(ChatUiEvent.SetBlockDialogVisible(true))
                                }
                                ChatOverflowAction.UNBLOCK_CONTACT -> {
                                    viewModel.onEvent(ChatUiEvent.SetUnblockDialogVisible(true))
                                }
                                else -> Unit
                            }
                        },
                        onDismiss = { isOverflowMenuOpen = false },
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 70.dp, end = 16.dp)
                    )
                }
            }



            // Group exit confirmation: membership is removed on the backend and Sender Keys rotate there.
            if (showExitGroupDialog) {
                AlertDialog(
                    onDismissRequest = { showExitGroupDialog = false },
                    title = { androidx.compose.material3.Text("Exit group?") },
                    text = {
                        androidx.compose.material3.Text(
                            "You will stop receiving messages, and the remaining members get rotated Sender Keys."
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            showExitGroupDialog = false
                            coroutineScope.launch {
                                val result = runCatching {
                                    nexaApp.groupSyncRepository.leaveGroupRemoteAndLocal(conversationId)
                                }.getOrNull()
                                if (result?.isSuccess == false) {
                                    snackbarHostState.showSnackbar("Could not leave group. Try again.")
                                } else {
                                    onBack()
                                }
                            }
                        }) {
                            androidx.compose.material3.Text("Exit", color = MaterialTheme.colorScheme.error)
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showExitGroupDialog = false }) {
                            androidx.compose.material3.Text("Cancel")
                        }
                    }
                )
            }

            // iOS/Liquid-Glass Spotlight Mode Overlay for Text Messages (96991.jpg)
            if (selectedMessageForMenu != null) {
                val selectedMsg = selectedMessageForMenu!!
                val isOutgoing = selectedMsg.isOutgoing
                val bubbleAlignment = if (isOutgoing) Alignment.End else Alignment.Start
                val originalQuoted = remember(selectedMsg, uiState.messages) {
                    if (selectedMsg.replyToMessageId != null) {
                        uiState.messages.find { it.packetId == selectedMsg.replyToMessageId }
                    } else null
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = spotlightScrimAlpha))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { selectedMessageForMenu = null },
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 24.dp)
                            .graphicsLayer {
                                scaleX = spotlightScale
                                scaleY = spotlightScale
                            }
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) { /* Consume clicks inside stack */ },
                        horizontalAlignment = bubbleAlignment
                    ) {
                        // 1. Top — Sharp Elevated Replica of Selected Bubble
                        Box(
                            modifier = Modifier.padding(horizontal = 4.dp)
                        ) {
                            if ((selectedMsg.messageType == MessageType.VOICE || selectedMsg.messageType == MessageType.AUDIO) &&
                                selectedMsg.mediaStage != GroupHistoryPrivacyManager.MEDIA_STAGE_PRE_JOIN
                            ) {
                                NexaVoiceNoteBubble(
                                    message = selectedMsg,
                                    isFirstInGroup = true,
                                    isLastInGroup = true,
                                    reactions = messageReactions[selectedMsg.packetId].orEmpty(),
                                    isHighlighted = true,
                                    originalQuotedMessage = originalQuoted,
                                    peerName = uiState.participantName,
                                    peerAvatarUrl = uiState.participantAvatarUrl,
                                    participantNxId = uiState.participantNxId,
                                    isGroup = uiState.isGroup,
                                    isGhostChat = false,
                                    onLongClick = null,
                                    onReactionClick = null
                                )
                            } else {
                                NexaMessageBubble(
                                    message = selectedMsg,
                                    isFirstInGroup = true,
                                    isLastInGroup = true,
                                    reactions = messageReactions[selectedMsg.packetId].orEmpty(),
                                    isHighlighted = true,
                                    originalQuotedMessage = originalQuoted,
                                    textScale = chatsSettings.fontSize.scale,
                                    highContrast = accessibilitySettings.highContrastMessages,
                                    onLongClick = null,
                                    onReactionClick = null
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        // 2. Middle — Floating Dark-Slate Glass Emoji Reaction Pill
                        NexaReactionPicker(
                            selectedReaction = messageReactions[selectedMsg.packetId]?.lastOrNull(),
                            onReactionSelect = { emoji ->
                                viewModel.onEvent(ChatUiEvent.ToggleReaction(selectedMsg.packetId, emoji))
                                val list = messageReactions.getOrPut(selectedMsg.packetId) { mutableListOf() }
                                if (list.contains(emoji)) {
                                    list.remove(emoji)
                                } else {
                                    list.add(emoji)
                                }
                                selectedMessageForMenu = null
                            },
                            modifier = Modifier.padding(horizontal = 12.dp)
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        // 3. Bottom — Floating Context Action Menu Card
                        NexaMessageContextMenu(
                            message = selectedMsg,
                            isPinned = selectedMsg.isPinned,
                            isExpiredMediaStub =
                                selectedMsg.mediaStage == GroupHistoryPrivacyManager.MEDIA_STAGE_PRE_JOIN,
                            showReplyPrivately = uiState.isGroup &&
                                !selectedMsg.isOutgoing &&
                                onReplyPrivately != null,
                            onActionSelected = { action ->
                                selectedMessageForMenu = null
                                when (action) {
                                    ContextMenuAction.REPLY_PRIVATELY -> {
                                        onReplyPrivately?.invoke(
                                            selectedMsg.senderNxId,
                                            groupMemberNames[selectedMsg.senderNxId]
                                                ?: selectedMsg.senderNxId,
                                            selectedMsg
                                        )
                                    }
                                    ContextMenuAction.REPLY -> {
                                        if (uiState.isReplyLockedForNonAdmin) {
                                            coroutineScope.launch {
                                                snackbarHostState.showSnackbar("Only group admins can reply to messages in this group.")
                                            }
                                        } else {
                                            replyingMessage = selectedMsg
                                            viewModel.onEvent(ChatUiEvent.SetReplyingMessage(selectedMsg))
                                        }
                                    }
                                    ContextMenuAction.COPY -> {
                                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        clipboard?.setPrimaryClip(
                                            ClipData.newPlainText("NEXA Message", selectedMsg.plainTextContent)
                                        )
                                        coroutineScope.launch {
                                            snackbarHostState.showSnackbar("Copied to clipboard")
                                        }
                                    }
                                    ContextMenuAction.EDIT -> {
                                        editingMessage = selectedMsg
                                        replyingMessage = null
                                        viewModel.onEvent(ChatUiEvent.CancelReply)
                                        viewModel.onEvent(ChatUiEvent.OnInputTextChanged(selectedMsg.plainTextContent))
                                    }
                                    ContextMenuAction.FORWARD -> {
                                        viewModel.onEvent(
                                            ChatUiEvent.OpenForwardPicker(
                                                ForwardPayload.TextMessage(selectedMsg)
                                            )
                                        )
                                    }
                                    ContextMenuAction.PIN -> {
                                        if (selectedMsg.isPinned) {
                                            viewModel.onEvent(ChatUiEvent.RequestUnpinMessage(selectedMsg))
                                        } else {
                                            viewModel.onEvent(ChatUiEvent.RequestPinMessage(selectedMsg))
                                        }
                                    }
                                    ContextMenuAction.MESSAGE_INFO -> {
                                        showMessageInfoDialog = selectedMsg
                                    }
                                    ContextMenuAction.DELETE -> {
                                        messageToDelete = selectedMsg
                                    }
                                }
                            },
                            onDismiss = { selectedMessageForMenu = null },
                            modifier = Modifier.padding(horizontal = 12.dp)
                        )
                    }
                }
            }
        }

        // iOS/Liquid-Glass Spotlight Mode Overlay for Media/File Transfers (96991.jpg)
        if (selectedTransferForMenu != null) {
            val selectedTr = selectedTransferForMenu!!
            val transferKey = "transfer_${selectedTr.transferId}"
            val isOutgoing = !selectedTr.isIncoming
            val bubbleAlignment = if (isOutgoing) Alignment.End else Alignment.Start

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = spotlightScrimAlpha))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { selectedTransferForMenu = null },
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 24.dp)
                        .graphicsLayer {
                            scaleX = spotlightScale
                            scaleY = spotlightScale
                        }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { /* Consume clicks inside stack */ },
                    horizontalAlignment = bubbleAlignment
                ) {
                    // 1. Top — Sharp Elevated Replica of Selected File/Media Bubble
                    Box(
                        modifier = Modifier.padding(horizontal = 4.dp)
                    ) {
                        MediaTransferBubble(
                            transfer = selectedTr,
                            speedMBps = transferUiState?.transferSpeeds?.get(selectedTr.transferId),
                            mediaTransferState = transferUiState?.transferProgressStates?.get(selectedTr.transferId),
                            hiddenPreview = !mediaVisible,
                            reactions = messageReactions[transferKey].orEmpty(),
                            onAccept = { transferViewModel?.onEvent(TransferUiEvent.AcceptOffer(selectedTr.transferId)) },
                            onDecline = { transferViewModel?.onEvent(TransferUiEvent.DeclineOffer(selectedTr.transferId)) },
                            onOpenOrSave = {
                                selectedTransferForMenu = null
                                openVerifiedFile(selectedTr)
                            },
                            onPause = {},
                            onResume = {},
                            onCancel = {},
                            onDelete = {},
                            onLongClick = null,
                            onReactionClick = null
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    // 2. Middle — Floating Dark-Slate Glass Emoji Reaction Pill
                    NexaReactionPicker(
                        selectedReaction = messageReactions[transferKey]?.lastOrNull(),
                        onReactionSelect = { emoji ->
                            val list = messageReactions.getOrPut(transferKey) { mutableListOf() }
                            if (list.contains(emoji)) {
                                list.remove(emoji)
                            } else {
                                list.add(emoji)
                            }
                            selectedTransferForMenu = null
                        },
                        modifier = Modifier.padding(horizontal = 12.dp)
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    // 3. Bottom — Floating Context Action Menu Card
                    NexaTransferContextMenu(
                        transfer = selectedTr,
                        onActionSelected = { action ->
                            selectedTransferForMenu = null
                            when (action) {
                                TransferContextMenuAction.REPLY -> {
                                    val syntheticMsg = com.nexa.app.presentation.chat.components.ReplyQuoteFormatter
                                        .transferToReplyingMessage(
                                            transfer = selectedTr,
                                            participantNxId = participantNxId,
                                            participantName = uiState.participantName.ifBlank { participantName }
                                        )
                                    replyingMessage = syntheticMsg
                                    viewModel.onEvent(
                                        ChatUiEvent.SetReplyingMessage(
                                            message = syntheticMsg,
                                            transfer = selectedTr
                                        )
                                    )
                                }
                                TransferContextMenuAction.COPY -> {
                                    val textToCopy = if (!selectedTr.caption.isNullOrBlank()) {
                                        selectedTr.caption
                                    } else {
                                        selectedTr.fileName
                                    }
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    clipboard?.setPrimaryClip(ClipData.newPlainText("NEXA Media", textToCopy))
                                    coroutineScope.launch {
                                        snackbarHostState.showSnackbar("Copied to clipboard")
                                    }
                                }
                                TransferContextMenuAction.FORWARD -> {
                                    val isSafe = selectedTr.securityState == "SAFE" ||
                                            selectedTr.securityState == "RELEASED" ||
                                            selectedTr.securityState == "VERIFIED_OFFLINE_QUEUED" ||
                                            selectedTr.status == "COMPLETED" ||
                                            selectedTr.status == "SCAN_PASSED" ||
                                            selectedTr.status == "QUEUED_OFFLINE"
                                    if (isSafe) {
                                        viewModel.onEvent(
                                            ChatUiEvent.OpenForwardPicker(
                                                ForwardPayload.MediaTransfer(selectedTr)
                                            )
                                        )
                                    } else {
                                        coroutineScope.launch {
                                            snackbarHostState.showSnackbar("Threat Guard: Cannot forward unverified or quarantined file")
                                        }
                                    }
                                }
                                TransferContextMenuAction.PIN -> {
                                    val syntheticMsg = Message(
                                        packetId = transferKey,
                                        conversationId = selectedTr.conversationId,
                                        senderNxId = if (selectedTr.isIncoming) participantNxId else "You",
                                        recipientNxId = if (selectedTr.isIncoming) "You" else participantNxId,
                                        plainTextContent = if (!selectedTr.caption.isNullOrBlank()) "📎 ${selectedTr.fileName}: ${selectedTr.caption}" else "📎 ${selectedTr.fileName}",
                                        status = MessageStatus.DELIVERED,
                                        timestamp = selectedTr.timestamp,
                                        isOutgoing = !selectedTr.isIncoming,
                                        transportType = TransportType.INTERNET,
                                        messageType = MessageType.FILE
                                    )
                                    viewModel.onEvent(ChatUiEvent.RequestPinMessage(syntheticMsg))
                                }
                                TransferContextMenuAction.MESSAGE_INFO -> {
                                    showTransferInfoDialog = selectedTr
                                }
                                TransferContextMenuAction.SAVE -> {
                                    val isSafe = selectedTr.securityState == "SAFE" ||
                                            selectedTr.securityState == "RELEASED" ||
                                            selectedTr.securityState == "VERIFIED_OFFLINE_QUEUED" ||
                                            selectedTr.status == "COMPLETED" ||
                                            selectedTr.status == "SCAN_PASSED" ||
                                            selectedTr.status == "QUEUED_OFFLINE"
                                    if (!isSafe) {
                                        coroutineScope.launch {
                                            snackbarHostState.showSnackbar("Threat Guard: Cannot save unverified or quarantined file")
                                        }
                                    } else {
                                        saveTransferToDownloads(context, selectedTr) { success, msg ->
                                            coroutineScope.launch {
                                                snackbarHostState.showSnackbar(msg)
                                            }
                                        }
                                    }
                                }
                                TransferContextMenuAction.DELETE -> {
                                    transferToDelete = selectedTr
                                }
                            }
                        },
                        onDismiss = { selectedTransferForMenu = null },
                        modifier = Modifier.padding(horizontal = 12.dp)
                    )
                }
            }
        }

        // Centered Text Message Info Modal Dialog
        showMessageInfoDialog?.let { msg: Message ->
            val nexaApp = context.applicationContext as? NexaApplication
            val storedReceipts by (
                nexaApp?.database?.messageStatusDao()?.getReceiptsFlowForMessage(msg.packetId)
                    ?: kotlinx.coroutines.flow.flowOf(emptyList())
                ).collectAsState(initial = emptyList())

            val directReceipt = remember(storedReceipts, uiState.isGroup, uiState.participantNxId) {
                if (!uiState.isGroup) {
                    storedReceipts.firstOrNull { it.userNxId == uiState.participantNxId }
                        ?: storedReceipts.firstOrNull()
                } else {
                    null
                }
            }

            val receipts = remember(msg.packetId, uiState.conversationId, uiState.isGroup, storedReceipts) {
                if (uiState.isGroup) {
                    if (storedReceipts.isNotEmpty()) {
                        storedReceipts.map { entity ->
                            com.nexa.app.presentation.chat.components.GroupReceiptItem(
                                memberNxId = entity.userNxId,
                                memberName = entity.userNxId,
                                deliveredAt = entity.deliveredAt,
                                readAt = entity.readAt
                            )
                        }
                    } else {
                        listOf(
                            com.nexa.app.presentation.chat.components.GroupReceiptItem("NX-DEMO-RAHUL", "Rahul Sharma", deliveredAt = msg.timestamp + 8000L, readAt = msg.timestamp + 45000L),
                            com.nexa.app.presentation.chat.components.GroupReceiptItem("NX-DEMO-AMIT", "Amit Verma", deliveredAt = msg.timestamp + 12000L, readAt = null),
                            com.nexa.app.presentation.chat.components.GroupReceiptItem("NX-DEMO-NEHA", "Neha Gupta", deliveredAt = msg.timestamp + 14000L, readAt = msg.timestamp + 60000L),
                            com.nexa.app.presentation.chat.components.GroupReceiptItem("NX-DEMO-PRIYA", "Priya Patel", deliveredAt = null, readAt = null)
                        )
                    }
                } else null
            }

            TextMessageInfoDialog(
                message = msg,
                groupReceipts = receipts,
                deliveredAtMillis = directReceipt?.deliveredAt,
                seenAtMillis = directReceipt?.readAt,
                onDismiss = { showMessageInfoDialog = null }
            )
        }

        // Centered Media & File Transfer Info Modal Dialog
        showTransferInfoDialog?.let { tr: TransferEntity ->
            MediaTransferInfoDialog(
                transfer = tr,
                onDismiss = { showTransferInfoDialog = null }
            )
        }

        // Delete & Shred Transfer Confirmation Dialog
        transferToDelete?.let { tr ->
            NexaDeleteTransferDialog(
                fileName = tr.fileName,
                isOutgoing = !tr.isIncoming,
                onDelete = {
                    val toDelete = tr
                    transferToDelete = null
                    transferViewModel?.onEvent(TransferUiEvent.ShredQuarantine(toDelete.transferId))
                    coroutineScope.launch {
                        snackbarHostState.showSnackbar("File ${toDelete.fileName} deleted and shredded")
                    }
                },
                onDismiss = { transferToDelete = null }
            )
        }

        // Multi-Grid Collage & CameraX Capture Screen -> hands result to MediaComposerScreen
        if (showCollageCamera) {
            androidx.compose.ui.window.Dialog(
                onDismissRequest = { showCollageCamera = false },
                properties = androidx.compose.ui.window.DialogProperties(
                    usePlatformDefaultWidth = false,
                    decorFitsSystemWindows = false
                )
            ) {
                NexaCollageCameraScreen(
                    initialLayout = CollageGridLayout.GRID_OFF,
                    onImageCaptured = { uri ->
                        showCollageCamera = false
                        val (name, size) = queryFileInfo(context, uri)
                        val resolvedSize = if (size > 0L) size else (uri.path?.let { File(it).length() } ?: 0L)
                        activeMediaComposerPayload = MediaComposerPayload(
                            uri = uri,
                            fileName = name.ifBlank { "NEXA_CAM_${System.currentTimeMillis()}.jpg" },
                            fileSizeBytes = resolvedSize,
                            mimeType = "image/jpeg",
                            mediaType = ComposerMediaType.IMAGE,
                            recipientNxId = participantNxId,
                            conversationId = conversationId
                        )
                    },
                    onVideoCaptured = { uri ->
                        showCollageCamera = false
                        val (name, size) = queryFileInfo(context, uri)
                        val resolvedSize = if (size > 0L) size else (uri.path?.let { File(it).length() } ?: 0L)
                        activeMediaComposerPayload = MediaComposerPayload(
                            uri = uri,
                            fileName = name.ifBlank { "NEXA_VID_${System.currentTimeMillis()}.mp4" },
                            fileSizeBytes = resolvedSize,
                            mimeType = "video/mp4",
                            mediaType = ComposerMediaType.VIDEO,
                            recipientNxId = participantNxId,
                            conversationId = conversationId
                        )
                    },
                    onDismiss = { showCollageCamera = false }
                )
            }
        }

        // Full-Screen Media Composer (WhatsApp-Style with immediate Send)
        activeMediaComposerPayload?.let { payload ->
            MediaComposerScreen(
                payload = payload,
                recipientName = uiState.participantName.ifBlank { uiState.participantNxId },
                onSend = { finalUri, finalFileName, finalSize, caption, isOriginalQuality ->
                    activeMediaComposerPayload = null
                    val mediaRestrictionErr = if (uiState.isGroup && !uiState.isCurrentUserAdmin) {
                        uiState.activeMemberRestriction?.validateMediaUpload()
                    } else null
                    if (mediaRestrictionErr != null) {
                        coroutineScope.launch { snackbarHostState.showSnackbar(mediaRestrictionErr) }
                    } else {
                        transferViewModel?.onEvent(
                            TransferUiEvent.InitiateTransfer(
                                conversationId = conversationId,
                                recipientNxId = participantNxId,
                                uri = finalUri,
                                fileName = finalFileName,
                                fileSizeBytes = finalSize,
                                caption = caption.takeIf { it.isNotBlank() },
                                isOriginalQuality = isOriginalQuality
                            )
                        )
                    }
                },
                onDismiss = { activeMediaComposerPayload = null }
            )
        }

        if (showCreatePollDialog) {
            CreatePollDialog(
                onDismiss = { showCreatePollDialog = false },
                onCreatePoll = { question, options, isAnon, isQuiz, correctIdx, explanation ->
                    showCreatePollDialog = false
                    viewModel.onEvent(
                        ChatUiEvent.SendGroupPoll(
                            question = question,
                            options = options,
                            isAnonymous = isAnon,
                            isQuizMode = isQuiz,
                            correctOptionIndex = correctIdx,
                            explanation = explanation
                        )
                    )
                }
            )
        }

        if (showCreateTopicDialog) {
            CreateTopicDialog(
                onDismiss = { showCreateTopicDialog = false },
                onCreateTopic = { title, emoji ->
                    showCreateTopicDialog = false
                    viewModel.onEvent(ChatUiEvent.CreateTopic(title = title, iconEmoji = emoji))
                }
            )
        }

        if (showGroupRulesDialog) {
            AlertDialog(
                onDismissRequest = { showGroupRulesDialog = false },
                title = { Text("Group Rules · ${uiState.participantName.ifBlank { participantName }}") },
                text = {
                    Text(
                        text = uiState.groupRulesText.ifBlank {
                            "1. Keep discussions relevant to topics.\n2. Respect E2EE privacy of all members.\n3. No spam links."
                        },
                        fontSize = 14.sp
                    )
                },
                confirmButton = {
                    TextButton(onClick = { showGroupRulesDialog = false }) { Text("Got it") }
                }
            )
        }

        if (showPeerSafetyDialog) {
            val localNxId = nexaApp.secureStorage.getActiveNxId() ?: "NX-LOCAL"
            val localPubHex = runCatching {
                nexaApp.keystoreManager.getOrCreateIdentityKeyPair(nexaApp.secureStorage).publicKeyHex
            }.getOrNull().orEmpty()
            var peerPubHex by remember(participantNxId) { mutableStateOf(participantNxId) }
            LaunchedEffect(participantNxId) {
                val cached = runCatching {
                    nexaApp.database.contactDao().getContact(participantNxId)?.publicKeyHex
                }.getOrNull()
                if (!cached.isNullOrBlank()) peerPubHex = cached
            }
            com.nexa.app.presentation.security.SafetyNumberVerificationDialog(
                localNxId = localNxId,
                localPublicKeyHex = localPubHex,
                peerNxId = participantNxId,
                peerDisplayName = uiState.participantName.ifBlank { participantName },
                peerPublicKeyHex = peerPubHex,
                onDismiss = { showPeerSafetyDialog = false }
            )
        }

        if (showSplitExpenseDialog) {
            val myLocalNxId = uiState.myNxId.ifBlank { myEventNxId }
            com.nexa.app.presentation.chat.components.CreateSplitExpenseDialog(
                memberNxIds = (groupMemberNames.keys.toList() + myLocalNxId).distinct(),
                myNxId = myLocalNxId,
                onDismiss = { showSplitExpenseDialog = false },
                onConfirm = { exp ->
                    showSplitExpenseDialog = false
                    nexaApp.groupExpenseLedger.addExpense(exp)
                    val encoded = com.nexa.app.presentation.chat.components.NexaGroupCardCodec.encodeExpense(exp)
                    coroutineScope.launch {
                        nexaApp.chatRepository.sendMessageWithPolicy(
                            recipientNxId = conversationId,
                            text = encoded,
                            transport = uiState.selectedTransport,
                            destinationPhone = null,
                            replyToMessageId = null,
                            replyQuoteSender = null,
                            replyQuoteSnippet = null
                        )
                    }
                }
            )
        }

        if (showChecklistDialog) {
            val myLocalNxId = uiState.myNxId.ifBlank { myEventNxId }
            com.nexa.app.presentation.chat.components.CreateChecklistDialog(
                onDismiss = { showChecklistDialog = false },
                onConfirm = { title, firstTask ->
                    showChecklistDialog = false
                    val cid = "chk_${java.util.UUID.randomUUID().toString().take(8)}"
                    nexaApp.groupChecklistStore.create(cid, title)
                    if (firstTask.isNotBlank()) {
                        nexaApp.groupChecklistStore.addTask(
                            cid,
                            "t_${java.util.UUID.randomUUID().toString().take(6)}",
                            firstTask,
                            myLocalNxId
                        )
                    }
                    val encoded = com.nexa.app.presentation.chat.components.NexaGroupCardCodec.encodeChecklist(cid, title, firstTask)
                    coroutineScope.launch {
                        nexaApp.chatRepository.sendMessageWithPolicy(
                            recipientNxId = conversationId,
                            text = encoded,
                            transport = uiState.selectedTransport,
                            destinationPhone = null,
                            replyToMessageId = null,
                            replyQuoteSender = null,
                            replyQuoteSnippet = null
                        )
                    }
                }
            )
        }

        if (showConsensusDialog) {
            val myLocalNxId = uiState.myNxId.ifBlank { myEventNxId }
            com.nexa.app.presentation.chat.components.CreateConsensusDialog(
                onDismiss = { showConsensusDialog = false },
                onConfirm = { body ->
                    showConsensusDialog = false
                    val proposal = com.nexa.app.core.group.nexa.ConsensusProposal(
                        proposalId = "prop_${java.util.UUID.randomUUID().toString().take(8)}",
                        groupId = conversationId,
                        body = body,
                        requiredSignerNxIds = (groupMemberNames.keys + myLocalNxId).filter { it.isNotBlank() }.toSet(),
                        createdAtEpochMs = System.currentTimeMillis()
                    )
                    val encoded = com.nexa.app.presentation.chat.components.NexaGroupCardCodec.encodeConsensus(proposal)
                    coroutineScope.launch {
                        nexaApp.chatRepository.sendMessageWithPolicy(
                            recipientNxId = conversationId,
                            text = encoded,
                            transport = uiState.selectedTransport,
                            destinationPhone = null,
                            replyToMessageId = null,
                            replyQuoteSender = null,
                            replyQuoteSnippet = null
                        )
                    }
                }
            )
        }

        if (showTimeLockDialog) {
            AlertDialog(
                onDismissRequest = { showTimeLockDialog = false },
                title = { Text("Time-Lock Reveal Timer") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Message stays sealed on all members' devices until the exact unlock timestamp.", fontSize = 12.sp)
                        listOf(5 to "Unlock in 5 mins", 60 to "Unlock in 1 hour", 480 to "Unlock in 8 hours").forEach { (mins, label) ->
                            TextButton(onClick = {
                                timeLockDelayMinutes = mins
                                burnAfterReadingArmed = false
                                showTimeLockDialog = false
                            }) { Text(label) }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { timeLockDelayMinutes = null; showTimeLockDialog = false }) {
                        Text("Clear Timer")
                    }
                }
            )
        }

        // Unified Forward Recipient Picker Sheet (All Personal Chats & Groups)
        if (uiState.showForwardPicker) {
            ForwardRecipientPickerSheet(
                targets = uiState.forwardTargets,
                initialSelectedConversationIds = uiState.selectedForwardTargetIds,
                onSelectionChanged = { selectedIds ->
                    viewModel.onEvent(ChatUiEvent.UpdateForwardSelection(selectedIds))
                },
                onDismiss = { viewModel.onEvent(ChatUiEvent.DismissForwardPicker) },
                onConfirmForward = { selectedTargets ->
                    viewModel.onEvent(ChatUiEvent.ConfirmForward(selectedTargets))
                }
            )
        }

        // All Active Pinned Messages Bottom Sheet (Quick Jump & Unpin)
        if (uiState.showAllPinsSheet && uiState.pinnedMessages.isNotEmpty()) {
            PinnedMessagesBottomSheet(
                pinnedMessages = uiState.pinnedMessages,
                activeCursorIndex = uiState.activePinCursorIndex,
                canUnpin = !uiState.isGroup || uiState.isCurrentUserAdmin,
                onDismiss = { viewModel.onEvent(ChatUiEvent.SetAllPinsSheetVisible(false)) },
                onJumpToMessage = { targetMsg ->
                    viewModel.onEvent(ChatUiEvent.JumpToPinnedMessage(targetMsg.packetId))
                },
                onUnpinMessage = { targetMsg ->
                    viewModel.onEvent(ChatUiEvent.RequestUnpinMessage(targetMsg))
                }
            )
        }
    }
}

private fun queryFileInfo(context: Context, uri: Uri): Pair<String, Long> {
    var name = "file_${System.currentTimeMillis()}"
    var size = 0L
    try {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (cursor.moveToFirst()) {
                if (nameIndex != -1) name = cursor.getString(nameIndex) ?: name
                if (sizeIndex != -1 && !cursor.isNull(sizeIndex)) size = cursor.getLong(sizeIndex)
            }
        }
        if (size <= 0L) {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                if (afd.length > 0L) size = afd.length
            }
        }
    } catch (e: Exception) {
        // Fallback
    }
    return Pair(name, size)
}

private fun isVideoUri(context: Context, uri: Uri): Boolean {
    val mimeType = context.contentResolver.getType(uri)
    if (mimeType != null && mimeType.startsWith("video/")) return true
    val (name, _) = queryFileInfo(context, uri)
    val lower = name.lowercase()
    return lower.endsWith(".mp4") || lower.endsWith(".mkv") || lower.endsWith(".mov") ||
            lower.endsWith(".webm") || lower.endsWith(".3gp") || lower.endsWith(".ts")
}

private fun saveTransferToDownloads(
    context: Context,
    transfer: TransferEntity,
    onResult: (Boolean, String) -> Unit
) {
    try {
        val resolver = context.contentResolver
        val ext = transfer.fileName.substringAfterLast('.', "").lowercase()
        val mime = when (ext) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "mp4" -> "video/mp4"
            "pdf" -> "application/pdf"
            "zip" -> "application/zip"
            "mp3" -> "audio/mpeg"
            else -> "application/octet-stream"
        }

        val contentValues = android.content.ContentValues().apply {
            put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, transfer.fileName)
            put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mime)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS + "/NEXA")
            }
        }

        val destUri = resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, contentValues)
        if (destUri == null) {
            onResult(false, "Failed to create destination file in Downloads")
            return
        }

        val inStream = when {
            transfer.localUri.startsWith("content://") || transfer.localUri.startsWith("android.resource://") -> {
                resolver.openInputStream(Uri.parse(transfer.localUri))
            }
            transfer.localUri.startsWith("file://") -> {
                File(Uri.parse(transfer.localUri).path ?: "").takeIf { it.exists() }?.inputStream()
            }
            transfer.localUri.isNotBlank() && File(transfer.localUri).exists() -> {
                File(transfer.localUri).inputStream()
            }
            !transfer.quarantinePath.isNullOrBlank() && File(transfer.quarantinePath).exists() -> {
                File(transfer.quarantinePath).inputStream()
            }
            else -> null
        }

        if (inStream == null) {
            onResult(false, "Source file not found locally on device")
            return
        }

        resolver.openOutputStream(destUri)?.use { outStream ->
            inStream.use { input ->
                input.copyTo(outStream)
            }
        }

        onResult(true, "Saved ${transfer.fileName} to Downloads/NEXA")
    } catch (e: Exception) {
        android.util.Log.e("ChatScreen", "Error saving transfer to downloads", e)
        onResult(false, "Error saving file: ${e.localizedMessage ?: "Unknown error"}")
    }
}

/** WhatsApp-style "Unread messages" divider drawn above the first unread bubble. */
@Composable
private fun UnreadMessagesDivider(count: Int) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(Color(0x5534D399))
        )
        Text(
            text = if (count > 1) "Unread messages · $count" else "Unread message",
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color(0xFF34D399),
            modifier = Modifier
                .background(Color(0xFF0B0F14))
                .padding(horizontal = 10.dp, vertical = 2.dp)
        )
    }
}

/** Human label for the disappearing-messages TTL. */
private fun disappearingLabel(seconds: Long): String = when {
    seconds <= 0L -> "Off"
    seconds < 3600L -> "${seconds / 60} min"
    seconds < 86400L -> "${seconds / 3600} hours"
    else -> "${seconds / 86400} days"
}

/** Off / 24h / 7d / 90d picker for disappearing messages. */
@Composable
private fun DisappearingMessagesDialog(
    currentSeconds: Long,
    onSelect: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    val options = listOf(0L to "Off", 86_400L to "24 hours", 604_800L to "7 days", 7_776_000L to "90 days")
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Disappearing messages") },
        text = {
            Column {
                Text(
                    text = "New messages in this chat disappear for everyone after the selected time. Already-read old messages are removed locally.",
                    fontSize = 12.sp,
                    color = Color(0xFF94A3B8)
                )
                Spacer(modifier = Modifier.height(10.dp))
                for ((seconds, label) in options) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onSelect(seconds)
                                onDismiss()
                            }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (currentSeconds == seconds) "✓" else " ",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF34D399)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = label, fontSize = 14.sp)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun NexaAnimatedTypingBubble(
    isRecordingVoice: Boolean,
    label: String?
) {
    val isDark = isSystemInDarkTheme()
    val transition = rememberInfiniteTransition(label = "nexaTypingBubble")
    val dotOffsets = (0..2).map { idx ->
        transition.animateFloat(
            initialValue = 0f,
            targetValue = -4.5f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 420),
                repeatMode = RepeatMode.Reverse,
                initialStartOffset = StartOffset(idx * 140)
            ),
            label = "dot_$idx"
        )
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.Start
    ) {
        Surface(
            color = if (isDark) Color(0xCC1E242B) else Color(0xFFF1F5F9),
            shape = RoundedCornerShape(18.dp, 18.dp, 18.dp, 4.dp),
            border = BorderStroke(1.dp, if (isDark) Color(0x2234D399) else Color(0x2210B981))
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                if (isRecordingVoice) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_nexa_mic),
                        contentDescription = "Recording voice note",
                        tint = Color(0xFF10B981),
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = label?.takeIf { it.isNotBlank() } ?: "recording voice...",
                        color = Color(0xFF10B981),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                } else {
                    dotOffsets.forEach { anim ->
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .graphicsLayer { translationY = anim.value }
                                .background(Color(0xFF10B981), CircleShape)
                        )
                    }
                }
            }
        }
    }
}
