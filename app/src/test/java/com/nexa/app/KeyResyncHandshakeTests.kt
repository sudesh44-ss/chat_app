package com.nexa.app

import com.nexa.app.core.security.KeyResyncCoordinator
import com.nexa.app.core.security.KeyResyncOutcome
import com.nexa.app.core.security.KeyResyncPolicy
import com.nexa.app.core.security.SafetyNumberUpdate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Automatic E2EE key resync after a peer reinstall / new device:
 * MAC failure -> refresh published prekey -> heal bilateral ratchet -> notify peer -> "Safety number updated".
 */
class KeyResyncHandshakeTests {

    private val oldKey = "aa".repeat(32)
    private val newKey = "b1c2d3e4f5061728394a5b6c7d8e9f00112233445566778899aabbccddeeff00"

    @Test
    fun policy_rateLimitsAttemptsPerPeer() {
        val now = 1_000_000L
        assertTrue(KeyResyncPolicy.shouldAttempt(emptyList(), now))

        // Within cooldown -> suppressed.
        assertFalse(KeyResyncPolicy.shouldAttempt(listOf(now - 5_000L), now))
        // After cooldown -> allowed.
        assertTrue(KeyResyncPolicy.shouldAttempt(listOf(now - KeyResyncPolicy.COOLDOWN_MS), now))

        // Budget exhausted inside the window.
        val exhausted = listOf(now - 120_000L, now - 90_000L, now - 70_000L)
        assertFalse(KeyResyncPolicy.shouldAttempt(exhausted, now))
        // Old attempts fall outside the window and no longer count.
        val stale = listOf(now - KeyResyncPolicy.WINDOW_MS - 1L)
        assertTrue(KeyResyncPolicy.shouldAttempt(stale, now))
    }

    @Test
    fun policy_detectsKeyChangeAndBuildsFingerprint() {
        assertTrue(KeyResyncPolicy.didKeyChange(oldKey, newKey))
        assertFalse(KeyResyncPolicy.didKeyChange(newKey.lowercase(), newKey.uppercase()))
        assertFalse("short/garbage keys must never count as a rotation", KeyResyncPolicy.didKeyChange(oldKey, "not-a-key"))
        assertFalse(KeyResyncPolicy.didKeyChange(null, ""))

        assertEquals(
            "B1C2-D3E4-F506-1728",
            KeyResyncPolicy.fingerprint(newKey)
        )
    }

    @Test
    fun decryptFailure_healsSession_notifiesPeer_andPublishesSafetyNumber() = runBlocking {
        val notices = CopyOnWriteArrayList<SafetyNumberUpdate>()
        val signals = AtomicInteger(0)
        val refreshCalls = AtomicInteger(0)

        val coordinator = KeyResyncCoordinator(
            refreshPeerKey = { peer ->
                refreshCalls.incrementAndGet()
                assertEquals("NX-VIKRAM", peer)
                newKey
            },
            previousKeyProvider = { oldKey },
            sendResyncSignal = { peer ->
                assertEquals("NX-VIKRAM", peer)
                signals.incrementAndGet()
                true
            },
            clock = { 5_000_000L },
            onUpdate = { notices.add(it) }
        )

        val outcome = coordinator.onDecryptFailure("NX-VIKRAM")

        assertTrue(outcome is KeyResyncOutcome.Healed)
        val healed = outcome as KeyResyncOutcome.Healed
        assertEquals("B1C2-D3E4-F506-1728", healed.fingerprint)
        assertEquals(1, refreshCalls.get())
        assertEquals("Peer must be told our ratchet session rotated", 1, signals.get())
        assertEquals(1, notices.size)
        assertEquals("Safety number updated · B1C2-D3E4-F506-1728", notices[0].pillText())
        assertEquals(KeyResyncCoordinator.REASON_DECRYPT_FAILED, notices[0].reason)
    }

    @Test
    fun unchangedKey_doesNotNotifyPeer_orShowPill() = runBlocking {
        val notices = CopyOnWriteArrayList<SafetyNumberUpdate>()
        val signals = AtomicInteger(0)
        val coordinator = KeyResyncCoordinator(
            refreshPeerKey = { oldKey },
            previousKeyProvider = { oldKey },
            sendResyncSignal = { signals.incrementAndGet(); true },
            clock = { 1L },
            onUpdate = { notices.add(it) }
        )

        val outcome = coordinator.onDecryptFailure("NX-VIKRAM")

        assertEquals(KeyResyncOutcome.UnchangedKey, outcome)
        assertEquals(0, signals.get())
        assertTrue(notices.isEmpty())
    }

    @Test
    fun refreshUnavailable_keepsVerificationFailedState() = runBlocking {
        val coordinator = KeyResyncCoordinator(
            refreshPeerKey = { null },
            previousKeyProvider = { oldKey },
            onUpdate = { },
            clock = { 1L }
        )
        assertEquals(KeyResyncOutcome.Unavailable, coordinator.onDecryptFailure("NX-VIKRAM"))
    }

    @Test
    fun repeatedFailures_areCooldownSuppressed() = runBlocking {
        var now = 10_000L
        val refreshCalls = AtomicInteger(0)
        val coordinator = KeyResyncCoordinator(
            refreshPeerKey = { refreshCalls.incrementAndGet(); newKey },
            previousKeyProvider = { oldKey },
            onUpdate = { },
            clock = { now }
        )

        assertTrue(coordinator.onDecryptFailure("NX-VIKRAM") is KeyResyncOutcome.Healed)
        now += 5_000L
        assertEquals(KeyResyncOutcome.SuppressedByCooldown, coordinator.onDecryptFailure("NX-VIKRAM"))
        assertEquals(1, refreshCalls.get())

        // After the cooldown elapses another attempt is allowed.
        now += KeyResyncPolicy.COOLDOWN_MS
        assertTrue(coordinator.onDecryptFailure("NX-VIKRAM") is KeyResyncOutcome.Healed)
        assertEquals(2, refreshCalls.get())
    }

    @Test
    fun remoteKeyResyncRequest_refreshesOurOutboundSession() = runBlocking {
        val notices = CopyOnWriteArrayList<SafetyNumberUpdate>()
        val coordinator = KeyResyncCoordinator(
            refreshPeerKey = { newKey },
            previousKeyProvider = { oldKey },
            onUpdate = { notices.add(it) }
        )

        val outcome = coordinator.onRemoteResyncRequest("NX-VIKRAM")

        assertTrue(outcome is KeyResyncOutcome.Healed)
        assertEquals(1, notices.size)
        assertEquals(KeyResyncCoordinator.REASON_PEER_RESYNC, notices[0].reason)
        assertEquals(KeyResyncCoordinator.ACTION_KEY_RESYNC, "KEY_RESYNC")
    }
}
