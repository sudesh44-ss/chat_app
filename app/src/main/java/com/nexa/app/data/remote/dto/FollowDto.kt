package com.nexa.app.data.remote.dto

import com.nexa.app.data.local.entity.FollowEdgeStatus
import com.nexa.app.data.local.preferences.FollowDiscoveryPolicy

data class FollowStatsDto(
    val nxId: String,
    val followersCount: Int = 0,
    val followingCount: Int = 0,
    val isFollowing: Boolean = false,
    val isFollowedBy: Boolean = false,
    val isMutual: Boolean = false,
    val followStatus: String = FollowEdgeStatus.NONE,
    val targetPolicy: String = FollowDiscoveryPolicy.EVERYONE.apiValue
)

data class FollowUserProfileDto(
    val nxId: String,
    val displayName: String,
    val avatarUrl: String? = null,
    val status: String = FollowEdgeStatus.ACTIVE,
    val isFollowedByMe: Boolean = false,
    val followsMe: Boolean = false,
    val isMutual: Boolean = false,
    val createdAt: Long = 0L
)

data class FollowActionResultDto(
    val status: String,
    val isMutual: Boolean = false,
    val stats: FollowStatsDto
)
