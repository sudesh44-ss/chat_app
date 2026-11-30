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
import com.nexa.app.presentation.common.glass.NexaGlassSurface

/**
 * Bulk Multi-Selection Context Menu.
 *
 * Exclusively provides bulk operations across all selected conversations:
 * 1. Pin / Unpin Selected
 * 2. Select All / Deselect All
 * 3. Silent Notifications / Unmute Selected
 * 4. Mark as Read / Mark as Unread
 * 5. Clear Selected Chats
 * 6. Archive / Unarchive Selected
 * 7. Delete Selected
 */
@Composable
fun NexaBulkContextMenu(
    selectedCount: Int,
    allPinned: Boolean = false,
    allSelected: Boolean = false,
    allMuted: Boolean = false,
    hasUnread: Boolean = false,
    allArchived: Boolean = false,
    onDismiss: () -> Unit,
    onTogglePinSelected: () -> Unit,
    onToggleSelectAll: () -> Unit,
    onToggleMuteSelected: () -> Unit,
    onToggleReadSelected: () -> Unit,
    onClearSelectedChats: () -> Unit,
    onToggleArchiveSelected: () -> Unit,
    onDeleteSelectedChats: () -> Unit
) {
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
                    // Header: Selected Count
                    Text(
                        text = "$selectedCount Selected",
                        style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))

                    // 1. Pin / Unpin Selected
                    ContextMenuItemRow(
                        label = if (allPinned) "Unpin Selected" else "Pin Selected",
                        iconRes = R.drawable.ic_nexa_pin,
                        onClick = { onDismiss(); onTogglePinSelected() }
                    )

                    // 2. Select All / Deselect All
                    ContextMenuItemRow(
                        label = if (allSelected) "Deselect All" else "Select All",
                        iconRes = R.drawable.ic_nexa_select,
                        onClick = { onDismiss(); onToggleSelectAll() }
                    )

                    // 3. Silent Notifications / Unmute Selected
                    ContextMenuItemRow(
                        label = if (allMuted) "Unmute Selected" else "Silent Notifications",
                        iconRes = if (allMuted) R.drawable.ic_nexa_bell else R.drawable.ic_nexa_mute,
                        onClick = { onDismiss(); onToggleMuteSelected() }
                    )

                    // 4. Mark as Read / Mark as Unread
                    ContextMenuItemRow(
                        label = if (hasUnread) "Mark as Read" else "Mark as Unread",
                        iconRes = R.drawable.ic_nexa_mark_read,
                        onClick = { onDismiss(); onToggleReadSelected() }
                    )

                    // 5. Clear Selected Chats
                    ContextMenuItemRow(
                        label = "Clear Selected Chats",
                        iconRes = R.drawable.ic_nexa_clear_chat,
                        onClick = { onDismiss(); onClearSelectedChats() }
                    )

                    // 6. Archive Selected
                    ContextMenuItemRow(
                        label = if (allArchived) "Unarchive Selected" else "Archive Selected",
                        iconRes = R.drawable.ic_nexa_archive,
                        onClick = { onDismiss(); onToggleArchiveSelected() }
                    )

                    // 7. Delete Selected
                    ContextMenuItemRow(
                        label = "Delete Selected",
                        iconRes = R.drawable.ic_nexa_delete,
                        tint = MaterialTheme.colorScheme.error,
                        onClick = { onDismiss(); onDeleteSelectedChats() }
                    )
                }
            }
        }
    }
}
