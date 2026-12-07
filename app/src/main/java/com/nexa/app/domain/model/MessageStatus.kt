package com.nexa.app.domain.model

enum class MessageStatus {
    // Canonical Delivery State Machine:
    CREATED,    // Clock icon: message created in local outbox
    QUEUED,     // Single check: accepted into Cloud Gateway queue
    RELAYED,    // Intermediate relay custody or hop forward (distinct from DELIVERED)
    DELIVERED,  // Double check: acknowledged by final recipient device
    READ,       // Cyan double check: recipient opened conversation
    FAILED,     // Exclamation: permanent failure or rejected
    EXPIRED,    // Message TTL expired before delivery

    // Legacy Compatibility Aliases:
    PENDING,             // Alias for CREATED
    PENDING_ACCEPTANCE,  // Clock icon: queued locally awaiting peer connection acceptance
    SENT,                // Alias for QUEUED
    SEEN;                // Alias for READ

    companion object {
        /**
         * Monotonic progression rank for the 4 visible delivery states:
         * 1 = Clock (CREATED / PENDING / QUEUED)
         * 2 = Single grey tick (SENT / RELAYED)
         * 3 = Double grey tick (DELIVERED)
         * 4 = Double blue tick (READ / SEEN)
         * 0 = Terminal error/unknown (FAILED / EXPIRED)
         */
        fun monotonicRank(status: MessageStatus): Int = when (status) {
            CREATED, PENDING, QUEUED, PENDING_ACCEPTANCE -> 1
            SENT, RELAYED -> 2
            DELIVERED -> 3
            READ, SEEN -> 4
            FAILED, EXPIRED -> 0
        }

        fun monotonicRank(statusName: String): Int {
            return when (statusName.uppercase()) {
                "PREPARING" -> 0
                "CREATED", "PENDING", "QUEUED", "PENDING_ACCEPTANCE", "QUEUED_OFFLINE", "CONNECTING", "TRANSFERRING" -> 1
                "SENT", "RELAYED", "COMPLETED" -> 2
                "DELIVERED" -> 3
                "READ", "SEEN" -> 4
                else -> 0
            }
        }

        fun canAdvance(current: MessageStatus, candidate: MessageStatus): Boolean {
            val candidateRank = monotonicRank(candidate)
            if (candidateRank <= 0) return false
            return candidateRank > monotonicRank(current)
        }
    }
}
