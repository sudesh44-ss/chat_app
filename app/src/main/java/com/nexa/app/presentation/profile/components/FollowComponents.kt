package com.nexa.app.presentation.profile.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.nexa.app.data.remote.dto.FollowUserProfileDto
import com.nexa.app.domain.repository.FollowRelationshipState
import com.nexa.app.presentation.common.avatar.NexaAvatar
import com.nexa.app.presentation.common.glass.NexaGlassSurface

enum class FollowSheetMode(val title: String) {
    FOLLOWERS("Followers"),
    FOLLOWING("Following")
}

private val NexaFollowMint = Color(0xFF00D68F)

/**
 * 3-State Liquid Glass Follow Action Pill Button:
 * - NOT_FOLLOWING: "+ Follow" (mint accent fill)
 * - PENDING_APPROVAL: "⏳ Pending" (glass outline)
 * - FOLLOWING: "✓ Following" (glass outline)
 * - MUTUAL: "⇄ Mutual" (mint-tinted glass outline)
 */
@Composable
fun NexaFollowActionButton(
    state: FollowRelationshipState,
    isBusy: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    val isDark = isSystemInDarkTheme()
    val horizontalPad = if (compact) 12.dp else 18.dp
    val verticalPad = if (compact) 7.dp else 10.dp
    val textSize = if (compact) 12.sp else 13.sp

    val (bgColor, borderStroke, textColor, label) = when (state) {
        FollowRelationshipState.NOT_FOLLOWING -> Quad(
            NexaFollowMint,
            null,
            Color(0xFF061611),
            "+ Follow"
        )
        FollowRelationshipState.PENDING_APPROVAL -> Quad(
            if (isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f),
            BorderStroke(1.dp, if (isDark) Color.White.copy(alpha = 0.18f) else Color.Black.copy(alpha = 0.16f)),
            if (isDark) Color(0xFFD0D7E2) else Color(0xFF333944),
            "Pending"
        )
        FollowRelationshipState.FOLLOWING -> Quad(
            if (isDark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.06f),
            BorderStroke(1.dp, if (isDark) Color.White.copy(alpha = 0.22f) else Color.Black.copy(alpha = 0.18f)),
            if (isDark) Color.White else Color(0xFF111111),
            "✓ Following"
        )
        FollowRelationshipState.MUTUAL -> Quad(
            NexaFollowMint.copy(alpha = if (isDark) 0.16f else 0.14f),
            BorderStroke(1.dp, NexaFollowMint.copy(alpha = 0.55f)),
            if (isDark) Color(0xFF66F2BD) else Color(0xFF008558),
            "⇄ Mutual"
        )
    }

    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable(enabled = !isBusy, onClick = onClick),
        shape = RoundedCornerShape(999.dp),
        color = bgColor,
        border = borderStroke
    ) {
        Box(
            modifier = Modifier.padding(horizontal = horizontalPad, vertical = verticalPad),
            contentAlignment = Alignment.Center
        ) {
            if (isBusy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(15.dp),
                    strokeWidth = 2.dp,
                    color = textColor
                )
            } else {
                Text(
                    text = label,
                    color = textColor,
                    fontSize = textSize,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
        }
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

/**
 * Tappable Followers / Following Counter Strip rendered inside Liquid Glass styling.
 */
@Composable
fun FollowCountersBar(
    followersCount: Int,
    followingCount: Int,
    onFollowersClick: () -> Unit,
    onFollowingClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = isSystemInDarkTheme()
    val primaryText = if (isDark) Color.White else Color(0xFF111111)
    val secondaryText = if (isDark) Color(0xFFA0A7B5) else Color(0xFF555B66)

    NexaGlassSurface(
        shape = RoundedCornerShape(16.dp),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onFollowersClick)
                    .padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = followersCount.toString(),
                    color = primaryText,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Followers",
                    color = secondaryText,
                    fontSize = 12.sp
                )
            }

            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(26.dp)
                    .background(if (isDark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.10f))
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onFollowingClick)
                    .padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = followingCount.toString(),
                    color = primaryText,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Following",
                    color = secondaryText,
                    fontSize = 12.sp
                )
            }
        }
    }
}

enum class UnfollowConfirmationStep {
    INITIAL_PROMPT,
    FINAL_CONFIRMATION
}

data class UnfollowConfirmationUiModel(
    val title: String,
    val body: String,
    val confirmLabel: String,
    val dismissLabel: String,
    val isDestructive: Boolean
)

/**
 * Two-step gate for unfollowing an active peer so a single accidental tap
 * never purges local chat history, media, or E2EE keys.
 */
class UnfollowConfirmationStateMachine(
    val displayName: String,
    val isPendingRequest: Boolean = false
) {
    var currentStep: UnfollowConfirmationStep = UnfollowConfirmationStep.INITIAL_PROMPT
        private set
    var isConfirmedForExecution: Boolean = false
        private set
    var isDismissed: Boolean = false
        private set

    fun uiModel(): UnfollowConfirmationUiModel {
        if (isPendingRequest) {
            return UnfollowConfirmationUiModel(
                title = "Cancel follow request?",
                body = "Your follow request to $displayName will be withdrawn.",
                confirmLabel = "Withdraw",
                dismissLabel = "Cancel",
                isDestructive = true
            )
        }
        return when (currentStep) {
            UnfollowConfirmationStep.INITIAL_PROMPT -> UnfollowConfirmationUiModel(
                title = "Unfollow $displayName?",
                body = "Do you want to unfollow $displayName?",
                confirmLabel = "Continue",
                dismissLabel = "Cancel",
                isDestructive = false
            )
            UnfollowConfirmationStep.FINAL_CONFIRMATION -> UnfollowConfirmationUiModel(
                title = "Final Confirmation",
                body = "This will permanently delete all NEXA chat messages, shared files, and your active connection with $displayName. Your saved phone contact on this device will NOT be deleted, and reconnecting later will start fresh as a new user.",
                confirmLabel = "Yes, Unfollow & Reset",
                dismissLabel = "Go Back / Cancel",
                isDestructive = true
            )
        }
    }

    /** Returns true only once final destructive confirmation is granted. */
    fun onPrimaryAction(): Boolean {
        if (isPendingRequest || currentStep == UnfollowConfirmationStep.FINAL_CONFIRMATION) {
            isConfirmedForExecution = true
            return true
        }
        currentStep = UnfollowConfirmationStep.FINAL_CONFIRMATION
        return false
    }

    fun onDismissOrGoBack() {
        isDismissed = true
    }
}

@Composable
fun UnfollowConfirmationDialog(
    displayName: String,
    isPendingRequest: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val stateMachine = remember(displayName, isPendingRequest) {
        UnfollowConfirmationStateMachine(displayName, isPendingRequest)
    }
    var step by remember(displayName, isPendingRequest) { mutableStateOf(stateMachine.currentStep) }
    val model = remember(step, displayName, isPendingRequest) { stateMachine.uiModel() }

    AlertDialog(
        onDismissRequest = {
            stateMachine.onDismissOrGoBack()
            onDismiss()
        },
        containerColor = Color(0xF611161F),
        title = {
            Text(
                text = model.title,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
        },
        text = {
            Text(
                text = model.body,
                color = Color(0xFFB5BCC9),
                fontSize = 14.sp
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    val shouldExecute = stateMachine.onPrimaryAction()
                    step = stateMachine.currentStep
                    if (shouldExecute) {
                        onConfirm()
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (model.isDestructive) MaterialTheme.colorScheme.error else Color(0xFF2B3444),
                    contentColor = Color.White
                )
            ) {
                Text(model.confirmLabel, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            OutlinedButton(
                onClick = {
                    stateMachine.onDismissOrGoBack()
                    onDismiss()
                }
            ) {
                Text(model.dismissLabel, color = Color(0xFFD0D7E2))
            }
        }
    )
}

@Composable
fun FollowConnectionsSheet(
    mode: FollowSheetMode,
    users: List<FollowUserProfileDto>,
    myNxId: String,
    isLoading: Boolean,
    busyNxIds: Set<String> = emptySet(),
    onToggleFollow: (FollowUserProfileDto) -> Unit,
    onUserClick: (FollowUserProfileDto) -> Unit,
    onDismiss: () -> Unit
) {
    val isDark = isSystemInDarkTheme()
    val primaryText = if (isDark) Color.White else Color(0xFF111111)
    val secondaryText = if (isDark) Color(0xFFA0A7B5) else Color(0xFF555B66)
    var pendingUnfollowUser by remember { mutableStateOf<FollowUserProfileDto?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        NexaGlassSurface(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 240.dp, max = 520.dp),
            shape = RoundedCornerShape(24.dp),
            surfaceColor = if (isDark) Color(0xF5151920) else Color(0xF8FFFFFF),
            elevation = 8.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${mode.title} (${users.size})",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = primaryText
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close",
                            tint = secondaryText
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                when {
                    isLoading -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(160.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(color = NexaFollowMint, strokeWidth = 2.5.dp)
                        }
                    }
                    users.isEmpty() -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(140.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (mode == FollowSheetMode.FOLLOWERS) "No followers yet" else "Not following anyone yet",
                                color = secondaryText,
                                fontSize = 14.sp
                            )
                        }
                    }
                    else -> {
                        LazyColumn(
                            contentPadding = PaddingValues(vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(users, key = { it.nxId }) { user ->
                                val isSelf = user.nxId.equals(myNxId, ignoreCase = true)
                                val rowState = when {
                                    user.isMutual -> FollowRelationshipState.MUTUAL
                                    user.isFollowedByMe -> FollowRelationshipState.FOLLOWING
                                    else -> FollowRelationshipState.NOT_FOLLOWING
                                }

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(if (isDark) Color.White.copy(alpha = 0.05f) else Color.Black.copy(alpha = 0.03f))
                                        .clickable { onUserClick(user) }
                                        .padding(horizontal = 10.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    NexaAvatar(
                                        nexaAvatarUrl = user.avatarUrl,
                                        deviceContactPhotoUri = null,
                                        displayName = user.displayName,
                                        size = 40.dp,
                                        modifier = Modifier.clip(CircleShape)
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = user.displayName,
                                            color = primaryText,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 14.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = user.nxId,
                                                color = secondaryText,
                                                fontSize = 11.sp,
                                                fontFamily = FontFamily.Monospace,
                                                maxLines = 1
                                            )
                                            if (user.followsMe && !isSelf) {
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text(
                                                    text = "• Follows you",
                                                    color = NexaFollowMint,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Medium
                                                )
                                            }
                                        }
                                    }
                                    if (!isSelf) {
                                        Spacer(modifier = Modifier.width(8.dp))
                                        NexaFollowActionButton(
                                            state = rowState,
                                            isBusy = busyNxIds.contains(user.nxId),
                                            compact = true,
                                            onClick = {
                                                if (user.isFollowedByMe) {
                                                    pendingUnfollowUser = user
                                                } else {
                                                    onToggleFollow(user)
                                                }
                                            }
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

    pendingUnfollowUser?.let { target ->
        UnfollowConfirmationDialog(
            displayName = target.displayName,
            isPendingRequest = false,
            onConfirm = {
                pendingUnfollowUser = null
                onToggleFollow(target)
            },
            onDismiss = { pendingUnfollowUser = null }
        )
    }
}
