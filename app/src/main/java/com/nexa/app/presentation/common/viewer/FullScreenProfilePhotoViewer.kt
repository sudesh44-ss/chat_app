package com.nexa.app.presentation.common.viewer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import com.nexa.app.R
import com.nexa.app.presentation.common.avatar.getDeterministicColorForName

/**
 * Full-Screen 1:1 Profile Photo Viewer with Top Action Controls.
 *
 * Implements:
 * 1. Pure Pitch Black (#000000) canvas.
 * 2. 1:1 Square image container with pinch-to-zoom (up to 4x), pan, and double-tap zoom toggle.
 * 3. Top Action Bar:
 *    - Left: Back arrow button (←) + Contact's primary display name
 *    - Right: Monochrome action buttons:
 *      * Message (💬 `ic_nexa_messages_square`): Open 1-to-1 chat
 *      * Voice Call (📞 `ic_nexa_phone_call`): Start 1-to-1 Voice Call (hidden for groups)
 *      * View Contact (ⓘ `ic_nexa_info`): Open full View Contact / Profile screen
 */
/**
 * 2-step avatar expansion lifecycle stages (`98200_2.jpg` -> `98203.jpg`):
 * - [NONE]: No overlay open.
 * - [QUICK_POPOVER]: Step 1 centered `QuickContactAvatarPopover` with context-aware pill.
 * - [FULL_SCREEN_VIEWER]: Step 2 pitch-black `#000000` edge-to-edge viewer with top-right `✕` and zoom.
 */
enum class TwoStepAvatarStage {
    NONE,
    QUICK_POPOVER,
    FULL_SCREEN_VIEWER
}

/**
 * Pure state machine coordinating 2-step profile photo expansion across NEXA and Invite contacts.
 */
data class TwoStepAvatarExpansionState(
    val stage: TwoStepAvatarStage = TwoStepAvatarStage.NONE,
    val activeContact: QuickContactPopoverState? = null
) {
    fun onFirstTapAvatar(contact: QuickContactPopoverState): TwoStepAvatarExpansionState =
        TwoStepAvatarExpansionState(
            stage = TwoStepAvatarStage.QUICK_POPOVER,
            activeContact = contact
        )

    fun onSecondTapPopoverCard(): TwoStepAvatarExpansionState {
        val current = activeContact ?: return TwoStepAvatarExpansionState()
        return TwoStepAvatarExpansionState(
            stage = TwoStepAvatarStage.FULL_SCREEN_VIEWER,
            activeContact = current
        )
    }

    fun dismiss(): TwoStepAvatarExpansionState =
        TwoStepAvatarExpansionState(
            stage = TwoStepAvatarStage.NONE,
            activeContact = null
        )
}

/**
 * Full-Screen 1:1 Profile Photo Viewer with Top-Right Close (`✕`), Zoom (`1x`–`3x`),
 * Double-Tap Zoom, Vertical Swipe-to-Dismiss, and Optional Bottom Caption.
 */
@Composable
fun FullScreenProfilePhotoViewer(
    imageModel: Any?,
    contactName: String,
    isGroup: Boolean = false,
    subtitleCaption: String? = null,
    onCloseClick: () -> Unit,
    onOpenChat: (() -> Unit)? = null,
    onVoiceCall: (() -> Unit)? = null,
    onVideoCall: (() -> Unit)? = null,
    onViewContact: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    // Intercept hardware and gesture back button
    BackHandler(enabled = true, onBack = onCloseClick)

    // Zoom, pan, and vertical swipe-to-dismiss state
    var scale by remember { mutableFloatStateOf(1f) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }
    var swipeDismissOffsetY by remember { mutableFloatStateOf(0f) }
    val swipeThresholdPx = with(LocalDensity.current) { 110.dp.toPx() }

    val effectiveImageModel = imageModel?.takeIf { it !is String || it.isNotBlank() }
    val initialChar = contactName.trim().firstOrNull()?.uppercaseChar() ?: '?'
    val initialColorHex = getDeterministicColorForName(contactName)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(scale) {
                if (scale <= 1.05f) {
                    detectVerticalDragGestures(
                        onVerticalDrag = { _, dragAmount ->
                            swipeDismissOffsetY += dragAmount
                        },
                        onDragEnd = {
                            if (kotlin.math.abs(swipeDismissOffsetY) > swipeThresholdPx) {
                                onCloseClick()
                            } else {
                                swipeDismissOffsetY = 0f
                            }
                        },
                        onDragCancel = { swipeDismissOffsetY = 0f }
                    )
                }
            }
    ) {
        // 1. CENTERED 1:1 SQUARE IMAGE / MONOGRAM CONTAINER
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .align(Alignment.Center)
                .graphicsLayer(
                    translationY = if (scale <= 1.05f) swipeDismissOffsetY else 0f
                )
        ) {
            val maxSquareSize = minOf(maxWidth, maxHeight)

            Box(
                modifier = Modifier
                    .size(maxSquareSize)
                    .aspectRatio(1f)
                    .align(Alignment.Center)
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onDoubleTap = {
                                if (scale > 1f) {
                                    scale = 1f
                                    offsetX = 0f
                                    offsetY = 0f
                                } else {
                                    scale = 2.5f
                                }
                            }
                        )
                    }
                    .pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            scale = (scale * zoom).coerceIn(1f, 3.0f)
                            if (scale > 1f) {
                                val maxBoundX = (maxSquareSize.toPx() * (scale - 1f)) / 2f
                                val maxBoundY = (maxSquareSize.toPx() * (scale - 1f)) / 2f
                                offsetX = (offsetX + pan.x).coerceIn(-maxBoundX, maxBoundX)
                                offsetY = (offsetY + pan.y).coerceIn(-maxBoundY, maxBoundY)
                            } else {
                                offsetX = 0f
                                offsetY = 0f
                            }
                        }
                    }
            ) {
                if (effectiveImageModel != null) {
                    SubcomposeAsyncImage(
                        model = ImageRequest.Builder(LocalContext.current)
                            .data(effectiveImageModel)
                            .crossfade(true)
                            .build(),
                        contentDescription = "$contactName Profile Photo",
                        contentScale = ContentScale.Crop,
                        loading = {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(
                                    color = Color.White,
                                    modifier = Modifier.size(36.dp)
                                )
                            }
                        },
                        error = {
                            MonogramFullscreenView(
                                initial = initialChar,
                                colorHex = initialColorHex,
                                isGroup = isGroup
                            )
                        },
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer(
                                scaleX = scale,
                                scaleY = scale,
                                translationX = offsetX,
                                translationY = offsetY
                            )
                    )
                } else {
                    MonogramFullscreenView(
                        initial = initialChar,
                        colorHex = initialColorHex,
                        isGroup = isGroup,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer(
                                scaleX = scale,
                                scaleY = scale,
                                translationX = offsetX,
                                translationY = offsetY
                            )
                    )
                }
            }
        }

        // 2. TOP BAR: Optional Quick Actions + Top-Right Close Button (✕)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = contactName,
                color = Color.White.copy(alpha = 0.9f),
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 6.dp)
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onOpenChat != null) {
                    IconButton(
                        onClick = {
                            onCloseClick()
                            onOpenChat()
                        },
                        modifier = Modifier.size(42.dp)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_nexa_messages_square),
                            contentDescription = "Message",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                if (!isGroup && onVoiceCall != null) {
                    IconButton(
                        onClick = {
                            onCloseClick()
                            onVoiceCall()
                        },
                        modifier = Modifier.size(42.dp)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_nexa_phone_call),
                            contentDescription = "Voice Call",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                if (!isGroup && onVideoCall != null) {
                    IconButton(
                        onClick = {
                            onCloseClick()
                            onVideoCall()
                        },
                        modifier = Modifier.size(42.dp)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_nexa_video),
                            contentDescription = "Video Call",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                if (onViewContact != null) {
                    IconButton(
                        onClick = {
                            onCloseClick()
                            onViewContact()
                        },
                        modifier = Modifier.size(42.dp)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_nexa_info),
                            contentDescription = "View Contact",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                // Crisp Top-Right Close Button (✕)
                IconButton(
                    onClick = onCloseClick,
                    modifier = Modifier.size(44.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close",
                        tint = Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        }

        // 3. SUBTLE BOTTOM CAPTION (Discreet name / status without obstructing centered media)
        if (!subtitleCaption.isNullOrBlank()) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = contactName,
                    color = Color.White.copy(alpha = 0.88f),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitleCaption,
                    color = Color.White.copy(alpha = 0.62f),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
fun FullScreenProfilePhotoViewerDialog(
    imageModel: Any?,
    contactName: String,
    isGroup: Boolean = false,
    subtitleCaption: String? = null,
    onDismiss: () -> Unit,
    onOpenChat: (() -> Unit)? = null,
    onVoiceCall: (() -> Unit)? = null,
    onVideoCall: (() -> Unit)? = null,
    onViewContact: (() -> Unit)? = null
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        FullScreenProfilePhotoViewer(
            imageModel = imageModel,
            contactName = contactName,
            isGroup = isGroup,
            subtitleCaption = subtitleCaption,
            onCloseClick = onDismiss,
            onOpenChat = onOpenChat,
            onVoiceCall = onVoiceCall,
            onVideoCall = onVideoCall,
            onViewContact = onViewContact
        )
    }
}

@Composable
private fun MonogramFullscreenView(
    initial: Char,
    colorHex: Long,
    isGroup: Boolean,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .background(
                Brush.linearGradient(
                    listOf(
                        Color(colorHex),
                        Color(colorHex).copy(alpha = 0.75f)
                    )
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        if (isGroup) {
            Icon(
                painter = painterResource(id = R.drawable.ic_nexa_groups),
                contentDescription = "Group",
                tint = Color.White,
                modifier = Modifier.size(120.dp)
            )
        } else {
            Text(
                text = initial.toString(),
                color = Color.White,
                fontSize = 120.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}
