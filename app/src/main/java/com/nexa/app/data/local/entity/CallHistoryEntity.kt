package com.nexa.app.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

enum class CallDirection {
    INCOMING,
    OUTGOING
}

enum class CallHistoryStatus {
    COMPLETED,
    MISSED,
    REJECTED,
    BUSY,
    FAILED
}

@Entity(
    tableName = "call_history",
    indices = [
        Index(value = ["peerNxId"]),
        Index(value = ["timestamp"])
    ]
)
data class CallHistoryEntity(
    @PrimaryKey val callId: String,
    val peerNxId: String,
    val isVideo: Boolean,
    val direction: CallDirection,
    val status: CallHistoryStatus,
    val durationSeconds: Int,
    val timestamp: Long = System.currentTimeMillis(),
    val isSeenByUser: Boolean = false
)

typealias CallLogEntity = CallHistoryEntity
