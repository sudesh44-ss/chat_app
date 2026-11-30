package com.nexa.app.presentation.chat.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.nexa.app.R
import com.nexa.app.core.theme.NexaBadgeMonospace
import com.nexa.app.core.theme.NexaVerifiedGreen
import com.nexa.app.core.theme.NexaWarningOrange
import com.nexa.app.data.local.entity.TransferEntity
import com.nexa.app.presentation.common.glass.NexaGlassSurface
import java.io.File
import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Production Jetpack Compose Zero-Trust Media & File Transfer Bubble.
 *
 * Implements the 4-Gate State Machine:
 * Sender:   PREPARING -> SCANNING -> (REJECTED | SAFE -> TRANSFERRING -> DELIVERED)
 * Receiver: OFFERED -> DOWNLOADING -> SCANNING -> (REJECTED | SAFE -> ACCEPTED / RELEASED)
 *
 * Enforces Heavy Blur Lock (24.dp) while unverified, smoothly animated down to 0.dp upon verified scan pass.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MediaTransferBubble(
    transfer: TransferEntity,
    speedMBps: Double? = null,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
    onOpenOrSave: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    reactions: List<String> = emptyList(),
    onReactionClick: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val isDark = isSystemInDarkTheme()
    val isIncoming = transfer.isIncoming
    val alignment = if (isIncoming) Alignment.Start else Alignment.End

    val status = transfer.status.uppercase()
    val secState = transfer.securityState.uppercase()

    val isPreparing = status == "PREPARING" || secState == "PREPARING"
    val isScanning = status == "VERIFYING" || secState == "SCANNING" || isPreparing
    val isRejected = status.contains("REJECTED") || status == "FAILED" || secState == "SCAN_REJECTED"
    val isSafe = secState == "SAFE" || status == "SCAN_PASSED" || status == "COMPLETED" || secState == "RELEASED"
    val isOffered = status == "OFFERED" || secState == "OFFERED" || secState == "WAITING_FOR_USER_ACCEPTANCE" && !transfer.isExplicitlyAccepted && status != "SCAN_PASSED"
    val isTransferring = status == "TRANSFERRING" || status == "ACTIVE" || status == "CONNECTING"
    val isAwaitingRelease = status == "SCAN_PASSED" && secState == "WAITING_FOR_USER_ACCEPTANCE"
    val isReleased = secState == "RELEASED" || status == "COMPLETED"

    val isImageOrVideo = remember(transfer.fileName) {
        val ext = transfer.fileName.substringAfterLast('.', "").lowercase()
        ext in setOf("jpg", "jpeg", "png", "webp", "gif", "mp4", "mkv", "mov")
    }

    // Heavy blur lock: 24.dp during preparation/scanning/rejection, smoothly animated to 0.dp on SAFE
    val targetBlur = when {
        isRejected -> 28.dp
        isPreparing -> 24.dp
        isScanning || isOffered -> 24.dp
        isTransferring -> 12.dp
        isSafe || isAwaitingRelease || isReleased -> 0.dp
        else -> 16.dp
    }
    val animatedBlur by animateDpAsState(
        targetValue = targetBlur,
        animationSpec = tween(durationMillis = 600),
        label = "blur_reveal_anim"
    )

    val infiniteTransition = rememberInfiniteTransition(label = "scanner_rotation")
    val scannerRotation by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(1400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "rotation"
    )

    val formattedSize = remember(transfer.fileSizeBytes) {
        formatBytes(transfer.fileSizeBytes)
    }

    val bubbleShape = if (isIncoming) {
        RoundedCornerShape(topStart = 6.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 18.dp)
    } else {
        RoundedCornerShape(topStart = 18.dp, topEnd = 6.dp, bottomStart = 18.dp, bottomEnd = 18.dp)
    }

    val progress = if (transfer.totalChunks > 0) {
        (transfer.chunksCompleted.toFloat() / transfer.totalChunks.toFloat()).coerceIn(0f, 1f)
    } else 0f
    val percent = (progress * 100).toInt()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalAlignment = alignment
    ) {
        NexaGlassSurface(
            modifier = Modifier
                .widthIn(min = 260.dp, max = 320.dp)
                .combinedClickable(
                    onClick = {
                        if (isReleased) {
                            onOpenOrSave()
                        }
                    },
                    onLongClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onLongClick?.invoke()
                    }
                ),
            shape = bubbleShape,
            surfaceColor = if (isDark) Color(0xDD1E1E1E) else Color(0xF2FFFFFF),
            elevation = 3.dp
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                // 1. Thumbnail / Visual Preview Box with Blur Filter
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(150.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isDark) Color(0xFF141414) else Color(0xFFE9ECEF)),
                    contentAlignment = Alignment.Center
                ) {
                    val previewModel: Any? = remember(transfer.localUri, transfer.quarantinePath) {
                        val raw = transfer.localUri.ifBlank { transfer.quarantinePath ?: "" }
                        when {
                            raw.startsWith("content://") || raw.startsWith("android.resource://") -> android.net.Uri.parse(raw)
                            raw.startsWith("file://") -> File(android.net.Uri.parse(raw).path ?: "")
                            raw.isNotBlank() && File(raw).exists() -> File(raw)
                            !transfer.quarantinePath.isNullOrBlank() && File(transfer.quarantinePath).exists() -> File(transfer.quarantinePath)
                            else -> null
                        }
                    }

                    if (isImageOrVideo && previewModel != null) {
                        AsyncImage(
                            model = previewModel,
                            contentDescription = transfer.fileName,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(150.dp)
                                .blur(animatedBlur),
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop
                        )
                    } else {
                        // Generic Document / Media Icon Box with blur
                        Box(
                            modifier = Modifier
                                .size(72.dp)
                                .blur(animatedBlur)
                                .background(
                                    when {
                                        isRejected -> MaterialTheme.colorScheme.error.copy(alpha = 0.2f)
                                        isSafe -> NexaVerifiedGreen.copy(alpha = 0.2f)
                                        else -> MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)
                                    },
                                    CircleShape
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                painter = painterResource(
                                    if (isImageOrVideo) R.drawable.ic_nexa_camera else R.drawable.ic_nexa_file
                                ),
                                contentDescription = null,
                                modifier = Modifier.size(36.dp),
                                tint = when {
                                    isRejected -> MaterialTheme.colorScheme.error
                                    isSafe -> NexaVerifiedGreen
                                    else -> MaterialTheme.colorScheme.primary
                                }
                            )
                        }
                    }

                    // Overlay State Badge in center of visual box
                    when {
                        isScanning -> {
                            Box(
                                modifier = Modifier
                                    .background(Color(0x99000000), RoundedCornerShape(20.dp))
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_nexa_scan_search),
                                        contentDescription = "Scanning",
                                        tint = NexaWarningOrange,
                                        modifier = Modifier
                                            .size(18.dp)
                                            .rotate(scannerRotation)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = if (isPreparing) "Securing in sandbox..." else "Scanning for threats...",
                                        color = Color.White,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }

                        isRejected -> {
                            Box(
                                modifier = Modifier
                                    .background(Color(0xB3D32F2F), RoundedCornerShape(20.dp))
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_nexa_close),
                                        contentDescription = "Blocked",
                                        tint = Color.White,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Threat Blocked • Locked",
                                        color = Color.White,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }

                        isAwaitingRelease -> {
                            Box(
                                modifier = Modifier
                                    .background(Color(0xB31B5E20), RoundedCornerShape(20.dp))
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_nexa_badge_check),
                                        contentDescription = "Safe",
                                        tint = Color.White,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Scan Passed • Safe",
                                        color = Color.White,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }

                        isTransferring -> {
                            Box(
                                modifier = Modifier
                                    .background(Color(0x99000000), CircleShape)
                                    .size(44.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(
                                    progress = { progress },
                                    modifier = Modifier.size(34.dp),
                                    color = MaterialTheme.colorScheme.primary,
                                    strokeWidth = 3.dp
                                )
                                Text(
                                    text = "$percent%",
                                    color = Color.White,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // 2. File Name & Size Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = transfer.fileName,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = if (isDark) Color.White else Color(0xFF111111)
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "$formattedSize • ${if (isIncoming) "Incoming" else "Outgoing"}",
                            fontSize = 11.sp,
                            color = if (isDark) Color(0xFFAAAAAA) else Color(0xFF666666)
                        )
                    }

                    // Security Shield Icon Indicator
                    val shieldColor = when {
                        isRejected -> MaterialTheme.colorScheme.error
                        isSafe || isAwaitingRelease || isReleased -> NexaVerifiedGreen
                        else -> NexaWarningOrange
                    }
                    Icon(
                        painter = painterResource(
                            if (isSafe || isReleased) R.drawable.ic_nexa_badge_check else R.drawable.ic_nexa_shield
                        ),
                        contentDescription = "Security Status",
                        tint = shieldColor,
                        modifier = Modifier.size(18.dp)
                    )
                }

                // Optional Media / File Caption
                if (!transfer.caption.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = transfer.caption,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Normal,
                        color = if (isDark) Color(0xFFE2E8F0) else Color(0xFF1E293B),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 2.dp)
                    )
                }

                // 3. Status Bar & Speed Info (during transfer)
                if (isTransferring) {
                    Spacer(modifier = Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp)),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.2f),
                        strokeCap = StrokeCap.Round
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = if (speedMBps != null && speedMBps > 0.0) "${DecimalFormat("#0.0").format(speedMBps)} MB/s" else "Streaming P2P...",
                            fontSize = 10.sp,
                            color = if (isDark) Color(0xFF888888) else Color(0xFF777777)
                        )
                        Text(
                            text = "$percent%",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                // 4. Action Buttons based on User Consent Gate
                when {
                    // Receiver Consent Gate 1: Offer received -> [Download & Scan] vs [Decline]
                    isIncoming && isOffered -> {
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = onDecline,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(8.dp),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = MaterialTheme.colorScheme.error
                                )
                            ) {
                                Text("Decline", fontSize = 11.sp)
                            }
                            Button(
                                onClick = onAccept,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(8.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primary
                                )
                            ) {
                                Text("Download & Scan", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    // Receiver Release Gate 2: Scan passed -> [Save to NEXA / Open]
                    isIncoming && isAwaitingRelease -> {
                        Spacer(modifier = Modifier.height(10.dp))
                        Button(
                            onClick = onOpenOrSave,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = NexaVerifiedGreen
                            )
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_nexa_check),
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = Color.White
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Save & Open File", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    // Completed / Released -> Tap to open
                    isReleased -> {
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpenOrSave() }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_nexa_badge_check),
                                contentDescription = "Verified",
                                tint = NexaVerifiedGreen,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Verified & Stored Locally",
                                fontSize = 10.sp,
                                color = NexaVerifiedGreen,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.weight(1f))
                            Text(
                                text = "Open →",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    // Active transfer controls: Pause / Cancel
                    isTransferring -> {
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            Text(
                                text = "Cancel",
                                color = MaterialTheme.colorScheme.error,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clickable { onCancel() }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }

                    // Rejected threat notice
                    isRejected -> {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = transfer.threatDetails ?: "File was blocked and purged from quarantine.",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.error,
                            lineHeight = 13.sp
                        )
                    }
                }

                // Timestamp & Outgoing Delivery Indicator
                val formattedTime = remember(transfer.timestamp) {
                    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(transfer.timestamp))
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = formattedTime,
                        fontSize = 10.sp,
                        color = if (isDark) Color(0x99FFFFFF) else Color(0x99000000)
                    )
                    if (!isIncoming) {
                        Spacer(modifier = Modifier.width(4.dp))
                        Icon(
                            painter = painterResource(
                                if (isSafe || isReleased || status == "COMPLETED") R.drawable.ic_nexa_mark_read
                                else R.drawable.ic_nexa_check
                            ),
                            contentDescription = null,
                            tint = if (isSafe || isReleased || status == "COMPLETED") NexaVerifiedGreen else (if (isDark) Color(0x99FFFFFF) else Color(0x99000000)),
                            modifier = Modifier.size(13.dp)
                        )
                    }
                }
            }
        }

        // Reactions Display Badge (if any)
        if (reactions.isNotEmpty()) {
            Row(
                modifier = Modifier.padding(
                    start = if (!isIncoming) 0.dp else 8.dp,
                    end = if (!isIncoming) 8.dp else 0.dp,
                    top = 2.dp
                ),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                reactions.distinct().forEach { reaction ->
                    val count = reactions.count { it == reaction }
                    NexaReactionBadge(
                        reaction = reaction,
                        count = count,
                        onClick = { onReactionClick?.invoke(reaction) }
                    )
                }
            }
        }
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB")
    val digitGroups = (Math.log10(bytes.toDouble()) / Math.log10(1024.0)).toInt().coerceIn(0, 3)
    return DecimalFormat("#,##0.#").format(bytes / Math.pow(1024.0, digitGroups.toDouble())) + " " + units[digitGroups]
}
