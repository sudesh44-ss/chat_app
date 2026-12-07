package com.nexa.app.core.security

/**
 * Pure rules for the automatic E2EE key-resync handshake.
 *
 * When a peer reinstalls the app or moves to a new device, their X25519 identity key changes and
 * every message from them fails the Double Ratchet MAC check. Instead of showing
 * "[Verification Failed]" forever, NEXA refreshes the peer key from the server prekey bundle and
 * re-initialises the bilateral session — but rate-limited so a broken key can't cause a fetch storm.
 */
object KeyResyncPolicy {

    /** At most one resync attempt per peer per minute. */
    const val COOLDOWN_MS: Long = 60_000L

    /** Rolling window for the attempt budget. */
    const val WINDOW_MS: Long = 10 * 60_000L

    /** Cap on resync attempts per peer inside [WINDOW_MS]. */
    const val MAX_ATTEMPTS_PER_WINDOW: Int = 3

    fun shouldAttempt(attemptTimestamps: List<Long>, nowMillis: Long): Boolean {
        val recent = attemptTimestamps.filter { nowMillis - it < WINDOW_MS }
        if (recent.size >= MAX_ATTEMPTS_PER_WINDOW) return false
        val last = attemptTimestamps.maxOrNull() ?: return true
        return nowMillis - last >= COOLDOWN_MS
    }

    /** True when the freshly fetched 32-byte key differs from the stored one (or none was stored). */
    fun didKeyChange(previousKeyHex: String?, newKeyHex: String?): Boolean {
        val newKey = newKeyHex?.trim()?.lowercase().orEmpty()
        if (newKey.length != 64) return false
        val previous = previousKeyHex?.trim()?.lowercase().orEmpty()
        return previous != newKey
    }

    /** Safety-number style fingerprint, groups of 4 hex chars: "4892-0194-8831-2947". */
    fun fingerprint(keyHex: String?, groups: Int = 4): String {
        val clean = keyHex?.trim()?.lowercase().orEmpty().filter { it in "0123456789abcdef" }
        if (clean.isEmpty()) return ""
        return clean.take(groups * 4).chunked(4).joinToString("-").uppercase()
    }
}
