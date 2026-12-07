package com.nexa.app.core.security

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

sealed class KeyResyncOutcome {
    /** Peer key changed; a new bilateral session was initialised (fingerprint is the new safety number). */
    data class Healed(val peerNxId: String, val fingerprint: String) : KeyResyncOutcome()

    /** Refreshed key matched the stored key: the failure was corruption, not a key change. */
    data object UnchangedKey : KeyResyncOutcome()

    /** Server/prekey fetch returned nothing (offline or unknown peer). */
    data object Unavailable : KeyResyncOutcome()

    /** Rate limited by [KeyResyncPolicy]. */
    data object SuppressedByCooldown : KeyResyncOutcome()

    /** Unexpected failure while healing; caller keeps the "[Verification Failed]" state. */
    data class Failed(val error: String) : KeyResyncOutcome()
}

/**
 * Handles decrypt/MAC failures by refreshing the peer's identity key and healing the session.
 *
 * Flow:
 * 1. `ratchetDecrypt` returns null (Bad MAC / unknown key) ->
 * 2. fetch the peer's current prekey bundle (server-published X25519 identity key) ->
 * 3. if it differs, re-initialise the bilateral Double Ratchet session (done by the refresher) ->
 * 4. notify the peer that our session rotated (KEY_RESYNC signaling packet) and
 * 5. publish a "Safety number updated" notice with the new fingerprint.
 */
class KeyResyncCoordinator(
    private val refreshPeerKey: suspend (peerNxId: String) -> String?,
    private val previousKeyProvider: suspend (peerNxId: String) -> String? = { null },
    private val sendResyncSignal: suspend (peerNxId: String) -> Boolean = { false },
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val onUpdate: (SafetyNumberUpdate) -> Unit = { SafetyNumberEvents.emit(it) }
) {
    companion object {
        /** Signaling action (PACKET_SIGNALING) telling the peer our ratchet session was re-keyed. */
        const val ACTION_KEY_RESYNC = "KEY_RESYNC"
        const val REASON_DECRYPT_FAILED = "decryption_failed"
        const val REASON_PEER_RESYNC = "peer_key_resync"
    }

    private val attempts = ConcurrentHashMap<String, MutableList<Long>>()
    private val lock = Mutex()

    /** Called when an incoming packet from [peerNxId] failed MAC/ratchet verification. */
    suspend fun onDecryptFailure(peerNxId: String, previousKeyHex: String? = null): KeyResyncOutcome {
        if (peerNxId.isBlank()) return KeyResyncOutcome.Unavailable
        val now = clock()
        val history = attempts.computeIfAbsent(peerNxId) { mutableListOf() }
        val snapshot = synchronized(history) { history.toList() }
        if (!KeyResyncPolicy.shouldAttempt(snapshot, now)) {
            return KeyResyncOutcome.SuppressedByCooldown
        }
        synchronized(history) {
            history.add(now)
            history.removeAll { now - it >= KeyResyncPolicy.WINDOW_MS }
        }

        val baseline = previousKeyHex
            ?: runCatching { previousKeyProvider(peerNxId) }.getOrNull()
        val refreshed = runCatching { refreshPeerKey(peerNxId) }.getOrNull()
        if (refreshed.isNullOrBlank()) return KeyResyncOutcome.Unavailable
        if (!KeyResyncPolicy.didKeyChange(baseline, refreshed)) return KeyResyncOutcome.UnchangedKey

        val fingerprint = KeyResyncPolicy.fingerprint(refreshed)
        if (fingerprint.isBlank()) return KeyResyncOutcome.Failed("invalid_peer_key")

        runCatching { sendResyncSignal(peerNxId) }
        onUpdate(
            SafetyNumberUpdate(
                peerNxId = peerNxId,
                fingerprint = fingerprint,
                reason = REASON_DECRYPT_FAILED
            )
        )
        return KeyResyncOutcome.Healed(peerNxId, fingerprint)
    }

    /** Called when a peer tells us their session rotated, so our outbound ratchet refreshes too. */
    suspend fun onRemoteResyncRequest(peerNxId: String): KeyResyncOutcome = lock.withLock {
        if (peerNxId.isBlank()) return KeyResyncOutcome.Unavailable
        val baseline = runCatching { previousKeyProvider(peerNxId) }.getOrNull()
        val refreshed = runCatching { refreshPeerKey(peerNxId) }.getOrNull()
        if (refreshed.isNullOrBlank()) return KeyResyncOutcome.Unavailable
        if (!KeyResyncPolicy.didKeyChange(baseline, refreshed)) return KeyResyncOutcome.UnchangedKey

        val fingerprint = KeyResyncPolicy.fingerprint(refreshed)
        onUpdate(
            SafetyNumberUpdate(
                peerNxId = peerNxId,
                fingerprint = fingerprint,
                reason = REASON_PEER_RESYNC
            )
        )
        KeyResyncOutcome.Healed(peerNxId, fingerprint)
    }
}
