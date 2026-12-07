package com.nexa.app.core.transfer

/**
 * Snapshot of the active link: interface name, assigned IP addresses and the OS network handle.
 * A tower switch or VPN toggle usually keeps the same network handle but changes the IP address,
 * so the address set (not just the handle) is what identifies a real handover.
 */
data class LinkSnapshot(
    val interfaceName: String?,
    val ipAddresses: List<String>,
    val networkHandle: Long,
    val transport: String = ""
)

enum class LinkChange {
    NONE,
    /** Same interface, different IP (cellular tower switch, VPN on/off, DHCP renew). */
    IP_CHANGED,
    /** Different interface/transport (Wi-Fi -> 5G/4G, Ethernet -> cellular). */
    INTERFACE_CHANGED
}

/**
 * Pure, Android-free handover decisions so they can be unit tested and reused by the
 * NetworkMonitor, the P2P transfer repository and the WebSocket transport.
 */
object NetworkHandoffPolicy {

    private val ACTIVE_TRANSFER_STATUSES = setOf("CONNECTING", "TRANSFERRING")

    fun detect(previous: LinkSnapshot?, current: LinkSnapshot): LinkChange {
        if (previous == null) return LinkChange.NONE
        val previousInterface = "${previous.interfaceName.orEmpty()}|${previous.transport}"
        val currentInterface = "${current.interfaceName.orEmpty()}|${current.transport}"
        if (previousInterface != currentInterface) return LinkChange.INTERFACE_CHANGED
        val sameAddresses = previous.ipAddresses.toSet() == current.ipAddresses.toSet()
        return if (sameAddresses) LinkChange.NONE else LinkChange.IP_CHANGED
    }

    fun isHandover(change: LinkChange): Boolean = change != LinkChange.NONE

    /**
     * ICE restart is required when the transport died, or when an active file transfer is pinned to
     * a path that no longer exists (interface switch or IP change mid-transfer).
     */
    fun shouldRestartIce(
        transferStatus: String,
        iceDisconnectedOrFailed: Boolean,
        handleChanged: Boolean,
        ipChanged: Boolean
    ): Boolean {
        if (iceDisconnectedOrFailed) return true
        val isActiveTransfer = transferStatus in ACTIVE_TRANSFER_STATUSES
        return isActiveTransfer && (handleChanged || ipChanged)
    }

    /**
     * A live WebSocket bound to the old interface must be dropped immediately instead of waiting for
     * an OS TCP timeout; reconnection authenticates by permanent NX-ID + signed token, never by IP.
     */
    fun shouldForceWebSocketRebind(change: LinkChange, isConnected: Boolean): Boolean =
        isConnected && change != LinkChange.NONE
}
