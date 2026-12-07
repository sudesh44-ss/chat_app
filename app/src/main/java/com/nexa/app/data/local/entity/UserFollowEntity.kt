package com.nexa.app.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

object FollowEdgeStatus {
    const val NONE = "NONE"
    const val ACTIVE = "ACTIVE"
    const val PENDING_APPROVAL = "PENDING_APPROVAL"
}

@Entity(
    tableName = "user_follows",
    primaryKeys = ["follower_nx_id", "following_nx_id"],
    indices = [
        Index(value = ["follower_nx_id", "status"]),
        Index(value = ["following_nx_id", "status"])
    ]
)
data class UserFollowEntity(
    @ColumnInfo(name = "follower_nx_id")
    val followerNxId: String,
    @ColumnInfo(name = "following_nx_id")
    val followingNxId: String,
    val status: String = FollowEdgeStatus.ACTIVE,
    @ColumnInfo(name = "display_name")
    val displayName: String? = null,
    @ColumnInfo(name = "avatar_url")
    val avatarUrl: String? = null,
    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "user_follow_stats")
data class UserFollowStatsEntity(
    @PrimaryKey
    @ColumnInfo(name = "nx_id")
    val nxId: String,
    @ColumnInfo(name = "followers_count")
    val followersCount: Int = 0,
    @ColumnInfo(name = "following_count")
    val followingCount: Int = 0,
    @ColumnInfo(name = "target_policy")
    val targetPolicy: String = "EVERYONE",
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
)
