package com.nexa.app.presentation.chat.components

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.nexa.app.core.group.GroupExpiredMediaStub
import com.nexa.app.core.group.GroupMediaCategory
import com.nexa.app.presentation.common.glass.NexaGlassSurface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Muted Liquid Glass placeholder for media shared before this member joined.
 *
 * The card has **no** download button, no progress control and no P2P pull affordance. Tapping it can
 * only open a media-type-specific "This <type> has expired" dialog.
 */
@Composable
fun ExpiredMediaStubCard(
    stub: GroupExpiredMediaStub,
    modifier: Modifier = Modifier
) {
    val isDark = isSystemInDarkTheme()
    var showDialog by rememberSaveable(stub.stubId) { mutableStateOf(false) }

    val accent = MediaCategoryVisuals.accent(stub.mediaCategory, isDark)
    val surfaceColor = if (isDark) Color(0xCC171B21) else Color(0xDDF1F5F9)
    val titleColor = if (isDark) Color(0xFFE2E8F0) else Color(0xFF1E293B)
    val subtitleColor = if (isDark) Color(0xFF94A3B8) else Color(0xFF64748B)

    NexaGlassSurface(
        modifier = modifier
            .fillMaxWidth()
            .clickable { showDialog = true },
        shape = RoundedCornerShape(14.dp),
        surfaceColor = surfaceColor,
        elevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp),
                contentAlignment = Alignment.Center
            ) {
                NexaGlassSurface(
                    modifier = Modifier.size(38.dp),
                    shape = CircleShape,
                    surfaceColor = accent.copy(alpha = if (isDark) 0.22f else 0.14f),
                    elevation = 0.dp
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = MediaCategoryVisuals.icon(stub.mediaCategory),
                            contentDescription = stub.cardLabel(),
                            tint = accent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(10.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stub.cardLabel(),
                    color = titleColor,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.size(2.dp))
                Text(
                    text = "Shared by ${stub.senderDisplayName}",
                    color = subtitleColor,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = null,
                    tint = subtitleColor,
                    modifier = Modifier.size(12.dp)
                )
                Spacer(modifier = Modifier.width(3.dp))
                Text(
                    text = "Expired",
                    color = subtitleColor,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }

    if (showDialog) {
        ExpiredMediaStubDialog(stub = stub, onDismiss = { showDialog = false })
    }
}

/**
 * Dark-slate Liquid Glass dialog with the exact media-type-specific prompt, e.g.
 * "This video has expired" / "This image has expired" / "This document has expired".
 */
@Composable
fun ExpiredMediaStubDialog(
    stub: GroupExpiredMediaStub,
    onDismiss: () -> Unit
) {
    val isDark = isSystemInDarkTheme()
    val accent = MediaCategoryVisuals.accent(stub.mediaCategory, isDark)
    val titleColor = if (isDark) Color(0xFFF1F5F9) else Color(0xFF0F172A)
    val captionColor = if (isDark) Color(0xFF94A3B8) else Color(0xFF475569)

    val sharedAt = remember(stub.sentAt) {
        runCatching {
            SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(stub.sentAt))
        }.getOrDefault("")
    }

    Dialog(onDismissRequest = onDismiss) {
        NexaGlassSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            surfaceColor = if (isDark) Color(0xF214181D) else Color(0xF7FFFFFF),
            elevation = 14.dp
        ) {
            Column(modifier = Modifier.padding(horizontal = 22.dp, vertical = 20.dp)) {
                Box(
                    modifier = Modifier.size(46.dp),
                    contentAlignment = Alignment.Center
                ) {
                    NexaGlassSurface(
                        modifier = Modifier.size(46.dp),
                        shape = CircleShape,
                        surfaceColor = accent.copy(alpha = if (isDark) 0.24f else 0.14f),
                        elevation = 0.dp
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = MediaCategoryVisuals.icon(stub.mediaCategory),
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.size(14.dp))

                Text(
                    text = stub.expiredMessage(),
                    color = titleColor,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )

                Spacer(modifier = Modifier.size(6.dp))

                Text(
                    text = stub.caption(),
                    color = captionColor,
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )

                if (stub.senderDisplayName.isNotBlank() || sharedAt.isNotBlank()) {
                    Spacer(modifier = Modifier.size(10.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "Shared by ${stub.senderDisplayName}",
                            color = captionColor,
                            fontSize = 11.sp
                        )
                        if (sharedAt.isNotBlank()) {
                            Text(text = "·", color = captionColor, fontSize = 11.sp)
                            Text(text = sharedAt, color = captionColor, fontSize = 11.sp)
                        }
                    }
                }

                Spacer(modifier = Modifier.size(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Protected history",
                        color = captionColor.copy(alpha = 0.8f),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onDismiss) {
                        Text(
                            text = "OK",
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

/** Icon + accent per coarse media category. */
internal object MediaCategoryVisuals {

    fun icon(category: GroupMediaCategory): ImageVector = when (category) {
        GroupMediaCategory.IMAGE -> Icons.Default.Image
        GroupMediaCategory.VIDEO -> Icons.Default.PlayArrow
        GroupMediaCategory.AUDIO, GroupMediaCategory.VOICE_NOTE -> Icons.Default.Audiotrack
        GroupMediaCategory.PDF -> Icons.Default.PictureAsPdf
        GroupMediaCategory.DOCUMENT -> Icons.Default.Description
        GroupMediaCategory.FILE -> Icons.Default.InsertDriveFile
    }

    fun accent(category: GroupMediaCategory, isDark: Boolean): Color = when (category) {
        GroupMediaCategory.IMAGE -> if (isDark) Color(0xFF7DD3FC) else Color(0xFF0284C7)
        GroupMediaCategory.VIDEO -> if (isDark) Color(0xFFC4B5FD) else Color(0xFF7C3AED)
        GroupMediaCategory.AUDIO, GroupMediaCategory.VOICE_NOTE ->
            if (isDark) Color(0xFF6EE7B7) else Color(0xFF059669)
        GroupMediaCategory.PDF -> if (isDark) Color(0xFFFCA5A5) else Color(0xFFDC2626)
        GroupMediaCategory.DOCUMENT -> if (isDark) Color(0xFFFCD34D) else Color(0xFFD97706)
        GroupMediaCategory.FILE -> if (isDark) Color(0xFFCBD5E1) else Color(0xFF475569)
    }
}
