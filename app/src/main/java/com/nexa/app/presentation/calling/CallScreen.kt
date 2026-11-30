package com.nexa.app.presentation.calling

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.nexa.app.core.calling.CallManager
import com.nexa.app.core.calling.CallState

@Composable
fun CallScreen(
    callManager: CallManager,
    isPipMode: Boolean = false,
    onEnterPip: () -> Unit = {},
    onClose: () -> Unit
) {
    val session by callManager.currentCall.collectAsState()
    val localVideo by callManager.localVideoTrack.collectAsState()
    val remoteVideo by callManager.remoteVideoTrack.collectAsState()

    val current = session
    if (current == null) {
        onClose()
        return
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0F172A))
    ) {
        when {
            current.callState == CallState.INCOMING_RINGING -> {
                IncomingCallScreen(
                    session = current,
                    onAccept = { callManager.acceptCall() },
                    onDecline = { callManager.endCall("declined") }
                )
            }
            current.isVideoCall -> {
                VideoCallScreen(
                    session = current,
                    localTrack = localVideo,
                    remoteTrack = remoteVideo,
                    eglBaseContext = callManager.webRtcClient.eglBase.eglBaseContext,
                    isPipMode = isPipMode,
                    onEnterPip = onEnterPip,
                    onToggleMute = { callManager.toggleMute() },
                    onToggleSpeaker = { callManager.toggleSpeaker() },
                    onToggleVideo = { callManager.toggleVideo() },
                    onSwitchCamera = { callManager.switchCamera() },
                    onEndCall = { callManager.endCall("user_ended") }
                )
            }
            else -> {
                AudioCallScreen(
                    session = current,
                    onToggleMute = { callManager.toggleMute() },
                    onToggleSpeaker = { callManager.toggleSpeaker() },
                    onToggleVideo = { callManager.toggleVideo() },
                    onEndCall = { callManager.endCall("user_ended") }
                )
            }
        }
    }
}
