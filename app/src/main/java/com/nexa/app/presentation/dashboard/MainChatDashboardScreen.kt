package com.nexa.app.presentation.dashboard

import android.util.Log
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import android.content.pm.PackageManager
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import com.nexa.app.R
import com.nexa.app.core.status.StatusAvailabilityResolver
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexa.app.core.theme.NexaGlassTokens
import com.nexa.app.domain.model.ChatConversation
import com.nexa.app.domain.repository.AuthRepository
import com.nexa.app.domain.repository.ChatRepository
import com.nexa.app.domain.repository.ContactRepository
import com.nexa.app.domain.repository.NexaUserLookupResult
import com.nexa.app.domain.repository.StatusRepository
import com.nexa.app.presentation.common.glass.NexaGlassSurface
import com.nexa.app.presentation.common.viewer.ProfileImageViewerDialog
import com.nexa.app.presentation.common.viewer.QuickContactAvatarPopover
import com.nexa.app.presentation.common.viewer.StartCallServiceDialog
import com.nexa.app.presentation.common.viewer.FullScreenProfilePhotoViewerDialog
import com.nexa.app.presentation.settings.privacy.BlockContactConfirmationDialog
import com.nexa.app.presentation.settings.privacy.UnblockContactConfirmationDialog
import com.nexa.app.presentation.dashboard.components.BottomNavDestination
import com.nexa.app.presentation.dashboard.components.HomeDashboardTab
import androidx.compose.ui.unit.DpOffset
import com.nexa.app.presentation.dashboard.components.NexaChatGroupSwitcher
import com.nexa.app.presentation.dashboard.components.NexaDynamicIslandOverlay
import com.nexa.app.presentation.dashboard.components.NexaSelectionDropdownMenu
import com.nexa.app.presentation.dashboard.components.SelectionMenuActionType
import com.nexa.app.presentation.dashboard.components.buildSelectionMenuItems
import com.nexa.app.presentation.dashboard.components.isGroupConversation
import com.nexa.app.presentation.dashboard.components.NexaConversationItem
import com.nexa.app.presentation.dashboard.components.NexaFloatingBottomNavigation
import com.nexa.app.presentation.dashboard.components.NexaQuickActionMenu
import com.nexa.app.presentation.dashboard.components.NexaSearchBar
import com.nexa.app.presentation.dashboard.components.NexaSelectionToolbar
import com.nexa.app.presentation.dashboard.components.NexaStoriesRow
import com.nexa.app.presentation.status.StatusViewModel
import com.nexa.app.presentation.status.components.CreateStatusBottomSheet
import com.nexa.app.presentation.status.components.CreateStatusDialog
import com.nexa.app.presentation.status.components.NexaSequentialStoryViewer
import com.nexa.app.presentation.status.components.StatusViewersSheet
import com.nexa.app.presentation.group.components.CreateGroupDialog
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.MutableStateFlow
import com.nexa.app.NexaApplication
import com.nexa.app.presentation.dashboard.components.NexaTopAppBar
import kotlinx.coroutines.launch

/**
 * Extension to classify group vs individual conversations.
 */
@Suppress("EXTENSION_SHADOWED_BY_MEMBER")
val ChatConversation.isGroup: Boolean
    get() = this.isGroup

/**
 * Redesigned NEXA Home Screen.
 *
 * Implements:
 * 1. Global Liquid Glass Design System (Pure Black #000000 AMOLED & Pure White #FFFFFF).
 * 2. Top App Bar (Headphones icon, NEXA branding, profile icon, overflow menu).
 * 3. Rounded Pill Search Bar with clear action.
 * 4. Horizontally scrollable Status/Stories section with glass rings.
 * 5. Connected Pill Switcher for Chats vs Groups.
 * 6. Responsive Conversation List with rounded glass cards and real database data.
 * 7. Long-Press Context Menus (Nine ordered actions for individual chats).
 * 8. Multi-Selection Mode with bulk action toolbar.
 * 9. Floating Bottom Navigation (48% width 2-item capsule + independent floating Plus button).
 * 10. Animated 5-item Quick Action Menu (Mesh, Connection Requests, New Chat, Contacts, Create Group).
 */
@Composable
fun MainChatDashboardScreen(
    authRepository: AuthRepository,
    chatRepository: ChatRepository,
    statusRepository: StatusRepository? = null,
    contactRepository: ContactRepository? = null,
    onOpenChat: (conversationId: String, participantNxId: String, participantName: String) -> Unit,
    onOpenContactProfile: (participantNxId: String, conversationId: String) -> Unit = { _, _ -> },
    onOpenSearch: () -> Unit = {},
    onOpenQr: () -> Unit = {},
    onOpenContacts: () -> Unit = {},
    onOpenPendingRequests: () -> Unit = {},
    onOpenNotificationSettings: () -> Unit = {},
    onOpenAccount: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onOpenStatus: () -> Unit = {},
    onOpenCalls: () -> Unit = {},
    onLogout: () -> Unit
) {
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val context = androidx.compose.ui.platform.LocalContext.current
    val nexaAppInstance = remember(context) { context.applicationContext as? NexaApplication }
    val effectiveStatusRepository = statusRepository ?: remember(nexaAppInstance) {
        nexaAppInstance?.statusRepository
    }
    val allChatDrafts by (
        nexaAppInstance?.database?.chatDraftDao()?.getAllDrafts()
            ?: remember { MutableStateFlow(emptyList()) }
    ).collectAsState(initial = emptyList())
    val draftsByConversationId = remember(allChatDrafts) {
        allChatDrafts
            .filter {
                !it.conversationId.startsWith("ghost_", ignoreCase = true) &&
                    (it.draftText.isNotBlank() || !it.replyToMessageId.isNullOrBlank())
            }
            .associateBy { it.conversationId }
    }
    val statusViewModel: StatusViewModel? = effectiveStatusRepository?.let {
        viewModel(factory = StatusViewModel.Factory(it))
    }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current

    val dynamicIslandRepository = remember(nexaAppInstance) {
        nexaAppInstance?.dynamicIslandMediaRepository
    }
    val dynamicIslandState by (
        dynamicIslandRepository?.mediaState
            ?: remember { MutableStateFlow(com.nexa.app.core.media.DynamicIslandMediaState()) }
    ).collectAsState()
    var isDynamicIslandVisible by remember { mutableStateOf(false) }
    var isDynamicIslandExpanded by remember { mutableStateOf(false) }

    BackHandler(enabled = isDynamicIslandVisible) {
        if (isDynamicIslandExpanded) {
            isDynamicIslandExpanded = false
        } else {
            isDynamicIslandVisible = false
        }
    }

    DisposableEffect(lifecycleOwner, statusViewModel, dynamicIslandRepository) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                statusViewModel?.refreshStatusAvailability()
                dynamicIslandRepository?.refreshSystemMedia()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val myStatusGroup by (statusViewModel?.myStatusGroup ?: remember { MutableStateFlow(null) }).collectAsState(initial = null)
    val otherStatusGroups by (statusViewModel?.otherStatusGroups ?: remember { MutableStateFlow(emptyList()) }).collectAsState(initial = emptyList())
    val mutedStatusGroups by (statusViewModel?.mutedStatusGroups ?: remember { MutableStateFlow(emptyList()) }).collectAsState(initial = emptyList())
    val selectedStatusGroup by (statusViewModel?.selectedStatusGroup ?: remember { MutableStateFlow(null) }).collectAsState(initial = null)
    val currentStatusIndex by (statusViewModel?.currentStatusIndex ?: remember { MutableStateFlow(0) }).collectAsState(initial = 0)
    val showCreateStatusDialog by (statusViewModel?.showCreateStatusDialog ?: remember { MutableStateFlow(false) }).collectAsState(initial = false)
    val activeViewersStatus by (statusViewModel?.activeViewersStatus ?: remember { MutableStateFlow(null) }).collectAsState(initial = null)
    val statusViewersList by (statusViewModel?.statusViewersList ?: remember { MutableStateFlow(emptyList()) }).collectAsState(initial = emptyList())

    val activeProfile by authRepository.getActiveProfile().collectAsState(initial = null)
    val rawConversations by chatRepository.getConversations().collectAsState(initial = emptyList())
    val connectionState by chatRepository.getConnectionState().collectAsState()
    val presenceMap by com.nexa.app.core.presence.DefaultPresenceRepository.getInstance().observeAllPresence().collectAsState()
    val conversationTypersMap by com.nexa.app.core.presence.DefaultPresenceRepository.getInstance().observeConversationTypers().collectAsState()
    val effectiveContactRepository = contactRepository ?: remember(context) {
        (context.applicationContext as? NexaApplication)?.contactRepository
    }
    val allContacts by (effectiveContactRepository?.getAllContacts() ?: remember { MutableStateFlow(emptyList()) }).collectAsState(initial = emptyList())
    val contactNamesByNxId = remember(allContacts) {
        allContacts.associate { c ->
            c.nxId to (c.customNickname?.takeIf { it.isNotBlank() }
                ?: c.deviceContactName?.takeIf { it.isNotBlank() }
                ?: c.displayName.takeIf { it.isNotBlank() }
                ?: c.nxId)
        }
    }
    val contactNxIds = remember(allContacts) {
        allContacts
            .filter {
                it.status == com.nexa.app.data.local.entity.ContactStatus.MUTUAL_FRIEND ||
                    it.status == com.nexa.app.data.local.entity.ContactStatus.CONTACT_VERIFIED
            }
            .map { it.nxId }
            .toSet()
    }
    val pendingContactNxIds = remember(allContacts) {
        allContacts
            .filter { it.status == com.nexa.app.data.local.entity.ContactStatus.REQUEST_SENT }
            .map { it.nxId.uppercase() }
            .toSet()
    }

    val missedCallsCount by (remember(context) {
        (context.applicationContext as? NexaApplication)?.database?.callDao()?.getUnseenMissedCallsCount()
    } ?: remember { kotlinx.coroutines.flow.flowOf(0) }).collectAsState(initial = 0)

    val unreadNotificationsCount by (remember(context) {
        (context.applicationContext as? NexaApplication)?.activityNotificationRepository?.getUnreadCount()
    } ?: remember { kotlinx.coroutines.flow.flowOf(0) }).collectAsState(initial = 0)

    val pendingIncomingCount by (remember(context) {
        (context.applicationContext as? NexaApplication)?.contactRepository?.getPendingCount()
    } ?: remember { kotlinx.coroutines.flow.flowOf(0) }).collectAsState(initial = 0)

    val totalActivityUnreadCount = unreadNotificationsCount + pendingIncomingCount

    // Provide immediate demo conversations if DB is empty during development/testing
    val conversations = remember(rawConversations) {
        if (rawConversations.isEmpty() && (com.nexa.app.BuildConfig.DEBUG || com.nexa.app.core.config.AppLaunchConfig.isBypassAuthToHomeScreenEnabled)) {
            com.nexa.app.core.demo.DemoDataSeeder.getInMemoryDemoConversations()
        } else {
            rawConversations
        }
    }

    // Screen State
    var currentTab by remember { mutableStateOf(HomeDashboardTab.CHATS) }
    var searchQuery by remember { mutableStateOf("") }
    var isSearchActive by remember { mutableStateOf(false) }
    var isPlusMenuOpen by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val hapticFeedback = LocalHapticFeedback.current

    // Multi-Selection State
    var selectedChatIds by remember { mutableStateOf(setOf<String>()) }

    // Context Menu State
    var anchoredRowMenuChatId by remember { mutableStateOf<String?>(null) }
    var isToolbarMenuOpen by remember { mutableStateOf(false) }
    var isContextContactBlocked by remember { mutableStateOf(false) }

    // Filter conversations by active Tab (Chats vs Groups) and exclude archived
    val tabConversations = remember(conversations, currentTab) {
        conversations.filter { chat ->
            val isGroup = isGroupConversation(chat)
            !chat.isArchived && if (currentTab == HomeDashboardTab.CHATS) !isGroup else isGroup
        }
    }
    val tabConversationIds = remember(tabConversations) {
        tabConversations.map { it.conversationId }.toSet()
    }
    val currentSelectedChatIds = selectedChatIds.intersect(tabConversationIds)
    val isSelectionMode = currentSelectedChatIds.isNotEmpty()
    val selectedConversationsForMenu = remember(tabConversations, currentSelectedChatIds) {
        tabConversations.filter { it.conversationId in currentSelectedChatIds }
    }
    val singleSelectedConversation = selectedConversationsForMenu.singleOrNull()

    LaunchedEffect(singleSelectedConversation?.participantNxId) {
        val nxId = singleSelectedConversation?.participantNxId ?: return@LaunchedEffect
        isContextContactBlocked = contactRepository?.getContact(nxId)?.status == com.nexa.app.data.local.entity.ContactStatus.BLOCKED
    }

    // Action Confirmation Dialog States
    var chatToDelete by remember { mutableStateOf<ChatConversation?>(null) }
    var chatToClear by remember { mutableStateOf<ChatConversation?>(null) }
    var contactToBlock by remember { mutableStateOf<ChatConversation?>(null) }
    var contactToUnblock by remember { mutableStateOf<ChatConversation?>(null) }
    var unavailableStatusContact by remember { mutableStateOf<String?>(null) }
    var groupToLeave by remember { mutableStateOf<ChatConversation?>(null) }
    var showBulkDeleteDialog by remember { mutableStateOf(false) }
    var showBulkClearDialog by remember { mutableStateOf(false) }

    // New Conversation Dialog State
    var showNewChatDialog by remember { mutableStateOf(false) }
    var showCreateGroupDialog by remember { mutableStateOf(false) }
    var targetNxIdInput by remember { mutableStateOf("") }
    var targetPhoneInput by remember { mutableStateOf("") }
    var targetNameInput by remember { mutableStateOf("") }
    var isVerifyingNewChatUser by remember { mutableStateOf(false) }
    var newChatLookupError by remember { mutableStateOf<String?>(null) }

    var liveAcceptedBanner by remember {
        mutableStateOf<com.nexa.app.domain.manager.ConnectionLifecycleBanner.RequestAccepted?>(null)
    }

    LaunchedEffect(context) {
        val manager = (context.applicationContext as? NexaApplication)?.unifiedConnectionRequestManager
            ?: return@LaunchedEffect
        manager.lifecycleBanners.collect { banner ->
            when (banner) {
                is com.nexa.app.domain.manager.ConnectionLifecycleBanner.RequestAccepted -> {
                    if (!banner.isSelfAccepting) {
                        liveAcceptedBanner = banner
                    }
                }
                is com.nexa.app.domain.manager.ConnectionLifecycleBanner.RequestSent -> {
                    if (banner.queuedOffline) {
                        snackbarHostState.showSnackbar(banner.toastMessage)
                    }
                }
            }
        }
    }

    // Manual Lookup -> Unified Privacy-Aware Profile Preview Popup State
    var lookupProfilePreview by remember { mutableStateOf<com.nexa.app.presentation.qr.QrScannedProfilePreview?>(null) }
    var isLookupFollowLoading by remember { mutableStateOf(false) }
    var lookupFollowError by remember { mutableStateOf<String?>(null) }

    // Profile Photo Viewer & Quick Contact Popover States
    var activeViewerPhoto by remember { mutableStateOf<Any?>(null) }
    var popoverChat by remember { mutableStateOf<ChatConversation?>(null) }
    var fullScreenViewerChat by remember { mutableStateOf<ChatConversation?>(null) }
    var pendingCallConfirmChat by remember { mutableStateOf<ChatConversation?>(null) }
    var pendingCallNxId by remember { mutableStateOf<String?>(null) }
    var pendingCallIsVideo by remember { mutableStateOf(false) }

    val callPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val audioGranted = permissions[android.Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val cameraGranted = !pendingCallIsVideo ||
            permissions[android.Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

        val targetNxId = pendingCallNxId
        if (audioGranted && cameraGranted && !targetNxId.isNullOrBlank()) {
            val app = context.applicationContext as? NexaApplication
            app?.callManager?.startCall(peerNxId = targetNxId, isVideo = pendingCallIsVideo)
        } else {
            coroutineScope.launch {
                snackbarHostState.showSnackbar("Call permissions are required to place a call.")
            }
        }
        pendingCallNxId = null
    }

    val initiateCall: (String, Boolean) -> Unit = { peerNxId, isVideo ->
        if (peerNxId.isNotBlank()) {
            val audioGranted = ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            val cameraGranted = !isVideo || ContextCompat.checkSelfPermission(context, android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

            if (audioGranted && cameraGranted) {
                val app = context.applicationContext as? NexaApplication
                app?.callManager?.startCall(peerNxId = peerNxId, isVideo = isVideo)
            } else {
                pendingCallNxId = peerNxId
                pendingCallIsVideo = isVideo
                val perms = mutableListOf(android.Manifest.permission.RECORD_AUDIO)
                if (isVideo) perms.add(android.Manifest.permission.CAMERA)
                callPermissionLauncher.launch(perms.toTypedArray())
            }
        }
    }

    // Quick Contact Avatar Popover
    val viewerReciprocityAllows = nexaAppInstance?.chatPrivacyPrefs?.isReciprocityAllowedForOnlineAndLastSeen ?: true
    popoverChat?.let { chat ->
        val isGrp = isGroupConversation(chat)
        val popoverPeerPresence = presenceMap[chat.participantNxId]
        val myNxId = activeProfile?.nxId ?: ""
        val isPending = !isGrp && pendingContactNxIds.contains(chat.participantNxId.uppercase())
        val isSelfNote = com.nexa.app.core.group.privacy.NoteToSelfHelper.isNoteToSelf(
            chat.conversationId,
            chat.participantNxId,
            myNxId
        )
        val isViewerInContacts = contactNxIds.contains(chat.participantNxId)
        val popoverPresenceUi = remember(popoverPeerPresence, chat.participantName, myNxId, isViewerInContacts, viewerReciprocityAllows, isPending, isSelfNote) {
            if (isGrp || isPending || isSelfNote) {
                com.nexa.app.core.presence.PeerPresenceUiState.OFFLINE
            } else if (popoverPeerPresence != null) {
                com.nexa.app.core.presence.PresencePolicyEvaluator.evaluatePeerPresence(
                    actualOnline = popoverPeerPresence.isOnline,
                    isTyping = popoverPeerPresence.isTyping,
                    showOnlineStatus = popoverPeerPresence.showOnlineStatus,
                    onlinePrivacyMode = popoverPeerPresence.onlinePrivacyMode,
                    viewerNxId = myNxId,
                    isViewerInContacts = isViewerInContacts,
                    selectedAllowedNxIds = popoverPeerPresence.allowedViewerNxIds,
                    offlineMode = popoverPeerPresence.offlineMode,
                    peerDisplayName = chat.participantName,
                    lastSeenTimestamp = popoverPeerPresence.lastSeenTimestamp,
                    viewerReciprocityAllows = viewerReciprocityAllows
                )
            } else {
                com.nexa.app.core.presence.PeerPresenceUiState.OFFLINE
            }
        }

        val popoverHandlers = com.nexa.app.presentation.common.viewer.createHomeQuickPopoverHandlers(
            conversationId = chat.conversationId,
            participantNxId = chat.participantNxId,
            participantName = chat.participantName,
            isGroup = isGrp,
            onDismissPopover = { popoverChat = null },
            onOpenFullScreenViewer = { fullScreenViewerChat = chat },
            onOpenChat = onOpenChat,
            onOpenCallServiceDialog = { pendingCallConfirmChat = chat },
            onOpenProfile = onOpenContactProfile
        )

        QuickContactAvatarPopover(
            contactName = chat.participantName,
            avatarUrl = chat.avatarUrl,
            deviceContactPhotoUri = null,
            isGroup = isGrp,
            isFromChatHeader = false,
            isPeerOnline = popoverPresenceUi.isGreenDotVisible,
            isPeerTyping = popoverPresenceUi.isTyping,
            onDismiss = { popoverChat = null },
            onPhotoClick = popoverHandlers.onAvatarCardClick,
            onOpenChat = popoverHandlers.onMessageClick,
            onVoiceCall = popoverHandlers.onCallClick,
            onVideoCall = null,
            onViewContact = popoverHandlers.onInfoClick
        )
    }

    pendingCallConfirmChat?.let { target ->
        StartCallServiceDialog(
            contactName = target.participantName,
            onVoiceCall = { initiateCall(target.participantNxId, false) },
            onVideoCall = { initiateCall(target.participantNxId, true) },
            onDismiss = { pendingCallConfirmChat = null }
        )
    }

    // Full-Screen Profile Photo Viewer
    fullScreenViewerChat?.let { chat ->
        val isGrp = isGroupConversation(chat)
        FullScreenProfilePhotoViewerDialog(
            imageModel = chat.avatarUrl?.takeIf { it.isNotBlank() },
            contactName = chat.participantName,
            isGroup = isGrp,
            subtitleCaption = if (isGrp) "Encrypted Group" else chat.participantNxId,
            onDismiss = { fullScreenViewerChat = null },
            onOpenChat = {
                fullScreenViewerChat = null
                onOpenChat(chat.conversationId, chat.participantNxId, chat.participantName)
            },
            onVoiceCall = if (!isGrp) {
                {
                    fullScreenViewerChat = null
                    initiateCall(chat.participantNxId, false)
                }
            } else null,
            onVideoCall = if (!isGrp) {
                {
                    fullScreenViewerChat = null
                    initiateCall(chat.participantNxId, true)
                }
            } else null,
            onViewContact = {
                fullScreenViewerChat = null
                onOpenContactProfile(chat.participantNxId, chat.conversationId)
            }
        )
    }

    val photoToView = activeViewerPhoto
    if (photoToView != null) {
        ProfileImageViewerDialog(
            imageModel = photoToView,
            onDismiss = { activeViewerPhoto = null }
        )
    }

    // Connect WebSocket Relay on Launch and ensure demo data seeded in debug
    LaunchedEffect(Unit) {
        try {
            chatRepository.startConnection()
        } catch (e: Exception) {
            Log.e("MainChatDashboard", "Failed to start chat connection", e)
        }
        try {
            // Ensure pinned local SQLCipher Note to Self vault chat exists on startup
            try {
                val app = nexaAppInstance ?: com.nexa.app.NexaApplication.instance
                val myNxId = app.secureStorage.getActiveNxId()
                    ?: app.database.userDao().getLocalProfile()?.nxId.orEmpty()
                if (myNxId.isNotBlank()) {
                    val noteId = com.nexa.app.core.group.privacy.NoteToSelfHelper.conversationIdFor(myNxId)
                    if (app.database.chatDao().getChatById(noteId) == null) {
                        app.database.chatDao().upsertChat(
                            com.nexa.app.core.group.privacy.NoteToSelfHelper.buildChatEntity(myNxId)
                        )
                    }
                }
            } catch (e: Exception) {
                Log.d("MainChatDashboard", "Note to Self seeding skipped: ${e.message}")
            }
            if (com.nexa.app.BuildConfig.DEBUG || com.nexa.app.core.config.AppLaunchConfig.isBypassAuthToHomeScreenEnabled) {
                try {
                    val app = com.nexa.app.NexaApplication.instance
                    com.nexa.app.core.demo.DemoDataSeeder.seedDemoConversations(app.database)
                } catch (e: Exception) {
                    Log.d("MainChatDashboard", "App instance not ready for seeding: ${e.message}")
                }
            }
        } catch (e: Exception) {
            Log.w("MainChatDashboard", "Demo data seed note: ${e.message}")
        }
    }

    LaunchedEffect(connectionState, conversations) {
        if (connectionState is com.nexa.app.core.network.ConnectionState.Connected) {
            val myNxId = activeProfile?.nxId.orEmpty()
            for (c in conversations) {
                if (!isGroupConversation(c) &&
                    !pendingContactNxIds.contains(c.participantNxId.uppercase()) &&
                    !com.nexa.app.core.group.privacy.NoteToSelfHelper.isNoteToSelf(c.conversationId, c.participantNxId, myNxId)
                ) {
                    runCatching { chatRepository.queryPeerPresence(c.participantNxId) }
                }
            }
        }
    }

    LaunchedEffect(tabConversationIds) {
        selectedChatIds = selectedChatIds.intersect(tabConversationIds)
        anchoredRowMenuChatId = null
        isToolbarMenuOpen = false
    }

    LaunchedEffect(currentSelectedChatIds) {
        if (currentSelectedChatIds.isEmpty()) {
            showBulkDeleteDialog = false
            anchoredRowMenuChatId = null
            isToolbarMenuOpen = false
        }
    }

    BackHandler(enabled = anchoredRowMenuChatId != null || isToolbarMenuOpen || isSelectionMode || isSearchActive || searchQuery.isNotBlank()) {
        when {
            anchoredRowMenuChatId != null -> anchoredRowMenuChatId = null
            isToolbarMenuOpen -> isToolbarMenuOpen = false
            isSelectionMode -> selectedChatIds = emptySet()
            else -> {
                searchQuery = ""
                isSearchActive = false
                focusManager.clearFocus()
            }
        }
    }

    // Filter and Sort by Search Query and Deterministic Database Ordering (Pinned first, newest timestamp, conversationId)
    val displayedConversations = remember(tabConversations, searchQuery) {
        val query = searchQuery.trim()
        val list = if (query.isBlank()) {
            tabConversations
        } else {
            tabConversations.filter {
                it.participantName.contains(query, ignoreCase = true) ||
                    it.participantNxId.contains(query, ignoreCase = true) ||
                    it.lastMessageText.contains(query, ignoreCase = true)
            }
        }

        // Pinned conversations at the top (ordered by pinPosition ASC), then newest timestamp DESC, then conversationId ASC
        list.sortedWith(
            compareByDescending<ChatConversation> { it.isPinned }
                .thenBy { it.pinPosition }
                .thenByDescending { it.lastMessageTimestamp }
                .thenBy { it.conversationId }
        )
    }

    val selectionMenuItems = remember(
        selectedConversationsForMenu,
        displayedConversations.size,
        isContextContactBlocked
    ) {
        buildSelectionMenuItems(
            selectedConversations = selectedConversationsForMenu,
            allDisplayedCount = displayedConversations.size,
            isSingleContactBlocked = isContextContactBlocked
        )
    }

    val selectionMenuHeaderTitle = remember(selectedConversationsForMenu) {
        if (selectedConversationsForMenu.size == 1) {
            selectedConversationsForMenu.first().participantName
        } else {
            "${selectedConversationsForMenu.size} Selected"
        }
    }

    val handleSelectionMenuAction: (SelectionMenuActionType) -> Unit = { action ->
        val targets = selectedConversationsForMenu
        if (targets.isNotEmpty()) {
            val single = targets.singleOrNull()
            when (action) {
                SelectionMenuActionType.VIEW_CONTACT,
                SelectionMenuActionType.VIEW_GROUP_INFO -> {
                    single?.let { onOpenContactProfile(it.participantNxId, it.conversationId) }
                }

                SelectionMenuActionType.PIN_OR_UNPIN -> {
                    val targetPin = if (single != null) !single.isPinned else !targets.all { it.isPinned }
                    coroutineScope.launch {
                        try {
                            targets.forEach { chatRepository.pinConversation(it.conversationId, targetPin) }
                            val msg = when {
                                single != null && isGroupConversation(single) -> if (targetPin) "Group pinned" else "Group unpinned"
                                single != null -> if (targetPin) "Chat pinned" else "Chat unpinned"
                                else -> if (targetPin) "Selected pinned" else "Selected unpinned"
                            }
                            snackbarHostState.showSnackbar(msg)
                        } catch (e: Exception) {
                            Log.e("MainChatDashboard", "Unable to update pin state", e)
                            snackbarHostState.showSnackbar(e.message ?: "Unable to update pin state")
                        }
                    }
                }

                SelectionMenuActionType.SELECT_ALL_OR_DESELECT -> {
                    val displayedIds = displayedConversations.map { it.conversationId }.toSet()
                    val allSelected = displayedIds.isNotEmpty() && displayedIds.all { it in currentSelectedChatIds }
                    selectedChatIds = if (allSelected) emptySet() else currentSelectedChatIds + displayedIds
                }

                SelectionMenuActionType.BLOCK_OR_UNBLOCK -> {
                    single?.let {
                        if (isContextContactBlocked) {
                            contactToUnblock = it
                        } else {
                            contactToBlock = it
                        }
                    }
                }

                SelectionMenuActionType.MUTE_OR_UNMUTE -> {
                    val targetMute = if (single != null) !single.isMuted else !targets.all { it.isMuted }
                    coroutineScope.launch {
                        try {
                            targets.forEach { chatRepository.muteConversation(it.conversationId, targetMute) }
                            snackbarHostState.showSnackbar(
                                if (targetMute) "Notifications muted" else "Notifications unmuted"
                            )
                        } catch (e: Exception) {
                            Log.e("MainChatDashboard", "Unable to update notifications", e)
                            snackbarHostState.showSnackbar(e.message ?: "Unable to update notifications")
                        }
                    }
                }

                SelectionMenuActionType.VIEW_STATUS,
                SelectionMenuActionType.VIEW_GROUP_STATUS -> {
                    single?.let { target ->
                        coroutineScope.launch {
                            try {
                                val repository = statusRepository
                                    ?: throw IllegalStateException("Status actions are unavailable")
                                val group = repository.getStatusGroup(target.participantNxId)
                                val now = System.currentTimeMillis()
                                val hasActive = StatusAvailabilityResolver.hasActiveStatus(group, now)
                                if (hasActive && group != null && statusViewModel != null) {
                                    statusViewModel.openStatusGroup(group)
                                } else {
                                    unavailableStatusContact = target.participantName
                                }
                            } catch (e: Exception) {
                                Log.e("MainChatDashboard", "Unable to load status", e)
                                unavailableStatusContact = target.participantName
                            }
                        }
                    }
                }

                SelectionMenuActionType.MARK_READ_OR_UNREAD -> {
                    val hasAnyUnread = targets.any { it.unreadCount > 0 || it.hasManualUnread }
                    coroutineScope.launch {
                        try {
                            targets.forEach { target ->
                                if (hasAnyUnread) {
                                    chatRepository.markConversationRead(target.conversationId)
                                } else {
                                    chatRepository.markConversationUnread(target.conversationId)
                                }
                            }
                            snackbarHostState.showSnackbar(
                                when {
                                    single != null && hasAnyUnread -> "Marked as read"
                                    single != null -> "Marked as unread"
                                    hasAnyUnread -> "Selected chats marked as read"
                                    else -> "Selected chats marked as unread"
                                }
                            )
                        } catch (e: Exception) {
                            Log.e("MainChatDashboard", "Unable to update unread status", e)
                            snackbarHostState.showSnackbar(e.message ?: "Unable to update unread status")
                        }
                    }
                }

                SelectionMenuActionType.CLEAR_CHAT -> {
                    if (single != null) {
                        chatToClear = single
                    } else {
                        showBulkClearDialog = true
                    }
                }

                SelectionMenuActionType.ARCHIVE_OR_UNARCHIVE -> {
                    val targetArchive = if (single != null) !single.isArchived else !targets.all { it.isArchived }
                    selectedChatIds = emptySet()
                    coroutineScope.launch {
                        try {
                            targets.forEach { chatRepository.archiveConversation(it.conversationId, targetArchive) }
                            val label = when {
                                single != null && isGroupConversation(single) -> if (targetArchive) "Group archived" else "Group unarchived"
                                single != null -> if (targetArchive) "Chat archived" else "Chat unarchived"
                                else -> if (targetArchive) "Selected archived" else "Selected unarchived"
                            }
                            snackbarHostState.showSnackbar(label)
                        } catch (e: Exception) {
                            Log.e("MainChatDashboard", "Unable to update archive state", e)
                            snackbarHostState.showSnackbar(e.message ?: "Unable to update archive state")
                        }
                    }
                }

                SelectionMenuActionType.EXIT_GROUP -> {
                    single?.let { groupToLeave = it }
                }

                SelectionMenuActionType.DELETE -> {
                    if (single != null) {
                        chatToDelete = single
                    } else {
                        showBulkDeleteDialog = true
                    }
                }
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            if (isSelectionMode) {
                NexaSelectionToolbar(
                    selectedCount = currentSelectedChatIds.size,
                    allSelected = displayedConversations.isNotEmpty() &&
                        displayedConversations.all { it.conversationId in currentSelectedChatIds },
                    onCloseSelection = {
                        anchoredRowMenuChatId = null
                        isToolbarMenuOpen = false
                        selectedChatIds = emptySet()
                    },
                    onSelectAll = {
                        anchoredRowMenuChatId = null
                        val displayedIds = displayedConversations.map { it.conversationId }.toSet()
                        selectedChatIds = if (displayedIds.isNotEmpty() && displayedIds.all { it in currentSelectedChatIds }) {
                            emptySet()
                        } else {
                            currentSelectedChatIds + displayedIds
                        }
                    },
                    onBulkArchive = {
                        val idsToArchive = currentSelectedChatIds.toList()
                        anchoredRowMenuChatId = null
                        isToolbarMenuOpen = false
                        selectedChatIds = emptySet()
                        coroutineScope.launch {
                            idsToArchive.forEach { id ->
                                chatRepository.archiveConversation(id, true)
                            }
                            snackbarHostState.showSnackbar("Conversations archived")
                        }
                    },
                    onBulkDelete = {
                        anchoredRowMenuChatId = null
                        isToolbarMenuOpen = false
                        showBulkDeleteDialog = true
                    },
                    onMoreOptions = {
                        anchoredRowMenuChatId = null
                        isToolbarMenuOpen = !isToolbarMenuOpen
                    },
                    moreOptionsDropdownContent = {
                        NexaSelectionDropdownMenu(
                            expanded = isToolbarMenuOpen && selectionMenuItems.isNotEmpty(),
                            headerTitle = selectionMenuHeaderTitle,
                            items = selectionMenuItems,
                            offset = DpOffset(x = 0.dp, y = 6.dp),
                            onDismissRequest = { isToolbarMenuOpen = false },
                            onActionSelected = handleSelectionMenuAction
                        )
                    }
                )
            } else {
                NexaTopAppBar(
                    connectionState = connectionState,
                    profilePhotoUri = activeProfile?.avatarUrl,
                    avatarUrl = activeProfile?.avatarUrl,
                    displayName = activeProfile?.fullName ?: "NEXA",
                    hasPendingRequests = (totalActivityUnreadCount > 0),
                    unreadActivityCount = totalActivityUnreadCount,
                    isMediaPlaying = dynamicIslandState.isPlaying,
                    isMediaAvailable = dynamicIslandState.sourceType != com.nexa.app.core.media.DynamicIslandSourceType.IDLE,
                    onAudioHeadphonesClick = {
                        dynamicIslandRepository?.refreshSystemMedia()
                        if (isDynamicIslandVisible) {
                            isDynamicIslandVisible = false
                            isDynamicIslandExpanded = false
                        } else {
                            isDynamicIslandVisible = true
                            isDynamicIslandExpanded =
                                dynamicIslandState.sourceType == com.nexa.app.core.media.DynamicIslandSourceType.IDLE
                        }
                    },
                    onBrandClick = onOpenSettings,
                    onFriendRequestsClick = onOpenPendingRequests,
                    onProfileClick = onOpenPendingRequests,
                    onSettingsClick = onOpenSettings,
                    onNotificationSettingsClick = onOpenNotificationSettings,
                    onQrClick = onOpenQr,
                    onLogoutClick = onLogout
                )
            }
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            AnimatedVisibility(visible = liveAcceptedBanner != null) {
                liveAcceptedBanner?.let { accepted ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        shape = RoundedCornerShape(16.dp),
                        color = Color(0xFF102A22),
                        border = BorderStroke(1.dp, Color(0xFF34D399).copy(alpha = 0.55f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = accepted.bannerText,
                                    color = Color(0xFF7BF5C4),
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "E2EE chat unlocked (${accepted.peerNxId})",
                                    color = Color.White.copy(alpha = 0.72f),
                                    fontSize = 11.5.sp
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Button(
                                onClick = {
                                    val targetNxId = accepted.peerNxId
                                    val targetName = accepted.peerDisplayName
                                    liveAcceptedBanner = null
                                    coroutineScope.launch {
                                        val chat = chatRepository.createOrGetConversation(
                                            participantNxId = targetNxId,
                                            participantName = targetName
                                        )
                                        onOpenChat(chat.conversationId, chat.participantNxId, chat.participantName)
                                    }
                                },
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFF34D399),
                                    contentColor = Color(0xFF061611)
                                ),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text("Message", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                            TextButton(
                                onClick = { liveAcceptedBanner = null },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
                            ) {
                                Text("✕", color = Color.White.copy(alpha = 0.7f), fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
            val pendingGroupInvites by (
                nexaAppInstance?.groupInviteRequestStore?.invites
                    ?: remember { MutableStateFlow(emptyList()) }
                ).collectAsState()
            if (pendingGroupInvites.isNotEmpty()) {
                val invite = pendingGroupInvites.first()
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF172538).copy(alpha = 0.94f),
                    border = BorderStroke(1.dp, Color(0xFF60A5FA).copy(alpha = 0.45f))
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("🛡️", fontSize = 16.sp)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Group Message Request",
                                    color = Color(0xFF93C5FD),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "${invite.groupTitle} · ${invite.memberCount} members",
                                    color = Color.White,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            if (pendingGroupInvites.size > 1) {
                                Text(
                                    text = "+${pendingGroupInvites.size - 1}",
                                    color = Color(0xFF93C5FD),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        Text(
                            text = "Invited by ${invite.addedByName.ifBlank { invite.addedByNxId }} (not in your contacts)",
                            color = Color.White.copy(alpha = 0.78f),
                            fontSize = 12.sp
                        )
                        if (invite.mutualContactNames.isNotEmpty()) {
                            Text(
                                text = "Mutual contacts in group: ${invite.mutualContactNames.joinToString(", ")}",
                                color = Color(0xFF6EE7B7),
                                fontSize = 11.5.sp
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    coroutineScope.launch {
                                        nexaAppInstance?.groupSyncRepository?.acceptPendingGroupInvite(invite.groupId)
                                        snackbarHostState.showSnackbar("Joined ${invite.groupTitle}")
                                    }
                                },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFF34D399),
                                    contentColor = Color(0xFF061611)
                                ),
                                contentPadding = PaddingValues(vertical = 6.dp)
                            ) {
                                Text("Accept", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                            TextButton(
                                onClick = {
                                    coroutineScope.launch {
                                        nexaAppInstance?.groupSyncRepository?.declinePendingGroupInvite(
                                            groupId = invite.groupId,
                                            alsoBlockInviter = false
                                        )
                                        snackbarHostState.showSnackbar("Deleted group request")
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text("Delete", color = Color(0xFFFCA5A5), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                            TextButton(
                                onClick = {
                                    coroutineScope.launch {
                                        nexaAppInstance?.groupSyncRepository?.declinePendingGroupInvite(
                                            groupId = invite.groupId,
                                            alsoBlockInviter = true
                                        )
                                        snackbarHostState.showSnackbar("Blocked inviter & deleted request")
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text("Block", color = Color(0xFFEF4444), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 8.dp,
                    bottom = NexaGlassTokens.ConversationListBottomPadding
                ),
                verticalArrangement = Arrangement.spacedBy(NexaGlassTokens.CardSpacing)
            ) {
                // 1. Search Bar
                item(key = "search_bar") {
                    NexaSearchBar(
                        query = searchQuery,
                        onQueryChange = {
                            searchQuery = it
                            isSearchActive = it.isNotBlank()
                        },
                        onSearchBarClick = {
                            onOpenSearch()
                        },
                        onFocusChanged = { isFocused ->
                            isSearchActive = isFocused || searchQuery.isNotBlank()
                        }
                    )
                }

                // 2. Status / Stories Row
                if (!isSearchActive && searchQuery.isBlank()) {
                    item(key = "stories_row") {
                        NexaStoriesRow(
                            myStatusGroup = myStatusGroup,
                            otherStatusGroups = otherStatusGroups,
                            mutedStatusGroups = mutedStatusGroups,
                            myDisplayName = activeProfile?.fullName,
                            myAvatarUrl = activeProfile?.avatarUrl,
                            onMyStatusClick = {
                                myStatusGroup?.let { statusViewModel?.openStatusGroup(it) }
                            },
                            onAddMyStatusClick = {
                                statusViewModel?.showCreateDialog()
                            },
                            onStoryClick = { group ->
                                statusViewModel?.openStatusGroup(group)
                            },
                            onToggleStatusMute = { group, isMuted ->
                                coroutineScope.launch {
                                    try {
                                        statusRepository?.setStatusMuted(group.userNxId, isMuted)
                                            ?: throw IllegalStateException("Status actions are unavailable")
                                        snackbarHostState.showSnackbar(if (isMuted) "Status updates muted" else "Status updates unmuted")
                                    } catch (e: Exception) {
                                        snackbarHostState.showSnackbar(e.message ?: "Unable to update status preference")
                                    }
                                }
                            },
                            onViewProfile = { group ->
                                onOpenContactProfile(group.userNxId, "")
                            },
                            onGoToChat = { group ->
                                coroutineScope.launch {
                                    try {
                                        val contact = contactRepository?.getContact(group.userNxId)
                                        if (contact?.status == com.nexa.app.data.local.entity.ContactStatus.BLOCKED) {
                                            snackbarHostState.showSnackbar("Unblock this contact before opening the chat")
                                        } else {
                                            val chat = chatRepository.createOrGetConversation(group.userNxId, group.displayName)
                                            onOpenChat(chat.conversationId, chat.participantNxId, chat.participantName)
                                        }
                                    } catch (e: Exception) {
                                        Log.e("MainChatDashboard", "Unable to open status contact chat", e)
                                        snackbarHostState.showSnackbar(e.message ?: "Unable to open chat")
                                    }
                                }
                            },
                            onOpenStatusPage = onOpenStatus
                        )
                    }
                }

                // 3. Chats / Groups Connected Pill Switcher
                item(key = "tab_switcher") {
                    NexaChatGroupSwitcher(
                        selectedTab = currentTab,
                        onTabSelected = { newTab ->
                            currentTab = newTab
                            selectedChatIds = emptySet()
                        }
                    )
                }

                // 4. Conversation List Items
                if (displayedConversations.isEmpty()) {
                    item(key = "empty_state") {
                        EmptyConversationCard(
                            isGroupTab = currentTab == HomeDashboardTab.GROUPS,
                            hasSearch = searchQuery.isNotBlank(),
                            onStartNew = {
                                if (currentTab == HomeDashboardTab.GROUPS) {
                                    showCreateGroupDialog = true
                                } else {
                                    targetNxIdInput = ""
                                    targetPhoneInput = ""
                                    targetNameInput = ""
                                    newChatLookupError = null
                                    isVerifyingNewChatUser = false
                                    showNewChatDialog = true
                                }
                            }
                        )
                    }
                } else {
                    items(
                        items = displayedConversations,
                        key = { it.conversationId }
                    ) { chat ->
                        val isSelected = chat.conversationId in currentSelectedChatIds
                        val isPinned = chat.isPinned
                        val isMuted = chat.isMuted
                        val isGrp = isGroupConversation(chat)
                        val peerPresence = presenceMap[chat.participantNxId]
                        val myNxId = activeProfile?.nxId ?: ""
                        val isPending = !isGrp && pendingContactNxIds.contains(chat.participantNxId.uppercase())
                        val isSelfNote = com.nexa.app.core.group.privacy.NoteToSelfHelper.isNoteToSelf(
                            chat.conversationId,
                            chat.participantNxId,
                            myNxId
                        )
                        val isViewerInContacts = contactNxIds.contains(chat.participantNxId)
                        val presenceUi = remember(peerPresence, chat.participantName, myNxId, isViewerInContacts, viewerReciprocityAllows, isGrp, isPending, isSelfNote) {
                            if (isGrp || isPending || isSelfNote) {
                                com.nexa.app.core.presence.PeerPresenceUiState.OFFLINE
                            } else if (peerPresence != null) {
                                com.nexa.app.core.presence.PresencePolicyEvaluator.evaluatePeerPresence(
                                    actualOnline = peerPresence.isOnline,
                                    isTyping = peerPresence.isTyping,
                                    showOnlineStatus = peerPresence.showOnlineStatus,
                                    onlinePrivacyMode = peerPresence.onlinePrivacyMode,
                                    viewerNxId = myNxId,
                                    isViewerInContacts = isViewerInContacts,
                                    selectedAllowedNxIds = peerPresence.allowedViewerNxIds,
                                    offlineMode = peerPresence.offlineMode,
                                    peerDisplayName = chat.participantName,
                                    lastSeenTimestamp = peerPresence.lastSeenTimestamp,
                                    viewerReciprocityAllows = viewerReciprocityAllows
                                )
                            } else {
                                com.nexa.app.core.presence.PeerPresenceUiState.OFFLINE
                            }
                        }

                        val activeDraft = draftsByConversationId[chat.conversationId]
                        val draftPreviewText = activeDraft?.let { draft ->
                            draft.draftText.takeIf { it.isNotBlank() }
                                ?: if (!draft.replyToMessageId.isNullOrBlank()) "Replying to message" else null
                        }
                        val viewerTypingReciprocityAllows = nexaAppInstance?.chatPrivacyPrefs?.typingIndicatorsEnabled ?: true
                        val convTypers = conversationTypersMap[chat.conversationId].orEmpty()
                        val formattedTypingLabel = remember(
                            convTypers,
                            isGrp,
                            isPending,
                            isSelfNote,
                            viewerTypingReciprocityAllows,
                            contactNamesByNxId,
                            presenceUi.isTyping
                        ) {
                            if (isPending || isSelfNote || !viewerTypingReciprocityAllows) {
                                null
                            } else {
                                val fromConv = com.nexa.app.core.presence.ChatTypingFormatter.formatHomeSnippet(
                                    typers = convTypers,
                                    isGroup = isGrp,
                                    typingReciprocityAllows = true
                                ) { typer ->
                                    contactNamesByNxId[typer.senderNxId]
                                        ?: typer.senderDisplayName.ifBlank { typer.senderNxId }
                                }
                                fromConv ?: if (!isGrp && presenceUi.isTyping) "typing..." else null
                            }
                        }

                        NexaConversationItem(
                            chat = chat,
                            isSelectionMode = isSelectionMode,
                            isSelected = isSelected,
                            isPinned = isPinned,
                            isMuted = isMuted,
                            isPeerOnline = !isGrp && !isPending && !isSelfNote && presenceUi.isGreenDotVisible,
                            isPeerTyping = formattedTypingLabel != null,
                            peerTypingLabel = formattedTypingLabel,
                            isPendingRequest = isPending,
                            peerOfflineStatusText = presenceUi.statusText,
                            draftText = draftPreviewText,
                            onClick = {
                                if (isSelectionMode) {
                                    anchoredRowMenuChatId = null
                                    selectedChatIds = if (isSelected) {
                                        currentSelectedChatIds - chat.conversationId
                                    } else {
                                        currentSelectedChatIds + chat.conversationId
                                    }
                                } else {
                                    onOpenChat(chat.conversationId, chat.participantNxId, chat.participantName)
                                }
                            },
                            onLongClick = {
                                hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                                isToolbarMenuOpen = false
                                val updatedSelection = if (isSelectionMode) {
                                    currentSelectedChatIds + chat.conversationId
                                } else {
                                    setOf(chat.conversationId)
                                }
                                selectedChatIds = updatedSelection
                                anchoredRowMenuChatId = chat.conversationId
                            },
                            onPhotoClick = { chatObj ->
                                popoverChat = (chatObj as? ChatConversation) ?: chat
                            },
                            contextMenuContent = {
                                val rowMenuTargets = displayedConversations.filter { it.conversationId in selectedChatIds }
                                    .ifEmpty { listOf(chat) }
                                val rowBlocked = if (rowMenuTargets.size == 1 && rowMenuTargets.first().participantNxId == singleSelectedConversation?.participantNxId) {
                                    isContextContactBlocked
                                } else {
                                    false
                                }
                                val rowItems = buildSelectionMenuItems(
                                    selectedConversations = rowMenuTargets,
                                    allDisplayedCount = displayedConversations.size,
                                    isSingleContactBlocked = rowBlocked
                                )
                                val rowTitle = if (rowMenuTargets.size == 1) {
                                    rowMenuTargets.first().participantName
                                } else {
                                    "${rowMenuTargets.size} Selected"
                                }
                                NexaSelectionDropdownMenu(
                                    expanded = anchoredRowMenuChatId == chat.conversationId && rowItems.isNotEmpty(),
                                    headerTitle = rowTitle,
                                    items = rowItems,
                                    offset = DpOffset(x = 24.dp, y = (-6).dp),
                                    onDismissRequest = { anchoredRowMenuChatId = null },
                                    onActionSelected = handleSelectionMenuAction
                                )
                            }
                        )
                    }
                }
            }

            // Floating Bottom Navigation (Capsule + Independent Plus Button)
            NexaFloatingBottomNavigation(
                currentDestination = BottomNavDestination.HOME,
                isPlusMenuOpen = isPlusMenuOpen,
                missedCallsCount = missedCallsCount,
                userProfilePhotoUri = activeProfile?.avatarUrl,
                userDisplayName = activeProfile?.fullName ?: "",
                onNavigateHome = {
                    currentTab = HomeDashboardTab.CHATS
                    searchQuery = ""
                    isSearchActive = false
                    selectedChatIds = emptySet()
                },
                onNavigateCalls = onOpenCalls,
                onNavigateProfile = onOpenAccount,
                onTogglePlusMenu = {
                    isPlusMenuOpen = !isPlusMenuOpen
                },
                modifier = Modifier.align(Alignment.BottomCenter)
            )

            // Animated Quick Action Menu Overlay
            NexaQuickActionMenu(
                isOpen = isPlusMenuOpen,
                onDismiss = { isPlusMenuOpen = false },
                onNavigateNearbyMesh = {
                    isPlusMenuOpen = false
                    onOpenQr()
                },
                onNavigateConnectionRequests = {
                    isPlusMenuOpen = false
                    onOpenPendingRequests()
                },
                onNavigateNewConversation = {
                    isPlusMenuOpen = false
                    targetNxIdInput = ""
                    targetPhoneInput = ""
                    targetNameInput = ""
                    newChatLookupError = null
                    isVerifyingNewChatUser = false
                    showNewChatDialog = true
                },
                onNavigateContacts = {
                    isPlusMenuOpen = false
                    onOpenContacts()
                },
                onNavigateCreateGroup = {
                    isPlusMenuOpen = false
                    showCreateGroupDialog = true
                }
            )

            // Liquid-Glass Dynamic Island Media Overlay
            NexaDynamicIslandOverlay(
                visible = isDynamicIslandVisible,
                expanded = isDynamicIslandExpanded,
                mediaState = dynamicIslandState,
                onToggleExpanded = { isDynamicIslandExpanded = !isDynamicIslandExpanded },
                onDismiss = {
                    isDynamicIslandVisible = false
                    isDynamicIslandExpanded = false
                },
                onTogglePlayPause = { dynamicIslandRepository?.togglePlayPause() },
                onSkipPrevious = { dynamicIslandRepository?.skipToPrevious() },
                onSkipNext = { dynamicIslandRepository?.skipToNext() },
                onSeekBackward5Seconds = { dynamicIslandRepository?.seekBackward5Seconds() },
                onCycleVoiceSpeed = { dynamicIslandRepository?.cycleVoiceSpeed() },
                onSeekTo = { positionMs -> dynamicIslandRepository?.seekTo(positionMs) },
                onOpenChat = { chatId, participantNxId, peerName ->
                    onOpenChat(chatId, participantNxId, peerName)
                },
                onOpenSourceApp = { dynamicIslandRepository?.openSourceApp(context) },
                onEnableSystemSync = { dynamicIslandRepository?.openNotificationAccessSettings(context) }
            )
            }
        }
    }

    if (showBulkClearDialog) {
        AlertDialog(
            onDismissRequest = { showBulkClearDialog = false },
            title = { Text("Clear Selected Chats") },
            text = { Text("Clear all messages across ${currentSelectedChatIds.size} selected conversations? The conversations and their settings will remain.") },
            confirmButton = {
                Button(
                    onClick = {
                        val idsToClear = currentSelectedChatIds.toList()
                        showBulkClearDialog = false
                        selectedChatIds = emptySet()
                        coroutineScope.launch {
                            idsToClear.forEach { id ->
                                chatRepository.clearChatMessages(id)
                            }
                            snackbarHostState.showSnackbar("Selected chats cleared")
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Clear")
                }
            },
            dismissButton = {
                TextButton(onClick = { showBulkClearDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    chatToClear?.let { chat ->
        AlertDialog(
            onDismissRequest = { chatToClear = null },
            title = { Text("Clear Chat") },
            text = { Text("Clear messages in the conversation with '${chat.participantName}'? The conversation and its settings will remain.") },
            confirmButton = {
                Button(
                    onClick = {
                        val conversationId = chat.conversationId
                        chatToClear = null
                        coroutineScope.launch {
                            val result = chatRepository.clearChatMessages(conversationId)
                            if (result.isSuccess) {
                                snackbarHostState.showSnackbar("Chat cleared")
                            } else {
                                snackbarHostState.showSnackbar(result.exceptionOrNull()?.message ?: "Unable to clear chat")
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Clear")
                }
            },
            dismissButton = {
                TextButton(onClick = { chatToClear = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Confirmation Dialog: Delete Conversation / Delete Chats
    chatToDelete?.let { chat ->
        AlertDialog(
            onDismissRequest = { chatToDelete = null },
            title = { Text("Delete Conversation") },
            text = {
                Text(
                    text = "Are you sure you want to delete conversation with '${chat.participantName}'? All messages will be permanently removed from your encrypted local vault."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val id = chat.conversationId
                        chatToDelete = null
                        coroutineScope.launch {
                            val result = chatRepository.deleteChat(id)
                            if (result.isSuccess) {
                                snackbarHostState.showSnackbar("Conversation deleted")
                            } else {
                                snackbarHostState.showSnackbar(result.exceptionOrNull()?.message ?: "Unable to delete conversation")
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { chatToDelete = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Confirmation Dialog: Block Contact
    contactToBlock?.let { chat ->
        BlockContactConfirmationDialog(
            contactName = chat.participantName,
            onConfirmBlock = { alsoReport, deleteChat ->
                val targetChat = chat
                contactToBlock = null
                coroutineScope.launch {
                    val result = contactRepository?.blockUser(targetChat.participantNxId)
                        ?: Result.failure(IllegalStateException("Blocking is unavailable"))
                    if (result.isSuccess) {
                        isContextContactBlocked = true
                        if (deleteChat && targetChat.conversationId.isNotBlank()) {
                            chatRepository.deleteChat(targetChat.conversationId)
                        }
                        if (alsoReport) {
                            snackbarHostState.showSnackbar("Contact blocked. Report feature is not supported in this build.")
                        } else {
                            snackbarHostState.showSnackbar("Contact blocked")
                        }
                    } else {
                        snackbarHostState.showSnackbar(result.exceptionOrNull()?.message ?: "Unable to block contact")
                    }
                }
            },
            onDismiss = { contactToBlock = null }
        )
    }

    // Confirmation Dialog: Unblock Contact
    contactToUnblock?.let { chat ->
        UnblockContactConfirmationDialog(
            contactName = chat.participantName,
            onConfirmUnblock = {
                val targetChat = chat
                contactToUnblock = null
                coroutineScope.launch {
                    val result = contactRepository?.unblockUser(targetChat.participantNxId)
                        ?: Result.failure(IllegalStateException("Blocking is unavailable"))
                    if (result.isSuccess) {
                        isContextContactBlocked = false
                        snackbarHostState.showSnackbar("Contact unblocked")
                    } else {
                        snackbarHostState.showSnackbar(result.exceptionOrNull()?.message ?: "Unable to unblock contact")
                    }
                }
            },
            onDismiss = { contactToUnblock = null }
        )
    }

    if (unavailableStatusContact != null) {
        AlertDialog(
            onDismissRequest = { unavailableStatusContact = null },
            title = { Text("Status unavailable") },
            text = { Text("Status not posted by this contact.") },
            confirmButton = {
                TextButton(onClick = { unavailableStatusContact = null }) {
                    Text("OK")
                }
            }
        )
    }

    // Confirmation Dialog: Leave Group
    groupToLeave?.let { group ->
        AlertDialog(
            onDismissRequest = { groupToLeave = null },
            title = { Text("Leave ${group.participantName}?") },
            text = {
                Text(
                    text = "Are you sure you want to leave this group? You will no longer be able to send or receive messages in this group."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val id = group.conversationId
                        groupToLeave = null
                        coroutineScope.launch {
                            chatRepository.archiveConversation(id, true)
                            snackbarHostState.showSnackbar("Left group")
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Leave")
                }
            },
            dismissButton = {
                TextButton(onClick = { groupToLeave = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Confirmation Dialog: Bulk Delete
    if (showBulkDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showBulkDeleteDialog = false },
            title = { Text("Delete Selected Conversations") },
            text = {
                Text("Delete ${currentSelectedChatIds.size} conversations? This will remove all local messages.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        val idsToDelete = currentSelectedChatIds.toList()
                        showBulkDeleteDialog = false
                        selectedChatIds = emptySet()
                        coroutineScope.launch {
                            val failures = mutableListOf<String>()
                            idsToDelete.forEach { id ->
                                val result = chatRepository.deleteChat(id)
                                if (result.isFailure) {
                                    failures += id
                                }
                            }
                            if (failures.isEmpty()) {
                                snackbarHostState.showSnackbar("Deleted selected conversations")
                            } else {
                                snackbarHostState.showSnackbar("Deleted selected conversations with ${failures.size} failed removal")
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { showBulkDeleteDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    // New Encrypted Chat Modal Dialog (Name -> Either NX-ID OR Phone Number + Live Verification)
    if (showNewChatDialog) {
        com.nexa.app.presentation.dashboard.components.NewEncryptedConversationDialog(
            displayNameInput = targetNameInput,
            nxIdInput = targetNxIdInput,
            phoneInput = targetPhoneInput,
            isVerifying = isVerifyingNewChatUser,
            lookupError = newChatLookupError,
            onDisplayNameChange = {
                targetNameInput = it
                newChatLookupError = null
            },
            onNxIdChange = {
                targetNxIdInput = it
                newChatLookupError = null
            },
            onPhoneChange = {
                targetPhoneInput = it
                newChatLookupError = null
            },
            onDismiss = { showNewChatDialog = false },
            onStartChat = {
                val cleanNxId = targetNxIdInput.trim()
                val normalizedPhone = com.nexa.app.presentation.dashboard.components.NewEncryptedConversationValidator
                    .normalizePhoneInput(targetPhoneInput)
                val customDisplayName = targetNameInput.trim()
                val queryNxId = cleanNxId.takeIf {
                    com.nexa.app.presentation.dashboard.components.NewEncryptedConversationValidator.isValidNxId(it)
                }
                val queryPhone = if (queryNxId == null) normalizedPhone.takeIf { it.isNotBlank() } else null

                if ((queryNxId != null || queryPhone != null) && !isVerifyingNewChatUser) {
                    newChatLookupError = null
                    isVerifyingNewChatUser = true
                    coroutineScope.launch {
                        try {
                            val repo = effectiveContactRepository
                            if (repo == null) {
                                isVerifyingNewChatUser = false
                                newChatLookupError = "User lookup service unavailable."
                                return@launch
                            }

                            when (
                                val lookupResult = repo.lookupUserOnNexa(
                                    nxId = queryNxId,
                                    phone = queryPhone
                                )
                            ) {
                                is NexaUserLookupResult.Found -> {
                                    val app = context.applicationContext as? com.nexa.app.NexaApplication
                                    val isLocalBookMatch = runCatching {
                                        app?.let {
                                            com.nexa.app.core.contacts.ContactMatchingRepository(it)
                                                .isPhoneInLocalAddressBook(lookupResult.phoneNumber)
                                        } ?: false
                                    }.getOrDefault(false)

                                    val preview = com.nexa.app.presentation.qr.QrProfilePrivacyEvaluator.resolveFromManualLookup(
                                        found = lookupResult,
                                        enteredDisplayName = customDisplayName,
                                        contactRepository = repo,
                                        followRepository = app?.followRepository,
                                        isPhoneMatchedInLocalBook = isLocalBookMatch
                                    )

                                    isVerifyingNewChatUser = false
                                    showNewChatDialog = false
                                    targetNameInput = ""
                                    targetNxIdInput = ""
                                    targetPhoneInput = ""
                                    lookupFollowError = null
                                    lookupProfilePreview = preview
                                }
                                NexaUserLookupResult.SelfAccount -> {
                                    isVerifyingNewChatUser = false
                                    newChatLookupError = "You cannot start a conversation with your own account."
                                }
                                NexaUserLookupResult.NotFound -> {
                                    isVerifyingNewChatUser = false
                                    newChatLookupError = "User does not exist on NEXA. Please enter a valid NX-ID or registered phone number."
                                }
                                is NexaUserLookupResult.Error -> {
                                    isVerifyingNewChatUser = false
                                    newChatLookupError = lookupResult.message
                                }
                            }
                        } catch (e: Exception) {
                            Log.e("MainChatDashboard", "Failed to verify/start chat", e)
                            isVerifyingNewChatUser = false
                            newChatLookupError = e.localizedMessage
                                ?: "Unable to verify user on NEXA. Please try again."
                        }
                    }
                }
            }
        )
    }

    // Unified Privacy-Aware Profile Preview Popup after Manual "Find & Connect" Lookup
    lookupProfilePreview?.let { currentPreview ->
        val app = context.applicationContext as? com.nexa.app.NexaApplication
        com.nexa.app.presentation.qr.components.QrScannedProfilePopup(
            profile = currentPreview,
            isLoadingProfile = false,
            isFollowLoading = isLookupFollowLoading,
            actionError = lookupFollowError,
            onFollowClick = {
                if (isLookupFollowLoading) return@QrScannedProfilePopup
                isLookupFollowLoading = true
                lookupFollowError = null
                coroutineScope.launch {
                    val res = com.nexa.app.presentation.qr.QrProfilePrivacyEvaluator.performPopupFollow(
                        preview = currentPreview,
                        followRepository = app?.followRepository,
                        contactRepository = effectiveContactRepository,
                        requestManager = app?.unifiedConnectionRequestManager,
                        source = com.nexa.app.domain.manager.RequestEntrySource.FIND_AND_CONNECT
                    )
                    isLookupFollowLoading = false
                    res.onSuccess { updated ->
                        // Keep popup open and transition Follow -> Request Sent / Following in place
                        lookupProfilePreview = updated
                    }.onFailure { err ->
                        lookupFollowError = err.localizedMessage ?: "Failed to follow user"
                    }
                }
            },
            onDone = {
                lookupFollowError = null
                isLookupFollowLoading = false
                lookupProfilePreview = null
            },
            onCancel = {
                lookupFollowError = null
                isLookupFollowLoading = false
                lookupProfilePreview = null
            }
        )
    }

    // New Encrypted Group Modal Dialog (Section 1 & 16)
    if (showCreateGroupDialog) {
        val app = context.applicationContext as NexaApplication
        CreateGroupDialog(
            contactDao = app.database.contactDao(),
            onDismiss = { showCreateGroupDialog = false },
            onCreateGroup = { groupName, groupAbout, memberNxIds ->
                showCreateGroupDialog = false
                coroutineScope.launch {
                    try {
                        val result = app.groupSyncRepository.createGroup(
                            groupName = groupName,
                            groupAbout = groupAbout,
                            memberNxIds = memberNxIds
                        )
                        val created = result.getOrThrow()
                        onOpenChat(created.groupId, created.groupId, created.title)
                    } catch (e: Exception) {
                        Log.e("MainChatDashboard", "Failed to create group", e)
                        snackbarHostState.showSnackbar("Failed to create group: ${e.message}")
                    }
                }
            }
        )
    }

    // Sequential Story Viewer Dialog
    selectedStatusGroup?.let { group ->
        NexaSequentialStoryViewer(
            group = group,
            initialIndex = currentStatusIndex,
            onDismiss = { statusViewModel?.closeStatusGroup() },
            onMarkViewed = { statusId -> statusViewModel?.markStatusViewed(statusId) },
            onDeleteStatus = { statusId -> statusViewModel?.deleteStatus(statusId) },
            onShowViewers = { status -> statusViewModel?.showStatusViewers(status) }
        )
    }

    // Create Status Bottom Sheet (Unified across dashboard and status screen)
    if (showCreateStatusDialog) {
        CreateStatusBottomSheet(
            onDismiss = { statusViewModel?.dismissCreateDialog() },
            onCreateTextStatus = { text -> statusViewModel?.createTextStatus(text) },
            onCreateMediaStatus = { uri, caption, type ->
                statusViewModel?.createMediaStatus(uri, caption, type)
            }
        )
    }

    // Status Viewers Sheet
    activeViewersStatus?.let { status ->
        StatusViewersSheet(
            status = status,
            viewers = statusViewersList,
            onDismiss = { statusViewModel?.dismissStatusViewers() }
        )
    }
}

@Composable
private fun EmptyConversationCard(
    isGroupTab: Boolean,
    hasSearch: Boolean,
    onStartNew: () -> Unit
) {
    NexaGlassSurface(
        shape = RoundedCornerShape(NexaGlassTokens.LargeCardRadius),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                painter = painterResource(id = if (isGroupTab) R.drawable.ic_nexa_groups else R.drawable.ic_nexa_chats),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f),
                modifier = Modifier.size(46.dp)
            )

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = if (hasSearch) "No Matching Conversations" else if (isGroupTab) "No Groups Yet" else "No Direct Chats Yet",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = if (hasSearch) {
                    "Try a different search keyword."
                } else if (isGroupTab) {
                    "Tap the + button to create an encrypted group."
                } else {
                    "Tap the + button to initiate a new end-to-end encrypted chat."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )

            if (!hasSearch) {
                Spacer(modifier = Modifier.height(14.dp))
                Button(
                    onClick = onStartNew,
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(if (isGroupTab) "Create Group" else "Start Conversation")
                }
            }
        }
    }
}
