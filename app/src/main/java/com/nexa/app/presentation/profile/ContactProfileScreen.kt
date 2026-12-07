package com.nexa.app.presentation.profile

import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.nexa.app.NexaApplication
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Scaffold
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.nexa.app.core.status.StatusAvailabilityResolver
import com.nexa.app.core.theme.NexaGlassTokens
import com.nexa.app.presentation.common.glass.NexaGlassSurface
import com.nexa.app.presentation.common.viewer.FullScreenProfilePhotoViewer
import com.nexa.app.presentation.common.viewer.ProfileImageViewerScreen
import com.nexa.app.presentation.profile.components.ClearChatDialog
import com.nexa.app.presentation.settings.privacy.BlockContactConfirmationDialog
import com.nexa.app.presentation.settings.privacy.UnblockContactConfirmationDialog
import com.nexa.app.presentation.profile.components.ContactActionButtons
import com.nexa.app.presentation.profile.components.ContactActiveStatus
import com.nexa.app.presentation.profile.components.ContactInfoCard
import com.nexa.app.presentation.profile.components.ContactMediaPreview
import com.nexa.app.presentation.profile.components.ContactOptions
import com.nexa.app.presentation.profile.components.ContactProfileHeader
import com.nexa.app.presentation.profile.components.CustomNotificationsDialog
import com.nexa.app.presentation.profile.components.EditUserDetailsDialog
import com.nexa.app.presentation.profile.components.FollowConnectionsSheet
import com.nexa.app.presentation.profile.components.FollowCountersBar
import com.nexa.app.presentation.profile.components.MuteNotificationsDialog
import com.nexa.app.presentation.profile.components.NexaFollowActionButton
import com.nexa.app.presentation.profile.components.UnfollowConfirmationDialog
import com.nexa.app.presentation.backup.components.ConversationBackupPolicyDialog
import com.nexa.app.domain.model.UserStatusGroup
import com.nexa.app.R
import com.nexa.app.presentation.status.components.NexaSequentialStoryViewer
import kotlinx.coroutines.launch

/**
 * Contact Profile Screen
 *
 * Implements:
 * 1. Profile Header with large 128dp circular avatar, online indicator, edit user detail button, and copyable NEXA ID.
 * 2. Contact Information Card: Phone number and About.
 * 3. Four Communication Actions: Chat, Video Call, Voice Call, Share.
 * 4. Media, Links & Docs Preview: Horizontal scroll with tap to Media Explorer.
 * 5. Active Status & Privacy Settings.
 * 6. Contact Settings: Contact Details, Pinned Messages, Connectivity, Mute, Custom Notifications, Wallpaper.
 * 7. Destructive actions: Clear Chat and Block Contact.
 *
 * Styled with NEXA Liquid Glass Design System (AMOLED #000000 / Light #FFFFFF).
 */
@Composable
fun ContactProfileScreen(
    viewModel: ContactProfileViewModel,
    onBack: () -> Unit,
    onOpenChat: (conversationId: String, participantNxId: String, participantName: String) -> Unit,
    onOpenContactDetails: (nxId: String, conversationId: String) -> Unit,
    onOpenMediaExplorer: (conversationId: String, participantName: String) -> Unit,
    onOpenWallpaper: (conversationId: String) -> Unit,
    onOpenPinnedMessages: (conversationId: String) -> Unit,
    onNavigateHomeAfterUnfollow: () -> Unit = onBack,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsState()
    val isDark = isSystemInDarkTheme()
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val scrollState = rememberScrollState()
    var isStatusViewerVisible by remember { mutableStateOf(false) }
    var showStatusUnavailableDialog by remember { mutableStateOf(false) }
    var showSelectedAudienceDialog by remember { mutableStateOf(false) }
    val activeStatusGroup = remember(uiState.nxId, uiState.displayName, uiState.avatarUrl, uiState.activeStatuses) {
        val now = System.currentTimeMillis()
        val activeStatuses = StatusAvailabilityResolver.filterActiveStatuses(uiState.activeStatuses, now)
        activeStatuses.takeIf { it.isNotEmpty() }?.let { statuses ->
            UserStatusGroup(
                userNxId = uiState.nxId,
                displayName = uiState.displayName,
                avatarUrl = uiState.avatarUrl,
                statuses = statuses
            )
        }
    }

    LaunchedEffect(activeStatusGroup) {
        if (activeStatusGroup == null) isStatusViewerVisible = false
    }

    val screenBg = if (isDark) Color(0xFF000000) else Color(0xFFFFFFFF)
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                viewModel.refreshStatusAvailability()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(uiState.snackbarMessage) {
        uiState.snackbarMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearSnackbar()
        }
    }

    LaunchedEffect(uiState.didUnfollowHardReset) {
        if (uiState.didUnfollowHardReset) {
            onNavigateHomeAfterUnfollow()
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

        if (audioGranted && cameraGranted && uiState.nxId.isNotBlank()) {
            val app = context.applicationContext as? NexaApplication
            app?.callManager?.startCall(peerNxId = uiState.nxId, isVideo = pendingCallIsVideo)
        } else {
            coroutineScope.launch {
                snackbarHostState.showSnackbar("Call permissions are required to place a call.")
            }
        }
    }

    val initiateCall: (Boolean) -> Unit = { isVideo ->
        if (uiState.nxId.isNotBlank()) {
            val audioGranted = ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            val cameraGranted = !isVideo || ContextCompat.checkSelfPermission(context, android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

            if (audioGranted && cameraGranted) {
                val app = context.applicationContext as? NexaApplication
                app?.callManager?.startCall(peerNxId = uiState.nxId, isVideo = isVideo)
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

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .background(screenBg),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = screenBg
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .systemBarsPadding()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // 1. Profile Header (Back button, 128dp avatar, online dot, edit btn, name, NEXA ID)
                ContactProfileHeader(
                    displayName = uiState.displayName,
                    customNickname = uiState.customNickname,
                    originalRegisteredName = uiState.originalRegisteredName,
                    deviceContactName = uiState.deviceContactName,
                    nxId = uiState.nxId,
                    avatarUrl = uiState.avatarUrl,
                    deviceContactPhotoUri = uiState.deviceContactPhotoUri,
                    isOnline = uiState.isOnline,
                    isTyping = uiState.isTyping,
                    statusText = uiState.lastSeenText,
                    onBack = onBack,
                    onEditDetails = { viewModel.setEditNicknameDialogVisible(true) },
                    onAvatarClick = {
                        if (uiState.avatarUrl != null || uiState.deviceContactPhotoUri != null) {
                            viewModel.setPhotoViewerVisible(true)
                        } else {
                            viewModel.setEditNicknameDialogVisible(true)
                        }
                    }
                )

                // 1.2 Follow Counters & 3-State Follow / Mutual Pill
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    FollowCountersBar(
                        followersCount = uiState.followSummary.followersCount,
                        followingCount = uiState.followSummary.followingCount,
                        onFollowersClick = viewModel::openFollowersSheet,
                        onFollowingClick = viewModel::openFollowingSheet,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (!uiState.isSelfProfile && uiState.nxId.isNotBlank()) {
                        NexaFollowActionButton(
                            state = uiState.followSummary.state,
                            isBusy = uiState.isFollowMutating,
                            onClick = viewModel::onFollowButtonTapped,
                            modifier = Modifier.fillMaxWidth(0.55f)
                        )
                    }
                }

                // 1.5 Dynamic See Status Action Row
                val hasActiveStatus = StatusAvailabilityResolver.hasActiveStatus(activeStatusGroup)
                val statusAlpha = if (hasActiveStatus) 1.0f else 0.45f
                val statusAccentColor = if (hasActiveStatus) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)

                NexaGlassSurface(
                    shape = RoundedCornerShape(NexaGlassTokens.SmallCardRadius),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .clickable {
                            if (hasActiveStatus && activeStatusGroup != null) {
                                isStatusViewerVisible = true
                            } else {
                                showStatusUnavailableDialog = true
                            }
                        }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(
                                    if (hasActiveStatus) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                                    else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_nexa_clock_fading),
                                contentDescription = null,
                                tint = statusAccentColor,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        Spacer(modifier = Modifier.width(14.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "See Status",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontSize = 15.sp,
                                    fontWeight = if (hasActiveStatus) FontWeight.SemiBold else FontWeight.Normal
                                ),
                                color = if (hasActiveStatus) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = if (hasActiveStatus) "Available" else "Not available",
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                color = if (hasActiveStatus) Color(0xFF34D399) else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                            )
                        }

                        Icon(
                            painter = painterResource(R.drawable.ic_nexa_chevron_right),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = statusAlpha),
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                // 2. Four Actions in 2-Column Capsule Layout (Chat, Video Call, Voice Call, Share)
                ContactActionButtons(
                    onChatClick = {
                        onOpenChat(uiState.conversationId, uiState.nxId, uiState.displayName)
                    },
                    onVideoCallClick = { initiateCall(true) },
                    onVoiceCallClick = { initiateCall(false) },
                    onShareClick = {
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(
                                Intent.EXTRA_TEXT,
                                "NEXA Contact\nName: ${uiState.displayName}\nNEXA ID: ${uiState.nxId}\nPhone: ${uiState.phoneNumber ?: "Encrypted / Private"}"
                            )
                        }
                        context.startActivity(Intent.createChooser(shareIntent, "Share Contact"))
                    }
                )

                // 3. Contact Information Card (Phone Number, Email & About)
                ContactInfoCard(
                    phoneNumber = uiState.visiblePhoneNumber,
                    email = uiState.visibleEmail,
                    aboutText = uiState.aboutText,
                    showPhoneNumber = uiState.showPhoneNumber,
                    showEmail = uiState.showEmail
                )

                // 4. Media, Links & Docs Preview (Horizontal Scroll Row)
                ContactMediaPreview(
                    mediaItems = uiState.mediaItems,
                    onOpenMediaExplorer = {
                        onOpenMediaExplorer(uiState.conversationId, uiState.displayName)
                    }
                )

                // 5. Active Status Section
                ContactActiveStatus(
                    isOnline = uiState.isOnline,
                    lastSeenText = uiState.lastSeenText,
                    showOnlineStatus = uiState.showOnlineStatus,
                    onlinePrivacyMode = uiState.onlinePrivacyMode,
                    offlinePresenceMode = uiState.offlinePresenceMode,
                    selectedOnlineStatusContacts = uiState.selectedOnlineStatusContacts,
                    typingPrivacyMode = uiState.typingPrivacyMode,
                    onToggleShowOnlineStatus = { viewModel.setShowOnlineStatus(it) },
                    onTogglePresenceMode = { viewModel.setPresenceMode(it) },
                    onOfflinePresenceModeChanged = { viewModel.setOfflinePresenceMode(it) },
                    onToggleTypingMode = { viewModel.setTypingMode(it) },
                    onManageSelectedAudience = { showSelectedAudienceDialog = true }
                )

                // 6. Settings & Operations Rows (Details, Pinned, Connectivity, Mute, Custom, Wallpaper, Clear, Block)
                ContactOptions(
                    pinnedCount = uiState.pinnedCount,
                    latestPinnedPreview = uiState.latestPinnedText,
                    isMuted = uiState.isMuted,
                    muteSubtitle = if (uiState.muteUntil == -1L) "Muted always" else "Muted",
                    connectivitySummary = uiState.connectivitySummary,
                    isBlocked = uiState.isBlocked,
                    onContactDetailsClick = {
                        onOpenContactDetails(uiState.nxId, uiState.conversationId)
                    },
                    onPinnedMessagesClick = {
                        onOpenPinnedMessages(uiState.conversationId)
                    },
                    onConnectivityClick = {
                        coroutineScope.launch {
                            snackbarHostState.showSnackbar("Active Route: ${uiState.connectivitySummary}")
                        }
                    },
                    onMuteClick = { viewModel.setMuteDialogVisible(true) },
                    onCustomNotificationsClick = { viewModel.setCustomNotificationsDialogVisible(true) },
                    onWallpaperClick = { onOpenWallpaper(uiState.conversationId) },
                    onClearChatClick = { viewModel.setClearChatDialogVisible(true) },
                    onBlockContactClick = {
                        if (uiState.isBlocked) {
                            viewModel.setUnblockDialogVisible(true)
                        } else {
                            viewModel.setBlockDialogVisible(true)
                        }
                    },
                    backupPolicy = uiState.backupPolicy,
                    onBackupPolicyClick = { viewModel.setBackupPolicyDialogVisible(true) }
                )

                Spacer(modifier = Modifier.height(36.dp))
            }

            // --- Dialog Overlays ---

            // Edit Nickname / Alias Dialog
            if (uiState.showEditNicknameDialog) {
                EditUserDetailsDialog(
                    initialNickname = uiState.customNickname,
                    contactOriginalName = uiState.originalRegisteredName ?: uiState.displayName,
                    onSaveNickname = { viewModel.saveCustomNickname(it) },
                    onDismiss = { viewModel.setEditNicknameDialogVisible(false) }
                )
            }

            // Mute Notifications Dialog
            if (uiState.showMuteDialog) {
                MuteNotificationsDialog(
                    contactName = uiState.displayName,
                    isCurrentlyMuted = uiState.isMuted,
                    onSetMuteDuration = { viewModel.setMuteDuration(it) },
                    onDismiss = { viewModel.setMuteDialogVisible(false) }
                )
            }

            // Custom Notifications Dialog
            if (uiState.showCustomNotificationsDialog) {
                CustomNotificationsDialog(
                    contactName = uiState.displayName,
                    currentTone = uiState.customTone,
                    isVibrationEnabled = uiState.isVibrationEnabled,
                    onSavePreferences = { tone, vib ->
                        viewModel.saveCustomNotifications(tone, vib)
                    },
                    onDismiss = { viewModel.setCustomNotificationsDialogVisible(false) }
                )
            }

            // Clear Chat Confirmation Dialog
            if (uiState.showClearChatDialog) {
                ClearChatDialog(
                    contactName = uiState.displayName,
                    onConfirmClear = { viewModel.clearChatMessages() },
                    onDismiss = { viewModel.setClearChatDialogVisible(false) }
                )
            }

            // Backup Policy Dialog
            if (uiState.showBackupPolicyDialog) {
                ConversationBackupPolicyDialog(
                    conversationTitle = uiState.displayName,
                    currentPolicy = uiState.backupPolicy,
                    currentCustomCategories = uiState.customBackupCategories,
                    onDismiss = { viewModel.setBackupPolicyDialogVisible(false) },
                    onSavePolicy = { policy, customCategories ->
                        viewModel.setBackupPolicy(policy, customCategories)
                    }
                )
            }

            // Block Contact Dialog
            if (uiState.showBlockDialog) {
                BlockContactConfirmationDialog(
                    contactName = uiState.displayName,
                    onConfirmBlock = { alsoReport, deleteChat ->
                        viewModel.blockContact(alsoReport, deleteChat)
                    },
                    onDismiss = { viewModel.setBlockDialogVisible(false) }
                )
            }

            // Unblock Contact Dialog
            if (uiState.showUnblockDialog) {
                UnblockContactConfirmationDialog(
                    contactName = uiState.displayName,
                    onConfirmUnblock = { viewModel.unblockContact() },
                    onDismiss = { viewModel.setUnblockDialogVisible(false) }
                )
            }

            // Full-Screen Profile Image Viewer
            val photoModel = uiState.avatarUrl ?: uiState.deviceContactPhotoUri
            if (uiState.showPhotoViewer && photoModel != null) {
                FullScreenProfilePhotoViewer(
                    imageModel = photoModel,
                    contactName = uiState.displayName,
                    isGroup = false,
                    onCloseClick = { viewModel.setPhotoViewerVisible(false) },
                    onOpenChat = {
                        viewModel.setPhotoViewerVisible(false)
                        onOpenChat(uiState.conversationId, uiState.nxId, uiState.displayName)
                    },
                    onVoiceCall = {
                        viewModel.setPhotoViewerVisible(false)
                        initiateCall(false)
                    },
                    onVideoCall = {
                        viewModel.setPhotoViewerVisible(false)
                        initiateCall(true)
                    },
                    onViewContact = null
                )
            }

            if (showStatusUnavailableDialog) {
                AlertDialog(
                    onDismissRequest = { showStatusUnavailableDialog = false },
                    title = { Text("Status unavailable") },
                    text = { Text("Status not posted by this contact.") },
                    confirmButton = {
                        TextButton(onClick = { showStatusUnavailableDialog = false }) {
                            Text("OK")
                        }
                    }
                )
            }

            if (isStatusViewerVisible && activeStatusGroup != null) {
                NexaSequentialStoryViewer(
                    group = activeStatusGroup,
                    onDismiss = { isStatusViewerVisible = false },
                    onMarkViewed = viewModel::markStatusViewed
                )
            }

            if (showSelectedAudienceDialog) {
                com.nexa.app.presentation.settings.privacy.components.SelectedOnlineAudienceDialog(
                    availableContacts = emptyList(),
                    initialSelectedNxIds = uiState.selectedOnlineStatusContacts.toSet(),
                    onSaveSelected = { viewModel.setSelectedOnlineStatusContacts(it) },
                    onDismissRequest = { showSelectedAudienceDialog = false }
                )
            }

            if (uiState.showUnfollowDialog) {
                UnfollowConfirmationDialog(
                    displayName = uiState.displayName,
                    isPendingRequest = uiState.followSummary.state == com.nexa.app.domain.repository.FollowRelationshipState.PENDING_APPROVAL,
                    onConfirm = viewModel::confirmUnfollow,
                    onDismiss = viewModel::dismissUnfollowDialog
                )
            }

            uiState.followSheetMode?.let { sheetMode ->
                FollowConnectionsSheet(
                    mode = sheetMode,
                    users = uiState.followSheetUsers,
                    myNxId = uiState.myNxId,
                    isLoading = uiState.isFollowSheetLoading,
                    busyNxIds = uiState.followSheetBusyIds,
                    onToggleFollow = viewModel::toggleFollowForListUser,
                    onUserClick = { clicked ->
                        viewModel.closeFollowSheet()
                        if (!clicked.nxId.equals(uiState.nxId, ignoreCase = true)) {
                            onOpenChat("", clicked.nxId, clicked.displayName)
                        }
                    },
                    onDismiss = viewModel::closeFollowSheet
                )
            }
        }
    }
}
