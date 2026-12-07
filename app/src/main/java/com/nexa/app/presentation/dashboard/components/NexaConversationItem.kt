package com.nexa.app.presentation.dashboard.components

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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexa.app.R
import com.nexa.app.core.ghost.GhostSessionManager
import com.nexa.app.core.theme.NexaBadgeMonospace
import com.nexa.app.core.theme.NexaGlassTokens
import com.nexa.app.core.theme.NexaVerifiedGreen
import com.nexa.app.domain.model.ChatConversation
import com.nexa.app.presentation.common.avatar.NexaAvatar
import com.nexa.app.presentation.common.avatar.PresenceAvatarBadge
import com.nexa.app.presentation.common.glass.NexaGlassSurface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NexaConversationItem(
    chat: ChatConversation,
    isSelectionMode: Boolean = false,
    isSelected: Boolean = false,
    isPinned: Boolean = false,
    isMuted: Boolean = false,
    isPeerOnline: Boolean = false,
    isPeerTyping: Boolean = false,
    peerTypingLabel: String? = null,
    isPendingRequest: Boolean = false,
    peerOfflineStatusText: String? = null,
    draftText: String? = null,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onPhotoClick: ((Any) -> Unit)? = null,
    contextMenuContent: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val isGroup = isGroupConversation(chat)
    val isDemo = chat.participantNxId.startsWith("NX-DEMO") || chat.conversationId.startsWith("demo_")
    val ghostSessions by GhostSessionManager.getInstance().sessions.collectAsState()
    val hasGhostUnread = ghostSessions.values.any { session ->
        (session.conversationId == chat.conversationId || session.peerNxId == chat.participantNxId) &&
            session.unreadGhostCount > 0
    }
    val isUnread = chat.unreadCount > 0 || chat.hasManualUnread || hasGhostUnread

    Box(modifier = modifier.fillMaxWidth()) {
        NexaGlassSurface(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = onLongClick
                ),
        shape = RoundedCornerShape(NexaGlassTokens.LargeCardRadius),
        elevation = if (isSelected) 8.dp else 3.dp,
        isSelected = isSelected
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = NexaGlassTokens.CardHorizontalPadding, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Multi-Selection Checkbox Indicator
            AnimatedVisibility(
                visible = isSelectionMode,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                Box(
                    modifier = Modifier
                        .padding(end = 12.dp)
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(
                            if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant
                        )
                        .border(
                            width = 1.5.dp,
                            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                            shape = CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (isSelected) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_nexa_check),
                            contentDescription = "Selected",
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            // Avatar (Group Icon or Contact Avatar)
            Box {
                if (isGroup) {
                    Box(
                        modifier = Modifier
                            .size(NexaGlassTokens.AvatarSize)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.8f))
                            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f), CircleShape)
                            .clickable { onPhotoClick?.invoke(chat) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_nexa_groups),
                            contentDescription = "Group",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                } else {
                    NexaAvatar(
                        nexaAvatarUrl = chat.avatarUrl,
                        deviceContactPhotoUri = null,
                        displayName = chat.participantName,
                        size = NexaGlassTokens.AvatarSize,
                        onPhotoClick = { onPhotoClick?.invoke(chat) }
                    )
                }

                // Online green dot indicator for active direct contacts (gated by connectivity & privacy, with pulsing animation when typing)
                if (!isGroup && !isPendingRequest) {
                    PresenceAvatarBadge(
                        isGreenDotVisible = isPeerOnline,
                        isTyping = isPeerTyping,
                        size = 11.dp,
                        cutoutBorderWidth = 2.dp,
                        cutoutColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.align(Alignment.BottomEnd)
                    )
                }
            }

            Spacer(modifier = Modifier.width(14.dp))

            // Main Info Column
            Column(modifier = Modifier.weight(1f)) {
                // Title Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f, fill = false)
                    ) {
                        Text(
                            text = chat.participantName,
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = if (isUnread) FontWeight.Bold else FontWeight.Medium,
                                fontSize = 16.sp
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )

                        if (isPinned) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Icon(
                                painter = painterResource(id = R.drawable.ic_nexa_pin),
                                contentDescription = "Pinned",
                                tint = NexaBadgeMonospace,
                                modifier = Modifier.size(13.dp)
                            )
                        }

                        if (isMuted) {
                            Spacer(modifier = Modifier.width(4.dp))
                            Icon(
                                painter = painterResource(id = R.drawable.ic_nexa_mute),
                                contentDescription = "Muted",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                modifier = Modifier.size(13.dp)
                            )
                        }

                        if (isPendingRequest && !chat.isGroup) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFFF59E0B).copy(alpha = 0.16f))
                                    .border(
                                        width = 0.75.dp,
                                        color = Color(0xFFF59E0B).copy(alpha = 0.45f),
                                        shape = RoundedCornerShape(10.dp)
                                    )
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = "⏳ Pending",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    color = Color(0xFFF59E0B),
                                    maxLines = 1
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    Text(
                        text = formatConversationTimestamp(chat.lastMessageTimestamp),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            fontWeight = if (isUnread) FontWeight.Bold else FontWeight.Normal
                        ),
                        color = if (isUnread) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(modifier = Modifier.height(3.dp))

                // Snippet Row: Last message snippet + Unread count badge
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val cleanDraft = draftText?.trim().orEmpty()
                    val hasDraft = cleanDraft.isNotEmpty()
                    val isPlaceholderPreview = chat.lastMessageText.isBlank() ||
                        chat.lastMessageText == "Conversation started" ||
                        chat.lastMessageText == "Request sent · Waiting for acceptance" ||
                        chat.lastMessageText == "⏳ Request Sent · Waiting for acceptance"
                    val previewAnnotatedText: AnnotatedString = when {
                        isPeerTyping -> AnnotatedString(peerTypingLabel?.takeIf { it.isNotBlank() } ?: "typing...")
                        hasGhostUnread -> AnnotatedString("👻 New Ghost message")
                        hasDraft -> buildAnnotatedString {
                            withStyle(
                                SpanStyle(
                                    color = Color(0xFF34D399),
                                    fontWeight = FontWeight.SemiBold
                                )
                            ) {
                                append("Draft: ")
                            }
                            append(cleanDraft.replace('\n', ' '))
                        }
                        isPendingRequest && !chat.isGroup && isPlaceholderPreview -> AnnotatedString("Request sent · Waiting for acceptance")
                        chat.lastMessageText.isNotBlank() -> AnnotatedString(chat.lastMessageText)
                        !peerOfflineStatusText.isNullOrBlank() -> AnnotatedString(peerOfflineStatusText)
                        else -> AnnotatedString("No messages yet")
                    }
                    val previewColor = when {
                        isPeerTyping -> Color(0xFF34D399)
                        hasGhostUnread -> Color(0xFF34D399)
                        hasDraft -> MaterialTheme.colorScheme.onSurface
                        isUnread -> MaterialTheme.colorScheme.onSurface
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    val previewFontWeight = when {
                        isPeerTyping -> FontWeight.Medium
                        isUnread && !hasDraft -> FontWeight.Bold
                        else -> FontWeight.Normal
                    }
                    Text(
                        text = previewAnnotatedText,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 13.sp,
                            fontWeight = previewFontWeight
                        ),
                        color = previewColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )

                    if (isUnread) {
                        val unreadCount = if (hasGhostUnread && chat.unreadCount == 0) 1 else chat.unreadCount
                        Spacer(modifier = Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .size(if (unreadCount > 0) 20.dp else 8.dp)
                                .clip(CircleShape)
                                .background(if (hasGhostUnread) Color(0xFF34D399) else MaterialTheme.colorScheme.primary),
                            contentAlignment = Alignment.Center
                        ) {
                            if (unreadCount > 0) {
                                Text(
                                    text = if (hasGhostUnread && chat.unreadCount == 0) "1" else unreadCount.toString(),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 10.sp,
                                        color = if (hasGhostUnread) Color.Black else MaterialTheme.colorScheme.onPrimary
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
        }
        contextMenuContent?.invoke()
    }
}

private fun formatConversationTimestamp(timestamp: Long): String {
    if (timestamp == 0L) return ""
    val sdf = SimpleDateFormat("HH:mm", Locale.getDefault())
    return sdf.format(Date(timestamp))
}
