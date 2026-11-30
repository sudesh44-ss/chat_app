package com.nexa.app.presentation.common.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
import com.nexa.app.core.theme.NexaGlassTokens
import com.nexa.app.presentation.common.avatar.PresenceAvatarBadge
import com.nexa.app.presentation.common.avatar.getDeterministicColorForName
import com.nexa.app.presentation.common.glass.NexaGlassSurface

/**
 * Floating Quick Profile Popover anchored on avatar tap (Google Messages style + NEXA Liquid Glass).
 *
 * Displays:
 * 1. 220dp x 220dp rounded-square (24dp radius) photo card with 3-tier resolved profile photo or styled monogram.
 * 2. Bottom gradient overlay displaying contact's primary display name.
 * 3. Tapping the card triggers [onPhotoClick] to open full-screen 1:1 photo viewer.
 * 4. Floating dark-slate action capsule pill bar directly below the card with 3 monochrome stroke icons:
 *    - Message (`ic_nexa_messages_square`): Open chat
 *    - Voice Call (`ic_nexa_phone_call`): E2EE Voice Call (hidden for groups)
 *    - View Contact (`ic_nexa_info`): Open full View Contact / Peer Profile screen
 */
@Composable
fun QuickContactAvatarPopover(
    contactName: String,
    avatarUrl: String? = null,
    deviceContactPhotoUri: String? = null,
    isGroup: Boolean = false,
    isFromChatHeader: Boolean = false,
    isPeerOnline: Boolean = false,
    isPeerTyping: Boolean = false,
    onDismiss: () -> Unit,
    onPhotoClick: () -> Unit,
    onOpenChat: (() -> Unit)? = null,
    onVoiceCall: (() -> Unit)? = null,
    onVideoCall: (() -> Unit)? = null,
    onViewContact: (() -> Unit)? = null
) {
    val photoModel = when {
        !avatarUrl.isNullOrBlank() -> avatarUrl
        !deviceContactPhotoUri.isNullOrBlank() -> deviceContactPhotoUri
        else -> null
    }

    val initialChar = contactName.trim().firstOrNull()?.uppercaseChar() ?: '?'
    val initialColorHex = getDeterministicColorForName(contactName)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = true
        )
    ) {
        // Dimmed backdrop scrim (dismisses on tap)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.55f))
                .clickable(onClick = onDismiss),
            contentAlignment = if (isFromChatHeader) Alignment.TopStart else Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .width(220.dp)
                    .then(
                        if (isFromChatHeader) Modifier.padding(top = 74.dp, start = 20.dp)
                        else Modifier
                    )
                    .clickable(enabled = false) {} // Prevent click-through from column
            ) {
                // 1. ROUNDED-SQUARE PROFILE PHOTO CARD (220dp x 220dp, 24dp radius)
                Box(
                    modifier = Modifier
                        .size(220.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(Color(0xFF1E2228))
                        .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(24.dp))
                        .clickable {
                            onDismiss()
                            onPhotoClick()
                        }
                ) {
                    if (photoModel != null) {
                        SubcomposeAsyncImage(
                            model = ImageRequest.Builder(LocalContext.current)
                                .data(photoModel)
                                .crossfade(true)
                                .build(),
                            contentDescription = "$contactName Profile Photo",
                            contentScale = ContentScale.Crop,
                            loading = {
                                Box(
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.Center
                                ) {
                                    CircularProgressIndicator(
                                        color = Color.White,
                                        modifier = Modifier.size(32.dp),
                                        strokeWidth = 2.5.dp
                                    )
                                }
                            },
                            error = {
                                MonogramAvatarCard(
                                    initial = initialChar,
                                    colorHex = initialColorHex,
                                    isGroup = isGroup
                                )
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        MonogramAvatarCard(
                            initial = initialChar,
                            colorHex = initialColorHex,
                            isGroup = isGroup
                        )
                    }

                    if (!isGroup) {
                        PresenceAvatarBadge(
                            isGreenDotVisible = isPeerOnline,
                            isTyping = isPeerTyping,
                            size = 16.dp,
                            cutoutBorderWidth = 2.5.dp,
                            cutoutColor = Color(0xFF1E2228),
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(12.dp)
                        )
                    }

                    // Bottom gradient name badge overlay
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Color.Transparent,
                                        Color.Black.copy(alpha = 0.85f)
                                    )
                                )
                            )
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = contactName,
                                color = Color.White,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (isPeerTyping) {
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "typing...",
                                    color = Color(0xFF34D399),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // 2. FLOATING ACTION PILL BAR (Dark-slate glass capsule with context-aware monochrome stroke icons)
                Box(
                    modifier = Modifier
                        .height(50.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xFF1A1D21))
                        .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(50))
                        .padding(horizontal = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (isFromChatHeader) {
                            // When opened from Active Chat Header: Voice Call, Video Call (1-to-1 only), View Contact
                            if (!isGroup && onVoiceCall != null) {
                                IconButton(
                                    onClick = {
                                        onDismiss()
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
                                if (onVoiceCall != null) {
                                    Spacer(modifier = Modifier.width(6.dp))
                                }
                                IconButton(
                                    onClick = {
                                        onDismiss()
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
                                if (!isGroup && (onVoiceCall != null || onVideoCall != null)) {
                                    Spacer(modifier = Modifier.width(6.dp))
                                }
                                IconButton(
                                    onClick = {
                                        onDismiss()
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
                        } else {
                            // When opened from Chat List: Message, Voice Call (1-to-1 only), View Contact
                            if (onOpenChat != null) {
                                IconButton(
                                    onClick = {
                                        onDismiss()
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
                                if (onOpenChat != null) {
                                    Spacer(modifier = Modifier.width(6.dp))
                                }
                                IconButton(
                                    onClick = {
                                        onDismiss()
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

                            if (onViewContact != null) {
                                Spacer(modifier = Modifier.width(6.dp))
                                IconButton(
                                    onClick = {
                                        onDismiss()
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
            }
        }
    }
}

@Composable
private fun MonogramAvatarCard(
    initial: Char,
    colorHex: Long,
    isGroup: Boolean
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        Color(colorHex),
                        Color(colorHex).copy(alpha = 0.70f)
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
                modifier = Modifier.size(72.dp)
            )
        } else {
            Text(
                text = initial.toString(),
                color = Color.White,
                fontSize = 72.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}
