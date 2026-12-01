package com.nexa.app.presentation.chat.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Refresh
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
import com.nexa.app.domain.model.MediaTransferUiState
import com.nexa.app.domain.model.TransferStage
import com.nexa.app.domain.model.toMediaTransferUiState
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
    mediaTransferState: MediaTransferUiState? = null,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
    onOpenOrSave: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    onRetry: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    isHighlighted: Boolean = false,
    reactions: List<String> = emptyList(),
    onReactionClick: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val isDark = isSystemInDarkTheme()
    val isIncoming = transfer.isIncoming
    val alignment = if (isIncoming) Alignment.Start else Alignment.End

    val resolvedState = remember(transfer, mediaTransferState, speedMBps) {
        mediaTransferState ?: transfer.toMediaTransferUiState(speedMBps = speedMBps)
    }

    val status = transfer.status.uppercase()
    val secState = transfer.securityState.uppercase()

    val isQueuedInFifo = resolvedState.stage == TransferStage.QUEUED_IN_FIFO
    val isPreparing = status == "PREPARING" || secState == "PREPARING"
    val isAwaitingRelease = status == "SCAN_PASSED" && secState == "WAITING_FOR_USER_ACCEPTANCE"
    val isScanning = !isAwaitingRelease && (resolvedState.stage == TransferStage.SANDBOX_SCANNING || status == "VERIFYING" || secState == "SCANNING" || isPreparing)
    val isRejected = resolvedState.stage == TransferStage.BLOCKED_THREAT || status.contains("REJECTED") || secState == "SCAN_REJECTED"
    val isFailed = resolvedState.stage == TransferStage.FAILED || status == "FAILED" || status == "SCAN_ERROR"
    val isSafe = secState == "SAFE" || status == "SCAN_PASSED" || status == "COMPLETED" || secState == "RELEASED"
    val isOffered = isIncoming && (status == "OFFERED" || secState == "OFFERED" || (secState == "WAITING_FOR_USER_ACCEPTANCE" && !transfer.isExplicitlyAccepted && status != "SCAN_PASSED"))
    val isTransferring = !isOffered && resolvedState.stage == TransferStage.TRANSFERRING && !isRejected && !isFailed
    val isReleased = resolvedState.stage == TransferStage.VERIFIED_COMPLETE || secState == "RELEASED" || status == "COMPLETED"

    val isImageOrVideo = remember(transfer.fileName) {
        val ext = transfer.fileName.substringAfterLast('.', "").lowercase()
        ext in setOf("jpg", "jpeg", "png", "webp", "gif", "mp4", "mkv", "mov")
    }

    // Heavy blur lock: 24.dp during preparation/scanning/rejection, smoothly animated to 0.dp on SAFE
    val targetBlur = when {
        isRejected || isFailed -> 28.dp
        isQueuedInFifo || isPreparing -> 24.dp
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

    val percent = resolvedState.progressPercent.coerceIn(0, 100)
    val progress = percent / 100f
    val animatedProgress by animateFloatAsState(
        targetValue = progress,
        animationSpec = tween(durationMillis = 220),
        label = "media_progress_anim"
    )
    val scanPct = (if (resolvedState.scanProgressPercent > 0) resolvedState.scanProgressPercent else percent).coerceIn(0, 100)
    val animatedScanProgress by animateFloatAsState(
        targetValue = scanPct / 100f,
        animationSpec = tween(durationMillis = 220),
        label = "sandbox_scan_progress_anim"
    )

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
            isSelected = isHighlighted,
            elevation = 3.dp
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                if (transfer.isForwarded) {
                    Text(
                        text = "↪ Forwarded",
                        fontSize = 10.sp,
                        fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
                        fontWeight = FontWeight.Medium,
                        color = if (isDark) Color(0xFF94A3B8) else Color(0xFF64748B),
                        modifier = Modifier.padding(bottom = 6.dp)
                    )
                }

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
                        isQueuedInFifo -> {
                            Box(
                                modifier = Modifier
                                    .background(Color(0xB30F172A), RoundedCornerShape(20.dp))
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_nexa_clock_fading),
                                        contentDescription = "Queued",
                                        tint = Color(0xFF94A3B8),
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Waiting in queue...",
                                        color = Color.White,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }

                        isScanning -> {
                            Box(
                                modifier = Modifier
                                    .background(Color(0xB30F172A), RoundedCornerShape(20.dp))
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_nexa_scan_search),
                                        contentDescription = "Scanning",
                                        tint = Color(0xFF38BDF8),
                                        modifier = Modifier
                                            .size(18.dp)
                                            .rotate(scannerRotation)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Sandbox Scan · $scanPct%",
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

                        isFailed -> {
                            Box(
                                modifier = Modifier
                                    .background(Color(0xB3B91C1C), RoundedCornerShape(20.dp))
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "Transfer Failed",
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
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
                                        text = "Scan Passed • 100%",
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
                                    .background(Color(0xAA0F172A), CircleShape)
                                    .size(46.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(
                                    progress = { animatedProgress },
                                    modifier = Modifier.size(36.dp),
                                    color = Color(0xFF34D399),
                                    trackColor = Color(0x3334D399),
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

                // 3. Dark-Slate Liquid-Glass Dual-Phase Progress Section
                if (isQueuedInFifo || isScanning || isTransferring) {
                    Spacer(modifier = Modifier.height(8.dp))
                    val glassAccentColor = when {
                        isQueuedInFifo -> Color(0xFF94A3B8)
                        isScanning -> Color(0xFF38BDF8)
                        else -> Color(0xFF34D399)
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xD90F172A))
                            .border(
                                width = 0.8.dp,
                                color = glassAccentColor.copy(alpha = 0.35f),
                                shape = RoundedCornerShape(12.dp)
                            )
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        when {
                            isQueuedInFifo -> {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_nexa_clock_fading),
                                        contentDescription = "Queued",
                                        tint = glassAccentColor,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Waiting in queue...",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = Color(0xFFE2E8F0)
                                    )
                                }
                                Spacer(modifier = Modifier.height(6.dp))
                                LinearProgressIndicator(
                                    progress = { 0f },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(5.dp)
                                        .clip(RoundedCornerShape(3.dp)),
                                    color = glassAccentColor,
                                    trackColor = glassAccentColor.copy(alpha = 0.22f),
                                    strokeCap = StrokeCap.Round
                                )
                            }

                            isScanning -> {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_nexa_shield),
                                            contentDescription = "Sandbox Scanning",
                                            tint = glassAccentColor,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = "Scanning in Sandbox · $scanPct%",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = Color.White
                                        )
                                    }
                                    Text(
                                        text = "$scanPct%",
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = glassAccentColor
                                    )
                                }
                                Spacer(modifier = Modifier.height(6.dp))
                                LinearProgressIndicator(
                                    progress = { animatedScanProgress },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(5.dp)
                                        .clip(RoundedCornerShape(3.dp)),
                                    color = glassAccentColor,
                                    trackColor = glassAccentColor.copy(alpha = 0.22f),
                                    strokeCap = StrokeCap.Round
                                )
                            }

                            isTransferring -> {
                                val actionPrefix = if (isIncoming) "Receiving" else "Sending"
                                val transferredFormatted = remember(resolvedState.transferredBytes) {
                                    formatBytes(resolvedState.transferredBytes)
                                }
                                val totalFormatted = remember(resolvedState.totalBytes) {
                                    formatBytes(resolvedState.totalBytes)
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            imageVector = if (isIncoming) Icons.Rounded.ArrowDownward else Icons.Rounded.ArrowUpward,
                                            contentDescription = actionPrefix,
                                            tint = glassAccentColor,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Spacer(modifier = Modifier.width(5.dp))
                                        Text(
                                            text = "$actionPrefix · $percent%",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = Color.White
                                        )
                                    }
                                    if (speedMBps != null && speedMBps > 0.0) {
                                        Text(
                                            text = "${DecimalFormat("#0.0").format(speedMBps)} MB/s",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = Color(0xFFCBD5E1)
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(6.dp))
                                LinearProgressIndicator(
                                    progress = { animatedProgress },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(5.dp)
                                        .clip(RoundedCornerShape(3.dp)),
                                    color = glassAccentColor,
                                    trackColor = glassAccentColor.copy(alpha = 0.22f),
                                    strokeCap = StrokeCap.Round
                                )
                                Spacer(modifier = Modifier.height(5.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "$transferredFormatted / $totalFormatted",
                                        fontSize = 10.sp,
                                        color = Color(0xFF94A3B8)
                                    )
                                    Text(
                                        text = if (status == "PENDING") "Awaiting peer" else "E2EE Active",
                                        fontSize = 10.sp,
                                        color = glassAccentColor.copy(alpha = 0.9f),
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                        }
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

                    // Rejected threat or Failed notice with optional Retry
                    isRejected || isFailed -> {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = transfer.threatDetails ?: if (isFailed) "Transfer interrupted or failed security check." else "File was blocked and purged from quarantine.",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.error,
                            lineHeight = 13.sp
                        )
                        if (isFailed && onRetry != null) {
                            Spacer(modifier = Modifier.height(6.dp))
                            OutlinedButton(
                                onClick = onRetry,
                                shape = RoundedCornerShape(8.dp),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = MaterialTheme.colorScheme.primary
                                )
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = "Retry",
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Retry", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }

                // Timestamp & Outgoing 4-State Delivery Indicator (Clock -> Single -> Double -> Blue)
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
                        val tickIconRes = when {
                            isReleased || status == "COMPLETED" || status == "READ" || status == "DELIVERED" -> R.drawable.ic_nexa_mark_read
                            status == "TRANSFERRING" || status == "CONNECTING" || status == "SENT" || status == "PENDING" -> R.drawable.ic_nexa_check
                            else -> R.drawable.ic_nexa_clock_fading
                        }
                        val tickTint = when {
                            isReleased || status == "COMPLETED" || status == "READ" -> Color(0xFF38BDF8)
                            isFailed || isRejected -> MaterialTheme.colorScheme.error
                            else -> if (isDark) Color(0x99FFFFFF) else Color(0x99000000)
                        }
                        Icon(
                            painter = painterResource(tickIconRes),
                            contentDescription = null,
                            tint = tickTint,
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
