package com.nexa.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.google.crypto.tink.subtle.X25519
import com.nexa.app.core.crypto.DoubleRatchetEngine
import com.nexa.app.core.crypto.Ed25519Signer
import com.nexa.app.core.crypto.PrekeyBundle
import com.nexa.app.core.model.HandshakeEnvelope
import com.nexa.app.core.security.SecureStorage
import com.nexa.app.data.local.dao.ChatDao
import com.nexa.app.data.local.dao.ContactDao
import com.nexa.app.data.local.dao.RatchetDao
import com.nexa.app.data.local.dao.UserDao
import com.nexa.app.data.local.entity.ChatEntity
import com.nexa.app.data.local.entity.ContactEntity
import com.nexa.app.data.local.entity.ContactStatus
import com.nexa.app.data.local.entity.FollowEdgeStatus
import com.nexa.app.data.local.entity.RatchetStateEntity
import com.nexa.app.data.local.entity.SkippedKeyEntity
import com.nexa.app.data.local.entity.UserEntity
import com.nexa.app.data.local.preferences.FollowDiscoveryPolicy
import com.nexa.app.data.remote.api.AuthApiService
import com.nexa.app.data.remote.api.ConnectionApiService
import com.nexa.app.data.remote.api.HandshakeApi
import com.nexa.app.data.remote.dto.BlockedUserItemDto
import com.nexa.app.data.remote.dto.ConnectionItemDto
import com.nexa.app.data.remote.dto.ConnectionRequestItemDto
import com.nexa.app.data.remote.dto.ContactMatchDto
import com.nexa.app.data.remote.dto.DeviceInfoDto
import com.nexa.app.data.remote.dto.DiscoveredUserDto
import com.nexa.app.data.remote.dto.DispatchRequestDto
import com.nexa.app.data.remote.dto.FirebaseVerifyRequestDto
import com.nexa.app.data.remote.dto.FollowStatsDto
import com.nexa.app.data.remote.dto.FollowUserProfileDto
import com.nexa.app.data.remote.dto.GoogleAuthResponse
import com.nexa.app.data.remote.dto.InitiateReverseVerifyRequestDto
import com.nexa.app.data.remote.dto.InitiateReverseVerifyResponseDto
import com.nexa.app.data.remote.dto.LoginChallengeRequestDto
import com.nexa.app.data.remote.dto.LoginChallengeResponseDto
import com.nexa.app.data.remote.dto.LoginVerifyRequestDto
import com.nexa.app.data.remote.dto.LoginVerifyResponseDto
import com.nexa.app.data.remote.dto.PhoneVerifyResponseDto
import com.nexa.app.data.remote.dto.RegisterInitRequest
import com.nexa.app.data.remote.dto.RegisterInitResponse
import com.nexa.app.data.remote.dto.RegistrationSuccessResponse
import com.nexa.app.data.remote.dto.RemoteUserProfileDto
import com.nexa.app.data.remote.dto.TruecallerVerifyRequestDto
import com.nexa.app.data.remote.dto.UserResolveDto
import com.nexa.app.data.remote.dto.VerificationStatusDto
import com.nexa.app.data.remote.dto.VerifyOtpRequest
import com.nexa.app.data.repository.ContactRepositoryImpl
import com.nexa.app.domain.repository.FollowRepository
import com.nexa.app.domain.repository.PeerFollowSummary
import com.nexa.app.presentation.activity.ActivityCenterViewModel
import com.nexa.app.presentation.activity.ActivityFilterTab
import com.nexa.app.presentation.activity.RequestSubFilter
import com.nexa.app.presentation.contacts.ContactViewModel
import com.nexa.app.presentation.contacts.NexaContactRowActionState
import com.nexa.app.presentation.contacts.NexaContactsActionEvaluator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.security.SecureRandom

@OptIn(ExperimentalCoroutinesApi::class)
class ContactsRequestAndNameResolutionTests {

    private val dispatcher = StandardTestDispatcher()
    private val testVmStore = androidx.lifecycle.ViewModelStore()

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

    private class InMemoryPrefs : SharedPreferences {
        private val map = mutableMapOf<String, Any?>()
        override fun getAll(): MutableMap<String, *> = map
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            override fun putString(key: String?, value: String?) = apply { if (key != null) map[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply {}
            override fun putInt(key: String?, value: Int) = apply { if (key != null) map[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) map[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) map[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) map[key] = value }
            override fun remove(key: String?) = apply { map.remove(key) }
            override fun clear() = apply { map.clear() }
            override fun commit(): Boolean = true
            override fun apply() {}
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    private fun testSecureStorage(nxId: String, token: String): SecureStorage =
        SecureStorage(null, testPrefs = InMemoryPrefs()).apply {
            saveActiveNxId(nxId)
            saveAuthToken(token)
        }

    private fun fakeContext(): Context =
        object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getContentResolver(): android.content.ContentResolver? = null
        }

    private class FakeBackend(
        var failConnectionRequest: Boolean = false,
        var failFollowRequest: Boolean = false
    ) {
        val users = mutableMapOf<String, UserResolveDto>()
        val prekeys = mutableMapOf<String, String>()
        val restRequestsSent = mutableListOf<Pair<String, String>>()
        val followCalls = mutableListOf<String>()
        val outgoingRequests = mutableListOf<ConnectionRequestItemDto>()
        val connections = mutableListOf<ConnectionItemDto>()

        fun authApi() = object : AuthApiService {
            override suspend fun lookupUser(nxId: String?, phone: String?, sessionToken: String?): Result<UserResolveDto> =
                nxId?.uppercase()?.let { users[it] }?.let { Result.success(it) } ?: Result.failure(IOException("USER_NOT_FOUND_CONFIRMED"))
            override suspend fun resolveUser(target: String, sessionToken: String?): Result<UserResolveDto> =
                users[target.uppercase()]?.let { Result.success(it) } ?: Result.failure(IOException("404"))
            override suspend fun requestOtp(request: RegisterInitRequest) = Result.failure<RegisterInitResponse>(UnsupportedOperationException())
            override suspend fun verifyOtpAndRegister(request: VerifyOtpRequest) = Result.failure<RegistrationSuccessResponse>(UnsupportedOperationException())
            override suspend fun verifyGoogleIdToken(idToken: String) = Result.failure<String>(UnsupportedOperationException())
            override suspend fun googleAuth(idToken: String, deviceId: String?, publicKeyHex: String?) = Result.failure<GoogleAuthResponse>(UnsupportedOperationException())
            override suspend fun requestLoginChallenge(request: LoginChallengeRequestDto) = Result.failure<LoginChallengeResponseDto>(UnsupportedOperationException())
            override suspend fun verifyLoginChallenge(request: LoginVerifyRequestDto) = Result.failure<LoginVerifyResponseDto>(UnsupportedOperationException())
            override suspend fun initiateReverseVerify(request: InitiateReverseVerifyRequestDto) = Result.failure<InitiateReverseVerifyResponseDto>(UnsupportedOperationException())
            override suspend fun getVerificationStatus(nonce: String) = Result.failure<VerificationStatusDto>(UnsupportedOperationException())
            override suspend fun updateFcmToken(sessionToken: String, deviceId: String, fcmToken: String) = Result.success(true)
            override suspend fun getDevices(sessionToken: String) = Result.success(emptyList<DeviceInfoDto>())
            override suspend fun revokeDevice(sessionToken: String, deviceId: String) = Result.success(true)
            override suspend fun requestPhoneChange(sessionToken: String, newPhone: String) = Result.success(true)
            override suspend fun verifyPhoneChange(sessionToken: String, newPhone: String, otpCode: String) = Result.success(true)
            override suspend fun requestAccountDeletion(sessionToken: String) = Result.success(true)
            override suspend fun verifyAccountDeletion(sessionToken: String, otpCode: String) = Result.success(true)
            override suspend fun lookupContacts(sessionToken: String, phoneNumbers: List<String>) = Result.success(emptyList<ContactMatchDto>())
            override suspend fun fetchProfile(sessionToken: String) = Result.failure<RemoteUserProfileDto>(UnsupportedOperationException())
            override suspend fun updateProfile(sessionToken: String, name: String?, bio: String?, gender: String?, age: Int?, avatarUrl: String?) = Result.success(true)
            override suspend fun verifyFirebase(request: FirebaseVerifyRequestDto) = Result.failure<PhoneVerifyResponseDto>(UnsupportedOperationException())
            override suspend fun verifyTruecaller(request: TruecallerVerifyRequestDto) = Result.failure<PhoneVerifyResponseDto>(UnsupportedOperationException())
            override suspend fun getTruecallerNonce() = Result.success("nonce")
        }

        fun handshakeApi() = object : HandshakeApi {
            override suspend fun getUserPrekey(nxId: String): PrekeyBundle {
                if (failConnectionRequest) throw IOException("Network unreachable")
                val key = prekeys[nxId] ?: "bb".repeat(32)
                return PrekeyBundle(
                    nxId = nxId,
                    deviceId = "dev_$nxId",
                    identityKeyHex = key,
                    signingKeyHex = key,
                    signedPrekeyHex = key,
                    signedPrekeySignatureHex = "00"
                )
            }
            override suspend fun claimPrekey(targetNxId: String, targetDeviceId: String?, claimId: String) = getUserPrekey(targetNxId)
            override suspend fun dispatchHandshake(request: DispatchRequestDto): Boolean = !failConnectionRequest
            override suspend fun getPendingRequests(nxId: String): List<HandshakeEnvelope> = emptyList()
            override suspend fun registerPrekeyBundle(bundle: PrekeyBundle): Boolean = true
        }

        fun connApi(myNxId: String) = object : ConnectionApiService {
            override suspend fun discoverUser(sessionToken: String, nxId: String): Result<DiscoveredUserDto> {
                val u = users[nxId.uppercase()] ?: return Result.failure(IOException("404"))
                return Result.success(DiscoveredUserDto(u.nxId, u.name, u.avatarUrl, u.bio, u.publicKeyHex.orEmpty(), u.dhKeyHex))
            }
            override suspend fun sendRequest(sessionToken: String, recipientNxId: String, introMessage: String?): Result<ConnectionRequestItemDto> {
                if (failConnectionRequest) return Result.failure(IOException("Network unreachable"))
                restRequestsSent.add(myNxId to recipientNxId)
                val item = ConnectionRequestItemDto(
                    id = "req_${myNxId}_$recipientNxId",
                    senderNxId = myNxId,
                    recipientNxId = recipientNxId,
                    introMessage = introMessage,
                    status = "PENDING",
                    createdAt = 1000L,
                    expiresAt = 9999999999999L,
                    profile = users[recipientNxId.uppercase()]?.let { DiscoveredUserDto(it.nxId, it.name, publicKeyHex = it.publicKeyHex.orEmpty()) }
                )
                outgoingRequests.add(item)
                return Result.success(item)
            }
            override suspend fun getIncomingRequests(sessionToken: String, limit: Int, offset: Int) = Result.success(emptyList<ConnectionRequestItemDto>())
            override suspend fun getOutgoingRequests(sessionToken: String, limit: Int, offset: Int) = Result.success(outgoingRequests.toList())
            override suspend fun acceptRequest(sessionToken: String, requestId: String): Result<Boolean> {
                outgoingRequests.removeAll { it.id == requestId }
                return Result.success(true)
            }
            override suspend fun rejectRequest(sessionToken: String, requestId: String) = Result.success(true)
            override suspend fun cancelRequest(sessionToken: String, requestId: String) = Result.success(true)
            override suspend fun getConnections(sessionToken: String, limit: Int, offset: Int) = Result.success(connections.toList())
            override suspend fun removeConnection(sessionToken: String, targetNxId: String) = Result.success(true)
            override suspend fun blockUser(sessionToken: String, targetNxId: String) = Result.success(true)
            override suspend fun unblockUser(sessionToken: String, targetNxId: String) = Result.success(true)
            override suspend fun getBlockedUsers(sessionToken: String) = Result.success(emptyList<BlockedUserItemDto>())
        }

        fun followRepo() = object : FollowRepository {
            override fun observeFollowSummary(targetNxId: String): Flow<PeerFollowSummary> = flowOf(PeerFollowSummary(targetNxId))
            override fun observeActiveFollowingIds(): Flow<List<String>> = flowOf(emptyList())
            override suspend fun isMutualFollow(peerNxId: String) = false
            override suspend fun refreshFollowStats(targetNxId: String) = Result.success(FollowStatsDto(targetNxId))
            override suspend fun followUser(targetNxId: String, displayName: String?, avatarUrl: String?): Result<FollowStatsDto> {
                followCalls.add(targetNxId)
                if (failFollowRequest) return Result.failure(IOException("CONTACTS_ONLY"))
                return Result.success(FollowStatsDto(targetNxId, followStatus = FollowEdgeStatus.PENDING_APPROVAL))
            }
            override suspend fun unfollowUser(targetNxId: String) = Result.success(FollowStatsDto(targetNxId))
            override suspend fun fetchFollowers(targetNxId: String) = Result.success(emptyList<FollowUserProfileDto>())
            override suspend fun fetchFollowing(targetNxId: String) = Result.success(emptyList<FollowUserProfileDto>())
            override suspend fun syncIncomingFollowRequests() = Result.success(emptyList<FollowUserProfileDto>())
            override suspend fun acceptFollowRequest(followerNxId: String) = Result.success(FollowStatsDto(followerNxId))
            override suspend fun rejectFollowRequest(followerNxId: String) = Result.success(Unit)
            override suspend fun syncMyFollowGraph() = Result.success(Unit)
            override suspend fun updateMyFollowPolicy(policy: FollowDiscoveryPolicy) = Result.success(policy)
            override suspend fun syncMyFollowPolicy() = Result.success(FollowDiscoveryPolicy.EVERYONE)
            override suspend fun handleRealtimeFollowEvent(eventType: String, payloadJson: String) = false
        }
    }

    private class InMemoryContactDao : ContactDao {
        private val flow = MutableStateFlow<List<ContactEntity>>(emptyList())
        override suspend fun upsertContact(contact: ContactEntity): Long {
            flow.value = flow.value.filterNot { it.nxId.equals(contact.nxId, ignoreCase = true) } + contact
            return 1L
        }
        override fun getContactsByStatus(status: ContactStatus): Flow<List<ContactEntity>> = flow.map { list -> list.filter { it.status == status } }
        override suspend fun getContact(nxId: String): ContactEntity? = flow.value.firstOrNull { it.nxId.equals(nxId, ignoreCase = true) }
        override suspend fun updateStatus(nxId: String, newStatus: ContactStatus): Int {
            flow.value = flow.value.map { if (it.nxId.equals(nxId, ignoreCase = true)) it.copy(status = newStatus) else it }
            return 1
        }
        override suspend fun updateStatusMuted(nxId: String, isMuted: Boolean) = 1
        override suspend fun deleteContact(nxId: String): Int { flow.value = flow.value.filterNot { it.nxId.equals(nxId, ignoreCase = true) }; return 1 }
        override fun getPendingReceivedCount(): Flow<Int> = flow.map { list -> list.count { it.status == ContactStatus.REQUEST_RECEIVED } }
        override fun getAllContacts(): Flow<List<ContactEntity>> = flow
        override suspend fun updateNickname(nxId: String, nickname: String?): Int {
            flow.value = flow.value.map { if (it.nxId.equals(nxId, ignoreCase = true)) it.copy(customNickname = nickname) else it }
            return 1
        }
        override suspend fun updateDeviceContactName(nxId: String, deviceContactName: String?) = 1
        override fun searchContacts(query: String): Flow<List<ContactEntity>> = emptyFlow()
        override suspend fun updatePeerPhoneSharing(nxId: String, isShared: Boolean, phone: String?) = 1
        override suspend fun updateAvatarUrl(nxId: String, avatarUrl: String?) = 1
        override suspend fun updateDeviceContactPhotoUri(nxId: String, photoUri: String?) = 1
        override suspend fun isUserBlocked(nxId: String) = flow.value.any { it.nxId.equals(nxId, ignoreCase = true) && it.status == ContactStatus.BLOCKED }
        override fun isUserBlockedSync(nxId: String) = flow.value.any { it.nxId.equals(nxId, ignoreCase = true) && it.status == ContactStatus.BLOCKED }
        override suspend fun getBlockedContactsList() = flow.value.filter { it.status == ContactStatus.BLOCKED }
    }

    private class InMemoryChatDao : ChatDao {
        override suspend fun setDisappearingSeconds(conversationId: String, seconds: Long): Int = 0
        override suspend fun getDisappearingSeconds(conversationId: String): Long? = null
        override suspend fun getDisappearingConversationIds(): List<String> = emptyList()
        private val chats = linkedMapOf<String, ChatEntity>()
        private val flow = MutableStateFlow<List<ChatEntity>>(emptyList())
        override fun getChatsFlow(): Flow<List<ChatEntity>> = flow
        override fun getArchivedChatsFlow(): Flow<List<ChatEntity>> = flowOf(emptyList())
        override fun getChatsByTypeFlow(chatType: String): Flow<List<ChatEntity>> = flow
        override suspend fun upsertChat(chat: ChatEntity): Long {
            chats[chat.conversationId] = chat
            flow.value = chats.values.toList()
            return 1L
        }
        override suspend fun getChatByParticipant(nxId: String): ChatEntity? = chats.values.firstOrNull { it.participantNxId.equals(nxId, ignoreCase = true) }
        override suspend fun getChatById(conversationId: String): ChatEntity? = chats[conversationId]
        override suspend fun resetUnreadCount(conversationId: String) = 1
        override suspend fun markConversationUnread(conversationId: String, updatedAt: Long) = 1
        override suspend fun deleteChat(conversationId: String) = if (chats.remove(conversationId) != null) 1 else 0
        override suspend fun updateParticipantName(nxId: String, newName: String): Int {
            var count = 0
            for ((id, entity) in chats) {
                if (entity.participantNxId.equals(nxId, ignoreCase = true)) {
                    chats[id] = entity.copy(participantName = newName)
                    count++
                }
            }
            flow.value = chats.values.toList()
            return count
        }
        override suspend fun clearLastMessageText(conversationId: String) = 1
        override suspend fun updatePinStatus(conversationId: String, isPinned: Boolean, pinPosition: Int, pinnedAt: Long?, updatedAt: Long) = 1
        override suspend fun updateArchiveStatus(conversationId: String, isArchived: Boolean, archivedAt: Long?, updatedAt: Long) = 1
        override suspend fun updateMuteStatus(conversationId: String, isMuted: Boolean, mutedUntil: Long, updatedAt: Long) = 1
        override suspend fun updateLastMessage(conversationId: String, text: String, timestamp: Long, lastMessageId: String?, lastSenderNxId: String?) = 1
        override suspend fun incrementUnread(conversationId: String) = 1
        override suspend fun countActiveChats() = chats.size
        override suspend fun setPriorityBackup(conversationId: String, isPriority: Boolean, updatedAt: Long) = 1
        override fun getPriorityChatsFlow(): Flow<List<ChatEntity>> = flowOf(emptyList())
        override fun getPriorityPersonalChatsFlow(): Flow<List<ChatEntity>> = flowOf(emptyList())
        override fun getPriorityGroupChatsFlow(): Flow<List<ChatEntity>> = flowOf(emptyList())
        override suspend fun getPriorityChatIds() = emptyList<String>()
        override fun getPriorityChatCountFlow(): Flow<Int> = flowOf(0)
        override fun getPriorityPersonalChatCountFlow(): Flow<Int> = flowOf(0)
        override fun getPriorityGroupChatCountFlow(): Flow<Int> = flowOf(0)
        override suspend fun clearAllPriorityBackups(updatedAt: Long) = 0
        override suspend fun setConversationBackupPolicy(conversationId: String, policy: String, customCategoriesJson: String?, isPriority: Boolean, updatedAt: Long) = 0
        override fun getAllPersonalChatsFlow(): Flow<List<ChatEntity>> = flow
        override fun getAllGroupChatsFlow(): Flow<List<ChatEntity>> = flowOf(emptyList())
        override suspend fun getAllChatsForBackup() = chats.values.toList()
        override fun getExcludedChatCountFlow(): Flow<Int> = flowOf(0)
        override fun getCustomPolicyChatCountFlow(): Flow<Int> = flowOf(0)
    }

    private class InMemoryRatchetDao : RatchetDao {
        private val sessions = mutableMapOf<String, RatchetStateEntity>()
        override suspend fun upsertSession(session: RatchetStateEntity): Long { sessions[session.contactNxId] = session; return 1L }
        override suspend fun getSession(contactNxId: String) = sessions[contactNxId]
        override suspend fun getSessionById(sessionId: String) = sessions.values.firstOrNull { it.sessionId == sessionId }
        override suspend fun deleteSession(contactNxId: String) = if (sessions.remove(contactNxId) != null) 1 else 0
        override suspend fun insertSkippedKey(key: SkippedKeyEntity) = 1L
        override suspend fun getSkippedKey(contactNxId: String, seq: Int): SkippedKeyEntity? = null
        override suspend fun getSkippedKeyByHeader(contactNxId: String, ratchetPubHex: String, msgIdx: Int): SkippedKeyEntity? = null
        override suspend fun deleteSkippedKey(contactNxId: String, seq: Int) = 0
        override suspend fun deleteSkippedKeyByHeader(contactNxId: String, ratchetPubHex: String, msgIdx: Int) = 0
        override suspend fun purgeOldSkippedKeys(thresholdTimestamp: Long) = 0
        override suspend fun countSkippedKeys(contactNxId: String) = 0
    }

    private fun randomKeyPair(): Pair<ByteArray, String> {
        val priv = X25519.generatePrivateKey()
        val pub = X25519.publicFromPrivate(priv)
        return priv to pub.joinToString("") { "%02x".format(it) }
    }

    private fun randomSignPair(): Pair<ByteArray, String> {
        val priv = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val pub = Ed25519Signer.derivePublicKey(priv)
        return priv to pub.joinToString("") { "%02x".format(it) }
    }

    @Test
    fun contactsScreenInlineFollow_dispatchesRealBackendRequest_updatesActivityOutgoing_andSurfacesErrors() = runTest(dispatcher) {
        val aliceDh = randomKeyPair()
        val bobDh = randomKeyPair()
        val backend = FakeBackend().apply {
            users["NX-6ZVLL4K3"] = UserResolveDto(
                nxId = "NX-6ZVLL4K3",
                name = "Riya Sharma",
                publicKeyHex = bobDh.second,
                dhKeyHex = bobDh.second
            )
            prekeys["NX-6ZVLL4K3"] = bobDh.second
        }
        val contactDao = InMemoryContactDao()
        val chatDao = InMemoryChatDao()
        val repo = ContactRepositoryImpl(
            context = fakeContext(),
            contactDao = contactDao,
            handshakeApi = backend.handshakeApi(),
            secureStorage = testSecureStorage("NX-ALICE01", "tok_alice"),
            keystoreManager = null,
            doubleRatchetEngine = DoubleRatchetEngine(InMemoryRatchetDao()),
            authApiService = backend.authApi(),
            connectionApiService = backend.connApi("NX-ALICE01"),
            chatDao = chatDao,
            dhKeyPairProvider = { aliceDh },
            signingKeyPairProvider = { randomSignPair() },
            ioDispatcher = dispatcher
        )

        // Even if /follow fails due to privacy policy, connection request MUST fire and succeed!
        backend.failFollowRequest = true
        val okRes = NexaContactsActionEvaluator.executeInlineFollow(
            nxId = "NX-6ZVLL4K3",
            displayName = "Riya Sharma",
            avatarUrl = null,
            followRepository = backend.followRepo(),
            contactRepository = repo
        )
        assertTrue("okRes failed: ${okRes.exceptionOrNull()}", okRes.isSuccess)
        assertEquals(NexaContactRowActionState.REQUEST_SENT, okRes.getOrNull())
        assertEquals(listOf("NX-ALICE01" to "NX-6ZVLL4K3"), backend.restRequestsSent)

        val storedContact = contactDao.getContact("NX-6ZVLL4K3")
        assertNotNull(storedContact)
        assertEquals(ContactStatus.REQUEST_SENT, storedContact!!.status)
        assertEquals("Riya Sharma", storedContact.effectiveDisplayName)

        // Verify Activity & Requests -> Outgoing reflects the sent request
        val contactVm = ContactViewModel(repo).also { testVmStore.put("cvm", it) }
        val activityVm = ActivityCenterViewModel(
            notificationRepository = object : com.nexa.app.domain.repository.ActivityNotificationRepository {
                override fun getAllNotifications() = flowOf(emptyList<com.nexa.app.data.local.entity.ActivityNotificationEntity>())
                override fun getNotificationsByCategory(category: com.nexa.app.data.local.entity.ActivityCategory) = flowOf(emptyList<com.nexa.app.data.local.entity.ActivityNotificationEntity>())
                override fun getUnreadCount() = flowOf(0)
                override fun getUnreadCountByCategory(category: com.nexa.app.data.local.entity.ActivityCategory) = flowOf(0)
                override suspend fun postNotification(notification: com.nexa.app.data.local.entity.ActivityNotificationEntity) = 1L
                override suspend fun markAsRead(id: String) {}
                override suspend fun markAllAsRead() {}
                override suspend fun updateActionState(id: String, state: com.nexa.app.data.local.entity.ActivityActionState) {}
                override suspend fun clearReadHistory() = 0
                override suspend fun deleteNotification(id: String) {}
                override suspend fun recordGhostScreenshotAlert(peerNxId: String, peerName: String, isGhost: Boolean) = throw UnsupportedOperationException()
                override suspend fun recordGroupAlert(groupId: String, groupTitle: String, adminName: String, alertText: String, subType: com.nexa.app.data.local.entity.ActivitySubType) = throw UnsupportedOperationException()
                override suspend fun recordFileSecurityAlert(fileName: String, peerNxId: String?, peerName: String?, alertText: String, isThreat: Boolean) = throw UnsupportedOperationException()
                override suspend fun recordMissedCallAlert(peerNxId: String, peerName: String?, isVideo: Boolean, timestamp: Long) = throw UnsupportedOperationException()
            },
            contactViewModel = contactVm
        ).also { testVmStore.put("avm", it) }
        activityVm.selectFilterTab(ActivityFilterTab.REQUESTS)
        activityVm.selectRequestSubFilter(RequestSubFilter.OUTGOING)
        val outgoingItems = activityVm.classifiedItems.first { it.isNotEmpty() }
        assertEquals("NX-6ZVLL4K3", outgoingItems.first().peerNxId)

        // If connection request fails on network, executeInlineFollow MUST fail instead of faking Request Sent!
        backend.failConnectionRequest = true
        val failRes = NexaContactsActionEvaluator.executeInlineFollow(
            nxId = "NX-OTHER99",
            displayName = "Other",
            avatarUrl = null,
            followRepository = backend.followRepo(),
            contactRepository = repo
        )
        assertTrue("Network/relay failure must surface Result.failure instead of silently succeeding", failRes.isFailure)
        advanceUntilIdle()
    }

    @Test
    fun acceptAndAutoRepair_resolvesRegisteredAndThreeTierDisplayNamesInsteadOfRawNxId() = runTest(dispatcher) {
        val aliceDh = randomKeyPair()
        val bobDh = randomKeyPair()
        val backend = FakeBackend().apply {
            users["NX-6ZVLL4K3"] = UserResolveDto(
                nxId = "NX-6ZVLL4K3",
                name = "Riya Sharma",
                publicKeyHex = bobDh.second,
                dhKeyHex = bobDh.second
            )
            prekeys["NX-6ZVLL4K3"] = bobDh.second
        }
        val contactDao = InMemoryContactDao()
        val chatDao = InMemoryChatDao()
        val userDao = object : UserDao {
            private val me = UserEntity(
                nxId = "NX-ALICE01",
                fullName = "Alice Verma",
                phoneNumber = "+9100",
                age = 25,
                gender = null,
                bio = null,
                publicKeyHex = aliceDh.second,
                isVerified = true
            )
            override suspend fun saveUserProfile(user: UserEntity) = 1L
            override fun getProfileByNxIdFlow(nxId: String) = flowOf(me)
            override suspend fun getProfileByNxId(nxId: String) = me
            override suspend fun getLocalProfile() = me
            override fun getActiveUserFlow() = flowOf(me)
            override suspend fun getActiveNxId() = me.nxId
            override suspend fun countVerifiedUsers() = 1
            override suspend fun updateFullName(nxId: String, fullName: String) = 1
            override suspend fun updatePhoneNumber(nxId: String, phoneNumber: String) = 1
            override suspend fun deleteDemoProfile() = 0
            override suspend fun deleteProfileByNxId(nxId: String) = 0
            override suspend fun clearProfile() = 1
        }
        val repo = ContactRepositoryImpl(
            context = fakeContext(),
            contactDao = contactDao,
            handshakeApi = backend.handshakeApi(),
            secureStorage = testSecureStorage("NX-ALICE01", "tok_alice"),
            keystoreManager = null,
            doubleRatchetEngine = DoubleRatchetEngine(InMemoryRatchetDao()),
            authApiService = backend.authApi(),
            connectionApiService = backend.connApi("NX-ALICE01"),
            chatDao = chatDao,
            dhKeyPairProvider = { aliceDh },
            signingKeyPairProvider = { randomSignPair() },
            ioDispatcher = dispatcher,
            userDao = userDao
        )

        // Seed stale placeholder NX-6ZVLL4K3 record in both Room contacts and Home chats table
        contactDao.upsertContact(
            ContactEntity(
                nxId = "NX-6ZVLL4K3",
                displayName = "NX-6ZVLL4K3",
                publicKeyHex = bobDh.second,
                status = ContactStatus.REQUEST_RECEIVED
            )
        )
        chatDao.upsertChat(
            ChatEntity(
                conversationId = "NX-6ZVLL4K3_NX-ALICE01",
                participantNxId = "NX-6ZVLL4K3",
                participantName = "NX-6ZVLL4K3",
                lastMessageText = "Hi"
            )
        )

        // 1. Accepting connection request resolves peer registered name & updates both Contacts & Home chat
        val acceptRes = repo.acceptConnectionRequestById("req_incoming", contactDao.getContact("NX-6ZVLL4K3")!!)
        assertTrue("acceptRes failed: ${acceptRes.exceptionOrNull()}", acceptRes.isSuccess)
        assertEquals("Riya Sharma", contactDao.getContact("NX-6ZVLL4K3")!!.effectiveDisplayName)
        assertEquals("Riya Sharma", chatDao.getChatByParticipant("NX-6ZVLL4K3")!!.participantName)

        // 2. Auto-repair repairs stale placeholder contacts/chats directly via lookupUserOnNexa
        contactDao.upsertContact(
            ContactEntity(
                nxId = "NX-6ZVLL4K3",
                displayName = "NX-6ZVLL4K3",
                publicKeyHex = bobDh.second,
                status = ContactStatus.MUTUAL_FRIEND
            )
        )
        chatDao.updateParticipantName("NX-6ZVLL4K3", "NX-6ZVLL4K3")
        val repairedCount = repo.repairPlaceholderDisplayNames()
        assertTrue(repairedCount >= 1)
        assertEquals("Riya Sharma", contactDao.getContact("NX-6ZVLL4K3")!!.effectiveDisplayName)
        assertEquals("Riya Sharma", chatDao.getChatByParticipant("NX-6ZVLL4K3")!!.participantName)

        // 3. Tier 1 Custom Nickname > Tier 2 Local Address Book > Tier 3 Registered Name
        contactDao.upsertContact(
            contactDao.getContact("NX-6ZVLL4K3")!!.copy(
                deviceContactName = "Riya Office",
                customNickname = "Riya Ji"
            )
        )
        assertEquals("Riya Ji", contactDao.getContact("NX-6ZVLL4K3")!!.effectiveDisplayName)
        contactDao.upsertContact(
            contactDao.getContact("NX-6ZVLL4K3")!!.copy(customNickname = null)
        )
        assertEquals("Riya Office", contactDao.getContact("NX-6ZVLL4K3")!!.effectiveDisplayName)
    }
}
