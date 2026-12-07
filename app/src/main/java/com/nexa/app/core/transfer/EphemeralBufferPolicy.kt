package com.nexa.app.core.transfer

/**
 * Zero-Wait Async File Delivery policy.
 *
 * 1. Recipient online  -> direct E2EE WebRTC P2P DataChannel (0 cloud bytes).
 * 2. Recipient offline -> sender uploads only ciphertext to the self-destructing ephemeral buffer
 *    (Cloudflare R2 signed URL, or the Go backend's in-RAM ephemeral store) and immediately gets a
 *    `✓` (Sent) tick, so the sender never waits and may go offline right away.
 * 3. Recipient downloads only on explicit tap (no auto-download, 0 MB of device storage before that).
 * 4. The blob is deleted the moment the download is verified, and hard-expires after [TTL_MS] (20 days)
 *    if it is never downloaded, so storage never accumulates even at 5M+ users.
 * 5. After expiry a late tap silently pulls the file from the sender's local vault over WebRTC P2P
 *    (`SILENT_P2P_PULL`), so the recipient never has to awkwardly ask for a re-send.
 */
object EphemeralBufferPolicy {

    /** Enables the ephemeral (20-day self-destruct) buffer for offline / NAT-failed recipients. */
    const val ENABLED: Boolean = true

    /**
     * Hard retention limit for an undownloaded ephemeral blob: 20 days (480h), so a recipient can
     * download weeks later without ever asking for a re-send.
     * R2 storage is ~₹1.25/GB/month with free egress, so even a multi-TB unread backlog stays negligible.
     */
    const val TTL_MS: Long = 20L * 24L * 60L * 60L * 1000L

    val REASON: String =
        "Ephemeral 20-day buffer: ciphertext only, deleted immediately on 100% verified download and auto-expired after 480 hours."

    fun expiresAt(nowMillis: Long = System.currentTimeMillis()): Long = nowMillis + TTL_MS

    fun isExpired(expiresAtMillis: Long, nowMillis: Long = System.currentTimeMillis()): Boolean =
        expiresAtMillis > 0L && nowMillis > expiresAtMillis

    /** Human-readable remaining retention, e.g. "23h". */
    fun remainingHours(expiresAtMillis: Long, nowMillis: Long = System.currentTimeMillis()): Long =
        ((expiresAtMillis - nowMillis) / 3_600_000L).coerceAtLeast(0L)
}
