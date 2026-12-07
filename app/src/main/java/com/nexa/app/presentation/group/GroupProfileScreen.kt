package com.nexa.app.presentation.group

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Circle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Pin
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.QrCode
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexa.app.R
import com.nexa.app.core.group.GroupConfig
import com.nexa.app.core.group.HistorySnapshotOptions
import com.nexa.app.core.group.NewMemberHistoryMode
import com.nexa.app.core.group.power.GroupMemberRestrictions
import com.nexa.app.core.group.power.GroupTopic
import com.nexa.app.core.group.power.RestrictionDuration
import com.nexa.app.core.group.power.ViewByMemberHandoff
import com.nexa.app.presentation.chat.components.CreateTopicDialog
import com.nexa.app.presentation.chat.components.RestrictMemberDialog
import com.nexa.app.presentation.security.SafetyNumberVerificationDialog
import kotlinx.coroutines.launch

data class GroupMemberUiModel(
    val userNxId: String,
    val displayName: String,
    val role: String, // ADMIN, MEMBER
    val isCurrentUser: Boolean = false,
    val avatarUrl: String? = null,
    val isOnline: Boolean = false,
    /** ACTIVE, LEFT or REMOVED - drives the past-participants section. */
    val membershipState: String = GroupConfig.STATE_ACTIVE,
    val leftAt: Long? = null,
    val customTitle: String? = null,
    val remainAnonymous: Boolean = false,
    val restriction: GroupMemberRestrictions? = null
)

data class GroupProfileUiState(
    val groupId: String,
    val title: String,
    val about: String,
    val avatarUrl: String? = null,
    val inviteToken: String = "nexa.me/join/grp_78192a",
    val sendPermission: String = GroupConfig.PERMISSION_EVERYONE,
    val replyPermission: String = GroupConfig.PERMISSION_EVERYONE,
    /** TEXT_ONLY or HIDDEN - visibility of earlier messages for members who join later. */
    val newMemberHistoryMode: String = GroupConfig.HISTORY_HIDDEN,
    val notificationMode: String = "ALL", // ALL, MENTIONS, SILENT
    val members: List<GroupMemberUiModel> = emptyList(),
    val pinnedMessagesCount: Int = 3,
    val sharedMediaCount: Int = 0,
    val sharedFilesCount: Int = 0,
    val sharedLinksCount: Int = 0,
    val isCurrentUserAdmin: Boolean = true,
    val addedByName: String? = null,
    val hasSharedHistory: Boolean = false,
    /** Durable backend governance state (persisted on the group row). */
    val roleEpoch: Long = 0L,
    val approveNewMembers: Boolean = false,
    /** NX-IDs waiting in the admin approval queue (`pending_joins`). */
    val pendingJoins: List<String> = emptyList(),
    /** Per-device media preview visibility for this chat. */
    val mediaVisible: Boolean = true,
    /** Members who left or were removed from this group. */
    val pastMembers: List<GroupMemberUiModel> = emptyList(),
    /** This chat is gated behind the device biometric prompt. */
    val chatLocked: Boolean = false,
    /** Admin-set per-member posting interval in seconds (0 = off). */
    val slowModeSeconds: Long = 0L,
    /** Telegram-exclusive power controls. */
    val topicsEnabled: Boolean = false,
    val hideServiceMessages: Boolean = false,
    val rulesText: String = "",
    val topics: List<GroupTopic> = emptyList(),
    val isCurrentUserRemainAnonymous: Boolean = false
)

/** Off, 30s, 1m, 5m, 15m, 1h - mirrors the backend's SlowModeOptions. */
internal val SLOW_MODE_OPTIONS: List<Pair<Long, String>> = listOf(
    0L to "Off",
    30L to "30s",
    60L to "1m",
    300L to "5m",
    900L to "15m",
    3600L to "1h"
)

internal fun slowModeLabel(seconds: Long): String = when (seconds) {
    0L -> "off"
    in 1L..59L -> "${seconds}s"
    in 60L..3599L -> "${seconds / 60} min"
    else -> "${seconds / 3600} h"
}

private val PAST_DATE_FORMAT = java.text.SimpleDateFormat("d MMM", java.util.Locale.getDefault())

private fun pastDateLabel(timestamp: Long): String =
    runCatching { PAST_DATE_FORMAT.format(java.util.Date(timestamp)) }.getOrDefault("")

/** Maps the persisted wire value to the mode used for labels and pill selection. Fails closed to HIDDEN. */
internal fun historyModeOf(value: String?): NewMemberHistoryMode =
    NewMemberHistoryMode.fromWire(value)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupProfileScreen(
    uiState: GroupProfileUiState,
    onBack: () -> Unit,
    onOpenChat: () -> Unit = {},
    onUpdateTitleAndAbout: (String, String) -> Unit,
    onUpdatePermissions: (
        sendPerm: String,
        replyPerm: String,
        newMemberHistoryMode: String
    ) -> Unit,
    onAddMemberWithHistory: (String, HistorySnapshotOptions) -> Unit,
    onPromoteAdmin: (String) -> Unit,
    onDemoteAdmin: (String) -> Unit,
    onRemoveMember: (String) -> Unit,
    onLeaveGroup: () -> Unit,
    onRegenerateInviteToken: () -> Unit = {},
    onPostAnnouncement: (String) -> Unit = {},
    onSetApproveNewMembers: (Boolean) -> Unit = {},
    onApproveJoinRequests: (List<String>) -> Unit = {},
    onDeclineJoinRequests: (List<String>) -> Unit = {},
    onSetMediaVisible: (Boolean) -> Unit = {},
    onSetChatLocked: (Boolean) -> Unit = {},
    onSetSlowMode: (Long) -> Unit = {},
    onSetTopicsEnabled: (Boolean) -> Unit = {},
    onCreateTopic: (title: String, emoji: String) -> Unit = { _, _ -> },
    onSetHideServiceMessages: (Boolean) -> Unit = {},
    onSetRulesText: (String) -> Unit = {},
    onSetRemainAnonymous: (Boolean) -> Unit = {},
    onSetCustomAdminTitle: (targetNxId: String, title: String) -> Unit = { _, _ -> },
    onRestrictMember: (targetNxId: String, canSendText: Boolean, canSendMedia: Boolean, canSendLinks: Boolean, canCreatePolls: Boolean, duration: RestrictionDuration) -> Unit = { _, _, _, _, _, _ -> },
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val isDark = isSystemInDarkTheme()

    val surfaceColor = if (isDark) Color(0xFF0F1216) else Color(0xFFF8FAFC)
    val cardColor = if (isDark) Color(0xFF171B21) else Color(0xFFFFFFFF)
    val textColor = if (isDark) Color(0xFFF1F5F9) else Color(0xFF0F172A)
    val subTextColor = if (isDark) Color(0xFF94A3B8) else Color(0xFF64748B)
    val accentMint = Color(0xFF34D399)
    val dangerColor = Color(0xFFEF4444)

    var showEditInfoDialog by remember { mutableStateOf(false) }
    var showGroupSettingsDialog by remember { mutableStateOf(false) }
    var showAddMemberDialog by remember { mutableStateOf(false) }
    var showShareHistorySheetForMember by remember { mutableStateOf<String?>(null) }
    var showLeaveGroupConfirm by remember { mutableStateOf(false) }
    var showInviteDialog by remember { mutableStateOf(false) }
    var showGroupStatusDialog by remember { mutableStateOf(false) }
    var selectedMediaTab by remember { mutableIntStateOf(0) }
    var memberQuery by remember { mutableStateOf("") }
    var isMuted by remember { mutableStateOf(false) }
    var showCreateTopicDialog by remember { mutableStateOf(false) }
    var showEditRulesDialog by remember { mutableStateOf(false) }
    var titleDialogTargetMember by remember { mutableStateOf<GroupMemberUiModel?>(null) }
    var restrictDialogTargetMember by remember { mutableStateOf<GroupMemberUiModel?>(null) }
    var safetyDialogTargetMember by remember { mutableStateOf<GroupMemberUiModel?>(null) }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .background(surfaceColor)
            .systemBarsPadding(),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = textColor
                    )
                }
                Text(
                    text = "Group Info",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = textColor
                )
                IconButton(onClick = { showInviteDialog = true }) {
                    Icon(
                        imageVector = Icons.Default.Share,
                        contentDescription = "Share",
                        tint = textColor
                    )
                }
            }
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            // Group Hero Header: Photo + Name + About + Member Count Badge + Attribution
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = cardColor,
                tonalElevation = 4.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // Group Photo with Edit overlay ONLY for Admins
                    Box(
                        contentAlignment = Alignment.BottomEnd,
                        modifier = Modifier.size(96.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(96.dp)
                                .clip(CircleShape)
                                .background(accentMint.copy(alpha = 0.15f))
                                .border(2.dp, accentMint.copy(alpha = 0.5f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Group,
                                contentDescription = null,
                                tint = accentMint,
                                modifier = Modifier.size(48.dp)
                            )
                        }

                        if (uiState.isCurrentUserAdmin) {
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .background(accentMint)
                                    .clickable {
                                        Toast.makeText(context, "Select new Group Photo", Toast.LENGTH_SHORT).show()
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CameraAlt,
                                    contentDescription = "Change Photo",
                                    tint = Color.Black,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // Group Title + Edit Pencil (Admin only)
                    Row(
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = uiState.title,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = textColor
                        )
                        if (uiState.isCurrentUserAdmin) {
                            Spacer(modifier = Modifier.width(6.dp))
                            IconButton(
                                onClick = { showEditInfoDialog = true },
                                modifier = Modifier.size(24.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Edit,
                                    contentDescription = "Edit",
                                    tint = accentMint,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }

                    // Group About
                    Text(
                        text = if (uiState.about.isNotBlank()) uiState.about else "No group description added yet.",
                        fontSize = 13.sp,
                        color = subTextColor,
                        modifier = Modifier.padding(top = 4.dp, bottom = 6.dp)
                    )

                    // Member Ceiling Badge (e.g. Group · 4 / 20 Members)
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(accentMint.copy(alpha = 0.12f))
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "Group · ${uiState.members.size} / ${GroupConfig.MAX_GROUP_MEMBERS} Members",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = accentMint
                        )
                    }

                    // Added-By Attribution Banner (When added by another admin, e.g. Rahul)
                    if (!uiState.isCurrentUserAdmin && !uiState.addedByName.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0x1E38BDF8))
                                .border(1.dp, Color(0x4438BDF8), RoundedCornerShape(12.dp))
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Person,
                                contentDescription = null,
                                tint = Color(0xFF38BDF8),
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Added by ${uiState.addedByName} · Today",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color(0xFF38BDF8)
                            )
                            if (uiState.hasSharedHistory) {
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "• History shared",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Normal,
                                    color = Color(0xFF38BDF8).copy(alpha = 0.85f)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(18.dp))

                    // Primary Quick Action Pills: Message, Group Status, Search, Mute
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        QuickActionButton(
                            icon = Icons.AutoMirrored.Filled.Message,
                            label = "Message",
                            onClick = onOpenChat
                        )

                        QuickActionButton(
                            icon = Icons.Default.Add,
                            label = "Add Member",
                            onClick = {
                                if (!uiState.isCurrentUserAdmin) {
                                    Toast.makeText(context, "Only admins can add members", Toast.LENGTH_SHORT).show()
                                } else if (uiState.members.size >= GroupConfig.MAX_GROUP_MEMBERS) {
                                    Toast.makeText(context, "Member limit reached (${GroupConfig.MAX_GROUP_MEMBERS}/${GroupConfig.MAX_GROUP_MEMBERS})", Toast.LENGTH_SHORT).show()
                                } else {
                                    showAddMemberDialog = true
                                }
                            }
                        )

                        QuickActionButton(
                            icon = Icons.Default.Search,
                            label = "Search",
                            onClick = {
                                onOpenChat()
                            }
                        )

                        QuickActionButton(
                            icon = if (isMuted) Icons.Default.NotificationsOff else Icons.Default.Notifications,
                            label = if (isMuted) "Unmute" else "Mute",
                            onClick = {
                                isMuted = !isMuted
                                coroutineScope.launch {
                                    snackbarHostState.showSnackbar(if (isMuted) "Group notifications muted" else "Group notifications unmuted")
                                }
                            }
                        )
                    }

                    // Admin Management Quick Actions: Add Members, Invite Link, Settings
                    if (uiState.isCurrentUserAdmin) {
                        Spacer(modifier = Modifier.height(16.dp))
                        HorizontalDivider(color = Color(0x1AFFFFFF))
                        Spacer(modifier = Modifier.height(14.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly
                        ) {
                            QuickActionButton(
                                icon = Icons.Default.Circle,
                                label = "Announce",
                                onClick = {
                                    showGroupStatusDialog = true
                                }
                            )

                            QuickActionButton(
                                icon = Icons.Default.Link,
                                label = "Invite Link",
                                onClick = { showInviteDialog = true }
                            )

                            QuickActionButton(
                                icon = Icons.Default.Settings,
                                label = "Permissions",
                                onClick = { showGroupSettingsDialog = true }
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Admin-Only Group Permissions Card (When Admin)
            if (uiState.isCurrentUserAdmin) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = cardColor,
                    tonalElevation = 2.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = null,
                                tint = accentMint,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Group Permissions & Roles",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = textColor
                            )
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        // Send Messages selector
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column {
                                Text(
                                    text = "Send Messages",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = textColor
                                )
                                Text(
                                    text = if (uiState.sendPermission == GroupConfig.PERMISSION_EVERYONE) "All members can send" else "Admins only",
                                    fontSize = 11.sp,
                                    color = subTextColor
                                )
                            }
                            Row {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (uiState.sendPermission == GroupConfig.PERMISSION_EVERYONE) accentMint.copy(alpha = 0.2f) else Color.Transparent)
                                        .clickable { onUpdatePermissions(GroupConfig.PERMISSION_EVERYONE, uiState.replyPermission, uiState.newMemberHistoryMode) }
                                        .padding(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = "Everyone",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (uiState.sendPermission == GroupConfig.PERMISSION_EVERYONE) accentMint else subTextColor
                                    )
                                }
                                Spacer(modifier = Modifier.width(4.dp))
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (uiState.sendPermission == GroupConfig.PERMISSION_ADMINS_ONLY) accentMint.copy(alpha = 0.2f) else Color.Transparent)
                                        .clickable { onUpdatePermissions(GroupConfig.PERMISSION_ADMINS_ONLY, uiState.replyPermission, uiState.newMemberHistoryMode) }
                                        .padding(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = "Admins",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (uiState.sendPermission == GroupConfig.PERMISSION_ADMINS_ONLY) accentMint else subTextColor
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        HorizontalDivider(color = Color(0x1AFFFFFF))
                        Spacer(modifier = Modifier.height(10.dp))

                        // Reply to Messages selector
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column {
                                Text(
                                    text = "Reply to Messages",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = textColor
                                )
                                Text(
                                    text = if (uiState.replyPermission == GroupConfig.PERMISSION_EVERYONE) "All members can reply" else "Admins only",
                                    fontSize = 11.sp,
                                    color = subTextColor
                                )
                            }
                            Row {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (uiState.replyPermission == GroupConfig.PERMISSION_EVERYONE) accentMint.copy(alpha = 0.2f) else Color.Transparent)
                                        .clickable { onUpdatePermissions(uiState.sendPermission, GroupConfig.PERMISSION_EVERYONE, uiState.newMemberHistoryMode) }
                                        .padding(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = "Everyone",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (uiState.replyPermission == GroupConfig.PERMISSION_EVERYONE) accentMint else subTextColor
                                    )
                                }
                                Spacer(modifier = Modifier.width(4.dp))
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (uiState.replyPermission == GroupConfig.PERMISSION_ADMINS_ONLY) accentMint.copy(alpha = 0.2f) else Color.Transparent)
                                        .clickable { onUpdatePermissions(uiState.sendPermission, GroupConfig.PERMISSION_ADMINS_ONLY, uiState.newMemberHistoryMode) }
                                        .padding(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = "Admins",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (uiState.replyPermission == GroupConfig.PERMISSION_ADMINS_ONLY) accentMint else subTextColor
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        HorizontalDivider(color = Color(0x1AFFFFFF))
                        Spacer(modifier = Modifier.height(10.dp))

                        // Chat History for New Members selector (admin-only)
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = "Chat History for New Members",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = textColor
                            )
                            Text(
                                text = historyModeOf(uiState.newMemberHistoryMode).subtitle,
                                fontSize = 11.sp,
                                color = subTextColor
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Row {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(
                                            if (historyModeOf(uiState.newMemberHistoryMode) == NewMemberHistoryMode.TEXT_ONLY) {
                                                accentMint.copy(alpha = 0.2f)
                                            } else {
                                                Color.Transparent
                                            }
                                        )
                                        .clickable {
                                            onUpdatePermissions(
                                                uiState.sendPermission,
                                                uiState.replyPermission,
                                                NewMemberHistoryMode.TEXT_ONLY.wireName
                                            )
                                        }
                                        .padding(horizontal = 10.dp, vertical = 5.dp)
                                ) {
                                    Text(
                                        text = NewMemberHistoryMode.TEXT_ONLY.displayLabel,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (historyModeOf(uiState.newMemberHistoryMode) == NewMemberHistoryMode.TEXT_ONLY) accentMint else subTextColor
                                    )
                                }
                                Spacer(modifier = Modifier.width(4.dp))
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(
                                            if (historyModeOf(uiState.newMemberHistoryMode) == NewMemberHistoryMode.HIDDEN) {
                                                accentMint.copy(alpha = 0.2f)
                                            } else {
                                                Color.Transparent
                                            }
                                        )
                                        .clickable {
                                            onUpdatePermissions(
                                                uiState.sendPermission,
                                                uiState.replyPermission,
                                                NewMemberHistoryMode.HIDDEN.wireName
                                            )
                                        }
                                        .padding(horizontal = 10.dp, vertical = 5.dp)
                                ) {
                                    Text(
                                        text = NewMemberHistoryMode.HIDDEN.displayLabel,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (historyModeOf(uiState.newMemberHistoryMode) == NewMemberHistoryMode.HIDDEN) accentMint else subTextColor
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        HorizontalDivider(color = Color(0x1AFFFFFF))
                        Spacer(modifier = Modifier.height(10.dp))

                        // Slow Mode: members must wait N seconds between messages (admins exempt).
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = "Slow Mode",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = textColor
                            )
                            Text(
                                text = if (uiState.slowModeSeconds > 0L) {
                                    "Members can post once every ${slowModeLabel(uiState.slowModeSeconds)}"
                                } else {
                                    "Members can post without a cooldown"
                                },
                                fontSize = 11.sp,
                                color = subTextColor
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                for (option in SLOW_MODE_OPTIONS) {
                                    val selected = uiState.slowModeSeconds == option.first
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (selected) accentMint.copy(alpha = 0.2f) else Color.Transparent)
                                            .clickable { onSetSlowMode(option.first) }
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                    ) {
                                        Text(
                                            text = option.second,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (selected) accentMint else subTextColor
                                        )
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        HorizontalDivider(color = Color(0x1AFFFFFF))
                        Spacer(modifier = Modifier.height(10.dp))

                        // Approval gate: invite joins either wait for an admin or are admitted at once.
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Approve New Members",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = textColor
                                )
                                Text(
                                    text = if (uiState.approveNewMembers) "New joiners wait for an admin" else "Invite joins are admitted immediately",
                                    fontSize = 11.sp,
                                    color = subTextColor
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (uiState.approveNewMembers) accentMint.copy(alpha = 0.2f) else Color.Transparent)
                                    .clickable { onSetApproveNewMembers(!uiState.approveNewMembers) }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            ) {
                                Text(
                                    text = if (uiState.approveNewMembers) "On" else "Off",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (uiState.approveNewMembers) accentMint else subTextColor
                                )
                            }
                        }

                        // Joiners queued by the backend join endpoint (pending_joins).
                        if (uiState.pendingJoins.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(10.dp))
                            HorizontalDivider(color = Color(0x1AFFFFFF))
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "Join Requests (${uiState.pendingJoins.size})",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = textColor
                                )
                                TextButton(onClick = { onApproveJoinRequests(uiState.pendingJoins) }) {
                                    Text("Approve all", fontSize = 11.sp, color = accentMint)
                                }
                            }
                            for (pendingId in uiState.pendingJoins) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = pendingId,
                                        fontSize = 12.sp,
                                        color = textColor,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(onClick = { onDeclineJoinRequests(listOf(pendingId)) }) {
                                        Text("Decline", fontSize = 11.sp, color = dangerColor)
                                    }
                                    TextButton(onClick = { onApproveJoinRequests(listOf(pendingId)) }) {
                                        Text("Approve", fontSize = 11.sp, color = accentMint)
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        HorizontalDivider(color = Color(0x1AFFFFFF))
                        Spacer(modifier = Modifier.height(10.dp))

                        // Telegram Power Feature: Topics (Forum Mode)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Topics (Forum Mode)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = textColor)
                                Text(
                                    if (uiState.topicsEnabled) "${uiState.topics.size.coerceAtLeast(3)} channels active (shared Sender Keys)"
                                    else "Organize group into named sub-threads",
                                    fontSize = 11.sp,
                                    color = subTextColor
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (uiState.topicsEnabled) {
                                    TextButton(onClick = { showCreateTopicDialog = true }) {
                                        Text("+ Topic", fontSize = 11.sp, color = Color(0xFF38BDF8))
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (uiState.topicsEnabled) accentMint.copy(alpha = 0.2f) else Color.Transparent)
                                        .clickable { onSetTopicsEnabled(!uiState.topicsEnabled) }
                                        .padding(horizontal = 10.dp, vertical = 5.dp)
                                ) {
                                    Text(
                                        text = if (uiState.topicsEnabled) "On" else "Off",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (uiState.topicsEnabled) accentMint else subTextColor
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        HorizontalDivider(color = Color(0x1AFFFFFF))
                        Spacer(modifier = Modifier.height(10.dp))

                        // Anonymous Admin Mode (Post as Group Identity)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Remain Anonymous", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = textColor)
                                Text(
                                    if (uiState.isCurrentUserRemainAnonymous) "Messages appear as \"${uiState.title}\""
                                    else "Post with your personal display name",
                                    fontSize = 11.sp,
                                    color = subTextColor
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (uiState.isCurrentUserRemainAnonymous) Color(0xFFA855F7).copy(alpha = 0.22f) else Color.Transparent)
                                    .clickable { onSetRemainAnonymous(!uiState.isCurrentUserRemainAnonymous) }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            ) {
                                Text(
                                    text = if (uiState.isCurrentUserRemainAnonymous) "Anon" else "Off",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (uiState.isCurrentUserRemainAnonymous) Color(0xFFA855F7) else subTextColor
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        HorizontalDivider(color = Color(0x1AFFFFFF))
                        Spacer(modifier = Modifier.height(10.dp))

                        // Auto-collapse / Hide service messages & Edit Group /rules
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Hide Service Messages", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = textColor)
                                Text("Collapse join/leave system pills", fontSize = 11.sp, color = subTextColor)
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (uiState.hideServiceMessages) accentMint.copy(alpha = 0.2f) else Color.Transparent)
                                    .clickable { onSetHideServiceMessages(!uiState.hideServiceMessages) }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            ) {
                                Text(
                                    text = if (uiState.hideServiceMessages) "On" else "Off",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (uiState.hideServiceMessages) accentMint else subTextColor
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { showEditRulesDialog = true }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Group Rules (/rules)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = textColor)
                            Text(
                                text = if (uiState.rulesText.isBlank()) "Set Rules" else "Edit",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF38BDF8)
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
            } else {
                // Non-admins only see the current policy; the toggle stays admin-only.
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = cardColor,
                    tonalElevation = 2.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = null,
                            tint = accentMint,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Chat History for New Members",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = textColor
                            )
                            Text(
                                text = historyModeOf(uiState.newMemberHistoryMode).subtitle,
                                fontSize = 11.sp,
                                color = subTextColor
                            )
                        }
                        Text(
                            text = historyModeOf(uiState.newMemberHistoryMode).displayLabel,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = accentMint
                        )
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
            }

            // Encryption & Security Card
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = cardColor,
                tonalElevation = 2.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(accentMint.copy(alpha = 0.15f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = null,
                            tint = accentMint,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "End-to-End Encrypted",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = textColor
                        )
                        Text(
                            text = "Sender Keys + Double Ratchet. Members leave → Key epoch rotates.",
                            fontSize = 11.sp,
                            color = subTextColor
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Per-chat Media Visibility: local only, never synced to other members.
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = cardColor,
                tonalElevation = 2.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(accentMint.copy(alpha = 0.15f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Image,
                            contentDescription = null,
                            tint = accentMint,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Media Visibility",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = textColor
                        )
                        Text(
                            text = if (uiState.mediaVisible) {
                                "Previews load automatically in this chat"
                            } else {
                                "Previews stay blurred until you tap them"
                            },
                            fontSize = 11.sp,
                            color = subTextColor
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (uiState.mediaVisible) accentMint.copy(alpha = 0.2f) else Color.Transparent)
                            .clickable { onSetMediaVisible(!uiState.mediaVisible) }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = if (uiState.mediaVisible) "On" else "Off",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (uiState.mediaVisible) accentMint else subTextColor
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Chat Lock: biometric gate for this chat only (WhatsApp-style locked chat).
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = cardColor,
                tonalElevation = 2.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(accentMint.copy(alpha = 0.15f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = null,
                            tint = accentMint,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Chat Lock",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = textColor
                        )
                        Text(
                            text = if (uiState.chatLocked) {
                                "Fingerprint or face required to open this chat"
                            } else {
                                "Lock this chat behind your biometrics"
                            },
                            fontSize = 11.sp,
                            color = subTextColor
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (uiState.chatLocked) accentMint.copy(alpha = 0.2f) else Color.Transparent)
                            .clickable { onSetChatLocked(!uiState.chatLocked) }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = if (uiState.chatLocked) "On" else "Off",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (uiState.chatLocked) accentMint else subTextColor
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Tabbed Media, Links & Files Section
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = cardColor,
                tonalElevation = 2.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "Shared Media & Files",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = textColor
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    PrimaryTabRow(
                        selectedTabIndex = selectedMediaTab,
                        containerColor = Color.Transparent,
                        contentColor = accentMint
                    ) {
                        Tab(
                            selected = selectedMediaTab == 0,
                            onClick = { selectedMediaTab = 0 },
                            text = { Text("Media (${uiState.sharedMediaCount})", fontSize = 12.sp) }
                        )
                        Tab(
                            selected = selectedMediaTab == 1,
                            onClick = { selectedMediaTab = 1 },
                            text = { Text("Files (${uiState.sharedFilesCount})", fontSize = 12.sp) }
                        )
                        Tab(
                            selected = selectedMediaTab == 2,
                            onClick = { selectedMediaTab = 2 },
                            text = { Text("Links (${uiState.sharedLinksCount})", fontSize = 12.sp) }
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = when (selectedMediaTab) {
                            0 -> "Zero-trust encrypted photos & videos stored in sandbox."
                            1 -> "Encrypted documents, audio, and APKs."
                            else -> "Shared web links and references."
                        },
                        fontSize = 11.sp,
                        color = subTextColor
                    )

                    // NEXA Smart #Tag Auto-Organized Vault
                    val nexaApp = context.applicationContext as? com.nexa.app.NexaApplication
                    val rawMessages by (
                        nexaApp?.database?.messageDao()?.getMessagesFlow(uiState.groupId)
                            ?: remember { kotlinx.coroutines.flow.flowOf(emptyList()) }
                        ).collectAsState(initial = emptyList())
                    val indexedVaultItems = remember(rawMessages) {
                        rawMessages.mapNotNull { msg ->
                            val kind = when {
                                msg.plainTextContent.contains("http", ignoreCase = true) -> com.nexa.app.core.group.nexa.GroupVaultItemKind.LINK
                                msg.messageType in setOf("IMAGE", "VIDEO", "AUDIO", "DOCUMENT", "FILE") -> com.nexa.app.core.group.nexa.GroupVaultItemKind.FILE
                                else -> com.nexa.app.core.group.nexa.GroupVaultItemKind.TEXT
                            }
                            val indexed = com.nexa.app.core.group.nexa.GroupTagVault.autoIndex(
                                com.nexa.app.core.group.nexa.GroupVaultItem(
                                    itemId = msg.packetId,
                                    title = msg.plainTextContent.take(72),
                                    kind = kind,
                                    createdAtEpochMs = msg.timestamp
                                ),
                                extraText = msg.plainTextContent
                            )
                            indexed.takeIf { it.tags.isNotEmpty() }
                        }
                    }
                    val topVaultTags = remember(indexedVaultItems) {
                        com.nexa.app.core.group.nexa.GroupTagVault.topTags(indexedVaultItems, limit = 6)
                    }
                    var selectedVaultTag by remember(uiState.groupId) { mutableStateOf<String?>(null) }
                    if (topVaultTags.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "Smart #Tag Vault Folders",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = accentMint
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            val allSelected = selectedVaultTag == null
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (allSelected) accentMint.copy(alpha = 0.2f) else Color(0x18FFFFFF))
                                    .clickable { selectedVaultTag = null }
                                    .padding(horizontal = 9.dp, vertical = 4.dp)
                            ) {
                                Text("All (${indexedVaultItems.size})", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = if (allSelected) accentMint else subTextColor)
                            }
                            topVaultTags.forEach { (tag, count) ->
                                val isSel = selectedVaultTag == tag
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (isSel) accentMint.copy(alpha = 0.2f) else Color(0x18FFFFFF))
                                        .clickable { selectedVaultTag = if (isSel) null else tag }
                                        .padding(horizontal = 9.dp, vertical = 4.dp)
                                ) {
                                    Text("#$tag ($count)", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = if (isSel) accentMint else textColor)
                                }
                            }
                        }
                        val shownVault = remember(indexedVaultItems, selectedVaultTag) {
                            val list = if (selectedVaultTag == null) {
                                indexedVaultItems.sortedByDescending { it.createdAtEpochMs }
                            } else {
                                com.nexa.app.core.group.nexa.GroupTagVault.filterByTag(indexedVaultItems, selectedVaultTag!!)
                            }
                            list.take(3)
                        }
                        if (shownVault.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                shownVault.forEach { vItem ->
                                    Text(
                                        text = "• [${vItem.kind.name}] ${vItem.title}",
                                        fontSize = 11.sp,
                                        color = textColor,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // NEXA Differentiators: Per-Group Persona, Daily Data Cap & Group Status Controls
            run {
                val nexaApp = context.applicationContext as? com.nexa.app.NexaApplication
                val myNxId = nexaApp?.secureStorage?.getActiveNxId().orEmpty()
                var showPersonaDialog by remember { mutableStateOf(false) }
                var personaVersion by remember { mutableIntStateOf(0) }
                val currentPersona = remember(uiState.groupId, myNxId, personaVersion) {
                    val key = com.nexa.app.core.group.nexa.GroupPersonaPolicy.overrideKey(uiState.groupId, myNxId)
                    nexaApp?.groupPersonaOverrides?.get(key).orEmpty()
                }
                var capRefresh by remember { mutableIntStateOf(0) }
                val currentCapBytes = remember(uiState.groupId, capRefresh) {
                    nexaApp?.groupDataCap?.dailyCap(uiState.groupId)
                }
                val epochDay = remember { System.currentTimeMillis() / (24L * 3600_000L) }
                val usedToday = remember(uiState.groupId, capRefresh) {
                    nexaApp?.groupDataCap?.usedBytes(uiState.groupId, epochDay) ?: 0L
                }
                var everyoneStatusAllowed by remember(uiState.groupId) {
                    mutableStateOf(com.nexa.app.core.group.GroupStatusManager.getInstance().canEveryonePostGroupStatus(uiState.groupId))
                }

                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = cardColor,
                    tonalElevation = 2.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "NEXA Privacy & Group Controls",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = textColor
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showPersonaDialog = true },
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("My Group Nickname", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = textColor)
                                Text(
                                    text = if (currentPersona.isNotBlank()) "Shown in this group as: $currentPersona" else "Using your global NEXA name (tap to customize)",
                                    fontSize = 11.sp,
                                    color = subTextColor
                                )
                            }
                            Text("Edit", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = accentMint)
                        }
                        HorizontalDivider(color = Color(0x1AFFFFFF))
                        Column {
                            Text("Daily Mobile Data Cap", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = textColor)
                            Text(
                                text = "Used today: ${usedToday / (1024L * 1024L)} MB · Cap: ${nexaApp?.groupDataCap?.capLabel(uiState.groupId) ?: "Unlimited"}",
                                fontSize = 11.sp,
                                color = subTextColor
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(
                                    null to "Unlimited",
                                    com.nexa.app.core.group.nexa.GroupDataCapStore.MB_25 to "25 MB",
                                    com.nexa.app.core.group.nexa.GroupDataCapStore.MB_100 to "100 MB"
                                ).forEach { (bytes, label) ->
                                    val selected = currentCapBytes == bytes
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (selected) accentMint.copy(alpha = 0.2f) else Color(0x14FFFFFF))
                                            .clickable {
                                                nexaApp?.groupDataCap?.setDailyCap(uiState.groupId, bytes)
                                                capRefresh++
                                            }
                                            .padding(horizontal = 10.dp, vertical = 5.dp)
                                    ) {
                                        Text(label, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = if (selected) accentMint else subTextColor)
                                    }
                                }
                            }
                        }
                        HorizontalDivider(color = Color(0x1AFFFFFF))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Group 24h Status", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = textColor)
                                Text(
                                    text = if (everyoneStatusAllowed) "Everyone can post · 24h E2EE auto-purge" else "Admins only · 24h E2EE auto-purge",
                                    fontSize = 11.sp,
                                    color = subTextColor
                                )
                            }
                            if (uiState.isCurrentUserAdmin) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (everyoneStatusAllowed) accentMint.copy(alpha = 0.2f) else Color(0x14FFFFFF))
                                        .clickable {
                                            everyoneStatusAllowed = !everyoneStatusAllowed
                                            com.nexa.app.core.group.GroupStatusManager.getInstance()
                                                .setEveryoneCanPostGroupStatus(uiState.groupId, everyoneStatusAllowed)
                                        }
                                        .padding(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    Text(if (everyoneStatusAllowed) "Everyone" else "Admins", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = if (everyoneStatusAllowed) accentMint else subTextColor)
                                }
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            TextButton(onClick = { showGroupStatusDialog = true }) {
                                Text("Post Status", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = accentMint)
                            }
                        }
                    }
                }

                if (showPersonaDialog) {
                    var draftPersona by remember(currentPersona) { mutableStateOf(currentPersona) }
                    var personaErr by remember { mutableStateOf<String?>(null) }
                    AlertDialog(
                        onDismissRequest = { showPersonaDialog = false },
                        title = { Text("Per-Group Nickname") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Only applies inside this group. Never alters your global NEXA profile or exposes your phone number.", fontSize = 12.sp, color = subTextColor)
                                OutlinedTextField(
                                    value = draftPersona,
                                    onValueChange = { draftPersona = it; personaErr = null },
                                    label = { Text("Group Nickname (blank clears)") },
                                    placeholder = { Text("e.g. Sudesh · Android Dev") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                personaErr?.let { err -> Text(err, color = dangerColor, fontSize = 11.sp) }
                            }
                        },
                        confirmButton = {
                            Button(
                                onClick = {
                                    coroutineScope.launch {
                                        val res = nexaApp?.groupSyncRepository?.setGroupPersonaRemote(uiState.groupId, draftPersona)
                                        if (res?.isFailure == true) {
                                            personaErr = res.exceptionOrNull()?.message ?: "Invalid nickname"
                                        } else {
                                            personaVersion++
                                            showPersonaDialog = false
                                            snackbarHostState.showSnackbar("Group persona saved")
                                        }
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = accentMint)
                            ) {
                                Text("Save", color = Color.Black, fontWeight = FontWeight.Bold)
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showPersonaDialog = false }) { Text("Cancel") }
                        }
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Member List Section
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = cardColor,
                tonalElevation = 2.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${uiState.members.size} Members",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = textColor
                        )

                        Text(
                            text = "Max ${GroupConfig.MAX_GROUP_MEMBERS}",
                            fontSize = 12.sp,
                            color = subTextColor
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    OutlinedTextField(
                        value = memberQuery,
                        onValueChange = { memberQuery = it },
                        placeholder = { Text("Search name or NX-ID", fontSize = 12.sp) },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    uiState.members
                        .filter {
                            memberQuery.isBlank() ||
                                it.displayName.contains(memberQuery, ignoreCase = true) ||
                                it.userNxId.contains(memberQuery, ignoreCase = true)
                        }
                        .forEach { member ->
                        var showMemberOptions by remember { mutableStateOf(false) }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { showMemberOptions = true }
                                .padding(vertical = 8.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // Avatar with Live Green Presence Dot
                            Box(
                                contentAlignment = Alignment.BottomEnd,
                                modifier = Modifier.size(42.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .background(if (member.role == GroupConfig.ROLE_ADMIN) accentMint.copy(alpha = 0.2f) else Color(0x22FFFFFF)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = if (member.role == GroupConfig.ROLE_ADMIN) Icons.Default.AdminPanelSettings else Icons.Default.Person,
                                        contentDescription = null,
                                        tint = if (member.role == GroupConfig.ROLE_ADMIN) accentMint else textColor,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }

                                if (member.isOnline) {
                                    Box(
                                        modifier = Modifier
                                            .size(10.dp)
                                            .clip(CircleShape)
                                            .background(accentMint)
                                            .border(1.5.dp, cardColor, CircleShape)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.width(12.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = if (member.isCurrentUser) "${member.displayName} (You)" else member.displayName,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = textColor
                                    )
                                    if (member.role == GroupConfig.ROLE_ADMIN) {
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(accentMint.copy(alpha = 0.2f))
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                text = member.customTitle?.takeIf { it.isNotBlank() } ?: "Admin",
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = accentMint
                                            )
                                        }
                                        if (member.remainAnonymous) {
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .background(Color(0xFFA855F7).copy(alpha = 0.2f))
                                                    .padding(horizontal = 5.dp, vertical = 2.dp)
                                            ) {
                                                Text("Anon", fontSize = 9.sp, fontWeight = FontWeight.Bold, color = Color(0xFFA855F7))
                                            }
                                        }
                                    }
                                    if (member.restriction?.hasAnyRestriction() == true) {
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(dangerColor.copy(alpha = 0.18f))
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                text = member.restriction.summaryLabel(),
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = dangerColor
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = member.userNxId,
                                    fontSize = 11.sp,
                                    color = subTextColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            // Member Options (View Messages for anyone; governance actions for admins)
                            Box {
                                IconButton(
                                    onClick = { showMemberOptions = true },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.MoreVert,
                                        contentDescription = "Options",
                                        tint = subTextColor,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }

                                DropdownMenu(
                                    expanded = showMemberOptions,
                                    onDismissRequest = { showMemberOptions = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("View Messages in Group") },
                                        onClick = {
                                            showMemberOptions = false
                                            ViewByMemberHandoff.stash(
                                                groupId = uiState.groupId,
                                                memberNxId = member.userNxId,
                                                displayName = member.displayName
                                            )
                                            onOpenChat()
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Verify Safety Number") },
                                        onClick = {
                                            showMemberOptions = false
                                            safetyDialogTargetMember = member
                                        }
                                    )
                                    if (uiState.isCurrentUserAdmin && !member.isCurrentUser) {
                                        if (member.role != GroupConfig.ROLE_ADMIN) {
                                            DropdownMenuItem(
                                                text = { Text("Make Group Admin") },
                                                onClick = {
                                                    showMemberOptions = false
                                                    onPromoteAdmin(member.userNxId)
                                                }
                                            )
                                        } else {
                                            DropdownMenuItem(
                                                text = { Text("Dismiss as Admin") },
                                                onClick = {
                                                    showMemberOptions = false
                                                    onDemoteAdmin(member.userNxId)
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("Assign Custom Title") },
                                                onClick = {
                                                    showMemberOptions = false
                                                    titleDialogTargetMember = member
                                                }
                                            )
                                        }
                                        DropdownMenuItem(
                                            text = { Text("Restrict Member") },
                                            onClick = {
                                                showMemberOptions = false
                                                restrictDialogTargetMember = member
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Remove from Group", color = dangerColor) },
                                            onClick = {
                                                showMemberOptions = false
                                                onRemoveMember(member.userNxId)
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Past participants: members who left or were removed (WhatsApp-style log).
            if (uiState.pastMembers.isNotEmpty()) {
                Spacer(modifier = Modifier.height(14.dp))
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = cardColor,
                    tonalElevation = 2.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.History,
                                contentDescription = null,
                                tint = subTextColor,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "${uiState.pastMembers.size} Past participants",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = textColor
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Only visible to group members.",
                            fontSize = 11.sp,
                            color = subTextColor
                        )
                        Spacer(modifier = Modifier.height(10.dp))

                        for (past in uiState.pastMembers) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(32.dp)
                                        .clip(CircleShape)
                                        .background(Color(0x22FFFFFF)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Person,
                                        contentDescription = null,
                                        tint = subTextColor,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = past.displayName,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = textColor,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = buildString {
                                            append(past.userNxId)
                                            append(" · ")
                                            append(
                                                if (past.membershipState == GroupConfig.STATE_REMOVED) {
                                                    "Removed"
                                                } else {
                                                    "Left"
                                                }
                                            )
                                            past.leftAt?.takeIf { it > 0L }?.let { ts ->
                                                append(" · ")
                                                append(pastDateLabel(ts))
                                            }
                                        },
                                        fontSize = 11.sp,
                                        color = subTextColor,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Danger Zone: Exit Group
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = cardColor,
                tonalElevation = 2.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showLeaveGroupConfirm = true }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ExitToApp,
                        contentDescription = "Exit",
                        tint = dangerColor,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = "Exit Group",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = dangerColor
                    )
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }

    // Dialog: Edit Group Info (Admins only)
    if (showEditInfoDialog) {
        var editTitle by remember { mutableStateOf(uiState.title) }
        var editAbout by remember { mutableStateOf(uiState.about) }

        AlertDialog(
            onDismissRequest = { showEditInfoDialog = false },
            title = { Text("Edit Group Info") },
            text = {
                Column {
                    OutlinedTextField(
                        value = editTitle,
                        onValueChange = { editTitle = it },
                        label = { Text("Group Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = editAbout,
                        onValueChange = { editAbout = it },
                        label = { Text("Description / About") },
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onUpdateTitleAndAbout(editTitle, editAbout)
                        showEditInfoDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = accentMint)
                ) {
                    Text("Save", color = Color.Black)
                }
            },
            dismissButton = {
                TextButton(onClick = { showEditInfoDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Dialog: Group Settings & Permissions (Admins only)
    if (showGroupSettingsDialog) {
        var tempSendPerm by remember { mutableStateOf(uiState.sendPermission) }
        var tempReplyPerm by remember { mutableStateOf(uiState.replyPermission) }

        AlertDialog(
            onDismissRequest = { showGroupSettingsDialog = false },
            title = { Text("Group Settings") },
            text = {
                Column {
                    Text("Who can send messages?", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = tempSendPerm == GroupConfig.PERMISSION_EVERYONE,
                            onClick = { tempSendPerm = GroupConfig.PERMISSION_EVERYONE },
                            colors = RadioButtonDefaults.colors(selectedColor = accentMint)
                        )
                        Text("Everyone", fontSize = 13.sp)
                        Spacer(modifier = Modifier.width(16.dp))
                        RadioButton(
                            selected = tempSendPerm == GroupConfig.PERMISSION_ADMINS_ONLY,
                            onClick = { tempSendPerm = GroupConfig.PERMISSION_ADMINS_ONLY },
                            colors = RadioButtonDefaults.colors(selectedColor = accentMint)
                        )
                        Text("Admins Only", fontSize = 13.sp)
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Text("Who can reply to messages?", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = tempReplyPerm == GroupConfig.PERMISSION_EVERYONE,
                            onClick = { tempReplyPerm = GroupConfig.PERMISSION_EVERYONE },
                            colors = RadioButtonDefaults.colors(selectedColor = accentMint)
                        )
                        Text("Everyone", fontSize = 13.sp)
                        Spacer(modifier = Modifier.width(16.dp))
                        RadioButton(
                            selected = tempReplyPerm == GroupConfig.PERMISSION_ADMINS_ONLY,
                            onClick = { tempReplyPerm = GroupConfig.PERMISSION_ADMINS_ONLY },
                            colors = RadioButtonDefaults.colors(selectedColor = accentMint)
                        )
                        Text("Admins Only", fontSize = 13.sp)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onUpdatePermissions(tempSendPerm, tempReplyPerm, uiState.newMemberHistoryMode)
                        showGroupSettingsDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = accentMint)
                ) {
                    Text("Apply", color = Color.Black)
                }
            },
            dismissButton = {
                TextButton(onClick = { showGroupSettingsDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Dialog: Add Member with History Snapshot
    if (showAddMemberDialog) {
        var newMemberNxId by remember { mutableStateOf("") }

        AlertDialog(
            onDismissRequest = { showAddMemberDialog = false },
            title = { Text("Add Group Member") },
            text = {
                Column {
                    Text("Enter the NEXA ID or select a contact:", fontSize = 13.sp, color = subTextColor)
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = newMemberNxId,
                        onValueChange = { newMemberNxId = it },
                        label = { Text("NX-ID") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (newMemberNxId.isNotBlank()) {
                            showShareHistorySheetForMember = newMemberNxId.trim()
                            showAddMemberDialog = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = accentMint)
                ) {
                    Text("Next", color = Color.Black)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddMemberDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Dialog: History Snapshot Option for New Member (constrained by the admin history mode)
    showShareHistorySheetForMember?.let { targetNxId ->
        val mode = historyModeOf(uiState.newMemberHistoryMode)
        var shareDays by remember { mutableIntStateOf(30) }

        AlertDialog(
            onDismissRequest = { showShareHistorySheetForMember = null },
            title = { Text("Share Group History?") },
            text = {
                Column {
                    if (mode == NewMemberHistoryMode.HIDDEN) {
                        Text(
                            "Earlier messages are hidden for new members. This member will only see messages sent after joining.",
                            fontSize = 13.sp,
                            color = subTextColor
                        )
                    } else {
                        Text(
                            "New members can read past text messages (prior media expired). Only text is shared; earlier media stays expired and can never be downloaded.",
                            fontSize = 13.sp,
                            color = subTextColor
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(
                                selected = shareDays == 0,
                                onClick = { shareDays = 0 },
                                colors = RadioButtonDefaults.colors(selectedColor = accentMint)
                            )
                            Text("No previous text history (Fresh start)", fontSize = 13.sp)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(
                                selected = shareDays == 7,
                                onClick = { shareDays = 7 },
                                colors = RadioButtonDefaults.colors(selectedColor = accentMint)
                            )
                            Text("Last 7 Days", fontSize = 13.sp)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(
                                selected = shareDays == 30,
                                onClick = { shareDays = 30 },
                                colors = RadioButtonDefaults.colors(selectedColor = accentMint)
                            )
                            Text("Last 30 Days (Recommended)", fontSize = 13.sp)
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val range = when (shareDays) {
                            7 -> com.nexa.app.core.group.HistoryRangeType.LAST_7_DAYS
                            30 -> com.nexa.app.core.group.HistoryRangeType.LAST_30_DAYS
                            else -> com.nexa.app.core.group.HistoryRangeType.ALL_AVAILABLE
                        }
                        val options = if (mode == NewMemberHistoryMode.TEXT_ONLY) {
                            HistorySnapshotOptions(
                                shareHistory = true,
                                // Text only - no media so no CEK/URL can ever be shared.
                                contentFilters = com.nexa.app.core.group.HistoryContentFilters(
                                    includeText = true,
                                    includeImages = false,
                                    includeVideos = false,
                                    includeDocuments = false,
                                    includeGifsMemes = false,
                                    includeVoice = false
                                ),
                                rangeType = range
                            )
                        } else {
                            HistorySnapshotOptions(shareHistory = false)
                        }
                        onAddMemberWithHistory(targetNxId, options)
                        showShareHistorySheetForMember = null
                        Toast.makeText(context, "Member added successfully", Toast.LENGTH_SHORT).show()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = accentMint)
                ) {
                    Text("Confirm & Add", color = Color.Black)
                }
            },
            dismissButton = {
                TextButton(onClick = { showShareHistorySheetForMember = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Dialog: Invite via QR & Link
    if (showInviteDialog) {
        AlertDialog(
            onDismissRequest = { showInviteDialog = false },
            title = { Text("Invite to Group") },
            text = {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        modifier = Modifier
                            .size(140.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color.White)
                            .padding(12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.QrCode,
                            contentDescription = "QR Code",
                            tint = Color.Black,
                            modifier = Modifier.size(110.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = uiState.inviteToken,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = accentMint
                    )
                }
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    Button(
                        onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            clipboard?.setPrimaryClip(ClipData.newPlainText("Group Invite", uiState.inviteToken))
                            Toast.makeText(context, "Invite link copied", Toast.LENGTH_SHORT).show()
                            showInviteDialog = false
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = accentMint)
                    ) {
                        Text("Copy Link", color = Color.Black)
                    }
                    if (uiState.isCurrentUserAdmin) {
                        Spacer(modifier = Modifier.height(4.dp))
                        TextButton(
                            onClick = {
                                onRegenerateInviteToken()
                                Toast.makeText(context, "Old link revoked. New invite generated.", Toast.LENGTH_SHORT).show()
                            }
                        ) {
                            Text("Revoke & Regenerate Link", color = dangerColor, fontSize = 12.sp)
                        }
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showInviteDialog = false }) {
                    Text("Close")
                }
            }
        )
    }

    // Dialog: Group Status Announcement (24-Hour Auto-Purge)
    if (showGroupStatusDialog) {
        val statusMgr = com.nexa.app.core.group.GroupStatusManager.getInstance()
        val canPostStatus = uiState.isCurrentUserAdmin || statusMgr.canEveryonePostGroupStatus(uiState.groupId)
        val nexaApp = context.applicationContext as? com.nexa.app.NexaApplication
        val myNxId = nexaApp?.secureStorage?.getActiveNxId().orEmpty()
        var announcementText by remember { mutableStateOf("") }
        var statusRefresh by remember { mutableIntStateOf(0) }
        val activeAnnouncements = remember(uiState.groupId, statusRefresh) {
            statusMgr.getActiveGroupAnnouncements(uiState.groupId)
        }

        AlertDialog(
            onDismissRequest = { showGroupStatusDialog = false },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Circle,
                        contentDescription = null,
                        tint = accentMint,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(if (canPostStatus) "Post 24h Group Status" else "24h Group Statuses")
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (canPostStatus) {
                        Text(
                            text = "Encrypted with group Sender Keys. Auto-purges in 24h with zero permanent cloud storage.",
                            fontSize = 13.sp,
                            color = subTextColor
                        )
                        OutlinedTextField(
                            value = announcementText,
                            onValueChange = { announcementText = it },
                            label = { Text("Status message") },
                            placeholder = { Text("e.g. Tomorrow meeting at 10 AM") },
                            singleLine = false,
                            maxLines = 3,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    if (activeAnnouncements.isNotEmpty()) {
                        Text(
                            text = "Active 24h Statuses (${activeAnnouncements.size})",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = textColor
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            activeAnnouncements.forEach { a ->
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color(0x22FFFFFF))
                                        .padding(10.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = a.text ?: "",
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                color = textColor
                                            )
                                            Spacer(modifier = Modifier.height(4.dp))
                                            Text(
                                                text = "Posted by ${a.senderName} · 24h auto-purge",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = accentMint,
                                                fontSize = 11.sp
                                            )
                                        }
                                        if (uiState.isCurrentUserAdmin || a.senderNxId == myNxId) {
                                            TextButton(
                                                onClick = {
                                                    statusMgr.revokeGroupStatus(
                                                        uiState.groupId,
                                                        a.id,
                                                        myNxId,
                                                        uiState.isCurrentUserAdmin
                                                    )
                                                    statusRefresh++
                                                    Toast.makeText(context, "Group status revoked", Toast.LENGTH_SHORT).show()
                                                }
                                            ) {
                                                Text("Revoke", color = dangerColor, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } else if (!canPostStatus) {
                        Text(
                            text = "No active 24h group statuses.\nAdmins currently restrict status posting to Admins Only.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = subTextColor
                        )
                    }
                }
            },
            confirmButton = {
                if (canPostStatus) {
                    Button(
                        onClick = {
                            if (announcementText.isNotBlank()) {
                                onPostAnnouncement(announcementText.trim())
                                Toast.makeText(context, "24h Group Status posted", Toast.LENGTH_SHORT).show()
                                showGroupStatusDialog = false
                            }
                        },
                        enabled = announcementText.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(containerColor = accentMint),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("Post Status", color = Color.Black, fontWeight = FontWeight.Bold)
                    }
                } else {
                    Button(
                        onClick = { showGroupStatusDialog = false },
                        colors = ButtonDefaults.buttonColors(containerColor = accentMint),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("OK", color = Color.Black)
                    }
                }
            },
            dismissButton = {
                if (canPostStatus) {
                    TextButton(onClick = { showGroupStatusDialog = false }) {
                        Text("Cancel")
                    }
                }
            }
        )
    }

    // Dialog: Leave Group Confirmation
    if (showLeaveGroupConfirm) {
        AlertDialog(
            onDismissRequest = { showLeaveGroupConfirm = false },
            title = { Text("Exit Group?") },
            text = { Text("You will no longer receive new messages from this group. Key epoch will rotate.") },
            confirmButton = {
                Button(
                    onClick = {
                        showLeaveGroupConfirm = false
                        onLeaveGroup()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = dangerColor)
                ) {
                    Text("Leave", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { showLeaveGroupConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showCreateTopicDialog) {
        CreateTopicDialog(
            onDismiss = { showCreateTopicDialog = false },
            onCreateTopic = { title, emoji ->
                showCreateTopicDialog = false
                onCreateTopic(title, emoji)
            }
        )
    }

    if (showEditRulesDialog) {
        var rulesInput by remember(uiState.rulesText) { mutableStateOf(uiState.rulesText) }
        AlertDialog(
            onDismissRequest = { showEditRulesDialog = false },
            title = { Text("Group Rules (/rules)") },
            text = {
                OutlinedTextField(
                    value = rulesInput,
                    onValueChange = { rulesInput = it },
                    label = { Text("Community guidelines") },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    onSetRulesText(rulesInput.trim())
                    showEditRulesDialog = false
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showEditRulesDialog = false }) { Text("Cancel") }
            }
        )
    }

    titleDialogTargetMember?.let { target ->
        var titleInput by remember(target.userNxId) { mutableStateOf(target.customTitle.orEmpty()) }
        AlertDialog(
            onDismissRequest = { titleDialogTargetMember = null },
            title = { Text("Admin Title · ${target.displayName}") },
            text = {
                OutlinedTextField(
                    value = titleInput,
                    onValueChange = { if (it.length <= 24) titleInput = it },
                    label = { Text("Custom Title (e.g. Founder, Tech Lead)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    onSetCustomAdminTitle(target.userNxId, titleInput.trim())
                    titleDialogTargetMember = null
                }) { Text("Save Title") }
            },
            dismissButton = {
                TextButton(onClick = { titleDialogTargetMember = null }) { Text("Cancel") }
            }
        )
    }

    restrictDialogTargetMember?.let { target ->
        RestrictMemberDialog(
            memberName = target.displayName,
            initial = target.restriction,
            onDismiss = { restrictDialogTargetMember = null },
            onConfirm = { canText, canMedia, canLinks, canPolls, duration ->
                restrictDialogTargetMember = null
                onRestrictMember(target.userNxId, canText, canMedia, canLinks, canPolls, duration)
            }
        )
    }

    safetyDialogTargetMember?.let { target ->
        val app = context.applicationContext as? com.nexa.app.NexaApplication
        val localNxId = app?.secureStorage?.getActiveNxId() ?: "NX-LOCAL"
        val localPubHex = runCatching {
            app?.let { it.keystoreManager.getOrCreateIdentityKeyPair(it.secureStorage).publicKeyHex }
        }.getOrNull().orEmpty()
        var peerPubHex by remember(target.userNxId) { mutableStateOf(target.userNxId) }
        androidx.compose.runtime.LaunchedEffect(target.userNxId) {
            val cached = runCatching {
                app?.database?.contactDao()?.getContact(target.userNxId)?.publicKeyHex
            }.getOrNull()
            if (!cached.isNullOrBlank()) peerPubHex = cached
        }
        SafetyNumberVerificationDialog(
            localNxId = localNxId,
            localPublicKeyHex = localPubHex,
            peerNxId = target.userNxId,
            peerDisplayName = target.displayName,
            peerPublicKeyHex = peerPubHex,
            onDismiss = { safetyDialogTargetMember = null }
        )
    }
}

@Composable
private fun QuickActionButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit
) {
    val isDark = isSystemInDarkTheme()
    val accentMint = Color(0xFF34D399)
    val textColor = if (isDark) Color(0xFFF1F5F9) else Color(0xFF0F172A)

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(accentMint.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = accentMint,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = label,
            fontSize = 11.sp,
            color = textColor,
            fontWeight = FontWeight.Medium
        )
    }
}
