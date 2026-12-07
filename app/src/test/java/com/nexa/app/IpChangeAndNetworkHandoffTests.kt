package com.nexa.app

import com.nexa.app.core.transfer.LinkChange
import com.nexa.app.core.transfer.LinkSnapshot
import com.nexa.app.core.transfer.NetworkHandoffPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IP address / interface handover handling:
 * Wi-Fi <-> 5G switch, cellular tower change and VPN toggle must be detected instantly,
 * restart ICE for active P2P file transfers, and rebind the WebSocket without touching progress.
 */
class IpChangeAndNetworkHandoffTests {

    private fun snapshot(
        interfaceName: String,
        ips: List<String>,
        handle: Long = 42L,
        transport: String = "WIFI"
    ) = LinkSnapshot(
        interfaceName = interfaceName,
        ipAddresses = ips,
        networkHandle = handle,
        transport = transport
    )

    @Test
    fun towerSwitchAndVpnToggle_areDetectedAsIpChangeOnSameInterface() {
        val before = snapshot("wlan0", listOf("192.168.1.24", "fe80::1"))

        // Cellular tower change keeps network handle but swaps the assigned address.
        val afterTowerSwitch = snapshot("wlan0", listOf("10.24.7.91", "fe80::1"))
        assertEquals(
            LinkChange.IP_CHANGED,
            NetworkHandoffPolicy.detect(before, afterTowerSwitch)
        )

        // VPN toggle adds a tun interface address on the same physical link.
        val afterVpnOn = snapshot("tun0", listOf("10.8.0.2"), handle = 42L, transport = "VPN")
        assertEquals(
            LinkChange.INTERFACE_CHANGED,
            NetworkHandoffPolicy.detect(before, afterVpnOn)
        )

        // No change at all must stay a no-op (no needless restarts).
        assertEquals(LinkChange.NONE, NetworkHandoffPolicy.detect(before, before))
        assertEquals(LinkChange.NONE, NetworkHandoffPolicy.detect(null, before))
    }

    @Test
    fun wifiToCellularSwitch_isAnInterfaceHandover() {
        val wifi = snapshot("wlan0", listOf("192.168.1.24"), transport = "WIFI")
        val cellular = snapshot("rmnet_data0", listOf("10.24.7.91"), handle = 99L, transport = "CELLULAR")

        val change = NetworkHandoffPolicy.detect(wifi, cellular)
        assertEquals(LinkChange.INTERFACE_CHANGED, change)
        assertTrue(NetworkHandoffPolicy.isHandover(change))
        assertTrue(NetworkHandoffPolicy.isHandover(LinkChange.IP_CHANGED))
        assertFalse(NetworkHandoffPolicy.isHandover(LinkChange.NONE))
    }

    @Test
    fun iceRestart_isTriggeredForActiveTransferOnIpChangeOnly() {
        // Active P2P transfer at 45%: an IP change must restart ICE instead of failing.
        assertTrue(
            NetworkHandoffPolicy.shouldRestartIce(
                transferStatus = "TRANSFERRING",
                iceDisconnectedOrFailed = false,
                handleChanged = false,
                ipChanged = true
            )
        )
        // Wi-Fi -> cellular switches the handle.
        assertTrue(
            NetworkHandoffPolicy.shouldRestartIce("CONNECTING", iceDisconnectedOrFailed = false, handleChanged = true, ipChanged = false)
        )
        // Dead transport always restarts.
        assertTrue(
            NetworkHandoffPolicy.shouldRestartIce("TRANSFERRING", iceDisconnectedOrFailed = true, handleChanged = false, ipChanged = false)
        )
        // Completed / queued transfers keep their session and are left alone.
        assertFalse(
            NetworkHandoffPolicy.shouldRestartIce("COMPLETED", iceDisconnectedOrFailed = false, handleChanged = true, ipChanged = true)
        )
        assertFalse(
            NetworkHandoffPolicy.shouldRestartIce("QUEUED_OFFLINE", iceDisconnectedOrFailed = false, handleChanged = true, ipChanged = true)
        )
    }

    @Test
    fun webSocketRebind_onlyForLiveSocketsAndRealHandovers() {
        assertTrue(NetworkHandoffPolicy.shouldForceWebSocketRebind(LinkChange.IP_CHANGED, isConnected = true))
        assertTrue(NetworkHandoffPolicy.shouldForceWebSocketRebind(LinkChange.INTERFACE_CHANGED, isConnected = true))
        assertFalse(NetworkHandoffPolicy.shouldForceWebSocketRebind(LinkChange.NONE, isConnected = true))
        assertFalse(NetworkHandoffPolicy.shouldForceWebSocketRebind(LinkChange.IP_CHANGED, isConnected = false))
    }
}
