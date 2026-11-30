package com.nexa.app.presentation.status.components

import android.net.Uri
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.nexa.app.core.theme.NexaDarkBackground
import com.nexa.app.domain.model.StatusItem
import com.nexa.app.domain.model.UserStatusGroup
import com.nexa.app.presentation.common.avatar.NexaAvatar
import com.nexa.app.presentation.common.glass.NexaGlassSurface
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val STORY_DURATION_MS = 5000L

/**
 * WhatsApp-style sequential story viewer with segmented progress bars,
 * auto-advance, tap navigation, hold-to-pause with overlay fade,
 * delete confirmation dialog, and full Media3 ExoPlayer video playback.
 */
@OptIn(UnstableApi::class)
@Composable
fun NexaSequentialStoryViewer(
    group: UserStatusGroup,
    initialIndex: Int = 0,
    onDismiss: () -> Unit,
    onMarkViewed: (String) -> Unit,
    onDeleteStatus: (String) -> Unit = {},
    onShowViewers: (StatusItem) -> Unit = {}
) {
    if (group.statuses.isEmpty()) {
        onDismiss()
        return
    }

    var currentIndex by remember {
        mutableStateOf(initialIndex.coerceIn(0, group.statuses.lastIndex))
    }
    var isPaused by remember { mutableStateOf(false) }
    var isHolding by remember { mutableStateOf(false) }
    var showDeleteConfirmDialog by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var videoDurationMs by remember { mutableLongStateOf(0L) }

    // Smoothly fade out top and bottom overlays on hold-to-pause
    val overlayAlpha by animateFloatAsState(
        targetValue = if (isHolding) 0f else 1f,
        animationSpec = tween(durationMillis = 150),
        label = "overlayAlpha"
    )

    // Keep currentIndex within bounds if group size changes
    LaunchedEffect(group.statuses.size) {
        if (group.statuses.isEmpty()) {
            onDismiss()
        } else if (currentIndex > group.statuses.lastIndex) {
            currentIndex = group.statuses.lastIndex
        }
    }

    val currentStatus = group.statuses.getOrNull(currentIndex) ?: run {
        onDismiss()
        return
    }

    // Media3 ExoPlayer for status video playback
    val context = LocalContext.current
    val exoPlayer = remember(context) {
        ExoPlayer.Builder(context).build().apply {
            repeatMode = Player.REPEAT_MODE_OFF
            playWhenReady = true
        }
    }

    // Listen to ExoPlayer playback events and release player on disposal
    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    val dur = exoPlayer.duration
                    if (dur > 0L) {
                        videoDurationMs = dur
                    }
                } else if (playbackState == Player.STATE_ENDED) {
                    if (currentIndex < group.statuses.lastIndex) {
                        currentIndex++
                    } else {
                        onDismiss()
                    }
                }
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                android.util.Log.e("StoryViewer", "ExoPlayer playback error on status video", error)
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }

    // Sync ExoPlayer item with current status
    LaunchedEffect(currentStatus.statusId, currentStatus.mediaReference) {
        val mediaRef = currentStatus.mediaReference
        if (currentStatus.statusType == "VIDEO" && !mediaRef.isNullOrBlank()) {
            videoDurationMs = 0L
            val uri = try {
                Uri.parse(mediaRef)
            } catch (_: Exception) {
                null
            }
            if (uri != null) {
                val mediaItem = MediaItem.fromUri(uri)
                exoPlayer.setMediaItem(mediaItem)
                exoPlayer.prepare()
                exoPlayer.play()
            }
        } else {
            exoPlayer.stop()
            exoPlayer.clearMediaItems()
            videoDurationMs = 0L
        }
    }

    // Synchronize play/pause state with ExoPlayer
    LaunchedEffect(isPaused) {
        if (isPaused) {
            exoPlayer.pause()
        } else if (currentStatus.statusType == "VIDEO") {
            exoPlayer.play()
        }
    }

    // Mark current status as viewed immediately upon presentation
    LaunchedEffect(currentStatus.statusId) {
        onMarkViewed(currentStatus.statusId)
    }

    // Step timer / progress synchronization for the active status
    LaunchedEffect(currentIndex, isPaused, currentStatus.statusType, videoDurationMs) {
        progress = 0f
        val isVideo = currentStatus.statusType == "VIDEO"
        val stepMs = 50L

        if (isVideo) {
            var elapsedWaitingMs = 0L
            while (true) {
                if (!isPaused) {
                    val duration = if (videoDurationMs > 0L) videoDurationMs else exoPlayer.duration
                    if (exoPlayer.isPlaying && duration > 0L) {
                        progress = (exoPlayer.currentPosition.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
                    } else if (!exoPlayer.isPlaying && exoPlayer.playbackState != Player.STATE_BUFFERING) {
                        elapsedWaitingMs += stepMs
                        if (elapsedWaitingMs >= STORY_DURATION_MS) {
                            if (currentIndex < group.statuses.lastIndex) {
                                currentIndex++
                            } else {
                                onDismiss()
                            }
                            break
                        }
                    }
                }
                delay(stepMs)
            }
        } else {
            val totalSteps = STORY_DURATION_MS / stepMs
            var step = 0

            while (step < totalSteps) {
                if (!isPaused) {
                    step++
                    progress = step.toFloat() / totalSteps.toFloat()
                }
                delay(stepMs)
            }

            // Auto-advance upon timer completion
            if (currentIndex < group.statuses.lastIndex) {
                currentIndex++
            } else {
                onDismiss()
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .pointerInput(currentIndex) {
                    detectTapGestures(
                        onPress = {
                            isHolding = true
                            isPaused = true
                            tryAwaitRelease()
                            isHolding = false
                            if (!showDeleteConfirmDialog) {
                                isPaused = false
                            }
                        },
                        onTap = { offset ->
                            val width = size.width
                            if (offset.x < width * 0.3f) {
                                // Tap Left: Previous status
                                if (currentIndex > 0) {
                                    currentIndex--
                                } else {
                                    progress = 0f
                                }
                            } else {
                                // Tap Right: Next status
                                if (currentIndex < group.statuses.lastIndex) {
                                    currentIndex++
                                } else {
                                    onDismiss()
                                }
                            }
                        }
                    )
                }
        ) {
            // 1. Status Content Body (Text vs Image vs Video)
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                when (currentStatus.statusType) {
                    "TEXT" -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        listOf(
                                            NexaDarkBackground,
                                            MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
                                            NexaDarkBackground
                                        )
                                    )
                                )
                                .padding(32.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = currentStatus.caption,
                                style = MaterialTheme.typography.headlineMedium.copy(
                                    fontSize = 26.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    lineHeight = 36.sp
                                ),
                                color = Color.White,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                    "IMAGE" -> {
                        AsyncImage(
                            model = currentStatus.mediaReference,
                            contentDescription = currentStatus.caption,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )

                        // Bottom caption pill
                        if (currentStatus.caption.isNotBlank()) {
                            NexaGlassSurface(
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(start = 20.dp, end = 20.dp, bottom = 48.dp)
                                    .fillMaxWidth()
                                    .graphicsLayer { alpha = overlayAlpha }
                            ) {
                                Text(
                                    text = currentStatus.caption,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color.White,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                                )
                            }
                        }
                    }
                    "VIDEO" -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black),
                            contentAlignment = Alignment.Center
                        ) {
                            AndroidView(
                                factory = { ctx ->
                                    PlayerView(ctx).apply {
                                        player = exoPlayer
                                        useController = false
                                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                                        layoutParams = ViewGroup.LayoutParams(
                                            ViewGroup.LayoutParams.MATCH_PARENT,
                                            ViewGroup.LayoutParams.MATCH_PARENT
                                        )
                                    }
                                },
                                update = { view ->
                                    view.player = exoPlayer
                                },
                                modifier = Modifier.fillMaxSize()
                            )

                            // Bottom caption pill
                            if (currentStatus.caption.isNotBlank()) {
                                NexaGlassSurface(
                                    shape = RoundedCornerShape(16.dp),
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .padding(start = 20.dp, end = 20.dp, bottom = 48.dp)
                                        .fillMaxWidth()
                                        .graphicsLayer { alpha = overlayAlpha }
                                ) {
                                    Text(
                                        text = currentStatus.caption,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Color.White,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                                    )
                                }
                            }
                        }
                    }
                    else -> {
                        // Fallback
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black),
                            contentAlignment = Alignment.Center
                        ) {
                            AsyncImage(
                                model = currentStatus.mediaReference,
                                contentDescription = currentStatus.caption,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize()
                            )
                            if (currentStatus.caption.isNotBlank()) {
                                NexaGlassSurface(
                                    shape = RoundedCornerShape(16.dp),
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .padding(start = 20.dp, end = 20.dp, bottom = 48.dp)
                                        .fillMaxWidth()
                                        .graphicsLayer { alpha = overlayAlpha }
                                ) {
                                    Text(
                                        text = currentStatus.caption,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Color.White,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 2. Top Overlay: Segmented Progress Bars & Author Details (fades on hold)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .graphicsLayer { alpha = overlayAlpha }
            ) {
                // Segmented Progress Bar (1 segment per status in group)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    group.statuses.forEachIndexed { index, _ ->
                        val segmentProgress = when {
                            index < currentIndex -> 1f
                            index == currentIndex -> progress
                            else -> 0f
                        }

                        LinearProgressIndicator(
                            progress = { segmentProgress },
                            modifier = Modifier
                                .weight(1f)
                                .height(3.dp)
                                .clip(RoundedCornerShape(2.dp)),
                            color = Color.White,
                            trackColor = Color.White.copy(alpha = 0.3f)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Header Row: Avatar, Name, Timestamp, Actions & Close
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    NexaAvatar(
                        nexaAvatarUrl = group.avatarUrl,
                        deviceContactPhotoUri = null,
                        displayName = group.displayName,
                        size = 38.dp
                    )

                    Spacer(modifier = Modifier.width(10.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = group.displayName,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = formatStatusTimestamp(currentStatus.createdAt),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.75f)
                        )
                    }

                    // For current user: Show View Count & Delete actions
                    if (group.isCurrentUser) {
                        IconButton(onClick = { onShowViewers(currentStatus) }) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.Visibility,
                                    contentDescription = "Viewers",
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp)
                                )
                                if (currentStatus.viewCount > 0) {
                                    Spacer(modifier = Modifier.width(3.dp))
                                    Text(
                                        text = "${currentStatus.viewCount}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.White
                                    )
                                }
                            }
                        }

                        IconButton(onClick = {
                            isPaused = true
                            showDeleteConfirmDialog = true
                        }) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = "Delete Status",
                                tint = Color.White.copy(alpha = 0.85f),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    // Close Button
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close Story",
                            tint = Color.White
                        )
                    }
                }
            }

            // 3. Status Delete Confirmation Dialog
            if (showDeleteConfirmDialog) {
                Dialog(
                    onDismissRequest = {
                        showDeleteConfirmDialog = false
                        isPaused = false
                    }
                ) {
                    NexaGlassSurface(
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Text(
                                text = "Delete Status?",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                            )
                            Text(
                                text = "This status update will be permanently deleted for everyone.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.White.copy(alpha = 0.8f)
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                TextButton(
                                    onClick = {
                                        showDeleteConfirmDialog = false
                                        isPaused = false
                                    }
                                ) {
                                    Text("Cancel", color = Color.White.copy(alpha = 0.7f))
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                TextButton(
                                    onClick = {
                                        val statusToDelete = currentStatus.statusId
                                        showDeleteConfirmDialog = false
                                        onDeleteStatus(statusToDelete)
                                        if (group.statuses.size <= 1) {
                                            onDismiss()
                                        } else if (currentIndex >= group.statuses.lastIndex) {
                                            currentIndex = (group.statuses.lastIndex - 1).coerceAtLeast(0)
                                        }
                                    }
                                ) {
                                    Text("Delete", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatStatusTimestamp(timestamp: Long): String {
    val diffMs = System.currentTimeMillis() - timestamp
    val minutes = diffMs / 60000L
    val hours = minutes / 60L

    return when {
        minutes < 1 -> "Just now"
        minutes < 60 -> "${minutes}m ago"
        hours < 24 -> "${hours}h ago"
        else -> {
            val sdf = SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault())
            sdf.format(Date(timestamp))
        }
    }
}
