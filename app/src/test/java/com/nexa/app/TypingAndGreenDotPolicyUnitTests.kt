package com.nexa.app

import com.nexa.app.core.presence.DefaultPresenceRepository
import com.nexa.app.core.presence.OfflineStatusMode
import com.nexa.app.core.presence.PresencePolicyEvaluator
import com.nexa.app.data.local.preferences.OnlinePrivacyMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Production Unit Tests for Live Real-Time Binding between Active Green Dot (🟢),
 * Presence State, User Privacy Settings, and Decoupled Typing Indicator.
 *
 * Verifies:
 * 1. Strict Two-Condition Gate for isGreenDotVisible:
 *    - Real Connectivity (actualOnline == true or isTyping == true) AND
 *    - Sender Privacy Permission (showOnlineStatus == true & audience allowed).
 * 2. Decoupled "typing..." Subtitle:
 *    - ALWAYS displays "typing..." whenever isTyping == true, even if privacy is OFF or NOBODY.
 * 3. Smooth Blinking / Pulsing Green Dot:
 *    - isDotBlinking == true ONLY when isGreenDotVisible == true and isTyping == true.
 *    - When privacy is hidden, green dot is completely absent (isGreenDotVisible == false, isDotBlinking == false).
 * 4. Audience Rules (EVERYONE, MY_CONTACTS, NOBODY, SELECTED_PEOPLE).
 * 5. Dynamic Reactivity through DefaultPresenceRepository.
 */
class TypingAndGreenDotPolicyUnitTests {

    private lateinit var presenceRepository: DefaultPresenceRepository

    @Before
    fun setUp() {
        DefaultPresenceRepository.resetForTests()
        presenceRepository = DefaultPresenceRepository.getInstance()
        presenceRepository.clear()
    }

    @Test
    fun testSteadyGreenDotWhenOnlineAndAllowed() {
        val uiState = PresencePolicyEvaluator.evaluatePeerPresence(
            actualOnline = true,
            isTyping = false,
            showOnlineStatus = true,
            onlinePrivacyMode = OnlinePrivacyMode.EVERYONE,
            viewerNxId = "NX-VIEWER-1",
            isViewerInContacts = true,
            selectedAllowedNxIds = emptySet(),
            offlineMode = OfflineStatusMode.OFFLINE,
            peerDisplayName = "Rohit"
        )

        assertTrue("Green dot must be visible when peer is online and allowed", uiState.isGreenDotVisible)
        assertFalse("Green dot must NOT blink when not typing", uiState.isDotBlinking)
        assertEquals("Online", uiState.statusText)
        assertTrue(uiState.isOnline)
        assertFalse(uiState.isTyping)
    }

    @Test
    fun testPulsingGreenDotWhenOnlineAndTyping() {
        val uiState = PresencePolicyEvaluator.evaluatePeerPresence(
            actualOnline = true,
            isTyping = true,
            showOnlineStatus = true,
            onlinePrivacyMode = OnlinePrivacyMode.EVERYONE,
            viewerNxId = "NX-VIEWER-1",
            isViewerInContacts = true,
            selectedAllowedNxIds = emptySet(),
            offlineMode = OfflineStatusMode.OFFLINE,
            peerDisplayName = "Rohit"
        )

        assertEquals("typing...", uiState.statusText)
        assertTrue("Green dot must be visible during typing if permitted", uiState.isGreenDotVisible)
        assertTrue("Green dot must blink/pulse during typing when visible", uiState.isDotBlinking)
        assertTrue(uiState.isTyping)
    }

    @Test
    fun testTypingDecoupledFromOnlinePrivacy_MasterToggleOff() {
        // Peer is online and typing, but set "Show my online status = OFF"
        val uiState = PresencePolicyEvaluator.evaluatePeerPresence(
            actualOnline = true,
            isTyping = true,
            showOnlineStatus = false, // OFF
            onlinePrivacyMode = OnlinePrivacyMode.EVERYONE,
            viewerNxId = "NX-VIEWER-1",
            isViewerInContacts = true,
            selectedAllowedNxIds = emptySet(),
            offlineMode = OfflineStatusMode.OFFLINE,
            peerDisplayName = "Rohit"
        )

        // Rule: "typing..." is ALWAYS shown even when Show Online Status = OFF
        assertEquals("typing...", uiState.statusText)
        assertTrue(uiState.isTyping)

        // Rule: Green dot is strictly controlled by Online Privacy, so must be HIDDEN!
        assertFalse("Green dot must be hidden when showOnlineStatus is OFF", uiState.isGreenDotVisible)
        assertFalse("Green dot must not blink when hidden", uiState.isDotBlinking)
    }

    @Test
    fun testTypingDecoupledFromOnlinePrivacy_NobodyAudience() {
        // Peer set audience to NOBODY
        val uiState = PresencePolicyEvaluator.evaluatePeerPresence(
            actualOnline = true,
            isTyping = true,
            showOnlineStatus = true,
            onlinePrivacyMode = OnlinePrivacyMode.NOBODY, // NOBODY
            viewerNxId = "NX-VIEWER-1",
            isViewerInContacts = true,
            selectedAllowedNxIds = emptySet(),
            offlineMode = OfflineStatusMode.OFFLINE,
            peerDisplayName = "Rohit"
        )

        // "typing..." text is visible
        assertEquals("typing...", uiState.statusText)
        assertTrue(uiState.isTyping)

        // Green dot is hidden
        assertFalse("Green dot must be hidden when audience is NOBODY", uiState.isGreenDotVisible)
        assertFalse(uiState.isDotBlinking)
    }

    @Test
    fun testSelectedPeopleAudience_AllowedVsExcluded() {
        val allowedViewer = "NX-ALLOWED-USER"
        val excludedViewer = "NX-EXCLUDED-USER"
        val allowedSet = setOf(allowedViewer)

        // 1. Viewer in allowed list (steady online)
        val allowedState = PresencePolicyEvaluator.evaluatePeerPresence(
            actualOnline = true,
            isTyping = false,
            showOnlineStatus = true,
            onlinePrivacyMode = OnlinePrivacyMode.SELECTED_PEOPLE,
            viewerNxId = allowedViewer,
            isViewerInContacts = true,
            selectedAllowedNxIds = allowedSet,
            peerDisplayName = "Rohit"
        )
        assertTrue("Allowed viewer must see green dot", allowedState.isGreenDotVisible)
        assertEquals("Online", allowedState.statusText)

        // 2. Viewer NOT in allowed list (peer is online)
        val excludedState = PresencePolicyEvaluator.evaluatePeerPresence(
            actualOnline = true,
            isTyping = false,
            showOnlineStatus = true,
            onlinePrivacyMode = OnlinePrivacyMode.SELECTED_PEOPLE,
            viewerNxId = excludedViewer,
            isViewerInContacts = true,
            selectedAllowedNxIds = allowedSet,
            offlineMode = OfflineStatusMode.LAST_SEEN_RECENTLY,
            peerDisplayName = "Rohit"
        )
        assertFalse("Excluded viewer must NOT see green dot", excludedState.isGreenDotVisible)
        assertEquals("Offline", excludedState.statusText) // Fallback to offline text

        // 3. Peer starts typing:
        // - Allowed viewer gets "typing..." + blinking green dot
        val allowedTyping = PresencePolicyEvaluator.evaluatePeerPresence(
            actualOnline = true,
            isTyping = true,
            showOnlineStatus = true,
            onlinePrivacyMode = OnlinePrivacyMode.SELECTED_PEOPLE,
            viewerNxId = allowedViewer,
            isViewerInContacts = true,
            selectedAllowedNxIds = allowedSet,
            peerDisplayName = "Rohit"
        )
        assertEquals("typing...", allowedTyping.statusText)
        assertTrue(allowedTyping.isGreenDotVisible)
        assertTrue(allowedTyping.isDotBlinking)

        // - Excluded viewer gets "typing..." but green dot remains completely HIDDEN
        val excludedTyping = PresencePolicyEvaluator.evaluatePeerPresence(
            actualOnline = true,
            isTyping = true,
            showOnlineStatus = true,
            onlinePrivacyMode = OnlinePrivacyMode.SELECTED_PEOPLE,
            viewerNxId = excludedViewer,
            isViewerInContacts = true,
            selectedAllowedNxIds = allowedSet,
            peerDisplayName = "Rohit"
        )
        assertEquals("typing...", excludedTyping.statusText)
        assertFalse(excludedTyping.isGreenDotVisible)
        assertFalse(excludedTyping.isDotBlinking)
    }

    @Test
    fun testMyContactsAudience() {
        // In contacts
        val inContacts = PresencePolicyEvaluator.evaluatePeerPresence(
            actualOnline = true,
            isTyping = false,
            showOnlineStatus = true,
            onlinePrivacyMode = OnlinePrivacyMode.MY_CONTACTS,
            viewerNxId = "NX-CONTACT-1",
            isViewerInContacts = true,
            selectedAllowedNxIds = emptySet(),
            peerDisplayName = "Rohit"
        )
        assertTrue("Contact should see green dot", inContacts.isGreenDotVisible)

        // Not in contacts
        val notInContacts = PresencePolicyEvaluator.evaluatePeerPresence(
            actualOnline = true,
            isTyping = false,
            showOnlineStatus = true,
            onlinePrivacyMode = OnlinePrivacyMode.MY_CONTACTS,
            viewerNxId = "NX-STRANGER-1",
            isViewerInContacts = false,
            selectedAllowedNxIds = emptySet(),
            peerDisplayName = "Rohit"
        )
        assertFalse("Stranger should not see green dot", notInContacts.isGreenDotVisible)
    }

    @Test
    fun testOfflineStatusInterpolationWhenDisconnected() {
        val uiState = PresencePolicyEvaluator.evaluatePeerPresence(
            actualOnline = false,
            isTyping = false,
            showOnlineStatus = true,
            onlinePrivacyMode = OnlinePrivacyMode.EVERYONE,
            viewerNxId = "NX-VIEWER-1",
            isViewerInContacts = true,
            selectedAllowedNxIds = emptySet(),
            offlineMode = OfflineStatusMode.TAKING_A_BREAK,
            peerDisplayName = "Rohit"
        )

        assertFalse("Green dot must be hidden when offline", uiState.isGreenDotVisible)
        assertFalse(uiState.isDotBlinking)
        assertFalse(uiState.isOnline)
        assertEquals("Rohit is taking a break — back soon", uiState.statusText)
    }

    @Test
    fun testDynamicRepositoryStateTransitions() {
        val peerNxId = "NX-PEER-99"
        val viewerNxId = "NX-ME"

        // 1. Initial: Peer is offline
        presenceRepository.updatePeerPresence(
            peerNxId = peerNxId,
            isOnline = false,
            offlineMode = OfflineStatusMode.OFFLINE,
            showOnlineStatus = true,
            onlinePrivacyMode = OnlinePrivacyMode.EVERYONE
        )
        var state = presenceRepository.getPeerPresenceUiState(peerNxId, viewerNxId, true, "Alice")
        assertFalse(state.isGreenDotVisible)
        assertEquals("Offline", state.statusText)

        // 2. Peer connects (ONLINE)
        presenceRepository.updatePeerPresence(
            peerNxId = peerNxId,
            isOnline = true
        )
        state = presenceRepository.getPeerPresenceUiState(peerNxId, viewerNxId, true, "Alice")
        assertTrue(state.isGreenDotVisible)
        assertFalse(state.isDotBlinking)
        assertEquals("Online", state.statusText)

        // 3. Peer starts typing
        presenceRepository.updatePeerTyping(peerNxId, true)
        state = presenceRepository.getPeerPresenceUiState(peerNxId, viewerNxId, true, "Alice")
        assertTrue(state.isGreenDotVisible)
        assertTrue(state.isDotBlinking)
        assertEquals("typing...", state.statusText)

        // 4. Peer disables online privacy (Show Online Status = OFF) while typing
        presenceRepository.updatePeerPrivacy(
            peerNxId = peerNxId,
            showOnlineStatus = false,
            onlinePrivacyMode = OnlinePrivacyMode.EVERYONE
        )
        state = presenceRepository.getPeerPresenceUiState(peerNxId, viewerNxId, true, "Alice")
        // "typing..." text is STILL shown, but green dot immediately disappears!
        assertEquals("typing...", state.statusText)
        assertFalse("Green dot must vanish when privacy is OFF", state.isGreenDotVisible)
        assertFalse(state.isDotBlinking)

        // 5. Peer stops typing while privacy is still OFF
        presenceRepository.updatePeerTyping(peerNxId, false)
        state = presenceRepository.getPeerPresenceUiState(peerNxId, viewerNxId, true, "Alice")
        assertFalse(state.isGreenDotVisible)
        assertEquals("Offline", state.statusText)

        // 6. Peer re-enables online privacy (Show Online Status = ON)
        presenceRepository.updatePeerPrivacy(
            peerNxId = peerNxId,
            showOnlineStatus = true,
            onlinePrivacyMode = OnlinePrivacyMode.EVERYONE
        )
        state = presenceRepository.getPeerPresenceUiState(peerNxId, viewerNxId, true, "Alice")
        assertTrue("Green dot returns when privacy is enabled", state.isGreenDotVisible)
        assertFalse(state.isDotBlinking)
        assertEquals("Online", state.statusText)
    }
}
