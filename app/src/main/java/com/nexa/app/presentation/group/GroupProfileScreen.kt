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
import kotlinx.coroutines.launch

data class GroupMemberUiModel(
    val userNxId: String,
    val displayName: String,
    val role: String, // ADMIN, MEMBER
    val isCurrentUser: Boolean = false,
    val avatarUrl: String? = null,
    val isOnline: Boolean = false
)

data class GroupProfileUiState(
    val groupId: String,
    val title: String,
    val about: String,
    val avatarUrl: String? = null,
    val inviteToken: String = "nexa.me/join/grp_78192a",
    val sendPermission: String = GroupConfig.PERMISSION_EVERYONE,
    val replyPermission: String = GroupConfig.PERMISSION_EVERYONE,
    val notificationMode: String = "ALL", // ALL, MENTIONS, SILENT
    val members: List<GroupMemberUiModel> = emptyList(),
    val pinnedMessagesCount: Int = 3,
    val sharedMediaCount: Int = 14,
    val sharedFilesCount: Int = 8,
    val sharedLinksCount: Int = 5,
    val isCurrentUserAdmin: Boolean = true,
    val addedByName: String? = null,
    val hasSharedHistory: Boolean = false
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupProfileScreen(
    uiState: GroupProfileUiState,
    onBack: () -> Unit,
    onOpenChat: () -> Unit = {},
    onUpdateTitleAndAbout: (String, String) -> Unit,
    onUpdatePermissions: (sendPerm: String, replyPerm: String) -> Unit,
    onAddMemberWithHistory: (String, HistorySnapshotOptions) -> Unit,
    onPromoteAdmin: (String) -> Unit,
    onDemoteAdmin: (String) -> Unit,
    onRemoveMember: (String) -> Unit,
    onLeaveGroup: () -> Unit,
    onRegenerateInviteToken: () -> Unit = {},
    onPostAnnouncement: (String) -> Unit = {},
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
    var isMuted by remember { mutableStateOf(false) }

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
                            icon = Icons.Default.Circle,
                            label = if (uiState.isCurrentUserAdmin) "Post Status" else "Status",
                            onClick = {
                                showGroupStatusDialog = true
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
                                icon = Icons.Default.Add,
                                label = "+ Add Member",
                                onClick = {
                                    if (uiState.members.size >= GroupConfig.MAX_GROUP_MEMBERS) {
                                        Toast.makeText(context, "Member limit reached (${GroupConfig.MAX_GROUP_MEMBERS}/${GroupConfig.MAX_GROUP_MEMBERS})", Toast.LENGTH_SHORT).show()
                                    } else {
                                        showAddMemberDialog = true
                                    }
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
                                        .clickable { onUpdatePermissions(GroupConfig.PERMISSION_EVERYONE, uiState.replyPermission) }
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
                                        .clickable { onUpdatePermissions(GroupConfig.PERMISSION_ADMINS_ONLY, uiState.replyPermission) }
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
                                        .clickable { onUpdatePermissions(uiState.sendPermission, GroupConfig.PERMISSION_EVERYONE) }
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
                                        .clickable { onUpdatePermissions(uiState.sendPermission, GroupConfig.PERMISSION_ADMINS_ONLY) }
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

                    uiState.members.forEach { member ->
                        var showMemberOptions by remember { mutableStateOf(false) }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    if (uiState.isCurrentUserAdmin && !member.isCurrentUser) {
                                        showMemberOptions = true
                                    }
                                }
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
                                                text = "Admin",
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = accentMint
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

                            // Admin Actions Dropdown (Only for Admins managing OTHER members)
                            if (uiState.isCurrentUserAdmin && !member.isCurrentUser) {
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
                                        }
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
                        onUpdatePermissions(tempSendPerm, tempReplyPerm)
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

    // Dialog: History Snapshot Option for New Member
    showShareHistorySheetForMember?.let { targetNxId ->
        var shareDays by remember { mutableIntStateOf(30) }
        var includeMedia by remember { mutableStateOf(true) }

        AlertDialog(
            onDismissRequest = { showShareHistorySheetForMember = null },
            title = { Text("Share Group History?") },
            text = {
                Column {
                    Text("Choose how much previous chat history this new member can view upon joining:", fontSize = 13.sp, color = subTextColor)
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = shareDays == 0,
                            onClick = { shareDays = 0 },
                            colors = RadioButtonDefaults.colors(selectedColor = accentMint)
                        )
                        Text("No previous history (Fresh start)", fontSize = 13.sp)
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
            },
            confirmButton = {
                Button(
                    onClick = {
                        val range = when (shareDays) {
                            7 -> com.nexa.app.core.group.HistoryRangeType.LAST_7_DAYS
                            30 -> com.nexa.app.core.group.HistoryRangeType.LAST_30_DAYS
                            else -> com.nexa.app.core.group.HistoryRangeType.ALL_AVAILABLE
                        }
                        val options = HistorySnapshotOptions(
                            shareHistory = true,
                            contentFilters = com.nexa.app.core.group.HistoryContentFilters(
                                includeImages = includeMedia,
                                includeVideos = includeMedia
                            ),
                            rangeType = range
                        )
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

    // Dialog: Group Status Announcement (Section 9)
    if (showGroupStatusDialog) {
        var announcementText by remember { mutableStateOf("") }
        val activeAnnouncements = remember(uiState.groupId) {
            com.nexa.app.core.group.GroupStatusManager.getInstance().getActiveGroupAnnouncements(uiState.groupId)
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
                    Text(if (uiState.isCurrentUserAdmin) "Group Status Announcement" else "Group Announcements")
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (uiState.isCurrentUserAdmin) {
                        Text(
                            text = "Post a group announcement to all members. Automatically expires in 24 hours.",
                            fontSize = 13.sp,
                            color = subTextColor
                        )
                        OutlinedTextField(
                            value = announcementText,
                            onValueChange = { announcementText = it },
                            label = { Text("Announcement message") },
                            placeholder = { Text("e.g. Tomorrow meeting at 10 AM") },
                            singleLine = false,
                            maxLines = 3,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    if (activeAnnouncements.isNotEmpty()) {
                        Text(
                            text = "Active Announcements (${activeAnnouncements.size})",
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
                                    Column {
                                        Text(
                                            text = a.text ?: "",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            color = textColor
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = "Posted by ${a.senderName} · Expires in 24h",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = accentMint,
                                            fontSize = 11.sp
                                        )
                                    }
                                }
                            }
                        }
                    } else if (!uiState.isCurrentUserAdmin) {
                        Text(
                            text = "No active group announcements at this time.\nOnly admins can post announcements.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = subTextColor
                        )
                    }
                }
            },
            confirmButton = {
                if (uiState.isCurrentUserAdmin) {
                    Button(
                        onClick = {
                            if (announcementText.isNotBlank()) {
                                onPostAnnouncement(announcementText.trim())
                                Toast.makeText(context, "Announcement posted (Expires in 24h)", Toast.LENGTH_SHORT).show()
                                showGroupStatusDialog = false
                            }
                        },
                        enabled = announcementText.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(containerColor = accentMint),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("Post Update", color = Color.Black, fontWeight = FontWeight.Bold)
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
                if (uiState.isCurrentUserAdmin) {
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
