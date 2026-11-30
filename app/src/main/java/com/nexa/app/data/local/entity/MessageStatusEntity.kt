package com.nexa.app.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Tracks individual per-member delivery and read receipts for group messages.
 */
@Entity(
    tableName = "message_status_receipts",
    indices = [
        Index(value = ["messageId", "userNxId"], unique = true),
        Index(value = ["messageId"]),
        Index(value = ["userNxId"])
    ]
)
data class MessageStatusEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val messageId: String,
    val userNxId: String,
    val deliveredAt: Long? = null,
    val readAt: Long? = null
)
