package com.nexa.app

import com.nexa.app.core.presence.OfflineStatusMode
import com.nexa.app.core.presence.PeerPresenceUiState
import com.nexa.app.core.presence.PresencePolicyEvaluator
import com.nexa.app.core.proto.NexaWirePacket
import com.nexa.app.core.proto.PacketType
import com.nexa.app.core.proto.PresencePayload
import com.nexa.app.core.proto.PresenceStatus
import com.nexa.app.data.local.preferences.OnlinePrivacyMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for NEXA Presence Customization System:
 * - Predefined offline status modes (3 choices only).
 * - Receiver-saved contact name interpolation for TAKING_A_BREAK.
 * - Granular audience rules (Everyone / My contacts / Nobody / Only selected people / Master toggle).
 * - WhatsApp-style typing... override and smooth reversion.
 * - Green dot presence indicator and suppression when offline/hidden.
 * - Wire packet encoding & decoding for offline mode metadata.
 */
class PresenceCustomizationUnitTests {

    @Test
    fun testTakingABreakInterpolatesReceiverSavedContactName() {
        // Rahul saved Sudesh as "My Buddhu Friend ❤️"
        val status = PresencePolicyEvaluator.interpolateOfflineStatus(
            mode = OfflineStatusMode.TAKING_A_BREAK,
            receiverSavedContactName = "My Buddhu Friend ❤️",
            customNickname = "Sudesh",
            registeredDisplayName = "Sudesh Rawat",
            peerNxId = "NX-102030"
        )
        assertEquals("My Buddhu Friend ❤️ is taking a break — back soon", status)

        // Fallback Tier 1 -> Tier 2: Custom Nickname when contact name is null or empty
        val statusNicknameFallback = PresencePolicyEvaluator.interpolateOfflineStatus(
            mode = OfflineStatusMode.TAKING_A_BREAK,
            receiverSavedContactName = "",
            customNickname = "Sudi",
            registeredDisplayName = "Sudesh Rawat",
            peerNxId = "NX-102030"
        )
        assertEquals("Sudi is taking a break — back soon", statusNicknameFallback)

        // Fallback Tier 2 -> Tier 3: Registered display name
        val statusDisplayNameFallback = PresencePolicyEvaluator.interpolateOfflineStatus(
            mode = OfflineStatusMode.TAKING_A_BREAK,
            receiverSavedContactName = null,
            customNickname = null,
            registeredDisplayName = "Sudesh Rawat",
            peerNxId = "NX-102030"
        )
        assertEquals("Sudesh Rawat is taking a break — back soon", statusDisplayNameFallback)

        // Fallback Tier 3 -> Tier 4: NX-ID fallback
        val statusNxIdFallback = PresencePolicyEvaluator.interpolateOfflineStatus(
            mode = OfflineStatusMode.TAKING_A_BREAK,
            receiverSavedContactName = null,
            customNickname = null,
            registeredDisplayName = null,
            peerNxId = "NX-102030"
        )
        assertEquals("NX-102030 is taking a break — back soon", statusNxIdFallback)
    }

    @Test
    fun testPredefinedOfflineStatusModes() {
        // Strictly 3 predefined modes
        assertEquals(3, OfflineStatusMode.entries.size)

        assertEquals("Offline", OfflineStatusMode.OFFLINE.formatStatus("Rahul"))
        assertEquals("Last seen recently", OfflineStatusMode.LAST_SEEN_RECENTLY.formatStatus("Rahul"))
        assertEquals("Rahul is taking a break — back soon", OfflineStatusMode.TAKING_A_BREAK.formatStatus("Rahul"))

        // Wire values
        assertEquals(0, OfflineStatusMode.OFFLINE.wireValue)
        assertEquals(1, OfflineStatusMode.LAST_SEEN_RECENTLY.wireValue)
        assertEquals(2, OfflineStatusMode.TAKING_A_BREAK.wireValue)

        assertEquals(OfflineStatusMode.OFFLINE, OfflineStatusMode.fromWireValue(0))
        assertEquals(OfflineStatusMode.LAST_SEEN_RECENTLY, OfflineStatusMode.fromWireValue(1))
        assertEquals(OfflineStatusMode.TAKING_A_BREAK, OfflineStatusMode.fromWireValue(2))
    }

    @Test
    fun testOnlineStatusAudienceRules() {
        val viewerA = "NX-VIEWER-A"
        val viewerB = "NX-VIEWER-B"
        val selectedSet = setOf(viewerA)

        // 1. Master toggle OFF: always false
        assertFalse(
            PresencePolicyEvaluator.canViewerSeeOnlineStatus(
                showOnlineStatus = false,
                mode = OnlinePrivacyMode.EVERYONE,
                viewerNxId = viewerA,
                isViewerInContacts = true,
                selectedAllowedNxIds = selectedSet
            )
        )

        // 2. Everyone: true for anyone when ON
        assertTrue(
            PresencePolicyEvaluator.canViewerSeeOnlineStatus(
                showOnlineStatus = true,
                mode = OnlinePrivacyMode.EVERYONE,
                viewerNxId = viewerB,
                isViewerInContacts = false,
                selectedAllowedNxIds = emptySet()
            )
        )

        // 3. My Contacts: true only for contacts
        assertTrue(
            PresencePolicyEvaluator.canViewerSeeOnlineStatus(
                showOnlineStatus = true,
                mode = OnlinePrivacyMode.MY_CONTACTS,
                viewerNxId = viewerA,
                isViewerInContacts = true,
                selectedAllowedNxIds = emptySet()
            )
        )
        assertFalse(
            PresencePolicyEvaluator.canViewerSeeOnlineStatus(
                showOnlineStatus = true,
                mode = OnlinePrivacyMode.MY_CONTACTS,
                viewerNxId = viewerB,
                isViewerInContacts = false,
                selectedAllowedNxIds = emptySet()
            )
        )

        // 4. Nobody: always false
        assertFalse(
            PresencePolicyEvaluator.canViewerSeeOnlineStatus(
                showOnlineStatus = true,
                mode = OnlinePrivacyMode.NOBODY,
                viewerNxId = viewerA,
                isViewerInContacts = true,
                selectedAllowedNxIds = selectedSet
            )
        )

        // 5. Only Selected People: true only if viewerNxId is in set
        assertTrue(
            PresencePolicyEvaluator.canViewerSeeOnlineStatus(
                showOnlineStatus = true,
                mode = OnlinePrivacyMode.SELECTED_PEOPLE,
                viewerNxId = viewerA,
                isViewerInContacts = false,
                selectedAllowedNxIds = selectedSet
            )
        )
        assertFalse(
            PresencePolicyEvaluator.canViewerSeeOnlineStatus(
                showOnlineStatus = true,
                mode = OnlinePrivacyMode.SELECTED_PEOPLE,
                viewerNxId = viewerB,
                isViewerInContacts = true,
                selectedAllowedNxIds = selectedSet
            )
        )
    }

    @Test
    fun testTypingTemporarilyOverridesOnlineAndRevertsCleanly() {
        val peerName = "Rohit"

        // 1. Peer is initially Online
        val onlineState = PresencePolicyEvaluator.resolvePresenceDisplay(
            isPeerOnline = true,
            isPeerTyping = false,
            canViewOnline = true,
            offlineMode = OfflineStatusMode.OFFLINE,
            peerDisplayName = peerName
        )
        assertEquals("Online", onlineState.statusText)
        assertTrue(onlineState.showGreenDot)
        assertTrue(onlineState.isOnline)
        assertFalse(onlineState.isTyping)

        // 2. Peer starts typing -> statusText temporarily becomes "typing..."
        val typingState = PresencePolicyEvaluator.resolvePresenceDisplay(
            isPeerOnline = true,
            isPeerTyping = true,
            canViewOnline = true,
            offlineMode = OfflineStatusMode.OFFLINE,
            peerDisplayName = peerName
        )
        assertEquals("typing...", typingState.statusText)
        assertTrue(typingState.isTyping)
        assertTrue(typingState.showGreenDot)

        // 3. Peer stops typing -> smoothly reverts to "Online"
        val revertedState = PresencePolicyEvaluator.resolvePresenceDisplay(
            isPeerOnline = true,
            isPeerTyping = false,
            canViewOnline = true,
            offlineMode = OfflineStatusMode.OFFLINE,
            peerDisplayName = peerName
        )
        assertEquals("Online", revertedState.statusText)
        assertFalse(revertedState.isTyping)
        assertTrue(revertedState.showGreenDot)

        // 4. Peer goes offline -> smoothly resolves to selected offline status
        val offlineBreakState = PresencePolicyEvaluator.resolvePresenceDisplay(
            isPeerOnline = false,
            isPeerTyping = false,
            canViewOnline = true,
            offlineMode = OfflineStatusMode.TAKING_A_BREAK,
            peerDisplayName = peerName
        )
        assertEquals("Rohit is taking a break — back soon", offlineBreakState.statusText)
        assertFalse(offlineBreakState.showGreenDot)
        assertFalse(offlineBreakState.isOnline)
    }

    @Test
    fun testGreenDotSuppressedWhenOfflineOrHidden() {
        // Peer is offline with TAKING_A_BREAK
        val offlineState = PresencePolicyEvaluator.resolvePresenceDisplay(
            isPeerOnline = false,
            isPeerTyping = false,
            canViewOnline = true,
            offlineMode = OfflineStatusMode.TAKING_A_BREAK,
            peerDisplayName = "Sudesh"
        )
        assertFalse(offlineState.showGreenDot)
        assertFalse(offlineState.isOnline)
        assertEquals("Sudesh is taking a break — back soon", offlineState.statusText)

        // Peer is online but hidden by viewer's privacy rule (canViewOnline = false)
        val hiddenState = PresencePolicyEvaluator.resolvePresenceDisplay(
            isPeerOnline = true,
            isPeerTyping = false,
            canViewOnline = false,
            offlineMode = OfflineStatusMode.TAKING_A_BREAK,
            peerDisplayName = "Sudesh"
        )
        assertFalse(hiddenState.showGreenDot)
        assertFalse(hiddenState.isOnline)
        assertEquals("Offline", hiddenState.statusText)
    }

    @Test
    fun testWireSerializationAndDeserializationWithOfflineMode() {
        val originalPacket = NexaWirePacket(
            packetId = "packet_presence_101",
            type = PacketType.PACKET_PRESENCE,
            senderNxId = "NX-SUDESH",
            timestamp = 1770000000000L,
            presence = PresencePayload(
                nxId = "NX-SUDESH",
                status = PresenceStatus.PRESENCE_ONLINE,
                timestamp = 1770000000000L,
                offlineMode = OfflineStatusMode.TAKING_A_BREAK.wireValue
            )
        )

        val encoded = originalPacket.encode()
        assertNotNull(encoded)
        assertTrue(encoded.isNotEmpty())

        val decoded = NexaWirePacket.decode(encoded)
        assertEquals(PacketType.PACKET_PRESENCE, decoded.type)
        assertEquals("NX-SUDESH", decoded.senderNxId)
        assertNotNull(decoded.presence)
        assertEquals(PresenceStatus.PRESENCE_ONLINE, decoded.presence?.status)
        assertEquals(OfflineStatusMode.TAKING_A_BREAK.wireValue, decoded.presence?.offlineMode)
    }
}
