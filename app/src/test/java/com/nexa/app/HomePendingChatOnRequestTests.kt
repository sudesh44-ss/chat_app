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
import com.nexa.app.data.local.dao.ActivityNotificationDao
import com.nexa.app.data.local.dao.ChatDao
import com.nexa.app.data.local.dao.ContactDao
import com.nexa.app.data.local.dao.RatchetDao
import com.nexa.app.data.local.entity.ActivityActionState
import com.nexa.app.data.local.entity.ActivityCategory
import com.nexa.app.data.local.entity.ActivityNotificationEntity
import com.nexa.app.data.local.entity.ChatEntity
import com.nexa.app.data.local.entity.ContactEntity
import com.nexa.app.data.local.entity.ContactStatus
import com.nexa.app.data.local.entity.FollowEdgeStatus
import com.nexa.app.data.local.entity.RatchetStateEntity
import com.nexa.app.data.local.entity.SkippedKeyEntity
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
import com.nexa.app.data.repository.ActivityNotificationRepositoryImpl
import com.nexa.app.data.repository.ContactRepositoryImpl
import com.nexa.app.domain.manager.ConnectionLifecycleBanner
import com.nexa.app.domain.manager.RequestEntrySource
import com.nexa.app.domain.manager.UnifiedConnectionRequestManager
import com.nexa.app.domain.repository.FollowRepository
import com.nexa.app.domain.repository.PeerFollowSummary
import com.nexa.app.presentation.contacts.NexaContactsActionEvaluator
import com.nexa.app.presentation.qr.QrProfilePrivacyEvaluator
import com.nexa.app.presentation.qr.QrScannedProfilePreview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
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

@OptIn(ExperimentalCoroutinesApi::class)
class HomePendingChatOnRequestTests {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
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
        override suspend fun isUserBlocked(nxId: String) = false
        override fun isUserBlockedSync(nxId: String) = false
        override suspend fun getBlockedContactsList() = emptyList<ContactEntity>()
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
        override suspend fun upsertChat(chat: ChatEntity): Long { chats[chat.conversationId] = chat; flow.value = chats.values.toList(); return 1L }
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

    private class InMemoryActivityDao : ActivityNotificationDao {
        private val flow = MutableStateFlow<List<ActivityNotificationEntity>>(emptyList())
        override suspend fun insertNotification(notification: ActivityNotificationEntity): Long {
            flow.value = listOf(notification) + flow.value.filterNot { it.id == notification.id }
            return 1L
        }
        override suspend fun insertNotifications(notifications: List<ActivityNotificationEntity>): List<Long> = emptyList()
        override fun getAllNotifications(): Flow<List<ActivityNotificationEntity>> = flow
        override suspend fun getById(id: String): ActivityNotificationEntity? = flow.value.firstOrNull { it.id == id }
        override fun getNotificationsByCategory(category: ActivityCategory): Flow<List<ActivityNotificationEntity>> = flowOf(emptyList())
        override fun getUnreadCount(): Flow<Int> = flowOf(0)
        override fun getUnreadCountByCategory(category: ActivityCategory): Flow<Int> = flowOf(0)
        override suspend fun markAsRead(id: String) = 1
        override suspend fun markAllAsRead() = 1
        override suspend fun updateActionState(id: String, state: ActivityActionState) = 1
        override suspend fun deleteNotification(id: String) = 1
        override suspend fun getNotificationsForGroup(groupId: String) = emptyList<ActivityNotificationEntity>()
        override suspend fun clearReadHistory() = 0
        override suspend fun clearAll() = 0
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

    private class MockBackend {
        val users = mutableMapOf<String, UserResolveDto>()
        val prekeys = mutableMapOf<String, String>()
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
                val key = prekeys[nxId.uppercase()] ?: "cc".repeat(32)
                return PrekeyBundle(nxId = nxId, deviceId = "dev_$nxId", identityKeyHex = key, signingKeyHex = key, signedPrekeyHex = key, signedPrekeySignatureHex = "00")
            }
            override suspend fun claimPrekey(targetNxId: String, targetDeviceId: String?, claimId: String) = getUserPrekey(targetNxId)
            override suspend fun dispatchHandshake(request: DispatchRequestDto) = true
            override suspend fun getPendingRequests(nxId: String): List<HandshakeEnvelope> = emptyList()
            override suspend fun registerPrekeyBundle(bundle: PrekeyBundle) = true
        }

        fun connApi(myNxId: String) = object : ConnectionApiService {
            override suspend fun discoverUser(sessionToken: String, nxId: String): Result<DiscoveredUserDto> {
                val u = users[nxId.uppercase()] ?: return Result.failure(IOException("404"))
                return Result.success(DiscoveredUserDto(u.nxId, u.name, u.avatarUrl, u.bio, u.publicKeyHex.orEmpty(), u.dhKeyHex))
            }
            override suspend fun sendRequest(sessionToken: String, recipientNxId: String, introMessage: String?): Result<ConnectionRequestItemDto> {
                val item = ConnectionRequestItemDto("req_${myNxId}_$recipientNxId", myNxId, recipientNxId, introMessage, "PENDING", 1000L, 9999999999999L)
                return Result.success(item)
            }
            override suspend fun getIncomingRequests(sessionToken: String, limit: Int, offset: Int) = Result.success(emptyList<ConnectionRequestItemDto>())
            override suspend fun getOutgoingRequests(sessionToken: String, limit: Int, offset: Int) = Result.success(emptyList<ConnectionRequestItemDto>())
            override suspend fun acceptRequest(sessionToken: String, requestId: String) = Result.success(true)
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
            override suspend fun followUser(targetNxId: String, displayName: String?, avatarUrl: String?) =
                Result.success(FollowStatsDto(targetNxId, followStatus = FollowEdgeStatus.PENDING_APPROVAL))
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

    private fun createAliceSetup(backend: MockBackend): Triple<ContactRepositoryImpl, InMemoryChatDao, UnifiedConnectionRequestManager> {
        val dhPriv = X25519.generatePrivateKey()
        val dhPubHex = X25519.publicFromPrivate(dhPriv).joinToString("") { "%02x".format(it) }
        val signSeed = ByteArray(32) { 0x44 }
        val signPubHex = Ed25519Signer.derivePublicKey(signSeed).joinToString("") { byte -> "%02x".format(byte) }
        backend.prekeys["NX-ALICE01"] = dhPubHex

        val contactDao = InMemoryContactDao()
        val chatDao = InMemoryChatDao()
        val activityRepo = ActivityNotificationRepositoryImpl(InMemoryActivityDao())
        val repo = ContactRepositoryImpl(
            context = fakeContext(),
            contactDao = contactDao,
            handshakeApi = backend.handshakeApi(),
            secureStorage = testSecureStorage("NX-ALICE01", "tok_alice"),
            doubleRatchetEngine = DoubleRatchetEngine(InMemoryRatchetDao()),
            authApiService = backend.authApi(),
            connectionApiService = backend.connApi("NX-ALICE01"),
            chatDao = chatDao,
            dhKeyPairProvider = { dhPriv to dhPubHex },
            signingKeyPairProvider = { signSeed to signPubHex },
            ioDispatcher = dispatcher,
            activityNotificationRepository = activityRepo
        )
        val manager = UnifiedConnectionRequestManager(
            contactRepository = repo,
            followRepository = backend.followRepo(),
            activityNotificationRepository = activityRepo,
            ioDispatcher = dispatcher
        )
        repo.onConnectionAcceptedEvent = { nxId, name, isSelf ->
            manager.recordAcceptedEvent(nxId, name, isSelf)
        }
        return Triple(repo, chatDao, manager)
    }

    @Test
    fun testSendingRequestFromAllThreeEntryPointsImmediatelyCreatesSingleHomeChatCard() = runTest(dispatcher) {
        val backend = MockBackend().apply {
            users["NX-QR101"] = UserResolveDto(nxId = "NX-QR101", name = "Aarav QR", dhKeyHex = "dd".repeat(32))
            users["NX-FC102"] = UserResolveDto(nxId = "NX-FC102", name = "Diya Lookup", dhKeyHex = "ee".repeat(32))
            users["NX-CT103"] = UserResolveDto(nxId = "NX-CT103", name = "Kabir Contacts", dhKeyHex = "ff".repeat(32))
        }
        val (repo, chatDao, manager) = createAliceSetup(backend)
        val followRepo = backend.followRepo()

        // 1. QR Scan
        QrProfilePrivacyEvaluator.performPopupFollow(
            preview = QrScannedProfilePreview("NX-QR101", "Aarav QR", "Aarav QR", null, null, null),
            followRepository = followRepo,
            contactRepository = repo,
            requestManager = manager,
            source = RequestEntrySource.QR_SCAN
        )
        // 2. Find & Connect with custom display name override
        QrProfilePrivacyEvaluator.performPopupFollow(
            preview = QrScannedProfilePreview("NX-FC102", "Diya Library", "Diya Lookup", null, null, null, customEnteredName = "Diya Library"),
            followRepository = followRepo,
            contactRepository = repo,
            requestManager = manager,
            source = RequestEntrySource.FIND_AND_CONNECT
        )
        // 3. Contacts List inline + Follow
        NexaContactsActionEvaluator.executeInlineFollowOutcome(
            nxId = "NX-CT103",
            displayName = "Kabir Contacts",
            avatarUrl = null,
            followRepository = followRepo,
            contactRepository = repo,
            requestManager = manager
        )
        advanceUntilIdle()

        val homeChats = chatDao.getChatsFlow().first()
        assertEquals(3, homeChats.size)

        val qrChat = homeChats.first { it.participantNxId == "NX-QR101" }
        assertEquals("NX-ALICE01_NX-QR101", qrChat.conversationId)
        assertEquals("Aarav QR", qrChat.participantName)
        assertEquals("Request sent · Waiting for acceptance", qrChat.lastMessageText)
        assertEquals(ContactStatus.REQUEST_SENT, repo.getContact("NX-QR101")?.status)

        val fcChat = homeChats.first { it.participantNxId == "NX-FC102" }
        assertEquals("NX-ALICE01_NX-FC102", fcChat.conversationId)
        assertEquals("Diya Library", fcChat.participantName)
        assertEquals("Request sent · Waiting for acceptance", fcChat.lastMessageText)

        val ctChat = homeChats.first { it.participantNxId == "NX-CT103" }
        assertEquals("NX-ALICE01_NX-CT103", ctChat.conversationId)
        assertEquals("Kabir Contacts", ctChat.participantName)
        assertEquals("Request sent · Waiting for acceptance", ctChat.lastMessageText)

        // Duplicate dispatch must NOT create duplicate rows on Home Screen
        manager.dispatchRequest("NX-QR101", "Aarav QR", source = RequestEntrySource.QR_SCAN)
        advanceUntilIdle()
        assertEquals(3, chatDao.getChatsFlow().first().size)
    }

    @Test
    fun testRecipientAcceptUpdatesExistingHomeCardInPlaceWithoutDuplicatesAndTriggersBanner() = runTest(dispatcher) {
        val backend = MockBackend().apply {
            users["NX-RIYA001"] = UserResolveDto(nxId = "NX-RIYA001", name = "Riya Sharma", dhKeyHex = "22".repeat(32))
        }
        val (repo, chatDao, manager) = createAliceSetup(backend)

        val banners = mutableListOf<ConnectionLifecycleBanner>()
        val job = launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) { manager.lifecycleBanners.collect { banners.add(it) } }

        // Dispatch request -> Home row created immediately with Pending status
        manager.dispatchRequest(
            targetNxId = "NX-RIYA001",
            displayName = "Riya Sharma",
            source = RequestEntrySource.FIND_AND_CONNECT
        )
        advanceUntilIdle()

        val beforeAccept = chatDao.getChatsFlow().first()
        assertEquals(1, beforeAccept.size)
        assertEquals("Request sent · Waiting for acceptance", beforeAccept.first().lastMessageText)
        assertEquals(ContactStatus.REQUEST_SENT, repo.getContact("NX-RIYA001")?.status)

        // Simulate recipient accepting on backend & realtime WebSocket push arriving at Sender
        backend.connections.add(ConnectionItemDto("NX-RIYA001", "Riya Sharma", publicKeyHex = "22".repeat(32), dhKeyHex = "22".repeat(32)))
        repo.handleRealtimeConnectionEvent(
            "PACKET_CONNECTION_ACCEPTED",
            """{"user_a_nx_id":"NX-ALICE01","user_b_nx_id":"NX-RIYA001","user_b_display_name":"Riya Sharma"}"""
        )
        advanceUntilIdle()
        job.cancel()

        val afterAccept = chatDao.getChatsFlow().first()
        assertEquals("Same Home card must update in place without duplicates", 1, afterAccept.size)
        val promotedChat = afterAccept.first()
        assertEquals("NX-ALICE01_NX-RIYA001", promotedChat.conversationId)
        assertEquals("Riya Sharma", promotedChat.participantName)
        assertEquals("Request accepted · Say hi!", promotedChat.lastMessageText)
        assertEquals(ContactStatus.MUTUAL_FRIEND, repo.getContact("NX-RIYA001")?.status)
        assertFalse(repo.getContact("NX-RIYA001")?.status == ContactStatus.REQUEST_SENT)

        val acceptedBanner = banners.filterIsInstance<ConnectionLifecycleBanner.RequestAccepted>().firstOrNull { !it.isSelfAccepting }
        assertNotNull(acceptedBanner)
        assertEquals("🎉 Riya Sharma accepted your request!", acceptedBanner!!.bannerText)
    }

    @Test
    fun testExistingFirstMessagePreservedWhenRequestIsAccepted() = runTest(dispatcher) {
        val backend = MockBackend().apply {
            users["NX-RIYA001"] = UserResolveDto(nxId = "NX-RIYA001", name = "Riya Sharma", dhKeyHex = "22".repeat(32))
        }
        val (repo, chatDao, manager) = createAliceSetup(backend)

        manager.dispatchRequest(
            targetNxId = "NX-RIYA001",
            displayName = "Riya Sharma",
            source = RequestEntrySource.CONTACTS_LIST
        )
        advanceUntilIdle()

        // Sender types and sends a first message into the chat before Riya accepts
        val existingRow = chatDao.getChatByParticipant("NX-RIYA001")!!
        chatDao.upsertChat(existingRow.copy(lastMessageText = "Hey Riya, catch up soon!", lastMessageId = "msg_1"))

        backend.connections.add(ConnectionItemDto("NX-RIYA001", "Riya Sharma", publicKeyHex = "22".repeat(32), dhKeyHex = "22".repeat(32)))
        repo.handleRealtimeConnectionEvent(
            "CONNECTION_REQUEST_ACCEPTED",
            """{"user_a_nx_id":"NX-ALICE01","user_b_nx_id":"NX-RIYA001","user_b_display_name":"Riya Sharma"}"""
        )
        advanceUntilIdle()

        val chats = chatDao.getChatsFlow().first()
        assertEquals(1, chats.size)
        assertEquals("Hey Riya, catch up soon!", chats.first().lastMessageText)
        assertEquals(ContactStatus.MUTUAL_FRIEND, repo.getContact("NX-RIYA001")?.status)
    }
}
