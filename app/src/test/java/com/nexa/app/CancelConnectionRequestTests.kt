package com.nexa.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.google.crypto.tink.subtle.X25519
import com.nexa.app.core.crypto.DoubleRatchetEngine
import com.nexa.app.core.crypto.Ed25519Signer
import com.nexa.app.core.crypto.PrekeyBundle
import com.nexa.app.core.model.HandshakeEnvelope
import com.nexa.app.core.network.ConnectionState
import com.nexa.app.core.proto.NexaWirePacket
import com.nexa.app.core.security.SecureStorage
import com.nexa.app.data.local.dao.ActivityNotificationDao
import com.nexa.app.data.local.dao.ChatDao
import com.nexa.app.data.local.dao.ContactDao
import com.nexa.app.data.local.dao.RatchetDao
import com.nexa.app.data.local.entity.ActivityActionState
import com.nexa.app.data.local.entity.ActivityCategory
import com.nexa.app.data.local.entity.ActivityNotificationEntity
import com.nexa.app.data.local.entity.ActivitySubType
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
import com.nexa.app.domain.manager.RequestEntrySource
import com.nexa.app.domain.manager.UnifiedConnectionRequestManager
import com.nexa.app.domain.model.ChatConversation
import com.nexa.app.domain.model.Message
import com.nexa.app.domain.model.MessageStatus
import com.nexa.app.domain.model.TransportType
import com.nexa.app.domain.repository.ChatRepository
import com.nexa.app.domain.repository.FollowRepository
import com.nexa.app.domain.repository.PeerFollowSummary
import com.nexa.app.presentation.activity.ActivityCenterViewModel
import com.nexa.app.presentation.activity.ActivityFilterTab
import com.nexa.app.presentation.activity.RequestSubFilter
import com.nexa.app.presentation.chat.ChatUiEvent
import com.nexa.app.presentation.chat.ChatViewModel
import com.nexa.app.presentation.contacts.ContactViewModel
import com.nexa.app.presentation.contacts.NexaContactRowActionState
import com.nexa.app.presentation.contacts.NexaContactsActionEvaluator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class CancelConnectionRequestTests {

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
        override suspend fun deleteNotification(id: String): Int {
            val prev = flow.value.size
            flow.value = flow.value.filterNot { it.id == id }
            return prev - flow.value.size
        }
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

    private class RelayBackend {
        val users = mutableMapOf<String, UserResolveDto>()
        val prekeys = mutableMapOf<String, String>()
        val activeRequests = mutableListOf<ConnectionRequestItemDto>()
        val cancelCalls = mutableListOf<String>()
        val followUnfollowCalls = mutableListOf<String>()

        fun authApi() = object : AuthApiService {
            override suspend fun lookupUser(nxId: String?, phone: String?, sessionToken: String?) =
                nxId?.uppercase()?.let { users[it] }?.let { Result.success(it) } ?: Result.failure(IOException("USER_NOT_FOUND_CONFIRMED"))
            override suspend fun resolveUser(target: String, sessionToken: String?) =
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
                val item = ConnectionRequestItemDto(
                    id = "req_${myNxId}_${recipientNxId.uppercase()}_${System.nanoTime()}",
                    senderNxId = myNxId,
                    recipientNxId = recipientNxId.uppercase(),
                    introMessage = introMessage,
                    status = "PENDING",
                    createdAt = 1000L,
                    expiresAt = 9999999999999L
                )
                activeRequests.add(item)
                return Result.success(item)
            }
            override suspend fun getIncomingRequests(sessionToken: String, limit: Int, offset: Int) =
                Result.success(activeRequests.filter { it.recipientNxId.equals(myNxId, true) && it.status == "PENDING" })
            override suspend fun getOutgoingRequests(sessionToken: String, limit: Int, offset: Int) =
                Result.success(activeRequests.filter { it.senderNxId.equals(myNxId, true) && it.status == "PENDING" })
            override suspend fun acceptRequest(sessionToken: String, requestId: String) = Result.success(true)
            override suspend fun rejectRequest(sessionToken: String, requestId: String) = Result.success(true)
            override suspend fun cancelRequest(sessionToken: String, requestId: String): Result<Boolean> {
                cancelCalls.add(requestId)
                activeRequests.removeAll { it.id == requestId }
                return Result.success(true)
            }
            override suspend fun cancelRequestForPeer(sessionToken: String, recipientNxId: String, requestId: String?): Result<Boolean> {
                cancelCalls.add(requestId ?: recipientNxId)
                activeRequests.removeAll {
                    (requestId != null && it.id == requestId) ||
                        (it.senderNxId.equals(myNxId, true) && it.recipientNxId.equals(recipientNxId, true))
                }
                return Result.success(true)
            }
            override suspend fun getConnections(sessionToken: String, limit: Int, offset: Int) = Result.success(emptyList<ConnectionItemDto>())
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
            override suspend fun unfollowUser(targetNxId: String): Result<FollowStatsDto> {
                followUnfollowCalls.add(targetNxId)
                return Result.success(FollowStatsDto(targetNxId))
            }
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

    private fun stubChatRepository(): ChatRepository = object : ChatRepository {
        override fun getMessages(conversationId: String): Flow<List<Message>> = flowOf(emptyList())
        override fun getConversations(): Flow<List<ChatConversation>> = flowOf(emptyList())
        override suspend fun sendMessage(recipientNxId: String, text: String, transport: TransportType, destinationPhone: String?): Result<Message> =
            Result.failure(UnsupportedOperationException())
        override suspend fun markConversationRead(conversationId: String) {}
        override suspend fun createOrGetConversation(participantNxId: String, participantName: String?): ChatConversation =
            ChatConversation("NX-ALICE01_$participantNxId", participantNxId, participantName ?: participantNxId, "", 0L, 0)
        override fun startConnection() {}
        override fun stopConnection() {}
        override fun getConnectionState(): StateFlow<ConnectionState> = MutableStateFlow(ConnectionState.Connected)
        override suspend fun handleIncomingDataSmsPacket(packet: NexaWirePacket) {}
        override fun sendTypingIndicator(recipientNxId: String, conversationId: String, isTyping: Boolean) {}
        override fun getTypingEvents(): Flow<Pair<String, Boolean>> = emptyFlow()
    }

    private fun buildRepo(
        nxId: String,
        backend: RelayBackend,
        contactDao: InMemoryContactDao = InMemoryContactDao(),
        chatDao: InMemoryChatDao = InMemoryChatDao(),
        activityDao: InMemoryActivityDao = InMemoryActivityDao()
    ): Pair<ContactRepositoryImpl, ActivityNotificationRepositoryImpl> {
        val dhPriv = X25519.generatePrivateKey()
        val dhPubHex = X25519.publicFromPrivate(dhPriv).joinToString("") { "%02x".format(it) }
        val signSeed = ByteArray(32) { 0x33 }
        val signPubHex = Ed25519Signer.derivePublicKey(signSeed).joinToString("") { b -> "%02x".format(b) }
        backend.prekeys[nxId.uppercase()] = dhPubHex

        val notifRepo = ActivityNotificationRepositoryImpl(activityDao)
        val repo = ContactRepositoryImpl(
            context = fakeContext(),
            contactDao = contactDao,
            handshakeApi = backend.handshakeApi(),
            secureStorage = testSecureStorage(nxId, "tok_$nxId"),
            doubleRatchetEngine = DoubleRatchetEngine(InMemoryRatchetDao()),
            authApiService = backend.authApi(),
            connectionApiService = backend.connApi(nxId),
            chatDao = chatDao,
            dhKeyPairProvider = { dhPriv to dhPubHex },
            signingKeyPairProvider = { signSeed to signPubHex },
            ioDispatcher = dispatcher,
            activityNotificationRepository = notifRepo
        )
        return repo to notifRepo
    }

    @Test
    fun testCancelOutgoingFromChatBannerRevokesBackendAndRecipientIncomingFeedAndAllowsRefollow() = runTest(dispatcher) {
        val backend = RelayBackend().apply {
            users["NX-ALICE01"] = UserResolveDto(nxId = "NX-ALICE01", name = "Alice Verma", dhKeyHex = "11".repeat(32))
            users["NX-RIYA001"] = UserResolveDto(nxId = "NX-RIYA001", name = "Riya Sharma", dhKeyHex = "22".repeat(32))
        }
        val aliceContactDao = InMemoryContactDao()
        val aliceChatDao = InMemoryChatDao()
        val (aliceRepo, aliceNotifRepo) = buildRepo("NX-ALICE01", backend, aliceContactDao, aliceChatDao)
        val (riyaRepo, riyaNotifRepo) = buildRepo("NX-RIYA001", backend)

        val followRepo = backend.followRepo()
        val aliceManager = UnifiedConnectionRequestManager(
            contactRepository = aliceRepo,
            followRepository = followRepo,
            activityNotificationRepository = aliceNotifRepo,
            ioDispatcher = dispatcher
        )

        val aliceContactVm = ContactViewModel(aliceRepo).also { testVmStore.put("aliceCvm", it) }
        val riyaContactVm = ContactViewModel(riyaRepo).also { testVmStore.put("riyaCvm", it) }
        val aliceActivityVm = ActivityCenterViewModel(aliceNotifRepo, aliceContactVm, followRepo).also { testVmStore.put("aliceAvm", it) }
        val riyaActivityVm = ActivityCenterViewModel(riyaNotifRepo, riyaContactVm, followRepo).also { testVmStore.put("riyaAvm", it) }

        val chatVm = ChatViewModel(
            chatRepository = stubChatRepository(),
            contactRepository = aliceRepo,
            chatDao = aliceChatDao,
            followRepository = followRepo,
            ioDispatcher = dispatcher,
            unifiedConnectionRequestManager = aliceManager
        ).also { testVmStore.put("chatVm", it) }

        // 1. Alice sends request -> ChatScreen banner shows "⏳ Request Sent", Riya sees incoming card
        aliceManager.dispatchRequest("NX-RIYA001", "Riya Sharma", source = RequestEntrySource.FIND_AND_CONNECT)
        advanceUntilIdle()

        chatVm.onEvent(ChatUiEvent.Init("NX-ALICE01_NX-RIYA001", "NX-RIYA001", "Riya Sharma"))
        advanceUntilIdle()
        assertTrue(chatVm.uiState.value.isConnectionRequestPending)
        assertEquals(ContactStatus.REQUEST_SENT, chatVm.uiState.value.contactStatus)
        assertEquals("Request sent · Waiting for acceptance", aliceChatDao.getChatsFlow().first().first().lastMessageText)

        riyaRepo.handleRealtimeConnectionEvent(
            "PACKET_CONNECTION_REQUEST",
            """{"sender_nx_id":"NX-ALICE01","sender_display_name":"Alice Verma","recipient_nx_id":"NX-RIYA001"}"""
        )
        advanceUntilIdle()
        assertEquals(1, riyaContactVm.uiState.value.pendingCount)
        assertEquals(1, backend.activeRequests.size)

        // 2. Tap Request Sent -> Confirm Dialog -> Dismiss ("No, Keep Request") -> still Pending
        chatVm.onEvent(ChatUiEvent.PromptCancelOutgoingRequest)
        assertTrue(chatVm.uiState.value.showCancelRequestDialog)
        chatVm.onEvent(ChatUiEvent.DismissCancelOutgoingRequestDialog)
        assertFalse(chatVm.uiState.value.showCancelRequestDialog)
        assertTrue(chatVm.uiState.value.isConnectionRequestPending)

        // 3. Confirm "Yes, Cancel Request" -> flips to + Follow, removes Outgoing & Backend, revokes Recipient incoming
        chatVm.onEvent(ChatUiEvent.PromptCancelOutgoingRequest)
        chatVm.onEvent(ChatUiEvent.ConfirmCancelOutgoingRequest)
        advanceUntilIdle()

        assertFalse(chatVm.uiState.value.showCancelRequestDialog)
        assertFalse(chatVm.uiState.value.isConnectionRequestPending)
        assertNull(chatVm.uiState.value.contactStatus)
        assertNull(aliceRepo.getContact("NX-RIYA001"))
        assertEquals(1, backend.cancelCalls.size)
        assertTrue(backend.activeRequests.isEmpty())
        assertTrue(backend.followUnfollowCalls.contains("NX-RIYA001"))

        val updatedHomeRow = aliceChatDao.getChatsFlow().first().first()
        assertEquals("Cancelled · Not connected yet", updatedHomeRow.lastMessageText)

        // Contacts pill flips back to "+ Follow"
        val rowStateAfterCancel = NexaContactsActionEvaluator.resolveRowActionState(
            nxId = "NX-RIYA001",
            mutualContacts = aliceContactVm.uiState.value.mutualFriends,
            pendingSentContacts = aliceContactVm.uiState.value.pendingSent
        )
        assertEquals(NexaContactRowActionState.FOLLOW, rowStateAfterCancel)

        // Recipient receives PACKET_CONNECTION_CANCELLED -> Incoming request disappears
        riyaRepo.handleRealtimeConnectionEvent(
            "PACKET_CONNECTION_CANCELLED",
            """{"sender_nx_id":"NX-ALICE01","recipient_nx_id":"NX-RIYA001"}"""
        )
        advanceUntilIdle()
        assertEquals(0, riyaContactVm.uiState.value.pendingCount)
        riyaActivityVm.selectFilterTab(ActivityFilterTab.REQUESTS)
        riyaActivityVm.selectRequestSubFilter(RequestSubFilter.INCOMING)
        advanceUntilIdle()
        val remainingIncoming = riyaActivityVm.classifiedItems.first()
        assertTrue(remainingIncoming.none { it.subType == ActivitySubType.INCOMING_REQUEST })

        // 4. Alice taps "+ Follow" directly from the top chat banner to re-send!
        chatVm.onEvent(ChatUiEvent.RequestFollowFromBanner)
        advanceUntilIdle()
        assertTrue(chatVm.uiState.value.isConnectionRequestPending)
        assertEquals(ContactStatus.REQUEST_SENT, chatVm.uiState.value.contactStatus)
        assertEquals(1, backend.activeRequests.size)
        assertEquals(1, aliceChatDao.getChatsFlow().first().size)
    }

    @Test
    fun testCancelFromActivityCenterOutgoingAlsoRevokesBackendAndFollowState() = runTest(dispatcher) {
        val backend = RelayBackend().apply {
            users["NX-RIYA001"] = UserResolveDto(nxId = "NX-RIYA001", name = "Riya Sharma", dhKeyHex = "22".repeat(32))
        }
        val (aliceRepo, aliceNotifRepo) = buildRepo("NX-ALICE01", backend)
        val followRepo = backend.followRepo()
        val aliceManager = UnifiedConnectionRequestManager(aliceRepo, followRepo, aliceNotifRepo, dispatcher)
        val aliceContactVm = ContactViewModel(aliceRepo).also { testVmStore.put("cvm2", it) }
        val aliceActivityVm = ActivityCenterViewModel(aliceNotifRepo, aliceContactVm, followRepo).also { testVmStore.put("avm2", it) }

        aliceManager.dispatchRequest("NX-RIYA001", "Riya Sharma", source = RequestEntrySource.CONTACTS_LIST)
        advanceUntilIdle()

        aliceActivityVm.selectFilterTab(ActivityFilterTab.REQUESTS)
        aliceActivityVm.selectRequestSubFilter(RequestSubFilter.OUTGOING)
        val outgoingItem = aliceActivityVm.classifiedItems
            .first { list -> list.any { it.subType == ActivitySubType.OUTGOING_REQUEST } }
            .first { it.subType == ActivitySubType.OUTGOING_REQUEST }

        aliceActivityVm.cancelOutgoingRequest(outgoingItem)
        advanceUntilIdle()

        assertTrue(backend.activeRequests.isEmpty())
        assertEquals(1, backend.cancelCalls.size)
        assertNull(aliceRepo.getContact("NX-RIYA001"))
    }
}
