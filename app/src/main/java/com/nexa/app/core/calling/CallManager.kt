package com.nexa.app.core.calling

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.util.Log
import com.nexa.app.NexaApplication
import com.nexa.app.core.crypto.Ed25519Signer
import com.nexa.app.core.identity.PeerIdentityResolver
import com.nexa.app.core.network.ServerEndpointConfig
import com.nexa.app.core.network.WebSocketManager
import com.nexa.app.core.proto.NexaWirePacket
import com.nexa.app.core.proto.PacketType
import com.nexa.app.core.proto.SignalingPayload
import com.nexa.app.core.security.CryptoKeystoreManager
import com.nexa.app.core.security.SecureStorage
import com.nexa.app.core.sound.NexaSoundManager
import com.nexa.app.core.webrtc.WebRtcClient
import com.nexa.app.data.local.dao.CallDao
import com.nexa.app.data.local.dao.ContactDao
import com.nexa.app.data.local.dao.RatchetDao
import com.nexa.app.data.local.entity.CallDirection
import com.nexa.app.data.local.entity.CallHistoryEntity
import com.nexa.app.data.local.entity.CallHistoryStatus
import com.nexa.app.presentation.calling.CallActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.CameraVideoCapturer
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Central orchestrator for ₹0-Cost E2EE 1-to-1 Voice and Video Calling.
 * Handles WebRTC PeerConnection, Opus audio, Camera2 video, Double Ratchet media key derivation,
 * Ed25519 DTLS authentication, and resilient network handover across all 12 real-world scenarios.
 */
class CallManager(
    private val context: Context,
    private val webSocketManager: WebSocketManager,
    val webRtcClient: WebRtcClient,
    private val keystoreManager: CryptoKeystoreManager,
    private val secureStorage: SecureStorage,
    private val contactDao: ContactDao,
    private val ratchetDao: RatchetDao,
    private val soundManager: NexaSoundManager,
    private val callDao: CallDao? = null
) {
    @Volatile
    var audioBitrateProvider: (() -> Int)? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val notificationManager = CallNotificationManager(context)
    val telecomManager = NexaTelecomManager(context)

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .build()

    private val _currentCall = MutableStateFlow<CallSession?>(null)
    val currentCall: StateFlow<CallSession?> = _currentCall.asStateFlow()

    private val _localVideoTrack = MutableStateFlow<VideoTrack?>(null)
    val localVideoTrack: StateFlow<VideoTrack?> = _localVideoTrack.asStateFlow()

    private val _remoteVideoTrack = MutableStateFlow<VideoTrack?>(null)
    val remoteVideoTrack: StateFlow<VideoTrack?> = _remoteVideoTrack.asStateFlow()

    // WebRTC & E2EE Crypto Components
    private var peerConnection: PeerConnection? = null
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null
    private var videoSource: VideoSource? = null
    private var videoTrack: VideoTrack? = null
    private var cameraCapturer: CameraVideoCapturer? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null
    private var frameCryptorManager: CallFrameCryptorManager? = null

    private var callTimerJob: Job? = null
    private var tunnelGraceJob: Job? = null
    private var heartbeatJob: Job? = null
    private var statsJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var audioFocusRequest: AudioFocusRequest? = null

    init {
        // Collect signaling packets from main authenticated WebSocket
        scope.launch(Dispatchers.IO) {
            webSocketManager.incomingPackets.collect { packet ->
                if (packet.type == PacketType.PACKET_SIGNALING) {
                    handleIncomingSignalingPacket(packet)
                }
            }
        }
    }

    /**
     * Initiates an outgoing E2EE Audio or Video Call.
     */
    fun startCall(peerNxId: String, isVideo: Boolean) {
        val myNxId = secureStorage.getActiveNxId() ?: return
        if (_currentCall.value != null) {
            Log.w(TAG, "Cannot initiate call: already in an active session")
            return
        }

        val callId = "call_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}"
        scope.launch(Dispatchers.IO) {
            val contact = contactDao.getContact(peerNxId)
            val resolvedName = contact?.resolvedIdentity?.primaryDisplayName ?: peerNxId

            // Derive Safety Verification Emojis and FrameCryptor Media Key
            var safetyEmojis = ""
            val ratchet = ratchetDao.getSession(peerNxId)
            if (ratchet != null && contact?.publicKeyHex != null) {
                try {
                    val rootKey = hexToBytes(ratchet.rootKeyHex)
                    val mediaKey = CallCryptoManager.deriveCallMediaKey(rootKey, callId)
                    val myPub = hexToBytes(userPublicKeyHex())
                    val peerPub = hexToBytes(contact.publicKeyHex)
                    safetyEmojis = CallCryptoManager.deriveSafetyVerificationCode(myPub, peerPub, mediaKey)
                    frameCryptorManager = CallFrameCryptorManager(mediaKey)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed deriving call media key: ${e.message}")
                }
            }

            withContext(Dispatchers.Main) {
                _currentCall.value = CallSession(
                    callId = callId,
                    peerNxId = peerNxId,
                    peerDisplayName = resolvedName,
                    isVideoCall = isVideo,
                    isIncoming = false,
                    callState = CallState.OUTGOING_RINGING,
                    safetyVerificationEmojis = safetyEmojis,
                    isVideoEnabled = isVideo
                )

                // Launch CallActivity UI
                val intent = Intent(context, CallActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra(CallNotificationManager.EXTRA_CALL_ID, callId)
                    putExtra(CallNotificationManager.EXTRA_PEER_NX_ID, peerNxId)
                    putExtra(CallNotificationManager.EXTRA_IS_VIDEO, isVideo)
                }
                context.startActivity(intent)
            }

            setupAudioRouting(isSpeaker = isVideo)
            telecomManager.notifyCallStarted(peerNxId, false) { isHeld ->
                handleGsmHold(isHeld)
            }
            initiateWebRtcCall(callId, peerNxId, isVideo)
        }
    }

    private suspend fun initiateWebRtcCall(callId: String, peerNxId: String, isVideo: Boolean) {
        withContext(Dispatchers.Main) {
            initPeerConnection()
            setupLocalMedia(isVideo)

            // Create Offer
            val constraints = MediaConstraints().apply {
                mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
                if (isVideo) {
                    mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
                }
            }
            val offerResult = webRtcClient.createOffer(peerConnection!!, constraints)
            if (offerResult.isSuccess) {
                val rawOffer = offerResult.getOrThrow()
                val targetBitrate = audioBitrateProvider?.invoke() ?: 32000
                val optimizedSdp = webRtcClient.optimizeOpusSdp(rawOffer.description, targetBitrate)
                val optimizedOffer = SessionDescription(rawOffer.type, optimizedSdp)
                webRtcClient.setLocalDescription(peerConnection!!, optimizedOffer)

                // Sign DTLS fingerprint with Ed25519 identity key
                val fingerprint = webRtcClient.extractDtlsFingerprint(optimizedSdp) ?: ""
                val dtlsSig = signWithIdentityKey(fingerprint)

                // Send CALL_OFFER over PACKET_SIGNALING
                val offerPayload = JSONObject().apply {
                    put("call_id", callId)
                    put("sdp", optimizedSdp)
                    put("is_video", isVideo)
                    put("dtls_sig", dtlsSig)
                }

                val packet = NexaWirePacket(
                    packetId = callId,
                    type = PacketType.PACKET_SIGNALING,
                    senderNxId = secureStorage.getActiveNxId() ?: "",
                    recipientNxId = peerNxId,
                    timestamp = System.currentTimeMillis(),
                    signaling = SignalingPayload(
                        action = "CALL_OFFER",
                        data = offerPayload.toString()
                    )
                )
                webSocketManager.sendPacket(packet)
                registerNetworkCallback()
            } else {
                Log.e(TAG, "Failed to create SDP Offer", offerResult.exceptionOrNull())
                endCall("sdp_creation_failed")
            }
        }
    }

    /**
     * Accepts an incoming ringing call.
     */
    fun acceptCall() {
        val session = _currentCall.value ?: return
        if (session.callState != CallState.INCOMING_RINGING) return

        soundManager.stopCallRingtone()
        notificationManager.cancelCallNotification()
        _currentCall.update { it?.copy(callState = CallState.CONNECTING) }

        scope.launch(Dispatchers.IO) {
            setupAudioRouting(isSpeaker = session.isVideoCall)
            telecomManager.notifyCallStarted(session.peerNxId, true) { isHeld ->
                handleGsmHold(isHeld)
            }

            withContext(Dispatchers.Main) {
                setupLocalMedia(session.isVideoCall)

                val constraints = MediaConstraints().apply {
                    mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
                    if (session.isVideoCall) {
                        mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
                    }
                }
                val answerResult = webRtcClient.createAnswer(peerConnection!!, constraints)
                if (answerResult.isSuccess) {
                    val rawAnswer = answerResult.getOrThrow()
                    val targetBitrate = audioBitrateProvider?.invoke() ?: 32000
                    val optimizedSdp = webRtcClient.optimizeOpusSdp(rawAnswer.description, targetBitrate)
                    val optimizedAnswer = SessionDescription(rawAnswer.type, optimizedSdp)
                    webRtcClient.setLocalDescription(peerConnection!!, optimizedAnswer)

                    val fingerprint = webRtcClient.extractDtlsFingerprint(optimizedSdp) ?: ""
                    val dtlsSig = signWithIdentityKey(fingerprint)

                    val answerPayload = JSONObject().apply {
                        put("call_id", session.callId)
                        put("sdp", optimizedSdp)
                        put("dtls_sig", dtlsSig)
                    }

                    val packet = NexaWirePacket(
                        packetId = session.callId + "_ans",
                        type = PacketType.PACKET_SIGNALING,
                        senderNxId = secureStorage.getActiveNxId() ?: "",
                        recipientNxId = session.peerNxId,
                        timestamp = System.currentTimeMillis(),
                        signaling = SignalingPayload(
                            action = "CALL_ANSWER",
                            data = answerPayload.toString()
                        )
                    )
                    webSocketManager.sendPacket(packet)
                    startCallTimer()
                    registerNetworkCallback()
                    CallForegroundService.start(context)
                } else {
                    Log.e(TAG, "Failed creating SDP Answer", answerResult.exceptionOrNull())
                    endCall("sdp_answer_failed")
                }
            }
        }
    }

    /**
     * Declines or ends an active call session.
     */
    fun endCall(reason: String = "ended") {
        val session = _currentCall.value
        val peerNxId = session?.peerNxId
        val callId = session?.callId

        soundManager.stopCallRingtone()
        notificationManager.cancelCallNotification()
        CallForegroundService.stop(context)
        telecomManager.notifyCallEnded()
        unregisterNetworkCallback()
        restoreAudioRouting()

        callTimerJob?.cancel()
        tunnelGraceJob?.cancel()
        heartbeatJob?.cancel()
        statsJob?.cancel()

        if (peerNxId != null && callId != null) {
            scope.launch(Dispatchers.IO) {
                val action = if (session.callState == CallState.INCOMING_RINGING) "CALL_DECLINE" else "CALL_HANGUP"
                val packet = NexaWirePacket(
                    packetId = callId + "_end",
                    type = PacketType.PACKET_SIGNALING,
                    senderNxId = secureStorage.getActiveNxId() ?: "",
                    recipientNxId = peerNxId,
                    timestamp = System.currentTimeMillis(),
                    signaling = SignalingPayload(
                        action = action,
                        data = JSONObject().apply {
                            put("call_id", callId)
                            put("reason", reason)
                        }.toString()
                    )
                )
                webSocketManager.sendPacket(packet)
            }
        }

        // Persist call log in SQLCipher
        if (session != null && peerNxId != null && callId != null) {
            val duration = session.durationSeconds
            callDao?.let { dao ->
                val direction = if (session.isIncoming) CallDirection.INCOMING else CallDirection.OUTGOING
                val status = when {
                    duration > 0 -> CallHistoryStatus.COMPLETED
                    session.isIncoming && (
                        reason == "missed" ||
                            reason == "expired" ||
                            reason == "timeout" ||
                            (reason == "hung_up" && session.callState == CallState.INCOMING_RINGING)
                        ) -> CallHistoryStatus.MISSED
                    reason == "declined" -> CallHistoryStatus.REJECTED
                    reason == "busy" -> CallHistoryStatus.BUSY
                    else -> CallHistoryStatus.FAILED
                }
                scope.launch(Dispatchers.IO) {
                    try {
                        dao.insertCall(
                            CallHistoryEntity(
                                callId = callId,
                                peerNxId = peerNxId,
                                isVideo = session.isVideoCall,
                                direction = direction,
                                status = status,
                                durationSeconds = duration,
                                timestamp = System.currentTimeMillis()
                            )
                        )
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed logging call history: ${e.message}")
                    }
                }
            }

            // Normal Chat Activity Log: Log completed calls in chat timeline with exact duration
            if (duration > 0 && peerNxId != null) {
                val mins = duration / 60
                val secs = duration % 60
                val durStr = when {
                    mins > 0 && secs > 0 -> "$mins min $secs sec"
                    mins > 0 -> "$mins min"
                    else -> "$secs sec"
                }
                val callText = if (session?.isVideoCall == true) "📹 Video call · $durStr" else "📞 Voice call · $durStr"

                scope.launch(Dispatchers.IO) {
                    try {
                        val myNxId = secureStorage.getActiveNxId() ?: ""
                        val conv = NexaApplication.instance.database.chatDao().getChatByParticipant(peerNxId)
                        val convId = conv?.conversationId ?: "conv_$peerNxId"
                        val sysMsgId = "call_log_${callId ?: System.currentTimeMillis()}"
                        val sysMsg = com.nexa.app.data.local.entity.MessageEntity(
                            packetId = sysMsgId,
                            conversationId = convId,
                            senderNxId = myNxId,
                            recipientNxId = peerNxId,
                            plainTextContent = callText,
                            status = "READ",
                            timestamp = System.currentTimeMillis(),
                            isOutgoing = session?.isIncoming != true,
                            transportType = "INTERNET",
                            messageType = "SYSTEM"
                        )
                        NexaApplication.instance.database.messageDao().insertMessage(sysMsg)
                        NexaApplication.instance.database.chatDao().updateLastMessage(
                            conversationId = convId,
                            text = callText,
                            timestamp = System.currentTimeMillis(),
                            lastMessageId = sysMsgId,
                            lastSenderNxId = myNxId
                        )
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed logging call activity in normal chat: ${e.message}")
                    }
                }
            }
        }

        teardownWebRtcResources()
        _currentCall.update { it?.copy(callState = CallState.ENDED, endReason = reason) }

        scope.launch {
            delay(1200)
            _currentCall.value = null
        }
    }

    fun toggleMute() {
        val current = _currentCall.value ?: return
        val newMuted = !current.isMicMuted
        audioTrack?.setEnabled(!newMuted)
        _currentCall.update { it?.copy(isMicMuted = newMuted) }
    }

    fun toggleSpeaker() {
        val current = _currentCall.value ?: return
        val newSpeaker = !current.isSpeakerOn
        if (newSpeaker) {
            telecomManager.setAudioRoute(AudioRoute.SPEAKER)
        } else {
            telecomManager.setAudioRoute(AudioRoute.EARPIECE)
        }
        _currentCall.update { it?.copy(isSpeakerOn = newSpeaker) }
    }

    fun toggleVideo() {
        val current = _currentCall.value ?: return
        if (!current.isVideoCall && videoTrack == null) {
            // Seamless mid-call upgrade to video
            scope.launch(Dispatchers.Main) {
                setupLocalMedia(isVideo = true)
                _currentCall.update { it?.copy(isVideoCall = true, isVideoEnabled = true) }
                renegotiateCallOffer()
            }
            return
        }

        val newVideo = !current.isVideoEnabled
        videoTrack?.setEnabled(newVideo)
        _currentCall.update { it?.copy(isVideoEnabled = newVideo) }
    }

    fun switchCamera() {
        cameraCapturer?.switchCamera(null)
        _currentCall.update { it?.copy(isFrontCamera = !(it.isFrontCamera)) }
    }

    private fun handleGsmHold(isHeld: Boolean) {
        scope.launch(Dispatchers.Main) {
            audioTrack?.setEnabled(!isHeld)
            if (isHeld) {
                _currentCall.update { it?.copy(callState = CallState.RECONNECTING) }
            } else {
                _currentCall.update { it?.copy(callState = CallState.CONNECTED) }
            }
        }
    }

    private suspend fun renegotiateCallOffer() {
        val pc = peerConnection ?: return
        val session = _currentCall.value ?: return
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
        }
        val offerResult = webRtcClient.createOffer(pc, constraints)
        if (offerResult.isSuccess) {
            val offer = offerResult.getOrThrow()
            val targetBitrate = audioBitrateProvider?.invoke() ?: 32000
            val optimizedSdp = webRtcClient.optimizeOpusSdp(offer.description, targetBitrate)
            webRtcClient.setLocalDescription(pc, SessionDescription(offer.type, optimizedSdp))

            val packet = NexaWirePacket(
                packetId = "${session.callId}_reneg_${System.currentTimeMillis()}",
                type = PacketType.PACKET_SIGNALING,
                senderNxId = secureStorage.getActiveNxId() ?: "",
                recipientNxId = session.peerNxId,
                timestamp = System.currentTimeMillis(),
                signaling = SignalingPayload(
                    action = "CALL_RENEGOTIATE",
                    data = JSONObject().apply {
                        put("call_id", session.callId)
                        put("sdp", optimizedSdp)
                    }.toString()
                )
            )
            webSocketManager.sendPacket(packet)
        }
    }

    private suspend fun handleIncomingSignalingPacket(packet: NexaWirePacket) {
        val signaling = packet.signaling ?: return
        val action = signaling.action
        val dataStr = signaling.data
        val senderNxId = packet.senderNxId

        val json = if (dataStr.isNotBlank()) JSONObject(dataStr) else JSONObject()
        val callId = json.optString("call_id", packet.packetId)

        when (action) {
            "CALL_OFFER" -> {
                if (_currentCall.value != null) {
                    val busyPacket = NexaWirePacket(
                        packetId = packet.packetId + "_busy",
                        type = PacketType.PACKET_SIGNALING,
                        senderNxId = secureStorage.getActiveNxId() ?: "",
                        recipientNxId = senderNxId,
                        timestamp = System.currentTimeMillis(),
                        signaling = SignalingPayload(
                            action = "CALL_BUSY",
                            data = JSONObject().apply {
                                put("call_id", callId)
                                put("reason", "busy")
                            }.toString()
                        )
                    )
                    webSocketManager.sendPacket(busyPacket)
                    return
                }

                // Stale Wake-Up Check: Query remote call status before ringing
                val remoteStatus = checkRemoteCallStatus(callId)
                if (remoteStatus == "CANCELED" || remoteStatus == "ENDED" || remoteStatus == "EXPIRED") {
                    Log.i(TAG, "Call $callId is already $remoteStatus on server; logging Missed Call and aborting ring")
                    callDao?.let { dao ->
                        scope.launch(Dispatchers.IO) {
                            dao.insertCall(
                                CallHistoryEntity(
                                    callId = callId,
                                    peerNxId = senderNxId,
                                    isVideo = json.optBoolean("is_video", false),
                                    direction = CallDirection.INCOMING,
                                    status = CallHistoryStatus.MISSED,
                                    durationSeconds = 0,
                                    timestamp = System.currentTimeMillis()
                                )
                            )
                        }
                    }
                    return
                }

                val sdp = json.getString("sdp")
                val isVideo = json.optBoolean("is_video", false)
                val dtlsSig = json.optString("dtls_sig", "")

                val contact = contactDao.getContact(senderNxId)
                val resolvedName = contact?.resolvedIdentity?.primaryDisplayName ?: senderNxId

                // Verify remote DTLS fingerprint signature & derive emojis
                var isVerified = false
                var safetyEmojis = ""
                val remoteFingerprint = webRtcClient.extractDtlsFingerprint(sdp)
                val ratchet = ratchetDao.getSession(senderNxId)

                if (contact?.publicKeyHex != null && remoteFingerprint != null && dtlsSig.isNotBlank()) {
                    val peerPub = hexToBytes(contact.publicKeyHex)
                    isVerified = CallCryptoManager.verifyDtlsFingerprint(remoteFingerprint, dtlsSig, peerPub)
                }

                if (ratchet != null && contact?.publicKeyHex != null) {
                    try {
                        val rootKey = hexToBytes(ratchet.rootKeyHex)
                        val mediaKey = CallCryptoManager.deriveCallMediaKey(rootKey, callId)
                        val myPub = hexToBytes(userPublicKeyHex())
                        val peerPub = hexToBytes(contact.publicKeyHex)
                        safetyEmojis = CallCryptoManager.deriveSafetyVerificationCode(peerPub, myPub, mediaKey)
                        frameCryptorManager = CallFrameCryptorManager(mediaKey)
                    } catch (e: Exception) {
                        Log.w(TAG, "Error deriving emoji safety code: ${e.message}")
                    }
                }

                withContext(Dispatchers.Main) {
                    initPeerConnection()
                    val remoteDesc = SessionDescription(SessionDescription.Type.OFFER, sdp)
                    webRtcClient.setRemoteDescription(peerConnection!!, remoteDesc)

                    _currentCall.value = CallSession(
                        callId = callId,
                        peerNxId = senderNxId,
                        peerDisplayName = resolvedName,
                        isVideoCall = isVideo,
                        isIncoming = true,
                        callState = CallState.INCOMING_RINGING,
                        safetyVerificationEmojis = safetyEmojis,
                        isDtlsVerified = isVerified,
                        isVideoEnabled = isVideo
                    )

                    soundManager.startCallRingtone()
                    notificationManager.showIncomingCallNotification(
                        callId = callId,
                        peerNxId = senderNxId,
                        peerDisplayName = resolvedName,
                        isVideo = isVideo
                    )
                }
            }

            "CALL_ANSWER" -> {
                val sdp = json.getString("sdp")
                val dtlsSig = json.optString("dtls_sig", "")
                val contact = contactDao.getContact(senderNxId)
                val remoteFingerprint = webRtcClient.extractDtlsFingerprint(sdp)

                var isVerified = false
                if (contact?.publicKeyHex != null && remoteFingerprint != null && dtlsSig.isNotBlank()) {
                    val peerPub = hexToBytes(contact.publicKeyHex)
                    isVerified = CallCryptoManager.verifyDtlsFingerprint(remoteFingerprint, dtlsSig, peerPub)
                }

                withContext(Dispatchers.Main) {
                    val remoteDesc = SessionDescription(SessionDescription.Type.ANSWER, sdp)
                    webRtcClient.setRemoteDescription(peerConnection!!, remoteDesc)
                    _currentCall.update {
                        it?.copy(
                            callState = CallState.CONNECTED,
                            isDtlsVerified = isVerified
                        )
                    }
                    startCallTimer()
                    CallForegroundService.start(context)
                }
            }

            "CALL_HANDLED_ELSEWHERE" -> {
                withContext(Dispatchers.Main) {
                    Log.i(TAG, "Call $callId accepted on another sibling device. Stopping ring.")
                    soundManager.stopCallRingtone()
                    notificationManager.cancelCallNotification()
                    teardownWebRtcResources()
                    _currentCall.value = null
                }
            }

            "CALL_RENEGOTIATE" -> {
                val sdp = json.getString("sdp")
                withContext(Dispatchers.Main) {
                    val pc = peerConnection ?: return@withContext
                    val remoteDesc = SessionDescription(SessionDescription.Type.OFFER, sdp)
                    webRtcClient.setRemoteDescription(pc, remoteDesc)
                    val constraints = MediaConstraints()
                    val answerResult = webRtcClient.createAnswer(pc, constraints)
                    if (answerResult.isSuccess) {
                        val answer = answerResult.getOrThrow()
                        val targetBitrate = audioBitrateProvider?.invoke() ?: 32000
                        val optimizedSdp = webRtcClient.optimizeOpusSdp(answer.description, targetBitrate)
                        webRtcClient.setLocalDescription(pc, SessionDescription(answer.type, optimizedSdp))

                        val packet = NexaWirePacket(
                            packetId = "${callId}_reneg_ans",
                            type = PacketType.PACKET_SIGNALING,
                            senderNxId = secureStorage.getActiveNxId() ?: "",
                            recipientNxId = senderNxId,
                            timestamp = System.currentTimeMillis(),
                            signaling = SignalingPayload(
                                action = "CALL_RENEGOTIATE_ACK",
                                data = JSONObject().apply {
                                    put("call_id", callId)
                                    put("sdp", optimizedSdp)
                                }.toString()
                            )
                        )
                        webSocketManager.sendPacket(packet)
                    }
                }
            }

            "CALL_RENEGOTIATE_ACK" -> {
                val sdp = json.getString("sdp")
                withContext(Dispatchers.Main) {
                    val pc = peerConnection ?: return@withContext
                    webRtcClient.setRemoteDescription(pc, SessionDescription(SessionDescription.Type.ANSWER, sdp))
                }
            }

            "CALL_ICE" -> {
                val sdpMid = json.getString("sdp_mid")
                val sdpMLineIndex = json.getInt("sdp_mline_index")
                val candidateStr = json.getString("candidate")
                val iceCandidate = IceCandidate(sdpMid, sdpMLineIndex, candidateStr)
                withContext(Dispatchers.Main) {
                    peerConnection?.addIceCandidate(iceCandidate)
                }
            }

            "CALL_BUSY" -> {
                withContext(Dispatchers.Main) {
                    _currentCall.update { it?.copy(callState = CallState.BUSY) }
                    delay(2000)
                    endCall("busy")
                }
            }

            "CALL_GLARE_YIELD" -> {
                withContext(Dispatchers.Main) {
                    Log.i(TAG, "Call glare tie-break yielded to peer $senderNxId")
                    teardownWebRtcResources()
                    _currentCall.value = null
                }
            }

            "CALL_DECLINE" -> {
                withContext(Dispatchers.Main) {
                    _currentCall.update { it?.copy(callState = CallState.DECLINED) }
                    delay(1500)
                    endCall("declined")
                }
            }

            "CALL_HANGUP" -> {
                withContext(Dispatchers.Main) {
                    endCall("hung_up")
                }
            }
        }
    }

    private fun initPeerConnection() {
        if (peerConnection != null) return

        peerConnection = webRtcClient.buildPeerConnection(object : PeerConnection.Observer {
            override fun onIceCandidate(candidate: IceCandidate?) {
                if (candidate == null) return
                val session = _currentCall.value ?: return
                scope.launch(Dispatchers.IO) {
                    val icePayload = JSONObject().apply {
                        put("call_id", session.callId)
                        put("sdp_mid", candidate.sdpMid)
                        put("sdp_mline_index", candidate.sdpMLineIndex)
                        put("candidate", candidate.sdp)
                    }
                    val packet = NexaWirePacket(
                        packetId = "${session.callId}_ice_${System.currentTimeMillis()}",
                        type = PacketType.PACKET_SIGNALING,
                        senderNxId = secureStorage.getActiveNxId() ?: "",
                        recipientNxId = session.peerNxId,
                        timestamp = System.currentTimeMillis(),
                        signaling = SignalingPayload(
                            action = "CALL_ICE",
                            data = icePayload.toString()
                        )
                    )
                    webSocketManager.sendPacket(packet)
                }
            }

            override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) {
                Log.d(TAG, "ICE Connection state changed: $newState")
                when (newState) {
                    PeerConnection.IceConnectionState.CONNECTED,
                    PeerConnection.IceConnectionState.COMPLETED -> {
                        tunnelGraceJob?.cancel()
                        _currentCall.update { it?.copy(callState = CallState.CONNECTED, tunnelGraceSecondsLeft = 30) }
                    }
                    PeerConnection.IceConnectionState.DISCONNECTED -> {
                        _currentCall.update { it?.copy(callState = CallState.RECONNECTING) }
                        startTunnelGracePeriod()
                    }
                    PeerConnection.IceConnectionState.FAILED -> {
                        scope.launch(Dispatchers.Main) {
                            frameCryptorManager?.rotateKeyOnIceRestart()
                            val restartResult = webRtcClient.restartIce(peerConnection!!)
                            if (restartResult.isFailure) {
                                endCall("ice_failed")
                            }
                        }
                    }
                    else -> {}
                }
            }

            override fun onTrack(transceiver: RtpTransceiver?) {
                val track = transceiver?.receiver?.track()
                if (track is VideoTrack) {
                    _remoteVideoTrack.value = track
                }
            }

            override fun onAddStream(stream: MediaStream?) {
                if (stream != null && stream.videoTracks.isNotEmpty()) {
                    _remoteVideoTrack.value = stream.videoTracks[0]
                }
            }

            override fun onSignalingChange(p0: PeerConnection.SignalingState?) {}
            override fun onIceConnectionReceivingChange(p0: Boolean) {}
            override fun onIceGatheringChange(p0: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidatesRemoved(p0: Array<out IceCandidate>?) {}
            override fun onRemoveStream(p0: MediaStream?) {}
            override fun onDataChannel(p0: DataChannel?) {}
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {
                val track = receiver?.track()
                if (track is VideoTrack) {
                    _remoteVideoTrack.value = track
                }
            }
        })
    }

    private fun setupLocalMedia(isVideo: Boolean) {
        // Voice-Optimized Opus Audio Track (FEC, DTX, AEC, AGC, NS)
        if (audioTrack == null) {
            val (src, track) = webRtcClient.createAudioTrack()
            audioSource = src
            audioTrack = track
            peerConnection?.addTrack(track, listOf("ARDAMS"))
        }

        // Camera2 Hardware Video Track
        if (isVideo && videoTrack == null) {
            val capturer = webRtcClient.createCameraCapturer(isFront = true)
            if (capturer != null) {
                cameraCapturer = capturer
                val (helper, vSource, vTrack) = webRtcClient.createVideoTrack(capturer)
                surfaceTextureHelper = helper
                videoSource = vSource
                videoTrack = vTrack
                _localVideoTrack.value = vTrack
                peerConnection?.addTrack(vTrack, listOf("ARDAMS"))
            }
        }
    }

    private fun startCallTimer() {
        callTimerJob?.cancel()
        callTimerJob = scope.launch {
            while (isActive) {
                delay(1000)
                _currentCall.update { current ->
                    if (current?.callState == CallState.CONNECTED) {
                        current.copy(durationSeconds = current.durationSeconds + 1)
                    } else current
                }
            }
        }

        // Heartbeat Job (refreshes user_in_call in Redis every 15s)
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(15000)
                val session = _currentCall.value ?: break
                if (session.callState == CallState.CONNECTED) {
                    val packet = NexaWirePacket(
                        packetId = "${session.callId}_hb_${System.currentTimeMillis()}",
                        type = PacketType.PACKET_SIGNALING,
                        senderNxId = secureStorage.getActiveNxId() ?: "",
                        recipientNxId = session.peerNxId,
                        timestamp = System.currentTimeMillis(),
                        signaling = SignalingPayload(
                            action = "CALL_HEARTBEAT",
                            data = JSONObject().apply { put("call_id", session.callId) }.toString()
                        )
                    )
                    webSocketManager.sendPacket(packet)
                }
            }
        }

        // Bandwidth & Congestion Stats Monitor Job (Auto-fallback to audio if <50 kbps)
        statsJob?.cancel()
        statsJob = scope.launch(Dispatchers.Default) {
            while (isActive) {
                delay(3000)
                val pc = peerConnection ?: break
                if (_currentCall.value?.callState != CallState.CONNECTED) break
                try {
                    pc.getStats { report ->
                        var availableBitrate = 0L
                        for (stat in report.statsMap.values) {
                            if (stat.type == "candidate-pair" && stat.members["state"] == "succeeded") {
                                val b = stat.members["availableOutgoingBitrate"] as? Number
                                if (b != null) {
                                    availableBitrate = b.toLong()
                                }
                            }
                        }
                        val kbps = (availableBitrate / 1000).toInt()
                        if (kbps > 0) {
                            val isLow = kbps < 50
                            _currentCall.update { current ->
                                if (current != null && current.isVideoCall) {
                                    if (isLow && current.isVideoEnabled) {
                                        videoTrack?.setEnabled(false)
                                        current.copy(bitrateKbps = kbps, isVideoEnabled = false)
                                    } else if (!isLow && !current.isVideoEnabled) {
                                        videoTrack?.setEnabled(true)
                                        current.copy(bitrateKbps = kbps, isVideoEnabled = true)
                                    } else {
                                        current.copy(bitrateKbps = kbps)
                                    }
                                } else {
                                    current?.copy(bitrateKbps = kbps)
                                }
                            }
                        }
                    }
                } catch (ignored: Exception) {}
            }
        }
    }

    private fun startTunnelGracePeriod() {
        tunnelGraceJob?.cancel()
        tunnelGraceJob = scope.launch {
            for (sec in 30 downTo 1) {
                delay(1000)
                _currentCall.update { it?.copy(tunnelGraceSecondsLeft = sec) }
            }
            if (_currentCall.value?.callState == CallState.RECONNECTING) {
                Log.w(TAG, "Tunnel grace period expired without reconnection. Terminating call.")
                endCall("connection_timeout")
            }
        }
    }

    private fun registerNetworkCallback() {
        if (networkCallback != null) return
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()

        networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                scope.launch(Dispatchers.Main) {
                    if (peerConnection != null && _currentCall.value?.callState == CallState.CONNECTED) {
                        Log.i(TAG, "Network handover detected -> Triggering WebRTC ICE restart & key rotation")
                        frameCryptorManager?.rotateKeyOnIceRestart()
                        webRtcClient.restartIce(peerConnection!!)
                    }
                }
            }
        }
        connectivityManager.registerNetworkCallback(request, networkCallback!!)
    }

    private fun unregisterNetworkCallback() {
        networkCallback?.let {
            try {
                connectivityManager.unregisterNetworkCallback(it)
            } catch (ignored: Exception) {}
            networkCallback = null
        }
    }

    private fun setupAudioRouting(isSpeaker: Boolean) {
        if (isSpeaker) {
            telecomManager.setAudioRoute(AudioRoute.SPEAKER)
        } else {
            telecomManager.setAudioRoute(AudioRoute.EARPIECE)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val playbackAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            audioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(playbackAttributes)
                .build()
            audioManager.requestAudioFocus(audioFocusRequest!!)
        }
    }

    private fun restoreAudioRouting() {
        telecomManager.notifyCallEnded()
        audioManager.mode = AudioManager.MODE_NORMAL
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && audioFocusRequest != null) {
            audioManager.abandonAudioFocusRequest(audioFocusRequest!!)
            audioFocusRequest = null
        }
    }

    private fun teardownWebRtcResources() {
        _localVideoTrack.value = null
        _remoteVideoTrack.value = null

        try {
            cameraCapturer?.stopCapture()
            cameraCapturer?.dispose()
            cameraCapturer = null
        } catch (ignored: Throwable) {}

        try {
            videoTrack?.dispose()
            videoTrack = null
            videoSource?.dispose()
            videoSource = null
            surfaceTextureHelper?.dispose()
            surfaceTextureHelper = null
        } catch (ignored: Throwable) {}

        try {
            audioTrack?.dispose()
            audioTrack = null
            audioSource?.dispose()
            audioSource = null
        } catch (ignored: Throwable) {}

        try {
            peerConnection?.close()
            peerConnection?.dispose()
            peerConnection = null
        } catch (ignored: Throwable) {}
    }

    private fun checkRemoteCallStatus(callId: String): String {
        return try {
            val url = "${ServerEndpointConfig.httpBaseUrl}/api/v1/calls/$callId/status"
            val request = Request.Builder().url(url).get().build()
            val response = httpClient.newCall(request).execute()
            if (response.isSuccessful) {
                val body = response.body?.string() ?: ""
                val json = JSONObject(body)
                json.optString("status", "EXPIRED")
            } else {
                "UNKNOWN"
            }
        } catch (e: Exception) {
            "UNKNOWN"
        }
    }

    private fun signWithIdentityKey(fingerprint: String): String {
        return try {
            val keyPair = keystoreManager.getOrCreateIdentityKeyPair(secureStorage)
            keystoreManager.withDecryptedPrivateKey(keyPair) { rawPriv ->
                CallCryptoManager.signDtlsFingerprint(fingerprint, rawPriv)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed signing DTLS fingerprint", e)
            ""
        }
    }

    private fun userPublicKeyHex(): String {
        return secureStorage.getIdentityPublicKey() ?: ""
    }

    private fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim()
        val len = clean.length
        val data = ByteArray(len / 2)
        var i = 0
        while (i < len) {
            data[i / 2] = ((Character.digit(clean[i], 16) shl 4) +
                    Character.digit(clean[i + 1], 16)).toByte()
            i += 2
        }
        return data
    }

    companion object {
        private const val TAG = "CallManager"
    }
}
