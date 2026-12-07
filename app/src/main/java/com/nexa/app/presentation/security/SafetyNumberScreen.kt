package com.nexa.app.presentation.security

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.nexa.app.core.security.SafetyNumberEngine

/**
 * Signal-style 60-digit Safety Number Verification Modal & QR Screen.
 * Lets users compare their shared deterministic 60-digit grid or scan in person to verify MITM protection.
 */
@Composable
fun SafetyNumberVerificationDialog(
    localNxId: String,
    localPublicKeyHex: String,
    peerNxId: String,
    peerDisplayName: String,
    peerPublicKeyHex: String,
    onDismiss: () -> Unit,
    onVerifiedChanged: ((Boolean) -> Unit)? = null
) {
    val context = LocalContext.current
    val prefs = remember { SafetyNumberEngine.prefs(context) }
    val isDark = isSystemInDarkTheme()
    val primaryText = if (isDark) Color.White else Color(0xFF0F172A)
    val subText = if (isDark) Color(0xFF94A3B8) else Color(0xFF64748B)

    val safety60 = remember(localNxId, localPublicKeyHex, peerNxId, peerPublicKeyHex) {
        SafetyNumberEngine.compute60DigitSafetyNumber(
            localNxId = localNxId,
            localPublicKeyHex = localPublicKeyHex,
            remoteNxId = peerNxId,
            remotePublicKeyHex = peerPublicKeyHex
        )
    }
    val gridBlocks = remember(safety60) { SafetyNumberEngine.formatGridGroups(safety60) }
    val qrPayload = remember(safety60, localNxId, peerNxId) {
        SafetyNumberEngine.encodeQrPayload(safety60, localNxId, peerNxId)
    }
    val qrBitmap = remember(qrPayload) { generateSafetyQrBitmap(qrPayload, 440) }
    var isVerified by remember(peerNxId) {
        mutableStateOf(SafetyNumberEngine.isVerified(prefs, peerNxId))
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = if (isDark) Color(0xFF141923) else Color.White,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (isVerified) Icons.Default.VerifiedUser else Icons.Default.Security,
                    contentDescription = null,
                    tint = if (isVerified) Color(0xFF10B981) else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column {
                    Text("Verify Safety Number", fontWeight = FontWeight.Bold, fontSize = 17.sp, color = primaryText)
                    Text(peerDisplayName.ifBlank { peerNxId }, fontSize = 12.sp, color = subText)
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (qrBitmap != null) {
                    Box(
                        modifier = Modifier
                            .size(164.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.White)
                            .padding(8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            bitmap = qrBitmap.asImageBitmap(),
                            contentDescription = "Safety Number QR Code"
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                }

                // 4x3 Grid of twelve 5-digit blocks (60 digits total)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isDark) Color(0xFF1E293B) else Color(0xFFF1F5F9))
                        .border(1.dp, Color(0x22888888), RoundedCornerShape(12.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    for (row in 0 until 3) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly
                        ) {
                            for (col in 0 until 4) {
                                Text(
                                    text = gridBlocks[row * 4 + col],
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
                                    color = primaryText
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "If these 60 digits match $peerDisplayName's device in person, your E2EE channel is 100% MITM-free.",
                    fontSize = 11.5.sp,
                    color = subText,
                    textAlign = TextAlign.Center,
                    lineHeight = 16.sp
                )

                if (isVerified) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0x2210B981))
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Icon(Icons.Default.CheckCircle, contentDescription = null, tint = Color(0xFF10B981), modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Marked as Verified", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color(0xFF10B981))
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val next = !isVerified
                    isVerified = next
                    SafetyNumberEngine.setVerified(prefs, peerNxId, next, peerPublicKeyHex)
                    onVerifiedChanged?.invoke(next)
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isVerified) Color(0xFF475569) else Color(0xFF10B981)
                )
            ) {
                Text(if (isVerified) "Clear Verification" else "Mark as Verified", color = Color.White)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

private fun generateSafetyQrBitmap(content: String, sizePx: Int): Bitmap? {
    return runCatching {
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx)
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        for (x in 0 until sizePx) {
            for (y in 0 until sizePx) {
                bmp.setPixel(x, y, if (matrix[x, y]) AndroidColor.BLACK else AndroidColor.WHITE)
            }
        }
        bmp
    }.getOrNull()
}
