package com.nexa.app.core.security

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Emitted when a peer's identity key changed (reinstall / new device / key rotation) and the
 * local Double Ratchet session was healed by a key resync.
 */
data class SafetyNumberUpdate(
    val peerNxId: String,
    val fingerprint: String,
    val reason: String,
    val timestamp: Long = System.currentTimeMillis()
) {
    /** Chat bubble pill text, e.g. "Safety number updated · 4892-0194-8831-2947". */
    fun pillText(): String = "Safety number updated · $fingerprint"
}

/**
 * Process-wide bus so any UI surface can show the "Safety number updated" notice without
 * threading a repository reference through every ViewModel.
 */
object SafetyNumberEvents {
    private val _updates = MutableSharedFlow<SafetyNumberUpdate>(extraBufferCapacity = 16)
    val updates: SharedFlow<SafetyNumberUpdate> = _updates.asSharedFlow()

    fun emit(update: SafetyNumberUpdate) {
        _updates.tryEmit(update)
    }
}
