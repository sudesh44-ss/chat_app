package com.nexa.app.data.repository

import com.nexa.app.core.security.SecureStorage
import com.nexa.app.data.local.dao.ActivityNotificationDao
import com.nexa.app.data.local.dao.FollowDao
import com.nexa.app.data.local.entity.ActivityActionState
import com.nexa.app.data.local.entity.ActivityCategory
import com.nexa.app.data.local.entity.ActivityNotificationEntity
import com.nexa.app.data.local.entity.ActivitySubType
import com.nexa.app.data.local.entity.FollowEdgeStatus
import com.nexa.app.data.local.entity.UserFollowEntity
import com.nexa.app.data.local.entity.UserFollowStatsEntity
import com.nexa.app.data.local.preferences.ChatPrivacyPrefs
import com.nexa.app.data.local.preferences.FollowDiscoveryPolicy
import com.nexa.app.data.remote.api.FollowApiService
import com.nexa.app.data.remote.api.FollowApiServiceImpl
import com.nexa.app.data.remote.dto.FollowStatsDto
import com.nexa.app.data.remote.dto.FollowUserProfileDto
import com.nexa.app.domain.repository.FollowRepository
import com.nexa.app.domain.repository.PeerFollowSummary
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import org.json.JSONObject

class FollowRepositoryImpl(
    private val followDao: FollowDao,
    private val secureStorage: SecureStorage,
    private val chatPrivacyPrefs: ChatPrivacyPrefs,
    private val followApiService: FollowApiService = FollowApiServiceImpl(),
    private val activityNotificationDao: ActivityNotificationDao? = null,
    private val myNxIdProvider: () -> String? = { secureStorage.getActiveNxId() },
    private val sessionTokenProvider: () -> String? = { secureStorage.getSessionToken() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : FollowRepository {

    private fun resolveMyNxId(): String = myNxIdProvider()?.trim().orEmpty()

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeActiveFollowingIds(): Flow<List<String>> {
        val myNxId = resolveMyNxId()
        return if (myNxId.isBlank()) {
            flowOf(emptyList())
        } else {
            followDao.observeActiveFollowingIds(myNxId).flowOn(ioDispatcher)
        }
    }

    override fun observeFollowSummary(targetNxId: String): Flow<PeerFollowSummary> {
        val myNxId = resolveMyNxId()
        if (targetNxId.isBlank()) {
            return flowOf(PeerFollowSummary(targetNxId = targetNxId))
        }
        val isSelf = myNxId.equals(targetNxId, ignoreCase = true)
        val outgoingFlow = if (myNxId.isBlank() || isSelf) flowOf(null) else followDao.observeFollowEdge(myNxId, targetNxId)
        val incomingFlow = if (myNxId.isBlank() || isSelf) flowOf(null) else followDao.observeFollowEdge(targetNxId, myNxId)

        return combine(
            followDao.observeStats(targetNxId),
            followDao.observeFollowersCount(targetNxId),
            followDao.observeFollowingCount(targetNxId),
            outgoingFlow,
            incomingFlow
        ) { cachedStats, localFollowers, localFollowing, outgoingEdge, incomingEdge ->
            val outStatus = outgoingEdge?.status ?: FollowEdgeStatus.NONE
            val isFollowing = outStatus == FollowEdgeStatus.ACTIVE
            val isFollowedBy = incomingEdge?.status == FollowEdgeStatus.ACTIVE
            val followersCount = maxOf(cachedStats?.followersCount ?: 0, localFollowers)
            val followingCount = maxOf(cachedStats?.followingCount ?: 0, localFollowing)
            PeerFollowSummary(
                targetNxId = targetNxId,
                followersCount = followersCount,
                followingCount = followingCount,
                isFollowing = isFollowing,
                isFollowedBy = isFollowedBy,
                isMutual = isFollowing && isFollowedBy,
                followStatus = outStatus,
                targetPolicy = FollowDiscoveryPolicy.fromApi(cachedStats?.targetPolicy)
            )
        }.flowOn(ioDispatcher)
    }

    override suspend fun isMutualFollow(peerNxId: String): Boolean = withContext(ioDispatcher) {
        val myNxId = resolveMyNxId()
        if (myNxId.isBlank() || peerNxId.isBlank() || myNxId.equals(peerNxId, ignoreCase = true)) {
            return@withContext false
        }
        followDao.isMutualFollow(myNxId, peerNxId)
    }

    override suspend fun refreshFollowStats(targetNxId: String): Result<FollowStatsDto> = withContext(ioDispatcher) {
        val myNxId = resolveMyNxId()
        val token = sessionTokenProvider()?.trim().orEmpty()
        if (token.isBlank()) {
            return@withContext Result.failure(IllegalStateException("No authenticated session"))
        }
        followApiService.getFollowStats(token, targetNxId).onSuccess { stats ->
            persistStatsAndEdges(myNxId, stats, null, null)
        }
    }

    override suspend fun followUser(
        targetNxId: String,
        displayName: String?,
        avatarUrl: String?
    ): Result<FollowStatsDto> = withContext(ioDispatcher) {
        val myNxId = resolveMyNxId()
        if (myNxId.isBlank()) {
            return@withContext Result.failure(IllegalStateException("No active NX-ID"))
        }
        if (myNxId.equals(targetNxId, ignoreCase = true)) {
            return@withContext Result.failure(IllegalArgumentException("Cannot follow self"))
        }
        val token = sessionTokenProvider()?.trim().orEmpty()
        if (token.isBlank()) {
            return@withContext Result.failure(IllegalStateException("No authenticated session"))
        }
        followApiService.followUser(token, targetNxId).map { action ->
            persistStatsAndEdges(myNxId, action.stats, displayName, avatarUrl)
            if (action.stats.followStatus == FollowEdgeStatus.PENDING_APPROVAL) {
                val targetName = displayName?.takeIf { it.isNotBlank() } ?: targetNxId
                insertFollowActivityIfMissing(
                    id = "follow_out_$targetNxId",
                    subType = ActivitySubType.OUTGOING_REQUEST,
                    peerNxId = targetNxId,
                    title = "Follow request sent to $targetName",
                    body = "Waiting for approval · Tap to view profile",
                    actionState = ActivityActionState.PENDING,
                    createdAt = System.currentTimeMillis()
                )
            }
            action.stats
        }
    }

    override suspend fun unfollowUser(targetNxId: String): Result<FollowStatsDto> = withContext(ioDispatcher) {
        val myNxId = resolveMyNxId()
        val token = sessionTokenProvider()?.trim().orEmpty()
        if (token.isBlank()) {
            return@withContext Result.failure(IllegalStateException("No authenticated session"))
        }
        followApiService.unfollowUser(token, targetNxId).onSuccess { stats ->
            if (myNxId.isNotBlank()) {
                followDao.deleteFollow(myNxId, targetNxId)
                refreshLocalAccountFollowingCount(myNxId)
            }
            followDao.upsertStats(
                UserFollowStatsEntity(
                    nxId = targetNxId,
                    followersCount = stats.followersCount,
                    followingCount = stats.followingCount,
                    targetPolicy = stats.targetPolicy,
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
    }

    override suspend fun fetchFollowers(targetNxId: String): Result<List<FollowUserProfileDto>> = withContext(ioDispatcher) {
        val token = sessionTokenProvider()?.trim().orEmpty()
        if (token.isBlank()) {
            return@withContext Result.failure(IllegalStateException("No authenticated session"))
        }
        val myNxId = resolveMyNxId()
        followApiService.listFollowers(token, targetNxId).onSuccess { list ->
            val now = System.currentTimeMillis()
            val edges = list.map { user ->
                UserFollowEntity(
                    followerNxId = user.nxId,
                    followingNxId = targetNxId,
                    status = FollowEdgeStatus.ACTIVE,
                    displayName = user.displayName,
                    avatarUrl = user.avatarUrl,
                    createdAt = user.createdAt.takeIf { it > 0 } ?: now,
                    updatedAt = now
                )
            }
            followDao.clearActiveFollowersFor(targetNxId)
            if (edges.isNotEmpty()) followDao.upsertFollows(edges)
            if (myNxId.isNotBlank() && targetNxId.equals(myNxId, ignoreCase = true)) {
                syncViewerMutualEdges(myNxId, list, now)
            }
            val existing = followDao.getStats(targetNxId)
            followDao.upsertStats(
                UserFollowStatsEntity(
                    nxId = targetNxId,
                    followersCount = list.size,
                    followingCount = existing?.followingCount ?: followDao.getFollowingCount(targetNxId),
                    targetPolicy = existing?.targetPolicy ?: FollowDiscoveryPolicy.EVERYONE.apiValue,
                    updatedAt = now
                )
            )
        }
    }

    override suspend fun fetchFollowing(targetNxId: String): Result<List<FollowUserProfileDto>> = withContext(ioDispatcher) {
        val token = sessionTokenProvider()?.trim().orEmpty()
        if (token.isBlank()) {
            return@withContext Result.failure(IllegalStateException("No authenticated session"))
        }
        val myNxId = resolveMyNxId()
        followApiService.listFollowing(token, targetNxId).onSuccess { list ->
            val now = System.currentTimeMillis()
            val edges = list.map { user ->
                UserFollowEntity(
                    followerNxId = targetNxId,
                    followingNxId = user.nxId,
                    status = FollowEdgeStatus.ACTIVE,
                    displayName = user.displayName,
                    avatarUrl = user.avatarUrl,
                    createdAt = user.createdAt.takeIf { it > 0 } ?: now,
                    updatedAt = now
                )
            }
            followDao.clearActiveFollowingFor(targetNxId)
            if (edges.isNotEmpty()) followDao.upsertFollows(edges)
            if (myNxId.isNotBlank() && targetNxId.equals(myNxId, ignoreCase = true)) {
                syncViewerMutualEdges(myNxId, list, now)
            }
            val existing = followDao.getStats(targetNxId)
            followDao.upsertStats(
                UserFollowStatsEntity(
                    nxId = targetNxId,
                    followersCount = existing?.followersCount ?: followDao.getFollowersCount(targetNxId),
                    followingCount = list.size,
                    targetPolicy = existing?.targetPolicy ?: FollowDiscoveryPolicy.EVERYONE.apiValue,
                    updatedAt = now
                )
            )
        }
    }

    override suspend fun syncIncomingFollowRequests(): Result<List<FollowUserProfileDto>> = withContext(ioDispatcher) {
        val myNxId = resolveMyNxId()
        val token = sessionTokenProvider()?.trim().orEmpty()
        if (myNxId.isBlank() || token.isBlank()) {
            return@withContext Result.failure(IllegalStateException("No authenticated session"))
        }
        followApiService.listIncomingRequests(token).onSuccess { requests ->
            val now = System.currentTimeMillis()
            for (req in requests) {
                followDao.upsertFollow(
                    UserFollowEntity(
                        followerNxId = req.nxId,
                        followingNxId = myNxId,
                        status = FollowEdgeStatus.PENDING_APPROVAL,
                        displayName = req.displayName,
                        avatarUrl = req.avatarUrl,
                        createdAt = req.createdAt.takeIf { it > 0 } ?: now,
                        updatedAt = now
                    )
                )
                insertFollowActivityIfMissing(
                    id = "follow_req_${req.nxId}",
                    subType = ActivitySubType.FOLLOW_REQUEST_RECEIVED,
                    peerNxId = req.nxId,
                    title = "${req.displayName} requested to follow you",
                    body = "Accept to let them see your follower updates, or decline.",
                    actionState = ActivityActionState.PENDING,
                    createdAt = req.createdAt.takeIf { it > 0 } ?: now
                )
            }
        }
    }

    override suspend fun acceptFollowRequest(followerNxId: String): Result<FollowStatsDto> = withContext(ioDispatcher) {
        val myNxId = resolveMyNxId()
        val token = sessionTokenProvider()?.trim().orEmpty()
        if (myNxId.isBlank() || token.isBlank()) {
            return@withContext Result.failure(IllegalStateException("No authenticated session"))
        }
        followApiService.acceptFollowRequest(token, followerNxId).onSuccess {
            val now = System.currentTimeMillis()
            val existing = followDao.getFollowEdge(followerNxId, myNxId)
            followDao.upsertFollow(
                UserFollowEntity(
                    followerNxId = followerNxId,
                    followingNxId = myNxId,
                    status = FollowEdgeStatus.ACTIVE,
                    displayName = existing?.displayName ?: followerNxId,
                    avatarUrl = existing?.avatarUrl,
                    createdAt = existing?.createdAt ?: now,
                    updatedAt = now
                )
            )
            activityNotificationDao?.updateActionState("follow_req_$followerNxId", ActivityActionState.ACCEPTED)
            refreshFollowStats(myNxId)
        }
    }

    override suspend fun rejectFollowRequest(followerNxId: String): Result<Unit> = withContext(ioDispatcher) {
        val myNxId = resolveMyNxId()
        val token = sessionTokenProvider()?.trim().orEmpty()
        if (myNxId.isBlank() || token.isBlank()) {
            return@withContext Result.failure(IllegalStateException("No authenticated session"))
        }
        followApiService.rejectFollowRequest(token, followerNxId).map {
            followDao.deleteFollow(followerNxId, myNxId)
            activityNotificationDao?.updateActionState("follow_req_$followerNxId", ActivityActionState.DECLINED)
            Unit
        }
    }

    override suspend fun syncMyFollowGraph(): Result<Unit> = withContext(ioDispatcher) {
        val myNxId = resolveMyNxId()
        if (myNxId.isBlank()) return@withContext Result.failure(IllegalStateException("No active NX-ID"))
        refreshFollowStats(myNxId)
        fetchFollowers(myNxId)
        fetchFollowing(myNxId)
        syncIncomingFollowRequests()
        Result.success(Unit)
    }

    override suspend fun updateMyFollowPolicy(policy: FollowDiscoveryPolicy): Result<FollowDiscoveryPolicy> = withContext(ioDispatcher) {
        chatPrivacyPrefs.followDiscoveryPolicy = policy
        val token = sessionTokenProvider()?.trim().orEmpty()
        if (token.isBlank()) {
            return@withContext Result.success(policy)
        }
        followApiService.setFollowPolicy(token, policy)
    }

    override suspend fun syncMyFollowPolicy(): Result<FollowDiscoveryPolicy> = withContext(ioDispatcher) {
        val token = sessionTokenProvider()?.trim().orEmpty()
        if (token.isBlank()) return@withContext Result.success(chatPrivacyPrefs.followDiscoveryPolicy)
        followApiService.getFollowPolicy(token).onSuccess { policy ->
            chatPrivacyPrefs.followDiscoveryPolicy = policy
        }
    }

    override suspend fun handleRealtimeFollowEvent(eventType: String, payloadJson: String): Boolean = withContext(ioDispatcher) {
        if (eventType != "FOLLOW_CREATED" &&
            eventType != "FOLLOW_REQUEST_RECEIVED" &&
            eventType != "FOLLOW_REQUEST_ACCEPTED" &&
            eventType != "FOLLOW_REMOVED"
        ) {
            return@withContext false
        }
        val myNxId = resolveMyNxId()
        if (myNxId.isBlank()) return@withContext true

        val json = runCatching { JSONObject(payloadJson) }.getOrNull() ?: return@withContext true
        val now = json.optLong("created_at", System.currentTimeMillis()).takeIf { it > 0 } ?: System.currentTimeMillis()
        val displayName = json.optString("display_name").ifBlank { null }
        val avatarUrl = json.optString("avatar_url").ifBlank { null }
        val isMutual = json.optBoolean("is_mutual", false)

        when (eventType) {
            "FOLLOW_CREATED" -> {
                val followerNxId = json.optString("follower_nx_id").trim()
                if (followerNxId.isNotBlank()) {
                    val name = displayName ?: followerNxId
                    followDao.upsertFollow(
                        UserFollowEntity(
                            followerNxId = followerNxId,
                            followingNxId = myNxId,
                            status = FollowEdgeStatus.ACTIVE,
                            displayName = name,
                            avatarUrl = avatarUrl,
                            createdAt = now,
                            updatedAt = now
                        )
                    )
                    insertFollowActivityIfMissing(
                        id = "follow_created_${followerNxId}_$now",
                        subType = ActivitySubType.FOLLOW_CREATED,
                        peerNxId = followerNxId,
                        title = "$name started following you",
                        body = if (isMutual) "Mutual follow active — direct E2EE chat is unlocked." else "Follow back to unlock direct E2EE chat and mutual Status updates.",
                        actionState = ActivityActionState.NONE,
                        createdAt = now
                    )
                    runCatching { refreshFollowStats(myNxId) }
                }
            }
            "FOLLOW_REQUEST_RECEIVED" -> {
                val followerNxId = json.optString("follower_nx_id").trim()
                if (followerNxId.isNotBlank()) {
                    val name = displayName ?: followerNxId
                    followDao.upsertFollow(
                        UserFollowEntity(
                            followerNxId = followerNxId,
                            followingNxId = myNxId,
                            status = FollowEdgeStatus.PENDING_APPROVAL,
                            displayName = name,
                            avatarUrl = avatarUrl,
                            createdAt = now,
                            updatedAt = now
                        )
                    )
                    insertFollowActivityIfMissing(
                        id = "follow_req_$followerNxId",
                        subType = ActivitySubType.FOLLOW_REQUEST_RECEIVED,
                        peerNxId = followerNxId,
                        title = "$name requested to follow you",
                        body = "Approve or decline this follow request.",
                        actionState = ActivityActionState.PENDING,
                        createdAt = now
                    )
                }
            }
            "FOLLOW_REQUEST_ACCEPTED" -> {
                val followingNxId = json.optString("following_nx_id").trim()
                if (followingNxId.isNotBlank()) {
                    val name = displayName ?: followingNxId
                    followDao.upsertFollow(
                        UserFollowEntity(
                            followerNxId = myNxId,
                            followingNxId = followingNxId,
                            status = FollowEdgeStatus.ACTIVE,
                            displayName = name,
                            avatarUrl = avatarUrl,
                            createdAt = now,
                            updatedAt = now
                        )
                    )
                    insertFollowActivityIfMissing(
                        id = "follow_accepted_${followingNxId}_$now",
                        subType = ActivitySubType.FOLLOW_REQUEST_ACCEPTED,
                        peerNxId = followingNxId,
                        title = "$name approved your follow request",
                        body = if (isMutual) "You are now Mutual followers. Direct E2EE chat unlocked." else "You can now see their Status updates.",
                        actionState = ActivityActionState.ACCEPTED,
                        createdAt = now
                    )
                    runCatching { refreshFollowStats(followingNxId) }
                }
            }
            "FOLLOW_REMOVED" -> {
                val followerNxId = json.optString("follower_nx_id").trim()
                if (followerNxId.isNotBlank()) {
                    followDao.deleteFollow(followerNxId, myNxId)
                    runCatching { refreshFollowStats(myNxId) }
                }
            }
        }
        true
    }

    private suspend fun persistStatsAndEdges(
        myNxId: String,
        stats: FollowStatsDto,
        displayName: String?,
        avatarUrl: String?
    ) {
        val now = System.currentTimeMillis()
        followDao.upsertStats(
            UserFollowStatsEntity(
                nxId = stats.nxId,
                followersCount = stats.followersCount,
                followingCount = stats.followingCount,
                targetPolicy = stats.targetPolicy,
                updatedAt = now
            )
        )
        if (myNxId.isBlank() || myNxId.equals(stats.nxId, ignoreCase = true)) return

        if (stats.followStatus == FollowEdgeStatus.ACTIVE || stats.followStatus == FollowEdgeStatus.PENDING_APPROVAL) {
            val prev = followDao.getFollowEdge(myNxId, stats.nxId)
            followDao.upsertFollow(
                UserFollowEntity(
                    followerNxId = myNxId,
                    followingNxId = stats.nxId,
                    status = stats.followStatus,
                    displayName = displayName ?: prev?.displayName,
                    avatarUrl = avatarUrl ?: prev?.avatarUrl,
                    createdAt = prev?.createdAt ?: now,
                    updatedAt = now
                )
            )
        } else {
            followDao.deleteFollow(myNxId, stats.nxId)
        }

        if (stats.isFollowedBy) {
            val prevRev = followDao.getFollowEdge(stats.nxId, myNxId)
            followDao.upsertFollow(
                UserFollowEntity(
                    followerNxId = stats.nxId,
                    followingNxId = myNxId,
                    status = FollowEdgeStatus.ACTIVE,
                    displayName = displayName ?: prevRev?.displayName,
                    avatarUrl = avatarUrl ?: prevRev?.avatarUrl,
                    createdAt = prevRev?.createdAt ?: now,
                    updatedAt = now
                )
            )
        } else {
            val prevRev = followDao.getFollowEdge(stats.nxId, myNxId)
            if (prevRev != null && prevRev.status == FollowEdgeStatus.ACTIVE) {
                followDao.deleteFollow(stats.nxId, myNxId)
            }
        }
        refreshLocalAccountFollowingCount(myNxId)
    }

    private suspend fun syncViewerMutualEdges(myNxId: String, list: List<FollowUserProfileDto>, now: Long) {
        for (item in list) {
            if (item.followsMe) {
                followDao.upsertFollow(
                    UserFollowEntity(
                        followerNxId = item.nxId,
                        followingNxId = myNxId,
                        status = FollowEdgeStatus.ACTIVE,
                        displayName = item.displayName,
                        avatarUrl = item.avatarUrl,
                        createdAt = item.createdAt.takeIf { it > 0 } ?: now,
                        updatedAt = now
                    )
                )
            }
            if (item.isFollowedByMe) {
                followDao.upsertFollow(
                    UserFollowEntity(
                        followerNxId = myNxId,
                        followingNxId = item.nxId,
                        status = FollowEdgeStatus.ACTIVE,
                        displayName = item.displayName,
                        avatarUrl = item.avatarUrl,
                        createdAt = item.createdAt.takeIf { it > 0 } ?: now,
                        updatedAt = now
                    )
                )
            }
        }
    }

    private suspend fun refreshLocalAccountFollowingCount(myNxId: String) {
        val current = followDao.getStats(myNxId) ?: return
        followDao.upsertStats(
            current.copy(
                followersCount = followDao.getFollowersCount(myNxId),
                followingCount = followDao.getFollowingCount(myNxId),
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    private suspend fun insertFollowActivityIfMissing(
        id: String,
        subType: ActivitySubType,
        peerNxId: String,
        title: String,
        body: String,
        actionState: ActivityActionState,
        createdAt: Long
    ) {
        val dao = activityNotificationDao ?: return
        val existing = dao.getById(id)
        if (existing != null && existing.actionState != ActivityActionState.PENDING && actionState == ActivityActionState.PENDING) {
            return
        }
        dao.insertNotification(
            ActivityNotificationEntity(
                id = id,
                category = ActivityCategory.REQUESTS,
                subType = subType,
                peerNxId = peerNxId,
                title = title,
                body = body,
                isRead = false,
                actionState = existing?.takeIf { it.actionState != ActivityActionState.PENDING }?.actionState ?: actionState,
                createdAt = existing?.createdAt ?: createdAt
            )
        )
    }
}
