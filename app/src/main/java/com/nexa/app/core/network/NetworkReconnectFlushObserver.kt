package com.nexa.app.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Unified live network & WebSocket authentication observer for offline-to-online auto-dispatch.
 *
 * Hooks:
 * 1. [ConnectivityManager.NetworkCallback] filtered by NET_CAPABILITY_INTERNET + NET_CAPABILITY_VALIDATED
 * 2. [WebSocketManager] onConnected / onAuthenticated lifecycle events
 * 3. Optional background [OutboxReconnectFlushWorker] scheduling when items await connectivity
 *
 * Wakes both text/voice outbox draining and P2P/cloud verified offline file transfers in strict FIFO order.
 */
class NetworkReconnectFlushObserver(
    private val context: Context? = null,
    private val webSocketManager: WebSocketManager? = null,
    private val flushMessages: suspend () -> Int,
    private val flushMediaTransfers: suspend () -> Int = { 0 },
    private val reconnectRelay: (() -> Unit)? = null,
    private val scheduleBackgroundFallback: (() -> Unit)? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    private val started = AtomicBoolean(false)
    private val flushMutex = Mutex()
    private val _isValidatedInternetAvailable = MutableStateFlow(false)
    val isValidatedInternetAvailable: StateFlow<Boolean> = _isValidatedInternetAvailable.asStateFlow()
    var onValidatedNetworkHook: ((String) -> Unit)? = null

    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var lastValidatedNetworkHandle: Long = 0L

    fun start() {
        if (!started.compareAndSet(false, true)) return

        registerValidatedNetworkCallback()
        registerWebSocketListeners()
    }

    fun stop() {
        if (!started.compareAndSet(true, false)) return
        val cm = connectivityManager
        val cb = networkCallback
        if (cm != null && cb != null) {
            runCatching { cm.unregisterNetworkCallback(cb) }
        }
        networkCallback = null
    }

    /**
     * Called when validated connectivity is detected by OS callback or test harness.
     */
    fun onValidatedNetworkAvailable(reason: String = "connectivity_validated") {
        _isValidatedInternetAvailable.value = true
        if (reconnectRelay != null) {
            reconnectRelay.invoke()
        } else {
            webSocketManager?.reconnectIfDisconnected(forceIfStale = true)
        }
        scheduleBackgroundFallback?.invoke() ?: context?.let { OutboxReconnectFlushWorker.schedule(it) }
        runCatching { onValidatedNetworkHook?.invoke(reason) }
        if (webSocketManager?.connectionState?.value is ConnectionState.Connected || webSocketManager == null) {
            scope.launch {
                triggerFlushNow(reason)
            }
        }
    }

    /**
     * Called when WebSocket connects & completes Ed25519 authentication.
     */
    fun onWebSocketAuthenticated(reason: String = "websocket_authenticated") {
        scope.launch {
            triggerFlushNow(reason)
        }
    }

    suspend fun triggerFlushNow(reason: String = "manual"): Int = flushMutex.withLock {
        val msgCount = runCatching { flushMessages() }.onFailure { err ->
            Log.w(TAG, "Message outbox flush failed during $reason: ${err.message}")
        }.getOrDefault(0)

        val mediaCount = runCatching { flushMediaTransfers() }.onFailure { err ->
            Log.w(TAG, "Media outbox flush failed during $reason: ${err.message}")
        }.getOrDefault(0)

        val total = msgCount + mediaCount
        if (total > 0) {
            Log.i(TAG, "Auto-flushed $total offline item(s) [$msgCount msg, $mediaCount media] via $reason")
        }
        total
    }

    private fun registerValidatedNetworkCallback() {
        val appCtx = context?.applicationContext ?: return
        val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        connectivityManager = cm

        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            .build()

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val caps = cm.getNetworkCapabilities(network)
                val validated = caps != null &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                if (validated) {
                    onValidatedNetworkAvailable("network_onAvailable")
                } else {
                    // Request WebSocket reconnect eagerly; onCapabilitiesChanged will confirm validation
                    _isValidatedInternetAvailable.value = false
                    webSocketManager?.reconnectIfDisconnected()
                }
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                val hasInternet = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                val isValidated = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                val handle = runCatching { network.networkHandle }.getOrDefault(0L)
                val wasValidated = _isValidatedInternetAvailable.value
                val networkSwitched = handle != 0L && handle != lastValidatedNetworkHandle
                _isValidatedInternetAvailable.value = hasInternet && isValidated
                if (hasInternet && isValidated) {
                    if (handle != 0L) lastValidatedNetworkHandle = handle
                    if (!wasValidated || networkSwitched) {
                        onValidatedNetworkAvailable(
                            if (networkSwitched && wasValidated) "network_switched" else "network_capabilities_validated"
                        )
                    }
                }
            }

            override fun onLost(network: Network) {
                val active = cm.activeNetwork
                val activeCaps = if (active != null) cm.getNetworkCapabilities(active) else null
                val stillValidated = activeCaps != null &&
                    activeCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    activeCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                _isValidatedInternetAvailable.value = stillValidated
            }
        }
        networkCallback = callback
        runCatching {
            cm.registerNetworkCallback(request, callback)
        }.onFailure { err ->
            Log.w(TAG, "Failed to register validated ConnectivityManager callback: ${err.message}")
        }
    }

    private fun registerWebSocketListeners() {
        val ws = webSocketManager ?: return
        ws.addOnConnectedListener {
            onWebSocketAuthenticated("ws_connected")
        }
        ws.addOnAuthenticatedListener {
            onWebSocketAuthenticated("ws_authenticated")
        }
    }

    companion object {
        private const val TAG = "ReconnectFlushObserver"
    }
}
