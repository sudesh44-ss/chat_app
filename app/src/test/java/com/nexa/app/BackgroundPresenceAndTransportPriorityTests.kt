package com.nexa.app

import android.content.ContextWrapper
import android.content.SharedPreferences
import com.google.crypto.tink.subtle.X25519
import com.nexa.app.core.crypto.DoubleRatchetEngine
import com.nexa.app.core.dtn.DtnEnvelope
import com.nexa.app.core.network.ConnectionState
import com.nexa.app.core.network.NetworkMonitor
import com.nexa.app.core.network.WebSocketManager
import com.nexa.app.core.ordering.ChatOutboxQueueManager
import com.nexa.app.core.presence.DefaultPresenceRepository
import com.nexa.app.core.presence.OfflineStatusMode
import com.nexa.app.core.proto.NexaWirePacket
import com.nexa.app.core.proto.PacketType
import com.nexa.app.core.proto.PresencePayload
import com.nexa.app.core.proto.PresenceStatus
import com.nexa.app.core.security.CryptoKeystoreManager
import com.nexa.app.core.security.SecureStorage
import com.nexa.app.core.sync.ClaimedMailboxPacket
import com.nexa.app.core.sync.NexaBackgroundSyncManager
import com.nexa.app.core.sync.PeerPresenceSnapshot
import com.nexa.app.core.sync.PendingMailboxClient
import com.nexa.app.core.transport.NexaUniversalTransportIngest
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
import com.nexa.app.data.local.preferences.ChatPrivacyPrefs
import com.nexa.app.data.local.preferences.TransportRouteMode
import com.nexa.app.data.remote.dtn.MeshState
import com.nexa.app.data.remote.sms.NexaDataSmsSender
import com.nexa.app.data.repository.ChatRepositoryImpl
import com.nexa.app.data.transport.MediaAttachmentKind
import com.nexa.app.data.transport.OutboundRoute
import com.nexa.app.data.transport.SmsCapabilityState
import com.nexa.app.data.transport.TextTransportEnvironment
import com.nexa.app.data.transport.TransportRouter
import com.nexa.app.domain.model.ChatConversation
import com.nexa.app.domain.model.Message
import com.nexa.app.domain.model.MessageStatus
import com.nexa.app.domain.model.TransportType
import com.nexa.app.domain.repository.ChatRepository
import com.nexa.app.domain.repository.DtnRepository
import com.nexa.app.presentation.chat.ChatUiEvent
import com.nexa.app.presentation.chat.ChatViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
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
import java.nio.charset.StandardCharsets
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class BackgroundPresenceAndTransportPriorityTests {

    private val mainDispatcher = kotlinx.coroutines.test.StandardTestDispatcher()
    private val vmStore = androidx.lifecycle.ViewModelStore()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        DefaultPresenceRepository.getInstance().clear()
    }

    @After
    fun tearDown() {
        vmStore.clear()
        mainDispatcher.scheduler.advanceUntilIdle()
        Dispatchers.resetMain()
        DefaultPresenceRepository.getInstance().clear()
    }

    @Test
    fun defaultRouteMode_isAutoEverywhereOnFreshInstall() = runTest(mainDispatcher) {
        val prefs = ChatPrivacyPrefs(InMemorySharedPreferences())
        assertEquals(TransportRouteMode.AUTO, prefs.preferredTransportRoute)

        val vm = ChatViewModel(
            chatRepository = stubChatRepo(),
            chatPrivacyPrefs = prefs,
            ioDispatcher = mainDispatcher
        ).also { vmStore.put("defaultVm", it) }
        advanceUntilIdle()

        assertEquals(TransportRouteMode.AUTO, vm.uiState.value.selectedRouteMode)
        assertEquals(TransportType.INTERNET, vm.uiState.value.selectedTransport)
    }

    @Test
    fun autoModeTextWaterfall_internetThenSmsWhenSimActiveThenMesh_andFilesRemainInternetOnly() {
        val activeSms = SmsCapabilityState(hasSendPermission = true, isSimReady = true, hasCellularService = true)
        val noRechargeSms = SmsCapabilityState(hasSendPermission = true, isSimReady = true, hasCellularService = false)

        // Priority 1: Validated internet / relay connected -> INTERNET (even if SMS & Mesh ready)
        val step1 = TransportRouter.resolveTextRoute(
            TransportRouteMode.AUTO,
            TextTransportEnvironment(
                isValidatedInternetAvailable = true,
                isRelayConnected = true,
                smsCapability = activeSms,
                hasDestinationPhone = true
            )
        )
        assertEquals(TransportType.INTERNET, step1.transport)
        assertFalse(step1.isManualLock)

        // Priority 2: Internet offline + active SIM & cellular service + phone -> DATA_SMS
        val step2 = TransportRouter.resolveTextRoute(
            TransportRouteMode.AUTO,
            TextTransportEnvironment(
                isValidatedInternetAvailable = false,
                isRelayConnected = false,
                smsCapability = activeSms,
                hasDestinationPhone = true
            )
        )
        assertEquals(TransportType.DATA_SMS, step2.transport)
        assertTrue(step2.allowCrossTransportFallback)

        // Priority 3: Internet offline + no cellular signal/recharge (or no SIM / recent SMS failure) -> DTN_MESH
        val step3NoService = TransportRouter.resolveTextRoute(
            TransportRouteMode.AUTO,
            TextTransportEnvironment(
                isValidatedInternetAvailable = false,
                isRelayConnected = false,
                smsCapability = noRechargeSms,
                hasDestinationPhone = true
            )
        )
        assertEquals(TransportType.DTN_MESH, step3NoService.transport)

        val step3RecentSmsFail = TransportRouter.resolveTextRoute(
            TransportRouteMode.AUTO,
            TextTransportEnvironment(
                isValidatedInternetAvailable = false,
                isRelayConnected = false,
                smsCapability = activeSms,
                hasDestinationPhone = true,
                smsRecentCarrierFailure = true
            )
        )
        assertEquals(TransportType.DTN_MESH, step3RecentSmsFail.transport)

        // Non-text files/media strictly forced to INTERNET regardless of requested mode
        MediaAttachmentKind.entries.forEach { kind ->
            assertEquals(
                OutboundRoute.INTERNET,
                TransportRouter.enforceFileMediaInternetOnly(OutboundRoute.DATA_SMS, kind).effectiveRoute
            )
            assertEquals(
                OutboundRoute.INTERNET,
                TransportRouter.enforceFileMediaInternetOnly(OutboundRoute.BLE_MESH, kind).effectiveRoute
            )
        }
    }

    @Test
    fun manualTransportLock_strictlyProhibitsCrossTransportFallback() = runTest {
        // Decision engine enforces strict lock & disallows fallback
        val lockedInternet = TransportRouter.resolveTextRoute(
            TransportRouteMode.INTERNET,
            TextTransportEnvironment(
                isValidatedInternetAvailable = false,
                isRelayConnected = false,
                smsCapability = SmsCapabilityState(true, true, true),
                hasDestinationPhone = true
            )
        )
        assertEquals(TransportType.INTERNET, lockedInternet.transport)
        assertTrue(lockedInternet.isManualLock)
        assertFalse(lockedInternet.allowCrossTransportFallback)

        val lockedSms = TransportRouter.resolveTextRoute(
            TransportRouteMode.SMS,
            TextTransportEnvironment(
                isValidatedInternetAvailable = true,
                isRelayConnected = true
            )
        )
        assertEquals(TransportType.DATA_SMS, lockedSms.transport)
        assertTrue(lockedSms.isManualLock)
        assertFalse(lockedSms.allowCrossTransportFallback)

        val lockedMesh = TransportRouter.resolveTextRoute(
            TransportRouteMode.MESH,
            TextTransportEnvironment(
                isValidatedInternetAvailable = true,
                isRelayConnected = true,
                smsCapability = SmsCapabilityState(true, true, true),
                hasDestinationPhone = true
            )
        )
        assertEquals(TransportType.DTN_MESH, lockedMesh.transport)
        assertTrue(lockedMesh.isManualLock)
        assertFalse(lockedMesh.allowCrossTransportFallback)

        // Execution check in ChatRepositoryImpl:
        // 1) Manual INTERNET while offline -> stays PENDING (Clock), NEVER jumps to Mesh
        val h = createTestHarness(connected = false, smsSupported = false)
        val offlineInternetRes = h.chatRepository.sendMessageWithPolicy(
            recipientNxId = "NX-BOB001",
            text = "locked internet msg",
            transport = TransportType.INTERNET,
            destinationPhone = "+919999999999",
            replyToMessageId = null,
            replyQuoteSender = null,
            replyQuoteSnippet = null,
            allowAutoSmsToMeshFallback = false
        )
        assertTrue(offlineInternetRes.isSuccess)
        assertEquals(MessageStatus.PENDING.name, h.messageDao.getMessageByPacketId(offlineInternetRes.getOrThrow().packetId)?.status)
        assertTrue("Manual INTERNET must never spill into DTN Mesh", h.dtn.createdTexts.isEmpty())

        // 2) Manual SMS failure -> marks FAILED, NEVER jumps to DTN Mesh or Internet
        val manualSmsFailRes = h.chatRepository.sendMessageWithPolicy(
            recipientNxId = "NX-BOB001",
            text = "locked sms msg",
            transport = TransportType.DATA_SMS,
            destinationPhone = "+919999999999",
            replyToMessageId = null,
            replyQuoteSender = null,
            replyQuoteSnippet = null,
            allowAutoSmsToMeshFallback = false
        )
        assertTrue(manualSmsFailRes.isFailure)
        assertTrue("Manual SMS failure must never fall back to DTN Mesh", h.dtn.createdTexts.isEmpty())
        assertTrue(h.webSocket.sentPackets.isEmpty())

        // 3) AUTO SMS failure -> immediately falls through to Step 3 DTN_MESH!
        val autoSmsFallthroughRes = h.chatRepository.sendMessageWithPolicy(
            recipientNxId = "NX-BOB001",
            text = "auto sms no recharge",
            transport = TransportType.DATA_SMS,
            destinationPhone = "+919999999999",
            replyToMessageId = null,
            replyQuoteSender = null,
            replyQuoteSnippet = null,
            allowAutoSmsToMeshFallback = true
        )
        assertTrue("Auto mode SMS failure must fall through to Mesh", autoSmsFallthroughRes.isSuccess)
        val autoFallbackMsg = h.messageDao.getMessageByPacketId(autoSmsFallthroughRes.getOrThrow().packetId)
        assertEquals(TransportType.DTN_MESH.name, autoFallbackMsg?.transportType)
        assertEquals(MessageStatus.SENT.name, autoFallbackMsg?.status)
        assertEquals(1, h.dtn.createdTexts.size)
        assertTrue(h.chatRepository.hasRecentAutoSmsFailure())
    }

    @Test
    fun chatViewModel_preservesManualLockWhenOffline_andExecutesAutoWaterfall() = runTest(mainDispatcher) {
        val connFlow = MutableStateFlow<ConnectionState>(ConnectionState.Connected)
        var currentSmsCap = SmsCapabilityState(hasSendPermission = true, isSimReady = true, hasCellularService = true)
        val fakeRepo = object : ChatRepository by stubChatRepo() {
            override fun getConnectionState(): StateFlow<ConnectionState> = connFlow
        }
        val prefs = ChatPrivacyPrefs(InMemorySharedPreferences())
        val vm = ChatViewModel(
            chatRepository = fakeRepo,
            chatPrivacyPrefs = prefs,
            ioDispatcher = mainDispatcher,
            smsCapabilityProvider = { currentSmsCap }
        ).also { vmStore.put("waterfallVm", it) }

        vm.onEvent(ChatUiEvent.Init("NX-ALICE_NX-BOB", "NX-BOB", "Bob"))
        vm.onEvent(ChatUiEvent.SetDestinationPhone("+919876543210"))
        advanceUntilIdle()

        // 1) Manual INTERNET lock stays INTERNET even after prolonged disconnect
        vm.onEvent(ChatUiEvent.SetRouteMode(TransportRouteMode.INTERNET))
        connFlow.value = ConnectionState.Disconnected
        advanceTimeBy(6000)
        advanceUntilIdle()
        assertEquals(TransportRouteMode.INTERNET, vm.uiState.value.selectedRouteMode)
        assertEquals(TransportType.INTERNET, vm.uiState.value.selectedTransport)

        // 2) Switch to AUTO while offline with active SIM + phone -> selects Step 2 DATA_SMS
        vm.onEvent(ChatUiEvent.SetRouteMode(TransportRouteMode.AUTO))
        advanceUntilIdle()
        assertEquals(TransportType.DATA_SMS, vm.uiState.value.selectedTransport)

        // 3) Reconnect -> AUTO jumps back to Priority 1 INTERNET
        connFlow.value = ConnectionState.Connected
        advanceUntilIdle()
        assertEquals(TransportType.INTERNET, vm.uiState.value.selectedTransport)

        // 4) Drop internet AND lose SIM cellular signal -> hysteresis selects Priority 3 DTN_MESH
        currentSmsCap = SmsCapabilityState(hasSendPermission = true, isSimReady = true, hasCellularService = false)
        connFlow.value = ConnectionState.Disconnected
        advanceTimeBy(5500)
        advanceUntilIdle()
        assertEquals(TransportType.DTN_MESH, vm.uiState.value.selectedTransport)
    }

    @Test
    fun backgroundSyncAndPresenceRefresh_pullMissedMailboxAndUpdateOnlineHeader() = runTest(mainDispatcher) {
        val aliceNxId = "NX-ALICE01"
        val bobNxId = "NX-BOB001"
        val bobHarness = createTestHarness(
            myNxId = bobNxId,
            peerNxId = aliceNxId,
            connected = false,
            smsSupported = false
        )

        // Alice encrypts a packet while Bob's app was killed from Recents
        val aliceDhPriv = X25519.generatePrivateKey()
        val aliceDhPub = X25519.publicFromPrivate(aliceDhPriv)
        val bobRatchetDao = bobHarness.ratchetEngine
        val aliceRatchet = DoubleRatchetEngine(LocalRatchetDao()) { aliceDhPriv.copyOf() to aliceDhPub.copyOf() }
        aliceRatchet.initBilateralSession(bobNxId, aliceDhPriv.copyOf(), aliceDhPub.copyOf(), bobHarness.dhPub.copyOf())
        bobRatchetDao.initBilateralSession(aliceNxId, bobHarness.dhPriv.copyOf(), bobHarness.dhPub.copyOf(), aliceDhPub.copyOf())

        val packetId = UUID.randomUUID().toString()
        val wirePayload = com.nexa.app.core.util.SafeMessageParser.formatOutgoingPayload(
            text = "Missed while swiped from recents",
            replyToMessageId = null,
            replyToSenderNxId = null,
            replyToSnippet = null,
            clientSeq = 1L,
            prevMessageId = null,
            isForwarded = false
        )
        val env = aliceRatchet.ratchetEncrypt(bobNxId, wirePayload.toByteArray(StandardCharsets.UTF_8), bobHarness.dhPub.copyOf())
        val wirePacket = NexaWirePacket(
            packetId = packetId,
            type = PacketType.PACKET_MESSAGE,
            senderNxId = aliceNxId,
            recipientNxId = bobNxId,
            timestamp = 5_000L,
            message = env.toProtobufPayload(clientSeq = 1L)
        )

        val mailboxClient = FakeMailboxClient(
            pendingPackets = mutableListOf(
                ClaimedMailboxPacket(id = packetId, payloadBytes = wirePacket.encode(), enqueuedAt = 5_000L)
            ),
            presenceSnapshot = PeerPresenceSnapshot(
                nxId = aliceNxId,
                isOnline = true,
                status = "ONLINE",
                offlineMode = OfflineStatusMode.OFFLINE,
                allowed = true,
                timestamp = 6_000L
            )
        )

        val ingest = NexaUniversalTransportIngest(
            messageDao = bobHarness.messageDao,
            chatDao = bobHarness.chatDao,
            userDao = bobHarness.userDao,
            contactDao = bobHarness.contactDao,
            doubleRatchetEngine = bobHarness.ratchetEngine
        )

        val bgSync = NexaBackgroundSyncManager(
            secureStorage = bobHarness.secureStorage,
            webSocketManager = bobHarness.webSocket,
            chatRepository = bobHarness.chatRepository,
            universalTransportIngest = ingest,
            mailboxClient = mailboxClient,
            ioDispatcher = mainDispatcher
        )

        // Execute background mailbox pull -> decrypts missed message & acks server mailbox
        val report = bgSync.syncNow("workmanager_after_task_removed", forceReconnect = true)
        assertEquals(1, report.pulledCount)
        assertEquals(1, report.ingestedCount)
        assertEquals(listOf(packetId), mailboxClient.ackedIds)
        val savedMsg = bobHarness.messageDao.getMessageByPacketId(packetId)
        assertNotNull(savedMsg)
        assertEquals("Missed while swiped from recents", savedMsg?.plainTextContent)

        // Refresh peer presence -> updates DefaultPresenceRepository so ChatViewModel shows Online (not Offline)
        val vm = ChatViewModel(
            chatRepository = bobHarness.chatRepository,
            chatPrivacyPrefs = ChatPrivacyPrefs(InMemorySharedPreferences()),
            ioDispatcher = mainDispatcher
        ).also { vmStore.put("presenceVm", it) }

        vm.onEvent(ChatUiEvent.Init("${bobNxId}_${aliceNxId}", aliceNxId, "Alice"))
        advanceUntilIdle()
        assertFalse(vm.uiState.value.isPeerOnline)

        val snapshot = bgSync.refreshPeerPresence(aliceNxId)
        assertTrue(snapshot?.isOnline == true)
        advanceTimeBy(6000)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.isPeerOnline)
        assertEquals("Online", vm.uiState.value.peerPresenceUiState.statusText)

        // Opening chat / reconnecting dispatches PACKET_PRESENCE_QUERY
        bobHarness.webSocket.setConnectedForTest(true)
        bobHarness.chatRepository.queryPeerPresence(aliceNxId)
        assertTrue(bobHarness.webSocket.sentPackets.any { it.type == PacketType.PACKET_PRESENCE_QUERY && it.recipientNxId == aliceNxId })
    }

    private fun stubChatRepo(): ChatRepository = object : ChatRepository {
        private val conn = MutableStateFlow<ConnectionState>(ConnectionState.Connected)
        override fun getMessages(conversationId: String): Flow<List<Message>> = flowOf(emptyList())
        override fun getConversations(): Flow<List<ChatConversation>> = flowOf(emptyList())
        override suspend fun sendMessage(recipientNxId: String, text: String, transport: TransportType, destinationPhone: String?) =
            Result.failure<Message>(UnsupportedOperationException())
        override suspend fun markConversationRead(conversationId: String) {}
        override suspend fun createOrGetConversation(participantNxId: String, participantName: String?) =
            ChatConversation("NX-ALICE_$participantNxId", participantNxId, participantName ?: participantNxId, "", 0L, 0)
        override fun startConnection() {}
        override fun stopConnection() {}
        override fun getConnectionState(): StateFlow<ConnectionState> = conn
        override suspend fun handleIncomingDataSmsPacket(packet: NexaWirePacket) {}
        override fun sendTypingIndicator(recipientNxId: String, conversationId: String, isTyping: Boolean) {}
        override fun getTypingEvents(): Flow<Pair<String, Boolean>> = flowOf()
    }

    private data class TestHarness(
        val messageDao: LocalMessageDao,
        val chatDao: LocalChatDao,
        val userDao: LocalUserDao,
        val contactDao: LocalContactDao,
        val secureStorage: SecureStorage,
        val ratchetEngine: DoubleRatchetEngine,
        val webSocket: RecordingWebSocketManager,
        val dtn: RecordingDtnRepository,
        val chatRepository: ChatRepositoryImpl,
        val dhPriv: ByteArray,
        val dhPub: ByteArray
    )

    private suspend fun createTestHarness(
        myNxId: String = "NX-ALICE01",
        peerNxId: String = "NX-BOB001",
        connected: Boolean,
        smsSupported: Boolean
    ): TestHarness {
        val dhPriv = X25519.generatePrivateKey()
        val dhPub = X25519.publicFromPrivate(dhPriv)
        val messageDao = LocalMessageDao()
        val chatDao = LocalChatDao().apply {
            upsertChat(ChatEntity("${myNxId}_${peerNxId}", peerNxId, "Peer"))
        }
        val userDao = LocalUserDao(
            UserEntity(
                nxId = myNxId,
                fullName = "Me",
                phoneNumber = "+910001",
                age = null,
                gender = null,
                bio = null,
                publicKeyHex = dhPub.toHex(),
                isVerified = true
            )
        )
        val contactDao = LocalContactDao(ContactEntity(peerNxId, "Peer", dhPub.toHex(), status = ContactStatus.MUTUAL_FRIEND))
        val secureStorage = SecureStorage(null, InMemorySharedPreferences()).apply {
            saveActiveNxId(myNxId)
            saveAuthToken("tok_$myNxId")
        }
        val outbox = ChatOutboxQueueManager()
        val webSocket = RecordingWebSocketManager(outbox, connected)
        val dtn = RecordingDtnRepository()
        val ratchetEngine = DoubleRatchetEngine(LocalRatchetDao()) { dhPriv.copyOf() to dhPub.copyOf() }
        val smsSender = createSmsSender(supported = smsSupported)

        val chatRepo = ChatRepositoryImpl(
            messageDao = messageDao,
            chatDao = chatDao,
            userDao = userDao,
            secureStorage = secureStorage,
            keystoreManager = allocateDummy(CryptoKeystoreManager::class.java),
            webSocketManager = webSocket,
            dataSmsSender = smsSender,
            networkMonitor = allocateDummy(NetworkMonitor::class.java),
            dtnRepository = dtn,
            doubleRatchetEngine = ratchetEngine,
            contactDao = contactDao,
            outboxQueueManager = outbox
        )
        return TestHarness(
            messageDao, chatDao, userDao, contactDao, secureStorage,
            ratchetEngine, webSocket, dtn, chatRepo, dhPriv, dhPub
        )
    }

    private fun createSmsSender(supported: Boolean): NexaDataSmsSender = NexaDataSmsSender(
        object : ContextWrapper(null) {
            override fun checkPermission(permission: String, pid: Int, uid: Int): Int {
                return if (supported) android.content.pm.PackageManager.PERMISSION_GRANTED
                else android.content.pm.PackageManager.PERMISSION_DENIED
            }
            override fun getPackageName(): String = "com.nexa.app"
        }
    )

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateDummy(clazz: Class<T>): T {
        val unsafeField = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafe = unsafeField.get(null)
        return unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, clazz) as T
    }

    private class RecordingWebSocketManager(
        private val outbox: ChatOutboxQueueManager,
        initiallyConnected: Boolean
    ) : WebSocketManager() {
        val sentPackets = mutableListOf<NexaWirePacket>()
        var connectCalls = 0
        init {
            _connectionState.value = if (initiallyConnected) ConnectionState.Connected else ConnectionState.Disconnected
        }
        override fun connect(nxId: String, deviceId: String?) {
            connectCalls++
        }
        override fun reconnectIfDisconnected(forceIfStale: Boolean) {
            connectCalls++
        }
        fun setConnectedForTest(connected: Boolean) {
            _connectionState.value = if (connected) ConnectionState.Connected else ConnectionState.Disconnected
        }
        override fun sendPacket(packet: NexaWirePacket): Boolean {
            sentPackets.add(packet)
            if (_connectionState.value !is ConnectionState.Connected) return false
            outbox.notifyServerAck(packet.packetId)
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
            return Result.success(DtnEnvelope(ByteArray(16), ByteArray(16), 5, 60L, plainText.toByteArray()))
        }
        override suspend fun ingestInboundEnvelope(envelope: DtnEnvelope): Boolean = false
        override suspend fun checkAndConsumeEnvelopesForMe(): List<DtnEnvelope> = emptyList()
        override suspend fun triggerOpportunisticDump(): Result<Int> = Result.success(0)
        override fun whitelistMeshPeer(peerId: String) {}
    }

    private class FakeMailboxClient(
        private val pendingPackets: MutableList<ClaimedMailboxPacket>,
        private val presenceSnapshot: PeerPresenceSnapshot
    ) : PendingMailboxClient {
        val ackedIds = mutableListOf<String>()
        override suspend fun fetchPendingPackets(sessionToken: String): Result<List<ClaimedMailboxPacket>> =
            Result.success(pendingPackets.toList())
        override suspend fun ackPendingPackets(sessionToken: String, packetIds: List<String>): Result<Int> {
            ackedIds.addAll(packetIds)
            pendingPackets.removeAll { it.id in packetIds }
            return Result.success(packetIds.size)
        }
        override suspend fun fetchPeerPresence(sessionToken: String, peerNxId: String): Result<PeerPresenceSnapshot> =
            Result.success(presenceSnapshot)
    }

    private class LocalMessageDao : MessageDao {
        override suspend fun deleteMessagesOlderThan(conversationId: String, cutoff: Long): Int = 0
        override suspend fun countLinkMessages(conversationId: String): Int = 0
        private val messages = MutableStateFlow<List<MessageEntity>>(emptyList())
        override fun getMessagesFlow(conversationId: String) = messages.map { l ->
            l.filter { it.conversationId == conversationId && !it.isDeleted }.sortedBy { it.timestamp }
        }
        override suspend fun getMessagesPaged(conversationId: String, limit: Int, offset: Int) = emptyList<MessageEntity>()
        override suspend fun getNextLocalSequence(conversationId: String) =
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
            var c = 0
            messages.value = messages.value.map { if (it.packetId == packetId) { c++; it.copy(status = status) } else it }
            return c
        }
        override suspend fun updateMessageStatusMonotonic(packetId: String, targetStatus: String, targetRank: Int): Int {
            var c = 0
            messages.value = messages.value.map {
                if (it.packetId == packetId && MessageStatus.monotonicRank(it.status) < targetRank) { c++; it.copy(status = targetStatus) } else it
            }
            return c
        }
        override suspend fun updateMessageContent(packetId: String, newContent: String, editedAt: Long) = 0
        override suspend fun tombstoneMessage(packetId: String, tombstoneText: String) = 0
        override suspend fun getUnreadIncomingPacketIds(conversationId: String) = emptyList<String>()
        override suspend fun getUnreadIncomingMessages(conversationId: String) = emptyList<MessageEntity>()
        override suspend fun softDeleteMessage(packetId: String) = 0
        override suspend fun updateStarredStatus(packetId: String, isStarred: Boolean) = 0
        override suspend fun markMessagesAsRead(conversationId: String) = 0
        override suspend fun getPendingOutgoingMessages() =
            messages.value.filter { it.isOutgoing && it.status in setOf("PENDING", "PENDING_ACCEPTANCE", "CREATED", "QUEUED") }
        override suspend fun getMessageByPacketId(packetId: String) = messages.value.firstOrNull { it.packetId == packetId }
        override suspend fun getLatestMessage(conversationId: String) = messages.value.lastOrNull { it.conversationId == conversationId }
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

    private class LocalChatDao : ChatDao {
        override suspend fun setDisappearingSeconds(conversationId: String, seconds: Long): Int = 0
        override suspend fun getDisappearingSeconds(conversationId: String): Long? = null
        override suspend fun getDisappearingConversationIds(): List<String> = emptyList()
        private val chats = MutableStateFlow<Map<String, ChatEntity>>(emptyMap())
        override fun getChatsFlow() = chats.map { it.values.toList() }
        override fun getArchivedChatsFlow() = flowOf(emptyList<ChatEntity>())
        override fun getChatsByTypeFlow(chatType: String) = flowOf(emptyList<ChatEntity>())
        override suspend fun upsertChat(chat: ChatEntity): Long { chats.value = chats.value + (chat.conversationId to chat); return 1L }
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

    private class LocalUserDao(private val user: UserEntity) : UserDao {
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

    private class LocalContactDao(initial: ContactEntity) : ContactDao {
        private val contacts = MutableStateFlow(mapOf(initial.nxId.uppercase() to initial))
        override suspend fun upsertContact(contact: ContactEntity): Long { contacts.value = contacts.value + (contact.nxId.uppercase() to contact); return 1L }
        override fun getContactsByStatus(status: ContactStatus) = contacts.map { it.values.filter { c -> c.status == status } }
        override suspend fun getContact(nxId: String) = contacts.value[nxId.uppercase()]
        override suspend fun updateStatus(nxId: String, newStatus: ContactStatus) = 1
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

    private class LocalRatchetDao : RatchetDao {
        private val sessions = mutableMapOf<String, RatchetStateEntity>()
        override suspend fun upsertSession(session: RatchetStateEntity): Long { sessions[session.contactNxId] = session; return 1L }
        override suspend fun getSession(contactNxId: String) = sessions[contactNxId]
        override suspend fun getSessionById(sessionId: String) = sessions.values.firstOrNull { it.sessionId == sessionId }
        override suspend fun deleteSession(contactNxId: String) = 1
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
