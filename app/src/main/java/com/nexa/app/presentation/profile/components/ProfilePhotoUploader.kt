package com.nexa.app.presentation.profile.components

import android.content.Context
import android.net.Uri
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.nexa.app.R
import com.nexa.app.core.media.OnDeviceMediaCompressor
import com.nexa.app.core.security.OnDeviceMediaSecurityScanner
import com.nexa.app.core.security.QuarantineVaultManager
import com.nexa.app.core.theme.NexaVerifiedGreen
import com.nexa.app.core.theme.NexaWarningOrange
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

enum class ProfilePhotoStage {
    IDLE,
    PREPARING,
    SCANNING,
    COMPRESSING,
    SAFE,
    REJECTED
}

/**
 * Production Zero-Trust Profile Photo Processing Component.
 *
 * Enforces the exact 4-Gate Pipeline:
 * 1. Sandboxing: Copies raw URI stream into AES-256-GCM quarantine vault.
 * 2. On-Device Scan: Deep scan for LSB/EOF steganography, polyglots, and decompression bombs.
 * 3. Sanitizing Re-encode: Downsamples to max 1024x1024, re-encodes to 82% WebP, strips 100% EXIF/GPS.
 * 4. Heavy Blur Lock: 24.dp blur locked until scan passes, smoothly revealing sanitized avatar.
 */
@Composable
fun ProfilePhotoUploader(
    photoUri: Uri?,
    onPhotoVerified: (File) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var currentStage by remember { mutableStateOf(ProfilePhotoStage.IDLE) }
    var statusMessage by remember { mutableStateOf("Preparing image...") }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var sanitizedOutputFile by remember { mutableStateOf<File?>(null) }

    val infiniteTransition = rememberInfiniteTransition(label = "profile_scanner")
    val scannerRotation by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "rotation"
    )

    val targetBlur = when (currentStage) {
        ProfilePhotoStage.IDLE, ProfilePhotoStage.PREPARING, ProfilePhotoStage.SCANNING, ProfilePhotoStage.COMPRESSING -> 24.dp
        ProfilePhotoStage.REJECTED -> 28.dp
        ProfilePhotoStage.SAFE -> 0.dp
    }
    val animatedBlur by animateDpAsState(
        targetValue = targetBlur,
        animationSpec = tween(durationMillis = 500),
        label = "profile_blur"
    )

    LaunchedEffect(photoUri) {
        if (photoUri == null) {
            currentStage = ProfilePhotoStage.IDLE
            return@LaunchedEffect
        }

        withContext(Dispatchers.IO) {
            val transferId = System.currentTimeMillis()
            val vaultManager = QuarantineVaultManager(context)
            val scanner = OnDeviceMediaSecurityScanner(context)
            val compressor = OnDeviceMediaCompressor(context)

            // Step 1: Sandbox Copy & Hash Lock
            currentStage = ProfilePhotoStage.PREPARING
            statusMessage = "Securing photo in encrypted sandbox..."
            val stageResult = vaultManager.stageOutgoingFromUri(photoUri, transferId, "profile_avatar.jpg")
            if (stageResult.isFailure) {
                currentStage = ProfilePhotoStage.REJECTED
                errorMessage = stageResult.exceptionOrNull()?.message ?: "Failed to stage photo"
                return@withContext
            }

            // Step 2: On-Device Security Scan
            currentStage = ProfilePhotoStage.SCANNING
            statusMessage = "Scanning for malware & hidden payloads..."
            val scanTemp = vaultManager.decryptToTemporaryScanFile(transferId, isIncoming = false).getOrNull()
            if (scanTemp == null) {
                currentStage = ProfilePhotoStage.REJECTED
                errorMessage = "Unable to inspect sandboxed photo"
                return@withContext
            }

            val scanReport = scanner.scanFile(scanTemp, "profile_avatar.jpg")
            if (scanTemp.exists()) scanTemp.delete()

            if (scanReport.isRejected) {
                currentStage = ProfilePhotoStage.REJECTED
                errorMessage = scanReport.reason ?: "Photo was rejected by security policy"
                vaultManager.handleSuspiciousFile(transferId, isIncoming = false)
                return@withContext
            }

            // Step 3: Type-Aware Compression & 100% EXIF/GPS Stripping
            currentStage = ProfilePhotoStage.COMPRESSING
            statusMessage = "Optimizing (~20-30% size) & stripping metadata..."
            val rawDecrypted = File(context.cacheDir, "profile_raw_$transferId.tmp")
            val decryptOk = vaultManager.decryptOutgoingTo(transferId, rawDecrypted)
            if (decryptOk.isFailure) {
                currentStage = ProfilePhotoStage.REJECTED
                errorMessage = "Failed to prepare photo for optimization"
                return@withContext
            }

            val compResult = compressor.compressProfilePhoto(rawDecrypted)
            if (rawDecrypted.exists()) rawDecrypted.delete()

            if (compResult.isFailure) {
                currentStage = ProfilePhotoStage.REJECTED
                errorMessage = compResult.exceptionOrNull()?.message ?: "Compression failed"
                return@withContext
            }

            val finalFile = compResult.getOrThrow().processedFile
            sanitizedOutputFile = finalFile
            currentStage = ProfilePhotoStage.SAFE
            statusMessage = "Photo verified & sanitized"
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Circular Avatar Container with Heavy Blur Lock
        Box(
            modifier = Modifier
                .size(140.dp)
                .clip(CircleShape)
                .background(Color(0xFF202020))
                .border(3.dp, if (currentStage == ProfilePhotoStage.SAFE) NexaVerifiedGreen else Color(0x33FFFFFF), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            val displayModel = sanitizedOutputFile ?: photoUri
            if (displayModel != null) {
                AsyncImage(
                    model = displayModel,
                    contentDescription = "Profile Photo Preview",
                    modifier = Modifier
                        .fillMaxSize()
                        .blur(animatedBlur),
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop
                )
            }

            // Overlay indicator in center of circle
            when (currentStage) {
                ProfilePhotoStage.PREPARING, ProfilePhotoStage.SCANNING, ProfilePhotoStage.COMPRESSING -> {
                    Box(
                        modifier = Modifier
                            .size(50.dp)
                            .background(Color(0x99000000), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_nexa_scan_search),
                            contentDescription = "Scanning",
                            tint = NexaWarningOrange,
                            modifier = Modifier
                                .size(24.dp)
                                .rotate(scannerRotation)
                        )
                    }
                }
                ProfilePhotoStage.REJECTED -> {
                    Box(
                        modifier = Modifier
                            .size(50.dp)
                            .background(Color(0xB3D32F2F), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_nexa_close),
                            contentDescription = "Rejected",
                            tint = Color.White,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
                ProfilePhotoStage.SAFE -> {
                    // Clean avatar visible with no blur
                }
                ProfilePhotoStage.IDLE -> {}
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Status Label & Details
        Text(
            text = statusMessage,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = when (currentStage) {
                ProfilePhotoStage.SAFE -> NexaVerifiedGreen
                ProfilePhotoStage.REJECTED -> MaterialTheme.colorScheme.error
                else -> Color.White
            }
        )

        if (errorMessage != null) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = errorMessage ?: "",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.error
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Action Buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)
        ) {
            OutlinedButton(
                onClick = onCancel,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text("Cancel")
            }

            Button(
                onClick = {
                    sanitizedOutputFile?.let { onPhotoVerified(it) }
                },
                enabled = currentStage == ProfilePhotoStage.SAFE && sanitizedOutputFile != null,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(containerColor = NexaVerifiedGreen)
            ) {
                Text("Apply Photo", fontWeight = FontWeight.Bold)
            }
        }
    }
}
