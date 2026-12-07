package com.nexa.app.presentation.common.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.nexa.app.R
import com.nexa.app.core.theme.NexaVerifiedGreen

internal const val NOT_ON_NEXA_INVITE_BODY =
    "This person is not in NEXA. To continue with this person, invite first."

internal fun callServiceDialogTitle(contactName: String): String = "Call $contactName"

internal fun callServiceDialogBody(contactName: String): String =
    "Are you calling \"$contactName\"? Choose how you'd like to connect:"

/**
 * Dark-slate Liquid Glass Call Service confirmation dialog shown when tapping 📞
 * inside QuickContactAvatarPopover for a 1-to-1 NEXA contact.
 */
@Composable
fun StartCallServiceDialog(
    contactName: String,
    onVoiceCall: () -> Unit,
    onVideoCall: () -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xFF151920))
                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(24.dp))
                .padding(20.dp)
        ) {
            Text(
                text = callServiceDialogTitle(contactName),
                color = Color.White,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = callServiceDialogBody(contactName),
                color = Color(0xFF94A3B8),
                fontSize = 14.sp,
                lineHeight = 20.sp
            )
            Spacer(modifier = Modifier.height(18.dp))

            Button(
                onClick = {
                    onDismiss()
                    onVoiceCall()
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = NexaVerifiedGreen,
                    contentColor = Color(0xFF0A0F14)
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp)
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_nexa_phone_call),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Voice Call", fontWeight = FontWeight.Bold, fontSize = 14.sp)
            }

            Spacer(modifier = Modifier.height(10.dp))

            OutlinedButton(
                onClick = {
                    onDismiss()
                    onVideoCall()
                },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp)
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_nexa_video),
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Video Call", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            }

            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onDismiss) {
                    Text("Cancel", color = Color(0xFF94A3B8), fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

/**
 * Dark-slate Liquid Glass dialog shown when tapping 💬 on a non-NEXA contact.
 */
@Composable
fun NotOnNexaInviteDialog(
    contactName: String,
    onSendInvite: () -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xFF151920))
                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(24.dp))
                .padding(20.dp)
        ) {
            Text(
                text = "Not on NEXA",
                color = Color.White,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = NOT_ON_NEXA_INVITE_BODY,
                color = Color(0xFF94A3B8),
                fontSize = 14.sp,
                lineHeight = 20.sp
            )
            Spacer(modifier = Modifier.height(18.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onDismiss) {
                    Text("Cancel", color = Color(0xFF94A3B8), fontWeight = FontWeight.Medium)
                }
                Button(
                    onClick = {
                        onDismiss()
                        onSendInvite()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = NexaVerifiedGreen,
                        contentColor = Color(0xFF0A0F14)
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.height(42.dp)
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_nexa_send),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Send Invite", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            }
        }
    }
}

internal data class HomeQuickPopoverHandlers(
    val onAvatarCardClick: () -> Unit,
    val onMessageClick: () -> Unit,
    val onCallClick: (() -> Unit)?,
    val onInfoClick: () -> Unit
)

internal fun createHomeQuickPopoverHandlers(
    conversationId: String,
    participantNxId: String,
    participantName: String,
    isGroup: Boolean,
    onDismissPopover: () -> Unit,
    onOpenFullScreenViewer: () -> Unit,
    onOpenChat: (conversationId: String, participantNxId: String, participantName: String) -> Unit,
    onOpenCallServiceDialog: () -> Unit,
    onOpenProfile: (participantNxId: String, conversationId: String) -> Unit
): HomeQuickPopoverHandlers = HomeQuickPopoverHandlers(
    onAvatarCardClick = {
        onDismissPopover()
        onOpenFullScreenViewer()
    },
    onMessageClick = {
        onDismissPopover()
        onOpenChat(conversationId, participantNxId, participantName)
    },
    onCallClick = if (!isGroup) {
        {
            onDismissPopover()
            onOpenCallServiceDialog()
        }
    } else null,
    onInfoClick = {
        onDismissPopover()
        onOpenProfile(participantNxId, conversationId)
    }
)
