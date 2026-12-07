package com.nexa.app.core.network

import android.util.Log
import com.nexa.app.core.crypto.Ed25519Signer
import com.nexa.app.core.proto.AuthResponsePayload
import com.nexa.app.core.proto.NexaWirePacket
import com.nexa.app.core.proto.PacketType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

open class WebSocketManager(
    private val serverBaseUrl: String = "${ServerEndpointConfig.wsBaseUrl}/ws",
    private var identitySigner: ((dataToSign: ByteArray) -> Pair<ByteArray, ByteArray>)? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val okHttpClient = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS) // Indefinite read for persistent socket
        .pingInterval(25, TimeUnit.SECONDS)     // HTTP-level ping keepalive
        .build()

    private var activeWebSocket: WebSocket? = null
    private var reconnectJob: Job? = null
    private var pingJob: Job? = null
    private var currentNxId: String? = null
    private var currentDeviceId: String? = null
    private val isManuallyClosed = AtomicBoolean(false)
    @Volatile
    private var connectStartedAtMs: Long = 0L
    @Volatile
    private var lastServerActivityAtMs: Long = 0L

    protected val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    data class RealtimeEvent(
        val type: String,
        val payloadJson: String,
        val timestamp: Long = System.currentTimeMillis()
    )

    protected val _incomingPackets = MutableSharedFlow<NexaWirePacket>(extraBufferCapacity = 64)
    val incomingPackets: SharedFlow<NexaWirePacket> = _incomingPackets.asSharedFlow()

    protected val _realtimeEvents = MutableSharedFlow<RealtimeEvent>(extraBufferCapacity = 64)
    val realtimeEvents: SharedFlow<RealtimeEvent> = _realtimeEvents.asSharedFlow()

    private var onAuthenticatedListener: (suspend () -> Unit)? = null
    private val additionalAuthListeners = mutableListOf<suspend () -> Unit>()
    private val onConnectedListeners = mutableListOf<suspend () -> Unit>()

    fun setIdentitySigner(signer: (dataToSign: ByteArray) -> Pair<ByteArray, ByteArray>) {
        this.identitySigner = signer
    }

    fun setOnAuthenticatedListener(listener: suspend () -> Unit) {
        this.onAuthenticatedListener = listener
    }

    fun addOnAuthenticatedListener(listener: suspend () -> Unit) {
        synchronized(additionalAuthListeners) {
            additionalAuthListeners.add(listener)
        }
    }

    fun addOnConnectedListener(listener: suspend () -> Unit) {
        synchronized(onConnectedListeners) {
            onConnectedListeners.add(listener)
        }
    }

    open fun reconnectIfDisconnected(forceIfStale: Boolean = false) {
        val id = currentNxId ?: return
        if (isManuallyClosed.get()) return
        val now = System.currentTimeMillis()
        val state = _connectionState.value
        if (state is ConnectionState.Connected) {
            if (!forceIfStale || (now - lastServerActivityAtMs) <= 15_000L) {
                return
            }
            val pingOk = sendPacket(
                NexaWirePacket(
                    packetId = "ping_${UUID.randomUUID()}",
                    type = PacketType.PACKET_PING,
                    senderNxId = id,
                    timestamp = now
                )
            )
            if (pingOk) return
        }
        if (state is ConnectionState.Connecting && !forceIfStale && (now - connectStartedAtMs) < 12_000L) {
            return
        }
        reconnectJob?.cancel()
        initiateSocketConnection(id, currentDeviceId)
    }

    /**
     * IP / interface handover (Wi-Fi <-> 5G, tower switch, VPN toggle): the old socket is pinned to a
     * dead local IP, so drop it immediately and re-authenticate as the same NX-ID (never by IP).
     */
    open fun handleNetworkHandover(reason: String = "network_handover") {
        val id = currentNxId ?: return
        if (isManuallyClosed.get()) return
        Log.i(TAG, "Network handover ($reason): dropping stale socket and re-authenticating NX-ID: $id")
        reconnectJob?.cancel()
        initiateSocketConnection(id, currentDeviceId)
    }

    open fun connect(nxId: String, deviceId: String? = null) {
        if (nxId.isBlank()) {
            Log.w(TAG, "Cannot connect WebSocket with blank nxId")
            return
        }
        currentNxId = nxId
        currentDeviceId = deviceId
        isManuallyClosed.set(false)
        if (_connectionState.value == ConnectionState.Connected ||
            _connectionState.value == ConnectionState.Connecting
        ) {
            return
        }

        reconnectJob?.cancel()
        initiateSocketConnection(nxId, deviceId)
    }

    private fun initiateSocketConnection(nxId: String, deviceId: String? = null) {
        try {
            activeWebSocket?.cancel()
        } catch (ignored: Exception) {}
        activeWebSocket = null

        _connectionState.value = ConnectionState.Connecting
        connectStartedAtMs = System.currentTimeMillis()
        try {
            val url = if (!deviceId.isNullOrEmpty()) {
                "$serverBaseUrl?nx_id=$nxId&device_id=$deviceId"
            } else {
                "$serverBaseUrl?nx_id=$nxId"
            }
            val request = Request.Builder().url(url).build()

            activeWebSocket = okHttpClient.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (webSocket !== activeWebSocket) return
                    lastServerActivityAtMs = System.currentTimeMillis()
                    Log.d(TAG, "WebSocket transport opened for NX-ID: $nxId, awaiting Ed25519 challenge...")
                    // Note: Remains in Connecting state until server sends PACKET_AUTH_SUCCESS
                    scope.launch {
                        val snapshot = synchronized(onConnectedListeners) { onConnectedListeners.toList() }
                        snapshot.forEach { listener ->
                            try {
                                listener.invoke()
                            } catch (e: Exception) {
                                Log.w(TAG, "Error in onConnectedListener: ${e.message}")
                            }
                        }
                    }
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (webSocket !== activeWebSocket) return
                    lastServerActivityAtMs = System.currentTimeMillis()
                    handleRealtimeJsonEvent(text)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    if (webSocket !== activeWebSocket) return
                    lastServerActivityAtMs = System.currentTimeMillis()
                    val raw = bytes.toByteArray()
                    val firstNonWs = raw.firstOrNull { !it.toInt().toChar().isWhitespace() }
                    if (firstNonWs == '{'.code.toByte()) {
                        handleRealtimeJsonEvent(String(raw, Charsets.UTF_8))
                        return
                    }
                    try {
                        val packet = NexaWirePacket.decode(raw)
                        when (packet.type) {
                            PacketType.PACKET_AUTH_CHALLENGE -> {
                                handleAuthChallenge(webSocket, nxId, packet)
                            }
                            PacketType.PACKET_AUTH_SUCCESS -> {
                                Log.i(TAG, "Ed25519 authentication ACK confirmed by server for $nxId")
                                lastServerActivityAtMs = System.currentTimeMillis()
                                _connectionState.value = ConnectionState.Connected
                                startHeartbeatPing()
                                scope.launch {
                                    try {
                                        onAuthenticatedListener?.invoke()
                                    } catch (e: Exception) {
                                        Log.w(TAG, "Error in onAuthenticatedListener: ${e.message}")
                                    }
                                    val extra = synchronized(additionalAuthListeners) { additionalAuthListeners.toList() }
                                    extra.forEach { listener ->
                                        try {
                                            listener.invoke()
                                        } catch (e: Exception) {
                                            Log.w(TAG, "Error in additionalAuthListener: ${e.message}")
                                        }
                                    }
                                }
                            }
                            PacketType.PACKET_AUTH_FAILURE -> {
                                Log.e(TAG, "Server rejected Ed25519 authentication signature for $nxId")
                                _connectionState.value = ConnectionState.Error(
                                    SecurityException("Server rejected Ed25519 authentication")
                                )
                                webSocket.close(4001, "Authentication failed")
                            }
                            else -> {
                                scope.launch {
                                    _incomingPackets.emit(packet)
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Error decoding incoming wire packet", e)
                    }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                    if (webSocket !== activeWebSocket) return
                    handleDisconnect(null)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (webSocket !== activeWebSocket) return
                    Log.w(TAG, "WebSocket connection failed: ${t.message}")
                    handleDisconnect(t)
                }
            })
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to initiate WebSocket connection to $serverBaseUrl", e)
            handleDisconnect(e)
        }
    }

    private fun handleRealtimeJsonEvent(rawJson: String) {
        try {
            val obj = org.json.JSONObject(rawJson)
            val type = obj.optString("type")
            if (type.isBlank()) return
            val payload = obj.optJSONObject("payload")?.toString()
                ?: obj.optString("payload")
            val ts = obj.optLong("timestamp", System.currentTimeMillis())
            Log.d(TAG, "Received real-time server event: $type")
            scope.launch {
                _realtimeEvents.emit(RealtimeEvent(type = type, payloadJson = payload, timestamp = ts))
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed parsing JSON WebSocket event: ${e.message}")
        }
    }

    private fun handleAuthChallenge(webSocket: WebSocket, nxId: String, packet: NexaWirePacket) {
        try {
            val challenge = packet.authChallenge ?: return
            val now = System.currentTimeMillis()
            if (challenge.expiresAt in 1..now) {
                Log.w(TAG, "Received expired auth challenge from server (now=$now, exp=${challenge.expiresAt})")
                return
            }

            val nonce = challenge.challengeNonce
            val challengeTs = challenge.timestamp
            // Canonical dataToSign: challengeNonce + ":" + nxId + ":" + challengeTimestamp
            val dataToSign = nonce + ":$nxId:$challengeTs".toByteArray(Charsets.UTF_8)

            val (signature, publicKey) = try {
                identitySigner?.invoke(dataToSign) ?: run {
                    // Ephemeral Ed25519 signing fallback if no persistent provider configured
                    val privKey = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
                    val pubKey = Ed25519Signer.derivePublicKey(privKey)
                    val sig = Ed25519Signer.sign(dataToSign, privKey)
                    Pair(sig, pubKey)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Identity challenge signer threw exception, falling back to ephemeral key", e)
                val privKey = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
                val pubKey = Ed25519Signer.derivePublicKey(privKey)
                val sig = Ed25519Signer.sign(dataToSign, privKey)
                Pair(sig, pubKey)
            }

            val responsePacket = NexaWirePacket(
                packetId = "auth_resp_${UUID.randomUUID()}",
                type = PacketType.PACKET_AUTH_RESPONSE,
                senderNxId = nxId,
                recipientNxId = "SERVER",
                timestamp = now,
                authResponse = AuthResponsePayload(
                    signature = signature,
                    publicKey = publicKey,
                    timestamp = now
                )
            )

            val encoded = responsePacket.encode()
            webSocket.send(encoded.toByteString())
            Log.d(TAG, "Dispatched Ed25519 auth response packet to server for NX-ID: $nxId")
        } catch (e: Exception) {
            Log.e(TAG, "Error handling auth challenge", e)
        }
    }

    @Volatile
    var isAppForeground: Boolean = true

    /** Optional hook called every 25s while foregrounded to refresh backend 45s presence TTL. */
    var presenceHeartbeatFactory: (() -> NexaWirePacket?)? = null

    private fun startHeartbeatPing() {
        pingJob?.cancel()
        pingJob = scope.launch {
            try {
                while (isActive && _connectionState.value == ConnectionState.Connected) {
                    delay(25_000) // 25-second presence + keepalive heartbeat (server TTL = 45s)
                    val pingPacket = NexaWirePacket(
                        packetId = UUID.randomUUID().toString(),
                        type = PacketType.PACKET_PING,
                        senderNxId = currentNxId ?: "",
                        timestamp = System.currentTimeMillis()
                    )
                    sendPacket(pingPacket)
                    if (isAppForeground) {
                        presenceHeartbeatFactory?.invoke()?.let { hb -> sendPacket(hb) }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Heartbeat ping loop terminated: ${e.message}")
            }
        }
    }

    private fun handleDisconnect(cause: Throwable?) {
        pingJob?.cancel()
        _connectionState.value = if (cause != null) ConnectionState.Error(cause) else ConnectionState.Disconnected

        if (!isManuallyClosed.get() && currentNxId != null) {
            scheduleReconnect()
        }
    }

    private fun scheduleReconnect() {
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            try {
                var baseDelayMs = 1500L
                while (isActive && !isManuallyClosed.get() && _connectionState.value !is ConnectionState.Connected) {
                    val jitter = (0..500).random().toLong()
                    val delayMs = (baseDelayMs + jitter).coerceAtMost(30_000L)
                    delay(delayMs)
                    currentNxId?.let { id ->
                        Log.d(TAG, "Attempting WebSocket reconnect to relay for $id (device: $currentDeviceId) with backoff ${delayMs}ms...")
                        initiateSocketConnection(id, currentDeviceId)
                    }
                    baseDelayMs = (baseDelayMs * 2).coerceAtMost(30_000L) // Exponential backoff max 30s
                }
            } catch (e: Exception) {
                Log.w(TAG, "Reconnect loop terminated: ${e.message}")
            }
        }
    }

    /**
     * Serializes packet into compact binary Protobuf and transmits over WebSocket.
     */
    open fun sendPacket(packet: NexaWirePacket): Boolean {
        val socket = activeWebSocket
        if (socket == null || _connectionState.value !is ConnectionState.Connected) {
            return false
        }
        val binaryData = packet.encode().toByteString()
        val ok = socket.send(binaryData)
        if (!ok) {
            handleDisconnect(java.io.IOException("WebSocket sendPacket failed"))
        }
        return ok
    }

    /**
     * Sends raw binary byte array directly over active WebSocket connection.
     */
    fun sendBinary(bytes: ByteArray): Boolean {
        val socket = activeWebSocket
        if (socket == null || _connectionState.value !is ConnectionState.Connected) {
            return false
        }
        return socket.send(bytes.toByteString())
    }

    /**
     * Sends transient typing / voice recording indicator packet (RAM-only, zero disk/ephemeral queue persistence).
     */
    fun sendTyping(
        recipientNxId: String,
        conversationId: String,
        isTyping: Boolean,
        action: com.nexa.app.core.proto.TypingAction = if (isTyping) {
            com.nexa.app.core.proto.TypingAction.TYPING
        } else {
            com.nexa.app.core.proto.TypingAction.IDLE
        },
        isGroup: Boolean = conversationId.startsWith("GRP-", ignoreCase = true) || recipientNxId.startsWith("GRP-", ignoreCase = true),
        senderDisplayName: String = ""
    ): Boolean {
        val resolvedActive = action.isActive
        val packet = NexaWirePacket(
            packetId = "typing_${UUID.randomUUID()}",
            type = PacketType.PACKET_TYPING,
            senderNxId = currentNxId ?: "",
            recipientNxId = if (isGroup) conversationId else recipientNxId,
            groupId = if (isGroup) conversationId else "",
            timestamp = System.currentTimeMillis(),
            typing = com.nexa.app.core.proto.TypingPayload(
                conversationId = conversationId,
                isTyping = resolvedActive,
                action = action.wireValue,
                isGroup = isGroup,
                senderDisplayName = senderDisplayName
            )
        )
        return sendPacket(packet)
    }

    /**
     * Registers active pairwise rotating routing tokens with the server Hub (Phase C).
     */
    fun registerRoutingTokens(tokens: List<String>): Boolean {
        if (tokens.isEmpty()) return false
        val packet = NexaWirePacket(
            packetId = "tokens_${UUID.randomUUID()}",
            type = PacketType.PACKET_REGISTER_ROUTING_TOKENS,
            senderNxId = currentNxId ?: "",
            recipientNxId = "SERVER",
            timestamp = System.currentTimeMillis(),
            routingTokens = com.nexa.app.core.proto.RoutingTokenRegistrationPayload(tokens)
        )
        val success = sendPacket(packet)
        if (success) {
            Log.i(TAG, "Submitted ${tokens.size} active pairwise routing tokens to server")
        }
        return success
    }

    fun disconnect() {
        isManuallyClosed.set(true)
        reconnectJob?.cancel()
        pingJob?.cancel()
        activeWebSocket?.close(1000, "Normal closure")
        activeWebSocket = null
        _connectionState.value = ConnectionState.Disconnected
    }

    companion object {
        private const val TAG = "WebSocketManager"
    }
}
