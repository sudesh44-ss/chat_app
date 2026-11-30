package com.nexa.app.presentation.status

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.nexa.app.domain.repository.AuthRepository
import com.nexa.app.domain.repository.ContactRepository
import com.nexa.app.domain.repository.StatusRepository
import com.nexa.app.domain.model.StatusItem
import com.nexa.app.domain.model.UserStatusGroup
import com.nexa.app.presentation.common.avatar.NexaAvatar
import com.nexa.app.presentation.dashboard.components.BottomNavDestination
import com.nexa.app.presentation.dashboard.components.NexaFloatingBottomNavigation
import com.nexa.app.presentation.status.components.CreateStatusBottomSheet
import com.nexa.app.presentation.status.components.CreateStatusDialog
import com.nexa.app.presentation.status.components.NexaSequentialStoryViewer
import com.nexa.app.presentation.status.components.StatusViewersSheet

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nexa.app.R
import com.nexa.app.core.theme.NexaGlassTokens
import com.nexa.app.presentation.common.glass.NexaGlassSurface
import com.nexa.app.presentation.dashboard.components.ContextMenuItemRow

@Composable
fun StatusScreen(
    authRepository: AuthRepository,
    statusRepository: StatusRepository,
    contactRepository: ContactRepository? = null,
    onNavigateHome: () -> Unit,
    onNavigateCalls: () -> Unit = {},
    onNavigateProfile: () -> Unit,
    onBack: () -> Unit = {},
    onOpenContactProfile: (nxId: String) -> Unit = {},
    onOpenChat: (conversationId: String, participantNxId: String, participantName: String) -> Unit = { _, _, _ -> }
) {
    val viewModel: StatusViewModel = viewModel(factory = StatusViewModel.Factory(statusRepository))
    val myStatusGroup by viewModel.myStatusGroup.collectAsState(initial = null)
    val otherStatusGroups by viewModel.otherStatusGroups.collectAsState(initial = emptyList())
    val mutedStatusGroups by viewModel.mutedStatusGroups.collectAsState(initial = emptyList())
    val selectedStatusGroup by viewModel.selectedStatusGroup.collectAsState(initial = null)
    val currentStatusIndex by viewModel.currentStatusIndex.collectAsState(initial = 0)
    val showCreateDialog by viewModel.showCreateStatusDialog.collectAsState(initial = false)
    val activeViewersStatus by viewModel.activeViewersStatus.collectAsState(initial = null)
    val statusViewersList by viewModel.statusViewersList.collectAsState(initial = emptyList())

    val activeProfile by authRepository.getActiveProfile().collectAsState(initial = null)

    val recentUpdates = otherStatusGroups
        .filter { it.hasUnviewedStatus }
        .sortedByDescending { it.latestTimestamp }
    val viewedUpdates = otherStatusGroups
        .filter { !it.hasUnviewedStatus }
        .sortedByDescending { it.latestTimestamp }

    var showAddOptions by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current

    val missedCallsCount by (remember(context) {
        (context.applicationContext as? com.nexa.app.NexaApplication)?.database?.callDao()?.getUnseenMissedCallsCount()
    } ?: remember { kotlinx.coroutines.flow.flowOf(0) }).collectAsState(initial = 0)

    var contextMenuGroup by remember { mutableStateOf<UserStatusGroup?>(null) }
    var isContextMenuGroupMuted by remember { mutableStateOf(false) }
    var isMutedExpanded by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            StatusTopBar(
                onBack = onBack
            )
        },
        bottomBar = {
            NexaFloatingBottomNavigation(
                currentDestination = BottomNavDestination.HOME,
                isPlusMenuOpen = false,
                showPlusButton = true,
                missedCallsCount = missedCallsCount,
                userProfilePhotoUri = activeProfile?.avatarUrl,
                userDisplayName = activeProfile?.fullName ?: "",
                onNavigateHome = onNavigateHome,
                onNavigateCalls = onNavigateCalls,
                onNavigateProfile = onNavigateProfile,
                onTogglePlusMenu = { showAddOptions = true }
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(padding)
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                item {
                    MyStatusCard(
                        myStatusGroup = myStatusGroup,
                        myDisplayName = activeProfile?.fullName,
                        myAvatarUrl = activeProfile?.avatarUrl,
                        onAddStatus = { showAddOptions = true },
                        onOpenMyStatus = {
                            myStatusGroup?.let { viewModel.openStatusGroup(it) }
                        }
                    )
                }

                // Dedicated Group Status Section (PART 4: Admin-Only, 24h Expiry)
                item {
                    SectionHeader(title = "Group Announcements")
                }
                item {
                    GroupAnnouncementsSection()
                }

                item {
                    SectionHeader(title = "Recent Updates")
                }
                if (recentUpdates.isEmpty()) {
                    item {
                        EmptySectionCard("No new status updates")
                    }
                } else {
                    items(recentUpdates, key = { it.userNxId }) { group ->
                        StatusRowItem(
                            group = group,
                            label = "New",
                            onClick = { viewModel.openStatusGroup(group) },
                            onLongClick = {
                                contextMenuGroup = group
                                isContextMenuGroupMuted = false
                            }
                        )
                    }
                }

                item {
                    SectionHeader(title = "Viewed Updates")
                }
                if (viewedUpdates.isEmpty()) {
                    item {
                        EmptySectionCard("No viewed status updates")
                    }
                } else {
                    items(viewedUpdates, key = { it.userNxId }) { group ->
                        StatusRowItem(
                            group = group,
                            label = "Seen",
                            onClick = { viewModel.openStatusGroup(group) },
                            onLongClick = {
                                contextMenuGroup = group
                                isContextMenuGroupMuted = false
                            }
                        )
                    }
                }

                if (mutedStatusGroups.isNotEmpty()) {
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { isMutedExpanded = !isMutedExpanded }
                                .padding(vertical = 8.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Muted updates (${mutedStatusGroups.size})",
                                style = MaterialTheme.typography.titleSmall.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 14.sp
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Icon(
                                painter = painterResource(
                                    if (isMutedExpanded) R.drawable.ic_nexa_chevron_down else R.drawable.ic_nexa_chevron_right
                                ),
                                contentDescription = if (isMutedExpanded) "Collapse" else "Expand",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    if (isMutedExpanded) {
                        items(mutedStatusGroups, key = { it.userNxId }) { group ->
                            StatusRowItem(
                                group = group,
                                label = "Muted",
                                onClick = { viewModel.openStatusGroup(group) },
                                onLongClick = {
                                    contextMenuGroup = group
                                    isContextMenuGroupMuted = true
                                }
                            )
                        }
                    }
                }
            }

            // Compact Context Menu for Long-Pressed Status Group
            contextMenuGroup?.let { group ->
                Dialog(
                    onDismissRequest = { contextMenuGroup = null },
                    properties = DialogProperties(usePlatformDefaultWidth = false)
                ) {
                    Box(
                        modifier = Modifier
                            .padding(24.dp)
                            .widthIn(max = 300.dp)
                    ) {
                        NexaGlassSurface(
                            shape = RoundedCornerShape(NexaGlassTokens.ContextMenuRadius),
                            elevation = 16.dp,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 8.dp)
                            ) {
                                Text(
                                    text = group.displayName,
                                    style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                                )

                                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))

                                // 1. Mute / Unmute
                                ContextMenuItemRow(
                                    label = if (isContextMenuGroupMuted) "Unmute" else "Mute",
                                    iconRes = if (isContextMenuGroupMuted) R.drawable.ic_nexa_bell else R.drawable.ic_nexa_mute
                                ) {
                                    val targetMuted = !isContextMenuGroupMuted
                                    val userNxId = group.userNxId
                                    contextMenuGroup = null
                                    viewModel.setStatusMuted(userNxId, targetMuted)
                                }

                                // 2. View Profile
                                ContextMenuItemRow(
                                    label = "View Profile",
                                    iconRes = R.drawable.ic_nexa_view_contact
                                ) {
                                    val userNxId = group.userNxId
                                    contextMenuGroup = null
                                    onOpenContactProfile(userNxId)
                                }

                                // 3. Go to Chat
                                ContextMenuItemRow(
                                    label = "Go to Chat",
                                    iconRes = R.drawable.ic_nexa_chats
                                ) {
                                    val userNxId = group.userNxId
                                    val name = group.displayName
                                    contextMenuGroup = null
                                    onOpenChat("", userNxId, name)
                                }
                            }
                        }
                    }
                }
            }

            if (showAddOptions || showCreateDialog) {
                CreateStatusBottomSheet(
                    onDismiss = {
                        showAddOptions = false
                        viewModel.dismissCreateDialog()
                    },
                    onCreateTextStatus = { caption ->
                        viewModel.createTextStatus(caption, "CONTACTS")
                    },
                    onCreateMediaStatus = { mediaUri, caption, statusType ->
                        viewModel.createMediaStatus(mediaUri, caption, statusType, "CONTACTS")
                    }
                )
            }

            selectedStatusGroup?.let { group ->
                val status = group.statuses.getOrNull(currentStatusIndex)
                if (status != null) {
                    NexaSequentialStoryViewer(
                        group = group,
                        initialIndex = currentStatusIndex,
                        onDismiss = { viewModel.closeStatusGroup() },
                        onMarkViewed = { id -> viewModel.markStatusViewed(id) },
                        onDeleteStatus = { id -> viewModel.deleteStatus(id) },
                        onShowViewers = { item -> viewModel.showStatusViewers(item) }
                    )
                }
            }

            activeViewersStatus?.let { status ->
                StatusViewersSheet(
                    status = status,
                    viewers = statusViewersList,
                    onDismiss = { viewModel.dismissStatusViewers() }
                )
            }
        }
    }
}

@Composable
private fun StatusTopBar(
    onBack: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onBack) {
            Icon(imageVector = Icons.Default.Close, contentDescription = "Back")
        }
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = "Status",
            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold)
        )
    }
}

@Composable
private fun MyStatusCard(
    myStatusGroup: UserStatusGroup?,
    myDisplayName: String? = null,
    myAvatarUrl: String? = null,
    onAddStatus: () -> Unit,
    onOpenMyStatus: () -> Unit
) {
    val hasStatus = myStatusGroup != null && myStatusGroup.statuses.isNotEmpty()
    val statusCount = myStatusGroup?.statuses?.size ?: 0

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
            .clickable {
                if (hasStatus) onOpenMyStatus() else onAddStatus()
            }
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(
            modifier = Modifier.size(60.dp),
            contentAlignment = Alignment.Center
        ) {
            val ringBrush = if (hasStatus) {
                Brush.sweepGradient(
                    listOf(
                        Color(0xFF34D399),
                        Color(0xFF10B981),
                        Color(0xFF059669),
                        Color(0xFF34D399)
                    )
                )
            } else {
                Brush.linearGradient(
                    listOf(
                        MaterialTheme.colorScheme.outline.copy(alpha = 0.3f),
                        MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
                    )
                )
            }

            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .border(if (hasStatus) 2.5.dp else 1.dp, ringBrush, CircleShape)
                    .padding(if (hasStatus) 3.dp else 0.dp),
                contentAlignment = Alignment.Center
            ) {
                NexaAvatar(
                    nexaAvatarUrl = myAvatarUrl ?: myStatusGroup?.avatarUrl,
                    deviceContactPhotoUri = null,
                    displayName = myDisplayName ?: myStatusGroup?.displayName ?: "User",
                    size = if (hasStatus) 50.dp else 56.dp
                )
            }

            // Crisp 20.dp Mint-Green (+ ) Badge with 2.dp Dark Cutout Border
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF34D399))
                    .border(2.dp, Color(0xFF0D0F12), CircleShape)
                    .clickable { onAddStatus() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_nexa_plus),
                    contentDescription = "Add Status",
                    tint = Color(0xFF0D0F12),
                    modifier = Modifier.size(12.dp)
                )
            }
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "My Status",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = if (hasStatus) "$statusCount active update${if (statusCount == 1) "" else "s"} • Tap to view" else "Tap to add status update",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
        color = MaterialTheme.colorScheme.onSurface
    )
}

@Composable
private fun EmptySectionCard(message: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
            .padding(18.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun GroupAnnouncementsSection() {
    val announcements = remember {
        com.nexa.app.core.group.GroupStatusManager.getInstance().getAllActiveAnnouncements(
            setOf("demo_group_nexa_core", "demo_group_college_friends", "GRP-CORE", "GRP-FAMILY")
        )
    }

    if (announcements.isEmpty()) {
        EmptySectionCard("No active group announcements (Admin-only · 24h expiry)")
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            announcements.forEach { item ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF34D399).copy(alpha = 0.15f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = androidx.compose.ui.res.painterResource(id = com.nexa.app.R.drawable.ic_nexa_groups),
                            contentDescription = null,
                            tint = Color(0xFF34D399),
                            modifier = Modifier.size(24.dp)
                        )
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = item.groupName,
                                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(Color(0xFF34D399).copy(alpha = 0.2f))
                                    .padding(horizontal = 4.dp, vertical = 1.dp)
                            ) {
                                Text("Admin", fontSize = 9.sp, fontWeight = FontWeight.Bold, color = Color(0xFF34D399))
                            }
                        }
                        Text(
                            text = "${item.senderName}: ${item.text ?: "Shared media announcement"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                        )
                    }

                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0x2234D399))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text("24h Expiry", fontSize = 10.sp, color = Color(0xFF34D399), fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StatusRowItem(
    group: UserStatusGroup,
    label: String,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {}
) {
    val haptic = LocalHapticFeedback.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongClick()
                }
            )
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onLongClick()
                    }
                )
                .padding(3.dp),
            contentAlignment = Alignment.Center
        ) {
            NexaAvatar(
                nexaAvatarUrl = group.avatarUrl,
                deviceContactPhotoUri = null,
                displayName = group.displayName,
                size = 46.dp
            )
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = group.displayName,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold)
            )
            Text(
                text = "${group.statuses.size} update${if (group.statuses.size == 1) "" else "s"} • ${label}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(if (label == "New") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f))
        )
    }
}


