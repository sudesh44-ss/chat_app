package com.nexa.app.data.local.entity

import androidx.room.Entity

/**
 * Tracks causal FIFO sequence cursors per (conversationId, peerNxId).
 * - peerNxId = PEER_OUTGOING ("__OUTGOING__"): tracks last monotonically assigned outgoing clientSeq and lastMessageId.
 * - peerNxId = <senderNxId>: tracks lastCommittedIncomingSeq and lastMessageId committed into the UI timeline.
 */
@Entity(
    tableName = "chat_sequence_state",
    primaryKeys = ["conversationId", "peerNxId"]
)
data class ConversationSequenceEntity(
    val conversationId: String,
    val peerNxId: String,
    val lastSeq: Long = 0L,
    val lastMessageId: String? = null,
    val updatedAt: Long = System.currentTimeMillis()
) {
    companion object {
        const val PEER_OUTGOING = "__OUTGOING__"
    }
}

/**
 * Durable receiver-side holdback buffer for out-of-order packets (clientSeq > lastCommittedIncomingSeq + 1).
 * Never surfaced directly to the chat UI until all preceding causal sequences arrive or time out safely.
 */
@Entity(
    tableName = "reorder_buffer",
    primaryKeys = ["conversationId", "senderNxId", "clientSeq"]
)
data class ReorderBufferEntity(
    val conversationId: String,
    val senderNxId: String,
    val clientSeq: Long,
    val packetId: String,
    val prevMessageId: String? = null,
    val itemType: String, // "MESSAGE" or "TRANSFER"
    val payloadJson: String,
    val receivedAt: Long = System.currentTimeMillis()
) {
    companion object {
        const val TYPE_MESSAGE = "MESSAGE"
        const val TYPE_TRANSFER = "TRANSFER"
    }
}
