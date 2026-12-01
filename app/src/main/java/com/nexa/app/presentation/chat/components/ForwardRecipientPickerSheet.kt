package com.nexa.app.presentation.chat.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.nexa.app.presentation.common.avatar.PresenceAvatarBadge

enum class ForwardFilterCategory(val label: String) {
    ALL("All"),
    CHATS("Chats"),
    GROUPS("Groups")
}

/**
 * Target entry rendered in [ForwardRecipientPickerSheet], covering both 1-to-1 personal chats and groups.
 */
data class ForwardTargetItem(
    val conversationId: String,
    val targetNxId: String,
    val displayName: String,
    val avatarUrl: String? = null,
    val isGroup: Boolean = false,
    val memberCount: Int = 0,
    val isPinned: Boolean = false,
    val lastMessageTimestamp: Long = 0L,
    val isOnline: Boolean = false,
    val isOnlineGreenDotVisible: Boolean = false,
    val isTyping: Boolean = false,
    val isPostingRestricted: Boolean = false,
    val restrictionLabel: String? = null
)

fun filterForwardTargets(
    targets: List<ForwardTargetItem>,
    query: String,
    category: ForwardFilterCategory
): List<ForwardTargetItem> {
    val normalizedQuery = query.trim().lowercase()
    return targets.filter { item ->
        val matchesCategory = when (category) {
            ForwardFilterCategory.ALL -> true
            ForwardFilterCategory.CHATS -> !item.isGroup
            ForwardFilterCategory.GROUPS -> item.isGroup
        }
        val matchesQuery = normalizedQuery.isBlank() ||
            item.displayName.lowercase().contains(normalizedQuery) ||
            item.targetNxId.lowercase().contains(normalizedQuery) ||
            item.conversationId.lowercase().contains(normalizedQuery)
        matchesCategory && matchesQuery
    }
}

/**
 * Dark-Slate Liquid Glass Forward Recipient Picker ModalBottomSheet.
 * Lists all active non-blocked 1-to-1 personal chats & groups with search, category filter chips,
 * multi-select checkboxes, group posting permission locks, and a floating bottom send bar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ForwardRecipientPickerSheet(
    targets: List<ForwardTargetItem>,
    initialSelectedConversationIds: Set<String> = emptySet(),
    onSelectionChanged: (Set<String>) -> Unit = {},
    onDismiss: () -> Unit,
    onConfirmForward: (List<ForwardTargetItem>) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var searchQuery by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf(ForwardFilterCategory.ALL) }
    val selectedConversationIds = remember {
        mutableStateListOf<String>().apply { addAll(initialSelectedConversationIds) }
    }
    LaunchedEffect(initialSelectedConversationIds) {
        if (selectedConversationIds.toSet() != initialSelectedConversationIds) {
            selectedConversationIds.clear()
            selectedConversationIds.addAll(initialSelectedConversationIds)
        }
    }

    val filteredTargets = remember(targets, searchQuery, selectedCategory) {
        filterForwardTargets(targets, searchQuery, selectedCategory)
    }

    val selectedTargets = remember(targets, selectedConversationIds.size, selectedConversationIds.toList()) {
        val idSet = selectedConversationIds.toSet()
        targets.filter { it.conversationId in idSet && !it.isPostingRestricted }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xF50F172A),
        contentColor = Color.White,
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(vertical = 10.dp)
                    .width(40.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(Color(0x4D94A3B8))
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 380.dp, max = 640.dp)
                .navigationBarsPadding()
        ) {
            // 1. Header Row ("Forward to..." + Close)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text(
                        text = "Forward to...",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                    Text(
                        text = "Select one or more chats or groups",
                        fontSize = 12.sp,
                        color = Color(0xFF94A3B8)
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close",
                        tint = Color(0xFFCBD5E1)
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 2. Search Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF1E293B))
                    .border(0.8.dp, Color(0x28FFFFFF), RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = "Search",
                    tint = Color(0xFF94A3B8),
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Box(modifier = Modifier.weight(1f)) {
                    if (searchQuery.isEmpty()) {
                        Text(
                            text = "Search people or groups...",
                            color = Color(0xFF64748B),
                            fontSize = 14.sp
                        )
                    }
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
                        cursorBrush = SolidColor(Color(0xFF34D399)),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (searchQuery.isNotEmpty()) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Clear search",
                        tint = Color(0xFF94A3B8),
                        modifier = Modifier
                            .size(16.dp)
                            .clickable { searchQuery = "" }
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 3. Category Filter Pills: All | Chats | Groups
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ForwardFilterCategory.entries.forEach { category ->
                    val isSelected = selectedCategory == category
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(
                                if (isSelected) Color(0xFF34D399).copy(alpha = 0.20f)
                                else Color(0xFF1E293B)
                            )
                            .border(
                                width = 1.dp,
                                color = if (isSelected) Color(0xFF34D399) else Color(0x26FFFFFF),
                                shape = CircleShape
                            )
                            .clickable { selectedCategory = category }
                            .padding(horizontal = 14.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = category.label,
                            fontSize = 12.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            color = if (isSelected) Color(0xFF34D399) else Color(0xFFCBD5E1)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // 4. Unified Recipient List
            if (filteredTargets.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (searchQuery.isNotBlank()) "No matching chats or groups" else "No active conversations yet",
                        color = Color(0xFF94A3B8),
                        fontSize = 14.sp
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(
                        items = filteredTargets,
                        key = { it.conversationId }
                    ) { item ->
                        val isChecked = item.conversationId in selectedConversationIds
                        ForwardTargetRow(
                            item = item,
                            isSelected = isChecked,
                            onToggle = {
                                if (!item.isPostingRestricted) {
                                    if (isChecked) {
                                        selectedConversationIds.remove(item.conversationId)
                                    } else {
                                        selectedConversationIds.add(item.conversationId)
                                    }
                                    onSelectionChanged(selectedConversationIds.toSet())
                                }
                            }
                        )
                    }
                }
            }

            // 5. Floating Bottom Liquid Glass Multi-Select Send Bar
            AnimatedVisibility(
                visible = selectedTargets.isNotEmpty(),
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color(0xEE1E293B), Color(0xFF0B1120))
                            )
                        )
                        .border(
                            width = 0.8.dp,
                            color = Color(0x3334D399),
                            shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)
                        )
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${selectedTargets.size} selected",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFF34D399)
                        )
                        Text(
                            text = selectedTargets.joinToString(", ") { it.displayName },
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Button(
                        onClick = { onConfirmForward(selectedTargets) },
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF34D399),
                            contentColor = Color(0xFF042F2E)
                        ),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Send,
                            contentDescription = "Send",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Send",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ForwardTargetRow(
    item: ForwardTargetItem,
    isSelected: Boolean,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(
                if (isSelected) Color(0xFF34D399).copy(alpha = 0.12f)
                else Color.Transparent
            )
            .alpha(if (item.isPostingRestricted) 0.50f else 1f)
            .clickable(enabled = !item.isPostingRestricted, onClick = onToggle)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Avatar + Presence / Group Badge
        Box(modifier = Modifier.size(44.dp)) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(
                        if (item.isGroup) Color(0xFF1E3A5F) else Color(0xFF1E293B)
                    )
                    .border(1.dp, Color(0x28FFFFFF), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                if (!item.avatarUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = item.avatarUrl,
                        contentDescription = item.displayName,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape),
                        contentScale = ContentScale.Crop
                    )
                } else if (item.isGroup) {
                    Icon(
                        imageVector = Icons.Rounded.Groups,
                        contentDescription = "Group",
                        tint = Color(0xFF38BDF8),
                        modifier = Modifier.size(22.dp)
                    )
                } else {
                    val initials = item.displayName
                        .split(" ")
                        .filter { it.isNotBlank() }
                        .take(2)
                        .joinToString("") { it.first().uppercase() }
                        .ifBlank { item.targetNxId.take(2).uppercase() }
                    Text(
                        text = initials,
                        color = Color(0xFFE2E8F0),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            if (item.isGroup) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF0F172A))
                        .padding(1.5.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF38BDF8)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Groups,
                        contentDescription = null,
                        tint = Color(0xFF0F172A),
                        modifier = Modifier.size(10.dp)
                    )
                }
            } else {
                PresenceAvatarBadge(
                    isGreenDotVisible = item.isOnlineGreenDotVisible,
                    isTyping = item.isTyping,
                    size = 13.dp,
                    cutoutColor = Color(0xFF0F172A),
                    modifier = Modifier.align(Alignment.BottomEnd)
                )
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        // Display Name & Subtitle
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.displayName,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            val subtitle = when {
                item.isPostingRestricted -> item.restrictionLabel ?: "Only admins can send messages"
                item.isGroup -> "Group · ${item.memberCount.coerceAtLeast(1)} members"
                else -> "Personal"
            }
            Text(
                text = subtitle,
                fontSize = 12.sp,
                color = if (item.isPostingRestricted) Color(0xFFF59E0B) else Color(0xFF94A3B8),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(modifier = Modifier.width(10.dp))

        // Circular Checkbox or Admin Lock Icon
        if (item.isPostingRestricted) {
            Icon(
                imageVector = Icons.Rounded.Lock,
                contentDescription = "Only admins can send messages",
                tint = Color(0xFFF59E0B),
                modifier = Modifier.size(18.dp)
            )
        } else {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(
                        if (isSelected) Color(0xFF34D399) else Color.Transparent
                    )
                    .border(
                        width = 1.6.dp,
                        color = if (isSelected) Color(0xFF34D399) else Color(0xFF64748B),
                        shape = CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (isSelected) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = "Selected",
                        tint = Color(0xFF042F2E),
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }
    }
}
