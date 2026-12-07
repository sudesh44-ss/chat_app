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
import com.nexa.app.data.local.dao.ContactDao
import com.nexa.app.data.local.dao.RatchetDao
import com.nexa.app.data.local.entity.ActivityActionState
import com.nexa.app.data.local.entity.ActivityCategory
import com.nexa.app.data.local.entity.ActivityNotificationEntity
import com.nexa.app.data.local.entity.ActivitySubType
import com.nexa.app.data.local.entity.ContactEntity
import com.nexa.app.data.local.entity.ContactStatus
import com.nexa.app.data.local.entity.RatchetStateEntity
import com.nexa.app.data.local.entity.SkippedKeyEntity
import com.nexa.app.data.remote.api.AuthApiService
import com.nexa.app.data.remote.api.ConnectionApiService
import com.nexa.app.data.remote.api.HandshakeApi
import com.nexa.app.data.remote.dto.BlockedUserItemDto
import com.nexa.app.data.remote.dto.ConnectionItemDto
import com.nexa.app.data.remote.dto.ConnectionRequestItemDto
import com.nexa.app.data.remote.dto.DiscoveredUserDto
import com.nexa.app.data.remote.dto.DispatchRequestDto
import com.nexa.app.data.remote.dto.FirebaseVerifyRequestDto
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
import com.nexa.app.domain.model.ChatConversation
import com.nexa.app.domain.model.Message
import com.nexa.app.domain.model.MessageStatus
import com.nexa.app.domain.model.MessageType
import com.nexa.app.domain.model.TransportType
import com.nexa.app.domain.repository.ActivityNotificationRepository
import com.nexa.app.domain.repository.ChatRepository
import com.nexa.app.domain.repository.NexaUserLookupResult
import com.nexa.app.presentation.activity.ActivityCenterViewModel
import com.nexa.app.presentation.activity.ActivityFilterTab
import com.nexa.app.presentation.activity.RequestSubFilter
import com.nexa.app.presentation.chat.ChatUiEvent
import com.nexa.app.presentation.chat.ChatViewModel
import com.nexa.app.presentation.contacts.ContactViewModel
import com.nexa.app.presentation.dashboard.components.NewEncryptedConversationValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.security.SecureRandom
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class NewConversationAndPendingRequestUnitTests {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val testViewModelStore = androidx.lifecycle.ViewModelStore()

    private fun <T : androidx.lifecycle.ViewModel> trackVm(key: String, vm: T): T {
        testViewModelStore.put(key, vm)
        return vm
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        testViewModelStore.clear()
        mainDispatcher.scheduler.advanceUntilIdle()
        Dispatchers.resetMain()
    }

    @Test
    fun eitherOrValidation_enablesStartChatWithNxIdAloneOrPhoneAlone_andBlocksEmptyOrMalformed() {
        // Both empty -> disabled
        assertFalse(NewEncryptedConversationValidator.canStartConversation("", ""))
        // Malformed inputs -> disabled
        assertFalse(NewEncryptedConversationValidator.canStartConversation("BAD", ""))
        assertFalse(NewEncryptedConversationValidator.canStartConversation("", "123"))
        // Either valid NX-ID alone OR valid Phone alone -> enabled (never both compulsory)
        assertTrue(NewEncryptedConversationValidator.canStartConversation("NX-29AB731Q", ""))
        assertTrue(NewEncryptedConversationValidator.canStartConversation("  nx-29ab731q ", ""))
        assertTrue(NewEncryptedConversationValidator.canStartConversation("", "9876543210"))
        assertTrue(NewEncryptedConversationValidator.canStartConversation("", "+919876543210"))
        assertEquals("+919876543210", NewEncryptedConversationValidator.normalizePhoneInput("9876543210"))
    }

    @Test
    fun lookupUserOnNexa_rejectsNonExistentAndSelf_andResolvesByNxIdAndPhone() = runBlocking {
        val backend = FakeDirectoryBackend()
        backend.usersByNxId["NX-ALICE01"] = UserResolveDto(nxId = "NX-ALICE01", name = "Alice", publicKeyHex = "aa")
        backend.usersByNxId["NX-29AB731Q"] = UserResolveDto(nxId = "NX-29AB731Q", name = "Ravi", publicKeyHex = "bb")
        backend.usersByPhone["+919876543210"] = backend.usersByNxId["NX-29AB731Q"]!!

        val aliceContactDao = ReactiveInMemoryContactDao()
        val aliceRepo = ContactRepositoryImpl(
            context = FakeAndroidContext(),
            contactDao = aliceContactDao,
            handshakeApi = FakeHandshakeApi(),
            secureStorage = testSecureStorage("NX-ALICE01", "tok_alice"),
            keystoreManager = null,
            doubleRatchetEngine = DoubleRatchetEngine(InMemoryRatchetDao()),
            authApiService = backend.asAuthApi(),
            connectionApiService = backend.asConnApi(),
            dhKeyPairProvider = { randomDhPair() },
            signingKeyPairProvider = { randomSignPair() }
        )

        // 1. Unknown NX-ID -> NotFound
        val badNx = aliceRepo.lookupUserOnNexa("NX-DOESNOTEXIST", null)
        assertTrue(badNx is NexaUserLookupResult.NotFound)

        // 2. Unknown phone -> NotFound
        val badPhone = aliceRepo.lookupUserOnNexa(null, "+919000000000")
        assertTrue(badPhone is NexaUserLookupResult.NotFound)

        // 3. Own NX-ID -> SelfAccount
        val selfRes = aliceRepo.lookupUserOnNexa("NX-ALICE01", null)
        assertTrue(selfRes is NexaUserLookupResult.SelfAccount)

        // 4. Valid NX-ID -> Found
        val foundByNx = aliceRepo.lookupUserOnNexa("nx-29ab731q", null) as NexaUserLookupResult.Found
        assertEquals("NX-29AB731Q", foundByNx.nxId)
        assertEquals("Ravi", foundByNx.displayName)

        // 5. Fallback Phone Number -> Found
        val foundByPhone = aliceRepo.lookupUserOnNexa(null, "+919876543210") as NexaUserLookupResult.Found
        assertEquals("NX-29AB731Q", foundByPhone.nxId)
        assertEquals("Ravi", foundByPhone.displayName)
    }

    @Test
    fun firstMessageHiii_sendsRequest_updatesHomePendingAndActivity_andAcceptClearsPending() = runBlocking {
        val backend = FakeDirectoryBackend()
        val aliceDh = randomDhPair()
        val bobDh = randomDhPair()
        backend.usersByNxId["NX-ALICE01"] = UserResolveDto(nxId = "NX-ALICE01", name = "Alice", publicKeyHex = aliceDh.second)
        backend.usersByNxId["NX-BOB02"] = UserResolveDto(nxId = "NX-BOB02", name = "Bob", publicKeyHex = bobDh.second)
        backend.prekeys["NX-ALICE01"] = aliceDh.second
        backend.prekeys["NX-BOB02"] = bobDh.second

        val aliceContactDao = ReactiveInMemoryContactDao()
        val bobContactDao = ReactiveInMemoryContactDao()
        val aliceRatchet = DoubleRatchetEngine(InMemoryRatchetDao())
        val bobRatchet = DoubleRatchetEngine(InMemoryRatchetDao())

        val aliceContactRepo = ContactRepositoryImpl(
            context = FakeAndroidContext(),
            contactDao = aliceContactDao,
            handshakeApi = backend.asHandshakeApi(),
            secureStorage = testSecureStorage("NX-ALICE01", "tok_alice"),
            keystoreManager = null,
            doubleRatchetEngine = aliceRatchet,
            authApiService = backend.asAuthApi(),
            connectionApiService = backend.asConnApi("NX-ALICE01"),
            dhKeyPairProvider = { aliceDh },
            signingKeyPairProvider = { randomSignPair() },
            ioDispatcher = mainDispatcher
        )

        val bobContactRepo = ContactRepositoryImpl(
            context = FakeAndroidContext(),
            contactDao = bobContactDao,
            handshakeApi = backend.asHandshakeApi(),
            secureStorage = testSecureStorage("NX-BOB02", "tok_bob"),
            keystoreManager = null,
            doubleRatchetEngine = bobRatchet,
            authApiService = backend.asAuthApi(),
            connectionApiService = backend.asConnApi("NX-BOB02"),
            dhKeyPairProvider = { bobDh },
            signingKeyPairProvider = { randomSignPair() },
            ioDispatcher = mainDispatcher
        )

        val chatRepo = FakeChatRepository("NX-ALICE01")
        val chatVm = trackVm(
            "chatVm",
            ChatViewModel(
                chatRepository = chatRepo,
                contactRepository = aliceContactRepo,
                ioDispatcher = mainDispatcher
            )
        )

        chatVm.onEvent(ChatUiEvent.Init("conv_alice_bob", "NX-BOB02", "Bob"))
        assertFalse(chatVm.uiState.value.isConnectionRequestPending)

        // User A types & sends first message "hiii"
        chatVm.onEvent(ChatUiEvent.OnInputTextChanged("hiii"))
        chatVm.onEvent(ChatUiEvent.SendMessage)

        kotlinx.coroutines.withTimeout(5000L) {
            while (chatRepo.sentMessages.isEmpty() ||
                aliceContactDao.getContact("NX-BOB02")?.status != ContactStatus.REQUEST_SENT ||
                backend.requests.isEmpty()
            ) {
                kotlinx.coroutines.delay(25L)
            }
        }
        assertEquals(listOf("NX-BOB02" to "hiii"), chatRepo.sentMessages)
        assertTrue(chatVm.uiState.value.isConnectionRequestPending)
        assertEquals(ContactStatus.REQUEST_SENT, aliceContactDao.getContact("NX-BOB02")?.status)

        // Sender Activity & Requests shows outgoing request in BOTH All and Requests -> Outgoing
        val senderContactVm = trackVm("senderContactVm", ContactViewModel(aliceContactRepo))
        val activityVm = trackVm("senderActivityVm", ActivityCenterViewModel(EmptyActivityNotificationRepo(), senderContactVm))
        activityVm.selectFilterTab(ActivityFilterTab.ALL)
        val allItems = activityVm.classifiedItems.first { it.isNotEmpty() }
        assertEquals(ActivitySubType.OUTGOING_REQUEST, allItems.first().subType)
        assertEquals("NX-BOB02", allItems.first().peerNxId)

        activityVm.selectFilterTab(ActivityFilterTab.REQUESTS)
        activityVm.selectRequestSubFilter(RequestSubFilter.OUTGOING)
        val outgoingItems = activityVm.classifiedItems.first { it.isNotEmpty() }
        assertEquals(1, outgoingItems.size)
        assertTrue(outgoingItems.first().body.contains("hiii"))

        // Recipient B syncs incoming requests & sees "hiii" intro message
        val synced = bobContactRepo.syncPendingRequests()
        assertTrue(synced > 0)
        val incomingForBob = bobContactDao.getContact("NX-ALICE01")
        assertEquals(ContactStatus.REQUEST_RECEIVED, incomingForBob?.status)
        assertEquals("hiii", incomingForBob?.introMessage)

        // Recipient B accepts -> backend emits CONNECTION_REQUEST_ACCEPTED -> User A clears Pending badge
        val reqId = backend.requests.first().id
        val acceptRes = bobContactRepo.acceptConnectionRequestById(reqId, incomingForBob!!)
        assertTrue(acceptRes.isSuccess)
        assertEquals(ContactStatus.MUTUAL_FRIEND, bobContactDao.getContact("NX-ALICE01")?.status)

        aliceContactRepo.handleRealtimeConnectionEvent(
            "CONNECTION_REQUEST_ACCEPTED",
            """{"sender_nx_id":"NX-ALICE01","recipient_nx_id":"NX-BOB02"}"""
        )
        assertEquals(ContactStatus.MUTUAL_FRIEND, aliceContactDao.getContact("NX-BOB02")?.status)
        assertFalse(chatVm.uiState.value.isConnectionRequestPending)
    }

    @Test
    fun rejectedConnectionRequest_clearsPendingStateCleanlyForSender() = runBlocking {
        val backend = FakeDirectoryBackend()
        val aliceDh = randomDhPair()
        val bobDh = randomDhPair()
        backend.usersByNxId["NX-ALICE01"] = UserResolveDto(nxId = "NX-ALICE01", name = "Alice", publicKeyHex = aliceDh.second)
        backend.usersByNxId["NX-BOB02"] = UserResolveDto(nxId = "NX-BOB02", name = "Bob", publicKeyHex = bobDh.second)
        backend.prekeys["NX-ALICE01"] = aliceDh.second
        backend.prekeys["NX-BOB02"] = bobDh.second

        val aliceContactDao = ReactiveInMemoryContactDao()
        val aliceContactRepo = ContactRepositoryImpl(
            context = FakeAndroidContext(),
            contactDao = aliceContactDao,
            handshakeApi = backend.asHandshakeApi(),
            secureStorage = testSecureStorage("NX-ALICE01", "tok_alice"),
            keystoreManager = null,
            doubleRatchetEngine = DoubleRatchetEngine(InMemoryRatchetDao()),
            authApiService = backend.asAuthApi(),
            connectionApiService = backend.asConnApi("NX-ALICE01"),
            dhKeyPairProvider = { aliceDh },
            signingKeyPairProvider = { randomSignPair() }
        )

        aliceContactRepo.sendFriendRequest("NX-BOB02", "hiii").getOrThrow()
        assertEquals(ContactStatus.REQUEST_SENT, aliceContactDao.getContact("NX-BOB02")?.status)

        val handled = aliceContactRepo.handleRealtimeConnectionEvent(
            "CONNECTION_REQUEST_REJECTED",
            """{"request_id":"req-1","recipient_nx_id":"NX-BOB02"}"""
        )
        assertTrue(handled)
        assertEquals(null, aliceContactDao.getContact("NX-BOB02"))
    }

    @Test
    fun recipientActivityCenter_reflectsLiveIncomingRequestAndAcceptsViaActivityVm() = runBlocking {
        val backend = FakeDirectoryBackend()
        val aliceDh = randomDhPair()
        val bobDh = randomDhPair()
        backend.usersByNxId["NX-ALICE01"] = UserResolveDto(nxId = "NX-ALICE01", name = "Alice", publicKeyHex = aliceDh.second)
        backend.usersByNxId["NX-BOB02"] = UserResolveDto(nxId = "NX-BOB02", name = "Bob", publicKeyHex = bobDh.second)
        backend.prekeys["NX-ALICE01"] = aliceDh.second
        backend.prekeys["NX-BOB02"] = bobDh.second

        val bobContactDao = ReactiveInMemoryContactDao()
        val bobContactRepo = ContactRepositoryImpl(
            context = FakeAndroidContext(),
            contactDao = bobContactDao,
            handshakeApi = backend.asHandshakeApi(),
            secureStorage = testSecureStorage("NX-BOB02", "tok_bob"),
            keystoreManager = null,
            doubleRatchetEngine = DoubleRatchetEngine(InMemoryRatchetDao()),
            authApiService = backend.asAuthApi(),
            connectionApiService = backend.asConnApi("NX-BOB02"),
            dhKeyPairProvider = { bobDh },
            signingKeyPairProvider = { randomSignPair() },
            ioDispatcher = mainDispatcher
        )

        val bobContactVm = trackVm("bobContactVm", ContactViewModel(bobContactRepo))
        val bobActivityVm = trackVm("bobActivityVm", ActivityCenterViewModel(EmptyActivityNotificationRepo(), bobContactVm))
        bobActivityVm.selectFilterTab(ActivityFilterTab.REQUESTS)
        bobActivityVm.selectRequestSubFilter(RequestSubFilter.INCOMING)

        // Incoming local request (e.g. X3DH mailbox / WS push while ActivityCenter is open) surfaces live
        bobContactDao.upsertContact(
            ContactEntity(
                nxId = "NX-ALICE01",
                displayName = "Alice",
                publicKeyHex = aliceDh.second,
                introMessage = "hiii",
                status = ContactStatus.REQUEST_RECEIVED
            )
        )
        val incomingItems = bobActivityVm.classifiedItems.first { it.isNotEmpty() }
        assertEquals("NX-ALICE01", incomingItems.first().peerNxId)
        assertEquals("hiii", incomingItems.first().body)
        assertEquals(1, bobActivityVm.categoryCounts.first { it.incomingRequestsCount == 1 }.incomingRequestsCount)

        val acceptedDone = kotlinx.coroutines.CompletableDeferred<Unit>()
        bobContactRepo.onConnectionAcceptedEvent = { _, _, _ -> acceptedDone.complete(Unit) }

        // Accepting through ActivityCenterViewModel transitions to MUTUAL_FRIEND
        bobActivityVm.acceptIncomingRequest(incomingItems.first())
        kotlinx.coroutines.withTimeout(5000L) {
            acceptedDone.await()
            while (bobContactDao.getContact("NX-ALICE01")?.status != ContactStatus.MUTUAL_FRIEND) {
                kotlinx.coroutines.delay(20L)
            }
        }
        kotlinx.coroutines.yield()
        assertEquals(ContactStatus.MUTUAL_FRIEND, bobContactDao.getContact("NX-ALICE01")?.status)
    }

    // --- Minimal In-Memory Fakes ---

    private fun testSecureStorage(nxId: String, token: String): SecureStorage =
        SecureStorage(null, testPrefs = InMemoryPrefs()).apply {
            saveActiveNxId(nxId)
            saveAuthToken(token)
        }

    private fun randomDhPair(): Pair<ByteArray, String> {
        val priv = X25519.generatePrivateKey()
        val pub = X25519.publicFromPrivate(priv)
        return priv to pub.joinToString("") { "%02x".format(it) }
    }

    private fun randomSignPair(): Pair<ByteArray, String> {
        val priv = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val pub = Ed25519Signer.derivePublicKey(priv)
        return priv to pub.joinToString("") { "%02x".format(it) }
    }

    private class FakeDirectoryBackend {
        val usersByNxId = linkedMapOf<String, UserResolveDto>()
        val usersByPhone = linkedMapOf<String, UserResolveDto>()
        val prekeys = linkedMapOf<String, String>()
        val requests = mutableListOf<ConnectionRequestItemDto>()
        val connections = mutableListOf<Pair<String, String>>()

        fun asAuthApi(): AuthApiService = object : AuthApiService {
            override suspend fun lookupUser(nxId: String?, phone: String?, sessionToken: String?): Result<UserResolveDto> {
                val cleanNx = nxId?.trim()?.uppercase().orEmpty()
                val cleanPhone = phone?.trim().orEmpty()
                val found = if (cleanNx.isNotBlank()) usersByNxId[cleanNx] else usersByPhone[cleanPhone]
                return if (found != null) {
                    Result.success(found)
                } else {
                    Result.failure(NoSuchElementException("USER_NOT_FOUND_CONFIRMED"))
                }
            }
            override suspend fun resolveUser(target: String, sessionToken: String?): Result<UserResolveDto> =
                lookupUser(nxId = target.takeIf { it.startsWith("NX-", ignoreCase = true) }, phone = target.takeUnless { it.startsWith("NX-", ignoreCase = true) }, sessionToken = sessionToken)
            override suspend fun requestOtp(request: RegisterInitRequest) = Result.failure<RegisterInitResponse>(UnsupportedOperationException())
            override suspend fun verifyOtpAndRegister(request: VerifyOtpRequest) = Result.failure<RegistrationSuccessResponse>(UnsupportedOperationException())
            override suspend fun verifyGoogleIdToken(idToken: String) = Result.failure<String>(UnsupportedOperationException())
            override suspend fun googleAuth(idToken: String, deviceId: String?, publicKeyHex: String?) = Result.failure<GoogleAuthResponse>(UnsupportedOperationException())
            override suspend fun requestLoginChallenge(request: LoginChallengeRequestDto) = Result.failure<LoginChallengeResponseDto>(UnsupportedOperationException())
            override suspend fun verifyLoginChallenge(request: LoginVerifyRequestDto) = Result.failure<LoginVerifyResponseDto>(UnsupportedOperationException())
            override suspend fun initiateReverseVerify(request: InitiateReverseVerifyRequestDto) = Result.failure<InitiateReverseVerifyResponseDto>(UnsupportedOperationException())
            override suspend fun getVerificationStatus(nonce: String) = Result.failure<VerificationStatusDto>(UnsupportedOperationException())
            override suspend fun updateFcmToken(sessionToken: String, deviceId: String, fcmToken: String) = Result.success(true)
            override suspend fun getDevices(sessionToken: String) = Result.success(emptyList<com.nexa.app.data.remote.dto.DeviceInfoDto>())
            override suspend fun revokeDevice(sessionToken: String, deviceId: String) = Result.success(true)
            override suspend fun requestPhoneChange(sessionToken: String, newPhone: String) = Result.success(true)
            override suspend fun verifyPhoneChange(sessionToken: String, newPhone: String, otpCode: String) = Result.success(true)
            override suspend fun requestAccountDeletion(sessionToken: String) = Result.success(true)
            override suspend fun verifyAccountDeletion(sessionToken: String, otpCode: String) = Result.success(true)
            override suspend fun lookupContacts(sessionToken: String, phoneNumbers: List<String>) = Result.success(emptyList<com.nexa.app.data.remote.dto.ContactMatchDto>())
            override suspend fun fetchProfile(sessionToken: String) = Result.failure<RemoteUserProfileDto>(UnsupportedOperationException())
            override suspend fun updateProfile(sessionToken: String, name: String?, bio: String?, gender: String?, age: Int?, avatarUrl: String?) = Result.success(true)
            override suspend fun verifyFirebase(request: FirebaseVerifyRequestDto) = Result.failure<PhoneVerifyResponseDto>(UnsupportedOperationException())
            override suspend fun verifyTruecaller(request: TruecallerVerifyRequestDto) = Result.failure<PhoneVerifyResponseDto>(UnsupportedOperationException())
            override suspend fun getTruecallerNonce() = Result.success("nonce")
        }

        fun asHandshakeApi(): HandshakeApi = object : HandshakeApi {
            override suspend fun getUserPrekey(nxId: String): PrekeyBundle {
                val key = prekeys[nxId] ?: throw IOException("missing prekey")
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
            override suspend fun dispatchHandshake(request: DispatchRequestDto): Boolean = true
            override suspend fun getPendingRequests(nxId: String): List<HandshakeEnvelope> = emptyList()
            override suspend fun registerPrekeyBundle(bundle: PrekeyBundle): Boolean = true
        }

        fun asConnApi(callerNxId: String = "NX-ALICE01"): ConnectionApiService = object : ConnectionApiService {
            override suspend fun discoverUser(sessionToken: String, nxId: String): Result<DiscoveredUserDto> {
                val u = usersByNxId[nxId.uppercase()] ?: return Result.failure(IOException("404 not found"))
                return Result.success(DiscoveredUserDto(nxId = u.nxId, displayName = u.name, publicKeyHex = u.publicKeyHex.orEmpty()))
            }
            override suspend fun sendRequest(sessionToken: String, recipientNxId: String, introMessage: String?): Result<ConnectionRequestItemDto> {
                val senderProfile = usersByNxId[callerNxId]
                val item = ConnectionRequestItemDto(
                    id = "req-${requests.size + 1}",
                    senderNxId = callerNxId,
                    recipientNxId = recipientNxId,
                    status = "PENDING",
                    introMessage = introMessage,
                    createdAt = System.currentTimeMillis(),
                    expiresAt = System.currentTimeMillis() + 86_400_000L,
                    profile = DiscoveredUserDto(nxId = callerNxId, displayName = senderProfile?.name ?: callerNxId, publicKeyHex = senderProfile?.publicKeyHex.orEmpty())
                )
                requests.add(item)
                return Result.success(item)
            }
            override suspend fun getIncomingRequests(sessionToken: String, limit: Int, offset: Int): Result<List<ConnectionRequestItemDto>> =
                Result.success(requests.filter { it.recipientNxId == callerNxId && it.status == "PENDING" })
            override suspend fun getOutgoingRequests(sessionToken: String, limit: Int, offset: Int): Result<List<ConnectionRequestItemDto>> =
                Result.success(requests.filter { it.senderNxId == callerNxId && it.status == "PENDING" })
            override suspend fun acceptRequest(sessionToken: String, requestId: String): Result<Boolean> {
                val idx = requests.indexOfFirst { it.id == requestId }
                if (idx >= 0) {
                    val cur = requests[idx]
                    requests[idx] = cur.copy(status = "ACCEPTED")
                    connections.add(cur.senderNxId to cur.recipientNxId)
                    connections.add(cur.recipientNxId to cur.senderNxId)
                    return Result.success(true)
                }
                return Result.failure(IOException("404"))
            }
            override suspend fun rejectRequest(sessionToken: String, requestId: String) = Result.success(true)
            override suspend fun cancelRequest(sessionToken: String, requestId: String) = Result.success(true)
            override suspend fun getConnections(sessionToken: String, limit: Int, offset: Int): Result<List<ConnectionItemDto>> {
                val list = connections.filter { it.first == callerNxId }.mapNotNull { (_, peer) ->
                    usersByNxId[peer]?.let { ConnectionItemDto(it.nxId, it.name, publicKeyHex = it.publicKeyHex.orEmpty()) }
                }
                return Result.success(list)
            }
            override suspend fun removeConnection(sessionToken: String, targetNxId: String) = Result.success(true)
            override suspend fun blockUser(sessionToken: String, targetNxId: String) = Result.success(true)
            override suspend fun unblockUser(sessionToken: String, targetNxId: String) = Result.success(true)
            override suspend fun getBlockedUsers(sessionToken: String) = Result.success(emptyList<BlockedUserItemDto>())
        }
    }

    private class FakeHandshakeApi : HandshakeApi {
        override suspend fun getUserPrekey(nxId: String) = throw IOException("unused")
        override suspend fun claimPrekey(targetNxId: String, targetDeviceId: String?, claimId: String) = throw IOException("unused")
        override suspend fun dispatchHandshake(request: DispatchRequestDto) = false
        override suspend fun getPendingRequests(nxId: String): List<HandshakeEnvelope> = emptyList()
        override suspend fun registerPrekeyBundle(bundle: PrekeyBundle) = true
    }

    private class ReactiveInMemoryContactDao : ContactDao {
        private val flow = MutableStateFlow<List<ContactEntity>>(emptyList())
        override suspend fun upsertContact(contact: ContactEntity): Long {
            flow.value = (flow.value.filterNot { it.nxId == contact.nxId } + contact)
            return 1L
        }
        override fun getContactsByStatus(status: ContactStatus): Flow<List<ContactEntity>> =
            flow.map { list -> list.filter { it.status == status } }
        override suspend fun getContact(nxId: String): ContactEntity? = flow.value.firstOrNull { it.nxId == nxId }
        override suspend fun updateStatus(nxId: String, newStatus: ContactStatus): Int {
            flow.value = flow.value.map { if (it.nxId == nxId) it.copy(status = newStatus) else it }
            return 1
        }
        override suspend fun updateStatusMuted(nxId: String, isMuted: Boolean) = 1
        override suspend fun deleteContact(nxId: String): Int {
            flow.value = flow.value.filterNot { it.nxId == nxId }
            return 1
        }
        override fun getPendingReceivedCount(): Flow<Int> =
            flow.map { list -> list.count { it.status == ContactStatus.REQUEST_RECEIVED } }
        override fun getAllContacts(): Flow<List<ContactEntity>> = flow
        override suspend fun updateNickname(nxId: String, nickname: String?) = 1
        override suspend fun updateDeviceContactName(nxId: String, deviceContactName: String?) = 1
        override fun searchContacts(query: String): Flow<List<ContactEntity>> = emptyFlow()
        override suspend fun updatePeerPhoneSharing(nxId: String, isShared: Boolean, phone: String?) = 1
        override suspend fun updateAvatarUrl(nxId: String, avatarUrl: String?) = 1
        override suspend fun updateDeviceContactPhotoUri(nxId: String, photoUri: String?) = 1
        override suspend fun isUserBlocked(nxId: String) = flow.value.any { it.nxId == nxId && it.status == ContactStatus.BLOCKED }
        override fun isUserBlockedSync(nxId: String) = flow.value.any { it.nxId == nxId && it.status == ContactStatus.BLOCKED }
        override suspend fun getBlockedContactsList() = flow.value.filter { it.status == ContactStatus.BLOCKED }
    }

    private class FakeChatRepository(private val myNxId: String) : ChatRepository {
        val sentMessages = mutableListOf<Pair<String, String>>()
        private val connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Connected)
        override fun getMessages(conversationId: String): Flow<List<Message>> = flowOf(emptyList())
        override fun getConversations(): Flow<List<ChatConversation>> = flowOf(emptyList())
        override suspend fun sendMessage(recipientNxId: String, text: String, transport: TransportType, destinationPhone: String?): Result<Message> {
            sentMessages.add(recipientNxId to text)
            return Result.success(
                Message(
                    packetId = UUID.randomUUID().toString(),
                    conversationId = "conv",
                    senderNxId = myNxId,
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
            ChatConversation("conv", participantNxId, participantName ?: participantNxId, "", System.currentTimeMillis(), 0)
        override fun startConnection() {}
        override fun stopConnection() {}
        override fun getConnectionState(): StateFlow<ConnectionState> = connectionState
        override suspend fun handleIncomingDataSmsPacket(packet: NexaWirePacket) {}
        override fun sendTypingIndicator(recipientNxId: String, conversationId: String, isTyping: Boolean) {}
        override fun getTypingEvents(): Flow<Pair<String, Boolean>> = emptyFlow()
    }

    private class EmptyActivityNotificationRepo : ActivityNotificationRepository {
        override fun getAllNotifications(): Flow<List<ActivityNotificationEntity>> = flowOf(emptyList())
        override fun getNotificationsByCategory(category: ActivityCategory) = flowOf(emptyList<ActivityNotificationEntity>())
        override fun getUnreadCount() = flowOf(0)
        override fun getUnreadCountByCategory(category: ActivityCategory) = flowOf(0)
        override suspend fun postNotification(notification: ActivityNotificationEntity) = 1L
        override suspend fun markAsRead(id: String) {}
        override suspend fun markAllAsRead() {}
        override suspend fun updateActionState(id: String, state: ActivityActionState) {}
        override suspend fun clearReadHistory() = 0
        override suspend fun deleteNotification(id: String) {}
        override suspend fun recordGhostScreenshotAlert(peerNxId: String, peerName: String, isGhost: Boolean) = throw UnsupportedOperationException()
        override suspend fun recordGroupAlert(groupId: String, groupTitle: String, adminName: String, alertText: String, subType: ActivitySubType) = throw UnsupportedOperationException()
        override suspend fun recordFileSecurityAlert(fileName: String, peerNxId: String?, peerName: String?, alertText: String, isThreat: Boolean) = throw UnsupportedOperationException()
        override suspend fun recordMissedCallAlert(peerNxId: String, peerName: String?, isVideo: Boolean, timestamp: Long) = throw UnsupportedOperationException()
    }

    private class InMemoryRatchetDao : RatchetDao {
        private val sessions = linkedMapOf<String, RatchetStateEntity>()
        private val skipped = linkedMapOf<String, SkippedKeyEntity>()
        override suspend fun upsertSession(session: RatchetStateEntity): Long { sessions[session.contactNxId] = session; return 1L }
        override suspend fun getSession(contactNxId: String): RatchetStateEntity? = sessions[contactNxId]
        override suspend fun getSessionById(sessionId: String): RatchetStateEntity? = sessions.values.find { it.sessionId == sessionId }
        override suspend fun deleteSession(contactNxId: String): Int = if (sessions.remove(contactNxId) != null) 1 else 0
        override suspend fun insertSkippedKey(key: SkippedKeyEntity): Long { skipped["${key.contactNxId}_${key.sequenceNumber}"] = key; return 1L }
        override suspend fun getSkippedKey(contactNxId: String, seq: Int): SkippedKeyEntity? = skipped["${contactNxId}_$seq"]
        override suspend fun getSkippedKeyByHeader(contactNxId: String, ratchetPubHex: String, msgIdx: Int): SkippedKeyEntity? = null
        override suspend fun deleteSkippedKey(contactNxId: String, seq: Int): Int = 0
        override suspend fun deleteSkippedKeyByHeader(contactNxId: String, ratchetPubHex: String, msgIdx: Int): Int = 0
        override suspend fun purgeOldSkippedKeys(thresholdTimestamp: Long): Int = 0
        override suspend fun countSkippedKeys(contactNxId: String): Int = 0
    }

    private class InMemoryPrefs : SharedPreferences {
        private val map = mutableMapOf<String, Any?>()
        override fun getAll(): MutableMap<String, *> = map
        override fun getString(key: String?, defValue: String?): String? = (map[key] as? String) ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = (map[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (map[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (map[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (map[key] as? Boolean) ?: defValue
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

    private class FakeAndroidContext : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = InMemoryPrefs()
    }
}
