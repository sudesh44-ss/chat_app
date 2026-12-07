package com.nexa.app.data.remote.signaling

import android.util.Log
import com.nexa.app.core.network.ServerEndpointConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

/**
 * WebSocket client for WebRTC SDP & ICE NAT hole-punching signaling.
 * Connects to /ws/signaling?nx_id={id}. Zero files or media transit through this connection.
 */
class SignalingClient(
    private val serverUrl: String = DEFAULT_SIGNALING_URL,
    private val client: OkHttpClient = defaultClient
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _incomingMessages = MutableSharedFlow<SignalingMessage>(extraBufferCapacity = 64)
    val incomingMessages: SharedFlow<SignalingMessage> = _incomingMessages.asSharedFlow()

    private var activeWebSocket: WebSocket? = null
    private var myNxId: String? = null
    private val isSocketOpen = java.util.concurrent.atomic.AtomicBoolean(false)

    fun isConnected(): Boolean = activeWebSocket != null && isSocketOpen.get()

    fun connect(nxId: String, sessionToken: String? = null) {
        myNxId = nxId
        disconnect()

        val baseUrl = "$serverUrl/ws/signaling?nx_id=$nxId"
        val fullUrl = if (!sessionToken.isNullOrBlank()) "$baseUrl&token=$sessionToken" else baseUrl
        val requestBuilder = Request.Builder().url(fullUrl)
        if (!sessionToken.isNullOrBlank()) {
            requestBuilder.addHeader("Authorization", "Bearer $sessionToken")
        }
        val request = requestBuilder.build()

        activeWebSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                isSocketOpen.set(true)
                Log.i(TAG, "Signaling WebSocket connected for NX-ID: $nxId")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                for (line in text.lineSequence()) {
                    val trimmed = line.trim()
                    if (trimmed.isEmpty()) continue
                    val msg = SignalingMessage.fromJson(trimmed)
                    if (msg != null) {
                        scope.launch {
                            _incomingMessages.emit(msg)
                        }
                    } else {
                        Log.w(TAG, "Unrecognized signaling payload: $trimmed")
                    }
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                isSocketOpen.set(false)
                Log.d(TAG, "Signaling WebSocket closing: $code / $reason")
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                isSocketOpen.set(false)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                isSocketOpen.set(false)
                Log.w(TAG, "Signaling WebSocket failure: ${t.localizedMessage}")
            }
        })
    }

    fun sendMessage(msg: SignalingMessage): Boolean {
        val socket = activeWebSocket ?: return false
        val jsonStr = msg.toJson().toString()
        return socket.send(jsonStr)
    }

    fun disconnect() {
        isSocketOpen.set(false)
        activeWebSocket?.close(1000, "Normal closure")
        activeWebSocket = null
    }

    companion object {
        private const val TAG = "SignalingClient"
        val DEFAULT_SIGNALING_URL = ServerEndpointConfig.wsBaseUrl

        private val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .pingInterval(20, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .build()
        }
    }
}
