package com.nexa.app

import android.content.ContextWrapper
import com.google.crypto.tink.subtle.X25519
import com.nexa.app.core.crypto.DoubleRatchetEngine
import com.nexa.app.core.crypto.Ed25519Signer
import com.nexa.app.core.crypto.PrekeyBundle
import com.nexa.app.core.model.HandshakeEnvelope
import com.nexa.app.core.network.ConnectionState
import com.nexa.app.core.network.NetworkMonitor
import com.nexa.app.core.network.WebSocketManager
import com.nexa.app.core.ordering.ChatOutboxQueueManager
import com.nexa.app.core.proto.NexaWirePacket
import com.nexa.app.core.proto.PacketType
import com.nexa.app.core.security.CryptoKeystoreManager
import com.nexa.app.core.security.SecureStorage
import com.nexa.app.core.transport.NexaUniversalTransportIngest
import com.nexa.app.core.transport.TransportMedium
import com.nexa.app.data.local.dao.ChatDao
import com.nexa.app.data.local.dao.ContactDao
import com.nexa.app.data.local.dao.MessageDao
import com.nexa.app.data.local.dao.RatchetDao
import com.nexa.app.data.local.dao.UserDao
import com.nexa.app.data.local.entity.ChatEntity
import com.nexa.app.data.local.entity.ContactEntity
import com.nexa.app.data.local.entity.ContactStatus
import com.nexa.app.data.local.entity.MessageEntity
import com.nexa.app.data.local.entity.RatchetStateEntity
import com.nexa.app.data.local.entity.SkippedKeyEntity
import com.nexa.app.data.local.entity.UserEntity
import com.nexa.app.data.remote.api.AuthApiService
import com.nexa.app.data.remote.api.ConnectionApiService
import com.nexa.app.data.remote.api.HandshakeApi
import com.nexa.app.data.remote.dto.BlockedUserItemDto
import com.nexa.app.data.remote.dto.ConnectionItemDto
import com.nexa.app.data.remote.dto.ConnectionRequestItemDto
import com.nexa.app.data.remote.dto.ContactMatchDto
import com.nexa.app.data.remote.dto.DeviceInfoDto
import com.nexa.app.data.remote.dto.DiscoveredUserDto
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
import com.nexa.app.data.remote.sms.NexaDataSmsSender
import com.nexa.app.data.repository.ChatRepositoryImpl
import com.nexa.app.data.repository.ContactRepositoryImpl
import com.nexa.app.core.dtn.DtnEnvelope
import com.nexa.app.data.remote.dtn.MeshState
import com.nexa.app.domain.model.MessageStatus
import com.nexa.app.domain.model.TransportType
import com.nexa.app.domain.repository.DtnRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class PreAcceptanceMessageQueueTests {

    @Test
    fun preAcceptanceSend_persistsClockStatusWithoutSentTickOrWireDispatch() = runTest {
        val aliceNxId = "NX-ALICE01"
        val bobNxId = "NX-BOB001"
        val h = createAliceHarness(aliceNxId, bobNxId, initialContactStatus = ContactStatus.REQUEST_SENT)

        val internetResult = h.chatRepository.sendMessage(
            recipientNxId = bobNxId,
            text = "hi",
            transport = TransportType.INTERNET
        )
        val meshResult = h.chatRepository.sendMessage(
            recipientNxId = bobNxId,
            text = "still waiting on mesh",
            transport = TransportType.DTN_MESH
        )

        assertTrue(internetResult.isSuccess)
        assertTrue(meshResult.isSuccess)

        val internetEntity = h.messageDao.getMessageByPacketId(internetResult.getOrThrow().packetId)
        val meshEntity = h.messageDao.getMessageByPacketId(meshResult.getOrThrow().packetId)
        assertNotNull(internetEntity)
        assertNotNull(meshEntity)
        assertEquals(MessageStatus.PENDING_ACCEPTANCE.name, internetEntity!!.status)
        assertEquals(MessageStatus.PENDING_ACCEPTANCE.name, meshEntity!!.status)
        assertEquals(1L, internetEntity.clientSeq)
        assertEquals(2L, meshEntity.clientSeq)

        assertTrue("Zero packets may go on the wire before acceptance", h.webSocket.sentPackets.isEmpty())
        assertTrue("Zero DTN envelopes may be created before acceptance", h.dtn.createdTexts.isEmpty())

        val queued = h.messageDao.getPendingOutgoingMessages()
        assertEquals(listOf(internetEntity.packetId, meshEntity.packetId), queued.map { it.packetId })

        val flushedWhilePending = h.chatRepository.drainOutboxQueue()
        assertEquals(0, flushedWhilePending)
        assertEquals(MessageStatus.PENDING_ACCEPTANCE.name, h.messageDao.getMessageByPacketId(internetEntity.packetId)?.status)
        assertTrue(h.webSocket.sentPackets.isEmpty())
    }

    @Test
    fun serverConnectionPendingRejection_revertsOrKeepsMessageAtPendingAcceptanceClock() = runTest {
        val aliceNxId = "NX-ALICE01"
        val bobNxId = "NX-BOB001"
        val h = createAliceHarness(aliceNxId, bobNxId, initialContactStatus = ContactStatus.REQUEST_SENT)

        val packetId = UUID.randomUUID().toString()
        h.messageDao.insertMessage(
            MessageEntity(
                packetId = packetId,
                conversationId = "${aliceNxId}_${bobNxId}",
                senderNxId = aliceNxId,
                recipientNxId = bobNxId,
                plainTextContent = "hi",
                status = MessageStatus.PENDING.name,
                timestamp = 1_000L,
                isOutgoing = true,
                transportType = TransportType.INTERNET.name,
                clientSeq = 1L
            )
        )

        h.chatRepository.handleConnectionPendingRejection(packetId = packetId, recipientNxId = bobNxId)

        val updated = h.messageDao.getMessageByPacketId(packetId)
        assertNotNull(updated)
        assertEquals(MessageStatus.PENDING_ACCEPTANCE.name, updated!!.status)
    }

    @Test
    fun peerAcceptEvent_autoFlushesQueuedMessagesViaE2eeInOrder_andAdvancesTicks() = runTest {
        val aliceNxId = "NX-ALICE01"
        val bobNxId = "NX-BOB001"
        val aliceHarness = createAliceHarness(aliceNxId, bobNxId, initialContactStatus = ContactStatus.REQUEST_SENT)

        // Setup Bob's DH keypair + ingest pipeline
        val bobDhPriv = X25519.generatePrivateKey()
        val bobDhPub = X25519.publicFromPrivate(bobDhPriv)
        val bobDhPubHex = bobDhPub.toHex()
        val aliceDhPubHex = aliceHarness.dhPub.toHex()

        val bobMsgDao = PreAcceptMessageDao()
        val bobChatDao = PreAcceptChatDao()
        val bobRatchet = DoubleRatchetEngine(PreAcceptRatchetDao()) { bobDhPriv.copyOf() to bobDhPub.copyOf() }
        bobRatchet.initBilateralSession(bobNxId.let { aliceNxId }, bobDhPriv.copyOf(), bobDhPub.copyOf(), aliceHarness.dhPub.copyOf())
        val bobSentAcks = mutableListOf<NexaWirePacket>()
        val bobIngest = NexaUniversalTransportIngest(
            messageDao = bobMsgDao,
            chatDao = bobChatDao,
            userDao = PreAcceptUserDao(
                UserEntity(bobNxId, "Bob", "+910002", age = null, gender = null, bio = null, publicKeyHex = bobDhPubHex, isVerified = true)
            ),
            contactDao = PreAcceptContactDao(
                ContactEntity(aliceNxId, "Alice", aliceDhPubHex, status = ContactStatus.MUTUAL_FRIEND)
            ),
            doubleRatchetEngine = bobRatchet,
            ackDispatcher = { ack, _ -> bobSentAcks.add(ack) }
        )

        val aliceIngest = NexaUniversalTransportIngest(
            messageDao = aliceHarness.messageDao,
            chatDao = aliceHarness.chatDao,
            userDao = aliceHarness.userDao,
            contactDao = aliceHarness.contactDao,
            doubleRatchetEngine = aliceHarness.ratchetEngine
        )

        // 1. Alice sends two messages BEFORE Bob accepts -> queued locally as PENDING_ACCEPTANCE (Clock)
        val first = aliceHarness.chatRepository.sendMessage(bobNxId, "hi", TransportType.INTERNET)
        val second = aliceHarness.chatRepository.sendMessage(bobNxId, "are you there?", TransportType.INTERNET)
        assertTrue(first.isSuccess)
        assertTrue(second.isSuccess)
        val id1 = first.getOrThrow().packetId
        val id2 = second.getOrThrow().packetId

        assertEquals(MessageStatus.PENDING_ACCEPTANCE.name, aliceHarness.messageDao.getMessageByPacketId(id1)?.status)
        assertEquals(MessageStatus.PENDING_ACCEPTANCE.name, aliceHarness.messageDao.getMessageByPacketId(id2)?.status)
        assertTrue(aliceHarness.webSocket.sentPackets.isEmpty())

        // 2. Wire ContactRepositoryImpl with onPeerAcceptedDrainOutbox -> ChatRepositoryImpl.drainOutboxQueue()
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val prekeys = mapOf(bobNxId to bobDhPubHex)
        val connApi = FakeConnectionApi(bobNxId = bobNxId, bobPubHex = bobDhPubHex, isAccepted = true)
        val contactRepo = ContactRepositoryImpl(
            context = DummyContext(),
            contactDao = aliceHarness.contactDao,
            handshakeApi = FakeHandshakeApi(prekeys),
            secureStorage = aliceHarness.secureStorage,
            doubleRatchetEngine = aliceHarness.ratchetEngine,
            authApiService = FakeAuthApi(),
            connectionApiService = connApi,
            chatDao = aliceHarness.chatDao,
            dhKeyPairProvider = { aliceHarness.dhPriv.copyOf() to aliceDhPubHex },
            signingKeyPairProvider = { aliceHarness.signPriv.copyOf() to aliceHarness.signPub.toHex() },
            ioDispatcher = dispatcher
        )
        contactRepo.onPeerAcceptedDrainOutbox = {
            aliceHarness.chatRepository.drainOutboxQueue()
        }

        // 3. Receive real-time PACKET_CONNECTION_ACCEPTED event
        val acceptPayload = """{"sender_nx_id":"$bobNxId","recipient_nx_id":"$aliceNxId","sender_display_name":"Bob"}"""
        val handled = contactRepo.handleRealtimeConnectionEvent("PACKET_CONNECTION_ACCEPTED", acceptPayload)
        assertTrue(handled)

        // 4. Verify contact promoted, Ratchet initialized, both queued messages encrypted & flushed in clientSeq order -> SENT (✓)
        val updatedBob = aliceHarness.contactDao.getContact(bobNxId)
        assertEquals(ContactStatus.MUTUAL_FRIEND, updatedBob?.status)
        assertEquals(bobDhPubHex, updatedBob?.publicKeyHex)
        assertEquals(2, aliceHarness.webSocket.sentPackets.size)
        assertEquals(listOf(id1, id2), aliceHarness.webSocket.sentPackets.map { it.packetId })
        assertEquals(MessageStatus.SENT.name, aliceHarness.messageDao.getMessageByPacketId(id1)?.status)
        assertEquals(MessageStatus.SENT.name, aliceHarness.messageDao.getMessageByPacketId(id2)?.status)

        // 5. Deliver wire packets to Bob -> Bob decrypts both E2EE payloads cleanly & ACKs back -> Alice advances to DELIVERED (✓✓)
        for (pkt in aliceHarness.webSocket.sentPackets) {
            assertTrue(bobIngest.ingestWirePacket(pkt, TransportMedium.INTERNET_WS))
        }
        assertEquals("hi", bobMsgDao.getMessageByPacketId(id1)?.plainTextContent)
        assertEquals("are you there?", bobMsgDao.getMessageByPacketId(id2)?.plainTextContent)
        assertEquals(2, bobSentAcks.size)

        for (ack in bobSentAcks) {
            assertTrue(aliceIngest.ingestWirePacket(ack, TransportMedium.INTERNET_WS))
        }
        assertEquals(MessageStatus.DELIVERED.name, aliceHarness.messageDao.getMessageByPacketId(id1)?.status)
        assertEquals(MessageStatus.DELIVERED.name, aliceHarness.messageDao.getMessageByPacketId(id2)?.status)
    }

    @Test
    fun pendingAcceptanceStatus_hasClockRankOneAndAdvancesMonotonically() = runTest {
        assertEquals(1, MessageStatus.monotonicRank(MessageStatus.PENDING_ACCEPTANCE))
        assertEquals(2, MessageStatus.monotonicRank(MessageStatus.SENT))

        val dao = PreAcceptMessageDao()
        dao.insertMessage(
            MessageEntity(
                packetId = "p-mono",
                conversationId = "c1",
                senderNxId = "NX-A",
                recipientNxId = "NX-B",
                plainTextContent = "hi",
                status = MessageStatus.SENT.name,
                timestamp = 1L,
                isOutgoing = true
            )
        )
        // Never allow downgrading SENT (rank 2) back to PENDING_ACCEPTANCE (rank 1) via monotonic update
        dao.updateMessageStatusMonotonic("p-mono", MessageStatus.PENDING_ACCEPTANCE.name, MessageStatus.monotonicRank(MessageStatus.PENDING_ACCEPTANCE))
        assertEquals(MessageStatus.SENT.name, dao.getMessageByPacketId("p-mono")?.status)
    }

    private data class AliceHarness(
        val messageDao: PreAcceptMessageDao,
        val chatDao: PreAcceptChatDao,
        val userDao: PreAcceptUserDao,
        val contactDao: PreAcceptContactDao,
        val secureStorage: SecureStorage,
        val outboxQueueManager: ChatOutboxQueueManager,
        val ratchetEngine: DoubleRatchetEngine,
        val webSocket: RecordingWebSocketManager,
        val dtn: RecordingDtnRepository,
        val chatRepository: ChatRepositoryImpl,
        val dhPriv: ByteArray,
        val dhPub: ByteArray,
        val signPriv: ByteArray,
        val signPub: ByteArray
    )

    private suspend fun createAliceHarness(
        aliceNxId: String,
        bobNxId: String,
        initialContactStatus: ContactStatus
    ): AliceHarness {
        val dhPriv = X25519.generatePrivateKey()
        val dhPub = X25519.publicFromPrivate(dhPriv)
        val signPriv = ByteArray(32) { 0x17 }
        val signPub = Ed25519Signer.derivePublicKey(signPriv)

        val messageDao = PreAcceptMessageDao()
        val chatDao = PreAcceptChatDao().apply {
            upsertChat(
                ChatEntity(
                    conversationId = "${aliceNxId}_${bobNxId}",
                    participantNxId = bobNxId,
                    participantName = "Bob"
                )
            )
        }
        val userDao = PreAcceptUserDao(
            UserEntity(
                nxId = aliceNxId,
                fullName = "Alice",
                phoneNumber = "+910001",
                age = null,
                gender = null,
                bio = null,
                publicKeyHex = dhPub.toHex(),
                isVerified = true
            )
        )
        val contactDao = PreAcceptContactDao(
            ContactEntity(
                nxId = bobNxId,
                displayName = "Bob",
                publicKeyHex = "",
                status = initialContactStatus
            )
        )
        val secureStorage = SecureStorage(context = null, testPrefs = InMemorySharedPreferences()).apply {
            saveActiveNxId(aliceNxId)
            saveAuthToken("tok_$aliceNxId")
        }
        val outbox = ChatOutboxQueueManager()
        val webSocket = RecordingWebSocketManager(outbox)
        val dtn = RecordingDtnRepository()
        val ratchetEngine = DoubleRatchetEngine(PreAcceptRatchetDao()) { dhPriv.copyOf() to dhPub.copyOf() }

        val chatRepository = ChatRepositoryImpl(
            messageDao = messageDao,
            chatDao = chatDao,
            userDao = userDao,
            secureStorage = secureStorage,
            keystoreManager = allocateDummy(CryptoKeystoreManager::class.java),
            webSocketManager = webSocket,
            dataSmsSender = allocateDummy(NexaDataSmsSender::class.java),
            networkMonitor = allocateDummy(NetworkMonitor::class.java),
            dtnRepository = dtn,
            doubleRatchetEngine = ratchetEngine,
            contactDao = contactDao,
            outboxQueueManager = outbox
        )

        return AliceHarness(
            messageDao = messageDao,
            chatDao = chatDao,
            userDao = userDao,
            contactDao = contactDao,
            secureStorage = secureStorage,
            outboxQueueManager = outbox,
            ratchetEngine = ratchetEngine,
            webSocket = webSocket,
            dtn = dtn,
            chatRepository = chatRepository,
            dhPriv = dhPriv,
            dhPub = dhPub,
            signPriv = signPriv,
            signPub = signPub
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateDummy(clazz: Class<T>): T {
        val unsafeField = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafe = unsafeField.get(null)
        val alloc = unsafe.javaClass.getMethod("allocateInstance", Class::class.java)
        return alloc.invoke(unsafe, clazz) as T
    }

    private class DummyContext : ContextWrapper(null)

    private class RecordingWebSocketManager(
        private val outboxQueueManager: ChatOutboxQueueManager
    ) : WebSocketManager() {
        val sentPackets = mutableListOf<NexaWirePacket>()

        init {
            _connectionState.value = ConnectionState.Connected
        }

        override fun sendPacket(packet: NexaWirePacket): Boolean {
            if (packet.type == PacketType.PACKET_MESSAGE) {
                sentPackets.add(packet)
            }
            outboxQueueManager.notifyServerAck(packet.packetId)
            return true
        }
    }

    private class RecordingDtnRepository : DtnRepository {
        val createdTexts = mutableListOf<String>()
        override val meshState: StateFlow<MeshState> = MutableStateFlow(MeshState.Idle)
        override val heldEnvelopeCount: Flow<Int> = flowOf(0)
        override fun startMesh() {}
        override fun stopMesh() {}
        override suspend fun createAndCacheEnvelope(
            recipientNxId: String,
            recipientPublicKeyHex: String,
            plainText: String,
            packetId: String
        ): Result<DtnEnvelope> {
            createdTexts.add(plainText)
            return Result.success(
                DtnEnvelope(
                    envelopeId = ByteArray(16),
                    blindToken = ByteArray(16),
                    hopLimit = 5,
                    expiresAtEpochSec = (System.currentTimeMillis() / 1000L) + 60L,
                    encryptedPayload = plainText.toByteArray()
                )
            )
        }
        override suspend fun ingestInboundEnvelope(envelope: DtnEnvelope): Boolean = false
        override suspend fun checkAndConsumeEnvelopesForMe(): List<DtnEnvelope> = emptyList()
        override suspend fun triggerOpportunisticDump(): Result<Int> = Result.success(0)
        override fun whitelistMeshPeer(peerId: String) {}
    }

    private class FakeHandshakeApi(private val prekeys: Map<String, String>) : HandshakeApi {
        override suspend fun getUserPrekey(nxId: String): PrekeyBundle {
            val key = prekeys[nxId.uppercase()] ?: "cc".repeat(32)
            return PrekeyBundle(nxId = nxId, deviceId = "dev_$nxId", identityKeyHex = key, signingKeyHex = key, signedPrekeyHex = key, signedPrekeySignatureHex = "00")
        }
        override suspend fun claimPrekey(targetNxId: String, targetDeviceId: String?, claimId: String) = getUserPrekey(targetNxId)
        override suspend fun dispatchHandshake(request: com.nexa.app.data.remote.dto.DispatchRequestDto) = true
        override suspend fun getPendingRequests(nxId: String): List<HandshakeEnvelope> = emptyList()
        override suspend fun registerPrekeyBundle(bundle: PrekeyBundle) = true
    }

    private class FakeConnectionApi(
        private val bobNxId: String,
        private val bobPubHex: String,
        private val isAccepted: Boolean
    ) : ConnectionApiService {
        override suspend fun discoverUser(sessionToken: String, nxId: String) =
            Result.failure<DiscoveredUserDto>(IOException("not used"))
        override suspend fun sendRequest(sessionToken: String, recipientNxId: String, introMessage: String?) =
            Result.failure<ConnectionRequestItemDto>(IOException("not used"))
        override suspend fun getIncomingRequests(sessionToken: String, limit: Int, offset: Int) =
            Result.success(emptyList<ConnectionRequestItemDto>())
        override suspend fun getOutgoingRequests(sessionToken: String, limit: Int, offset: Int) =
            Result.success(emptyList<ConnectionRequestItemDto>())
        override suspend fun acceptRequest(sessionToken: String, requestId: String) = Result.success(true)
        override suspend fun rejectRequest(sessionToken: String, requestId: String) = Result.success(true)
        override suspend fun cancelRequest(sessionToken: String, requestId: String) = Result.success(true)
        override suspend fun getConnections(sessionToken: String, limit: Int, offset: Int): Result<List<ConnectionItemDto>> {
            val list = if (isAccepted) {
                listOf(ConnectionItemDto(nxId = bobNxId, displayName = "Bob", publicKeyHex = bobPubHex, dhKeyHex = bobPubHex))
            } else {
                emptyList()
            }
            return Result.success(list)
        }
        override suspend fun removeConnection(sessionToken: String, targetNxId: String) = Result.success(true)
        override suspend fun blockUser(sessionToken: String, targetNxId: String) = Result.success(true)
        override suspend fun unblockUser(sessionToken: String, targetNxId: String) = Result.success(true)
        override suspend fun getBlockedUsers(sessionToken: String) = Result.success(emptyList<BlockedUserItemDto>())
    }

    private class FakeAuthApi : AuthApiService {
        override suspend fun requestOtp(request: RegisterInitRequest) = Result.failure<RegisterInitResponse>(UnsupportedOperationException())
        override suspend fun verifyOtpAndRegister(request: VerifyOtpRequest) = Result.failure<RegistrationSuccessResponse>(UnsupportedOperationException())
        override suspend fun verifyGoogleIdToken(idToken: String) = Result.failure<String>(UnsupportedOperationException())
        override suspend fun googleAuth(idToken: String, deviceId: String?, publicKeyHex: String?) = Result.failure<GoogleAuthResponse>(UnsupportedOperationException())
        override suspend fun requestLoginChallenge(request: LoginChallengeRequestDto) = Result.failure<LoginChallengeResponseDto>(UnsupportedOperationException())
        override suspend fun verifyLoginChallenge(request: LoginVerifyRequestDto) = Result.failure<LoginVerifyResponseDto>(UnsupportedOperationException())
        override suspend fun initiateReverseVerify(request: InitiateReverseVerifyRequestDto) = Result.failure<InitiateReverseVerifyResponseDto>(UnsupportedOperationException())
        override suspend fun getVerificationStatus(nonce: String) = Result.failure<VerificationStatusDto>(UnsupportedOperationException())
        override suspend fun resolveUser(target: String, sessionToken: String?) = Result.failure<UserResolveDto>(IOException("404"))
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

    private class PreAcceptMessageDao : MessageDao {
        override suspend fun deleteMessagesOlderThan(conversationId: String, cutoff: Long): Int = 0
        override suspend fun countLinkMessages(conversationId: String): Int = 0
        private val messages = MutableStateFlow<List<MessageEntity>>(emptyList())
        override fun getMessagesFlow(conversationId: String) = messages.map { list ->
            list.filter { it.conversationId == conversationId && !it.isDeleted }.sortedBy { it.timestamp }
        }
        override suspend fun getMessagesPaged(conversationId: String, limit: Int, offset: Int) = emptyList<MessageEntity>()
        override suspend fun getNextLocalSequence(conversationId: String): Long =
            (messages.value.filter { it.conversationId == conversationId }.maxOfOrNull { it.localSequence } ?: 0L) + 1L
        override suspend fun insertMessage(message: MessageEntity): Long {
            messages.value = messages.value.filterNot { it.packetId == message.packetId } + message
            return 1L
        }
        override suspend fun insertMessageIfNotExists(message: MessageEntity): Long {
            if (messages.value.any { it.packetId == message.packetId }) return -1L
            messages.value = messages.value + message
            return 1L
        }
        override suspend fun updateMessageStatus(packetId: String, status: String): Int {
            var count = 0
            messages.value = messages.value.map {
                if (it.packetId == packetId) { count++; it.copy(status = status) } else it
            }
            return count
        }
        override suspend fun updateMessageStatusMonotonic(packetId: String, targetStatus: String, targetRank: Int): Int {
            var count = 0
            messages.value = messages.value.map {
                if (it.packetId == packetId && MessageStatus.monotonicRank(it.status) < targetRank) {
                    count++
                    it.copy(status = targetStatus)
                } else it
            }
            return count
        }
        override suspend fun updateMessageContent(packetId: String, newContent: String, editedAt: Long) = 0
        override suspend fun tombstoneMessage(packetId: String, tombstoneText: String) = 0
        override suspend fun getUnreadIncomingPacketIds(conversationId: String) = emptyList<String>()
        override suspend fun getUnreadIncomingMessages(conversationId: String) = emptyList<MessageEntity>()
        override suspend fun softDeleteMessage(packetId: String) = 0
        override suspend fun updateStarredStatus(packetId: String, isStarred: Boolean) = 0
        override suspend fun markMessagesAsRead(conversationId: String) = 0
        override suspend fun getPendingOutgoingMessages(): List<MessageEntity> =
            messages.value.filter {
                it.isOutgoing && it.status in setOf("PENDING", "PENDING_ACCEPTANCE", "CREATED", "QUEUED")
            }.sortedWith(compareBy<MessageEntity> { it.clientSeq }.thenBy { it.timestamp })
        override suspend fun getMessageByPacketId(packetId: String) = messages.value.firstOrNull { it.packetId == packetId }
        override suspend fun getLatestMessage(conversationId: String) =
            messages.value.filter { it.conversationId == conversationId && !it.isDeleted }.maxByOrNull { it.timestamp }
        override suspend fun searchMessagesInConversation(conversationId: String, query: String) = emptyList<MessageEntity>()
        override suspend fun getFirstMessageOnDate(conversationId: String, startOfDay: Long, endOfDay: Long): MessageEntity? = null
        override suspend fun getMessagesOnDate(conversationId: String, startOfDay: Long, endOfDay: Long) = emptyList<MessageEntity>()
        override suspend fun countMessagesOnDate(conversationId: String, startOfDay: Long, endOfDay: Long) = 0
        override suspend fun countMessagesBeforeTimestamp(conversationId: String, timestamp: Long) = 0
        override fun getPinnedMessagesFlow(conversationId: String, currentTimeMillis: Long) = flowOf(emptyList<MessageEntity>())
        override suspend fun getPinnedMessages(conversationId: String, currentTimeMillis: Long) = emptyList<MessageEntity>()
        override suspend fun getPinnedMessagesCount(conversationId: String, currentTimeMillis: Long) = 0
        override suspend fun updatePinStatus(packetId: String, isPinned: Boolean, pinnedExpiresAt: Long?, pinnedAt: Long?) = 0
        override suspend fun unpinMessage(packetId: String) = 0
        override suspend fun clearExpiredPins(conversationId: String, currentTimeMillis: Long) = 0
        override suspend fun deleteMessagesForConversation(conversationId: String) = 0
        override suspend fun getMessageIdsAfterTimestamp(conversationId: String, afterTimestamp: Long, limit: Int) = emptyList<String>()
        override suspend fun getMessagesAfterTimestamp(conversationId: String, afterTimestamp: Long, limit: Int) = emptyList<MessageEntity>()
    }

    private class PreAcceptChatDao : ChatDao {
        override suspend fun setDisappearingSeconds(conversationId: String, seconds: Long): Int = 0
        override suspend fun getDisappearingSeconds(conversationId: String): Long? = null
        override suspend fun getDisappearingConversationIds(): List<String> = emptyList()
        private val chats = MutableStateFlow<Map<String, ChatEntity>>(emptyMap())
        override fun getChatsFlow() = chats.map { it.values.toList() }
        override fun getArchivedChatsFlow() = flowOf(emptyList<ChatEntity>())
        override fun getChatsByTypeFlow(chatType: String) = flowOf(emptyList<ChatEntity>())
        override suspend fun upsertChat(chat: ChatEntity): Long {
            chats.value = chats.value + (chat.conversationId to chat)
            return 1L
        }
        override suspend fun getChatByParticipant(nxId: String) = chats.value.values.firstOrNull { it.participantNxId.equals(nxId, true) }
        override suspend fun getChatById(conversationId: String) = chats.value[conversationId]
        override suspend fun resetUnreadCount(conversationId: String) = 1
        override suspend fun markConversationUnread(conversationId: String, updatedAt: Long) = 1
        override suspend fun deleteChat(conversationId: String) = 1
        override suspend fun updateParticipantName(nxId: String, newName: String) = 1
        override suspend fun clearLastMessageText(conversationId: String) = 1
        override suspend fun updatePinStatus(conversationId: String, isPinned: Boolean, pinPosition: Int, pinnedAt: Long?, updatedAt: Long) = 1
        override suspend fun updateArchiveStatus(conversationId: String, isArchived: Boolean, archivedAt: Long?, updatedAt: Long) = 1
        override suspend fun updateMuteStatus(conversationId: String, isMuted: Boolean, mutedUntil: Long, updatedAt: Long) = 1
        override suspend fun updateLastMessage(conversationId: String, text: String, timestamp: Long, lastMessageId: String?, lastSenderNxId: String?) = 1
        override suspend fun incrementUnread(conversationId: String) = 1
        override suspend fun countActiveChats() = chats.value.size
        override suspend fun setPriorityBackup(conversationId: String, isPriority: Boolean, updatedAt: Long) = 1
        override suspend fun setConversationBackupPolicy(conversationId: String, policy: String, customCategoriesJson: String?, isPriority: Boolean, updatedAt: Long) = 1
        override fun getPriorityChatsFlow() = flowOf(emptyList<ChatEntity>())
        override fun getPriorityPersonalChatsFlow() = flowOf(emptyList<ChatEntity>())
        override fun getPriorityGroupChatsFlow() = flowOf(emptyList<ChatEntity>())
        override fun getAllPersonalChatsFlow() = flowOf(emptyList<ChatEntity>())
        override fun getAllGroupChatsFlow() = flowOf(emptyList<ChatEntity>())
        override suspend fun getAllChatsForBackup() = chats.value.values.toList()
        override suspend fun getPriorityChatIds() = emptyList<String>()
        override fun getPriorityChatCountFlow() = flowOf(0)
        override fun getPriorityPersonalChatCountFlow() = flowOf(0)
        override fun getPriorityGroupChatCountFlow() = flowOf(0)
        override fun getExcludedChatCountFlow() = flowOf(0)
        override fun getCustomPolicyChatCountFlow() = flowOf(0)
        override suspend fun clearAllPriorityBackups(updatedAt: Long) = 0
    }

    private class PreAcceptUserDao(private val user: UserEntity) : UserDao {
        override suspend fun saveUserProfile(user: UserEntity) = 1L
        override fun getProfileByNxIdFlow(nxId: String) = flowOf(user)
        override suspend fun getProfileByNxId(nxId: String) = if (user.nxId == nxId) user else null
        override suspend fun getLocalProfile() = user
        override fun getActiveUserFlow() = flowOf(user)
        override suspend fun getActiveNxId() = user.nxId
        override suspend fun countVerifiedUsers() = 1
        override suspend fun updateFullName(nxId: String, fullName: String) = 1
        override suspend fun updatePhoneNumber(nxId: String, phoneNumber: String) = 1
        override suspend fun deleteDemoProfile() = 0
        override suspend fun deleteProfileByNxId(nxId: String) = 0
        override suspend fun clearProfile() = 0
    }

    private class PreAcceptContactDao(initial: ContactEntity) : ContactDao {
        private val contacts = MutableStateFlow(mapOf(initial.nxId.uppercase() to initial))
        override suspend fun upsertContact(contact: ContactEntity): Long {
            contacts.value = contacts.value + (contact.nxId.uppercase() to contact)
            return 1L
        }
        override fun getContactsByStatus(status: ContactStatus) = contacts.map { it.values.filter { c -> c.status == status } }
        override suspend fun getContact(nxId: String) = contacts.value[nxId.uppercase()]
        override suspend fun updateStatus(nxId: String, newStatus: ContactStatus): Int {
            val cur = contacts.value[nxId.uppercase()] ?: return 0
            contacts.value = contacts.value + (nxId.uppercase() to cur.copy(status = newStatus))
            return 1
        }
        override suspend fun updateStatusMuted(nxId: String, isMuted: Boolean) = 1
        override suspend fun deleteContact(nxId: String) = 1
        override fun getPendingReceivedCount() = flowOf(0)
        override fun getAllContacts() = contacts.map { it.values.toList() }
        override suspend fun updateNickname(nxId: String, nickname: String?) = 1
        override suspend fun updateDeviceContactName(nxId: String, deviceContactName: String?) = 1
        override fun searchContacts(query: String) = flowOf(emptyList<ContactEntity>())
        override suspend fun updatePeerPhoneSharing(nxId: String, isShared: Boolean, phone: String?) = 1
        override suspend fun updateAvatarUrl(nxId: String, avatarUrl: String?) = 1
        override suspend fun updateDeviceContactPhotoUri(nxId: String, photoUri: String?) = 1
        override suspend fun isUserBlocked(nxId: String) = false
        override fun isUserBlockedSync(nxId: String) = false
        override suspend fun getBlockedContactsList() = emptyList<ContactEntity>()
    }

    private class PreAcceptRatchetDao : RatchetDao {
        private val sessions = mutableMapOf<String, RatchetStateEntity>()
        override suspend fun upsertSession(session: RatchetStateEntity): Long {
            sessions[session.contactNxId] = session
            return 1L
        }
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

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
