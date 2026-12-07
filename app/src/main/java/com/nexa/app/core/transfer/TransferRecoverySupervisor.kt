package com.nexa.app.core.transfer

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Wakes transfers that were left PAUSED / RECONNECTING by a VPN toggle or IP change as soon as the
 * OS reports validated internet on the new interface, so nothing stays stuck in "pending" forever.
 */
class TransferRecoverySupervisor(
    private val scanRecoverable: suspend () -> List<Long>,
    private val resumeTransfer: suspend (Long) -> Unit
) {
    private val mutex = Mutex()

    /**
     * Resumes every recoverable transfer in FIFO order (oldest first).
     * Returns the number of transfers that were woken.
     */
    suspend fun onValidatedNetwork(reason: String = "network_validated"): Int = mutex.withLock {
        val ids = runCatching { scanRecoverable() }.getOrDefault(emptyList())
        if (ids.isEmpty()) return@withLock 0
        var recovered = 0
        for (id in ids.sorted()) {
            runCatching { resumeTransfer(id) }
                .onSuccess { recovered++ }
        }
        recovered
    }
}
