package com.nexa.app.presentation.chat.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexa.app.core.audio.VoiceNoteMetadata
import com.nexa.app.domain.model.Message
import com.nexa.app.domain.model.MessageType
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class PinnedMessageUiModel(
    val messageId: String,
    val previewText: String,
    val originalListIndex: Int = 0
)

fun formatPinnedMessagePreview(message: Message): String {
    return when (message.messageType) {
        MessageType.VOICE, MessageType.AUDIO -> {
            val meta = VoiceNoteMetadata.fromMessage(message)
            if (meta.durationMs > 0L) {
                val secs = (meta.durationMs / 1000L).coerceAtLeast(1L)
                val mins = secs / 60L
                val rem = secs % 60L
                String.format(Locale.US, "Voice message (%d:%02d)", mins, rem)
            } else {
                "Voice message"
            }
        }
        MessageType.IMAGE -> "Photo"
        MessageType.VIDEO -> "Video"
        MessageType.GIF -> "GIF"
        MessageType.MEME -> "Meme"
        MessageType.DOCUMENT, MessageType.FILE -> {
            val fileName = message.plainTextContent.substringAfterLast('/').trim()
            if (fileName.isNotBlank()) fileName else "Document"
        }
        else -> message.plainTextContent.replace('\n', ' ').trim().ifBlank { "Pinned message" }
    }
}

/**
 * Telegram-style compact Dark-Slate Liquid Glass top pinned message banner.
 * Features left vertical stacked pin indicator bars (up to 4), multi-pin header numbering,
 * animated snippet transitions, an All Pins sheet trigger, and a quick unpin action.
 */
@Composable
fun PinnedMessageBanner(
    pinnedMessages: List<PinnedMessageUiModel>,
    currentIndex: Int,
    onBannerClick: () -> Unit,
    onAllPinsClick: (() -> Unit)? = null,
    onUnpinClick: ((PinnedMessageUiModel) -> Unit)? = null,
    canUnpin: Boolean = true,
    modifier: Modifier = Modifier
) {
    if (pinnedMessages.isEmpty()) return

    val safeIndex = currentIndex.coerceIn(0, pinnedMessages.lastIndex)
    val currentPinned = pinnedMessages[safeIndex]
    val segmentCount = pinnedMessages.size.coerceAtMost(4)
    val segmentHeight = when (segmentCount) {
        1 -> 28.dp
        2 -> 13.dp
        3 -> 8.dp
        else -> 6.dp
    }
    val mintColor = Color(0xFF34D399)

    Surface(
        color = Color(0xEB0F172A),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, Color(0x3D34D399)),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clickable { onBannerClick() }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Left vertical stacked progress bars (up to 4 active pins)
            Column(
                verticalArrangement = Arrangement.spacedBy(2.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(end = 10.dp)
            ) {
                for (i in 0 until segmentCount) {
                    val isActive = i == (safeIndex % segmentCount)
                    Box(
                        modifier = Modifier
                            .width(3.dp)
                            .height(segmentHeight)
                            .clip(CircleShape)
                            .background(if (isActive) mintColor else Color(0xFF475569))
                    )
                }
            }

            // Center eyebrow & animated snippet
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (pinnedMessages.size > 1) {
                        "Pinned Message #${safeIndex + 1} of ${pinnedMessages.size}"
                    } else {
                        "Pinned Message"
                    },
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = mintColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                AnimatedContent(
                    targetState = currentPinned.previewText,
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                    label = "PinnedTextAnimation"
                ) { text ->
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Normal
                        ),
                        color = Color(0xFFF1F5F9),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Right actions: All Pins + Unpin/Close
            if (onAllPinsClick != null) {
                IconButton(
                    onClick = onAllPinsClick,
                    modifier = Modifier.size(30.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.FormatListBulleted,
                        contentDescription = "All Pins",
                        tint = Color(0xFFCBD5E1),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            if (onUnpinClick != null && canUnpin) {
                IconButton(
                    onClick = { onUnpinClick(currentPinned) },
                    modifier = Modifier.size(30.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Unpin Message",
                        tint = Color(0xFF94A3B8),
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

/**
 * In-chat Dark-Slate Liquid Glass sheet listing all active pinned messages (max 4)
 * with instant tap-to-jump and unpin controls.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PinnedMessagesBottomSheet(
    pinnedMessages: List<Message>,
    activeCursorIndex: Int,
    canUnpin: Boolean,
    onDismiss: () -> Unit,
    onJumpToMessage: (Message) -> Unit,
    onUnpinMessage: (Message) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val mintColor = Color(0xFF34D399)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xF50F172A),
        contentColor = Color.White
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 16.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.PushPin,
                    contentDescription = null,
                    tint = mintColor,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "${pinnedMessages.size} Pinned ${if (pinnedMessages.size == 1) "Message" else "Messages"}",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                itemsIndexed(
                    items = pinnedMessages,
                    key = { _, msg -> msg.packetId }
                ) { index, message ->
                    val isFocused = index == activeCursorIndex
                    val formattedTime = try {
                        SimpleDateFormat("d MMM, h:mm a", Locale.getDefault()).format(Date(message.timestamp))
                    } catch (_: Exception) {
                        ""
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (isFocused) Color(0xFF1E293B) else Color(0x991E293B))
                            .border(
                                width = if (isFocused) 1.dp else 0.7.dp,
                                color = if (isFocused) mintColor else Color(0x26FFFFFF),
                                shape = RoundedCornerShape(14.dp)
                            )
                            .clickable { onJumpToMessage(message) }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Pin #${index + 1} · $formattedTime",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = mintColor
                            )
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = formatPinnedMessagePreview(message),
                                fontSize = 13.5.sp,
                                color = Color(0xFFF1F5F9),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (canUnpin) {
                            Spacer(modifier = Modifier.width(8.dp))
                            IconButton(
                                onClick = { onUnpinMessage(message) },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Unpin",
                                    tint = Color(0xFF94A3B8),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
