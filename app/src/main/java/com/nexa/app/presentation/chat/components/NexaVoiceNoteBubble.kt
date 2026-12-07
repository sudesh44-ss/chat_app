package com.nexa.app.presentation.chat.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexa.app.R
import com.nexa.app.core.audio.VoiceNoteMetadata
import com.nexa.app.core.audio.VoiceNotePlayerManager
import com.nexa.app.core.theme.NexaBadgeMonospace
import com.nexa.app.core.theme.NexaWarningOrange
import com.nexa.app.domain.model.Message
import com.nexa.app.domain.model.MessageStatus
import com.nexa.app.domain.model.MessageType
import com.nexa.app.domain.model.TransportType
import com.nexa.app.presentation.common.glass.NexaGlassSurface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Dark-Slate Liquid Glass Voice Note & Audio Bubble for NEXA.
 *
 * Implements:
 * - 260dp-280dp wide Liquid Glass container with grouped corner radii.
 * - Circular 38dp Mint (#34D399) Play/Pause button with high-contrast icon.
 * - 28-36 vertical rounded waveform bars with interactive drag/tap seeking.
 * - Single-instance playback management with auto-pause across timeline bubbles.
 * - 1.0x / 1.5x / 2.0x playback speed toggling pill.
 * - Live elapsed/total duration timer, timestamp, and 4-state delivery indicators.
 * - Support for both recorded Voice Notes and attached audio files (.mp3, .m4a, .ogg, .wav).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NexaVoiceNoteBubble(
    message: Message,
    metadata: VoiceNoteMetadata? = null,
    isFirstInGroup: Boolean = true,
    isLastInGroup: Boolean = true,
    reactions: List<String> = emptyList(),
    isHighlighted: Boolean = false,
    originalQuotedMessage: Message? = null,
    originalQuotedTransfer: com.nexa.app.data.local.entity.TransferEntity? = null,
    onQuotedMessageClick: ((String) -> Unit)? = null,
    onFailedClick: ((Message) -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    onReactionClick: ((String) -> Unit)? = null,
    peerName: String? = null,
    peerAvatarUrl: String? = null,
    participantNxId: String? = null,
    isGroup: Boolean = false,
    isGhostChat: Boolean = false,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val isDark = isSystemInDarkTheme()
    val isOutgoing = message.isOutgoing
    val alignment = if (isOutgoing) Alignment.End else Alignment.Start

    val playerManager = remember { VoiceNotePlayerManager.getInstance(context) }
    val playbackState by playerManager.playbackState.collectAsState()

    val meta = remember(message) {
        metadata ?: VoiceNoteMetadata.fromMessage(message)
    }

    val isActive = playbackState.activeMediaId == message.packetId
    val isPlaying = isActive && playbackState.isPlaying
    val currentPosition = if (isActive) playbackState.currentPositionMs else 0L
    val totalDuration = if (isActive && playbackState.totalDurationMs > 0L) {
        playbackState.totalDurationMs
    } else if (meta.durationMs > 0L) {
        meta.durationMs
    } else {
        0L
    }

    // Corner shape matching message grouping
    val bubbleShape = if (isOutgoing) {
        RoundedCornerShape(
            topStart = 20.dp,
            topEnd = if (isFirstInGroup) 20.dp else 6.dp,
            bottomStart = 20.dp,
            bottomEnd = if (isLastInGroup) 6.dp else 6.dp
        )
    } else {
        RoundedCornerShape(
            topStart = if (isFirstInGroup) 20.dp else 6.dp,
            topEnd = 20.dp,
            bottomStart = if (isLastInGroup) 6.dp else 6.dp,
            bottomEnd = 20.dp
        )
    }

    val bubbleSurfaceColor = if (isOutgoing) {
        when (message.transportType) {
            TransportType.DATA_SMS -> NexaWarningOrange.copy(alpha = if (isDark) 0.22f else 0.16f)
            TransportType.DTN_MESH -> NexaBadgeMonospace.copy(alpha = if (isDark) 0.22f else 0.16f)
            TransportType.INTERNET -> if (isDark) Color(0xFF13221C) else Color(0xFFE8F5E9)
        }
    } else {
        if (isDark) Color(0xFF16191E) else Color(0xFFF1F5F9)
    }

    val formattedTime = remember(message.timestamp) {
        try {
            SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(message.timestamp))
        } catch (e: Exception) {
            ""
        }
    }

    val timeColor = if (isDark) Color(0xFFA0AEC0) else Color(0xFF64748B)
    val verticalPadding = if (isLastInGroup) 4.dp else 1.5.dp

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = verticalPadding),
        horizontalAlignment = alignment
    ) {
        Box(contentAlignment = if (isOutgoing) Alignment.BottomEnd else Alignment.BottomStart) {
            NexaGlassSurface(
                modifier = Modifier
                    .widthIn(min = 260.dp, max = 295.dp)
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
                elevation = 3.dp
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    // Forwarded Eyebrow Tag
                    if (message.isForwarded) {
                        Text(
                            text = "↪ Forwarded",
                            fontSize = 10.sp,
                            fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
                            fontWeight = FontWeight.Medium,
                            color = timeColor,
                            modifier = Modifier.padding(bottom = 3.dp)
                        )
                    }

                    // 1. Pinned Badge (if pinned)
                    if (message.isPinned) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(bottom = 4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.PushPin,
                                contentDescription = "Pinned",
                                tint = Color(0xFF34D399),
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Pinned Voice Note",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF34D399)
                            )
                        }
                    }

                    // 2. Quoted Message Preview (if reply)
                    if (message.replyToMessageId != null) {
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
                            accentColor = Color(0xFF34D399),
                            onQuoteClick = { onQuotedMessageClick?.invoke(message.replyToMessageId) },
                            modifier = Modifier.padding(bottom = 6.dp)
                        )
                    }

                    // 3. Audio file title (if external audio file)
                    if (meta.isAudioFile && !meta.fileName.isNullOrBlank()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 6.dp)
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_nexa_music),
                                contentDescription = "Audio file",
                                tint = Color(0xFF34D399),
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = meta.fileName,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isDark) Color(0xFFF1F5F9) else Color(0xFF0F172A),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    // 4. Main Playable Row (38dp Button + Waveform + Speed Pill)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Play/Pause circular button (38dp Mint #34D399)
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF34D399))
                                .clickable {
                                    val isGhost = isGhostChat || message.conversationId.startsWith("ghost_", ignoreCase = true)
                                    val isAudio = message.messageType == com.nexa.app.domain.model.MessageType.AUDIO
                                    playerManager.playOrPause(
                                        mediaId = message.packetId,
                                        pathOrUri = meta.filePath,
                                        fallbackDurationMs = meta.durationMs,
                                        chatId = message.conversationId,
                                        participantNxId = participantNxId ?: if (message.isOutgoing) null else message.senderNxId,
                                        peerName = peerName,
                                        peerAvatarUrl = peerAvatarUrl,
                                        isGroup = isGroup,
                                        isGhostChat = isGhost,
                                        isAudioFile = isAudio,
                                        trackTitle = if (isAudio) {
                                            meta.filePath.substringAfterLast('/').takeIf { it.isNotBlank() }
                                        } else {
                                            null
                                        }
                                    )
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                painter = painterResource(
                                    id = if (isPlaying) R.drawable.ic_nexa_pause else R.drawable.ic_nexa_play
                                ),
                                contentDescription = if (isPlaying) "Pause" else "Play",
                                tint = Color.Black,
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        Spacer(modifier = Modifier.width(10.dp))

                        // Interactive Seekable Waveform
                        var waveformBoxSize by remember { mutableStateOf(IntSize.Zero) }
                        val waveformBars = meta.waveform

                        val progressFraction = if (totalDuration > 0L) {
                            (currentPosition.toFloat() / totalDuration.toFloat()).coerceIn(0f, 1f)
                        } else {
                            0f
                        }

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(32.dp)
                                .onSizeChanged { waveformBoxSize = it }
                                .pointerInput(meta.filePath, totalDuration) {
                                    detectTapGestures { offset ->
                                        if (waveformBoxSize.width > 0) {
                                            val fraction = (offset.x / waveformBoxSize.width).coerceIn(0f, 1f)
                                            val targetSeekMs = (fraction * totalDuration).toLong()
                                            if (!isActive) {
                                                playerManager.playOrPause(
                                                    mediaId = message.packetId,
                                                    pathOrUri = meta.filePath,
                                                    fallbackDurationMs = meta.durationMs
                                                )
                                            }
                                            playerManager.seekTo(targetSeekMs)
                                        }
                                    }
                                }
                                .pointerInput(meta.filePath, totalDuration) {
                                    detectDragGestures { change, _ ->
                                        change.consume()
                                        if (waveformBoxSize.width > 0) {
                                            val fraction = (change.position.x / waveformBoxSize.width).coerceIn(0f, 1f)
                                            val targetSeekMs = (fraction * totalDuration).toLong()
                                            if (!isActive) {
                                                playerManager.playOrPause(
                                                    mediaId = message.packetId,
                                                    pathOrUri = meta.filePath,
                                                    fallbackDurationMs = meta.durationMs
                                                )
                                            }
                                            playerManager.seekTo(targetSeekMs)
                                        }
                                    }
                                },
                            contentAlignment = Alignment.CenterStart
                        ) {
                            Row(
                                modifier = Modifier.fillMaxSize(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val totalBars = waveformBars.size.coerceAtLeast(1)
                                waveformBars.forEachIndexed { index, amplitude ->
                                    val barFraction = (index.toFloat() / totalBars.toFloat())
                                    val isPlayed = isActive && (barFraction <= progressFraction)
                                    val barColor = if (isPlayed) {
                                        Color(0xFF34D399) // Mint green for played
                                    } else {
                                        if (isDark) Color(0x5594A3B8) else Color(0x44475569) // Muted slate for unplayed
                                    }

                                    val barHeight = (24.dp * amplitude).coerceIn(4.dp, 28.dp)

                                    Box(
                                        modifier = Modifier
                                            .width(2.8.dp)
                                            .height(barHeight)
                                            .clip(RoundedCornerShape(1.5.dp))
                                            .background(barColor)
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.width(8.dp))

                        // Playback Speed Pill (1.0x -> 1.5x -> 2.0x)
                        val speedText = if (isActive && playbackState.speed != 1.0f) {
                            "${playbackState.speed}x"
                        } else {
                            "1.0x"
                        }

                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    if (isActive && playbackState.speed != 1.0f) {
                                        Color(0x3334D399)
                                    } else {
                                        if (isDark) Color(0x22FFFFFF) else Color(0x11000000)
                                    }
                                )
                                .clickable { playerManager.cyclePlaybackSpeed() }
                                .padding(horizontal = 6.dp, vertical = 3.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = speedText,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (isActive && playbackState.speed != 1.0f) {
                                    Color(0xFF34D399)
                                } else {
                                    if (isDark) Color(0xFFCBD5E1) else Color(0xFF475569)
                                }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(2.dp))

                    // 5. Footer Row (Duration + Timestamp + 4-State Delivery Ticks)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        // Duration Counter
                        val durationDisplay = if (isPlaying || (isActive && currentPosition > 0L)) {
                            "${formatAudioDuration(currentPosition)} / ${formatAudioDuration(totalDuration)}"
                        } else {
                            formatAudioDuration(totalDuration)
                        }

                        Text(
                            text = durationDisplay,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = timeColor
                        )

                        // Timestamp & Delivery Indicators
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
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
                                VoiceDeliveryTickIndicator(status = message.status)
                            }
                        }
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
 * 4-State Delivery Indicator for Voice Note Bubbles:
 * - PENDING: Clock icon (muted grey)
 * - SENT: Single check (muted grey)
 * - DELIVERED: Double check (muted grey)
 * - READ: Double check (vibrant cyan/sky-blue)
 * - FAILED: Error icon (red)
 */
@Composable
private fun VoiceDeliveryTickIndicator(status: MessageStatus) {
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
                contentDescription = "Failed",
                tint = Color(0xFFEF4444),
                modifier = Modifier.size(13.dp)
            )
        }
    }
}

private fun formatAudioDuration(durationMs: Long): String {
    if (durationMs <= 0L) return "0:00"
    val totalSeconds = (durationMs + 500) / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return String.format(Locale.getDefault(), "%d:%02d", minutes, seconds)
}
