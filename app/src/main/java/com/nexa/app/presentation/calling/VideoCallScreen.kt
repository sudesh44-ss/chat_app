package com.nexa.app.presentation.calling

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.nexa.app.core.calling.CallSession
import com.nexa.app.core.calling.CallState
import org.webrtc.EglBase
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack
import kotlin.math.roundToInt

@Composable
fun VideoCallScreen(
    session: CallSession,
    localTrack: VideoTrack?,
    remoteTrack: VideoTrack?,
    eglBaseContext: EglBase.Context,
    isPipMode: Boolean = false,
    onEnterPip: () -> Unit = {},
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit = {},
    onToggleVideo: () -> Unit,
    onSwitchCamera: () -> Unit,
    onEndCall: () -> Unit
) {
    var showControls by remember { mutableStateOf(true) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }

    val durationText = when (session.callState) {
        CallState.OUTGOING_RINGING -> "Ringing..."
        CallState.CONNECTING -> "Connecting Video..."
        CallState.CONNECTED -> {
            val mins = session.durationSeconds / 60
            val secs = session.durationSeconds % 60
            val time = String.format("%02d:%02d", mins, secs)
            if (session.bitrateKbps in 1..49) {
                "Poor connection • Audio only ($time)"
            } else {
                time
            }
        }
        CallState.RECONNECTING -> "Reconnecting (${session.tunnelGraceSecondsLeft}s)..."
        CallState.ENDED -> "Call Ended"
        else -> ""
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable {
                if (!isPipMode) showControls = !showControls
            }
    ) {
        // 1. Full Screen Remote Video or Fallback Avatar
        if (remoteTrack != null) {
            WebRtcVideoSurface(
                videoTrack = remoteTrack,
                eglBaseContext = eglBaseContext,
                isMirror = false,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        modifier = Modifier
                            .size(120.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF2563EB)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = session.peerDisplayName.take(2).uppercase(),
                            color = Color.White,
                            fontSize = 40.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = session.peerDisplayName,
                        color = Color.White,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = durationText,
                        color = Color(0xFF38BDF8),
                        fontSize = 15.sp
                    )
                }
            }
        }

        // When in native Android Picture-in-Picture mode, omit all overlays
        if (!isPipMode) {
            // 2. Auto-Hiding Top Bar Overlay
            AnimatedVisibility(
                visible = showControls,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.TopCenter)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 48.dp, start = 20.dp, end = 20.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = session.peerDisplayName,
                            color = Color.White,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = durationText,
                            color = Color(0xFFE2E8F0),
                            fontSize = 14.sp
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // Safety emojis badge
                        if (session.safetyVerificationEmojis.isNotBlank()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier
                                    .background(Color(0xFF0F172A).copy(alpha = 0.7f), RoundedCornerShape(16.dp))
                                    .border(1.dp, Color(0xFF334155), RoundedCornerShape(16.dp))
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Security,
                                    contentDescription = null,
                                    tint = Color(0xFF10B981),
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = session.safetyVerificationEmojis,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        // PiP minimize button
                        IconButton(
                            onClick = onEnterPip,
                            modifier = Modifier
                                .size(40.dp)
                                .background(Color(0xFF0F172A).copy(alpha = 0.7f), CircleShape)
                        ) {
                            Icon(
                                imageVector = Icons.Default.PictureInPictureAlt,
                                contentDescription = "Minimize to PiP",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }

            // 3. Draggable Picture-in-Picture Local Video Preview
            if (localTrack != null && session.isVideoEnabled) {
                Box(
                    modifier = Modifier
                        .offset { IntOffset(offsetX.roundToInt(), offsetY.roundToInt()) }
                        .padding(top = 110.dp, end = 16.dp)
                        .align(Alignment.TopEnd)
                        .size(width = 110.dp, height = 160.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .border(2.dp, Color(0xFF38BDF8), RoundedCornerShape(14.dp))
                        .pointerInput(Unit) {
                            detectDragGestures { change, dragAmount ->
                                change.consume()
                                offsetX += dragAmount.x
                                offsetY += dragAmount.y
                            }
                        }
                        .clickable { onSwitchCamera() }
                ) {
                    WebRtcVideoSurface(
                        videoTrack = localTrack,
                        eglBaseContext = eglBaseContext,
                        isMirror = session.isFrontCamera,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            // 4. Bottom Glass Dock Overlay
            AnimatedVisibility(
                visible = showControls,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 36.dp)
            ) {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        modifier = Modifier
                            .background(Color(0xFF0F172A).copy(alpha = 0.85f), RoundedCornerShape(32.dp))
                            .border(1.dp, Color(0xFF334155).copy(alpha = 0.5f), RoundedCornerShape(32.dp))
                            .padding(horizontal = 18.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Mute Mic
                        IconButton(
                            onClick = onToggleMute,
                            modifier = Modifier
                                .size(50.dp)
                                .background(
                                    if (session.isMicMuted) Color.White else Color(0xFF1E293B),
                                    CircleShape
                                ),
                            colors = IconButtonDefaults.iconButtonColors(
                                contentColor = if (session.isMicMuted) Color.Black else Color.White
                            )
                        ) {
                            Icon(
                                imageVector = if (session.isMicMuted) Icons.Default.MicOff else Icons.Default.Mic,
                                contentDescription = "Mute"
                            )
                        }

                        // Flip Camera
                        IconButton(
                            onClick = onSwitchCamera,
                            modifier = Modifier
                                .size(50.dp)
                                .background(Color(0xFF1E293B), CircleShape),
                            colors = IconButtonDefaults.iconButtonColors(contentColor = Color.White)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Cameraswitch,
                                contentDescription = "Flip Camera"
                            )
                        }

                        // Toggle Camera On/Off
                        IconButton(
                            onClick = onToggleVideo,
                            modifier = Modifier
                                .size(50.dp)
                                .background(
                                    if (!session.isVideoEnabled) Color.White else Color(0xFF1E293B),
                                    CircleShape
                                ),
                            colors = IconButtonDefaults.iconButtonColors(
                                contentColor = if (!session.isVideoEnabled) Color.Black else Color.White
                            )
                        ) {
                            Icon(
                                imageVector = if (session.isVideoEnabled) Icons.Default.Videocam else Icons.Default.VideocamOff,
                                contentDescription = "Toggle Video"
                            )
                        }

                        // Speaker Toggle
                        IconButton(
                            onClick = onToggleSpeaker,
                            modifier = Modifier
                                .size(50.dp)
                                .background(
                                    if (session.isSpeakerOn) Color.White else Color(0xFF1E293B),
                                    CircleShape
                                ),
                            colors = IconButtonDefaults.iconButtonColors(
                                contentColor = if (session.isSpeakerOn) Color.Black else Color.White
                            )
                        ) {
                            Icon(
                                imageVector = if (session.isSpeakerOn) Icons.Default.VolumeUp else Icons.Default.VolumeOff,
                                contentDescription = "Speaker"
                            )
                        }

                        // End Call
                        FloatingActionButton(
                            onClick = onEndCall,
                            shape = CircleShape,
                            containerColor = Color(0xFFEF4444),
                            contentColor = Color.White,
                            modifier = Modifier.size(56.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.CallEnd,
                                contentDescription = "End Call",
                                modifier = Modifier.size(28.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun WebRtcVideoSurface(
    videoTrack: VideoTrack?,
    eglBaseContext: EglBase.Context?,
    isMirror: Boolean = false,
    modifier: Modifier = Modifier
) {
    AndroidView(
        factory = { ctx ->
            SurfaceViewRenderer(ctx).apply {
                if (eglBaseContext != null) {
                    init(eglBaseContext, null)
                }
                setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
                setMirror(isMirror)
                setEnableHardwareScaler(true)
                videoTrack?.addSink(this)
            }
        },
        update = { renderer ->
            renderer.setMirror(isMirror)
            videoTrack?.addSink(renderer)
        },
        onRelease = { renderer ->
            try {
                videoTrack?.removeSink(renderer)
                renderer.release()
            } catch (ignored: Exception) {}
        },
        modifier = modifier
    )
}
