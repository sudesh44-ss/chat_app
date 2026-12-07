package com.nexa.app.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.nexa.app.core.transfer.LinkChange
import com.nexa.app.core.transfer.LinkSnapshot
import com.nexa.app.core.transfer.NetworkHandoffPolicy
import android.os.Build
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Supported underlying transport types for network telemetry.
 */
enum class TransportType {
    NONE,
    WIFI,
    CELLULAR,
    ETHERNET,
    VPN,
    OTHER
}

/**
 * Structured network classification that avoids mutually exclusive collapse:
 * Accurately represents concurrent VPN over Wi-Fi or Cellular, metered vs unmetered,
 * and validated Internet routing without losing underlying physical interface telemetry.
 */
data class NetworkClassification(
    val hasWifi: Boolean = false,
    val hasCellular: Boolean = false,
    val hasEthernet: Boolean = false,
    val isVpnActive: Boolean = false,
    val isMetered: Boolean = false,
    val isValidated: Boolean = false,
    val isInternetAvailable: Boolean = false,
    val primaryTransport: TransportType = TransportType.NONE
) {
    /**
     * Diagnostic string representation of active network interfaces.
     */
    fun toDiagnosticString(): String = buildString {
        append("Transports: [")
        val transports = mutableListOf<String>()
        if (hasWifi) transports.add("Wi-Fi")
        if (hasCellular) transports.add("Cellular")
        if (hasEthernet) transports.add("Ethernet")
        if (isVpnActive) transports.add("VPN")
        if (transports.isEmpty()) transports.add("None")
        append(transports.joinToString(", "))
        append("], Primary: ").append(primaryTransport)
        append(", Metered: ").append(isMetered)
        append(", Validated: ").append(isValidated)
        append(", Online: ").append(isInternetAvailable)
    }
}

/**
 * Fine-grained network connection classification for P2P and background synchronization.
 */
sealed class NetworkTypeState {
    data object Disconnected : NetworkTypeState()
    data class Wifi(val isMetered: Boolean = false, val isValidated: Boolean = true) : NetworkTypeState()
    data class Cellular(val isMetered: Boolean = true, val isValidated: Boolean = true) : NetworkTypeState()
    data class Ethernet(val isMetered: Boolean = false, val isValidated: Boolean = true) : NetworkTypeState()
    data class Vpn(val isValidated: Boolean = true) : NetworkTypeState()
    data class Other(val isValidated: Boolean = true) : NetworkTypeState()
}

/**
 * Event emitted when the active network interface, transport, or capability changes.
 */
data class NetworkChangeEvent(
    val networkState: NetworkTypeState,
    val isOnline: Boolean,
    val networkHandle: Long,
    val classification: NetworkClassification = NetworkClassification(),
    val linkSnapshot: LinkSnapshot? = null,
    val linkChange: LinkChange = LinkChange.NONE,
    /** True when the assigned IP/interface changed (Wi-Fi <-> 5G, tower switch, VPN toggle). */
    val isIpChanged: Boolean = linkChange == LinkChange.IP_CHANGED,
    val timestamp: Long = System.currentTimeMillis()
)

/**
 * Observes Android network interface transitions (Wi-Fi <-> Cellular, VPN, drops).
 * Notifies interested subsystems (WebRTC ICE restart, WorkManager, WebSocket) of link transitions.
 */
class NetworkMonitor(context: Context) {

    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val _isOnline = MutableStateFlow(checkCurrentConnectivity())
    val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    private val _networkTypeState = MutableStateFlow(determineCurrentTypeState())
    val networkTypeState: StateFlow<NetworkTypeState> = _networkTypeState.asStateFlow()

    private val _networkClassification = MutableStateFlow(determineCurrentClassification())
    val networkClassification: StateFlow<NetworkClassification> = _networkClassification.asStateFlow()

    private val _isValidatedOnline = MutableStateFlow(hasValidatedInternet())
    val isValidatedOnline: StateFlow<Boolean> = _isValidatedOnline.asStateFlow()

    private val _networkChangeEvents = MutableSharedFlow<NetworkChangeEvent>(extraBufferCapacity = 32)
    val networkChangeEvents: SharedFlow<NetworkChangeEvent> = _networkChangeEvents.asSharedFlow()

    private var activeNetworkHandle: Long = getActiveHandle()
    private var lastLinkSnapshot: LinkSnapshot? =
        snapshotOf(connectivityManager?.activeNetwork, determineCurrentClassification())

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val handle = extractNetworkHandle(network)
            activeNetworkHandle = handle
            _isOnline.value = true
            _isValidatedOnline.value = hasValidatedInternet()
            val typeState = classifyNetwork(network)
            val classification = classifyNetworkClassification(network)
            _networkTypeState.value = typeState
            _networkClassification.value = classification
            _networkChangeEvents.tryEmit(
                buildEvent(network, typeState, classification, isOnline = true, handleOverride = handle)
            )
        }

        override fun onLost(network: Network) {
            val handle = extractNetworkHandle(network)
            val isStillOnline = checkCurrentConnectivity()
            _isOnline.value = isStillOnline
            _isValidatedOnline.value = hasValidatedInternet()
            val typeState = determineCurrentTypeState()
            val classification = determineCurrentClassification()
            _networkTypeState.value = typeState
            _networkClassification.value = classification
            _networkChangeEvents.tryEmit(
                buildEvent(
                    network = null,
                    typeState = typeState,
                    classification = classification,
                    isOnline = isStillOnline,
                    handleOverride = if (isStillOnline) getActiveHandle() else 0L
                )
            )
        }

        /**
         * Fires the instant the assigned IP/interface changes, so stale sockets are dropped
         * immediately instead of waiting for an OS TCP timeout.
         */
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            val typeState = classifyNetwork(network)
            val classification = classifyNetworkClassification(network)
            val snapshot = snapshotOfLinkProperties(network, linkProperties, classification)
            val change = NetworkHandoffPolicy.detect(lastLinkSnapshot, snapshot)
            lastLinkSnapshot = snapshot
            if (change == LinkChange.NONE) return

            activeNetworkHandle = snapshot.networkHandle
            _networkChangeEvents.tryEmit(
                NetworkChangeEvent(
                    networkState = typeState,
                    isOnline = _isOnline.value,
                    networkHandle = snapshot.networkHandle,
                    classification = classification,
                    linkSnapshot = snapshot,
                    linkChange = change,
                    isIpChanged = change == LinkChange.IP_CHANGED
                )
            )
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            val handle = extractNetworkHandle(network)
            activeNetworkHandle = handle
            val hasInternet = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            _isOnline.value = hasInternet
            _isValidatedOnline.value = hasInternet

            val typeState = classifyCapabilities(capabilities)
            val classification = classifyCapabilitiesToClassification(capabilities)
            _networkTypeState.value = typeState
            _networkClassification.value = classification
            _networkChangeEvents.tryEmit(
                buildEvent(network, typeState, classification, isOnline = hasInternet, handleOverride = handle)
            )
        }
    }

    private fun buildEvent(
        network: Network?,
        typeState: NetworkTypeState,
        classification: NetworkClassification,
        isOnline: Boolean,
        handleOverride: Long? = null
    ): NetworkChangeEvent {
        val snapshot = snapshotOf(network, classification)
        val change = if (snapshot != null) NetworkHandoffPolicy.detect(lastLinkSnapshot, snapshot) else LinkChange.NONE
        if (snapshot != null) lastLinkSnapshot = snapshot
        return NetworkChangeEvent(
            networkState = typeState,
            isOnline = isOnline,
            networkHandle = handleOverride ?: snapshot?.networkHandle ?: 0L,
            classification = classification,
            linkSnapshot = snapshot,
            linkChange = change,
            isIpChanged = change == LinkChange.IP_CHANGED
        )
    }

    private fun snapshotOf(network: Network?, classification: NetworkClassification): LinkSnapshot? {
        val cm = connectivityManager ?: return null
        val active = network ?: cm.activeNetwork ?: return null
        val linkProperties = runCatching { cm.getLinkProperties(active) }.getOrNull()
        return snapshotOfLinkProperties(active, linkProperties, classification)
    }

    private fun snapshotOfLinkProperties(
        network: Network,
        linkProperties: LinkProperties?,
        classification: NetworkClassification
    ): LinkSnapshot {
        val addresses = linkProperties?.linkAddresses
            ?.mapNotNull { it.address?.hostAddress }
            ?.sorted()
            ?: emptyList()
        return LinkSnapshot(
            interfaceName = linkProperties?.interfaceName,
            ipAddresses = addresses,
            networkHandle = extractNetworkHandle(network),
            transport = classification.primaryTransport.name
        )
    }

    init {
        try {
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            connectivityManager?.registerNetworkCallback(request, networkCallback)
        } catch (ignored: Exception) {}
    }

    private fun checkCurrentConnectivity(): Boolean {
        val cm = connectivityManager ?: return false
        val activeNetwork = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun hasValidatedInternet(): Boolean {
        val cm = connectivityManager ?: return false
        val activeNetwork = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private fun determineCurrentTypeState(): NetworkTypeState {
        val cm = connectivityManager ?: return NetworkTypeState.Disconnected
        val activeNetwork = cm.activeNetwork ?: return NetworkTypeState.Disconnected
        val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return NetworkTypeState.Disconnected
        return classifyCapabilities(capabilities)
    }

    private fun determineCurrentClassification(): NetworkClassification {
        val cm = connectivityManager ?: return NetworkClassification()
        val activeNetwork = cm.activeNetwork ?: return NetworkClassification()
        val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return NetworkClassification()
        return classifyCapabilitiesToClassification(capabilities)
    }

    private fun classifyNetwork(network: Network): NetworkTypeState {
        val cm = connectivityManager ?: return NetworkTypeState.Disconnected
        val capabilities = cm.getNetworkCapabilities(network) ?: return NetworkTypeState.Disconnected
        return classifyCapabilities(capabilities)
    }

    private fun classifyNetworkClassification(network: Network): NetworkClassification {
        val cm = connectivityManager ?: return NetworkClassification()
        val capabilities = cm.getNetworkCapabilities(network) ?: return NetworkClassification()
        return classifyCapabilitiesToClassification(capabilities)
    }

    private fun classifyCapabilities(capabilities: NetworkCapabilities): NetworkTypeState {
        val isValidated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        val isMetered = !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)

        return when {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> {
                NetworkTypeState.Ethernet(isMetered = isMetered, isValidated = isValidated)
            }
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> {
                NetworkTypeState.Wifi(isMetered = isMetered, isValidated = isValidated)
            }
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> {
                NetworkTypeState.Cellular(isMetered = isMetered, isValidated = isValidated)
            }
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> {
                NetworkTypeState.Vpn(isValidated = isValidated)
            }
            else -> {
                NetworkTypeState.Other(isValidated = isValidated)
            }
        }
    }

    private fun classifyCapabilitiesToClassification(capabilities: NetworkCapabilities?): NetworkClassification {
        if (capabilities == null) return NetworkClassification()

        val hasWifi = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        val hasCellular = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        val hasEthernet = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        val isVpn = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        val isMetered = !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        val isValidated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        val hasInternet = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && isValidated

        return evaluateClassification(
            hasWifi = hasWifi,
            hasCellular = hasCellular,
            hasEthernet = hasEthernet,
            isVpn = isVpn,
            isMetered = isMetered,
            isValidated = isValidated,
            hasInternet = hasInternet
        )
    }

    private fun extractNetworkHandle(network: Network): Long {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            network.networkHandle
        } else {
            network.hashCode().toLong()
        }
    }

    private fun getActiveHandle(): Long {
        val cm = connectivityManager ?: return 0L
        val activeNetwork = cm.activeNetwork ?: return 0L
        return extractNetworkHandle(activeNetwork)
    }

    companion object {
        /**
         * Pure deterministic evaluation of network classification without Android framework dependencies.
         */
        fun evaluateClassification(
            hasWifi: Boolean,
            hasCellular: Boolean,
            hasEthernet: Boolean,
            isVpn: Boolean,
            isMetered: Boolean,
            isValidated: Boolean,
            hasInternet: Boolean
        ): NetworkClassification {
            val primary = when {
                hasEthernet -> TransportType.ETHERNET
                hasWifi -> TransportType.WIFI
                hasCellular -> TransportType.CELLULAR
                isVpn -> TransportType.VPN
                hasInternet -> TransportType.OTHER
                else -> TransportType.NONE
            }

            return NetworkClassification(
                hasWifi = hasWifi,
                hasCellular = hasCellular,
                hasEthernet = hasEthernet,
                isVpnActive = isVpn,
                isMetered = isMetered,
                isValidated = isValidated,
                isInternetAvailable = hasInternet,
                primaryTransport = primary
            )
        }
    }
}
