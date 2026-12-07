package com.nexa.app.core.security

/**
 * #32 — "Delete for everyone" before the receiver read it.
 *
 * Revoking must reach the server buffer (R2 blob + offline mailbox), not just the sender's local DB.
 * If the receiver already fetched it, a revoke packet wipes their vault copy and leaves a tombstone.
 */
object MessageRevokePolicy {

    const val TOMBSTONE_TEXT = "This message was deleted"
    const val ACTION_REVOKE = "REVOKE_MESSAGE"

    data class Decision(
        /** Server-side R2 buffer / mailbox entry can be purged immediately. */
        val purgeServerCopy: Boolean,
        /** A revoke packet must be pushed to the receiver. */
        val notifyReceiver: Boolean,
        /** Receiver keeps only the tombstone, media bytes are wiped. */
        val wipeReceiverVault: Boolean,
        val tombstoneText: String
    )

    /**
     * @param uploadCompleted file bytes are already in the ephemeral R2 buffer
     * @param receiverAcknowledged receiver already pulled/reassembled the payload
     * @param hasAttachment message carries a file
     * @param withinRevokeWindow sender is still inside the allowed revoke window
     */
    fun decide(
        uploadCompleted: Boolean,
        receiverAcknowledged: Boolean,
        hasAttachment: Boolean,
        withinRevokeWindow: Boolean = true
    ): Decision {
        if (!withinRevokeWindow) {
            return Decision(
                purgeServerCopy = uploadCompleted,
                notifyReceiver = false,
                wipeReceiverVault = false,
                tombstoneText = TOMBSTONE_TEXT
            )
        }
        return Decision(
            purgeServerCopy = uploadCompleted,
            notifyReceiver = true,
            wipeReceiverVault = hasAttachment || receiverAcknowledged,
            tombstoneText = TOMBSTONE_TEXT
        )
    }

    /** Receiver-side rule: an incoming revoke always tombstones, and wipes media when present. */
    fun onIncomingRevoke(hasAttachment: Boolean): Decision = Decision(
        purgeServerCopy = false,
        notifyReceiver = false,
        wipeReceiverVault = hasAttachment,
        tombstoneText = TOMBSTONE_TEXT
    )
}
