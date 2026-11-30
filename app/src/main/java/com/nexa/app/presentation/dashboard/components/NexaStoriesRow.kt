package com.nexa.app.presentation.dashboard.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.nexa.app.R
import com.nexa.app.core.theme.NexaBadgeMonospace
import com.nexa.app.core.theme.NexaCyan80
import com.nexa.app.core.theme.NexaGlassTokens
import com.nexa.app.domain.model.UserStatusGroup
import com.nexa.app.presentation.common.avatar.NexaAvatar
import com.nexa.app.presentation.common.glass.NexaGlassSurface

data class StoryItem(
    val id: String,
    val name: String,
    val avatarUrl: String? = null,
    val hasUnseenStory: Boolean = true
)

/**
 * Segmented status ring drawing.
 * When count > 1, draws evenly spaced circular arcs with rounded caps.
 * When count <= 1, draws a continuous circular arc.
 */
@Composable
fun SegmentedStatusRing(
    count: Int,
    brush: Brush,
    strokeWidth: Dp = 2.5.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val strokePx = strokeWidth.toPx()
        val arcSize = size.minDimension - strokePx
        val topLeftOffset = Offset(strokePx / 2f, strokePx / 2f)
        val arcSizeObj = Size(arcSize, arcSize)

        if (count <= 1) {
            drawArc(
                brush = brush,
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = topLeftOffset,
                size = arcSizeObj,
                style = Stroke(width = strokePx)
            )
        } else {
            val gapAngle = if (count <= 4) 6f else if (count <= 8) 4f else 3f
            val sweepAngle = (360f - count * gapAngle) / count
            for (i in 0 until count) {
                val startAngle = -90f + i * (sweepAngle + gapAngle) + gapAngle / 2f
                drawArc(
                    brush = brush,
                    startAngle = startAngle,
                    sweepAngle = sweepAngle,
                    useCenter = false,
                    topLeft = topLeftOffset,
                    size = arcSizeObj,
                    style = Stroke(width = strokePx, cap = StrokeCap.Round)
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NexaStoriesRow(
    myStatusGroup: UserStatusGroup? = null,
    otherStatusGroups: List<UserStatusGroup> = emptyList(),
    mutedStatusGroups: List<UserStatusGroup> = emptyList(),
    myDisplayName: String? = null,
    myAvatarUrl: String? = null,
    onMyStatusClick: () -> Unit = {},
    onAddMyStatusClick: () -> Unit = {},
    onStoryClick: (UserStatusGroup) -> Unit = {},
    onToggleStatusMute: (UserStatusGroup, Boolean) -> Unit = { _, _ -> },
    onViewProfile: (UserStatusGroup) -> Unit = {},
    onGoToChat: (UserStatusGroup) -> Unit = {},
    onOpenStatusPage: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var statusForContextMenu by remember { mutableStateOf<UserStatusGroup?>(null) }
    val hasMyActiveStatus = myStatusGroup != null && myStatusGroup.statuses.isNotEmpty()

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Status",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface
            )
            TextButton(onClick = onOpenStatusPage) {
                Text(
                    text = "View all",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // ==========================================
            // Circle 1: Permanent "My Status (+)" Creation Circle (Always First)
            // ==========================================
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .clickable(onClick = onAddMyStatusClick)
                    .width(64.dp)
            ) {
                Box(
                    modifier = Modifier.size(56.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(CircleShape)
                            .border(
                                1.dp,
                                MaterialTheme.colorScheme.outline.copy(alpha = 0.25f),
                                CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        NexaAvatar(
                            nexaAvatarUrl = myAvatarUrl ?: myStatusGroup?.avatarUrl,
                            deviceContactPhotoUri = null,
                            displayName = myDisplayName ?: myStatusGroup?.displayName ?: "User",
                            size = 56.dp
                        )
                    }

                    // Crisp 20.dp Mint-Green (+ ) Badge with 2.dp Dark Cutout Border
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF34D399))
                            .border(2.dp, Color(0xFF0D0F12), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_nexa_plus),
                            contentDescription = "Add Status Story",
                            tint = Color(0xFF0D0F12),
                            modifier = Modifier.size(12.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "My Status",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // ==========================================
            // Circle 2: Adjacent "Your Story" Viewer Circle (Appears when hasMyActiveStatus)
            // ==========================================
            if (hasMyActiveStatus) {
                val activeStories = myStatusGroup?.statuses.orEmpty()
                val latestStatus = activeStories.lastOrNull()
                val yourStoryRingBrush = Brush.sweepGradient(
                    listOf(
                        Color(0xFF34D399),
                        Color(0xFF10B981),
                        Color(0xFF059669),
                        Color(0xFF34D399)
                    )
                )

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .clickable(onClick = onMyStatusClick)
                        .width(64.dp)
                ) {
                    Box(
                        modifier = Modifier.size(56.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        // 1. Segmented Glowing Mint/Emerald Ring (segmented by active story count)
                        SegmentedStatusRing(
                            count = activeStories.size,
                            brush = yourStoryRingBrush,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(56.dp)
                        )

                        // 2. Thumbnail Preview of Latest Posted Status (or Text-Status Swatch / Avatar)
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                            contentAlignment = Alignment.Center
                        ) {
                            val mediaRef = latestStatus?.mediaReference
                            val caption = latestStatus?.caption.orEmpty()

                            if (!mediaRef.isNullOrBlank()) {
                                AsyncImage(
                                    model = mediaRef,
                                    contentDescription = "Your Story Thumbnail",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else if (caption.isNotBlank()) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(
                                            Brush.linearGradient(
                                                listOf(
                                                    Color(0xFF10B981),
                                                    Color(0xFF065F46)
                                                )
                                            )
                                        )
                                        .padding(4.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = caption.take(4),
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 11.sp
                                        ),
                                        color = Color.White,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            } else {
                                NexaAvatar(
                                    nexaAvatarUrl = myAvatarUrl ?: myStatusGroup?.avatarUrl,
                                    deviceContactPhotoUri = null,
                                    displayName = myDisplayName ?: myStatusGroup?.displayName ?: "User",
                                    size = 48.dp
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Your Story",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // ==========================================
            // Other Peer Status Circles
            // ==========================================
            otherStatusGroups.forEach { group ->
                StatusBubble(
                    group = group,
                    muted = false,
                    onClick = { onStoryClick(group) },
                    onLongClick = { statusForContextMenu = group }
                )
            }
        }

        if (mutedStatusGroups.isNotEmpty()) {
            HorizontalDivider(
                modifier = Modifier.padding(top = 8.dp),
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
            )
            Text(
                text = "Muted Updates",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, top = 10.dp, bottom = 4.dp)
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                mutedStatusGroups.forEach { group ->
                    StatusBubble(
                        group = group,
                        muted = true,
                        onClick = { onStoryClick(group) },
                        onLongClick = { statusForContextMenu = group }
                    )
                }
            }
        }
    }

    statusForContextMenu?.let { group ->
        val isMuted = mutedStatusGroups.any { it.userNxId == group.userNxId }
        StatusContextMenu(
            group = group,
            isMuted = isMuted,
            onDismiss = { statusForContextMenu = null },
            onToggleMute = {
                val targetMuted = !isMuted
                onToggleStatusMute(group, targetMuted)
            },
            onViewProfile = { onViewProfile(group) },
            onGoToChat = { onGoToChat(group) }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StatusBubble(
    group: UserStatusGroup,
    muted: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val ringBrush = when {
        muted -> Brush.linearGradient(
            listOf(
                MaterialTheme.colorScheme.outline.copy(alpha = 0.3f),
                MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
            )
        )
        group.hasUnviewedStatus -> Brush.sweepGradient(
            listOf(
                MaterialTheme.colorScheme.primary,
                NexaCyan80,
                NexaBadgeMonospace,
                MaterialTheme.colorScheme.primary
            )
        )
        else -> Brush.linearGradient(
            listOf(
                MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
                MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
            )
        )
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
            .width(64.dp)
    ) {
        Box(
            modifier = Modifier.size(56.dp),
            contentAlignment = Alignment.Center
        ) {
            SegmentedStatusRing(
                count = group.statuses.size,
                brush = ringBrush,
                strokeWidth = 2.dp,
                modifier = Modifier.size(56.dp)
            )

            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape),
                contentAlignment = Alignment.Center
            ) {
                NexaAvatar(
                    nexaAvatarUrl = group.avatarUrl,
                    deviceContactPhotoUri = null,
                    displayName = group.displayName,
                    size = 48.dp
                )
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = group.displayName,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 11.sp,
                fontWeight = if (group.hasUnviewedStatus && !muted) FontWeight.Bold else FontWeight.Normal
            ),
            color = if (muted) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f) else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun StatusContextMenu(
    group: UserStatusGroup,
    isMuted: Boolean,
    onDismiss: () -> Unit,
    onToggleMute: () -> Unit,
    onViewProfile: () -> Unit,
    onGoToChat: () -> Unit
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
                    Text(
                        text = group.displayName,
                        style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))

                    ContextMenuItemRow(
                        label = if (isMuted) "Unmute Updates" else "Mute Updates",
                        iconRes = if (isMuted) R.drawable.ic_nexa_bell else R.drawable.ic_nexa_mute
                    ) {
                        onDismiss()
                        onToggleMute()
                    }

                    ContextMenuItemRow(
                        label = "View Profile",
                        iconRes = R.drawable.ic_nexa_view_contact
                    ) {
                        onDismiss()
                        onViewProfile()
                    }

                    ContextMenuItemRow(
                        label = "Message ${group.displayName}",
                        iconRes = R.drawable.ic_nexa_chats
                    ) {
                        onDismiss()
                        onGoToChat()
                    }
                }
            }
        }
    }
}
