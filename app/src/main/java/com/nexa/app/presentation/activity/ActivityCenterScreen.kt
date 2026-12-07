package com.nexa.app.presentation.activity

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.nexa.app.R
import com.nexa.app.data.local.entity.ActivityActionState
import com.nexa.app.data.local.entity.ActivityCategory
import com.nexa.app.data.local.entity.ActivitySubType
import com.nexa.app.presentation.common.avatar.NexaAvatar
import com.nexa.app.presentation.common.glass.NexaGlassSurface
import kotlinx.coroutines.launch

@Composable
fun ActivityCenterScreen(
    viewModel: ActivityCenterViewModel,
    onNavigateBack: () -> Unit,
    onOpenChat: (peerNxId: String) -> Unit = {},
    onOpenGroupChat: (groupId: String) -> Unit = {},
    onViewContact: (peerNxId: String) -> Unit = {},
    onVoiceCall: (peerNxId: String) -> Unit = {},
    onVideoCall: (peerNxId: String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val selectedTab by viewModel.selectedFilterTab.collectAsState()
    val subFilter by viewModel.selectedRequestSubFilter.collectAsState()
    val counts by viewModel.categoryCounts.collectAsState()
    val items by viewModel.classifiedItems.collectAsState()
    val contactUiState by viewModel.contactViewModel.uiState.collectAsState()

    var menuExpanded by remember { mutableStateOf(false) }
    var selectedGhostDetailItem by remember { mutableStateOf<ActivityItemUiModel?>(null) }
    var pendingCancelOutgoingItem by remember { mutableStateOf<ActivityItemUiModel?>(null) }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background,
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
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    Column {
                        Text(
                            text = "Activity & Requests",
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 20.sp
                            ),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (counts.totalUnreadCount > 0) {
                            Text(
                                text = "${counts.totalUnreadCount} unread alerts",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 11.sp
                                ),
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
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
                            contentDescription = "Options",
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
                                    text = "Mark all as read",
                                    color = Color.White,
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 14.sp
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_nexa_mark_read),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                viewModel.markAllAsRead()
                                coroutineScope.launch {
                                    snackbarHostState.showSnackbar("All activity marked as read")
                                }
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "Clear read history",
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
                                    modifier = Modifier.size(18.dp)
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                viewModel.clearReadHistory()
                                coroutineScope.launch {
                                    snackbarHostState.showSnackbar("Cleared read notifications history")
                                }
                            }
                        )
                    }
                }
            }

            // --- PRIMARY HORIZONTAL CLASSIFIED GLASS FILTER CHIPS ---
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item {
                    GlassFilterChip(
                        label = "All (${counts.allCount})",
                        isSelected = selectedTab == ActivityFilterTab.ALL,
                        onClick = { viewModel.selectFilterTab(ActivityFilterTab.ALL) }
                    )
                }
                item {
                    GlassFilterChip(
                        label = "Requests (${counts.requestsCount})",
                        isSelected = selectedTab == ActivityFilterTab.REQUESTS,
                        onClick = { viewModel.selectFilterTab(ActivityFilterTab.REQUESTS) }
                    )
                }
                item {
                    GlassFilterChip(
                        label = "Groups (${counts.groupsCount})",
                        isSelected = selectedTab == ActivityFilterTab.GROUPS,
                        onClick = { viewModel.selectFilterTab(ActivityFilterTab.GROUPS) }
                    )
                }
                item {
                    GlassFilterChip(
                        label = "Privacy & Ghost (${counts.privacyGhostCount})",
                        isSelected = selectedTab == ActivityFilterTab.PRIVACY_GHOST,
                        onClick = { viewModel.selectFilterTab(ActivityFilterTab.PRIVACY_GHOST) }
                    )
                }
                item {
                    GlassFilterChip(
                        label = "Files & Security (${counts.filesSecurityCount})",
                        isSelected = selectedTab == ActivityFilterTab.FILES_SECURITY,
                        onClick = { viewModel.selectFilterTab(ActivityFilterTab.FILES_SECURITY) }
                    )
                }
                item {
                    GlassFilterChip(
                        label = "Calls (${counts.callsCount})",
                        isSelected = selectedTab == ActivityFilterTab.CALLS,
                        onClick = { viewModel.selectFilterTab(ActivityFilterTab.CALLS) }
                    )
                }
            }

            // --- SECONDARY TWO-SEGMENT SUB-FILTER TOGGLE (INCOMING / OUTGOING) ---
            if (selectedTab == ActivityFilterTab.REQUESTS) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.Center
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color(0xFF16191E))
                            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(20.dp))
                            .padding(3.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // Incoming Pill
                            val isIncoming = subFilter == RequestSubFilter.INCOMING
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(
                                        if (isIncoming) MaterialTheme.colorScheme.primary.copy(alpha = 0.22f) else Color.Transparent
                                    )
                                    .border(
                                        width = if (isIncoming) 1.dp else 0.dp,
                                        color = if (isIncoming) MaterialTheme.colorScheme.primary else Color.Transparent,
                                        shape = RoundedCornerShape(16.dp)
                                    )
                                    .clickable { viewModel.selectRequestSubFilter(RequestSubFilter.INCOMING) }
                                    .padding(horizontal = 20.dp, vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "Incoming (${counts.incomingRequestsCount})",
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontWeight = if (isIncoming) FontWeight.Bold else FontWeight.Medium,
                                        fontSize = 13.sp
                                    ),
                                    color = if (isIncoming) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            // Outgoing Pill
                            val isOutgoing = subFilter == RequestSubFilter.OUTGOING
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(
                                        if (isOutgoing) MaterialTheme.colorScheme.primary.copy(alpha = 0.22f) else Color.Transparent
                                    )
                                    .border(
                                        width = if (isOutgoing) 1.dp else 0.dp,
                                        color = if (isOutgoing) MaterialTheme.colorScheme.primary else Color.Transparent,
                                        shape = RoundedCornerShape(16.dp)
                                    )
                                    .clickable { viewModel.selectRequestSubFilter(RequestSubFilter.OUTGOING) }
                                    .padding(horizontal = 20.dp, vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "Outgoing (${counts.outgoingRequestsCount})",
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontWeight = if (isOutgoing) FontWeight.Bold else FontWeight.Medium,
                                        fontSize = 13.sp
                                    ),
                                    color = if (isOutgoing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            // --- LOADING & ERROR STATES ---
            if (contactUiState.isLoadingIncomingRequests && items.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                }
            } else if (items.isEmpty()) {
                // Empty state card
                EmptyActivityState(selectedTab = selectedTab, subFilter = subFilter)
            } else {
                // Group items by date separators
                val groupedByDate = items.groupBy { it.dateGroupHeader }

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    groupedByDate.forEach { (dateHeader, dateItems) ->
                        // Date Separator Pill
                        item(key = "header_$dateHeader") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 6.dp),
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(Color(0xFF16191E))
                                        .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(12.dp))
                                        .padding(horizontal = 12.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = dateHeader,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = FontWeight.Bold,
                                            letterSpacing = 1.sp,
                                            fontSize = 10.sp
                                        ),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }

                        // Notification Cards
                        items(dateItems, key = { it.id }) { item ->
                            ActivityNotificationCard(
                                item = item,
                                onCardClick = {
                                    viewModel.markItemRead(item.id)
                                    when (item.category) {
                                        ActivityCategory.REQUESTS -> {
                                            if (item.peerNxId != null) onViewContact(item.peerNxId)
                                        }
                                        ActivityCategory.GROUPS -> {
                                            if (item.groupId != null) onOpenGroupChat(item.groupId)
                                        }
                                        ActivityCategory.PRIVACY_GHOST -> {
                                            selectedGhostDetailItem = item
                                        }
                                        ActivityCategory.FILES_SECURITY -> {
                                            if (item.peerNxId != null) onOpenChat(item.peerNxId)
                                        }
                                        ActivityCategory.CALLS -> {
                                            if (item.peerNxId != null) onVoiceCall(item.peerNxId)
                                        }
                                    }
                                },
                                onAcceptRequest = {
                                    viewModel.acceptIncomingRequest(item)
                                },
                                onDeclineRequest = {
                                    viewModel.declineIncomingRequest(item)
                                },
                                onCancelOutgoing = {
                                    pendingCancelOutgoingItem = item
                                },
                                onViewGhostDetails = {
                                    viewModel.markItemRead(item.id)
                                    selectedGhostDetailItem = item
                                },
                                onViewChat = {
                                    viewModel.markItemRead(item.id)
                                    if (item.peerNxId != null) onOpenChat(item.peerNxId)
                                },
                                onViewContact = {
                                    viewModel.markItemRead(item.id)
                                    if (item.peerNxId != null) onViewContact(item.peerNxId)
                                },
                                onViewPendingGroup = {
                                    viewModel.markItemRead(item.id)
                                    if (item.groupId != null) onOpenGroupChat(item.groupId)
                                },
                                onCallback = { isVideo ->
                                    viewModel.markItemRead(item.id)
                                    if (item.peerNxId != null) {
                                        if (isVideo) onVideoCall(item.peerNxId) else onVoiceCall(item.peerNxId)
                                    }
                                }
                            )
                        }
                    }

                    // Bottom spacing
                    item {
                        Spacer(modifier = Modifier.height(24.dp))
                    }
                }
            }
        }
    }

    // --- CANCEL OUTGOING REQUEST CONFIRMATION DIALOG ---
    pendingCancelOutgoingItem?.let { targetItem ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { pendingCancelOutgoingItem = null },
            containerColor = Color(0xFF141820),
            title = {
                Text(
                    text = "Cancel Request?",
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "Are you really sure you want to cancel your request to ${targetItem.title}?",
                    color = Color(0xFFC8D1DE)
                )
            },
            confirmButton = {
                androidx.compose.material3.Button(
                    onClick = {
                        viewModel.cancelOutgoingRequest(targetItem)
                        pendingCancelOutgoingItem = null
                    },
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = Color.White
                    )
                ) {
                    Text("Yes, Cancel Request", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = { pendingCancelOutgoingItem = null }
                ) {
                    Text("No, Keep Request", color = Color(0xFFB0BAC9))
                }
            }
        )
    }

    // --- GHOST CHAT PRIVACY DETAIL MODAL ---
    selectedGhostDetailItem?.let { ghostItem ->
        Dialog(onDismissRequest = { selectedGhostDetailItem = null }) {
            NexaGlassSurface(
                modifier = Modifier
                    .fillMaxWidth(0.92f)
                    .clip(RoundedCornerShape(24.dp)),
                shape = RoundedCornerShape(24.dp),
                surfaceColor = Color(0xFF16191E),
                borderColor = Color.White.copy(alpha = 0.12f)
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .size(54.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.18f))
                            .border(1.dp, MaterialTheme.colorScheme.primary, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("📸", fontSize = 24.sp)
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    Text(
                        text = "Screenshot Activity Alert",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    Spacer(modifier = Modifier.height(6.dp))

                    Text(
                        text = ghostItem.body,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    // Zero-Knowledge notice
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF10141C))
                            .border(1.dp, Color.White.copy(alpha = 0.06f), RoundedCornerShape(12.dp))
                            .padding(12.dp)
                    ) {
                        Text(
                            text = "🔒 Zero-Knowledge Privacy: Only the screenshot event metadata is recorded. Message contents and media remain ephemeral and are never persisted.",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, lineHeight = 15.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                        )
                    }

                    Spacer(modifier = Modifier.height(18.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        // Dismiss
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFF22262E))
                                .clickable { selectedGhostDetailItem = null }
                                .padding(vertical = 11.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("Dismiss", color = Color.White, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                        }

                        // Open Chat
                        if (ghostItem.peerNxId != null) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.primary)
                                    .clickable {
                                        val peer = ghostItem.peerNxId
                                        selectedGhostDetailItem = null
                                        onOpenChat(peer)
                                    }
                                    .padding(vertical = 11.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text("Open Chat", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GlassFilterChip(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    val chipBg = if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.18f) else Color(0xFF16191E)
    val chipBorder = if (isSelected) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.08f)
    val textColor = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant

    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .border(1.dp, chipBorder, RoundedCornerShape(16.dp))
            .background(chipBg)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                fontSize = 13.sp
            ),
            color = textColor
        )
    }
}

@Composable
private fun ActivityNotificationCard(
    item: ActivityItemUiModel,
    onCardClick: () -> Unit,
    onAcceptRequest: () -> Unit,
    onDeclineRequest: () -> Unit,
    onCancelOutgoing: () -> Unit,
    onViewGhostDetails: () -> Unit,
    onViewChat: () -> Unit,
    onViewContact: () -> Unit,
    onViewPendingGroup: () -> Unit,
    onCallback: (isVideo: Boolean) -> Unit
) {
    val isUnreadOrPending = !item.isRead || item.actionState == com.nexa.app.data.local.entity.ActivityActionState.PENDING
    val cardBorder = if (isUnreadOrPending) MaterialTheme.colorScheme.primary.copy(alpha = 0.35f) else Color.White.copy(alpha = 0.08f)
    val cardBg = if (isUnreadOrPending) Color(0xFF181C22) else Color(0xFF14171C)

    val eyebrowText = when (item.subType) {
        ActivitySubType.INCOMING_REQUEST -> "INCOMING REQUEST"
        ActivitySubType.OUTGOING_REQUEST -> "OUTGOING REQUEST"
        ActivitySubType.FOLLOW_CREATED -> "NEW FOLLOWER"
        ActivitySubType.FOLLOW_REQUEST_RECEIVED -> "FOLLOW REQUEST"
        ActivitySubType.FOLLOW_REQUEST_ACCEPTED -> "FOLLOW ACCEPTED"
        ActivitySubType.CONNECTION_ACCEPTED -> "✓ REQUEST ACCEPTED"
        ActivitySubType.GHOST_SCREENSHOT -> "PRIVACY & GHOST ALERT"
        ActivitySubType.NORMAL_SCREENSHOT -> "SCREENSHOT ALERT"
        ActivitySubType.VISIBILITY_GRANT -> "CONTACT PRIVACY UPDATE"
        ActivitySubType.GROUP_INVITE -> "GROUPS ALERT"
        ActivitySubType.GROUP_ADDED -> "GROUPS ALERT"
        ActivitySubType.ADMIN_UPDATE -> "GROUPS ALERT"
        ActivitySubType.HISTORY_SYNC -> "GROUPS ALERT"
        ActivitySubType.FILE_TRANSFER -> "FILE & SECURITY ALERT"
        ActivitySubType.SECURITY_SCAN -> "SECURITY SCAN VERIFIED"
        ActivitySubType.SECURITY_WARNING -> "SECURITY ALERT"
        ActivitySubType.MISSED_CALL -> "MISSED CALL"
    }

    val categoryBadgeLabel = when (item.category) {
        ActivityCategory.REQUESTS -> "Requests"
        ActivityCategory.GROUPS -> "Groups"
        ActivityCategory.PRIVACY_GHOST -> "Privacy & Ghost"
        ActivityCategory.FILES_SECURITY -> "Files & Security"
        ActivityCategory.CALLS -> "Calls"
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .border(1.dp, cardBorder, RoundedCornerShape(18.dp))
            .background(cardBg)
            .clickable(onClick = onCardClick)
            .padding(14.dp)
    ) {
        Column {
            // Eyebrow + Time Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = eyebrowText,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                        letterSpacing = 1.sp
                    ),
                    color = if (isUnreadOrPending) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                )

                Text(
                    text = item.formattedTime,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Avatar + Title + Body Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Category or User Avatar
                if (item.category == ActivityCategory.REQUESTS) {
                    NexaAvatar(
                        nexaAvatarUrl = item.avatarUrl,
                        deviceContactPhotoUri = null,
                        displayName = item.title,
                        size = 42.dp
                    )
                } else {
                    val iconRes = when (item.category) {
                        ActivityCategory.GROUPS -> R.drawable.ic_nexa_groups
                        ActivityCategory.PRIVACY_GHOST -> R.drawable.ic_nexa_ghost
                        ActivityCategory.FILES_SECURITY -> R.drawable.ic_nexa_shield
                        ActivityCategory.CALLS -> R.drawable.ic_nexa_phone_missed
                        else -> R.drawable.ic_nexa_bell
                    }
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF1E222A))
                            .border(1.dp, Color.White.copy(alpha = 0.08f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(id = iconRes),
                            contentDescription = null,
                            tint = if (item.category == ActivityCategory.CALLS) Color(0xFFEF4444) else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val peerIdLabel = item.peerNxId?.takeIf {
                        item.category == ActivityCategory.REQUESTS &&
                            it.isNotBlank() &&
                            !it.equals(item.title, ignoreCase = true)
                    }
                    if (peerIdLabel != null) {
                        Text(
                            text = peerIdLabel,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp
                            ),
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                            maxLines = 1
                        )
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = item.body,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Bottom Actions & Category Pill
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Category Pill Badge
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF1A1E26))
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = categoryBadgeLabel,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                    )
                }

                // Contextual Action Buttons
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    when (item.subType) {
                        ActivitySubType.FOLLOW_REQUEST_RECEIVED -> {
                            if (item.actionState == ActivityActionState.PENDING) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color(0xFF262A34))
                                        .clickable(onClick = onDeclineRequest)
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text("Reject", color = MaterialTheme.colorScheme.error, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(MaterialTheme.colorScheme.primary)
                                        .clickable(onClick = onAcceptRequest)
                                        .padding(horizontal = 14.dp, vertical = 6.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text("Accept", color = Color.Black, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            } else {
                                Text(
                                    text = if (item.actionState == ActivityActionState.ACCEPTED) "✓ Approved" else "Declined",
                                    color = if (item.actionState == ActivityActionState.ACCEPTED) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                        ActivitySubType.CONNECTION_ACCEPTED -> {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.primary)
                                    .clickable(onClick = onViewChat)
                                    .padding(horizontal = 14.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "💬 Message",
                                    color = Color.Black,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        ActivitySubType.FOLLOW_CREATED, ActivitySubType.FOLLOW_REQUEST_ACCEPTED -> {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFF262A34))
                                    .clickable(onClick = onViewContact)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text("View Profile", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                        ActivitySubType.INCOMING_REQUEST -> {
                            // Decline Button
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFF262A34))
                                    .clickable(onClick = onDeclineRequest)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Decline", color = MaterialTheme.colorScheme.error, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                }
                            }

                            // Accept Button
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.primary)
                                    .clickable(onClick = onAcceptRequest)
                                    .padding(horizontal = 14.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = null,
                                        tint = Color.Black,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Accept", color = Color.Black, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        ActivitySubType.OUTGOING_REQUEST -> {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFFF59E0B).copy(alpha = 0.14f))
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text("⏳ Request Sent", color = Color(0xFFF59E0B), fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFF262A34))
                                    .clickable(onClick = onCancelOutgoing)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text("Cancel", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                        ActivitySubType.GHOST_SCREENSHOT, ActivitySubType.NORMAL_SCREENSHOT -> {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFF262A34))
                                    .clickable(onClick = onViewGhostDetails)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text("👁️ View Details", color = MaterialTheme.colorScheme.primary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        ActivitySubType.GROUP_INVITE, ActivitySubType.GROUP_ADDED, ActivitySubType.ADMIN_UPDATE, ActivitySubType.HISTORY_SYNC -> {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.2f))
                                    .clickable(onClick = onViewPendingGroup)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text("View Group", color = MaterialTheme.colorScheme.primary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        ActivitySubType.FILE_TRANSFER -> {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.primary)
                                    .clickable(onClick = onViewChat)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text("Accept", color = Color.Black, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        ActivitySubType.SECURITY_SCAN, ActivitySubType.SECURITY_WARNING -> {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFF1E2A24))
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text("✓ Verified", color = MaterialTheme.colorScheme.primary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        ActivitySubType.MISSED_CALL -> {
                            val isVideo = item.metadataJson?.contains(""""is_video":true""") == true
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.2f))
                                    .clickable { onCallback(isVideo) }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        painter = painterResource(id = if (isVideo) R.drawable.ic_nexa_video else R.drawable.ic_nexa_phone_call),
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = if (isVideo) "Video Call Back" else "Call Back",
                                        color = MaterialTheme.colorScheme.primary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                        else -> {
                            if (item.peerNxId != null) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color(0xFF262A34))
                                        .clickable(onClick = onViewChat)
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text("Open Chat", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyActivityState(
    selectedTab: ActivityFilterTab,
    subFilter: RequestSubFilter
) {
    val (iconRes, title, subtitle) = when (selectedTab) {
        ActivityFilterTab.REQUESTS -> {
            if (subFilter == RequestSubFilter.INCOMING) {
                Triple(
                    R.drawable.ic_nexa_friend_requests,
                    "No Pending Incoming Requests",
                    "When another user sends you a connection request, it will appear here."
                )
            } else {
                Triple(
                    R.drawable.ic_nexa_handshake,
                    "No Pending Outgoing Requests",
                    "Sent connection requests awaiting peer approval will appear here."
                )
            }
        }
        ActivityFilterTab.GROUPS -> Triple(
            R.drawable.ic_nexa_groups,
            "No Group Alerts",
            "Group invitations, addition notices, and admin updates will appear here."
        )
        ActivityFilterTab.PRIVACY_GHOST -> Triple(
            R.drawable.ic_nexa_ghost,
            "No Privacy or Ghost Alerts",
            "Ghost Mode screenshot detections and contact visibility updates will appear here."
        )
        ActivityFilterTab.FILES_SECURITY -> Triple(
            R.drawable.ic_nexa_shield,
            "No Security or File Alerts",
            "Incoming Zero-Trust file transfers and quarantine security notices will appear here."
        )
        ActivityFilterTab.CALLS -> Triple(
            R.drawable.ic_nexa_phone_missed,
            "No Missed Call Alerts",
            "Missed 1-to-1 voice and video calls will appear here."
        )
        ActivityFilterTab.ALL -> Triple(
            R.drawable.ic_nexa_bell,
            "No Recent Activity",
            "All classified notifications, requests, and security alerts will appear here."
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier
                    .size(68.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF16191E))
                    .border(1.dp, Color.White.copy(alpha = 0.08f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(id = iconRes),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
                    modifier = Modifier.size(30.dp)
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 17.sp
                ),
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
        }
    }
}
