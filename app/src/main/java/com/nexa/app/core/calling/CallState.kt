package com.nexa.app.core.calling

/**
 * Lifecycle states of an E2EE Audio/Video Call.
 */
enum class CallState {
    IDLE,
    OUTGOING_RINGING,
    INCOMING_RINGING,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    ENDED,
    BUSY,
    DECLINED,
    FAILED
}

/**
 * Immutable state model representing the active 1-to-1 call session.
 */
data class CallSession(
    val callId: String,
    val peerNxId: String,
    val peerDisplayName: String,
    val isVideoCall: Boolean,
    val isIncoming: Boolean,
    val callState: CallState = CallState.IDLE,
    val durationSeconds: Int = 0,
    val isMicMuted: Boolean = false,
    val isSpeakerOn: Boolean = isVideoCall,
    val isVideoEnabled: Boolean = isVideoCall,
    val isFrontCamera: Boolean = true,
    val safetyVerificationEmojis: String = "",
    val isDtlsVerified: Boolean = false,
    val bitrateKbps: Int = 0,
    val tunnelGraceSecondsLeft: Int = 30,
    val isDirectP2P: Boolean = true,
    val endReason: String? = null
)
