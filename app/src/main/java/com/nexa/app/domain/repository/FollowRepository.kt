package com.nexa.app.domain.repository

import com.nexa.app.data.local.entity.FollowEdgeStatus
import com.nexa.app.data.local.preferences.FollowDiscoveryPolicy
import com.nexa.app.data.remote.dto.FollowStatsDto
import com.nexa.app.data.remote.dto.FollowUserProfileDto
import kotlinx.coroutines.flow.Flow

enum class FollowRelationshipState {
    NOT_FOLLOWING,
    PENDING_APPROVAL,
    FOLLOWING,
    MUTUAL
}

data class PeerFollowSummary(
    val targetNxId: String,
    val followersCount: Int = 0,
    val followingCount: Int = 0,
    val isFollowing: Boolean = false,
    val isFollowedBy: Boolean = false,
    val isMutual: Boolean = false,
    val followStatus: String = FollowEdgeStatus.NONE,
    val targetPolicy: FollowDiscoveryPolicy = FollowDiscoveryPolicy.EVERYONE
) {
    val state: FollowRelationshipState
        get() = when {
            isMutual -> FollowRelationshipState.MUTUAL
            followStatus == FollowEdgeStatus.PENDING_APPROVAL -> FollowRelationshipState.PENDING_APPROVAL
            isFollowing || followStatus == FollowEdgeStatus.ACTIVE -> FollowRelationshipState.FOLLOWING
            else -> FollowRelationshipState.NOT_FOLLOWING
        }
}

interface FollowRepository {
    fun observeFollowSummary(targetNxId: String): Flow<PeerFollowSummary>
    fun observeActiveFollowingIds(): Flow<List<String>>
    suspend fun isMutualFollow(peerNxId: String): Boolean
    suspend fun refreshFollowStats(targetNxId: String): Result<FollowStatsDto>
    suspend fun followUser(
        targetNxId: String,
        displayName: String? = null,
        avatarUrl: String? = null
    ): Result<FollowStatsDto>
    suspend fun unfollowUser(targetNxId: String): Result<FollowStatsDto>
    suspend fun fetchFollowers(targetNxId: String): Result<List<FollowUserProfileDto>>
    suspend fun fetchFollowing(targetNxId: String): Result<List<FollowUserProfileDto>>
    suspend fun syncIncomingFollowRequests(): Result<List<FollowUserProfileDto>>
    suspend fun acceptFollowRequest(followerNxId: String): Result<FollowStatsDto>
    suspend fun rejectFollowRequest(followerNxId: String): Result<Unit>
    suspend fun syncMyFollowGraph(): Result<Unit>
    suspend fun updateMyFollowPolicy(policy: FollowDiscoveryPolicy): Result<FollowDiscoveryPolicy>
    suspend fun syncMyFollowPolicy(): Result<FollowDiscoveryPolicy>
    suspend fun handleRealtimeFollowEvent(eventType: String, payloadJson: String): Boolean
}
