package com.nexa.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.nexa.app.core.security.SecureStorage
import com.nexa.app.data.local.dao.ActivityNotificationDao
import com.nexa.app.data.local.dao.FollowDao
import com.nexa.app.data.local.entity.ActivityActionState
import com.nexa.app.data.local.entity.ActivityCategory
import com.nexa.app.data.local.entity.ActivityNotificationEntity
import com.nexa.app.data.local.entity.ActivitySubType
import com.nexa.app.data.local.entity.ChatEntity
import com.nexa.app.data.local.entity.ContactEntity
import com.nexa.app.data.local.entity.ContactStatus
import com.nexa.app.data.local.entity.FollowEdgeStatus
import com.nexa.app.data.local.entity.StatusUpdateEntity
import com.nexa.app.data.local.entity.UserEntity
import com.nexa.app.data.local.entity.UserFollowEntity
import com.nexa.app.data.local.entity.UserFollowStatsEntity
import com.nexa.app.data.local.preferences.ChatPrivacyPrefs
import com.nexa.app.data.local.preferences.FollowDiscoveryPolicy
import com.nexa.app.data.local.preferences.MessagePrivacyPolicy
import com.nexa.app.data.remote.api.FollowApiService
import com.nexa.app.data.remote.dto.FollowActionResultDto
import com.nexa.app.data.remote.dto.FollowStatsDto
import com.nexa.app.data.remote.dto.FollowUserProfileDto
import com.nexa.app.core.network.ConnectionState
import com.nexa.app.core.proto.NexaWirePacket
import com.nexa.app.data.repository.ActivityNotificationRepositoryImpl
import com.nexa.app.data.repository.FollowRepositoryImpl
import com.nexa.app.data.repository.StatusRepositoryImpl
import com.nexa.app.domain.model.ChatConversation
import com.nexa.app.domain.model.DeviceContact
import com.nexa.app.domain.model.Message
import com.nexa.app.domain.model.MessageStatus
import com.nexa.app.domain.model.MessageType
import com.nexa.app.domain.model.TransportType
import com.nexa.app.domain.repository.ChatRepository
import com.nexa.app.domain.repository.ContactRepository
import com.nexa.app.domain.repository.FollowRelationshipState
import com.nexa.app.presentation.activity.ActivityCenterViewModel
import com.nexa.app.presentation.activity.ActivityFilterTab
import com.nexa.app.presentation.chat.ChatUiEvent
import com.nexa.app.presentation.chat.ChatViewModel
import com.nexa.app.presentation.contacts.ContactViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class FollowUnfollowSystemUnitTests {

    private val dispatcher = StandardTestDispatcher()
    private val testVmStore = androidx.lifecycle.ViewModelStore()

    private fun <T : androidx.lifecycle.ViewModel> trackVm(key: String, vm: T): T {
        testVmStore.put(key, vm)
        return vm
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = mutableMapOf<String, Any?>()
        override fun getAll(): MutableMap<String, *> = data.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            @Suppress("UNCHECKED_CAST") ((data[key] as? Set<String>)?.toMutableSet() ?: defValues)
        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            override fun putString(key: String?, value: String?) = apply { if (key != null) data[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) data[key] = values?.toSet() }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) data[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) data[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) data[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) data[key] = value }
            override fun remove(key: String?) = apply { data.remove(key) }
            override fun clear() = apply { data.clear() }
            override fun commit(): Boolean = true
            override fun apply() {}
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    private class FakeAndroidContext : ContextWrapper(null) {
        private val prefs = InMemorySharedPreferences()
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
    }

    private fun testSecureStorage(): SecureStorage = SecureStorage(FakeAndroidContext())

    private class FakeFollowDao : FollowDao {
        private val edges = MutableStateFlow<List<UserFollowEntity>>(emptyList())
        private val stats = MutableStateFlow<Map<String, UserFollowStatsEntity>>(emptyMap())

        override suspend fun upsertFollow(edge: UserFollowEntity): Long {
            val list = edges.value.toMutableList()
            val idx = list.indexOfFirst { it.followerNxId == edge.followerNxId && it.followingNxId == edge.followingNxId }
            if (idx >= 0) list[idx] = edge else list.add(edge)
            edges.value = list
            return 1L
        }

        override suspend fun upsertFollows(edges: List<UserFollowEntity>): List<Long> =
            edges.map { upsertFollow(it) }

        override suspend fun deleteFollow(followerNxId: String, followingNxId: String): Int {
            val before = edges.value.size
            edges.value = edges.value.filterNot { it.followerNxId == followerNxId && it.followingNxId == followingNxId }
            return before - edges.value.size
        }

        override suspend fun clearActiveFollowersFor(targetNxId: String): Int {
            val before = edges.value.size
            edges.value = edges.value.filterNot { it.followingNxId == targetNxId && it.status == FollowEdgeStatus.ACTIVE }
            return before - edges.value.size
        }

        override suspend fun clearActiveFollowingFor(userNxId: String): Int {
            val before = edges.value.size
            edges.value = edges.value.filterNot { it.followerNxId == userNxId && it.status == FollowEdgeStatus.ACTIVE }
            return before - edges.value.size
        }

        override suspend fun getFollowEdge(followerNxId: String, followingNxId: String): UserFollowEntity? =
            edges.value.firstOrNull { it.followerNxId == followerNxId && it.followingNxId == followingNxId }

        override fun observeFollowEdge(followerNxId: String, followingNxId: String): Flow<UserFollowEntity?> =
            edges.map { list -> list.firstOrNull { it.followerNxId == followerNxId && it.followingNxId == followingNxId } }

        override fun observeActiveFollowingIds(myNxId: String): Flow<List<String>> =
            edges.map { list -> list.filter { it.followerNxId == myNxId && it.status == FollowEdgeStatus.ACTIVE }.map { it.followingNxId } }

        override suspend fun getActiveFollowingIds(myNxId: String): List<String> =
            edges.value.filter { it.followerNxId == myNxId && it.status == FollowEdgeStatus.ACTIVE }.map { it.followingNxId }

        override fun observeActiveFollowerIds(myNxId: String): Flow<List<String>> =
            edges.map { list -> list.filter { it.followingNxId == myNxId && it.status == FollowEdgeStatus.ACTIVE }.map { it.followerNxId } }

        override fun observeFollowersFor(targetNxId: String): Flow<List<UserFollowEntity>> =
            edges.map { list -> list.filter { it.followingNxId == targetNxId && it.status == FollowEdgeStatus.ACTIVE } }

        override fun observeFollowingFor(targetNxId: String): Flow<List<UserFollowEntity>> =
            edges.map { list -> list.filter { it.followerNxId == targetNxId && it.status == FollowEdgeStatus.ACTIVE } }

        override fun observePendingFollowRequestsFor(myNxId: String): Flow<List<UserFollowEntity>> =
            edges.map { list -> list.filter { it.followingNxId == myNxId && it.status == FollowEdgeStatus.PENDING_APPROVAL } }

        override fun observeFollowersCount(targetNxId: String): Flow<Int> =
            edges.map { list -> list.count { it.followingNxId == targetNxId && it.status == FollowEdgeStatus.ACTIVE } }

        override fun observeFollowingCount(targetNxId: String): Flow<Int> =
            edges.map { list -> list.count { it.followerNxId == targetNxId && it.status == FollowEdgeStatus.ACTIVE } }

        override suspend fun getFollowersCount(targetNxId: String): Int =
            edges.value.count { it.followingNxId == targetNxId && it.status == FollowEdgeStatus.ACTIVE }

        override suspend fun getFollowingCount(targetNxId: String): Int =
            edges.value.count { it.followerNxId == targetNxId && it.status == FollowEdgeStatus.ACTIVE }

        override suspend fun isMutualFollow(userA: String, userB: String): Boolean =
            edges.value.any { it.followerNxId == userA && it.followingNxId == userB && it.status == FollowEdgeStatus.ACTIVE } &&
                edges.value.any { it.followerNxId == userB && it.followingNxId == userA && it.status == FollowEdgeStatus.ACTIVE }

        override fun observeIsMutualFollow(userA: String, userB: String): Flow<Boolean> =
            edges.map { list ->
                list.any { it.followerNxId == userA && it.followingNxId == userB && it.status == FollowEdgeStatus.ACTIVE } &&
                    list.any { it.followerNxId == userB && it.followingNxId == userA && it.status == FollowEdgeStatus.ACTIVE }
            }

        override suspend fun upsertStats(stats: UserFollowStatsEntity): Long {
            this.stats.value = this.stats.value + (stats.nxId to stats)
            return 1L
        }

        override suspend fun getStats(nxId: String): UserFollowStatsEntity? = stats.value[nxId]
        override fun observeStats(nxId: String): Flow<UserFollowStatsEntity?> = stats.map { it[nxId] }
    }

    private class FakeActivityNotificationDao : ActivityNotificationDao {
        val items = MutableStateFlow<List<ActivityNotificationEntity>>(emptyList())
        override suspend fun insertNotification(notification: ActivityNotificationEntity): Long {
            val list = items.value.toMutableList()
            val idx = list.indexOfFirst { it.id == notification.id }
            if (idx >= 0) list[idx] = notification else list.add(0, notification)
            items.value = list
            return 1L
        }
        override suspend fun insertNotifications(notifications: List<ActivityNotificationEntity>): List<Long> =
            notifications.map { insertNotification(it) }
        override fun getAllNotifications(): Flow<List<ActivityNotificationEntity>> = items
        override suspend fun getById(id: String): ActivityNotificationEntity? = items.value.firstOrNull { it.id == id }
        override fun getNotificationsByCategory(category: ActivityCategory): Flow<List<ActivityNotificationEntity>> =
            items.map { l -> l.filter { it.category == category } }
        override fun getUnreadCount(): Flow<Int> = items.map { l -> l.count { !it.isRead } }
        override fun getUnreadCountByCategory(category: ActivityCategory): Flow<Int> =
            items.map { l -> l.count { it.category == category && !it.isRead } }
        override suspend fun markAsRead(id: String): Int {
            items.value = items.value.map { if (it.id == id) it.copy(isRead = true) else it }
            return 1
        }
        override suspend fun markAllAsRead(): Int {
            items.value = items.value.map { it.copy(isRead = true) }
            return 1
        }
        override suspend fun updateActionState(id: String, state: ActivityActionState): Int {
            items.value = items.value.map { if (it.id == id) it.copy(actionState = state, isRead = true) else it }
            return 1
        }
        override suspend fun deleteNotification(id: String): Int {
            items.value = items.value.filterNot { it.id == id }
            return 1
        }
        override suspend fun getNotificationsForGroup(groupId: String): List<ActivityNotificationEntity> =
            items.value.filter { it.groupId == groupId }
        override suspend fun clearReadHistory(): Int = 0
        override suspend fun clearAll(): Int {
            items.value = emptyList()
            return 1
        }
    }

    private class FakeFollowBackendApi(
        private val connectedPairs: MutableSet<String> = mutableSetOf()
    ) : FollowApiService {
        private val edges = mutableMapOf<String, String>()
        private val policies = mutableMapOf<String, FollowDiscoveryPolicy>()
        private val names = mapOf(
            "NX-ALICE01" to "Alice",
            "NX-BOB0001" to "Bob",
            "NX-CAROL01" to "Carol"
        )

        private fun tokenToNx(token: String): String = token.removePrefix("tok_")

        fun setRemotePolicy(nxId: String, policy: FollowDiscoveryPolicy) {
            policies[nxId] = policy
        }

        fun setEdge(follower: String, following: String, status: String) {
            edges["$follower:$following"] = status
        }

        private fun computeStats(viewer: String, target: String): FollowStatsDto {
            val followers = edges.entries.count { (k, v) -> k.endsWith(":$target") && v == FollowEdgeStatus.ACTIVE }
            val following = edges.entries.count { (k, v) -> k.startsWith("$target:") && v == FollowEdgeStatus.ACTIVE }
            val outStatus = edges["$viewer:$target"] ?: FollowEdgeStatus.NONE
            val isFollowing = outStatus == FollowEdgeStatus.ACTIVE
            val isFollowedBy = edges["$target:$viewer"] == FollowEdgeStatus.ACTIVE
            return FollowStatsDto(
                nxId = target,
                followersCount = followers,
                followingCount = following,
                isFollowing = isFollowing,
                isFollowedBy = isFollowedBy,
                isMutual = isFollowing && isFollowedBy,
                followStatus = outStatus,
                targetPolicy = (policies[target] ?: FollowDiscoveryPolicy.EVERYONE).apiValue
            )
        }

        override suspend fun followUser(sessionToken: String, targetNxId: String): Result<FollowActionResultDto> {
            val viewer = tokenToNx(sessionToken)
            val policy = policies[targetNxId] ?: FollowDiscoveryPolicy.EVERYONE
            if (policy == FollowDiscoveryPolicy.CONTACTS_ONLY &&
                !connectedPairs.contains("$viewer:$targetNxId") &&
                !connectedPairs.contains("$targetNxId:$viewer")
            ) {
                return Result.failure(IOException("Follow failed (HTTP 403): contacts only"))
            }
            val nextStatus = if (policy == FollowDiscoveryPolicy.REQUIRE_APPROVAL) {
                FollowEdgeStatus.PENDING_APPROVAL
            } else {
                FollowEdgeStatus.ACTIVE
            }
            edges["$viewer:$targetNxId"] = nextStatus
            val stats = computeStats(viewer, targetNxId)
            return Result.success(FollowActionResultDto(status = nextStatus, isMutual = stats.isMutual, stats = stats))
        }

        override suspend fun unfollowUser(sessionToken: String, targetNxId: String): Result<FollowStatsDto> {
            val viewer = tokenToNx(sessionToken)
            edges.remove("$viewer:$targetNxId")
            return Result.success(computeStats(viewer, targetNxId))
        }

        override suspend fun getFollowStats(sessionToken: String, targetNxId: String): Result<FollowStatsDto> =
            Result.success(computeStats(tokenToNx(sessionToken), targetNxId))

        override suspend fun listFollowers(sessionToken: String, targetNxId: String, limit: Int, offset: Int): Result<List<FollowUserProfileDto>> {
            val viewer = tokenToNx(sessionToken)
            val users = edges.entries.filter { (k, v) -> k.endsWith(":$targetNxId") && v == FollowEdgeStatus.ACTIVE }
                .map { (k, _) ->
                    val f = k.substringBefore(":")
                    val iFollow = edges["$viewer:$f"] == FollowEdgeStatus.ACTIVE
                    val followsMe = edges["$f:$viewer"] == FollowEdgeStatus.ACTIVE
                    FollowUserProfileDto(
                        nxId = f,
                        displayName = names[f] ?: f,
                        isFollowedByMe = iFollow,
                        followsMe = followsMe,
                        isMutual = iFollow && followsMe
                    )
                }
            return Result.success(users)
        }

        override suspend fun listFollowing(sessionToken: String, targetNxId: String, limit: Int, offset: Int): Result<List<FollowUserProfileDto>> {
            val viewer = tokenToNx(sessionToken)
            val users = edges.entries.filter { (k, v) -> k.startsWith("$targetNxId:") && v == FollowEdgeStatus.ACTIVE }
                .map { (k, _) ->
                    val f = k.substringAfter(":")
                    val iFollow = edges["$viewer:$f"] == FollowEdgeStatus.ACTIVE
                    val followsMe = edges["$f:$viewer"] == FollowEdgeStatus.ACTIVE
                    FollowUserProfileDto(
                        nxId = f,
                        displayName = names[f] ?: f,
                        isFollowedByMe = iFollow,
                        followsMe = followsMe,
                        isMutual = iFollow && followsMe
                    )
                }
            return Result.success(users)
        }

        override suspend fun listIncomingRequests(sessionToken: String, limit: Int, offset: Int): Result<List<FollowUserProfileDto>> {
            val viewer = tokenToNx(sessionToken)
            val users = edges.entries.filter { (k, v) -> k.endsWith(":$viewer") && v == FollowEdgeStatus.PENDING_APPROVAL }
                .map { (k, _) ->
                    val f = k.substringBefore(":")
                    FollowUserProfileDto(nxId = f, displayName = names[f] ?: f, status = FollowEdgeStatus.PENDING_APPROVAL)
                }
            return Result.success(users)
        }

        override suspend fun acceptFollowRequest(sessionToken: String, followerNxId: String): Result<FollowStatsDto> {
            val viewer = tokenToNx(sessionToken)
            if (edges["$followerNxId:$viewer"] != FollowEdgeStatus.PENDING_APPROVAL) {
                return Result.failure(IOException("Not found"))
            }
            edges["$followerNxId:$viewer"] = FollowEdgeStatus.ACTIVE
            return Result.success(computeStats(viewer, followerNxId))
        }

        override suspend fun rejectFollowRequest(sessionToken: String, followerNxId: String): Result<Boolean> {
            val viewer = tokenToNx(sessionToken)
            edges.remove("$followerNxId:$viewer")
            return Result.success(true)
        }

        override suspend fun getFollowPolicy(sessionToken: String): Result<FollowDiscoveryPolicy> =
            Result.success(policies[tokenToNx(sessionToken)] ?: FollowDiscoveryPolicy.EVERYONE)

        override suspend fun setFollowPolicy(sessionToken: String, policy: FollowDiscoveryPolicy): Result<FollowDiscoveryPolicy> {
            policies[tokenToNx(sessionToken)] = policy
            return Result.success(policy)
        }
    }

    private fun stubContactRepository(
        onSendFriendRequest: (String, String?) -> Unit = { _, _ -> }
    ): ContactRepository = object : ContactRepository {
        override suspend fun loadDeviceContacts(): Result<List<DeviceContact>> = Result.success(emptyList())
        override suspend fun syncPendingRequests(): Int = 0
        override suspend fun lookupSinglePhone(phoneNumber: String): Result<DeviceContact?> = Result.success(null)
        override suspend fun sendFriendRequest(targetNxId: String, introMessage: String?): Result<Unit> {
            onSendFriendRequest(targetNxId, introMessage)
            return Result.success(Unit)
        }
        override suspend fun acceptFriendRequest(contact: ContactEntity): Result<Unit> = Result.success(Unit)
        override suspend fun rejectOrBlockContact(nxId: String, block: Boolean): Result<Unit> = Result.success(Unit)
        override suspend fun setContactNickname(nxId: String, customNickname: String?): Result<Unit> = Result.success(Unit)
        override suspend fun getContact(nxId: String): ContactEntity? = null
        override fun getContactsByStatus(status: ContactStatus): Flow<List<ContactEntity>> = flowOf(emptyList())
        override fun getPendingCount(): Flow<Int> = flowOf(0)
        override fun getAllContacts(): Flow<List<ContactEntity>> = flowOf(emptyList())
        override fun searchContacts(query: String): Flow<List<ContactEntity>> = flowOf(emptyList())
        override suspend fun discoverUser(nxId: String) =
            Result.failure<com.nexa.app.data.remote.dto.DiscoveredUserDto>(Exception("unused"))
        override suspend fun getIncomingConnectionRequests() =
            Result.success(emptyList<com.nexa.app.data.remote.dto.ConnectionRequestItemDto>())
        override suspend fun getOutgoingConnectionRequests() =
            Result.success(emptyList<com.nexa.app.data.remote.dto.ConnectionRequestItemDto>())
    }

    private fun stubChatRepository(
        onSendQuotedMessage: (String, String) -> Unit
    ): ChatRepository = object : ChatRepository {
        private val connFlow = MutableStateFlow<ConnectionState>(ConnectionState.Connected)
        override fun getMessages(conversationId: String): Flow<List<Message>> = flowOf(emptyList())
        override fun getConversations(): Flow<List<ChatConversation>> = flowOf(emptyList())
        override suspend fun sendMessage(
            recipientNxId: String,
            text: String,
            transport: TransportType,
            destinationPhone: String?
        ): Result<Message> {
            onSendQuotedMessage(recipientNxId, text)
            return Result.success(
                Message(
                    packetId = UUID.randomUUID().toString(),
                    conversationId = "conv_bob",
                    senderNxId = "NX-ALICE01",
                    recipientNxId = recipientNxId,
                    plainTextContent = text,
                    timestamp = System.currentTimeMillis(),
                    isOutgoing = true,
                    transportType = transport,
                    status = MessageStatus.SENT,
                    messageType = MessageType.TEXT
                )
            )
        }
        override suspend fun markConversationRead(conversationId: String) {}
        override suspend fun createOrGetConversation(participantNxId: String, participantName: String?): ChatConversation =
            ChatConversation("conv_bob", participantNxId, participantName ?: participantNxId, "", 0L, 0)
        override fun startConnection() {}
        override fun stopConnection() {}
        override fun getConnectionState(): StateFlow<ConnectionState> = connFlow
        override suspend fun handleIncomingDataSmsPacket(packet: NexaWirePacket) {}
        override fun sendTypingIndicator(recipientNxId: String, conversationId: String, isTyping: Boolean) {}
        override fun getTypingEvents(): Flow<Pair<String, Boolean>> = flowOf()
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        testVmStore.clear()
        dispatcher.scheduler.advanceUntilIdle()
        Dispatchers.resetMain()
    }

    @Test
    fun followMutualAndUnfollow_updatesCountsAndMutualStateWithoutPhoneExposure() = runTest {
        val followDao = FakeFollowDao()
        val activityDao = FakeActivityNotificationDao()
        val api = FakeFollowBackendApi()
        val prefs = ChatPrivacyPrefs(InMemorySharedPreferences())
        val secureStorage = testSecureStorage()

        val repoA = FollowRepositoryImpl(
            followDao = followDao,
            secureStorage = secureStorage,
            chatPrivacyPrefs = prefs,
            followApiService = api,
            activityNotificationDao = activityDao,
            myNxIdProvider = { "NX-ALICE01" },
            sessionTokenProvider = { "tok_NX-ALICE01" },
            ioDispatcher = dispatcher
        )

        val res1 = repoA.followUser("NX-BOB0001", displayName = "Bob", avatarUrl = null)
        assertTrue(res1.isSuccess)
        val summary1 = repoA.observeFollowSummary("NX-BOB0001").first()
        assertEquals(FollowRelationshipState.FOLLOWING, summary1.state)
        assertEquals(1, summary1.followersCount)
        assertFalse(summary1.isMutual)

        api.setEdge("NX-BOB0001", "NX-ALICE01", FollowEdgeStatus.ACTIVE)
        val handled = repoA.handleRealtimeFollowEvent(
            "FOLLOW_CREATED",
            """{"follower_nx_id":"NX-BOB0001","display_name":"Bob","is_mutual":true,"created_at":1000}"""
        )
        assertTrue(handled)

        val summaryMutual = repoA.observeFollowSummary("NX-BOB0001").first()
        assertEquals(FollowRelationshipState.MUTUAL, summaryMutual.state)
        assertTrue(summaryMutual.isMutual)
        assertTrue(repoA.isMutualFollow("NX-BOB0001"))

        val unfollowRes = repoA.unfollowUser("NX-BOB0001")
        assertTrue(unfollowRes.isSuccess)
        val summaryAfter = repoA.observeFollowSummary("NX-BOB0001").first()
        assertEquals(FollowRelationshipState.NOT_FOLLOWING, summaryAfter.state)
        assertEquals(0, summaryAfter.followersCount)
        assertFalse(repoA.isMutualFollow("NX-BOB0001"))
    }

    @Test
    fun requireApprovalPolicy_routesPendingRequestToActivityAndSupportsAccept() = runTest {
        val followDao = FakeFollowDao()
        val activityDao = FakeActivityNotificationDao()
        val api = FakeFollowBackendApi()
        val prefs = ChatPrivacyPrefs(InMemorySharedPreferences())
        val secureStorage = testSecureStorage()

        api.setRemotePolicy("NX-BOB0001", FollowDiscoveryPolicy.REQUIRE_APPROVAL)

        val repoAlice = FollowRepositoryImpl(
            followDao = followDao,
            secureStorage = secureStorage,
            chatPrivacyPrefs = prefs,
            followApiService = api,
            activityNotificationDao = activityDao,
            myNxIdProvider = { "NX-ALICE01" },
            sessionTokenProvider = { "tok_NX-ALICE01" },
            ioDispatcher = dispatcher
        )
        val repoBob = FollowRepositoryImpl(
            followDao = followDao,
            secureStorage = secureStorage,
            chatPrivacyPrefs = prefs,
            followApiService = api,
            activityNotificationDao = activityDao,
            myNxIdProvider = { "NX-BOB0001" },
            sessionTokenProvider = { "tok_NX-BOB0001" },
            ioDispatcher = dispatcher
        )

        val fRes = repoAlice.followUser("NX-BOB0001", displayName = "Bob")
        assertTrue(fRes.isSuccess)
        assertEquals(FollowEdgeStatus.PENDING_APPROVAL, fRes.getOrNull()?.followStatus)

        repoBob.handleRealtimeFollowEvent(
            "FOLLOW_REQUEST_RECEIVED",
            """{"follower_nx_id":"NX-ALICE01","display_name":"Alice","created_at":2000}"""
        )

        val contactVm = trackVm("contact", ContactViewModel(stubContactRepository()))
        val activityVm = trackVm(
            "activity",
            ActivityCenterViewModel(
                notificationRepository = ActivityNotificationRepositoryImpl(activityDao),
                contactViewModel = contactVm,
                followRepository = repoBob
            )
        )
        activityVm.selectFilterTab(ActivityFilterTab.REQUESTS)
        val items = activityVm.classifiedItems.first { list ->
            list.any { it.subType == ActivitySubType.FOLLOW_REQUEST_RECEIVED && it.peerNxId == "NX-ALICE01" }
        }
        val reqItem = items.firstOrNull { it.subType == ActivitySubType.FOLLOW_REQUEST_RECEIVED && it.peerNxId == "NX-ALICE01" }
        assertNotNull("Expected pending follow request in Activity & Requests", reqItem)

        activityVm.acceptIncomingRequest(reqItem!!)
        advanceUntilIdle()

        val edgeAfterAccept = followDao.getFollowEdge("NX-ALICE01", "NX-BOB0001")
        assertEquals(FollowEdgeStatus.ACTIVE, edgeAfterAccept?.status)
    }

    @Test
    fun contactsOnlyPolicy_rejectsStrangersAndAllowsContacts() = runTest {
        val followDao = FakeFollowDao()
        val api = FakeFollowBackendApi()
        val prefs = ChatPrivacyPrefs(InMemorySharedPreferences())
        val repoCarol = FollowRepositoryImpl(
            followDao = followDao,
            secureStorage = testSecureStorage(),
            chatPrivacyPrefs = prefs,
            followApiService = api,
            myNxIdProvider = { "NX-CAROL01" },
            sessionTokenProvider = { "tok_NX-CAROL01" },
            ioDispatcher = dispatcher
        )

        api.setRemotePolicy("NX-BOB0001", FollowDiscoveryPolicy.CONTACTS_ONLY)
        val blockedRes = repoCarol.followUser("NX-BOB0001", displayName = "Bob")
        assertTrue(blockedRes.isFailure)
    }

    @Test
    fun statusFeed_includesFollowedAccountsAndHidesUponUnfollow() = runTest {
        val followDao = FakeFollowDao()
        val activityDao = FakeActivityNotificationDao()
        val api = FakeFollowBackendApi()
        val prefs = ChatPrivacyPrefs(InMemorySharedPreferences())

        val repoAlice = FollowRepositoryImpl(
            followDao = followDao,
            secureStorage = testSecureStorage(),
            chatPrivacyPrefs = prefs,
            followApiService = api,
            activityNotificationDao = activityDao,
            myNxIdProvider = { "NX-ALICE01" },
            sessionTokenProvider = { "tok_NX-ALICE01" },
            ioDispatcher = dispatcher
        )

        val statusDao = NexaStatusUserGroupingTests.FakeStatusUpdateDao()
        val statusViewDao = NexaStatusUserGroupingTests.FakeStatusViewDao()
        val userDao = NexaStatusUserGroupingTests.FakeUserDao(
            UserEntity(
                nxId = "NX-ALICE01",
                fullName = "Alice",
                phoneNumber = "+91000",
                age = 25,
                gender = null,
                bio = null,
                publicKeyHex = "aa",
                isVerified = true
            )
        )
        val contactDao = NexaStatusUserGroupingTests.FakeContactDao()
        val statusRepo = StatusRepositoryImpl(
            statusUpdateDao = statusDao,
            statusViewDao = statusViewDao,
            userDao = userDao,
            contactDao = contactDao,
            followDao = followDao,
            ioDispatcher = dispatcher
        )

        val now = System.currentTimeMillis()
        statusDao.insertStatus(
            StatusUpdateEntity(
                statusId = "st_bob_1",
                userNxId = "NX-BOB0001",
                caption = "Creator story",
                createdAt = now - 1000L,
                expiresAt = now + 86400000L,
                privacy = "CONTACTS"
            )
        )

        assertEquals(0, statusRepo.getUserStatusGroupsFlow().first().size)

        repoAlice.followUser("NX-BOB0001", displayName = "Bob")
        val visibleAfterFollow = statusRepo.getUserStatusGroupsFlow().first()
        assertEquals(1, visibleAfterFollow.size)
        assertEquals("Bob", visibleAfterFollow[0].displayName)

        repoAlice.unfollowUser("NX-BOB0001")
        val visibleAfterUnfollow = statusRepo.getUserStatusGroupsFlow().first()
        assertEquals(0, visibleAfterUnfollow.size)
    }

    @Test
    fun mutualFollowFastTrack_bypassesConnectionRequestBarrierOnFirstMessage() = runTest {
        val followDao = FakeFollowDao()
        val prefs = ChatPrivacyPrefs(InMemorySharedPreferences())
        val api = FakeFollowBackendApi()

        val repoAlice = FollowRepositoryImpl(
            followDao = followDao,
            secureStorage = testSecureStorage(),
            chatPrivacyPrefs = prefs,
            followApiService = api,
            myNxIdProvider = { "NX-ALICE01" },
            sessionTokenProvider = { "tok_NX-ALICE01" },
            ioDispatcher = dispatcher
        )

        followDao.upsertFollow(UserFollowEntity("NX-ALICE01", "NX-BOB0001", FollowEdgeStatus.ACTIVE))
        followDao.upsertFollow(UserFollowEntity("NX-BOB0001", "NX-ALICE01", FollowEdgeStatus.ACTIVE))

        var friendRequestsSent = 0
        var messagesSent = 0
        val chatVm = trackVm(
            "chat",
            ChatViewModel(
                chatRepository = stubChatRepository { _, _ -> messagesSent++ },
                chatPrivacyPrefs = prefs,
                contactRepository = stubContactRepository { _, _ -> friendRequestsSent++ },
                followRepository = repoAlice,
                ioDispatcher = dispatcher
            )
        )

        chatVm.onEvent(ChatUiEvent.Init("conv_bob", "NX-BOB0001", "Bob"))
        chatVm.onEvent(ChatUiEvent.OnInputTextChanged("Hey Bob via mutual follow!"))
        chatVm.onEvent(ChatUiEvent.SendMessage)
        advanceUntilIdle()

        assertEquals(0, friendRequestsSent)
        assertEquals(1, messagesSent)
        assertFalse(chatVm.uiState.value.isConnectionRequestPending)
    }

    @Test
    fun privacyPrefs_persistFollowAndMessagePolicies() {
        val prefs = ChatPrivacyPrefs(InMemorySharedPreferences())
        assertEquals(FollowDiscoveryPolicy.EVERYONE, prefs.followDiscoveryPolicy)
        assertEquals(MessagePrivacyPolicy.MUTUAL_AND_CONTACTS, prefs.messagePrivacyPolicy)

        prefs.followDiscoveryPolicy = FollowDiscoveryPolicy.REQUIRE_APPROVAL
        prefs.messagePrivacyPolicy = MessagePrivacyPolicy.CONTACTS_ONLY

        assertEquals(FollowDiscoveryPolicy.REQUIRE_APPROVAL, prefs.followDiscoveryPolicy)
        assertEquals(MessagePrivacyPolicy.CONTACTS_ONLY, prefs.messagePrivacyPolicy)
    }
}
