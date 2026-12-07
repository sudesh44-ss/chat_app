package com.nexa.app.presentation.calling

import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import com.nexa.app.NexaApplication
import com.nexa.app.R
import com.nexa.app.core.presence.DefaultPresenceRepository
import com.nexa.app.core.presence.PeerPresenceUiState
import com.nexa.app.core.presence.PresencePolicyEvaluator
import com.nexa.app.data.local.entity.CallDirection
import com.nexa.app.data.local.entity.CallHistoryStatus
import com.nexa.app.data.local.entity.ContactEntity
import com.nexa.app.presentation.common.avatar.NexaAvatar
import com.nexa.app.presentation.common.avatar.PresenceAvatarBadge
import com.nexa.app.presentation.common.glass.NexaGlassSurface
import com.nexa.app.presentation.common.viewer.FullScreenProfilePhotoViewerDialog
import com.nexa.app.presentation.common.viewer.QuickContactAvatarPopover
import com.nexa.app.presentation.common.viewer.StartCallServiceDialog
import com.nexa.app.presentation.dashboard.components.BottomNavDestination
import com.nexa.app.presentation.dashboard.components.NexaFloatingBottomNavigation
import kotlinx.coroutines.launch

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CallsScreen(
    viewModel: CallsViewModel,
    onNavigateHome: () -> Unit,
    onNavigateProfile: () -> Unit,
    onOpenChat: (peerNxId: String) -> Unit = {},
    onViewContact: (peerNxId: String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val haptic = LocalHapticFeedback.current

    val calls by viewModel.filteredCalls.collectAsState()
    val selectedFilter by viewModel.selectedFilter.collectAsState()
    val missedCount by viewModel.unreadMissedCallsCount.collectAsState()
    val contactsList by viewModel.allContacts.collectAsState()
    val activeProfile by (viewModel.authRepository?.getActiveProfile() ?: kotlinx.coroutines.flow.flowOf(null)).collectAsState(initial = null)
    val myNxId = activeProfile?.nxId ?: ""
    val contactNxIds = remember(contactsList) {
        contactsList
            .filter {
                it.status == com.nexa.app.data.local.entity.ContactStatus.MUTUAL_FRIEND ||
                    it.status == com.nexa.app.data.local.entity.ContactStatus.CONTACT_VERIFIED
            }
            .map { it.nxId }
            .toSet()
    }

    var showClearConfirmation by remember { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }
    var showNewCallDialog by remember { mutableStateOf(false) }

    // Quick avatar preview popover & 2-step fullscreen viewer
    var popoverCallItem by remember { mutableStateOf<CallUiItem?>(null) }
    var fullScreenCallItem by remember { mutableStateOf<CallUiItem?>(null) }
    var pendingCallConfirmItem by remember { mutableStateOf<CallUiItem?>(null) }
    val presenceMap by com.nexa.app.core.presence.DefaultPresenceRepository.getInstance().observeAllPresence().collectAsState()

    // Long-press context menu item
    var contextMenuCallItem by remember { mutableStateOf<CallUiItem?>(null) }

    // Mark missed calls seen on screen display
    LaunchedEffect(Unit) {
        viewModel.markMissedCallsAsSeen()
    }

    // Call permissions & initiation launcher
    var pendingCallIsVideo by remember { mutableStateOf(false) }
    var pendingCallPeerNxId by remember { mutableStateOf("") }

    val callPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val audioGranted = permissions[android.Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val cameraGranted = !pendingCallIsVideo ||
            permissions[android.Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

        if (audioGranted && cameraGranted && pendingCallPeerNxId.isNotBlank()) {
            val app = context.applicationContext as? NexaApplication
            app?.callManager?.startCall(peerNxId = pendingCallPeerNxId, isVideo = pendingCallIsVideo)
        } else {
            coroutineScope.launch {
                snackbarHostState.showSnackbar("Call permissions are required to place a call.")
            }
        }
    }

    val initiateCall: (String, Boolean) -> Unit = { targetNxId, isVideo ->
        if (targetNxId.isNotBlank()) {
            val audioGranted = ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            val cameraGranted = !isVideo || ContextCompat.checkSelfPermission(context, android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

            if (audioGranted && cameraGranted) {
                val app = context.applicationContext as? NexaApplication
                app?.callManager?.startCall(peerNxId = targetNxId, isVideo = isVideo)
            } else {
                pendingCallIsVideo = isVideo
                pendingCallPeerNxId = targetNxId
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
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NexaFloatingBottomNavigation(
                currentDestination = BottomNavDestination.CALLS,
                missedCallsCount = 0,
                userProfilePhotoUri = activeProfile?.avatarUrl,
                userDisplayName = activeProfile?.fullName ?: "",
                showPlusButton = true,
                isPlusMenuOpen = showNewCallDialog,
                onTogglePlusMenu = { showNewCallDialog = !showNewCallDialog },
                onNavigateHome = onNavigateHome,
                onNavigateCalls = { /* already on calls */ },
                onNavigateProfile = onNavigateProfile
            )
        },
        modifier = modifier.fillMaxSize()
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // --- TOP HEADER ---
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Calls",
                        style = MaterialTheme.typography.headlineMedium.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 26.sp,
                            letterSpacing = 0.5.sp
                        ),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(top = 2.dp)
                    ) {
                        Text(
                            text = "🔒",
                            fontSize = 11.sp,
                            modifier = Modifier.padding(end = 4.dp)
                        )
                        Text(
                            text = "End-to-End Encrypted",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                // Top-right 3-dots overflow menu
                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_nexa_more_vert),
                            contentDescription = "Calls Options",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        shape = RoundedCornerShape(20.dp),
                        containerColor = Color(0xFF16191E),
                        modifier = Modifier.border(
                            width = 1.dp,
                            color = Color.White.copy(alpha = 0.10f),
                            shape = RoundedCornerShape(20.dp)
                        )
                    ) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "Clear Call Log",
                                    color = MaterialTheme.colorScheme.error,
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 14.sp
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_nexa_delete),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(20.dp)
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                showClearConfirmation = true
                            }
                        )
                    }
                }
            }

            // --- FILTER CHIPS ROW ---
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(CallFilter.values()) { filter ->
                    val isSelected = selectedFilter == filter
                    val chipBg = if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.18f) else Color(0xFF16191E)
                    val chipBorder = if (isSelected) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.08f)
                    val textColor = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant

                    val filterLabel = when (filter) {
                        CallFilter.ALL -> "All"
                        CallFilter.MISSED -> "Missed"
                        CallFilter.VOICE -> "Voice"
                        CallFilter.VIDEO -> "Video"
                    }

                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .border(1.dp, chipBorder, RoundedCornerShape(16.dp))
                            .background(chipBg)
                            .combinedClickable(
                                onClick = { viewModel.setFilter(filter) }
                            )
                            .padding(horizontal = 16.dp, vertical = 7.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = filterLabel,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                fontSize = 13.sp
                            ),
                            color = textColor
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // --- CALLS LIST / EMPTY STATE ---
            if (calls.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 32.dp),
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
                                .background(Color(0xFF16191E))
                                .border(1.dp, Color.White.copy(alpha = 0.08f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_nexa_phone_call),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.8f),
                                modifier = Modifier.size(34.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = if (selectedFilter == CallFilter.MISSED) "No Missed Calls" else "No Recent Calls",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 17.sp
                            ),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Your end-to-end encrypted 1-to-1 voice and video calls will appear here.",
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 13.sp,
                                lineHeight = 18.sp
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(calls, key = { it.callId }) { call ->
                        val peerPresence = presenceMap[call.peerNxId]
                        val isViewerInContacts = contactNxIds.contains(call.peerNxId)
                        val presenceUi = remember(peerPresence, call.displayName, myNxId, isViewerInContacts) {
                            if (peerPresence != null) {
                                PresencePolicyEvaluator.evaluatePeerPresence(
                                    actualOnline = peerPresence.isOnline,
                                    isTyping = peerPresence.isTyping,
                                    showOnlineStatus = peerPresence.showOnlineStatus,
                                    onlinePrivacyMode = peerPresence.onlinePrivacyMode,
                                    viewerNxId = myNxId,
                                    isViewerInContacts = isViewerInContacts,
                                    selectedAllowedNxIds = peerPresence.allowedViewerNxIds,
                                    offlineMode = peerPresence.offlineMode,
                                    peerDisplayName = call.displayName
                                )
                            } else {
                                PeerPresenceUiState.OFFLINE
                            }
                        }

                        CallRowItem(
                            call = call,
                            isPeerOnline = presenceUi.isGreenDotVisible,
                            isPeerTyping = presenceUi.isTyping,
                            onAvatarClick = { popoverCallItem = call },
                            onRowClick = { initiateCall(call.peerNxId, call.isVideo) },
                            onRowLongClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                contextMenuCallItem = call
                            },
                            onCallbackClick = { initiateCall(call.peerNxId, call.isVideo) }
                        )
                    }
                    // Bottom spacing so FAB does not overlap last item
                    item {
                        Spacer(modifier = Modifier.height(80.dp))
                    }
                }
            }
        }
    }

    // --- CLEAR CALL LOG CONFIRMATION DIALOG ---
    if (showClearConfirmation) {
        AlertDialog(
            onDismissRequest = { showClearConfirmation = false },
            title = {
                Text(
                    text = "Clear Call Log?",
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            },
            text = {
                Text(
                    text = "Are you sure you want to clear your entire call history? This cannot be undone.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearConfirmation = false
                        viewModel.clearCallLog()
                    }
                ) {
                    Text(
                        text = "Clear",
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirmation = false }) {
                    Text("Cancel", color = MaterialTheme.colorScheme.onSurface)
                }
            },
            containerColor = Color(0xFF16191E),
            shape = RoundedCornerShape(20.dp)
        )
    }

    // --- QUICK CONTACT AVATAR POPOVER ---
    popoverCallItem?.let { item ->
        val popoverPeerPresence = presenceMap[item.peerNxId]
        val isViewerInContacts = contactNxIds.contains(item.peerNxId)
        val popoverPresenceUi = remember(popoverPeerPresence, item, myNxId, isViewerInContacts) {
            if (popoverPeerPresence != null) {
                com.nexa.app.core.presence.PresencePolicyEvaluator.evaluatePeerPresence(
                    actualOnline = popoverPeerPresence.isOnline,
                    isTyping = popoverPeerPresence.isTyping,
                    showOnlineStatus = popoverPeerPresence.showOnlineStatus,
                    onlinePrivacyMode = popoverPeerPresence.onlinePrivacyMode,
                    viewerNxId = myNxId,
                    isViewerInContacts = isViewerInContacts,
                    selectedAllowedNxIds = popoverPeerPresence.allowedViewerNxIds,
                    offlineMode = popoverPeerPresence.offlineMode,
                    peerDisplayName = item.displayName
                )
            } else {
                com.nexa.app.core.presence.PeerPresenceUiState.OFFLINE
            }
        }

        QuickContactAvatarPopover(
            contactName = item.displayName,
            avatarUrl = item.avatarUrl,
            deviceContactPhotoUri = item.deviceContactPhotoUri,
            isGroup = false,
            isPeerOnline = popoverPresenceUi.isGreenDotVisible,
            isPeerTyping = popoverPresenceUi.isTyping,
            onDismiss = { popoverCallItem = null },
            onPhotoClick = {
                popoverCallItem = null
                fullScreenCallItem = item
            },
            onOpenChat = {
                popoverCallItem = null
                onOpenChat(item.peerNxId)
            },
            onVoiceCall = {
                popoverCallItem = null
                pendingCallConfirmItem = item
            },
            onViewContact = {
                popoverCallItem = null
                onViewContact(item.peerNxId)
            }
        )
    }

    pendingCallConfirmItem?.let { target ->
        StartCallServiceDialog(
            contactName = target.displayName,
            onVoiceCall = { initiateCall(target.peerNxId, false) },
            onVideoCall = { initiateCall(target.peerNxId, true) },
            onDismiss = { pendingCallConfirmItem = null }
        )
    }

    fullScreenCallItem?.let { target ->
        FullScreenProfilePhotoViewerDialog(
            imageModel = target.avatarUrl?.takeIf { it.isNotBlank() }
                ?: target.deviceContactPhotoUri?.takeIf { it.isNotBlank() },
            contactName = target.displayName,
            isGroup = false,
            subtitleCaption = target.peerNxId,
            onDismiss = { fullScreenCallItem = null },
            onOpenChat = {
                fullScreenCallItem = null
                onOpenChat(target.peerNxId)
            },
            onVoiceCall = {
                fullScreenCallItem = null
                initiateCall(target.peerNxId, false)
            },
            onVideoCall = {
                fullScreenCallItem = null
                initiateCall(target.peerNxId, true)
            },
            onViewContact = {
                fullScreenCallItem = null
                onViewContact(target.peerNxId)
            }
        )
    }

    // --- LONG-PRESS CONTEXT MENU DIALOG ---
    contextMenuCallItem?.let { item ->
        Dialog(onDismissRequest = { contextMenuCallItem = null }) {
            NexaGlassSurface(
                modifier = Modifier
                    .fillMaxWidth(0.92f)
                    .clip(RoundedCornerShape(24.dp)),
                shape = RoundedCornerShape(24.dp),
                surfaceColor = Color(0xFF16191E),
                borderColor = Color.White.copy(alpha = 0.12f)
            ) {
                Column(
                    modifier = Modifier.padding(vertical = 12.dp, horizontal = 8.dp)
                ) {
                    // Header with contact name
                    Text(
                        text = item.displayName,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )

                    // Call Back Option
                    ContextMenuItem(
                        iconRes = if (item.isVideo) R.drawable.ic_nexa_video else R.drawable.ic_nexa_phone_call,
                        label = if (item.isVideo) "Video Call Back" else "Voice Call Back",
                        iconTint = MaterialTheme.colorScheme.primary,
                        onClick = {
                            contextMenuCallItem = null
                            initiateCall(item.peerNxId, item.isVideo)
                        }
                    )

                    // Message Option
                    ContextMenuItem(
                        iconRes = R.drawable.ic_nexa_messages_square,
                        label = "Message",
                        onClick = {
                            contextMenuCallItem = null
                            onOpenChat(item.peerNxId)
                        }
                    )

                    // View Contact Option
                    ContextMenuItem(
                        iconRes = R.drawable.ic_nexa_info,
                        label = "View Contact",
                        onClick = {
                            contextMenuCallItem = null
                            onViewContact(item.peerNxId)
                        }
                    )

                    // Delete Entry Option
                    ContextMenuItem(
                        iconRes = R.drawable.ic_nexa_delete,
                        label = "Delete Entry",
                        iconTint = MaterialTheme.colorScheme.error,
                        textColor = MaterialTheme.colorScheme.error,
                        onClick = {
                            contextMenuCallItem = null
                            viewModel.deleteCall(item.callId)
                        }
                    )
                }
            }
        }
    }

    // --- NEW CALL DIALOG ---
    if (showNewCallDialog) {
        NewCallDialog(
            contacts = contactsList,
            presenceMap = presenceMap,
            myNxId = myNxId,
            contactNxIds = contactNxIds,
            onDismiss = { showNewCallDialog = false },
            onStartCall = { targetNxId, isVideo ->
                showNewCallDialog = false
                initiateCall(targetNxId, isVideo)
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CallRowItem(
    call: CallUiItem,
    isPeerOnline: Boolean,
    isPeerTyping: Boolean,
    onAvatarClick: () -> Unit,
    onRowClick: () -> Unit,
    onRowLongClick: () -> Unit,
    onCallbackClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    NexaGlassSurface(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .combinedClickable(
                onClick = onRowClick,
                onLongClick = onRowLongClick
            ),
        shape = RoundedCornerShape(20.dp),
        surfaceColor = Color(0xFF16191E),
        borderColor = if (call.status == CallHistoryStatus.MISSED) {
            Color(0xFFEF4444).copy(alpha = 0.25f)
        } else {
            Color.White.copy(alpha = 0.08f)
        },
        elevation = 3.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Peer Avatar with tap to open QuickContactAvatarPopover + Live Presence Indicator
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clickable(onClick = onAvatarClick)
            ) {
                NexaAvatar(
                    nexaAvatarUrl = call.avatarUrl,
                    deviceContactPhotoUri = call.deviceContactPhotoUri,
                    displayName = call.displayName,
                    size = 46.dp
                )
                PresenceAvatarBadge(
                    isGreenDotVisible = isPeerOnline,
                    isTyping = isPeerTyping,
                    size = 12.dp,
                    cutoutBorderWidth = 2.dp,
                    cutoutColor = Color(0xFF16191E),
                    modifier = Modifier.align(Alignment.BottomEnd)
                )
            }

            Spacer(modifier = Modifier.width(14.dp))

            // Center Details: Name + E2EE Badge + Direction/Status Badge + Duration + Timestamp
            Column(
                modifier = Modifier.weight(1f)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = call.displayName,
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 15.sp
                        ),
                        color = if (call.status == CallHistoryStatus.MISSED) {
                            Color(0xFFEF4444)
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )

                    Spacer(modifier = Modifier.width(6.dp))

                    // Subtle E2EE Pill
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                            .padding(horizontal = 5.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = "🔒 E2EE",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Call Direction & Status Icon + Badge
                    val (directionIconRes, directionTint, directionLabel) = when {
                        call.status == CallHistoryStatus.MISSED -> Triple(
                            R.drawable.ic_nexa_phone_missed,
                            Color(0xFFEF4444),
                            "Missed"
                        )
                        call.direction == CallDirection.INCOMING -> Triple(
                            R.drawable.ic_nexa_call_incoming,
                            Color(0xFF34D399),
                            "Incoming"
                        )
                        else -> Triple(
                            R.drawable.ic_nexa_call_outgoing,
                            Color(0xFF38BDF8),
                            "Outgoing"
                        )
                    }

                    Icon(
                        painter = painterResource(id = directionIconRes),
                        contentDescription = directionLabel,
                        tint = directionTint,
                        modifier = Modifier.size(13.dp)
                    )

                    Spacer(modifier = Modifier.width(4.dp))

                    Text(
                        text = directionLabel,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = directionTint
                    )

                    if (call.status != CallHistoryStatus.MISSED) {
                        Text(
                            text = " · ${call.durationText}",
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Text(
                        text = " · ${call.formattedTimestamp}",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            // Right side: One-tap direct 1-to-1 callback button
            IconButton(
                onClick = onCallbackClick,
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF20252D))
                    .border(1.dp, Color.White.copy(alpha = 0.10f), CircleShape)
            ) {
                Icon(
                    painter = painterResource(
                        id = if (call.isVideo) R.drawable.ic_nexa_video else R.drawable.ic_nexa_phone_call
                    ),
                    contentDescription = if (call.isVideo) "Video Call Back" else "Voice Call Back",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun ContextMenuItem(
    iconRes: Int,
    label: String,
    iconTint: Color = MaterialTheme.colorScheme.onSurface,
    textColor: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painter = painterResource(id = iconRes),
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.width(14.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontWeight = FontWeight.Medium,
                fontSize = 14.sp
            ),
            color = textColor
        )
    }
}

@Composable
private fun NewCallDialog(
    contacts: List<ContactEntity>,
    presenceMap: Map<String, com.nexa.app.core.presence.PeerPresenceRecord>,
    myNxId: String,
    contactNxIds: Set<String>,
    onDismiss: () -> Unit,
    onStartCall: (peerNxId: String, isVideo: Boolean) -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    val filteredContacts = remember(contacts, searchQuery) {
        if (searchQuery.isBlank()) contacts
        else contacts.filter {
            it.effectiveDisplayName.contains(searchQuery, ignoreCase = true) ||
                it.displayName.contains(searchQuery, ignoreCase = true) ||
                it.nxId.contains(searchQuery, ignoreCase = true) ||
                (it.phoneNumber?.contains(searchQuery, ignoreCase = true) == true)
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        NexaGlassSurface(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .clip(RoundedCornerShape(24.dp)),
            shape = RoundedCornerShape(24.dp),
            surfaceColor = Color(0xFF16191E),
            borderColor = Color.White.copy(alpha = 0.12f),
            elevation = 16.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "New 1-to-1 Call",
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 18.sp
                            ),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "🔒 End-to-End Encrypted",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_nexa_close),
                            contentDescription = "Close",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Search or Direct NX-ID input
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = {
                        Text(
                            text = "Search contact or enter NX-ID...",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                        )
                    },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = Color.White.copy(alpha = 0.12f),
                        focusedTextColor = MaterialTheme.colorScheme.onSurface,
                        unfocusedTextColor = MaterialTheme.colorScheme.onSurface
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(12.dp))

                // If user typed an NX-ID directly that isn't in contacts
                if (searchQuery.isNotBlank() && filteredContacts.none { it.nxId.equals(searchQuery.trim(), ignoreCase = true) }) {
                    val directNxId = searchQuery.trim()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Direct: $directNxId",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "1-to-1 WebRTC Direct Call",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            IconButton(
                                onClick = { onStartCall(directNxId, false) },
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF20242B))
                            ) {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_nexa_phone_call),
                                    contentDescription = "Voice Call",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            IconButton(
                                onClick = { onStartCall(directNxId, true) },
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF20242B))
                            ) {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_nexa_video),
                                    contentDescription = "Video Call",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }

                // Contact list
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 300.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (filteredContacts.isEmpty() && searchQuery.isBlank()) {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "No contacts found",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                    fontSize = 13.sp
                                )
                            }
                        }
                    } else {
                        items(filteredContacts, key = { it.nxId }) { contact ->
                            val peerPresence = presenceMap[contact.nxId]
                            val isViewerInContacts = contactNxIds.contains(contact.nxId)
                            val presenceUi = remember(peerPresence, contact.effectiveDisplayName, myNxId, isViewerInContacts) {
                                if (peerPresence != null) {
                                    PresencePolicyEvaluator.evaluatePeerPresence(
                                        actualOnline = peerPresence.isOnline,
                                        isTyping = peerPresence.isTyping,
                                        showOnlineStatus = peerPresence.showOnlineStatus,
                                        onlinePrivacyMode = peerPresence.onlinePrivacyMode,
                                        viewerNxId = myNxId,
                                        isViewerInContacts = isViewerInContacts,
                                        selectedAllowedNxIds = peerPresence.allowedViewerNxIds,
                                        offlineMode = peerPresence.offlineMode,
                                        peerDisplayName = contact.effectiveDisplayName
                                    )
                                } else {
                                    PeerPresenceUiState.OFFLINE
                                }
                            }
                            val isOnline = presenceUi.isGreenDotVisible
                            val isTyping = presenceUi.isTyping

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { onStartCall(contact.nxId, false) }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(modifier = Modifier.size(40.dp)) {
                                    NexaAvatar(
                                        nexaAvatarUrl = contact.effectiveAvatarUrl,
                                        deviceContactPhotoUri = contact.deviceContactPhotoUri,
                                        displayName = contact.effectiveDisplayName,
                                        size = 40.dp
                                    )
                                    PresenceAvatarBadge(
                                        isGreenDotVisible = isOnline,
                                        isTyping = isTyping,
                                        size = 10.dp,
                                        cutoutBorderWidth = 1.5.dp,
                                        cutoutColor = Color(0xFF16191E),
                                        modifier = Modifier.align(Alignment.BottomEnd)
                                    )
                                }

                                Spacer(modifier = Modifier.width(12.dp))

                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = contact.effectiveDisplayName,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = presenceUi.statusText,
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                        color = if (isOnline || isTyping) Color(0xFF34D399) else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                    )
                                }

                                IconButton(
                                    onClick = { onStartCall(contact.nxId, false) },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        painter = painterResource(id = R.drawable.ic_nexa_phone_call),
                                        contentDescription = "Voice Call",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }

                                IconButton(
                                    onClick = { onStartCall(contact.nxId, true) },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        painter = painterResource(id = R.drawable.ic_nexa_video),
                                        contentDescription = "Video Call",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
