package com.nexa.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.google.crypto.tink.subtle.X25519
import com.nexa.app.core.crypto.DoubleRatchetEngine
import com.nexa.app.core.crypto.Ed25519Signer
import com.nexa.app.core.crypto.PrekeyBundle
import com.nexa.app.core.dtn.DtnBloomFilter
import com.nexa.app.core.dtn.DtnConstants
import com.nexa.app.core.dtn.DtnEnvelope
import com.nexa.app.core.group.GroupConfig
import com.nexa.app.core.model.HandshakeEnvelope
import com.nexa.app.core.network.NetworkReconnectFlushObserver
import com.nexa.app.core.ordering.ChatOutboxQueueManager
import com.nexa.app.core.proto.AckStatus
import com.nexa.app.core.proto.DeliveryAckPayload
import com.nexa.app.core.proto.NexaWirePacket
import com.nexa.app.core.proto.PacketType
import com.nexa.app.core.security.SecureStorage
import com.nexa.app.core.sms.nx1.InMemorySmsInboundPartStore
import com.nexa.app.core.sms.nx1.Nx1Cipher
import com.nexa.app.core.sms.nx1.Nx1Codec
import com.nexa.app.core.sms.nx1.Nx1DecryptResult
import com.nexa.app.core.sms.nx1.Nx1InboundPart
import com.nexa.app.core.sms.nx1.Nx1KeySchedule
import com.nexa.app.core.sms.nx1.Nx1MessagePacket
import com.nexa.app.core.sms.nx1.Nx1ParseResult
import com.nexa.app.core.sms.nx1.SmsAssemblyStatus
import com.nexa.app.core.sms.nx1.SmsMultipartAssembler
import com.nexa.app.core.transport.NexaUniversalTransportIngest
import com.nexa.app.core.transport.TransportMedium
import com.nexa.app.data.local.dao.ActivityNotificationDao
import com.nexa.app.data.local.dao.ChatDao
import com.nexa.app.data.local.dao.ChatMemberDao
import com.nexa.app.data.local.dao.ContactDao
import com.nexa.app.data.local.dao.MessageDao
import com.nexa.app.data.local.dao.RatchetDao
import com.nexa.app.data.local.dao.UserDao
import com.nexa.app.data.local.entity.ActivityActionState
import com.nexa.app.data.local.entity.ActivityCategory
import com.nexa.app.data.local.entity.ActivityNotificationEntity
import com.nexa.app.data.local.entity.ActivitySubType
import com.nexa.app.data.local.entity.ChatEntity
import com.nexa.app.data.local.entity.ChatMemberEntity
import com.nexa.app.data.local.entity.ContactEntity
import com.nexa.app.data.local.entity.ContactStatus
import com.nexa.app.data.local.entity.MessageEntity
import com.nexa.app.data.local.entity.RatchetStateEntity
import com.nexa.app.data.local.entity.SkippedKeyEntity
import com.nexa.app.data.local.entity.UserEntity
import com.nexa.app.data.remote.api.ConnectionApiService
import com.nexa.app.data.remote.api.GroupApiService
import com.nexa.app.data.remote.api.HandshakeApi
import com.nexa.app.data.remote.api.RemoteGroupDto
import com.nexa.app.data.remote.api.RemoteGroupMemberDto
import com.nexa.app.data.remote.dto.BlockedUserItemDto
import com.nexa.app.data.remote.dto.ConnectionItemDto
import com.nexa.app.data.remote.dto.ConnectionRequestItemDto
import com.nexa.app.data.remote.dto.DiscoveredUserDto
import com.nexa.app.data.remote.dto.DispatchRequestDto
import com.nexa.app.data.repository.ActivityNotificationRepositoryImpl
import com.nexa.app.data.repository.ContactRepositoryImpl
import com.nexa.app.data.repository.GroupSyncRepository
import com.nexa.app.data.remote.api.QrSyncApi
import com.nexa.app.data.local.preferences.TransportRouteMode
import com.nexa.app.core.qr.QrPayloadCodec
import com.nexa.app.core.qr.QrPeerPayload
import com.nexa.app.core.qr.QrSecurityValidator
import com.nexa.app.core.qr.QrValidationResult
import com.nexa.app.data.remote.dtn.MeshState
import com.nexa.app.domain.model.ChatConversation
import com.nexa.app.domain.model.Message
import com.nexa.app.domain.model.MessageStatus
import com.nexa.app.domain.model.TransportType
import com.nexa.app.domain.repository.ChatRepository
import com.nexa.app.domain.repository.DtnRepository
import com.nexa.app.presentation.chat.ChatUiEvent
import com.nexa.app.presentation.chat.ChatViewModel
import com.nexa.app.presentation.group.GroupProfileViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Automated Two-User End-to-End Flow Verification Suite:
 * 1. User A <-> User B discovery, connection request, accept, bilateral E2EE session creation & live message.
 * 2. Bidirectional two-user messaging across Internet (WebSocket + ACKs), Carrier SMS (`NX1:`), & Offline Mesh (DTN).
 * 3. Real multi-user Group creation (`User A`), backend sync & WS push (`GROUP_CREATED` / `ADDED_TO_GROUP`),
 *    `Activity & Requests` alert & `Added by User A` attribution for `User B`, bidirectional E2EE group chat,
 *    and `ADMINS_ONLY` permission enforcement.
 */
class TwoUserEndToEndFlowTests {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // =========================================================================
    // 1. Two-User Connection Handshake (Discover -> Request -> Accept -> E2EE)
    // =========================================================================

    @Test
    fun twoUserConnectionHandshake_discoverRequestAcceptAndBilateralE2eeSession() = runBlocking {
        val aliceNxId = "NX-ALICE-01"
        val bobNxId = "NX-BOB-02"

        val aliceDhPriv = X25519.generatePrivateKey()
        val aliceDhPub = X25519.publicFromPrivate(aliceDhPriv)
        val bobDhPriv = X25519.generatePrivateKey()
        val bobDhPub = X25519.publicFromPrivate(bobDhPriv)

        val aliceSignPriv = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val aliceSignPub = Ed25519Signer.derivePublicKey(aliceSignPriv)
        val bobSignPriv = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val bobSignPub = Ed25519Signer.derivePublicKey(bobSignPriv)

        val sharedBackend = FakeConnectionBackend()
        sharedBackend.registerUser(aliceNxId, "Alice", aliceDhPub.toHex(), aliceSignPub.toHex(), "tok_alice")
        sharedBackend.registerUser(bobNxId, "Bob", bobDhPub.toHex(), bobSignPub.toHex(), "tok_bob")

        val aliceContactDao = InMemoryContactDao()
        val bobContactDao = InMemoryContactDao()
        val aliceRatchet = DoubleRatchetEngine(InMemoryRatchetDao()) { aliceDhPriv to aliceDhPub }
        val bobRatchet = DoubleRatchetEngine(InMemoryRatchetDao()) { bobDhPriv to bobDhPub }

        val ctx = createTestContext(tempFolder.newFolder("conn_files"), tempFolder.newFolder("conn_cache"))
        val alicePrefs = InMemorySharedPrefs(aliceNxId, "tok_alice")
        val bobPrefs = InMemorySharedPrefs(bobNxId, "tok_bob")

        val aliceRepo = ContactRepositoryImpl(
            context = ctx,
            contactDao = aliceContactDao,
            handshakeApi = sharedBackend,
            secureStorage = SecureStorage(context = null, testPrefs = alicePrefs).apply {
                saveActiveNxId(aliceNxId)
                saveAuthToken("tok_alice")
            },
            keystoreManager = null,
            doubleRatchetEngine = aliceRatchet,
            connectionApiService = sharedBackend,
            dhKeyPairProvider = { aliceDhPriv.copyOf() to aliceDhPub.toHex() },
            signingKeyPairProvider = { aliceSignPriv.copyOf() to aliceSignPub.toHex() }
        )
        val bobRepo = ContactRepositoryImpl(
            context = ctx,
            contactDao = bobContactDao,
            handshakeApi = sharedBackend,
            secureStorage = SecureStorage(context = null, testPrefs = bobPrefs).apply {
                saveActiveNxId(bobNxId)
                saveAuthToken("tok_bob")
            },
            keystoreManager = null,
            doubleRatchetEngine = bobRatchet,
            connectionApiService = sharedBackend,
            dhKeyPairProvider = { bobDhPriv.copyOf() to bobDhPub.toHex() },
            signingKeyPairProvider = { bobSignPriv.copyOf() to bobSignPub.toHex() }
        )

        // 1. Alice discovers Bob by NX-ID and sends Connection Request
        val discovered = aliceRepo.discoverUser(bobNxId).getOrThrow()
        assertEquals(bobNxId, discovered.nxId)
        assertEquals(bobDhPub.toHex(), discovered.publicKeyHex)

        val sendRes = aliceRepo.sendFriendRequest(bobNxId, "Hey Bob, let's connect!")
        assertTrue("sendFriendRequest must succeed: ${sendRes.exceptionOrNull()}", sendRes.isSuccess)
        assertEquals(ContactStatus.REQUEST_SENT, aliceContactDao.getContact(bobNxId)?.status)

        // 2. Bob receives real-time CONNECTION_REQUEST_RECEIVED push and accepts it
        val inboundEventsForBob = sharedBackend.drainEvents(bobNxId)
        assertTrue(inboundEventsForBob.any { it.first == "CONNECTION_REQUEST_RECEIVED" })
        bobRepo.handleRealtimeConnectionEvent("CONNECTION_REQUEST_RECEIVED", inboundEventsForBob.first().second)

        val bobIncoming = bobRepo.getIncomingConnectionRequests().getOrThrow()
        assertEquals(1, bobIncoming.size)
        val reqId = bobIncoming.first().id
        val bobAliceEntity = bobContactDao.getContact(aliceNxId)!!
        assertEquals(ContactStatus.REQUEST_RECEIVED, bobAliceEntity.status)

        val acceptRes = bobRepo.acceptConnectionRequestById(reqId, bobAliceEntity)
        assertTrue("acceptConnectionRequestById must succeed", acceptRes.isSuccess)
        assertEquals(ContactStatus.MUTUAL_FRIEND, bobContactDao.getContact(aliceNxId)?.status)

        // 3. Alice receives CONNECTION_REQUEST_ACCEPTED WS event immediately (no restart needed)
        val aliceAcceptEvents = sharedBackend.drainEvents(aliceNxId)
        assertTrue(aliceAcceptEvents.any { it.first == "CONNECTION_REQUEST_ACCEPTED" })
        aliceRepo.handleRealtimeConnectionEvent("CONNECTION_REQUEST_ACCEPTED", aliceAcceptEvents.first().second)
        assertEquals(ContactStatus.MUTUAL_FRIEND, aliceContactDao.getContact(bobNxId)?.status)

        // 4. Both Alice & Bob exchange live E2EE messages immediately over their established Double Ratchet session
        val envAtoB = aliceRatchet.ratchetEncrypt(bobNxId, "Hello Bob, handshake live!".toByteArray(StandardCharsets.UTF_8), bobDhPub)
        val plainB = bobRatchet.ratchetDecrypt(aliceNxId, envAtoB)
        assertNotNull(plainB)
        assertEquals("Hello Bob, handshake live!", plainB!!.toString(StandardCharsets.UTF_8))

        val envBtoA = bobRatchet.ratchetEncrypt(aliceNxId, "Hi Alice, mutual E2EE active!".toByteArray(StandardCharsets.UTF_8), aliceDhPub)
        val plainA = aliceRatchet.ratchetDecrypt(bobNxId, envBtoA)
        assertNotNull(plainA)
        assertEquals("Hi Alice, mutual E2EE active!", plainA!!.toString(StandardCharsets.UTF_8))
    }

    // =========================================================================
    // 2. Bidirectional Messaging Over All 3 Transports (Internet, SMS, Mesh)
    // =========================================================================

    @Test
    fun twoUserBidirectionalMessaging_internetSmsAndMeshRoundTrip() = runBlocking {
        val aliceNxId = "NX-ALICE-01"
        val bobNxId = "NX-BOB-02"
        val aliceDhPriv = X25519.generatePrivateKey()
        val aliceDhPub = X25519.publicFromPrivate(aliceDhPriv)
        val bobDhPriv = X25519.generatePrivateKey()
        val bobDhPub = X25519.publicFromPrivate(bobDhPriv)

        val aliceRatchet = DoubleRatchetEngine(InMemoryRatchetDao()) { aliceDhPriv to aliceDhPub }
        val bobRatchet = DoubleRatchetEngine(InMemoryRatchetDao()) { bobDhPriv to bobDhPub }

        val aliceMsgDao = InMemoryMessageDao()
        val bobMsgDao = InMemoryMessageDao()
        val relayedToAlice = CopyOnWriteArrayList<NexaWirePacket>()
        val relayedToBob = CopyOnWriteArrayList<NexaWirePacket>()

        val bobIngest = NexaUniversalTransportIngest(
            messageDao = bobMsgDao,
            chatDao = InMemoryChatDao(),
            userDao = InMemoryUserDao(UserEntity(bobNxId, "Bob", "+910002", age = null, gender = null, bio = null, publicKeyHex = bobDhPub.toHex(), isVerified = true)),
            contactDao = InMemoryContactDao(),
            doubleRatchetEngine = bobRatchet,
            ackDispatcher = { ack, _ -> relayedToAlice.add(ack) }
        )
        val aliceIngest = NexaUniversalTransportIngest(
            messageDao = aliceMsgDao,
            chatDao = InMemoryChatDao(),
            userDao = InMemoryUserDao(UserEntity(aliceNxId, "Alice", "+910001", age = null, gender = null, bio = null, publicKeyHex = aliceDhPub.toHex(), isVerified = true)),
            contactDao = InMemoryContactDao(),
            doubleRatchetEngine = aliceRatchet,
            ackDispatcher = { ack, _ -> relayedToBob.add(ack) }
        )

        // --- A. Internet Mode (Bidirectional + Offline Reconnect Flush + 4-State Ticks) ---
        val msgIdA = UUID.randomUUID().toString()
        aliceMsgDao.insertMessage(
            MessageEntity(
                packetId = msgIdA, conversationId = "${aliceNxId}_$bobNxId",
                senderNxId = aliceNxId, recipientNxId = bobNxId,
                plainTextContent = "Ping via Internet relay", status = MessageStatus.PENDING.name,
                timestamp = 1_000L, isOutgoing = true, transportType = TransportType.INTERNET.name, clientSeq = 1L
            )
        )
        // Reconnect auto-flush advances PENDING -> SENT
        val outboxDispatched = mutableListOf<String>()
        val flushObserver = NetworkReconnectFlushObserver(
            flushMessages = {
                aliceMsgDao.getPendingOutgoingMessages().forEach {
                    outboxDispatched.add(it.packetId)
                    aliceMsgDao.updateMessageStatusMonotonic(it.packetId, MessageStatus.SENT.name, MessageStatus.monotonicRank(MessageStatus.SENT))
                }
                outboxDispatched.size
            },
            flushMediaTransfers = { 0 },
            reconnectRelay = {},
            scheduleBackgroundFallback = {},
            scope = this
        )
        flushObserver.triggerFlushNow("test_ws_connected")
        assertEquals(MessageStatus.SENT.name, aliceMsgDao.getMessageByPacketId(msgIdA)?.status)

        val wireA = NexaWirePacket(
            packetId = msgIdA, type = PacketType.PACKET_MESSAGE,
            senderNxId = aliceNxId, recipientNxId = bobNxId, timestamp = 1_000L,
            message = aliceRatchet.ratchetEncrypt(bobNxId, "Ping via Internet relay".toByteArray(), bobDhPub).toProtobufPayload(clientSeq = 1L)
        )
        assertTrue(bobIngest.ingestWirePacket(wireA, TransportMedium.INTERNET_WS))
        assertEquals("Ping via Internet relay", bobMsgDao.getMessageByPacketId(msgIdA)?.plainTextContent)
        assertTrue(aliceIngest.ingestWirePacket(relayedToAlice.last(), TransportMedium.INTERNET_WS))
        assertEquals(MessageStatus.DELIVERED.name, aliceMsgDao.getMessageByPacketId(msgIdA)?.status)

        val msgIdB = UUID.randomUUID().toString()
        val wireB = NexaWirePacket(
            packetId = msgIdB, type = PacketType.PACKET_MESSAGE,
            senderNxId = bobNxId, recipientNxId = aliceNxId, timestamp = 2_000L,
            message = bobRatchet.ratchetEncrypt(aliceNxId, "Pong back from Bob!".toByteArray(), aliceDhPub).toProtobufPayload(clientSeq = 1L)
        )
        assertTrue(aliceIngest.ingestWirePacket(wireB, TransportMedium.INTERNET_WS))
        assertEquals("Pong back from Bob!", aliceMsgDao.getMessageByPacketId(msgIdB)?.plainTextContent)

        // --- B. Carrier SMS (`NX1:`) Bidirectional E2EE PDU Round-Trip ---
        val smsSharedA = X25519.computeSharedSecret(aliceDhPriv, bobDhPub)
        val smsSharedB = X25519.computeSharedSecret(bobDhPriv, aliceDhPub)
        val keysA = Nx1KeySchedule.deriveDirectionKeys(Nx1KeySchedule.deriveSessionRoot(smsSharedA, aliceNxId, bobNxId, 1), aliceNxId, bobNxId, 1)
        val keysB = Nx1KeySchedule.deriveDirectionKeys(Nx1KeySchedule.deriveSessionRoot(smsSharedB, bobNxId, aliceNxId, 1), bobNxId, aliceNxId, 1)

        val smsId1 = Nx1Codec.newMessageId()
        val smsCt1 = Nx1Cipher.encryptPart(keysA, 1L, smsId1, aliceNxId, bobNxId, "SMS A->B E2EE".toByteArray())
        val smsPdu1 = Nx1Codec.encodeMessage(Nx1MessagePacket(messageId = smsId1, partIndex = 0, totalParts = 1, payload = smsCt1))
        val parsedSms1 = Nx1Codec.parseBody(smsPdu1).filterIsInstance<Nx1ParseResult.Message>().single()
        val smsAsmB = SmsMultipartAssembler(InMemorySmsInboundPartStore())
        val nowMs = System.currentTimeMillis()
        val asmOut1 = smsAsmB.accept(Nx1InboundPart(smsId1, aliceNxId, 0, 1, parsedSms1.packet.payload, nowMs), now = nowMs)
        assertEquals(SmsAssemblyStatus.COMPLETE, asmOut1.status)
        val decSms1 = Nx1Cipher.decryptPart(keysB, smsId1, aliceNxId, bobNxId, asmOut1.assembled!!)
        assertEquals("SMS A->B E2EE", (decSms1 as Nx1DecryptResult.Success).plaintext.toString(StandardCharsets.UTF_8))

        val smsId2 = Nx1Codec.newMessageId()
        val smsCt2 = Nx1Cipher.encryptPart(keysB, 1L, smsId2, bobNxId, aliceNxId, "SMS B->A reply!".toByteArray())
        val smsPdu2 = Nx1Codec.encodeMessage(Nx1MessagePacket(messageId = smsId2, partIndex = 0, totalParts = 1, payload = smsCt2))
        val parsedSms2 = Nx1Codec.parseBody(smsPdu2).filterIsInstance<Nx1ParseResult.Message>().single()
        val smsAsmA = SmsMultipartAssembler(InMemorySmsInboundPartStore())
        val asmOut2 = smsAsmA.accept(Nx1InboundPart(smsId2, bobNxId, 0, 1, parsedSms2.packet.payload, nowMs), now = nowMs)
        val decSms2 = Nx1Cipher.decryptPart(keysA, smsId2, bobNxId, aliceNxId, asmOut2.assembled!!)
        assertEquals("SMS B->A reply!", (decSms2 as Nx1DecryptResult.Success).plaintext.toString(StandardCharsets.UTF_8))

        // --- C. Offline Nearby Mesh (DTN Multi-Hop Ed25519 + Bloom + Decrypt) ---
        val idPrivA = ByteArray(32) { 0x41.toByte() }
        val idPubA = Ed25519Signer.derivePublicKey(idPrivA)
        val meshPktId = UUID.randomUUID().toString()
        val meshWire = NexaWirePacket(
            packetId = meshPktId, type = PacketType.PACKET_MESSAGE,
            senderNxId = aliceNxId, recipientNxId = bobNxId, timestamp = 3_000L,
            message = aliceRatchet.ratchetEncrypt(bobNxId, "Offline Nearby Mesh Hop".toByteArray(), bobDhPub).toProtobufPayload(clientSeq = 2L)
        ).encode()
        val dtnEnv = DtnEnvelope.createAuthenticated(ByteArray(16) { 0x1A.toByte() }, meshWire, idPrivA, idPubA, hopLimit = DtnConstants.DEFAULT_HOP_LIMIT)
        val relayEnv = DtnEnvelope.deserialize(dtnEnv.serialize())!!.withDecrementedHop()!!
        assertEquals((DtnConstants.DEFAULT_HOP_LIMIT - 1).toByte(), relayEnv.hopLimit)
        assertTrue(relayEnv.verifySignature())
        val bloom = DtnBloomFilter()
        assertFalse(bloom.contains(relayEnv.envelopeIdHex))
        bloom.add(relayEnv.envelopeIdHex)
        assertTrue(bobIngest.ingestWirePacket(NexaWirePacket.decode(relayEnv.encryptedPayload), TransportMedium.OFFLINE_MESH))
        assertEquals("Offline Nearby Mesh Hop", bobMsgDao.getMessageByPacketId(meshPktId)?.plainTextContent)
    }

    // =========================================================================
    // 3. Real Multi-User Group Create, Sync, Added-By, Permissions & Chat
    // =========================================================================

    @Test
    fun twoUserMultiUserGroup_createRealtimeSyncAddedByAttributionPermissionsAndGroupChat() = runBlocking {
        val aliceNxId = "NX-ALICE-01"
        val bobNxId = "NX-BOB-02"
        val aliceDhPriv = X25519.generatePrivateKey()
        val aliceDhPub = X25519.publicFromPrivate(aliceDhPriv)
        val bobDhPriv = X25519.generatePrivateKey()
        val bobDhPub = X25519.publicFromPrivate(bobDhPriv)

        val fakeGroupApi = FakeGroupBackend(
            profiles = mapOf(
                aliceNxId to ("Alice" to aliceDhPub.toHex()),
                bobNxId to ("Bob" to bobDhPub.toHex())
            )
        )

        val aliceChatDao = InMemoryChatDao()
        val aliceMemberDao = InMemoryChatMemberDao()
        val aliceContactDao = InMemoryContactDao()
        val aliceMsgDao = InMemoryMessageDao()
        val aliceUserDao = InMemoryUserDao(UserEntity(aliceNxId, "Alice", "+910001", age = null, gender = null, bio = null, publicKeyHex = aliceDhPub.toHex(), isVerified = true))
        val aliceNotifDao = InMemoryActivityNotificationDao()

        val bobChatDao = InMemoryChatDao()
        val bobMemberDao = InMemoryChatMemberDao()
        val bobContactDao = InMemoryContactDao()
        val bobMsgDao = InMemoryMessageDao()
        val bobUserDao = InMemoryUserDao(UserEntity(bobNxId, "Bob", "+910002", age = null, gender = null, bio = null, publicKeyHex = bobDhPub.toHex(), isVerified = true))
        val bobNotifDao = InMemoryActivityNotificationDao()

        val aliceGroupSync = GroupSyncRepository(
            groupApiService = fakeGroupApi,
            chatDao = aliceChatDao,
            chatMemberDao = aliceMemberDao,
            contactDao = aliceContactDao,
            userDao = aliceUserDao,
            messageDao = aliceMsgDao,
            secureStorage = SecureStorage(context = null, testPrefs = InMemorySharedPrefs(aliceNxId, "tok_alice")).apply {
                saveActiveNxId(aliceNxId)
                saveAuthToken("tok_alice")
            },
            activityNotificationRepository = ActivityNotificationRepositoryImpl(aliceNotifDao)
        )
        val bobGroupSync = GroupSyncRepository(
            groupApiService = fakeGroupApi,
            chatDao = bobChatDao,
            chatMemberDao = bobMemberDao,
            contactDao = bobContactDao,
            userDao = bobUserDao,
            messageDao = bobMsgDao,
            secureStorage = SecureStorage(context = null, testPrefs = InMemorySharedPrefs(bobNxId, "tok_bob")).apply {
                saveActiveNxId(bobNxId)
                saveAuthToken("tok_bob")
            },
            activityNotificationRepository = ActivityNotificationRepositoryImpl(bobNotifDao)
        )

        // 1. Alice creates real multi-user group "Project Phoenix"
        val created = aliceGroupSync.createGroup("Project Phoenix", "Two-user E2EE group sync", listOf(bobNxId)).getOrThrow()
        assertTrue(created.groupId.startsWith("GRP-"))
        assertEquals(GroupConfig.CHAT_TYPE_GROUP, aliceChatDao.getChatById(created.groupId)?.chatType)

        // 2. Backend dispatches real-time GROUP_CREATED / ADDED_TO_GROUP event to Bob
        val bobGroupEvents = fakeGroupApi.drainEvents(bobNxId)
        assertTrue(bobGroupEvents.any { it.first == "GROUP_CREATED" || it.first == "ADDED_TO_GROUP" })
        val (evtType, evtPayload) = bobGroupEvents.first()
        assertTrue(bobGroupSync.handleRealtimeEvent(evtType, evtPayload))

        // Verify Bob's Room DB & Activity Center & GroupProfileViewModel attribution
        val bobGroupChat = bobChatDao.getChatById(created.groupId)
        assertNotNull("Bob must see group in Home Groups tab", bobGroupChat)
        assertEquals("Project Phoenix", bobGroupChat!!.title)
        assertEquals(GroupConfig.CHAT_TYPE_GROUP, bobGroupChat.chatType)

        val bobAlerts = bobNotifDao.getNotificationsForGroup(created.groupId)
        assertEquals(1, bobAlerts.size)
        assertEquals(ActivityCategory.GROUPS, bobAlerts.first().category)
        assertEquals(ActivitySubType.GROUP_ADDED, bobAlerts.first().subType)
        assertTrue(bobAlerts.first().body.contains("Alice"))

        val bobProfileVm = GroupProfileViewModel(
            groupId = created.groupId,
            chatDao = bobChatDao,
            chatMemberDao = bobMemberDao,
            contactDao = bobContactDao,
            userDao = bobUserDao,
            messageDao = bobMsgDao,
            activityNotificationDao = bobNotifDao,
            groupSyncRepository = bobGroupSync
        )
        // Give init{} coroutine brief turn on Dispatchers.IO
        kotlinx.coroutines.delay(150)
        assertFalse(bobProfileVm.uiState.value.isCurrentUserAdmin)
        assertEquals("Alice", bobProfileVm.uiState.value.addedByName)

        // 3. Bidirectional E2EE group messaging (pairwise Double Ratchet with groupId + ::peer:: normalization)
        val aliceRatchet = DoubleRatchetEngine(InMemoryRatchetDao()) { aliceDhPriv to aliceDhPub }
        val bobRatchet = DoubleRatchetEngine(InMemoryRatchetDao()) { bobDhPriv to bobDhPub }
        val acksToAlice = CopyOnWriteArrayList<NexaWirePacket>()

        val bobIngest = NexaUniversalTransportIngest(
            messageDao = bobMsgDao, chatDao = bobChatDao, userDao = bobUserDao,
            contactDao = bobContactDao, doubleRatchetEngine = bobRatchet,
            ackDispatcher = { ack, _ -> acksToAlice.add(ack) }
        )
        val aliceIngest = NexaUniversalTransportIngest(
            messageDao = aliceMsgDao, chatDao = aliceChatDao, userDao = aliceUserDao,
            contactDao = aliceContactDao, doubleRatchetEngine = aliceRatchet
        )

        val grpMsgId = "msg-grp-001"
        aliceMsgDao.insertMessage(
            MessageEntity(
                packetId = grpMsgId, conversationId = created.groupId,
                senderNxId = aliceNxId, recipientNxId = created.groupId,
                plainTextContent = "Welcome to Project Phoenix!", status = MessageStatus.SENT.name,
                timestamp = 5_000L, isOutgoing = true, transportType = TransportType.INTERNET.name, clientSeq = 1L
            )
        )
        val wireGrpA = NexaWirePacket(
            packetId = "${grpMsgId}::peer::$bobNxId",
            type = PacketType.PACKET_MESSAGE,
            senderNxId = aliceNxId,
            recipientNxId = bobNxId,
            groupId = created.groupId,
            timestamp = 5_000L,
            message = aliceRatchet.ratchetEncrypt(bobNxId, "Welcome to Project Phoenix!".toByteArray(), bobDhPub).toProtobufPayload(clientSeq = 1L)
        )
        assertTrue(bobIngest.ingestWirePacket(wireGrpA, TransportMedium.INTERNET_WS))
        val storedOnBob = bobMsgDao.getMessageByPacketId(grpMsgId)
        assertNotNull(storedOnBob)
        assertEquals(created.groupId, storedOnBob!!.conversationId)
        assertEquals("Welcome to Project Phoenix!", storedOnBob.plainTextContent)

        // Bob's Delivery ACK for the group message advances Alice's bubble to DELIVERED
        assertTrue(acksToAlice.isNotEmpty())
        assertTrue(aliceIngest.ingestWirePacket(acksToAlice.last(), TransportMedium.INTERNET_WS))
        assertEquals(MessageStatus.DELIVERED.name, aliceMsgDao.getMessageByPacketId(grpMsgId)?.status)

        // 4. Admin updates permissions -> ADMINS_ONLY propagates to Bob
        aliceGroupSync.updatePermissionsRemoteAndLocal(created.groupId, GroupConfig.PERMISSION_ADMINS_ONLY, GroupConfig.PERMISSION_ADMINS_ONLY)
        val permEvents = fakeGroupApi.drainEvents(bobNxId)
        assertTrue(permEvents.any { it.first == "GROUP_UPDATED" })
        bobGroupSync.handleRealtimeEvent(permEvents.last().first, permEvents.last().second)
        assertEquals(GroupConfig.PERMISSION_ADMINS_ONLY, bobChatDao.getChatById(created.groupId)?.sendPermission)
        assertEquals(GroupConfig.PERMISSION_ADMINS_ONLY, bobChatDao.getChatById(created.groupId)?.replyPermission)
    }

    // =========================================================================
    // 4. QR Scan -> CONNECTION_ESTABLISHED -> Immediate Mutual E2EE Session
    // =========================================================================

    @Test
    fun twoUserQrHandshake_syncAndConnectionEstablishedEventUnlocksMutualE2ee() = runBlocking {
        val aliceNxId = "NX-ALICE-QR"
        val bobNxId = "NX-BOB-QR"
        val aliceDhPriv = X25519.generatePrivateKey()
        val aliceDhPub = X25519.publicFromPrivate(aliceDhPriv)
        val bobDhPriv = X25519.generatePrivateKey()
        val bobDhPub = X25519.publicFromPrivate(bobDhPriv)
        val bobSignPriv = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val bobSignPub = Ed25519Signer.derivePublicKey(bobSignPriv)

        val backend = FakeConnectionBackend()
        backend.registerUser(aliceNxId, "Alice", aliceDhPub.toHex(), aliceDhPub.toHex(), "tok_alice")
        backend.registerUser(bobNxId, "Bob", bobDhPub.toHex(), bobSignPub.toHex(), "tok_bob")

        val bobContactDao = InMemoryContactDao()
        val bobRatchet = DoubleRatchetEngine(InMemoryRatchetDao()) { bobDhPriv to bobDhPub }
        val aliceRatchet = DoubleRatchetEngine(InMemoryRatchetDao()) { aliceDhPriv to aliceDhPub }

        val ctx = createTestContext(tempFolder.newFolder("qr_files"), tempFolder.newFolder("qr_cache"))
        val bobRepo = ContactRepositoryImpl(
            context = ctx,
            contactDao = bobContactDao,
            handshakeApi = backend,
            secureStorage = SecureStorage(context = null, testPrefs = InMemorySharedPrefs(bobNxId, "tok_bob")).apply {
                saveActiveNxId(bobNxId)
                saveAuthToken("tok_bob")
            },
            keystoreManager = null,
            doubleRatchetEngine = bobRatchet,
            connectionApiService = backend,
            dhKeyPairProvider = { bobDhPriv.copyOf() to bobDhPub.toHex() },
            signingKeyPairProvider = { bobSignPriv.copyOf() to bobSignPub.toHex() }
        )

        // Bob's signed QR payload scanned by Alice, who calls /api/v1/contacts/sync-qr
        val unsignedQr = QrPeerPayload(
            nxId = bobNxId,
            displayName = "Bob",
            identityPubKeyHex = bobSignPub.toHex(),
            dhPubKeyHex = bobDhPub.toHex(),
            blePeerId = "AA:BB:CC:DD:EE:02",
            expiresAtEpochSec = null,
            version = 1
        )
        val encodedQr = QrPayloadCodec.encode(unsignedQr, bobSignPriv)
        val qrPayload = QrPayloadCodec.decode(encodedQr)!!
        assertEquals(QrValidationResult.Valid, QrSecurityValidator.validate(qrPayload))

        // Alice establishes local bilateral session and posts syncQrHandshake with auth token
        aliceRatchet.initBilateralSession(bobNxId, aliceDhPriv, aliceDhPub, bobDhPub)
        var capturedAuthToken: String? = null
        val syncApi = object : QrSyncApi {
            override suspend fun syncQrHandshake(
                scannerNxId: String,
                scannedNxId: String,
                scannedSignature: String,
                authToken: String?
            ): Boolean {
                capturedAuthToken = authToken
                backend.recordQrConnection(scannerNxId, scannedNxId)
                return true
            }
        }
        assertTrue(syncApi.syncQrHandshake(aliceNxId, qrPayload.nxId, qrPayload.signatureHex.orEmpty(), "tok_alice"))
        assertEquals("tok_alice", capturedAuthToken)

        // Bob receives Go CONNECTION_ESTABLISHED payload (user_a_nx_id / user_b_nx_id) -> immediate mutual E2EE
        val bobEvents = backend.drainEvents(bobNxId)
        assertTrue(bobEvents.any { it.first == "CONNECTION_ESTABLISHED" })
        val establishedEvt = bobEvents.first { it.first == "CONNECTION_ESTABLISHED" }
        assertTrue(bobRepo.handleRealtimeConnectionEvent(establishedEvt.first, establishedEvt.second))
        assertEquals(ContactStatus.MUTUAL_FRIEND, bobContactDao.getContact(aliceNxId)?.status)

        val cipherAtoB = aliceRatchet.ratchetEncrypt(bobNxId, "Scanned QR -> instant E2EE!".toByteArray(), bobDhPub)
        assertEquals("Scanned QR -> instant E2EE!", bobRatchet.ratchetDecrypt(aliceNxId, cipherAtoB)?.toString(StandardCharsets.UTF_8))
    }

    // =========================================================================
    // 5. ChatViewModel Mesh Auto-Start & Live Group Permission Lock Enforcement
    // =========================================================================

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun chatViewModel_meshModeAutoStartsMesh_andEnforcesLiveAdminOnlySendAndReplyLocks() = runBlocking {
        val mainDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        try {
            val bobNxId = "NX-BOB-VM"
            val groupId = "GRP-LIVE-PERM-1"
            val chatDao = InMemoryChatDao()
            val memberDao = InMemoryChatMemberDao()
            val userDao = InMemoryUserDao(
                UserEntity(bobNxId, "Bob", "+910002", age = null, gender = null, bio = null, publicKeyHex = "", isVerified = true)
            )
            chatDao.upsertChat(
                ChatEntity(
                    conversationId = groupId,
                    participantNxId = groupId,
                    participantName = "Ops Team",
                    title = "Ops Team",
                    chatType = GroupConfig.CHAT_TYPE_GROUP,
                    sendPermission = GroupConfig.PERMISSION_EVERYONE,
                    replyPermission = GroupConfig.PERMISSION_EVERYONE
                )
            )
            memberDao.upsertMember(ChatMemberEntity(chatId = groupId, userNxId = bobNxId, role = GroupConfig.ROLE_MEMBER))

            var meshStartCalls = 0
            val fakeDtn = object : DtnRepository {
                override val meshState: StateFlow<MeshState> = MutableStateFlow(MeshState.Idle)
                override val heldEnvelopeCount: Flow<Int> = flowOf(0)
                override fun startMesh() { meshStartCalls++ }
                override fun stopMesh() {}
                override suspend fun createAndCacheEnvelope(
                    recipientNxId: String,
                    recipientPublicKeyHex: String,
                    plainText: String,
                    packetId: String
                ): Result<DtnEnvelope> = Result.failure(UnsupportedOperationException())
                override suspend fun ingestInboundEnvelope(envelope: DtnEnvelope): Boolean = false
                override suspend fun checkAndConsumeEnvelopesForMe(): List<DtnEnvelope> = emptyList()
                override suspend fun triggerOpportunisticDump(): Result<Int> = Result.success(0)
                override fun whitelistMeshPeer(peerId: String) {}
            }
            val dispatchedTexts = mutableListOf<String>()
            val fakeChatRepo = object : ChatRepository {
                private val conn = MutableStateFlow<com.nexa.app.core.network.ConnectionState>(
                    com.nexa.app.core.network.ConnectionState.Connected
                )
                override fun getConnectionState(): StateFlow<com.nexa.app.core.network.ConnectionState> = conn
                override fun getMessages(conversationId: String): Flow<List<Message>> = flowOf(emptyList())
                override fun getConversations(): Flow<List<ChatConversation>> = flowOf(emptyList())
                override suspend fun sendMessage(
                    recipientNxId: String,
                    text: String,
                    transport: TransportType,
                    destinationPhone: String?
                ): Result<Message> {
                    dispatchedTexts.add(text)
                    return Result.success(
                        Message(UUID.randomUUID().toString(), groupId, bobNxId, recipientNxId, text, MessageStatus.SENT, System.currentTimeMillis(), true, transport)
                    )
                }
                override suspend fun sendMessageWithQuote(
                    recipientNxId: String,
                    text: String,
                    transport: TransportType,
                    destinationPhone: String?,
                    replyToMessageId: String?,
                    replyQuoteSender: String?,
                    replyQuoteSnippet: String?,
                    isScheduledDispatch: Boolean,
                    isForwarded: Boolean
                ): Result<Message> {
                    dispatchedTexts.add(text)
                    return Result.success(
                        Message(UUID.randomUUID().toString(), groupId, bobNxId, recipientNxId, text, MessageStatus.SENT, System.currentTimeMillis(), true, transport)
                    )
                }
                override suspend fun markConversationRead(conversationId: String) {}
                override suspend fun createOrGetConversation(participantNxId: String, participantName: String?) =
                    ChatConversation(groupId, participantNxId, participantName ?: groupId, "", 0L, 0)
                override fun startConnection() {}
                override fun stopConnection() {}
                override suspend fun handleIncomingDataSmsPacket(packet: NexaWirePacket) {}
                override fun sendTypingIndicator(recipientNxId: String, conversationId: String, isTyping: Boolean) {}
                override fun getTypingEvents(): Flow<Pair<String, Boolean>> = flowOf()
            }

            val vm = ChatViewModel(
                chatRepository = fakeChatRepo,
                chatDao = chatDao,
                chatMemberDao = memberDao,
                userDao = userDao,
                dtnRepository = fakeDtn,
                ioDispatcher = mainDispatcher
            )
            val vmStore = androidx.lifecycle.ViewModelStore().also { it.put("chatVm", vm) }
            try {
            vm.onEvent(ChatUiEvent.Init(groupId, groupId, "Ops Team"))
            assertFalse(vm.uiState.value.isSendLockedForNonAdmin)

            // Switching to Mesh auto-starts Nearby Mesh engine immediately
            vm.onEvent(ChatUiEvent.SetRouteMode(TransportRouteMode.MESH))
            assertEquals(TransportType.DTN_MESH, vm.uiState.value.selectedTransport)
            assertEquals(1, meshStartCalls)

            // Scenario A: Member starts replying while EVERYONE is allowed, then Admin switches reply_permission -> ADMINS_ONLY live
            val targetMsg = Message("p1", groupId, "NX-ALICE-VM", bobNxId, "Hi", MessageStatus.DELIVERED, 100L, false, TransportType.INTERNET)
            vm.onEvent(ChatUiEvent.SetReplyingMessage(targetMsg))
            assertNotNull(vm.uiState.value.replyingToMessage)

            chatDao.upsertChat(
                chatDao.getChatById(groupId)!!.copy(
                    sendPermission = GroupConfig.PERMISSION_EVERYONE,
                    replyPermission = GroupConfig.PERMISSION_ADMINS_ONLY
                )
            )
            assertTrue(vm.uiState.value.isReplyLockedForNonAdmin)
            vm.onEvent(ChatUiEvent.OnInputTextChanged("Blocked live reply"))
            vm.onEvent(ChatUiEvent.SendMessage)
            assertEquals(0, dispatchedTexts.size)
            assertEquals("Only group admins can reply in this group.", vm.uiState.value.errorMessage)

            // Scenario B: Trying to start a new reply while locked is also rejected immediately
            vm.onEvent(ChatUiEvent.SetReplyingMessage(null))
            vm.onEvent(ChatUiEvent.SetReplyingMessage(targetMsg))
            assertEquals("Only group admins can reply to messages in this group.", vm.uiState.value.errorMessage)

            // Live send_permission -> ADMINS_ONLY locks non-admin send in open ChatViewModel
            vm.onEvent(ChatUiEvent.SetReplyingMessage(null))
            chatDao.upsertChat(
                chatDao.getChatById(groupId)!!.copy(
                    sendPermission = GroupConfig.PERMISSION_ADMINS_ONLY,
                    replyPermission = GroupConfig.PERMISSION_ADMINS_ONLY
                )
            )
            assertTrue(vm.uiState.value.isSendLockedForNonAdmin)
            vm.onEvent(ChatUiEvent.OnInputTextChanged("Blocked send"))
            vm.onEvent(ChatUiEvent.SendMessage)
            assertEquals(0, dispatchedTexts.size)
            } finally {
                vmStore.clear()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    // =========================================================================
    // Fakes & Test Helpers
    // =========================================================================

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun createTestContext(filesDir: File, cacheDir: File): Context =
        object : ContextWrapper(null) {
            override fun getFilesDir(): File = filesDir
            override fun getCacheDir(): File = cacheDir
            override fun getApplicationContext(): Context = this
        }

    private class FakeConnectionBackend : ConnectionApiService, HandshakeApi {
        private data class UserRec(val nxId: String, val name: String, val dhPubHex: String, val signPubHex: String, val token: String)
        private val usersByNx = mutableMapOf<String, UserRec>()
        private val tokenToNx = mutableMapOf<String, String>()
        private val requests = mutableMapOf<String, ConnectionRequestItemDto>()
        private val connections = mutableSetOf<Pair<String, String>>()
        private val events = mutableMapOf<String, MutableList<Pair<String, String>>>()

        fun registerUser(nxId: String, name: String, dhPubHex: String, signPubHex: String, token: String) {
            usersByNx[nxId] = UserRec(nxId, name, dhPubHex, signPubHex, token)
            tokenToNx[token] = nxId
        }

        fun drainEvents(nxId: String): List<Pair<String, String>> =
            (events.remove(nxId) ?: emptyList())

        private fun emitEvent(targetNxId: String, type: String, json: JSONObject) {
            events.getOrPut(targetNxId) { mutableListOf() }.add(type to json.toString())
        }

        override suspend fun getUserPrekey(nxId: String): PrekeyBundle {
            val u = usersByNx[nxId] ?: error("Unknown peer $nxId")
            return PrekeyBundle(
                nxId = u.nxId,
                deviceId = "dev_$nxId",
                identityKeyHex = u.dhPubHex,
                signingKeyHex = u.signPubHex,
                signedPrekeyHex = u.dhPubHex,
                signedPrekeySignatureHex = "00"
            )
        }
        override suspend fun claimPrekey(targetNxId: String, targetDeviceId: String?, claimId: String) = getUserPrekey(targetNxId)
        override suspend fun dispatchHandshake(request: DispatchRequestDto): Boolean = true
        override suspend fun getPendingRequests(nxId: String): List<HandshakeEnvelope> = emptyList()
        override suspend fun registerPrekeyBundle(bundle: PrekeyBundle): Boolean = true

        override suspend fun discoverUser(sessionToken: String, nxId: String): Result<DiscoveredUserDto> {
            val u = usersByNx[nxId] ?: return Result.failure(IllegalArgumentException("Not found"))
            return Result.success(DiscoveredUserDto(nxId = u.nxId, displayName = u.name, publicKeyHex = u.dhPubHex))
        }

        override suspend fun sendRequest(sessionToken: String, recipientNxId: String, introMessage: String?): Result<ConnectionRequestItemDto> {
            val senderNx = tokenToNx[sessionToken] ?: return Result.failure(IllegalStateException("Unauthorized"))
            val id = "req_${UUID.randomUUID().toString().take(8)}"
            val senderProf = usersByNx[senderNx]!!
            val item = ConnectionRequestItemDto(
                id = id, senderNxId = senderNx, recipientNxId = recipientNxId,
                introMessage = introMessage, status = "PENDING",
                createdAt = System.currentTimeMillis(), expiresAt = System.currentTimeMillis() + 86_400_000L,
                profile = DiscoveredUserDto(senderProf.nxId, senderProf.name, publicKeyHex = senderProf.dhPubHex)
            )
            requests[id] = item
            emitEvent(
                recipientNxId,
                "CONNECTION_REQUEST_RECEIVED",
                JSONObject().put("id", id).put("sender_nx_id", senderNx).put("recipient_nx_id", recipientNxId)
            )
            return Result.success(item)
        }

        override suspend fun getIncomingRequests(sessionToken: String, limit: Int, offset: Int): Result<List<ConnectionRequestItemDto>> {
            val me = tokenToNx[sessionToken] ?: return Result.success(emptyList())
            return Result.success(requests.values.filter { it.recipientNxId == me && it.status == "PENDING" })
        }

        override suspend fun getOutgoingRequests(sessionToken: String, limit: Int, offset: Int): Result<List<ConnectionRequestItemDto>> {
            val me = tokenToNx[sessionToken] ?: return Result.success(emptyList())
            return Result.success(requests.values.filter { it.senderNxId == me && it.status == "PENDING" })
        }

        override suspend fun acceptRequest(sessionToken: String, requestId: String): Result<Boolean> {
            val me = tokenToNx[sessionToken] ?: return Result.failure(IllegalStateException("Unauthorized"))
            val req = requests[requestId] ?: return Result.failure(IllegalArgumentException("Missing request"))
            requests[requestId] = req.copy(status = "ACCEPTED")
            connections.add(req.senderNxId to me)
            connections.add(me to req.senderNxId)
            emitEvent(
                req.senderNxId,
                "CONNECTION_REQUEST_ACCEPTED",
                JSONObject().put("id", requestId).put("user_a_nx_id", req.senderNxId).put("user_b_nx_id", me)
            )
            return Result.success(true)
        }

        fun recordQrConnection(scannerNxId: String, scannedNxId: String) {
            connections.add(scannerNxId to scannedNxId)
            connections.add(scannedNxId to scannerNxId)
            val payload = JSONObject()
                .put("id", "qr_${UUID.randomUUID().toString().take(8)}")
                .put("user_a_nx_id", scannerNxId)
                .put("user_b_nx_id", scannedNxId)
                .put("source", "QR_SCAN")
                .put("status", "ACTIVE")
            emitEvent(scannerNxId, "CONNECTION_ESTABLISHED", payload)
            emitEvent(scannedNxId, "CONNECTION_ESTABLISHED", payload)
        }

        override suspend fun rejectRequest(sessionToken: String, requestId: String) = Result.success(true)
        override suspend fun cancelRequest(sessionToken: String, requestId: String) = Result.success(true)
        override suspend fun getConnections(sessionToken: String, limit: Int, offset: Int): Result<List<ConnectionItemDto>> {
            val me = tokenToNx[sessionToken] ?: return Result.success(emptyList())
            val list = connections.filter { it.first == me }.mapNotNull { (_, peer) ->
                usersByNx[peer]?.let { ConnectionItemDto(it.nxId, it.name, publicKeyHex = it.dhPubHex) }
            }
            return Result.success(list)
        }
        override suspend fun removeConnection(sessionToken: String, targetNxId: String) = Result.success(true)
        override suspend fun blockUser(sessionToken: String, targetNxId: String) = Result.success(true)
        override suspend fun unblockUser(sessionToken: String, targetNxId: String) = Result.success(true)
        override suspend fun getBlockedUsers(sessionToken: String) = Result.success(emptyList<BlockedUserItemDto>())
    }

    private class FakeGroupBackend(
        private val profiles: Map<String, Pair<String, String>>
    ) : GroupApiService {
        private val groups = linkedMapOf<String, RemoteGroupDto>()
        private val events = mutableMapOf<String, MutableList<Pair<String, String>>>()

        fun drainEvents(nxId: String): List<Pair<String, String>> = events.remove(nxId) ?: emptyList()

        private fun nxForToken(token: String): String = when (token) {
            "tok_alice" -> "NX-ALICE-01"
            "tok_bob" -> "NX-BOB-02"
            else -> "NX-UNKNOWN"
        }

        private fun RemoteGroupDto.toJsonForViewer(viewerNxId: String): JSONObject = JSONObject().apply {
            put("group_id", groupId)
            put("title", title)
            put("description", description)
            put("invite_token", inviteToken)
            put("creator_nx_id", creatorNxId)
            put("creator_name", creatorName)
            put("added_by_nx_id", addedByNxId ?: creatorNxId)
            put("added_by_name", addedByName ?: creatorName)
            put("send_permission", sendPermission)
            put("reply_permission", replyPermission)
            put("created_at", createdAt)
            put("updated_at", updatedAt)
            put("members", JSONArray().apply {
                for (m in members) {
                    put(JSONObject().apply {
                        put("user_nx_id", m.userNxId)
                        put("display_name", m.displayName)
                        put("public_key_hex", m.publicKeyHex)
                        put("dh_key_hex", m.dhKeyHex)
                        put("role", m.role)
                        put("added_by_nx_id", m.addedByNxId ?: creatorNxId)
                        put("added_by_name", m.addedByName ?: creatorName)
                        put("joined_at", m.joinedAt)
                        put("membership_state", m.membershipState)
                    })
                }
            })
        }

        override suspend fun createGroup(
            sessionToken: String, groupId: String?, title: String, description: String, memberNxIds: List<String>, avatarUrl: String?
        ): Result<RemoteGroupDto> {
            val creator = nxForToken(sessionToken)
            val (creatorName, creatorKey) = profiles[creator] ?: (creator to "")
            val id = groupId ?: "GRP-${UUID.randomUUID().toString().take(8)}"
            val now = System.currentTimeMillis()
            val members = mutableListOf(
                RemoteGroupMemberDto(creator, creatorName, publicKeyHex = creatorKey, dhKeyHex = creatorKey, role = "ADMIN", addedByNxId = creator, addedByName = creatorName, joinedAt = now)
            )
            for (m in memberNxIds) {
                if (m != creator) {
                    val (mName, mKey) = profiles[m] ?: (m to "")
                    members.add(RemoteGroupMemberDto(m, mName, publicKeyHex = mKey, dhKeyHex = mKey, role = "MEMBER", addedByNxId = creator, addedByName = creatorName, joinedAt = now))
                }
            }
            val dto = RemoteGroupDto(id, title, description, avatarUrl, "nexa.me/join/$id", creator, creatorName, creator, creatorName, "EVERYONE", "EVERYONE", "HIDDEN", now, now, members)
            groups[id] = dto
            for (m in members) {
                if (m.userNxId != creator) {
                    events.getOrPut(m.userNxId) { mutableListOf() }.add("GROUP_CREATED" to dto.toJsonForViewer(m.userNxId).toString())
                }
            }
            return Result.success(dto)
        }

        override suspend fun getMyGroups(sessionToken: String): Result<List<RemoteGroupDto>> {
            val me = nxForToken(sessionToken)
            return Result.success(groups.values.filter { g -> g.members.any { it.userNxId == me } })
        }

        override suspend fun addMembers(sessionToken: String, groupId: String, memberNxIds: List<String>): Result<RemoteGroupDto> =
            Result.success(groups[groupId]!!)

        override suspend fun updatePermissions(
            sessionToken: String,
            groupId: String,
            sendPermission: String,
            replyPermission: String,
            newMemberHistoryMode: String?
        ): Result<RemoteGroupDto> {
            val me = nxForToken(sessionToken)
            val prev = groups[groupId]!!
            val updated = prev.copy(
                sendPermission = sendPermission,
                replyPermission = replyPermission,
                newMemberHistoryMode = newMemberHistoryMode ?: prev.newMemberHistoryMode,
                updatedAt = System.currentTimeMillis()
            )
            groups[groupId] = updated
            for (m in updated.members) {
                if (m.userNxId != me) {
                    events.getOrPut(m.userNxId) { mutableListOf() }.add("GROUP_UPDATED" to updated.toJsonForViewer(m.userNxId).toString())
                }
            }
            return Result.success(updated)
        }

        override suspend fun updateInfo(sessionToken: String, groupId: String, title: String, description: String, avatarUrl: String?) =
            Result.success(groups[groupId]!!)
    }

    private class InMemorySharedPrefs(nxId: String, token: String) : SharedPreferences {
        private val map = mutableMapOf<String, Any?>("active_nx_id" to nxId, "auth_token" to token)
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

    private class InMemoryContactDao : ContactDao {
        private val map = linkedMapOf<String, ContactEntity>()
        override suspend fun upsertContact(contact: ContactEntity): Long { map[contact.nxId] = contact; return 1L }
        override fun getContactsByStatus(status: ContactStatus): Flow<List<ContactEntity>> = flowOf(map.values.filter { it.status == status })
        override suspend fun getContact(nxId: String): ContactEntity? = map[nxId]
        override suspend fun updateStatus(nxId: String, newStatus: ContactStatus): Int {
            val cur = map[nxId] ?: return 0; map[nxId] = cur.copy(status = newStatus); return 1
        }
        override suspend fun updateStatusMuted(nxId: String, isMuted: Boolean): Int = 1
        override suspend fun deleteContact(nxId: String): Int { map.remove(nxId); return 1 }
        override fun getPendingReceivedCount(): Flow<Int> = flowOf(map.values.count { it.status == ContactStatus.REQUEST_RECEIVED })
        override fun getAllContacts(): Flow<List<ContactEntity>> = flowOf(map.values.toList())
        override suspend fun updateNickname(nxId: String, nickname: String?): Int = 1
        override suspend fun updateDeviceContactName(nxId: String, deviceContactName: String?): Int = 1
        override fun searchContacts(query: String): Flow<List<ContactEntity>> = flowOf(map.values.toList())
        override suspend fun updatePeerPhoneSharing(nxId: String, isShared: Boolean, phone: String?): Int = 1
        override suspend fun updateAvatarUrl(nxId: String, avatarUrl: String?): Int = 1
        override suspend fun updateDeviceContactPhotoUri(nxId: String, photoUri: String?): Int = 1
        override suspend fun isUserBlocked(nxId: String): Boolean = false
        override fun isUserBlockedSync(nxId: String): Boolean = false
        override suspend fun getBlockedContactsList(): List<ContactEntity> = emptyList()
    }

    private class InMemoryChatMemberDao : ChatMemberDao {
        private val state = MutableStateFlow<List<ChatMemberEntity>>(emptyList())
        override fun getActiveMembersFlow(chatId: String): Flow<List<ChatMemberEntity>> =
            state.map { list -> list.filter { it.chatId == chatId && it.membershipState == GroupConfig.STATE_ACTIVE } }
        override suspend fun getActiveMembers(chatId: String): List<ChatMemberEntity> =
            state.value.filter { it.chatId == chatId && it.membershipState == GroupConfig.STATE_ACTIVE }
        override suspend fun getMember(chatId: String, userNxId: String): ChatMemberEntity? =
            state.value.find { it.chatId == chatId && it.userNxId == userNxId }
        override suspend fun upsertMember(member: ChatMemberEntity): Long {
            val filtered = state.value.filterNot { it.chatId == member.chatId && it.userNxId == member.userNxId }
            state.value = filtered + member
            return 1L
        }
        override suspend fun updateMembershipState(chatId: String, userNxId: String, state: String, leftAt: Long?): Int = 1
        override suspend fun updateMemberRole(chatId: String, userNxId: String, role: String): Int = 1
        override suspend fun removeMember(chatId: String, userNxId: String): Int = 1
        override suspend fun countActiveMembers(chatId: String): Int = getActiveMembers(chatId).size
        override fun getPastMembersFlow(chatId: String): Flow<List<ChatMemberEntity>> =
            state.map { list ->
                list.filter { it.chatId == chatId && it.membershipState != GroupConfig.STATE_ACTIVE }
            }
    }

    private class InMemoryActivityNotificationDao : ActivityNotificationDao {
        private val items = MutableStateFlow<List<ActivityNotificationEntity>>(emptyList())
        override suspend fun insertNotification(notification: ActivityNotificationEntity): Long {
            items.value = listOf(notification) + items.value.filterNot { it.id == notification.id }
            return 1L
        }
        override suspend fun insertNotifications(notifications: List<ActivityNotificationEntity>): List<Long> = emptyList()
        override fun getAllNotifications(): Flow<List<ActivityNotificationEntity>> = items
        override suspend fun getById(id: String): ActivityNotificationEntity? = items.value.firstOrNull { it.id == id }
        override fun getNotificationsByCategory(category: ActivityCategory): Flow<List<ActivityNotificationEntity>> =
            items.map { it.filter { n -> n.category == category } }
        override fun getUnreadCount(): Flow<Int> = items.map { it.count { n -> !n.isRead } }
        override fun getUnreadCountByCategory(category: ActivityCategory): Flow<Int> = flowOf(0)
        override suspend fun markAsRead(id: String): Int = 1
        override suspend fun markAllAsRead(): Int = 1
        override suspend fun updateActionState(id: String, state: ActivityActionState): Int = 1
        override suspend fun deleteNotification(id: String): Int = 1
        override suspend fun getNotificationsForGroup(groupId: String): List<ActivityNotificationEntity> =
            items.value.filter { it.groupId == groupId }
        override suspend fun clearReadHistory(): Int = 0
        override suspend fun clearAll(): Int = 0
    }

    private class InMemoryMessageDao : MessageDao {
        override suspend fun deleteMessagesOlderThan(conversationId: String, cutoff: Long): Int = 0
        override suspend fun countLinkMessages(conversationId: String): Int = 0
        private val map = linkedMapOf<String, MessageEntity>()
        override fun getMessagesFlow(conversationId: String): Flow<List<MessageEntity>> =
            flowOf(map.values.filter { it.conversationId == conversationId && !it.isDeleted })
        override suspend fun getMessagesPaged(conversationId: String, limit: Int, offset: Int): List<MessageEntity> =
            map.values.filter { it.conversationId == conversationId && !it.isDeleted }.drop(offset).take(limit)
        override suspend fun getNextLocalSequence(conversationId: String): Long =
            (map.values.filter { it.conversationId == conversationId }.maxOfOrNull { it.localSequence } ?: 0L) + 1L
        override suspend fun insertMessage(message: MessageEntity): Long { map[message.packetId] = message; return 1L }
        override suspend fun insertMessageIfNotExists(message: MessageEntity): Long {
            if (map.containsKey(message.packetId)) return -1L; map[message.packetId] = message; return 1L
        }
        override suspend fun updateMessageStatus(packetId: String, status: String): Int {
            val cur = map[packetId] ?: return 0; map[packetId] = cur.copy(status = status); return 1
        }
        override suspend fun updateMessageStatusMonotonic(packetId: String, targetStatus: String, targetRank: Int): Int {
            val cur = map[packetId] ?: return 0
            return if (MessageStatus.monotonicRank(cur.status) < targetRank) { map[packetId] = cur.copy(status = targetStatus); 1 } else 0
        }
        override suspend fun updateMessageContent(packetId: String, newContent: String, editedAt: Long): Int = 0
        override suspend fun tombstoneMessage(packetId: String, tombstoneText: String): Int = 0
        override suspend fun getUnreadIncomingPacketIds(conversationId: String): List<String> = emptyList()
        override suspend fun getUnreadIncomingMessages(conversationId: String): List<MessageEntity> = emptyList()
        override suspend fun softDeleteMessage(packetId: String): Int = 0
        override suspend fun updateStarredStatus(packetId: String, isStarred: Boolean): Int = 0
        override suspend fun getPendingOutgoingMessages(): List<MessageEntity> =
            map.values.filter { it.isOutgoing && it.status == MessageStatus.PENDING.name }.sortedBy { it.clientSeq }
        override suspend fun markMessagesAsRead(conversationId: String): Int = 0
        override suspend fun getMessageByPacketId(packetId: String): MessageEntity? = map[packetId]
        override suspend fun getLatestMessage(conversationId: String): MessageEntity? =
            map.values.filter { it.conversationId == conversationId }.maxByOrNull { it.clientSeq }
        override fun getPinnedMessagesFlow(conversationId: String, currentTimeMillis: Long): Flow<List<MessageEntity>> = flowOf(emptyList())
        override suspend fun getPinnedMessages(conversationId: String, currentTimeMillis: Long): List<MessageEntity> = emptyList()
        override suspend fun getPinnedMessagesCount(conversationId: String, currentTimeMillis: Long): Int = 0
        override suspend fun updatePinStatus(packetId: String, isPinned: Boolean, pinnedExpiresAt: Long?, pinnedAt: Long?): Int = 0
        override suspend fun unpinMessage(packetId: String): Int = 0
        override suspend fun clearExpiredPins(conversationId: String, currentTimeMillis: Long): Int = 0
        override suspend fun deleteMessagesForConversation(conversationId: String): Int = 0
        override suspend fun getMessageIdsAfterTimestamp(conversationId: String, afterTimestamp: Long, limit: Int): List<String> = emptyList()
        override suspend fun getMessagesAfterTimestamp(conversationId: String, afterTimestamp: Long, limit: Int): List<MessageEntity> = emptyList()
        override suspend fun searchMessagesInConversation(conversationId: String, query: String): List<MessageEntity> = emptyList()
        override suspend fun getFirstMessageOnDate(conversationId: String, startOfDay: Long, endOfDay: Long): MessageEntity? = null
        override suspend fun getMessagesOnDate(conversationId: String, startOfDay: Long, endOfDay: Long): List<MessageEntity> = emptyList()
        override suspend fun countMessagesOnDate(conversationId: String, startOfDay: Long, endOfDay: Long): Int = 0
        override suspend fun countMessagesBeforeTimestamp(conversationId: String, timestamp: Long): Int = 0
    }

    private class InMemoryChatDao : ChatDao {
        override suspend fun setDisappearingSeconds(conversationId: String, seconds: Long): Int = 0
        override suspend fun getDisappearingSeconds(conversationId: String): Long? = null
        override suspend fun getDisappearingConversationIds(): List<String> = emptyList()
        private val chats = linkedMapOf<String, ChatEntity>()
        private val chatsFlow = MutableStateFlow<List<ChatEntity>>(emptyList())
        override fun getChatsFlow(): Flow<List<ChatEntity>> = chatsFlow
        override fun getArchivedChatsFlow(): Flow<List<ChatEntity>> = flowOf(emptyList())
        override fun getChatsByTypeFlow(chatType: String): Flow<List<ChatEntity>> =
            chatsFlow.map { list -> list.filter { it.chatType == chatType } }
        override suspend fun upsertChat(chat: ChatEntity): Long {
            chats[chat.conversationId] = chat
            chatsFlow.value = chats.values.toList()
            return 1L
        }
        override suspend fun getChatByParticipant(nxId: String): ChatEntity? = chats.values.find { it.participantNxId == nxId }
        override suspend fun getChatById(conversationId: String): ChatEntity? = chats[conversationId]
        override suspend fun resetUnreadCount(conversationId: String): Int = 1
        override suspend fun markConversationUnread(conversationId: String, updatedAt: Long): Int = 1
        override suspend fun deleteChat(conversationId: String): Int = 0
        override suspend fun updateParticipantName(nxId: String, newName: String): Int = 0
        override suspend fun clearLastMessageText(conversationId: String): Int = 0
        override suspend fun updatePinStatus(conversationId: String, isPinned: Boolean, pinPosition: Int, pinnedAt: Long?, updatedAt: Long): Int = 0
        override suspend fun updateArchiveStatus(conversationId: String, isArchived: Boolean, archivedAt: Long?, updatedAt: Long): Int = 0
        override suspend fun updateMuteStatus(conversationId: String, isMuted: Boolean, mutedUntil: Long, updatedAt: Long): Int = 0
        override suspend fun updateLastMessage(conversationId: String, text: String, timestamp: Long, lastMessageId: String?, lastSenderNxId: String?): Int = 1
        override suspend fun incrementUnread(conversationId: String): Int = 1
        override suspend fun countActiveChats(): Int = chats.size
        override suspend fun setPriorityBackup(conversationId: String, isPriority: Boolean, updatedAt: Long): Int = 0
        override fun getPriorityChatsFlow(): Flow<List<ChatEntity>> = flowOf(emptyList())
        override fun getPriorityPersonalChatsFlow(): Flow<List<ChatEntity>> = flowOf(emptyList())
        override fun getPriorityGroupChatsFlow(): Flow<List<ChatEntity>> = flowOf(emptyList())
        override suspend fun getPriorityChatIds(): List<String> = emptyList()
        override fun getPriorityChatCountFlow(): Flow<Int> = flowOf(0)
        override fun getPriorityPersonalChatCountFlow(): Flow<Int> = flowOf(0)
        override fun getPriorityGroupChatCountFlow(): Flow<Int> = flowOf(0)
        override suspend fun clearAllPriorityBackups(updatedAt: Long): Int = 0
        override suspend fun setConversationBackupPolicy(conversationId: String, policy: String, customCategoriesJson: String?, isPriority: Boolean, updatedAt: Long): Int = 0
        override fun getAllPersonalChatsFlow(): Flow<List<ChatEntity>> = flowOf(emptyList())
        override fun getAllGroupChatsFlow(): Flow<List<ChatEntity>> = flowOf(emptyList())
        override suspend fun getAllChatsForBackup(): List<ChatEntity> = emptyList()
        override fun getExcludedChatCountFlow(): Flow<Int> = flowOf(0)
        override fun getCustomPolicyChatCountFlow(): Flow<Int> = flowOf(0)
    }

    private class InMemoryUserDao(private val user: UserEntity) : UserDao {
        override suspend fun saveUserProfile(user: UserEntity): Long = 1L
        override fun getProfileByNxIdFlow(nxId: String): Flow<UserEntity?> = flowOf(user)
        override suspend fun getProfileByNxId(nxId: String): UserEntity? = user
        override suspend fun getLocalProfile(): UserEntity? = user
        override fun getActiveUserFlow(): Flow<UserEntity?> = flowOf(user)
        override suspend fun getActiveNxId(): String = user.nxId
        override suspend fun countVerifiedUsers(): Int = 1
        override suspend fun updateFullName(nxId: String, fullName: String): Int = 1
        override suspend fun updatePhoneNumber(nxId: String, phoneNumber: String): Int = 1
        override suspend fun deleteDemoProfile(): Int = 0
        override suspend fun deleteProfileByNxId(nxId: String): Int = 0
        override suspend fun clearProfile(): Int = 1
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
}
