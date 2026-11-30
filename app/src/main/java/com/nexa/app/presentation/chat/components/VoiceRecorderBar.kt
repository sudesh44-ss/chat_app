package com.nexa.app.presentation.chat.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexa.app.R
import com.nexa.app.core.audio.RecordingStatus
import com.nexa.app.core.audio.VoiceRecorderEngine
import com.nexa.app.presentation.common.glass.NexaGlassSurface
import java.io.File
import java.util.Locale

/**
 * Production Voice Recording Bar for NEXA.
 *
 * Implements:
 * - Real-time scrolling mint-green waveform sampled every ~60ms from MediaRecorder.maxAmplitude.
 * - Pulsing recording dot + elapsed minutes:seconds timer.
 * - Slide-to-cancel or tap to discard.
 * - Lock mode button for hands-free recording with Pause/Resume and Discard controls.
 * - Quick-dispatch Mint Send button.
 */
@Composable
fun VoiceRecorderBar(
    engine: VoiceRecorderEngine,
    onCancel: () -> Unit,
    onSend: (file: File, durationMs: Long, waveform: List<Float>) -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = isSystemInDarkTheme()
    val status by engine.status.collectAsState()
    val elapsedMillis by engine.elapsedMillis.collectAsState()
    val liveWaveform by engine.liveWaveform.collectAsState()

    // Pulsing Red Dot Animation
    val infiniteTransition = rememberInfiniteTransition(label = "PulseRecording")
    val dotScale by infiniteTransition.animateFloat(
        initialValue = 0.85f,
        targetValue = 1.25f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "DotScale"
    )

    val surfaceColor = if (isDark) Color(0xFF16191E) else Color(0xFFF1F5F9)
    val textColor = if (isDark) Color(0xFFF1F5F9) else Color(0xFF0F172A)
    val hintColor = if (isDark) Color(0xFFA0AEC0) else Color(0xFF64748B)

    val totalSeconds = elapsedMillis / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    val timerString = String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds)

    val isLocked = status == RecordingStatus.LOCKED || status == RecordingStatus.PAUSED

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(54.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Discard Button (Available in Locked Mode)
        if (isLocked) {
            IconButton(
                onClick = {
                    engine.cancelRecording()
                    onCancel()
                },
                modifier = Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(if (isDark) Color(0x33EF4444) else Color(0x22EF4444))
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_nexa_delete),
                    contentDescription = "Discard Recording",
                    tint = Color(0xFFEF4444),
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        // Main Liquid Glass Recording Pill
        NexaGlassSurface(
            modifier = Modifier
                .weight(1f)
                .height(54.dp),
            shape = RoundedCornerShape(27.dp),
            surfaceColor = surfaceColor,
            elevation = 4.dp
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Pulsing Red Recording Dot
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .scale(if (status == RecordingStatus.PAUSED) 1f else dotScale)
                        .background(if (status == RecordingStatus.PAUSED) Color(0xFFEAB308) else Color(0xFFEF4444), CircleShape)
                )

                Spacer(modifier = Modifier.width(8.dp))

                // Timer (00:08)
                Text(
                    text = timerString,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = textColor
                )

                Spacer(modifier = Modifier.width(10.dp))

                // Live Scrolling Mint Waveform
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(28.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        liveWaveform.forEach { amplitude ->
                            val barHeight = (24.dp * amplitude).coerceIn(3.dp, 26.dp)
                            Box(
                                modifier = Modifier
                                    .width(2.5.dp)
                                    .height(barHeight)
                                    .clip(RoundedCornerShape(1.2.dp))
                                    .background(
                                        if (status == RecordingStatus.PAUSED) {
                                            Color(0xFFEAB308) // Yellow when paused
                                        } else {
                                            Color(0xFF34D399) // Mint green live
                                        }
                                    )
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                // Right action inside pill
                if (!isLocked) {
                    // Lock button to enter hands-free mode
                    IconButton(
                        onClick = { engine.lockRecording() },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_nexa_lock),
                            contentDescription = "Lock Hands-Free",
                            tint = Color(0xFF34D399),
                            modifier = Modifier.size(17.dp)
                        )
                    }

                    Spacer(modifier = Modifier.width(4.dp))

                    // Slide / Tap to Cancel
                    Text(
                        text = "Cancel",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = hintColor,
                        modifier = Modifier.clickable {
                            engine.cancelRecording()
                            onCancel()
                        }
                    )
                } else {
                    // Pause / Resume Toggle
                    IconButton(
                        onClick = {
                            if (status == RecordingStatus.PAUSED) {
                                engine.resumeRecording()
                            } else {
                                engine.pauseRecording()
                            }
                        },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            painter = painterResource(
                                id = if (status == RecordingStatus.PAUSED) R.drawable.ic_nexa_mic else R.drawable.ic_nexa_pause
                            ),
                            contentDescription = if (status == RecordingStatus.PAUSED) "Resume" else "Pause",
                            tint = if (status == RecordingStatus.PAUSED) Color(0xFF34D399) else textColor,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }

        // Circular Send Button (Mint Green #34D399, 46dp)
        IconButton(
            onClick = {
                val result = engine.stopRecording()
                if (result != null) {
                    onSend(result.audioFile, result.durationMs, result.waveform)
                } else {
                    onCancel()
                }
            },
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(Color(0xFF34D399))
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_nexa_send),
                contentDescription = "Send Voice Note",
                tint = Color.Black,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}
