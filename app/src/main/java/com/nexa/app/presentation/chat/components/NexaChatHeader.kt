package com.nexa.app.presentation.chat.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexa.app.R
import com.nexa.app.core.network.ConnectionState
import com.nexa.app.core.theme.NexaBadgeMonospace
import com.nexa.app.core.theme.NexaGlassTokens
import com.nexa.app.core.theme.NexaVerifiedGreen
import com.nexa.app.core.theme.NexaWarningOrange
import com.nexa.app.data.local.preferences.TransportRouteMode
import com.nexa.app.domain.model.TransportType
import com.nexa.app.presentation.common.avatar.NexaAvatar
import com.nexa.app.presentation.common.avatar.NexaOnlineMintGreen
import com.nexa.app.presentation.common.avatar.PresenceAvatarBadge
import com.nexa.app.presentation.common.glass.NexaGlassSurface

/**
 * Capsule Glass Header for NEXA 1-to-1 Chat.
 *
 * Implements:
 * - 30-32dp rounded capsule glass surface
 * - Back button
 * - Avatar with presence dot
 * - Contact display name & presence / status text
 * - Route / Transport mode selector action
 * - Voice Call, Video Call, and Overflow Menu actions
 */
@Composable
fun NexaChatHeader(
    participantName: String,
    participantNxId: String,
    isPeerTyping: Boolean,
    peerTypingLabel: String? = null,
    isPeerOnline: Boolean,
    connectionState: ConnectionState,
    selectedTransport: TransportType,
    selectedRouteMode: TransportRouteMode = TransportRouteMode.AUTO,
    isPeerPhoneAvailable: Boolean = true,
    isGroup: Boolean = false,
    avatarUrl: String? = null,
    deviceContactPhotoUri: String? = null,
    peerOfflineStatusText: String? = null,
    onBack: () -> Unit,
    onAvatarClick: (() -> Unit)? = null,
    onTitleClick: (() -> Unit)? = null,
    onRouteClick: () -> Unit = {},
    onRouteModeSelected: (TransportRouteMode) -> Unit = {},
    onVoiceCallClick: () -> Unit,
    onVideoCallClick: () -> Unit,
    onOverflowClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = isSystemInDarkTheme()

    val surfaceColor = if (isDark) {
        Color(0xCC121212)
    } else {
        Color(0xEEF8F9FA)
    }

    val contentColor = if (isDark) Color.White else Color(0xFF111111)
    val subtitleColor = if (isDark) Color(0xFF9E9E9E) else Color(0xFF666666)

    val activeTypingText = peerTypingLabel?.takeIf { it.isNotBlank() } ?: if (isPeerTyping) "typing..." else null
    val isTypingActive = activeTypingText != null

    val (statusColor, statusText) = when {
        activeTypingText != null -> Pair(NexaOnlineMintGreen, activeTypingText)
        isGroup -> Pair(Color(0xFF34D399), "Group · Encrypted")
        selectedRouteMode == TransportRouteMode.MESH ->
            Pair(NexaBadgeMonospace, "Nearby Mesh")
        selectedRouteMode == TransportRouteMode.SMS ->
            Pair(NexaWarningOrange, "Encrypted SMS")
        isPeerOnline ->
            Pair(NexaOnlineMintGreen, "Online")
        connectionState is ConnectionState.Connecting ->
            Pair(NexaWarningOrange, "Connecting...")
        else ->
            Pair(subtitleColor, peerOfflineStatusText?.ifBlank { "Offline" } ?: "Offline")
    }

    NexaGlassSurface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .height(60.dp),
        shape = RoundedCornerShape(30.dp),
        surfaceColor = surfaceColor,
        elevation = 6.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Back Button
            IconButton(
                onClick = onBack,
                modifier = Modifier.size(38.dp)
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_nexa_arrow_back),
                    contentDescription = "Back",
                    tint = contentColor,
                    modifier = Modifier.size(20.dp)
                )
            }

            Spacer(modifier = Modifier.width(2.dp))

            // Avatar with Presence Indicator
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .then(
                        if (onAvatarClick != null) Modifier.clickable(onClick = onAvatarClick)
                        else Modifier
                    ),
                contentAlignment = Alignment.Center
            ) {
                NexaAvatar(
                    nexaAvatarUrl = avatarUrl,
                    deviceContactPhotoUri = deviceContactPhotoUri,
                    displayName = participantName,
                    size = 40.dp,
                    onPhotoClick = { onAvatarClick?.invoke() }
                )
                if (!isGroup) {
                    PresenceAvatarBadge(
                        isGreenDotVisible = isPeerOnline,
                        isTyping = isPeerTyping,
                        size = 11.dp,
                        cutoutBorderWidth = 1.5.dp,
                        cutoutColor = if (isDark) Color(0xFF121212) else Color.White,
                        modifier = Modifier.align(Alignment.BottomEnd)
                    )
                }
            }

            Spacer(modifier = Modifier.width(10.dp))

            // Contact Info
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .then(
                        if (onTitleClick != null) Modifier.clickable(onClick = onTitleClick)
                        else Modifier
                    )
                    .padding(vertical = 2.dp, horizontal = 2.dp)
            ) {
                Text(
                    text = participantName,
                    color = contentColor,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val showStatusDot = (isGroup && !isTypingActive) || isPeerOnline || !isTypingActive
                    if (showStatusDot) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .background(statusColor, CircleShape)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    Text(
                        text = statusText,
                        color = if (isTypingActive) NexaOnlineMintGreen else subtitleColor,
                        fontSize = 11.sp,
                        fontWeight = if (isTypingActive) FontWeight.Medium else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Action Icons (Transport Route Dropdown, Voice Call, Video Call, Overflow Menu)
            var isRouteMenuOpen by remember { mutableStateOf(false) }
            val isManualOverride = selectedRouteMode != TransportRouteMode.AUTO
            val routeTint = if (isManualOverride) Color(0xFF34D399) else contentColor

            Box {
                IconButton(
                    onClick = {
                        isRouteMenuOpen = true
                        onRouteClick()
                    },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_route),
                        contentDescription = "Transport Mode (${selectedRouteMode.label})",
                        tint = routeTint,
                        modifier = Modifier.size(20.dp)
                    )
                }

                TransportModeDropdownMenu(
                    expanded = isRouteMenuOpen,
                    currentMode = selectedRouteMode,
                    isPeerPhoneAvailable = isPeerPhoneAvailable,
                    onModeSelected = { mode ->
                        isRouteMenuOpen = false
                        onRouteModeSelected(mode)
                    },
                    onDismiss = { isRouteMenuOpen = false }
                )
            }

            if (!isGroup) {
                IconButton(
                    onClick = onVoiceCallClick,
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_nexa_phone_call),
                        contentDescription = "Voice Call",
                        tint = contentColor,
                        modifier = Modifier.size(18.dp)
                    )
                }

                IconButton(
                    onClick = onVideoCallClick,
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_nexa_video),
                        contentDescription = "Video Call",
                        tint = contentColor,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            IconButton(
                onClick = onOverflowClick,
                modifier = Modifier.size(36.dp)
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_nexa_more_vert),
                    contentDescription = "Options",
                    tint = contentColor,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}
