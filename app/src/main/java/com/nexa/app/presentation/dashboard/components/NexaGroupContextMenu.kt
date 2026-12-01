package com.nexa.app.presentation.dashboard.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nexa.app.R
import com.nexa.app.core.theme.NexaGlassTokens
import com.nexa.app.domain.model.ChatConversation
import com.nexa.app.presentation.common.glass.NexaGlassSurface

/**
 * Group Context Menu (Long Press).
 *
 * Ordered list:
 * 1. View Group Info
 * 2. Pin / Unpin
 * 3. Select All
 * 4. Silent Notifications / Unmute
 * 5. Mark as Read / Unread
 * 6. Clear Chat
 * 7. Archive / Unarchive
 * 8. Exit Group
 * 9. Delete Group (optional)
 */
@Composable
fun NexaGroupContextMenu(
    chat: ChatConversation,
    isPinned: Boolean = false,
    isMuted: Boolean = false,
    isArchived: Boolean = chat.isArchived,
    onDismiss: () -> Unit,
    onViewGroup: () -> Unit,
    onTogglePin: () -> Unit,
    onSelectAll: () -> Unit,
    onToggleMute: () -> Unit,
    onViewGroupStatus: (() -> Unit)? = null,
    onToggleRead: () -> Unit,
    onClearChat: () -> Unit,
    onArchive: () -> Unit,
    onLeaveGroup: () -> Unit,
    onDeleteGroup: (() -> Unit)? = null
) {
    val isUnread = chat.unreadCount > 0 || chat.hasManualUnread

    Dialog(
        onDismissRequest = onDismiss,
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
                    // Header: Group Title
                    Text(
                        text = chat.participantName,
                        style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))

                    // 1. View Group Info
                    ContextMenuItemRow(
                        label = "View Group Info",
                        iconRes = R.drawable.ic_nexa_groups,
                        onClick = { onDismiss(); onViewGroup() }
                    )

                    // 2. Pin / Unpin
                    ContextMenuItemRow(
                        label = if (isPinned) "Unpin" else "Pin",
                        iconRes = R.drawable.ic_nexa_pin,
                        onClick = { onDismiss(); onTogglePin() }
                    )

                    // 3. Select All
                    ContextMenuItemRow(
                        label = "Select All",
                        iconRes = R.drawable.ic_nexa_select,
                        onClick = { onDismiss(); onSelectAll() }
                    )

                    // 4. Silent Notifications / Unmute
                    ContextMenuItemRow(
                        label = if (isMuted) "Unmute" else "Silent Notifications",
                        iconRes = if (isMuted) R.drawable.ic_nexa_bell else R.drawable.ic_nexa_mute,
                        onClick = { onDismiss(); onToggleMute() }
                    )

                    // 5. View Group Status
                    if (onViewGroupStatus != null) {
                        ContextMenuItemRow(
                            label = "View Group Status",
                            iconRes = R.drawable.ic_nexa_clock_fading,
                            onClick = { onDismiss(); onViewGroupStatus() }
                        )
                    }

                    // 6. Mark as Read / Unread
                    ContextMenuItemRow(
                        label = if (isUnread) "Mark as Read" else "Mark as Unread",
                        iconRes = R.drawable.ic_nexa_mark_read,
                        onClick = { onDismiss(); onToggleRead() }
                    )

                    // 6. Clear Chat
                    ContextMenuItemRow(
                        label = "Clear Chat",
                        iconRes = R.drawable.ic_nexa_clear_chat,
                        onClick = { onDismiss(); onClearChat() }
                    )

                    // 7. Archive / Unarchive
                    ContextMenuItemRow(
                        label = if (isArchived) "Unarchive" else "Archive",
                        iconRes = R.drawable.ic_nexa_archive,
                        onClick = { onDismiss(); onArchive() }
                    )

                    // 8. Exit Group
                    ContextMenuItemRow(
                        label = "Exit Group",
                        iconRes = R.drawable.ic_nexa_leave_group,
                        tint = MaterialTheme.colorScheme.error,
                        onClick = { onDismiss(); onLeaveGroup() }
                    )

                    // 9. Delete Group (if supported)
                    if (onDeleteGroup != null) {
                        ContextMenuItemRow(
                            label = "Delete Group",
                            iconRes = R.drawable.ic_nexa_delete,
                            tint = MaterialTheme.colorScheme.error,
                            onClick = { onDismiss(); onDeleteGroup() }
                        )
                    }
                }
            }
        }
    }
}
