package com.nexa.app.presentation.profile.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexa.app.R
import com.nexa.app.core.identity.PeerIdentityResolver
import com.nexa.app.core.theme.NexaBadgeMonospace
import com.nexa.app.core.theme.NexaVerifiedGreen
import com.nexa.app.presentation.common.avatar.NexaAvatar
import com.nexa.app.presentation.common.avatar.NexaOnlineMintGreen
import com.nexa.app.presentation.common.avatar.PresenceAvatarBadge
import com.nexa.app.presentation.common.glass.NexaGlassSurface

/**
 * Contact Profile Header
 *
 * Implements:
 * - Back button
 * - Centered 128dp circular avatar with subtle glass border
 * - Online status indicator at bottom-right of avatar
 * - Circular glass Edit User Detail button at upper-right of avatar section
 * - Contact Display Name, secondary alias, and copyable NEXA ID capsule badge
 */
@Composable
fun ContactProfileHeader(
    displayName: String,
    customNickname: String?,
    originalRegisteredName: String?,
    deviceContactName: String? = null,
    nxId: String,
    avatarUrl: String?,
    deviceContactPhotoUri: String?,
    isOnline: Boolean,
    isTyping: Boolean = false,
    statusText: String = "",
    onBack: () -> Unit,
    onEditDetails: () -> Unit,
    onAvatarClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val isDark = isSystemInDarkTheme()

    val resolvedIdentity = remember(customNickname, deviceContactName, originalRegisteredName, displayName, nxId) {
        PeerIdentityResolver.resolveIdentityDisplay(
            customNickname = customNickname,
            deviceContactName = deviceContactName,
            originalRegisteredName = originalRegisteredName ?: displayName,
            nxId = nxId
        )
    }

    val primaryTextColor = if (isDark) Color.White else Color(0xFF000000)
    val secondaryTextColor = if (isDark) Color(0xFFA0A7B5) else Color(0xFF555B66)
    val avatarBorderColor = if (isDark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.08f)
    val statusDotBorder = if (isDark) Color.Black else Color.White
    val editBtnSurface = if (isDark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.06f)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Top Back Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.size(40.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = primaryTextColor
                )
            }
            Spacer(modifier = Modifier.weight(1f))
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Center Avatar Container with Online Indicator and Edit Button
        Box(
            modifier = Modifier.size(144.dp),
            contentAlignment = Alignment.Center
        ) {
            // Large Avatar (128dp)
            Box(
                modifier = Modifier
                    .size(128.dp)
                    .clip(CircleShape)
                    .border(1.5.dp, avatarBorderColor, CircleShape)
                    .clickable { onAvatarClick() },
                contentAlignment = Alignment.Center
            ) {
                NexaAvatar(
                    nexaAvatarUrl = avatarUrl,
                    deviceContactPhotoUri = deviceContactPhotoUri,
                    displayName = displayName,
                    size = 128.dp
                )
            }

            // Online Indicator Dot at Bottom-Right (strictly hidden when offline, pulsing when typing)
            PresenceAvatarBadge(
                isGreenDotVisible = isOnline,
                isTyping = isTyping,
                size = 22.dp,
                cutoutBorderWidth = 2.5.dp,
                cutoutColor = statusDotBorder,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 12.dp, bottom = 8.dp)
            )

            // Edit User Detail Button at Top-Right
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = 4.dp, top = 4.dp)
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(editBtnSurface)
                    .border(1.dp, avatarBorderColor, CircleShape)
                    .clickable { onEditDetails() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_nexa_profile_edit),
                    contentDescription = "Edit User Detail",
                    tint = primaryTextColor,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Layer #1: Primary Display Name (Context-aware Nickname > Saved Contact Name > Registered Name)
        Text(
            text = resolvedIdentity.primaryDisplayName,
            style = MaterialTheme.typography.headlineMedium.copy(
                fontWeight = FontWeight.Bold,
                fontSize = 24.sp
            ),
            color = primaryTextColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        // Status label directly below the name (Live Presence: typing... -> Online -> permitted offline status)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(top = 4.dp, bottom = 2.dp)
        ) {
            if (isOnline) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .background(NexaOnlineMintGreen, CircleShape)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (isTyping) "typing..." else "Online",
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontWeight = FontWeight.Medium,
                        fontSize = 13.sp
                    ),
                    color = NexaOnlineMintGreen
                )
            } else if (isTyping) {
                Text(
                    text = "typing...",
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontWeight = FontWeight.Medium,
                        fontSize = 13.sp
                    ),
                    color = NexaOnlineMintGreen
                )
            } else {
                Text(
                    text = statusText.ifBlank { "Offline" },
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontWeight = FontWeight.Normal,
                        fontSize = 13.sp
                    ),
                    color = secondaryTextColor
                )
            }
        }

        // Layer #2: Secondary Alias (when both Nickname & Device Contact Name exist)
        if (!resolvedIdentity.secondarySubLabel.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = resolvedIdentity.secondarySubLabel,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                ),
                color = secondaryTextColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        // Layer #3: Original Registered Name (when an alias/contact name exists)
        if (resolvedIdentity.hasCustomAlias && resolvedIdentity.originalRegisteredName.isNotBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "Registered: ~ ${resolvedIdentity.originalRegisteredName}",
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                color = secondaryTextColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        // NEXA ID Badge (Copy on click)
        NexaGlassSurface(
            modifier = Modifier
                .clickable {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("NEXA ID", nxId))
                    Toast.makeText(context, "Copied NEXA ID", Toast.LENGTH_SHORT).show()
                },
            shape = RoundedCornerShape(20.dp),
            surfaceColor = if (isDark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.04f),
            borderColor = if (isDark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.08f),
            elevation = 0.dp
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = nxId,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 0.5.sp
                    ),
                    color = primaryTextColor.copy(alpha = 0.85f)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Icon(
                    imageVector = Icons.Default.ContentCopy,
                    contentDescription = "Copy ID",
                    tint = secondaryTextColor,
                    modifier = Modifier.size(12.dp)
                )
            }
        }
    }
}
