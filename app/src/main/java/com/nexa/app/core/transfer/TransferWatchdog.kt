package com.nexa.app.core.transfer

/**
 * Zero-byte stall watchdog for a single transfer attempt.
 *
 * A VPN toggle or IP change leaves the old TCP socket half-open: the OS keeps it "alive" while
 * zero bytes move, which is what produces a fake "Downloading…" spinner stuck at 45%.
 * This watchdog calls out that state within [stallThresholdMs] so the caller can abort the stale
 * socket and resume on the new interface instead of showing fake hope.
 */
class TransferWatchdog(
    private val stallThresholdMs: Long = DEFAULT_STALL_THRESHOLD_MS,
    private val nowMillis: () -> Long = { System.currentTimeMillis() }
) {
    companion object {
        /** 5-second rule: no bytes for this long means the socket is dead, not slow. */
        const val DEFAULT_STALL_THRESHOLD_MS: Long = 5_000L
    }

    private var lastProgressAtMillis: Long = nowMillis()
    private var lastObservedBytes: Long = -1L
    private var handoverRequested: Boolean = false
    private var finished: Boolean = false

    /** Records newly transferred bytes; only real progress resets the 5-second clock. */
    @Synchronized
    fun onBytes(transferredBytes: Long, atMillis: Long = nowMillis()) {
        if (transferredBytes != lastObservedBytes) {
            lastObservedBytes = transferredBytes
            lastProgressAtMillis = atMillis
        }
    }

    /** Called when the OS reports an IP/interface handover: abort immediately, don't wait 5s. */
    @Synchronized
    fun onNetworkHandover() {
        handoverRequested = true
    }

    @Synchronized
    fun onFinished() {
        finished = true
    }

    @Synchronized
    fun isStalled(atMillis: Long = nowMillis()): Boolean {
        if (finished) return false
        if (handoverRequested) return true
        return (atMillis - lastProgressAtMillis) >= stallThresholdMs
    }

    @Synchronized
    fun consumeHandover(): Boolean {
        val requested = handoverRequested
        handoverRequested = false
        return requested
    }
}
