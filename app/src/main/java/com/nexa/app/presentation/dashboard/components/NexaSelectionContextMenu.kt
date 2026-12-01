package com.nexa.app.presentation.dashboard.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexa.app.R
import com.nexa.app.domain.model.ChatConversation

enum class SelectionMenuActionType {
    VIEW_CONTACT,
    VIEW_GROUP_INFO,
    PIN_OR_UNPIN,
    SELECT_ALL_OR_DESELECT,
    BLOCK_OR_UNBLOCK,
    MUTE_OR_UNMUTE,
    VIEW_STATUS,
    VIEW_GROUP_STATUS,
    MARK_READ_OR_UNREAD,
    CLEAR_CHAT,
    ARCHIVE_OR_UNARCHIVE,
    EXIT_GROUP,
    DELETE
}

data class SelectionMenuItem(
    val type: SelectionMenuActionType,
    val label: String,
    @DrawableRes val iconRes: Int,
    val isDestructive: Boolean = false
)

fun isGroupConversation(chat: ChatConversation): Boolean {
    return chat.isGroup ||
        chat.conversationId.contains("group", ignoreCase = true) ||
        chat.participantNxId.startsWith("GRP-", ignoreCase = true) ||
        chat.participantNxId.contains("GROUP", ignoreCase = true)
}

/**
 * Pure deterministic builder for context-aware selection menu actions across
 * Single 1-to-1 Chat, Single Group, and Multi-Select / Select-All states.
 */
fun buildSelectionMenuItems(
    selectedConversations: List<ChatConversation>,
    allDisplayedCount: Int,
    isSingleContactBlocked: Boolean = false
): List<SelectionMenuItem> {
    if (selectedConversations.isEmpty()) return emptyList()

    val allSelected = allDisplayedCount > 0 && selectedConversations.size >= allDisplayedCount

    if (selectedConversations.size == 1) {
        val chat = selectedConversations.first()
        val isUnread = chat.unreadCount > 0 || chat.hasManualUnread
        val isGroup = isGroupConversation(chat)

        return if (isGroup) {
            listOf(
                SelectionMenuItem(
                    type = SelectionMenuActionType.VIEW_GROUP_INFO,
                    label = "View Group Info",
                    iconRes = R.drawable.ic_nexa_groups
                ),
                SelectionMenuItem(
                    type = SelectionMenuActionType.PIN_OR_UNPIN,
                    label = if (chat.isPinned) "Unpin" else "Pin",
                    iconRes = R.drawable.ic_nexa_pin
                ),
                SelectionMenuItem(
                    type = SelectionMenuActionType.SELECT_ALL_OR_DESELECT,
                    label = if (allSelected && allDisplayedCount > 1) "Deselect All" else "Select All",
                    iconRes = R.drawable.ic_nexa_select
                ),
                SelectionMenuItem(
                    type = SelectionMenuActionType.MUTE_OR_UNMUTE,
                    label = if (chat.isMuted) "Unmute" else "Silent Notifications",
                    iconRes = if (chat.isMuted) R.drawable.ic_nexa_bell else R.drawable.ic_nexa_mute
                ),
                SelectionMenuItem(
                    type = SelectionMenuActionType.VIEW_GROUP_STATUS,
                    label = "View Group Status",
                    iconRes = R.drawable.ic_nexa_clock_fading
                ),
                SelectionMenuItem(
                    type = SelectionMenuActionType.MARK_READ_OR_UNREAD,
                    label = if (isUnread) "Mark as Read" else "Mark as Unread",
                    iconRes = R.drawable.ic_nexa_mark_read
                ),
                SelectionMenuItem(
                    type = SelectionMenuActionType.CLEAR_CHAT,
                    label = "Clear Chat",
                    iconRes = R.drawable.ic_nexa_clear_chat
                ),
                SelectionMenuItem(
                    type = SelectionMenuActionType.ARCHIVE_OR_UNARCHIVE,
                    label = if (chat.isArchived) "Unarchive" else "Archive",
                    iconRes = R.drawable.ic_nexa_archive
                ),
                SelectionMenuItem(
                    type = SelectionMenuActionType.EXIT_GROUP,
                    label = "Exit Group",
                    iconRes = R.drawable.ic_nexa_leave_group,
                    isDestructive = true
                ),
                SelectionMenuItem(
                    type = SelectionMenuActionType.DELETE,
                    label = "Delete",
                    iconRes = R.drawable.ic_nexa_delete,
                    isDestructive = true
                )
            )
        } else {
            listOf(
                SelectionMenuItem(
                    type = SelectionMenuActionType.VIEW_CONTACT,
                    label = "View Contact",
                    iconRes = R.drawable.ic_nexa_view_contact
                ),
                SelectionMenuItem(
                    type = SelectionMenuActionType.PIN_OR_UNPIN,
                    label = if (chat.isPinned) "Unpin" else "Pin",
                    iconRes = R.drawable.ic_nexa_pin
                ),
                SelectionMenuItem(
                    type = SelectionMenuActionType.SELECT_ALL_OR_DESELECT,
                    label = if (allSelected && allDisplayedCount > 1) "Deselect All" else "Select All",
                    iconRes = R.drawable.ic_nexa_select
                ),
                SelectionMenuItem(
                    type = SelectionMenuActionType.BLOCK_OR_UNBLOCK,
                    label = if (isSingleContactBlocked) "Unblock" else "Block",
                    iconRes = R.drawable.ic_nexa_block,
                    isDestructive = !isSingleContactBlocked
                ),
                SelectionMenuItem(
                    type = SelectionMenuActionType.MUTE_OR_UNMUTE,
                    label = if (chat.isMuted) "Unmute" else "Silent Notifications",
                    iconRes = if (chat.isMuted) R.drawable.ic_nexa_bell else R.drawable.ic_nexa_mute
                ),
                SelectionMenuItem(
                    type = SelectionMenuActionType.VIEW_STATUS,
                    label = "View Status",
                    iconRes = R.drawable.ic_nexa_clock_fading
                ),
                SelectionMenuItem(
                    type = SelectionMenuActionType.MARK_READ_OR_UNREAD,
                    label = if (isUnread) "Mark as Read" else "Mark as Unread",
                    iconRes = R.drawable.ic_nexa_mark_read
                ),
                SelectionMenuItem(
                    type = SelectionMenuActionType.CLEAR_CHAT,
                    label = "Clear Chat",
                    iconRes = R.drawable.ic_nexa_clear_chat
                ),
                SelectionMenuItem(
                    type = SelectionMenuActionType.ARCHIVE_OR_UNARCHIVE,
                    label = if (chat.isArchived) "Unarchive" else "Archive",
                    iconRes = R.drawable.ic_nexa_archive
                ),
                SelectionMenuItem(
                    type = SelectionMenuActionType.DELETE,
                    label = "Delete",
                    iconRes = R.drawable.ic_nexa_delete,
                    isDestructive = true
                )
            )
        }
    }

    // Multi-Select / Select-All: strictly hide single-entity options and surface only bulk actions
    val allPinned = selectedConversations.all { it.isPinned }
    val allMuted = selectedConversations.all { it.isMuted }
    val hasUnread = selectedConversations.any { it.unreadCount > 0 || it.hasManualUnread }
    val allArchived = selectedConversations.all { it.isArchived }

    return listOf(
        SelectionMenuItem(
            type = SelectionMenuActionType.PIN_OR_UNPIN,
            label = if (allPinned) "Unpin Selected" else "Pin Selected",
            iconRes = R.drawable.ic_nexa_pin
        ),
        SelectionMenuItem(
            type = SelectionMenuActionType.SELECT_ALL_OR_DESELECT,
            label = if (allSelected) "Deselect All" else "Select All",
            iconRes = R.drawable.ic_nexa_select
        ),
        SelectionMenuItem(
            type = SelectionMenuActionType.MUTE_OR_UNMUTE,
            label = if (allMuted) "Unmute Selected" else "Silent Notifications",
            iconRes = if (allMuted) R.drawable.ic_nexa_bell else R.drawable.ic_nexa_mute
        ),
        SelectionMenuItem(
            type = SelectionMenuActionType.MARK_READ_OR_UNREAD,
            label = if (hasUnread) "Mark as Read" else "Mark as Unread",
            iconRes = R.drawable.ic_nexa_mark_read
        ),
        SelectionMenuItem(
            type = SelectionMenuActionType.CLEAR_CHAT,
            label = "Clear Selected Chats",
            iconRes = R.drawable.ic_nexa_clear_chat
        ),
        SelectionMenuItem(
            type = SelectionMenuActionType.ARCHIVE_OR_UNARCHIVE,
            label = if (allArchived) "Unarchive Selected" else "Archive Selected",
            iconRes = R.drawable.ic_nexa_archive
        ),
        SelectionMenuItem(
            type = SelectionMenuActionType.DELETE,
            label = "Delete Selected",
            iconRes = R.drawable.ic_nexa_delete,
            isDestructive = true
        )
    )
}

/**
 * Floating dark-slate Liquid Glass contextual popup used both beside the long-pressed row
 * and beneath the top-right 3-dots (⋮) button in the selection toolbar.
 */
@Composable
fun NexaSelectionDropdownMenu(
    expanded: Boolean,
    headerTitle: String,
    items: List<SelectionMenuItem>,
    offset: DpOffset = DpOffset(0.dp, 0.dp),
    onDismissRequest: () -> Unit,
    onActionSelected: (SelectionMenuActionType) -> Unit
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        offset = offset,
        shape = RoundedCornerShape(20.dp),
        containerColor = Color(0xFF16191E),
        modifier = Modifier
            .widthIn(min = 210.dp, max = 270.dp)
            .border(
                width = 1.dp,
                color = Color.White.copy(alpha = 0.12f),
                shape = RoundedCornerShape(20.dp)
            )
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = headerTitle,
                style = MaterialTheme.typography.titleSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp
                ),
                color = Color(0xFF94A3B8),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )

            HorizontalDivider(color = Color.White.copy(alpha = 0.10f))

            items.forEach { item ->
                val tint = if (item.isDestructive) {
                    MaterialTheme.colorScheme.error
                } else {
                    Color.White
                }
                DropdownMenuItem(
                    text = {
                        Text(
                            text = item.label,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = FontWeight.Medium,
                                fontSize = 14.sp
                            ),
                            color = tint
                        )
                    },
                    leadingIcon = {
                        Icon(
                            painter = painterResource(id = item.iconRes),
                            contentDescription = item.label,
                            tint = if (item.isDestructive) tint else Color.White.copy(alpha = 0.85f),
                            modifier = Modifier.size(19.dp)
                        )
                    },
                    onClick = {
                        onDismissRequest()
                        onActionSelected(item.type)
                    }
                )
            }
        }
    }
}
