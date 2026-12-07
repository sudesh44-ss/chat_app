package com.nexa.app.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

enum class ActivityCategory {
    REQUESTS,
    GROUPS,
    PRIVACY_GHOST,
    FILES_SECURITY,
    CALLS
}

enum class ActivitySubType {
    INCOMING_REQUEST,
    OUTGOING_REQUEST,
    FOLLOW_CREATED,
    FOLLOW_REQUEST_RECEIVED,
    FOLLOW_REQUEST_ACCEPTED,
    CONNECTION_ACCEPTED,
    GROUP_INVITE,
    GROUP_ADDED,
    ADMIN_UPDATE,
    HISTORY_SYNC,
    GHOST_SCREENSHOT,
    NORMAL_SCREENSHOT,
    VISIBILITY_GRANT,
    FILE_TRANSFER,
    SECURITY_SCAN,
    SECURITY_WARNING,
    MISSED_CALL
}

enum class ActivityActionState {
    PENDING,
    ACCEPTED,
    DECLINED,
    CANCELLED,
    NONE
}

@Entity(
    tableName = "activity_notifications",
    indices = [
        Index(value = ["category"]),
        Index(value = ["created_at"]),
        Index(value = ["is_read"]),
        Index(value = ["peer_nx_id"])
    ]
)
data class ActivityNotificationEntity(
    @PrimaryKey
    val id: String,
    val category: ActivityCategory,
    @ColumnInfo(name = "sub_type")
    val subType: ActivitySubType,
    @ColumnInfo(name = "peer_nx_id")
    val peerNxId: String? = null,
    @ColumnInfo(name = "group_id")
    val groupId: String? = null,
    val title: String,
    val body: String,
    @ColumnInfo(name = "metadata_json")
    val metadataJson: String? = null,
    @ColumnInfo(name = "is_read")
    val isRead: Boolean = false,
    @ColumnInfo(name = "action_state")
    val actionState: ActivityActionState = ActivityActionState.NONE,
    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis()
)
