package com.nexa.app.presentation.chat.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexa.app.R
import com.nexa.app.core.group.GroupHistoryPrivacyManager
import com.nexa.app.core.group.power.GroupPoll
import com.nexa.app.core.group.power.GroupPowerWireCodec
import com.nexa.app.core.theme.NexaBadgeMonospace
import com.nexa.app.core.theme.NexaWarningOrange
import com.nexa.app.domain.model.Message
import com.nexa.app.domain.model.MessageStatus
import com.nexa.app.domain.model.TransportType
import com.nexa.app.presentation.common.glass.NexaGlassSurface
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontStyle
import coil.compose.AsyncImage
import com.nexa.app.domain.model.MessageType
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Liquid Glass Message Bubble with grouping, delivery indicators, reactions, and pin status.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NexaMessageBubble(
    message: Message,
    isFirstInGroup: Boolean = true,
    isLastInGroup: Boolean = true,
    reactions: List<String> = emptyList(),
    isHighlighted: Boolean = false,
    /** Group chats: sender display name shown above an incoming bubble (null for 1-to-1). */
    senderLabel: String? = null,
    senderBadgeTitle: String? = null,
    onSenderHeaderClick: (() -> Unit)? = null,
    groupPoll: GroupPoll? = null,
    myNxId: String = "",
    onVotePoll: ((pollId: String, optionIndex: Int) -> Unit)? = null,
    originalQuotedMessage: Message? = null,
    originalQuotedTransfer: com.nexa.app.data.local.entity.TransferEntity? = null,
    onQuotedMessageClick: ((String) -> Unit)? = null,
    onFailedClick: ((Message) -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    onReactionClick: ((String) -> Unit)? = null,
    textScale: Float = com.nexa.app.core.theme.LocalChatTextScale.current,
    highContrast: Boolean = false,
    modifier: Modifier = Modifier
) {
    val isDark = isSystemInDarkTheme()
    val isOutgoing = message.isOutgoing
    val alignment = if (isOutgoing) Alignment.End else Alignment.Start
    val activeFontFamily = com.nexa.app.core.theme.LocalNexaFontFamily.current

    val scale = textScale.coerceIn(0.8f, 1.5f)

    // Strip E2EE group topic/anonymous envelope metadata cleanly without altering storage.
    val wireMeta = remember(message.packetId, message.plainTextContent) {
        GroupPowerWireCodec.unwrapMessage(message.plainTextContent)
    }
    val decodedPoll = remember(message.packetId, message.plainTextContent) {
        groupPoll ?: GroupPowerWireCodec.decodePoll(message.plainTextContent, message.conversationId)
    }
    val displayBodyText = wireMeta.cleanBody
    val effectiveBadgeTitle = senderBadgeTitle ?: wireMeta.customAdminTitle

    // Pre-join media arrives as a sanitized <= 4 KB stub. Detect it up-front so the bubble never
    // renders the stub's wire payload as plain text; tapping it only shows an "expired" dialog.
    val expiredStub = remember(message.packetId, displayBodyText, message.mediaStage) {
        if (message.mediaStage == GroupHistoryPrivacyManager.MEDIA_STAGE_PRE_JOIN) {
            GroupHistoryPrivacyManager.parseStub(displayBodyText)
        } else {
            null
        }
    }

    // Tailored corner radii for message grouping
    val bubbleShape = if (isOutgoing) {
        RoundedCornerShape(
            topStart = 18.dp,
            topEnd = if (isFirstInGroup) 18.dp else 6.dp,
            bottomStart = 18.dp,
            bottomEnd = if (isLastInGroup) 4.dp else 6.dp
        )
    } else {
        RoundedCornerShape(
            topStart = if (isFirstInGroup) 18.dp else 6.dp,
            topEnd = 18.dp,
            bottomStart = if (isLastInGroup) 4.dp else 6.dp,
            bottomEnd = 18.dp
        )
    }

    val bubbleSurfaceColor = if (isOutgoing) {
        when (message.transportType) {
            TransportType.DATA_SMS -> NexaWarningOrange.copy(alpha = if (isDark) 0.22f else 0.16f)
            TransportType.DTN_MESH -> NexaBadgeMonospace.copy(alpha = if (isDark) 0.22f else 0.16f)
            TransportType.INTERNET -> MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.25f else 0.18f)
        }
    } else {
        if (highContrast) {
            if (isDark) Color(0xFF101010) else Color.White
        } else {
            if (isDark) Color(0xCC202020) else Color(0xEEF1F3F4)
        }
    }

    val textColor = when {
        highContrast && isDark -> Color.White
        highContrast -> Color.Black
        isDark -> Color.White
        else -> Color(0xFF111111)
    }
    val timeColor = if (isDark) Color(0xFFAAAAAA) else Color(0xFF777777)

    val formattedTime = remember(message.timestamp) {
        try {
            SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(message.timestamp))
        } catch (e: Exception) {
            ""
        }
    }

    val verticalPadding = if (isLastInGroup) 4.dp else 1.5.dp

    if (message.messageType == MessageType.SYSTEM) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            NexaGlassSurface(
                shape = RoundedCornerShape(16.dp),
                surfaceColor = if (isDark) Color(0xEE1E2228) else Color(0xEEF1F3F4),
                elevation = 1.dp
            ) {
                Text(
                    text = message.plainTextContent,
                    fontSize = (12f * scale).sp,
                    fontWeight = FontWeight.Medium,
                    color = if (isDark) Color(0xFFE2E8F0) else Color(0xFF334155),
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                )
            }
        }
        return
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = verticalPadding),
        horizontalAlignment = alignment
    ) {
        Box(contentAlignment = if (isOutgoing) Alignment.BottomEnd else Alignment.BottomStart) {
            NexaGlassSurface(
                modifier = Modifier
                    .widthIn(min = 64.dp, max = 290.dp)
                    .combinedClickable(
                        onClick = {
                            if (isOutgoing && message.status == MessageStatus.FAILED && onFailedClick != null) {
                                onFailedClick(message)
                            }
                        },
                        onLongClick = onLongClick
                    ),
                shape = bubbleShape,
                surfaceColor = bubbleSurfaceColor,
                isSelected = isHighlighted,
                elevation = 2.dp
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    // Group sender eyebrow: makes multi-sender conversations readable & clickable for filtering.
                    if (!isOutgoing && senderLabel != null) {
                        val senderAccent = remember(senderLabel) {
                            val palette = listOf(
                                Color(0xFF34D399), Color(0xFF38BDF8), Color(0xFFF472B6),
                                Color(0xFFFBBF24), Color(0xFFA78BFA), Color(0xFFFB7185)
                            )
                            palette[(senderLabel.hashCode() and 0x7FFFFFFF) % palette.size]
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .padding(bottom = 3.dp)
                                .then(
                                    if (onSenderHeaderClick != null) {
                                        Modifier.clickable(onClick = onSenderHeaderClick)
                                    } else Modifier
                                )
                        ) {
                            Text(
                                text = senderLabel,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = senderAccent
                            )
                            if (!effectiveBadgeTitle.isNullOrBlank()) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(senderAccent.copy(alpha = 0.18f))
                                        .padding(horizontal = 5.dp, vertical = 1.dp)
                                ) {
                                    Text(
                                        text = effectiveBadgeTitle,
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = senderAccent
                                    )
                                }
                            }
                        }
                    }

                    // Forwarded Eyebrow Tag
                    if (message.isForwarded) {
                        Text(
                            text = "↪ Forwarded",
                            fontSize = 10.sp,
                            fontStyle = FontStyle.Italic,
                            fontWeight = FontWeight.Medium,
                            color = timeColor,
                            modifier = Modifier.padding(bottom = 3.dp)
                        )
                    }

                    // Pinned Indicator Badge
                    if (message.isPinned) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(bottom = 4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.PushPin,
                                contentDescription = "Pinned",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Pinned Message",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    // Quoted Message Preview (if this message is a reply)
                    if (message.replyToMessageId != null) {
                        val quoteAccentColor = when (message.transportType) {
                            TransportType.DATA_SMS -> NexaWarningOrange
                            TransportType.DTN_MESH -> NexaBadgeMonospace
                            TransportType.INTERNET -> MaterialTheme.colorScheme.primary
                        }

                        val displayInfo = remember(originalQuotedMessage, originalQuotedTransfer, message.replyToSenderNxId, message.replyToSnippet) {
                            QuotedMessageHelper.resolveDisplayInfo(
                                originalMessage = originalQuotedMessage,
                                fallbackSenderName = message.replyToSenderNxId,
                                fallbackSnippet = message.replyToSnippet,
                                originalTransfer = originalQuotedTransfer
                            )
                        }

                        QuotedMessageBubbleCard(
                            displayInfo = displayInfo,
                            accentColor = quoteAccentColor,
                            onQuoteClick = {
                                onQuotedMessageClick?.invoke(message.replyToMessageId)
                            },
                            modifier = Modifier.padding(bottom = 6.dp)
                        )
                    }

                    // Message Text or Media Content
                    if (message.isDeleted) {
                        Text(
                            text = "🚫 This message was deleted",
                            color = Color.Gray,
                            fontStyle = FontStyle.Italic,
                            fontSize = (14f * scale).sp
                        )
                    } else if (expiredStub != null) {
                        ExpiredMediaStubCard(
                            stub = expiredStub,
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else if (decodedPoll != null) {
                        GroupPollCard(
                            poll = decodedPoll,
                            myNxId = myNxId,
                            textColor = textColor,
                            subColor = timeColor,
                            onVote = { optIdx -> onVotePoll?.invoke(decodedPoll.pollId, optIdx) }
                        )
                    } else if (message.messageType == MessageType.GIF || message.messageType == MessageType.MEME) {
                        val mediaUri = displayBodyText.takeIf { it.startsWith("/") || it.startsWith("content://") || it.startsWith("file://") }
                        if (mediaUri != null) {
                            AsyncImage(
                                model = mediaUri,
                                contentDescription = message.messageType.name,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 240.dp)
                                    .clip(RoundedCornerShape(8.dp)),
                                contentScale = androidx.compose.ui.layout.ContentScale.Fit
                            )
                        } else {
                            Text(
                                text = if (message.messageType == MessageType.GIF) "🎬 GIF" else "🎭 MEME",
                                fontWeight = FontWeight.Bold,
                                fontSize = (15f * scale).sp,
                                color = MaterialTheme.colorScheme.primary
                            )
                            if (displayBodyText.isNotBlank() && !displayBodyText.startsWith("[")) {
                                Spacer(modifier = Modifier.size(2.dp))
                                Text(
                                    text = displayBodyText,
                                    color = textColor,
                                    fontSize = (14f * scale).sp
                                )
                            }
                        }
                    } else {
                        SpoilerAwareMessageText(
                            rawText = displayBodyText,
                            textColor = textColor,
                            fontFamily = activeFontFamily,
                            scale = scale
                        )
                    }

                    Spacer(modifier = Modifier.size(4.dp))

                    // Timestamp & Delivery Indicators
                    Row(
                        modifier = Modifier.align(Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (message.editedAt != null) {
                            Text(
                                text = "Edited",
                                fontSize = 10.sp,
                                color = timeColor
                            )
                        }
                        if (message.isStarred) {
                            Text(
                                text = "★",
                                fontSize = 10.sp,
                                color = Color(0xFFFFD700)
                            )
                        }
                        Text(
                            text = formattedTime,
                            fontSize = 10.sp,
                            color = timeColor
                        )

                        if (isOutgoing) {
                            DeliveryStatusIndicator(status = message.status)
                        }
                    }

                    if (isOutgoing && message.status == MessageStatus.PENDING_ACCEPTANCE) {
                        Spacer(modifier = Modifier.size(3.dp))
                        Text(
                            text = "Queued · Will deliver once accepted",
                            fontSize = 10.sp,
                            color = Color(0xFFF59E0B),
                            modifier = Modifier.align(Alignment.End)
                        )
                    }
                }
            }
        }

        // Reactions Display Badge (if any)
        if (reactions.isNotEmpty()) {
            Row(
                modifier = Modifier.padding(
                    start = if (isOutgoing) 0.dp else 8.dp,
                    end = if (isOutgoing) 8.dp else 0.dp,
                    top = 2.dp
                ),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                reactions.distinct().forEach { reaction ->
                    val count = reactions.count { it == reaction }
                    NexaReactionBadge(
                        reaction = reaction,
                        count = count,
                        onClick = { onReactionClick?.invoke(reaction) }
                    )
                }
            }
        }
    }
}

/**
 * Message Delivery Tick Indicator.
 * Supports exact 4-state indicator system:
 * - PENDING / QUEUED / CREATED: Clock icon (13.dp, muted slate tint)
 * - SENT / RELAYED: Single Checkmark (✓, muted white/grey)
 * - DELIVERED: Double Checkmark (✓✓, muted white/grey)
 * - SEEN / READ: Double Checkmark (✓✓, vibrant sky-blue #38BDF8)
 * - FAILED / EXPIRED: Warning / error icon (never trash/bin)
 */
@Composable
private fun DeliveryStatusIndicator(status: MessageStatus) {
    when (status) {
        MessageStatus.CREATED,
        MessageStatus.PENDING,
        MessageStatus.QUEUED,
        MessageStatus.PENDING_ACCEPTANCE -> {
            Icon(
                painter = painterResource(id = R.drawable.ic_nexa_clock),
                contentDescription = "Pending",
                tint = Color(0xFF94A3B8),
                modifier = Modifier.size(13.dp)
            )
        }
        MessageStatus.SENT,
        MessageStatus.RELAYED -> {
            Icon(
                painter = painterResource(id = R.drawable.ic_nexa_check),
                contentDescription = "Sent",
                tint = Color(0xFF94A3B8),
                modifier = Modifier.size(13.dp)
            )
        }
        MessageStatus.DELIVERED -> {
            Icon(
                painter = painterResource(id = R.drawable.ic_nexa_mark_read),
                contentDescription = "Delivered",
                tint = Color(0xFF94A3B8),
                modifier = Modifier.size(14.dp)
            )
        }
        MessageStatus.READ,
        MessageStatus.SEEN -> {
            Icon(
                painter = painterResource(id = R.drawable.ic_nexa_mark_read),
                contentDescription = "Read",
                tint = Color(0xFF38BDF8),
                modifier = Modifier.size(14.dp)
            )
        }
        MessageStatus.FAILED,
        MessageStatus.EXPIRED -> {
            Icon(
                painter = painterResource(id = R.drawable.ic_nexa_error),
                contentDescription = if (status == MessageStatus.EXPIRED) "Expired" else "Failed",
                tint = Color(0xFFEF4444),
                modifier = Modifier.size(13.dp)
            )
        }
    }
}
