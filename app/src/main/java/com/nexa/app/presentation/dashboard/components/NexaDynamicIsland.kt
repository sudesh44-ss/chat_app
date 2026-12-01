package com.nexa.app.presentation.dashboard.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay5
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexa.app.core.media.DynamicIslandMediaArbitrator
import com.nexa.app.core.media.DynamicIslandMediaState
import com.nexa.app.core.media.DynamicIslandSourceType
import com.nexa.app.presentation.common.avatar.NexaAvatar

private val IslandDarkSlate = Color(0xFF12151A).copy(alpha = 0.94f)
private val IslandMint = Color(0xFF34D399)
private val IslandTextPrimary = Color(0xFFF8FAFC)
private val IslandTextSecondary = Color(0xFF94A3B8)

/**
 * Interactive Liquid-Glass Dynamic Island overlay triggered by the top-left Headphones icon.
 *
 * Displays:
 * - Compact Pill (default when media is active): artwork/avatar + marquee title + 3-bar mint equalizer + quick Play/Pause.
 * - Expanded Card (tap Compact Pill or when idle): source badge, full track/voice metadata, interactive Slider,
 *   transport controls (`⏮ / ⏯ / ⏭` or `↺ -5s / ⏯ / speed / Open Chat ↗`), and swipe-up / outside-tap dismissal.
 */
@Composable
fun NexaDynamicIslandOverlay(
    visible: Boolean,
    expanded: Boolean,
    mediaState: DynamicIslandMediaState,
    onToggleExpanded: () -> Unit,
    onDismiss: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSkipNext: () -> Unit,
    onSeekBackward5Seconds: () -> Unit,
    onCycleVoiceSpeed: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onOpenChat: (chatId: String, participantNxId: String, peerName: String) -> Unit,
    onOpenSourceApp: () -> Unit,
    onEnableSystemSync: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.fillMaxSize()) {
        // Transparent outside-tap scrim so tapping outside dismisses without stopping playback
        if (visible) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss
                    )
            )
        }

        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(initialOffsetY = { -it / 2 }) + fadeIn() + scaleIn(initialScale = 0.92f),
            exit = slideOutVertically(targetOffsetY = { -it / 2 }) + fadeOut() + scaleOut(targetScale = 0.92f),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 8.dp, start = 14.dp, end = 14.dp)
        ) {
            var accumulatedDragY by remember { mutableFloatStateOf(0f) }

            val glassBorder = Brush.linearGradient(
                colors = listOf(
                    IslandMint.copy(alpha = 0.48f),
                    Color.White.copy(alpha = 0.16f),
                    IslandMint.copy(alpha = 0.25f)
                )
            )

            Surface(
                shape = RoundedCornerShape(28.dp),
                color = IslandDarkSlate,
                modifier = Modifier
                    .then(
                        if (expanded || mediaState.sourceType == DynamicIslandSourceType.IDLE) {
                            Modifier.fillMaxWidth()
                        } else {
                            Modifier.widthIn(min = 248.dp, max = 336.dp)
                        }
                    )
                    .shadow(
                        elevation = 18.dp,
                        shape = RoundedCornerShape(28.dp),
                        ambientColor = Color.Black.copy(alpha = 0.55f),
                        spotColor = IslandMint.copy(alpha = 0.22f)
                    )
                    .border(
                        width = 1.dp,
                        brush = glassBorder,
                        shape = RoundedCornerShape(28.dp)
                    )
                    .clip(RoundedCornerShape(28.dp))
                    .pointerInput(visible) {
                        detectVerticalDragGestures(
                            onDragStart = { accumulatedDragY = 0f },
                            onVerticalDrag = { _, dragAmount ->
                                accumulatedDragY += dragAmount
                                if (accumulatedDragY < -36f) {
                                    accumulatedDragY = 0f
                                    onDismiss()
                                }
                            }
                        )
                    }
                    .animateContentSize(
                        animationSpec = spring(
                            dampingRatio = 0.78f,
                            stiffness = Spring.StiffnessMediumLow
                        )
                    )
            ) {
                when {
                    mediaState.sourceType == DynamicIslandSourceType.IDLE -> {
                        IdleDynamicIslandContent(
                            mediaState = mediaState,
                            onEnableSystemSync = onEnableSystemSync,
                            onDismiss = onDismiss
                        )
                    }

                    !expanded -> {
                        CompactDynamicIslandContent(
                            mediaState = mediaState,
                            onClickExpand = onToggleExpanded,
                            onTogglePlayPause = onTogglePlayPause
                        )
                    }

                    else -> {
                        ExpandedDynamicIslandContent(
                            mediaState = mediaState,
                            onCollapse = onToggleExpanded,
                            onDismiss = onDismiss,
                            onTogglePlayPause = onTogglePlayPause,
                            onSkipPrevious = onSkipPrevious,
                            onSkipNext = onSkipNext,
                            onSeekBackward5Seconds = onSeekBackward5Seconds,
                            onCycleVoiceSpeed = onCycleVoiceSpeed,
                            onSeekTo = onSeekTo,
                            onOpenChat = onOpenChat,
                            onOpenSourceApp = onOpenSourceApp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactDynamicIslandContent(
    mediaState: DynamicIslandMediaState,
    onClickExpand: () -> Unit,
    onTogglePlayPause: () -> Unit
) {
    Row(
        modifier = Modifier
            .clickable(onClick = onClickExpand)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        IslandMediaThumbnail(
            mediaState = mediaState,
            size = 36.dp,
            onClick = onClickExpand
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = mediaState.title,
                color = IslandTextPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.basicMarquee()
            )
            if (mediaState.subtitle.isNotBlank()) {
                Text(
                    text = mediaState.subtitle,
                    color = IslandTextSecondary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (mediaState.isPlaying) {
            IslandEqualizerBars(modifier = Modifier.padding(end = 2.dp))
        }

        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(IslandMint.copy(alpha = 0.2f))
                .border(1.dp, IslandMint.copy(alpha = 0.4f), CircleShape)
                .clickable(onClick = onTogglePlayPause),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (mediaState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                contentDescription = if (mediaState.isPlaying) "Pause" else "Play",
                tint = IslandMint,
                modifier = Modifier.size(19.dp)
            )
        }
    }
}

@Composable
private fun ExpandedDynamicIslandContent(
    mediaState: DynamicIslandMediaState,
    onCollapse: () -> Unit,
    onDismiss: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSkipNext: () -> Unit,
    onSeekBackward5Seconds: () -> Unit,
    onCycleVoiceSpeed: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onOpenChat: (chatId: String, participantNxId: String, peerName: String) -> Unit,
    onOpenSourceApp: () -> Unit
) {
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubPositionMs by remember { mutableFloatStateOf(mediaState.currentPositionMs.toFloat()) }

    LaunchedEffect(mediaState.currentPositionMs, mediaState.sourceType) {
        if (!isScrubbing) {
            scrubPositionMs = mediaState.currentPositionMs.toFloat()
        }
    }

    val totalDuration = mediaState.totalDurationMs.coerceAtLeast(1L)
    val displayPosMs = if (isScrubbing) scrubPositionMs.toLong() else mediaState.currentPositionMs

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Header row: Artwork/Avatar + Badge & Title/Artist + Collapse / Dismiss
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            IslandMediaThumbnail(
                mediaState = mediaState,
                size = 48.dp,
                onClick = {
                    if (mediaState.canOpenChat && !mediaState.chatId.isNullOrBlank()) {
                        onDismiss()
                        onOpenChat(
                            mediaState.chatId,
                            mediaState.participantNxId.orEmpty(),
                            mediaState.peerName ?: mediaState.title
                        )
                    } else if (mediaState.sourceType == DynamicIslandSourceType.SYSTEM_MEDIA) {
                        onOpenSourceApp()
                    }
                }
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .background(
                                color = IslandMint.copy(alpha = 0.16f),
                                shape = RoundedCornerShape(999.dp)
                            )
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = mediaState.sourceLabel,
                            color = IslandMint,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    if (mediaState.isPlaying) {
                        IslandEqualizerBars()
                    }
                }

                Text(
                    text = mediaState.title,
                    color = IslandTextPrimary,
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.basicMarquee()
                )

                if (mediaState.subtitle.isNotBlank()) {
                    Text(
                        text = mediaState.subtitle,
                        color = IslandTextSecondary,
                        fontSize = 12.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onCollapse,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowUp,
                        contentDescription = "Compact Dynamic Island",
                        tint = IslandTextSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Hide Dynamic Island",
                        tint = IslandTextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        // Interactive Seekable Scrubber
        Column(modifier = Modifier.fillMaxWidth()) {
            Slider(
                value = displayPosMs.toFloat().coerceIn(0f, totalDuration.toFloat()),
                onValueChange = { newVal ->
                    if (mediaState.canSeek) {
                        isScrubbing = true
                        scrubPositionMs = newVal
                    }
                },
                onValueChangeFinished = {
                    if (mediaState.canSeek) {
                        onSeekTo(scrubPositionMs.toLong())
                    }
                    isScrubbing = false
                },
                valueRange = 0f..totalDuration.toFloat(),
                enabled = mediaState.canSeek,
                colors = SliderDefaults.colors(
                    thumbColor = IslandMint,
                    activeTrackColor = IslandMint,
                    inactiveTrackColor = Color.White.copy(alpha = 0.16f),
                    disabledThumbColor = IslandTextSecondary,
                    disabledActiveTrackColor = IslandTextSecondary.copy(alpha = 0.45f)
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(26.dp)
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = DynamicIslandMediaArbitrator.formatDuration(displayPosMs),
                    color = IslandTextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = if (mediaState.totalDurationMs > 0L) {
                        DynamicIslandMediaArbitrator.formatDuration(mediaState.totalDurationMs)
                    } else {
                        "--:--"
                    },
                    color = IslandTextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        // Transport Controls Row
        if (mediaState.sourceType == DynamicIslandSourceType.VOICE_NOTE) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                // Rewind -5s
                TransportChip(
                    onClick = onSeekBackward5Seconds,
                    label = "-5s",
                    icon = Icons.Rounded.Replay5
                )

                // Hero Play/Pause
                HeroPlayPauseButton(
                    isPlaying = mediaState.isPlaying,
                    onClick = onTogglePlayPause
                )

                // Speed Toggle (1.0x / 1.5x / 2.0x)
                val speedText = when {
                    mediaState.playbackSpeed >= 1.9f -> "2.0x"
                    mediaState.playbackSpeed >= 1.4f -> "1.5x"
                    else -> "1.0x"
                }
                TransportChip(
                    onClick = onCycleVoiceSpeed,
                    label = speedText,
                    highlight = mediaState.playbackSpeed > 1.05f
                )

                // Open Chat ↗ only when NOT a Ghost Chat
                if (mediaState.canOpenChat && !mediaState.chatId.isNullOrBlank()) {
                    TransportChip(
                        onClick = {
                            onDismiss()
                            onOpenChat(
                                mediaState.chatId,
                                mediaState.participantNxId.orEmpty(),
                                mediaState.peerName ?: mediaState.title
                            )
                        },
                        label = "Chat",
                        icon = Icons.Rounded.OpenInNew,
                        highlight = true
                    )
                }
            }
        } else {
            // System Media Controls: Previous / Play-Pause / Next / Open Source App
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                IconButton(
                    onClick = onSkipPrevious,
                    enabled = mediaState.canSkipPrevious,
                    modifier = Modifier.size(42.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipPrevious,
                        contentDescription = "Previous Track",
                        tint = if (mediaState.canSkipPrevious) IslandTextPrimary else IslandTextSecondary.copy(alpha = 0.4f),
                        modifier = Modifier.size(28.dp)
                    )
                }

                HeroPlayPauseButton(
                    isPlaying = mediaState.isPlaying,
                    onClick = onTogglePlayPause
                )

                IconButton(
                    onClick = onSkipNext,
                    enabled = mediaState.canSkipNext,
                    modifier = Modifier.size(42.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = "Next Track",
                        tint = if (mediaState.canSkipNext) IslandTextPrimary else IslandTextSecondary.copy(alpha = 0.4f),
                        modifier = Modifier.size(28.dp)
                    )
                }

                IconButton(
                    onClick = onOpenSourceApp,
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.OpenInNew,
                        contentDescription = "Open ${mediaState.sourceLabel}",
                        tint = IslandTextSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun IdleDynamicIslandContent(
    mediaState: DynamicIslandMediaState,
    onEnableSystemSync: () -> Unit,
    onDismiss: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(IslandMint.copy(alpha = 0.14f))
                    .border(1.dp, IslandMint.copy(alpha = 0.3f), RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Headphones,
                    contentDescription = null,
                    tint = IslandMint,
                    modifier = Modifier.size(22.dp)
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = mediaState.title,
                    color = IslandTextPrimary,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = mediaState.subtitle,
                    color = IslandTextSecondary,
                    fontSize = 12.sp
                )
            }

            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(30.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Close",
                    tint = IslandTextSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        if (!mediaState.hasNotificationAccess) {
            Button(
                onClick = onEnableSystemSync,
                colors = ButtonDefaults.buttonColors(
                    containerColor = IslandMint,
                    contentColor = Color(0xFF062319)
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Rounded.NotificationsActive,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Enable System Music Sync",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun IslandMediaThumbnail(
    mediaState: DynamicIslandMediaState,
    size: Dp,
    onClick: () -> Unit
) {
    when {
        mediaState.sourceType == DynamicIslandSourceType.VOICE_NOTE && mediaState.isGhostChat -> {
            Box(
                modifier = Modifier
                    .size(size)
                    .clip(CircleShape)
                    .background(Color(0xFF1D2430))
                    .border(1.dp, IslandMint.copy(alpha = 0.45f), CircleShape)
                    .clickable(onClick = onClick),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = "Ghost Voice Note",
                    tint = IslandMint,
                    modifier = Modifier.size(size * 0.48f)
                )
            }
        }

        mediaState.sourceType == DynamicIslandSourceType.VOICE_NOTE -> {
            Box(modifier = Modifier.clickable(onClick = onClick)) {
                NexaAvatar(
                    nexaAvatarUrl = mediaState.avatarUrl,
                    deviceContactPhotoUri = null,
                    displayName = mediaState.peerName ?: mediaState.title,
                    size = size
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(size * 0.36f)
                        .clip(CircleShape)
                        .background(IslandDarkSlate)
                        .border(1.dp, IslandMint.copy(alpha = 0.65f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Mic,
                        contentDescription = null,
                        tint = IslandMint,
                        modifier = Modifier.size(size * 0.22f)
                    )
                }
            }
        }

        mediaState.artwork != null -> {
            Image(
                bitmap = mediaState.artwork.asImageBitmap(),
                contentDescription = "${mediaState.title} artwork",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(size)
                    .clip(RoundedCornerShape(10.dp))
                    .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(10.dp))
                    .clickable(onClick = onClick)
            )
        }

        else -> {
            Box(
                modifier = Modifier
                    .size(size)
                    .clip(RoundedCornerShape(10.dp))
                    .background(IslandMint.copy(alpha = 0.16f))
                    .border(1.dp, IslandMint.copy(alpha = 0.36f), RoundedCornerShape(10.dp))
                    .clickable(onClick = onClick),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.MusicNote,
                    contentDescription = mediaState.sourceLabel,
                    tint = IslandMint,
                    modifier = Modifier.size(size * 0.54f)
                )
            }
        }
    }
}

@Composable
private fun HeroPlayPauseButton(
    isPlaying: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(46.dp)
            .clip(CircleShape)
            .background(IslandMint)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            contentDescription = if (isPlaying) "Pause" else "Play",
            tint = Color(0xFF062319),
            modifier = Modifier.size(26.dp)
        )
    }
}

@Composable
private fun TransportChip(
    onClick: () -> Unit,
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    highlight: Boolean = false
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(
                if (highlight) IslandMint.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.08f)
            )
            .border(
                width = 1.dp,
                color = if (highlight) IslandMint.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.12f),
                shape = RoundedCornerShape(999.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (highlight) IslandMint else IslandTextPrimary,
                modifier = Modifier.size(15.dp)
            )
        }
        Text(
            text = label,
            color = if (highlight) IslandMint else IslandTextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun IslandEqualizerBars(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "island_eq")
    val bar1 by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(390, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "b1"
    )
    val bar2 by transition.animateFloat(
        initialValue = 1.0f,
        targetValue = 0.30f,
        animationSpec = infiniteRepeatable(
            animation = tween(330, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "b2"
    )
    val bar3 by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 0.92f,
        animationSpec = infiniteRepeatable(
            animation = tween(460, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "b3"
    )

    Row(
        modifier = modifier.height(14.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        listOf(bar1, bar2, bar3).forEach { fraction ->
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(14.dp * fraction)
                    .background(
                        color = IslandMint,
                        shape = RoundedCornerShape(1.5.dp)
                    )
            )
        }
    }
}
