package com.nexa.app.presentation.common.viewer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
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
@Composable
fun FullScreenProfilePhotoViewer(
    imageModel: Any?,
    contactName: String,
    isGroup: Boolean = false,
    onCloseClick: () -> Unit,
    onOpenChat: (() -> Unit)? = null,
    onVoiceCall: (() -> Unit)? = null,
    onVideoCall: (() -> Unit)? = null,
    onViewContact: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    // Intercept hardware and gesture back button
    BackHandler(enabled = true, onBack = onCloseClick)

    // Zoom and pan state
    var scale by remember { mutableFloatStateOf(1f) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }

    val initialChar = contactName.trim().firstOrNull()?.uppercaseChar() ?: '?'
    val initialColorHex = getDeterministicColorForName(contactName)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        // 1. CENTERED 1:1 SQUARE IMAGE CONTAINER
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .align(Alignment.Center)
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
                            scale = (scale * zoom).coerceIn(1f, 4.0f)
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
                if (imageModel != null) {
                    SubcomposeAsyncImage(
                        model = ImageRequest.Builder(LocalContext.current)
                            .data(imageModel)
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

        // 2. TOP ACTION BAR
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Back Arrow Button
            IconButton(
                onClick = onCloseClick,
                modifier = Modifier.size(44.dp)
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_nexa_arrow_back),
                    contentDescription = "Back",
                    tint = Color.White,
                    modifier = Modifier.size(22.dp)
                )
            }

            Spacer(modifier = Modifier.width(4.dp))

            // Contact Name
            Text(
                text = contactName,
                color = Color.White,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )

            // Right Action Controls: Message, Call, View Contact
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
        }
    }
}

@Composable
fun FullScreenProfilePhotoViewerDialog(
    imageModel: Any?,
    contactName: String,
    isGroup: Boolean = false,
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
