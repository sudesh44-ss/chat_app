package com.nexa.app.presentation.chat.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Forward
import androidx.compose.material.icons.filled.Reply
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.nexa.app.R
import com.nexa.app.core.ghost.GhostMessage
import com.nexa.app.core.theme.NexaVerifiedGreen
import com.nexa.app.domain.model.MessageStatus
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Ghost Chat Bubble with:
 * - Auto-download OFF card for incoming media (Tap to download)
 * - Object-anchored contextual popup (Reply, Save locally, Share, Forward, Copy, Delete)
 * - Anti-leakage ephemeral rendering
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GhostMessageBubble(
    message: GhostMessage,
    onReply: (GhostMessage) -> Unit,
    onSaveLocally: (GhostMessage) -> Unit,
    onDownloadMedia: (GhostMessage) -> Unit,
    onDelete: (GhostMessage) -> Unit,
    onForward: (GhostMessage) -> Unit = {},
    onEdit: (GhostMessage) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val isDark = isSystemInDarkTheme()
    var isMenuOpen by remember { mutableStateOf(false) }

    val isOutgoing = message.isOutgoing
    val bubbleBg = if (isOutgoing) {
        if (isDark) Color(0xDD0D3B2E) else Color(0xFFD1FAE5) // Mint tinted for outgoing ghost
    } else {
        if (isDark) Color(0xDD1E293B) else Color(0xFFF1F5F9) // Slate for incoming ghost
    }

    val bubbleBorder = if (isOutgoing) {
        Color(0x4434D399)
    } else {
        if (isDark) Color(0x22FFFFFF) else Color(0x11000000)
    }

    val textColor = if (isOutgoing) {
        if (isDark) Color.White else Color(0xFF064E3B)
    } else {
        if (isDark) Color(0xFFF8FAFC) else Color(0xFF0F172A)
    }

    val timeColor = if (isOutgoing) {
        if (isDark) Color(0xFFA7F3D0) else Color(0xFF047857)
    } else {
        if (isDark) Color(0xFF94A3B8) else Color(0xFF64748B)
    }

    val timeString = remember(message.timestamp) {
        SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(message.timestamp))
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 3.dp),
        contentAlignment = if (isOutgoing) Alignment.CenterEnd else Alignment.CenterStart
    ) {
        Box {
            // Main Bubble Container
            Column(
                modifier = Modifier
                    .widthIn(min = 90.dp, max = 290.dp)
                    .clip(
                        RoundedCornerShape(
                            topStart = 16.dp,
                            topEnd = 16.dp,
                            bottomStart = if (isOutgoing) 16.dp else 4.dp,
                            bottomEnd = if (isOutgoing) 4.dp else 16.dp
                        )
                    )
                    .background(bubbleBg)
                    .border(
                        1.dp,
                        bubbleBorder,
                        RoundedCornerShape(
                            topStart = 16.dp,
                            topEnd = 16.dp,
                            bottomStart = if (isOutgoing) 16.dp else 4.dp,
                            bottomEnd = if (isOutgoing) 4.dp else 16.dp
                        )
                    )
                    .combinedClickable(
                        onClick = {
                            if (message.isMedia && !message.isMediaDownloaded) {
                                onDownloadMedia(message)
                            }
                        },
                        onLongClick = {
                            isMenuOpen = true
                        }
                    )
                    .padding(10.dp)
            ) {
                // Quoted Reply Preview
                if (!message.replyToText.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 6.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0x22000000))
                            .border(1.dp, Color(0x3334D399), RoundedCornerShape(8.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Column {
                            Text(
                                text = message.replyToSender ?: "Ghost",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.sp,
                                    color = Color(0xFF34D399)
                                )
                            )
                            Text(
                                text = message.replyToText,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontSize = 11.sp,
                                    color = textColor.copy(alpha = 0.85f)
                                ),
                                maxLines = 2
                            )
                        }
                    }
                }

                // Media Section: Auto-Download OFF by default
                if (message.isMedia) {
                    if (!message.isMediaDownloaded) {
                        // Blurred / Masked Placeholder Card (Tap to download)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(140.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0x33000000))
                                .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(12.dp))
                                .clickable { onDownloadMedia(message) },
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                if (message.isMediaLoading) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(32.dp),
                                        color = Color(0xFF34D399),
                                        strokeWidth = 2.5.dp
                                    )
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .size(44.dp)
                                            .background(Color(0x4434D399), CircleShape),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Download,
                                            contentDescription = "Tap to download",
                                            tint = Color(0xFF34D399),
                                            modifier = Modifier.size(24.dp)
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.height(8.dp))

                                Text(
                                    text = if (message.isMediaLoading) "Downloading..." else "Tap to download",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 12.sp,
                                        color = Color.White
                                    )
                                )

                                if (message.fileSizeBytes > 0L) {
                                    val sizeMb = message.fileSizeBytes / (1024.0 * 1024.0)
                                    Text(
                                        text = String.format(Locale.getDefault(), "%.1f MB", sizeMb),
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontSize = 10.sp,
                                            color = Color(0xFF94A3B8)
                                        )
                                    )
                                }
                            }
                        }
                    } else {
                        // Downloaded Media Preview
                        val file = message.mediaUri?.let { File(it) }
                        if (file != null && file.exists()) {
                            AsyncImage(
                                model = file,
                                contentDescription = "Ghost Media",
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(180.dp)
                                    .clip(RoundedCornerShape(12.dp)),
                                contentScale = ContentScale.Crop
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(100.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0x22FFFFFF)),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "📄 ${message.fileName ?: "Ghost File"}",
                                    style = MaterialTheme.typography.bodyMedium.copy(color = textColor)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                }

                // Text Content
                if (!message.text.isNullOrBlank()) {
                    Text(
                        text = message.text,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 14.sp,
                            color = textColor,
                            lineHeight = 19.sp
                        )
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))

                // Bottom Meta Row: Timestamp & Status
                Row(
                    modifier = Modifier.align(Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (message.editedAt != null) {
                        Text(
                            text = "Edited",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 10.sp,
                                color = timeColor
                            )
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    Text(
                        text = timeString,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            color = timeColor
                        )
                    )

                    if (isOutgoing) {
                        Spacer(modifier = Modifier.width(4.dp))
                        val checkmarkColor = if (message.status == MessageStatus.READ) {
                            NexaVerifiedGreen
                        } else {
                            timeColor.copy(alpha = 0.7f)
                        }
                        Text(
                            text = if (message.status == MessageStatus.READ || message.status == MessageStatus.DELIVERED) "✓✓" else "✓",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = checkmarkColor
                            )
                        )
                    }
                }
            }

            // Object-Anchored Contextual Popup (Opened on Long-Press)
            DropdownMenu(
                expanded = isMenuOpen,
                onDismissRequest = { isMenuOpen = false },
                modifier = Modifier
                    .widthIn(min = 170.dp)
                    .background(Color(0xFA1A1D21), RoundedCornerShape(16.dp))
                    .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(16.dp))
            ) {
                // 1. Reply
                ContextPopupItem(
                    title = "Reply",
                    icon = Icons.Default.Reply,
                    onClick = {
                        isMenuOpen = false
                        onReply(message)
                    }
                )

                // Edit (Outgoing text within 15 min)
                val isEditable = message.isOutgoing &&
                    !message.text.isNullOrBlank() &&
                    !message.isMedia &&
                    (System.currentTimeMillis() - message.timestamp <= 15 * 60 * 1000L)
                if (isEditable) {
                    ContextPopupItem(
                        title = "Edit",
                        icon = Icons.Default.Edit,
                        onClick = {
                            isMenuOpen = false
                            onEdit(message)
                        }
                    )
                }

                // 2. Save locally (for media — exports out of Ghost mode)
                if (message.isMedia && message.isMediaDownloaded) {
                    ContextPopupItem(
                        title = "Save locally",
                        icon = Icons.Default.Save,
                        tint = Color(0xFF34D399),
                        onClick = {
                            isMenuOpen = false
                            onSaveLocally(message)
                        }
                    )
                }

                // 3. Share
                ContextPopupItem(
                    title = "Share",
                    icon = Icons.Default.Share,
                    onClick = {
                        isMenuOpen = false
                        val shareText = message.text ?: message.fileName ?: ""
                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                            putExtra(Intent.EXTRA_TEXT, shareText)
                            type = "text/plain"
                        }
                        context.startActivity(Intent.createChooser(sendIntent, "Share"))
                    }
                )

                // 4. Forward
                ContextPopupItem(
                    title = "Forward",
                    icon = Icons.Default.Forward,
                    onClick = {
                        isMenuOpen = false
                        onForward(message)
                    }
                )

                // 5. Copy (if has text)
                if (!message.text.isNullOrBlank()) {
                    ContextPopupItem(
                        title = "Copy",
                        icon = Icons.Default.ContentCopy,
                        onClick = {
                            isMenuOpen = false
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText("Ghost Message", message.text))
                            Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                        }
                    )
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = Color(0x22FFFFFF)
                )

                // 6. Delete
                ContextPopupItem(
                    title = "Delete",
                    icon = Icons.Default.Delete,
                    tint = MaterialTheme.colorScheme.error,
                    onClick = {
                        isMenuOpen = false
                        onDelete(message)
                    }
                )
            }
        }
    }
}

@Composable
private fun ContextPopupItem(
    title: String,
    icon: ImageVector,
    tint: Color = Color.White,
    onClick: () -> Unit
) {
    DropdownMenuItem(
        text = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = tint,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        color = tint,
                        fontSize = 14.sp
                    )
                )
            }
        },
        onClick = onClick
    )
}
