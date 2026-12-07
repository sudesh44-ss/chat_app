package com.nexa.app.presentation.qr.components

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nexa.app.presentation.common.avatar.NexaAvatar
import com.nexa.app.presentation.common.glass.NexaGlassSurface
import com.nexa.app.presentation.common.viewer.ProfileImageViewerDialog
import com.nexa.app.presentation.qr.QrFollowActionState
import com.nexa.app.presentation.qr.QrScannedProfilePreview

private val DarkSlateGlassBg = Color(0xF611161F)
private val DarkSlateRowBg = Color(0xFF1A222E)
private val NexaMintAccent = Color(0xFF00D68F)

/**
 * Privacy-Aware Dark-Slate Liquid Glass Profile Preview Popup for QR Scans & Lookup Previews.
 *
 * Enforces exact field order:
 * 1. Profile Photo / Avatar (respecting privacy policy; tappable to view full-screen)
 * 2. Display Name (3-tier resolved hierarchy)
 * 3. NEXA ID (monospace pill)
 * 4. Phone Number (ONLY when matched in local contacts or shared by peer)
 * 5. About / Bio (respecting privacy visibility)
 *
 * Persistent Controls:
 * - Follow button (`+ Follow` -> `Request Sent` / `Following` / `Mutual`) that never auto-closes
 * - Always-visible `Done` and `Cancel` buttons beneath
 */
@Composable
fun QrScannedProfilePopup(
    profile: QrScannedProfilePreview,
    isLoadingProfile: Boolean = false,
    isFollowLoading: Boolean = false,
    actionError: String? = null,
    onFollowClick: () -> Unit,
    onDone: () -> Unit,
    onCancel: () -> Unit
) {
    var showFullScreenPhoto by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = {
            if (!isFollowLoading) {
                onCancel()
            }
        },
        properties = DialogProperties(
            dismissOnBackPress = !isFollowLoading,
            dismissOnClickOutside = false
        )
    ) {
        NexaGlassSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(28.dp),
            surfaceColor = DarkSlateGlassBg,
            elevation = 10.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 22.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Header Badge
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.VerifiedUser,
                        contentDescription = null,
                        tint = NexaMintAccent,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "NEXA PROFILE PREVIEW",
                        color = NexaMintAccent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                // 1. Profile Photo / Avatar (Tappable for full-screen viewer when photo is visible)
                Box(
                    modifier = Modifier
                        .size(92.dp)
                        .clip(CircleShape)
                        .border(2.dp, NexaMintAccent.copy(alpha = 0.55f), CircleShape)
                        .then(
                            if (profile.visibleAvatarUrl != null) {
                                Modifier.clickable { showFullScreenPhoto = true }
                            } else {
                                Modifier
                            }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    NexaAvatar(
                        nexaAvatarUrl = profile.visibleAvatarUrl,
                        deviceContactPhotoUri = null,
                        displayName = profile.displayName,
                        size = 92.dp
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                // 2. Display Name (3-tier resolved)
                Text(
                    text = profile.displayName,
                    color = Color.White,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
                if (profile.registeredName != profile.displayName && profile.registeredName.isNotBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Registered as ${profile.registeredName}",
                        color = Color(0xFF9AA5B4),
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                // 3. NEXA ID Monospace Pill
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = Color.White.copy(alpha = 0.08f),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f))
                ) {
                    Text(
                        text = profile.nxId,
                        color = NexaMintAccent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                    )
                }

                if (isLoadingProfile) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = NexaMintAccent
                        )
                        Text(
                            text = "Verifying privacy settings...",
                            color = Color(0xFF9AA5B4),
                            fontSize = 12.sp
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // 4. Conditional Phone Number Row (STRICT PRIVACY: only if local contact or shared by peer)
                val phoneToShow = profile.visiblePhoneNumber
                if (!phoneToShow.isNullOrBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(DarkSlateRowBg)
                            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(14.dp))
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Phone,
                            contentDescription = "Phone Number",
                            tint = NexaMintAccent,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "Phone Number",
                                color = Color(0xFF8C97A8),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = phoneToShow,
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                }

                // 5. About / Bio Row (respecting peer privacy)
                val aboutToShow = profile.visibleAboutText
                if (!aboutToShow.isNullOrBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(DarkSlateRowBg)
                            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(14.dp))
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            imageVector = Icons.Default.Info,
                            contentDescription = "About",
                            tint = Color(0xFF9AA5B4),
                            modifier = Modifier
                                .size(18.dp)
                                .padding(top = 2.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "About",
                                color = Color(0xFF8C97A8),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = aboutToShow,
                                color = Color.White,
                                fontSize = 14.sp
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                }

                if (!actionError.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = actionError,
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center
                    )
                }

                val confirmationText = profile.confirmationToast?.takeIf { it.isNotBlank() }
                if (confirmationText != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = NexaMintAccent.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, NexaMintAccent.copy(alpha = 0.42f))
                    ) {
                        Text(
                            text = confirmationText,
                            color = Color(0xFF7BF5C4),
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Primary Action Button: + Follow -> Request Sent / Following / Mutual (never closes popup!)
                val canTapFollow = profile.followActionState == QrFollowActionState.FOLLOW && !isFollowLoading
                val followContainerColor = when (profile.followActionState) {
                    QrFollowActionState.FOLLOW -> NexaMintAccent
                    QrFollowActionState.MUTUAL -> NexaMintAccent.copy(alpha = 0.22f)
                    QrFollowActionState.REQUEST_SENT, QrFollowActionState.FOLLOWING -> Color.White.copy(alpha = 0.12f)
                }
                val followContentColor = when (profile.followActionState) {
                    QrFollowActionState.FOLLOW -> Color(0xFF061611)
                    QrFollowActionState.MUTUAL -> Color(0xFF66F2BD)
                    QrFollowActionState.REQUEST_SENT, QrFollowActionState.FOLLOWING -> Color.White
                }

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(enabled = canTapFollow, onClick = onFollowClick),
                    shape = RoundedCornerShape(14.dp),
                    color = followContainerColor,
                    border = if (profile.followActionState == QrFollowActionState.FOLLOW) {
                        null
                    } else {
                        BorderStroke(1.dp, Color.White.copy(alpha = 0.22f))
                    }
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isFollowLoading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = followContentColor
                            )
                        } else {
                            Text(
                                text = profile.followActionState.buttonLabel,
                                color = followContentColor,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Persistent Bottom Controls: Done + Cancel (always visible before and after Follow)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onCancel,
                        enabled = !isFollowLoading,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp)
                    ) {
                        Text(
                            text = "Cancel",
                            color = Color(0xFFD0D7E2),
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    Button(
                        onClick = onDone,
                        enabled = !isFollowLoading,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color.White.copy(alpha = 0.16f),
                            contentColor = Color.White
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp)
                    ) {
                        Text(
                            text = "Done",
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }

    if (showFullScreenPhoto && profile.visibleAvatarUrl != null) {
        ProfileImageViewerDialog(
            imageModel = profile.visibleAvatarUrl,
            onDismiss = { showFullScreenPhoto = false }
        )
    }
}
