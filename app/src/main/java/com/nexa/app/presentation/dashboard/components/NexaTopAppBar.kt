package com.nexa.app.presentation.dashboard.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexa.app.R
import com.nexa.app.core.network.ConnectionState
import com.nexa.app.core.theme.NexaVerifiedGreen
import com.nexa.app.core.theme.NexaWarningOrange

@Composable
fun NexaTopAppBar(
    connectionState: ConnectionState,
    profilePhotoUri: String? = null,
    avatarUrl: String? = null,
    displayName: String = "NEXA",
    hasPendingRequests: Boolean = false,
    unreadActivityCount: Int = 0,
    isMediaPlaying: Boolean = false,
    isMediaAvailable: Boolean = false,
    onAudioHeadphonesClick: () -> Unit = {},
    onBrandClick: () -> Unit = {},
    onFriendRequestsClick: () -> Unit = {},
    onProfileClick: () -> Unit = {},
    onSettingsClick: () -> Unit = {},
    onNotificationSettingsClick: () -> Unit = {},
    onQrClick: () -> Unit = {},
    onLogoutClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Left: Audio/Headphone Action
            IconButton(
                onClick = onAudioHeadphonesClick,
                modifier = Modifier.size(44.dp)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_nexa_headphones),
                        contentDescription = "Dynamic Island Media Controls",
                        tint = if (isMediaPlaying || isMediaAvailable) {
                            Color(0xFF34D399)
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        modifier = Modifier.size(24.dp)
                    )

                    if (isMediaPlaying) {
                        HeaderMiniEqualizer(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .background(
                                    color = Color(0xFF0F1318),
                                    shape = RoundedCornerShape(6.dp)
                                )
                                .border(
                                    width = 0.75.dp,
                                    color = Color(0xFF34D399).copy(alpha = 0.55f),
                                    shape = RoundedCornerShape(6.dp)
                                )
                                .padding(horizontal = 3.dp, vertical = 2.dp)
                        )
                    } else if (isMediaAvailable) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .size(8.dp)
                                .background(
                                    color = Color(0xFF34D399),
                                    shape = CircleShape
                                )
                                .border(
                                    width = 1.dp,
                                    color = MaterialTheme.colorScheme.surface,
                                    shape = CircleShape
                                )
                        )
                    }
                }
            }

            // Center: NEXA Branding
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.clickable(onClick = onBrandClick)
            ) {
                Text(
                    text = "NEXA",
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 4.sp,
                        fontSize = 20.sp
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center
                )

                // Subtle Relay Connection Status Indicator
                RelayStatusBullet(connectionState = connectionState)
            }

            // Right Actions: Friend Requests Icon + Sleek Rounded 3-Dot Overflow Menu
            Row(verticalAlignment = Alignment.CenterVertically) {
                // Monochrome Friend Requests Icon Button (replacing old profile avatar)
                IconButton(
                    onClick = {
                        onFriendRequestsClick()
                        onProfileClick()
                    },
                    modifier = Modifier.size(40.dp)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_nexa_friend_requests),
                            contentDescription = "Friend Requests",
                            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.9f),
                            modifier = Modifier.size(22.dp)
                        )
                        if (hasPendingRequests || unreadActivityCount > 0) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .align(Alignment.TopEnd)
                                    .background(Color(0xFF34D399), CircleShape)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.width(4.dp))

                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_nexa_more_vert),
                            contentDescription = "More Options",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    // Redesigned 3-dot popup menu: Rounded corners (20.dp), Liquid Glass style, only Settings & My QR Code
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        shape = RoundedCornerShape(20.dp),
                        containerColor = Color(0xFF16191E),
                        modifier = Modifier.border(
                            width = 1.dp,
                            color = Color.White.copy(alpha = 0.10f),
                            shape = RoundedCornerShape(20.dp)
                        )
                    ) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "Settings",
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 14.sp
                                    ),
                                    color = Color.White
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_nexa_settings),
                                    contentDescription = null,
                                    tint = Color.White.copy(alpha = 0.85f),
                                    modifier = Modifier.size(20.dp)
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onSettingsClick()
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "My QR Code",
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 14.sp
                                    ),
                                    color = Color.White
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_nexa_qr_code),
                                    contentDescription = null,
                                    tint = Color.White.copy(alpha = 0.85f),
                                    modifier = Modifier.size(20.dp)
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onQrClick()
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RelayStatusBullet(connectionState: ConnectionState) {
    val (dotColor, label) = when (connectionState) {
        is ConnectionState.Connected -> Pair(NexaVerifiedGreen, "Relay Online")
        is ConnectionState.Connecting -> Pair(NexaWarningOrange, "Connecting...")
        else -> Pair(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f), "Offline Mesh")
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(top = 1.dp)
    ) {
        Box(
            modifier = Modifier
                .size(5.dp)
                .background(color = dotColor, shape = CircleShape)
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 9.sp,
                fontWeight = FontWeight.Medium
            ),
            color = dotColor
        )
    }
}

@Composable
private fun HeaderMiniEqualizer(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "header_mini_eq")
    val bar1 by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 420, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "eq1"
    )
    val bar2 by transition.animateFloat(
        initialValue = 0.95f,
        targetValue = 0.3f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 360, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "eq2"
    )
    val bar3 by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 0.9f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 480, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "eq3"
    )

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(1.5.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        val maxH = 8.dp
        listOf(bar1, bar2, bar3).forEach { fraction ->
            Box(
                modifier = Modifier
                    .width(2.dp)
                    .size(width = 2.dp, height = maxH * fraction)
                    .background(
                        color = Color(0xFF34D399),
                        shape = RoundedCornerShape(1.dp)
                    )
            )
        }
    }
}
