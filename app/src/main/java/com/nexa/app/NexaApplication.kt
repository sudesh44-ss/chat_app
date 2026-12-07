package com.nexa.app

import android.app.Application
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import com.nexa.app.core.crypto.DoubleRatchetEngine
import com.nexa.app.core.keystore.HardwareKeystoreVault
import com.nexa.app.core.network.NetworkMonitor
import com.nexa.app.core.transfer.NetworkHandoffPolicy
import com.nexa.app.core.network.WebSocketManager
import com.nexa.app.core.security.CryptoKeystoreManager
import com.nexa.app.core.security.SecureStorage
import com.nexa.app.core.webrtc.WebRtcClient
import com.nexa.app.data.local.NexaDatabase
import com.nexa.app.data.remote.api.AuthApiService
import com.nexa.app.data.remote.api.AuthApiServiceImpl
import com.nexa.app.data.remote.api.DtnRelayApi
import com.nexa.app.data.remote.api.DtnRelayApiImpl
import com.nexa.app.data.remote.signaling.SignalingClient
import com.nexa.app.data.remote.signaling.SwarmSignalingClient
import com.nexa.app.data.remote.sms.NexaDataSmsSender
import com.nexa.app.data.remote.swarm.P2PSwarmCoordinator
import com.nexa.app.data.remote.swarm.QuarantineSandbox
import com.nexa.app.data.repository.AuthRepositoryImpl
import com.nexa.app.data.repository.ChatRepositoryImpl
import com.nexa.app.data.repository.DtnRepositoryImpl
import com.nexa.app.data.repository.P2PTransferRepositoryImpl
import com.nexa.app.data.repository.SecureFileTransferRepositoryImpl
import com.nexa.app.data.repository.SecureMessageRepositoryImpl
import com.nexa.app.data.transport.InternetTransport
import com.nexa.app.data.transport.MeshTransport
import com.nexa.app.data.transport.SmsTransport
import com.nexa.app.data.transport.TransportRouter
import com.nexa.app.domain.repository.AuthRepository
import com.nexa.app.domain.repository.ChatRepository
import com.nexa.app.domain.repository.DtnRepository
import com.nexa.app.domain.repository.P2PTransferRepository
import com.nexa.app.domain.repository.SecureFileTransferRepository
import com.nexa.app.core.dtn.BlindTokenGenerator
import com.nexa.app.core.dtn.DtnConstants
import com.nexa.app.core.dtn.DtnEnvelope
import com.nexa.app.core.dtn.PairwiseRoutingTokenGenerator
import com.nexa.app.core.proto.NexaWirePacket
import com.nexa.app.core.ordering.ChatOutboxQueueManager
import com.nexa.app.core.ordering.IncomingSequenceReorderBuffer
import com.nexa.app.core.transport.NexaUniversalTransportIngest
import com.nexa.app.core.transport.TransportMedium
import com.nexa.app.data.remote.media.R2MediaFallbackService
import com.nexa.app.data.remote.media.R2MediaFallbackServiceImpl
import com.nexa.app.domain.repository.SecureMessageRepository

class NexaApplication : Application() {

    lateinit var secureStorage: SecureStorage
        private set

    lateinit var keystoreManager: CryptoKeystoreManager
        private set

    lateinit var database: NexaDatabase
        private set

    lateinit var apiService: AuthApiService
        private set

    lateinit var authRepository: AuthRepository
        private set

    lateinit var webSocketManager: WebSocketManager
        private set

    lateinit var networkMonitor: NetworkMonitor
        private set

    var networkReconnectFlushObserver: com.nexa.app.core.network.NetworkReconnectFlushObserver? = null
        private set

    lateinit var dataSmsSender: NexaDataSmsSender
        private set

    lateinit var dtnRelayApi: DtnRelayApi
        private set

    lateinit var dtnRepository: DtnRepository
        private set

    lateinit var chatRepository: ChatRepository

    lateinit var groupApiService: com.nexa.app.data.remote.api.GroupApiService
        private set

    lateinit var groupSyncRepository: com.nexa.app.data.repository.GroupSyncRepository
        private set

    /** Module 3: encrypted SMS fallback (independent transport, zero SMS permissions). */
    lateinit var smsFallbackRepository: com.nexa.app.domain.repository.SmsFallbackRepository
        private set

    lateinit var scheduledMessageManager: com.nexa.app.domain.manager.ScheduledMessageManager
        private set

    lateinit var signalingClient: SignalingClient
        private set

    lateinit var webRtcClient: WebRtcClient
        private set

    lateinit var callManager: com.nexa.app.core.calling.CallManager
        private set

    lateinit var p2pTransferRepository: P2PTransferRepository
        private set

    lateinit var quarantineSandbox: QuarantineSandbox
        private set

    lateinit var swarmSignalingClient: SwarmSignalingClient
        private set

    lateinit var swarmCoordinator: P2PSwarmCoordinator
        private set

    lateinit var secureFileTransferRepository: SecureFileTransferRepository
        private set

    lateinit var r2MediaFallbackService: R2MediaFallbackService
        private set

    lateinit var chatOutboxQueueManager: ChatOutboxQueueManager
        private set

    lateinit var incomingSequenceReorderBuffer: IncomingSequenceReorderBuffer
        private set

    lateinit var pendingForwardStateStore: com.nexa.app.core.forwarding.PendingForwardStateStore
        private set

    lateinit var birthdayAgeSyncManager: com.nexa.app.core.identity.BirthdayAgeSyncManager
        private set

    lateinit var dynamicIslandMediaRepository: com.nexa.app.core.media.DynamicIslandMediaRepository
        private set

    lateinit var hardwareKeystoreVault: HardwareKeystoreVault
        private set

    lateinit var doubleRatchetEngine: DoubleRatchetEngine
        private set

    lateinit var transportRouter: TransportRouter
        private set

    lateinit var universalTransportIngest: NexaUniversalTransportIngest
        private set

    lateinit var pushManager: com.nexa.app.data.remote.push.NexaPushManager
        private set

    lateinit var backgroundSyncManager: com.nexa.app.core.sync.NexaBackgroundSyncManager
        private set

    lateinit var secureMessageRepository: SecureMessageRepository
        private set

    lateinit var backupPrefs: com.nexa.app.data.local.preferences.BackupPrefs
        private set

    lateinit var googleDriveAuthManager: com.nexa.app.data.drive.GoogleDriveAuthManager
        private set

    lateinit var backupCryptoEngine: com.nexa.app.core.backup.BackupCryptoEngine
        private set

    lateinit var driveAppDataService: com.nexa.app.data.drive.DriveAppDataService
        private set

    lateinit var driveResumableUploader: com.nexa.app.data.drive.DriveResumableUploader
        private set

    lateinit var driveBackupRepository: com.nexa.app.domain.repository.DriveBackupRepository
        private set

    lateinit var handshakeApi: com.nexa.app.data.remote.api.HandshakeApi
        private set

    lateinit var contactRepository: com.nexa.app.domain.repository.ContactRepository
        private set

    lateinit var activityNotificationRepository: com.nexa.app.domain.repository.ActivityNotificationRepository
        private set

    lateinit var statusRepository: com.nexa.app.domain.repository.StatusRepository
        private set

    lateinit var followRepository: com.nexa.app.domain.repository.FollowRepository
        private set

    lateinit var unfollowResetManager: com.nexa.app.data.repository.UnfollowResetManager
        private set

    lateinit var unifiedConnectionRequestManager: com.nexa.app.domain.manager.UnifiedConnectionRequestManager
        private set

    lateinit var googleCodeScannerEngine: com.nexa.app.data.remote.scanner.GoogleCodeScannerEngine
        private set

    lateinit var qrSyncApi: com.nexa.app.data.remote.api.QrSyncApi
        private set

    lateinit var qrHandshakeRepository: com.nexa.app.domain.repository.QrHandshakeRepository
        private set

    lateinit var videoCompressionEngine: com.nexa.app.core.media.VideoCompressionEngine
        private set

    lateinit var mediaPrefs: com.nexa.app.data.local.preferences.MediaPrefs
        private set

    lateinit var mediaAutoReceivePrefs: com.nexa.app.data.local.preferences.MediaAutoReceivePreferences
        private set

    lateinit var storageAndDataPrefs: com.nexa.app.data.local.preferences.StorageAndDataPreferences
        private set

    lateinit var chatPrivacyPrefs: com.nexa.app.data.local.preferences.ChatPrivacyPrefs
        private set

    lateinit var conversationPrefs: com.nexa.app.data.local.preferences.ConversationPreferences
        private set

    /** Local storage for WhatsApp-style group event cards and their RSVP tallies. */
    lateinit var groupEventStore: com.nexa.app.core.group.events.GroupEventStore
        private set

    lateinit var groupPowerStore: com.nexa.app.core.group.power.GroupPowerStore
        private set

    lateinit var groupInviteRequestStore: com.nexa.app.core.group.privacy.GroupInviteRequestStore
        private set

    lateinit var status24hVaultManager: com.nexa.app.core.status.Status24hVaultManager
        private set

    lateinit var groupExpenseLedger: com.nexa.app.core.group.nexa.GroupExpenseLedger
        private set

    lateinit var groupChecklistStore: com.nexa.app.core.group.nexa.GroupChecklistStore
        private set

    lateinit var groupDataCap: com.nexa.app.core.group.nexa.GroupDataCapStore
        private set

    lateinit var groupBurnTracker: com.nexa.app.core.group.nexa.GroupBurnAfterReadingTracker
        private set

    val groupPersonaOverrides = java.util.concurrent.ConcurrentHashMap<String, String>()

    val groupConsensusSignatures = java.util.concurrent.ConcurrentHashMap<String, MutableList<com.nexa.app.core.group.nexa.ConsensusSignature>>()

    lateinit var mediaProcessingRepository: com.nexa.app.domain.repository.MediaProcessingRepository
        private set

    lateinit var threatBloomFilter: com.nexa.app.core.security.ThreatBloomFilter
        private set

    lateinit var yaraNativeBridge: com.nexa.app.core.security.YaraNativeBridge
        private set

    lateinit var dualScanEngine: com.nexa.app.core.security.DualScanEngine
        private set

    lateinit var quarantineSandboxSink: com.nexa.app.data.remote.transfer.QuarantineSandboxSink
        private set

    lateinit var securityScannerRepository: com.nexa.app.domain.repository.SecurityScannerRepository
        private set

    lateinit var nexaSecurityEngine: com.nexa.app.core.security.NexaSecurityEngine
        private set

    lateinit var memoryBufferPool: com.nexa.app.core.hardware.MemoryBufferPool
        private set

    lateinit var thermalThrottlingMonitor: com.nexa.app.core.hardware.ThermalThrottlingMonitor
        private set

    lateinit var chunkCipherEngine: com.nexa.app.core.crypto.ChunkCipherEngine
        private set

    lateinit var lanDiscoveryBridge: com.nexa.app.core.webrtc.LanDiscoveryBridge
        private set

    lateinit var robustTransferRepository: com.nexa.app.data.repository.RobustTransferRepositoryImpl
        private set

    lateinit var lqiDecayEngine: com.nexa.app.core.mesh.engine.LqiDecayEngine
        private set

    lateinit var compositeMetricEngine: com.nexa.app.core.mesh.engine.CompositeMetricEngine
        private set

    lateinit var backpressureController: com.nexa.app.core.mesh.engine.BackpressureController
        private set

    lateinit var bloomDuplicateFilter: com.nexa.app.core.mesh.engine.BloomDuplicateFilter
        private set

    lateinit var custodyTransferManager: com.nexa.app.core.mesh.dtn.CustodyTransferManager
        private set

    lateinit var notificationPrefs: com.nexa.app.data.local.preferences.NotificationPrefs
        private set

    lateinit var notificationDispatcher: com.nexa.app.core.notification.NexaNotificationDispatcher
        private set

    lateinit var soundPreferences: com.nexa.app.data.local.preferences.SoundPreferences
        private set

    lateinit var soundManager: com.nexa.app.core.sound.NexaSoundManager
        private set

    lateinit var notificationPreferencesRepository: com.nexa.app.data.repository.NotificationPreferencesRepository
        private set

    lateinit var appearancePrefs: com.nexa.app.data.local.preferences.AppearancePreferences
        private set

    lateinit var chatsPrefs: com.nexa.app.data.local.preferences.ChatsPreferences
        private set

    lateinit var accessibilityPrefs: com.nexa.app.data.local.preferences.AccessibilityPreferences
        private set

    lateinit var nearbyMeshPrefs: com.nexa.app.data.local.preferences.NearbyMeshPreferences
        private set

    lateinit var languagePrefs: com.nexa.app.data.local.preferences.LanguagePreferences
        private set

    lateinit var nexaStorageManager: com.nexa.app.core.storage.NexaStorageManager
        private set

    override fun attachBaseContext(newBase: Context) {
        val selectedTag = newBase
            .getSharedPreferences("nexa_language_preferences", Context.MODE_PRIVATE)
            .getString("selected_language", "") ?: ""
        if (selectedTag.isBlank()) {
            super.attachBaseContext(newBase)
            return
        }
        val locale = java.util.Locale.forLanguageTag(selectedTag)
        java.util.Locale.setDefault(locale)
        val configuration = android.content.res.Configuration(newBase.resources.configuration)
        configuration.setLocale(locale)
        super.attachBaseContext(newBase.createConfigurationContext(configuration))
    }

    override fun onCreate() {
        super.onCreate()

        // 1. Initialize hardware keystore and secure preferences
        secureStorage = SecureStorage(this)
        keystoreManager = CryptoKeystoreManager(this)
        appearancePrefs = com.nexa.app.data.local.preferences.AppearancePreferences(this)
        chatsPrefs = com.nexa.app.data.local.preferences.ChatsPreferences(this)
        accessibilityPrefs = com.nexa.app.data.local.preferences.AccessibilityPreferences(this)
        nearbyMeshPrefs = com.nexa.app.data.local.preferences.NearbyMeshPreferences(this)
        languagePrefs = com.nexa.app.data.local.preferences.LanguagePreferences(this)
        nexaStorageManager = com.nexa.app.core.storage.NexaStorageManager(this)
        nexaStorageManager.initStorageTree()

        // 2. Initialize encrypted SQLite database with SQLCipher SupportFactory
        val dbPassphrase = secureStorage.getOrCreateDatabasePassphrase()
        database = NexaDatabase.getInstance(this, dbPassphrase)

        // 3. Initialize remote API service
        apiService = AuthApiServiceImpl(appContext = applicationContext)

        // 4. Initialize domain repository coordinator
        authRepository = AuthRepositoryImpl(
            apiService = apiService,
            userDao = database.userDao(),
            keystoreManager = keystoreManager,
            secureStorage = secureStorage,
            appContext = applicationContext
        )

        // 5. Initialize network monitoring & WebSocket pipeline
        webSocketManager = WebSocketManager()
        webSocketManager.setIdentitySigner { dataToSign ->
            try {
                val keys = keystoreManager.getOrCreateIdentityKeyPair(secureStorage)
                val pubKeyBytes = hexToBytes(keys.publicKeyHex)
                val signature = keystoreManager.withDecryptedPrivateKey(keys) { rawPriv ->
                    com.nexa.app.core.crypto.Ed25519Signer.sign(dataToSign, rawPriv)
                }

                // Sync unified identity keys to handshake preference store for backward compatibility
                try {
                    val handshakePrefs = getSharedPreferences("nexa_handshake_keys", android.content.Context.MODE_PRIVATE)
                    if (handshakePrefs.getString("sign_pub", null) != keys.publicKeyHex) {
                        handshakePrefs.edit()
                            .putString("sign_priv_enc", bytesToHex(keys.encryptedPrivateKey))
                            .putString("sign_priv_iv", bytesToHex(keys.iv))
                            .putString("sign_pub", keys.publicKeyHex)
                            .apply()
                    }
                } catch (e: Exception) {
                    Log.w("NexaApp", "Handshake key sync warning: ${e.message}")
                }

                Pair(signature, pubKeyBytes)
            } catch (e: Exception) {
                Log.e("NexaApp", "Failed to sign identity challenge using hardware keystore, falling back to ephemeral key", e)
                val privKey = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
                val pubKey = com.nexa.app.core.crypto.Ed25519Signer.derivePublicKey(privKey)
                val sig = com.nexa.app.core.crypto.Ed25519Signer.sign(dataToSign, privKey)
                Pair(sig, pubKey)
            }
        }
        networkMonitor = NetworkMonitor(this)

        // 5b. IP / interface handover (Wi-Fi <-> 5G, tower switch, VPN toggle): the old socket is pinned
        // to a dead local IP, so drop it instantly and re-authenticate by permanent NX-ID + signed token.
        CoroutineScope(Dispatchers.IO).launch {
            networkMonitor.networkChangeEvents.collect { event ->
                if (NetworkHandoffPolicy.isHandover(event.linkChange) && ::webSocketManager.isInitialized) {
                    Log.i(
                        "NexaApp",
                        "Network handover ${event.linkChange} (iface=${event.linkSnapshot?.interfaceName}, " +
                            "addresses=${event.linkSnapshot?.ipAddresses?.size ?: 0}) - rebinding WebSocket"
                    )
                    runCatching { webSocketManager.handleNetworkHandover(event.linkChange.name.lowercase()) }
                }
            }
        }

        // 6. Initialize Data SMS Sender for Port 8901 binary transmission
        dataSmsSender = NexaDataSmsSender(
            this,
            // Scenario 24: honoured only when READ_PHONE_STATE is granted; otherwise empty -> the
            // sender keeps using the system default SIM (zero-permission design preserved).
            subscriptionIdsProvider = {
                com.nexa.app.core.sms.SmsSimEnumerator.activeSubscriptionIds(this)
            },
            preferredSubscriptionIdProvider = {
                com.nexa.app.core.sms.SmsSimEnumerator.defaultSmsSubscriptionId(this)
            }
        )

        // 7. Initialize DTN Opportunistic Cloud Bridge & Mesh Repository
        dtnRelayApi = DtnRelayApiImpl()
        dtnRepository = DtnRepositoryImpl(
            context = this,
            envelopeDao = database.dtnEnvelopeDao(),
            messageDao = database.messageDao(),
            chatDao = database.chatDao(),
            userDao = database.userDao(),
            secureStorage = secureStorage,
            keystoreManager = keystoreManager,
            relayApi = dtnRelayApi
        )

        // 8. Initialize Hardware Keystore Vault & Double Ratchet Engine
        hardwareKeystoreVault = HardwareKeystoreVault()
        doubleRatchetEngine = DoubleRatchetEngine(
            ratchetDao = database.ratchetDao(),
            identityKeyPairProvider = {
                try {
                    val dhKeys = keystoreManager.getOrCreateDhIdentityKeyPair(secureStorage)
                    val decryptedPriv = keystoreManager.decryptWithMasterKey(
                        dhKeys.iv,
                        dhKeys.encryptedPrivateKey
                    )
                    Pair(decryptedPriv, hexToBytes(dhKeys.publicKeyHex))
                } catch (e: Exception) {
                    val prefs = getSharedPreferences("nexa_handshake_keys", android.content.Context.MODE_PRIVATE)
                    val privEncHex = prefs.getString("dh_priv_enc", null)
                    val privIvHex = prefs.getString("dh_priv_iv", null)
                    val pubHex = prefs.getString("dh_pub", null)
                    if (!privEncHex.isNullOrBlank() && !privIvHex.isNullOrBlank() && !pubHex.isNullOrBlank()) {
                        runCatching {
                            val decryptedPriv = keystoreManager.decryptWithMasterKey(
                                hexToBytes(privIvHex),
                                hexToBytes(privEncHex)
                            )
                            Pair(decryptedPriv, hexToBytes(pubHex))
                        }.getOrNull()
                    } else {
                        null
                    }
                }
            }
        )

        // 8b. Register active pairwise rotating routing tokens & 25s presence heartbeat upon WS auth
        webSocketManager.presenceHeartbeatFactory = {
            val myNxId = secureStorage.getActiveNxId()
            if (myNxId.isNullOrBlank()) null
            else {
                val allowed = chatPrivacyPrefs.isReciprocityAllowedForOnlineAndLastSeen
                val st = if (allowed) com.nexa.app.core.proto.PresenceStatus.PRESENCE_ONLINE else com.nexa.app.core.proto.PresenceStatus.PRESENCE_HIDDEN
                val now = System.currentTimeMillis()
                com.nexa.app.core.proto.NexaWirePacket(
                    packetId = "hb_${java.util.UUID.randomUUID()}",
                    type = com.nexa.app.core.proto.PacketType.PACKET_PRESENCE,
                    senderNxId = myNxId,
                    recipientNxId = "SERVER",
                    timestamp = now,
                    presence = com.nexa.app.core.proto.PresencePayload(
                        nxId = myNxId,
                        status = st,
                        timestamp = now,
                        offlineMode = chatPrivacyPrefs.offlineStatusMode.wireValue
                    )
                )
            }
        }
        webSocketManager.setOnAuthenticatedListener {
            CoroutineScope(Dispatchers.IO).launch {
                val user = database.userDao().getLocalProfile() ?: return@launch
                val myNxId = user.nxId
                val contacts = database.contactDao().getAllContacts().firstOrNull() ?: emptyList()
                // Immediately refresh live green-dot presence for accepted peers on WS connect
                contacts.filter {
                    it.status == com.nexa.app.data.local.entity.ContactStatus.MUTUAL_FRIEND ||
                        it.status == com.nexa.app.data.local.entity.ContactStatus.CONTACT_VERIFIED
                }.forEach { c ->
                    runCatching { chatRepository.queryPeerPresence(c.nxId) }
                }
                if (contacts.isNotEmpty()) {
                    try {
                        val dhKeys = keystoreManager.getOrCreateDhIdentityKeyPair(secureStorage)
                        val myPriv = keystoreManager.decryptWithMasterKey(dhKeys.iv, dhKeys.encryptedPrivateKey)
                        val tokens = mutableListOf<String>()
                        val currentEpoch = com.nexa.app.core.dtn.PairwiseRoutingTokenGenerator.currentEpoch()
                        for (contact in contacts) {
                            if (contact.publicKeyHex.length == 64) {
                                val contactPub = hexToBytes(contact.publicKeyHex)
                                val pairwiseSecret = com.nexa.app.core.dtn.PairwiseRoutingTokenGenerator.derivePairwiseDhSecret(myPriv, contactPub)
                                val routingKey = com.nexa.app.core.dtn.PairwiseRoutingTokenGenerator.deriveRoutingKey(pairwiseSecret, contact.nxId, myNxId)
                                tokens.addAll(com.nexa.app.core.dtn.PairwiseRoutingTokenGenerator.getActiveInboundTokenHexes(routingKey, currentEpoch))
                                java.util.Arrays.fill(pairwiseSecret, 0.toByte())
                            }
                        }
                        java.util.Arrays.fill(myPriv, 0.toByte())
                        if (tokens.isNotEmpty()) {
                            webSocketManager.registerRoutingTokens(tokens.distinct())
                        }
                    } catch (e: Exception) {
                        android.util.Log.w("NexaApplication", "Failed to register pairwise routing tokens on WebSocket auth: ${e.message}")
                    }
                }
            }
        }

        // 9. Initialize Privacy-First Notification Subsystem & Channels
        notificationPrefs = com.nexa.app.data.local.preferences.NotificationPrefs(this)
        com.nexa.app.core.notification.NexaNotificationChannelManager.createAllNotificationChannels(this)
        soundPreferences = com.nexa.app.data.local.preferences.SoundPreferences(this)
        notificationPreferencesRepository = com.nexa.app.data.repository.NotificationPreferencesRepository(
            notificationPrefs = notificationPrefs,
            soundPreferences = soundPreferences
        )
        soundManager = com.nexa.app.core.sound.NexaSoundManager(this, soundPreferences, notificationPrefs)
        conversationPrefs = com.nexa.app.data.local.preferences.ConversationPreferences(this)
        groupEventStore = com.nexa.app.core.group.events.GroupEventStore(this)
        groupPowerStore = com.nexa.app.core.group.power.GroupPowerStore.getInstance(this)
        groupInviteRequestStore = com.nexa.app.core.group.privacy.GroupInviteRequestStore.getInstance(this)
        status24hVaultManager = com.nexa.app.core.status.Status24hVaultManager(this)
        groupExpenseLedger = com.nexa.app.core.group.nexa.GroupExpenseLedger()
        groupChecklistStore = com.nexa.app.core.group.nexa.GroupChecklistStore()
        groupDataCap = com.nexa.app.core.group.nexa.GroupDataCapStore()
        groupBurnTracker = com.nexa.app.core.group.nexa.GroupBurnAfterReadingTracker()
        com.nexa.app.core.status.StatusExpiryCleanupWorker.schedule(this)
        notificationDispatcher = com.nexa.app.core.notification.NexaNotificationDispatcher(
            this,
            notificationPrefs,
            soundManager,
            conversationPrefs
        )

        // 10. Initialize Causal FIFO Ordering Engine + Chat Repository
        val sequenceOrderingDao = database.sequenceOrderingDao()
        chatOutboxQueueManager = ChatOutboxQueueManager(sequenceOrderingDao = sequenceOrderingDao)
        incomingSequenceReorderBuffer = IncomingSequenceReorderBuffer(sequenceOrderingDao = sequenceOrderingDao)
        pendingForwardStateStore = com.nexa.app.core.forwarding.PendingForwardStateStore(this)

        chatPrivacyPrefs = com.nexa.app.data.local.preferences.ChatPrivacyPrefs(this)
        val clearChatUseCase = com.nexa.app.domain.usecase.ClearChatUseCase(
            purgeDao = database.unfollowPurgeDao(),
            chatDao = database.chatDao()
        )
        chatRepository = ChatRepositoryImpl(
            messageDao = database.messageDao(),
            chatDao = database.chatDao(),
            userDao = database.userDao(),
            secureStorage = secureStorage,
            keystoreManager = keystoreManager,
            webSocketManager = webSocketManager,
            dataSmsSender = dataSmsSender,
            networkMonitor = networkMonitor,
            dtnRepository = dtnRepository,
            doubleRatchetEngine = doubleRatchetEngine,
            contactDao = database.contactDao(),
            chatPrivacyPrefs = chatPrivacyPrefs,
            notificationDispatcher = notificationDispatcher,
            chatDraftDao = database.chatDraftDao(),
            messageReactionDao = database.messageReactionDao(),
            messageAttachmentDao = database.messageAttachmentDao(),
            conversationPreferences = conversationPrefs,
            outboxQueueManager = chatOutboxQueueManager,
            incomingReorderBuffer = incomingSequenceReorderBuffer,
            fileTransferDao = database.fileTransferDao(),
            clearChatUseCase = clearChatUseCase
        )
        (chatRepository as? ChatRepositoryImpl)?.onOutboxEnqueuedOffline = {
            com.nexa.app.core.network.OutboxReconnectFlushWorker.schedule(this)
        }

        // 10b. Initialize Universal Multi-Transport Ingestion Pipeline
        universalTransportIngest = NexaUniversalTransportIngest(
            messageDao = database.messageDao(),
            chatDao = database.chatDao(),
            userDao = database.userDao(),
            contactDao = database.contactDao(),
            secureStorage = secureStorage,
            keystoreManager = keystoreManager,
            doubleRatchetEngine = doubleRatchetEngine,
            envelopeDao = database.dtnEnvelopeDao(),
            notificationDispatcher = notificationDispatcher,
            messageDedupDao = database.messageDedupDao(),
            messageTransportDao = database.messageTransportDao(),
            ackDispatcher = { ackPacket, medium ->
                when (medium) {
                    TransportMedium.INTERNET_WS -> {
                        webSocketManager.sendPacket(ackPacket)
                    }
                    TransportMedium.OFFLINE_MESH -> {
                        try {
                            val ackBytes = ackPacket.encode()
                            val contact = database.contactDao().getContact(ackPacket.recipientNxId)
                            val blindToken = if (contact != null && contact.publicKeyHex.length == 64) {
                                try {
                                    val dhKeys = keystoreManager.getOrCreateDhIdentityKeyPair(secureStorage)
                                    val myPriv = keystoreManager.decryptWithMasterKey(dhKeys.iv, dhKeys.encryptedPrivateKey)
                                    val contactPub = hexToBytes(contact.publicKeyHex)
                                    val pairwiseSecret = PairwiseRoutingTokenGenerator.derivePairwiseDhSecret(myPriv, contactPub)
                                    val myNxId = secureStorage.getActiveNxId() ?: "NX-ANONYMOUS"
                                    val routingKey = PairwiseRoutingTokenGenerator.deriveRoutingKey(pairwiseSecret, myNxId, ackPacket.recipientNxId)
                                    val token = PairwiseRoutingTokenGenerator.generateRoutingToken(routingKey)
                                    java.util.Arrays.fill(pairwiseSecret, 0.toByte())
                                    java.util.Arrays.fill(myPriv, 0.toByte())
                                    token
                                } catch (e: Exception) {
                                    val recipientPkHex = contact.publicKeyHex.takeIf { it.isNotBlank() } ?: "00".repeat(32)
                                    BlindTokenGenerator.generateTokenFromHex(recipientPkHex)
                                }
                            } else {
                                val recipientPkHex = contact?.publicKeyHex?.takeIf { it.isNotBlank() } ?: "00".repeat(32)
                                BlindTokenGenerator.generateTokenFromHex(recipientPkHex)
                            }
                            val idKeyPair = try { keystoreManager.getOrCreateIdentityKeyPair(secureStorage) } catch (e: Exception) { null }
                            if (idKeyPair != null) {
                                val env = keystoreManager.withDecryptedPrivateKey(idKeyPair) { rawPriv ->
                                    val pubBytes = hexToBytes(idKeyPair.publicKeyHex)
                                    DtnEnvelope.createAuthenticated(
                                        blindToken = blindToken,
                                        encryptedPayload = ackBytes,
                                        senderPrivateKey = rawPriv,
                                        senderPublicKey = pubBytes,
                                        envelopeType = DtnConstants.TYPE_ACK_PACKET
                                    )
                                }
                                dtnRepository.ingestInboundEnvelope(env)
                            } else {
                                android.util.Log.w("NexaApplication", "Cannot dispatch Mesh ACK: Identity key unavailable")
                            }
                        } catch (e: Exception) {
                            android.util.Log.w("NexaApplication", "Failed to broadcast Mesh delivery ACK: ${e.message}")
                        }
                    }
                    TransportMedium.CELLULAR_DATA_SMS -> {
                        // SMS ACK is carrier-dependent / optional
                    }
                }
            },
            incomingReorderBuffer = incomingSequenceReorderBuffer
        )
        universalTransportIngest.outboxQueueManager = chatOutboxQueueManager
        universalTransportIngest.messageStatusDao = database.messageStatusDao()
        universalTransportIngest.fileTransferDao = database.fileTransferDao()
        (chatRepository as? ChatRepositoryImpl)?.apply {
            this.universalTransportIngest = this@NexaApplication.universalTransportIngest
            this.chatMemberDao = database.chatMemberDao()
            // Automatic key resync on MAC failure (peer reinstall / new device).
            this.universalTransportIngest?.onDecryptionFailure = { peerNxId ->
                handleDecryptionFailure(peerNxId)
            }
        }

        // 10c. Module 3 — Encrypted SMS fallback transport
        // Independent SMS session keys (Keystore-wrapped), NX1 protocol, SQLCipher persistence.
        // Performs no network calls; provisioning travels over the existing E2EE control channel.
        val smsKeyVault = com.nexa.app.data.repository.sms.KeystoreSmsKeyVault(
            keyMaterialDao = database.smsKeyMaterialDao(),
            keystoreManager = keystoreManager
        )
        val smsSessionManager = com.nexa.app.data.repository.sms.SmsSessionManager(
            sessionDao = database.smsSessionDao(),
            keyVault = smsKeyVault,
            myNxIdProvider = { secureStorage.getActiveNxId() ?: "NX-ANONYMOUS" }
        )
        val smsPartStore = com.nexa.app.data.repository.sms.RoomSmsInboundPartStore(
            database.smsInboundPartDao()
        )
        val smsFallbackRepo = com.nexa.app.data.repository.sms.SmsFallbackRepositoryImpl(
            database = database,
            messageDao = database.messageDao(),
            chatDao = database.chatDao(),
            contactDao = database.contactDao(),
            userDao = database.userDao(),
            secureStorage = secureStorage,
            sessionManager = smsSessionManager,
            packetDao = database.smsPacketDao(),
            partDao = database.smsInboundPartDao(),
            assembler = com.nexa.app.core.sms.nx1.SmsMultipartAssembler(smsPartStore),
            internetAvailable = { networkMonitor.isOnline.value },
            meshAvailable = { false },
            smsCapable = { com.nexa.app.data.remote.sms.SmsComposerLauncher.isSmsCapable(this) },
            // Privacy gate: SMS is only allowed when the number is saved in the device address
            // book or explicitly shared by the peer (never when it is hidden behind QR / NX-ID).
            deviceContactsProvider = {
                contactRepository.loadDeviceContacts().getOrNull().orEmpty()
            }
        )
        smsFallbackRepository = smsFallbackRepo
        universalTransportIngest.smsProvisioningHandler = { peerNxId, peerPublicKeyHex ->
            smsFallbackRepo.registerPeerProvisioningKey(peerNxId, peerPublicKeyHex)
        }
        (chatRepository as? ChatRepositoryImpl)?.smsProvisioningPublicKeyProvider = {
            smsFallbackRepo.localProvisioningPublicKey()
        }
        (chatRepository as? ChatRepositoryImpl)?.smsFallbackRepository = smsFallbackRepo
        scheduledMessageManager = com.nexa.app.data.manager.ScheduledMessageManagerImpl(
            context = this,
            scheduledMessageDao = database.scheduledMessageDao(),
            chatRepository = chatRepository,
            secureStorage = secureStorage
        )
        (chatRepository as? ChatRepositoryImpl)?.scheduledMessageManager = scheduledMessageManager
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            try {
                scheduledMessageManager.reconcilePendingSchedules()
            } catch (e: Exception) {
                Log.w(TAG, "Failed to reconcile pending schedules", e)
            }
        }
        (dtnRepository as? DtnRepositoryImpl)?.apply {
            this.universalTransportIngest = this@NexaApplication.universalTransportIngest
            this.doubleRatchetEngine = this@NexaApplication.doubleRatchetEngine
            this.contactDao = database.contactDao()
        }

        // 10. Initialize WebRTC Signaling Client, Engine & P2P Transfer Repository
        signalingClient = SignalingClient()
        webRtcClient = WebRtcClient(this)
        r2MediaFallbackService = R2MediaFallbackServiceImpl()
        p2pTransferRepository = P2PTransferRepositoryImpl(
            context = this,
            transferDao = database.fileTransferDao(),
            signalingClient = signalingClient,
            webRtcClient = webRtcClient,
            secureStorage = secureStorage,
            networkMonitor = networkMonitor,
            r2FallbackService = r2MediaFallbackService,
            outboxQueueManager = chatOutboxQueueManager,
            incomingReorderBuffer = incomingSequenceReorderBuffer,
            presenceRepository = com.nexa.app.core.presence.DefaultPresenceRepository.getInstance(),
            dtnRepository = dtnRepository
        ).also { repo ->
            repo.onOfflineTransferQueued = {
                com.nexa.app.core.network.OutboxReconnectFlushWorker.schedule(this)
            }
            repo.deliveryAckSender = { transferId, peerNxId ->
                val myNxId = secureStorage.getActiveNxId() ?: "NX-ANONYMOUS"
                val ackPacket = com.nexa.app.core.proto.NexaWirePacket(
                    packetId = java.util.UUID.randomUUID().toString(),
                    type = com.nexa.app.core.proto.PacketType.PACKET_ACK,
                    senderNxId = myNxId,
                    recipientNxId = peerNxId,
                    timestamp = System.currentTimeMillis(),
                    ack = com.nexa.app.core.proto.DeliveryAckPayload(
                        originalPacketId = "transfer_$transferId",
                        recipientNxId = myNxId,
                        timestamp = System.currentTimeMillis(),
                        status = com.nexa.app.core.proto.AckStatus.ACK_DEVICE_DELIVERED
                    )
                )
                webSocketManager.sendPacket(ackPacket)
            }
            repo.r2RelayPacketSender = { peerNxId, payloadJson ->
                val myNxId = secureStorage.getActiveNxId() ?: "NX-ANONYMOUS"
                val contact = database.contactDao().getContact(peerNxId)
                val pubBytes = contact?.publicKeyHex?.takeIf { it.length == 64 }?.let { hexToBytes(it) }
                val env = doubleRatchetEngine.ratchetEncrypt(peerNxId, payloadJson.toByteArray(Charsets.UTF_8), pubBytes)
                val wirePacket = com.nexa.app.core.proto.NexaWirePacket(
                    packetId = java.util.UUID.randomUUID().toString(),
                    type = com.nexa.app.core.proto.PacketType.PACKET_MESSAGE,
                    senderNxId = myNxId,
                    recipientNxId = peerNxId,
                    timestamp = System.currentTimeMillis(),
                    message = env.toProtobufPayload()
                )
                webSocketManager.sendPacket(wirePacket)
            }
            universalTransportIngest.r2FallbackPayloadHandler = { senderNxId, payloadJson ->
                repo.handleIncomingR2FallbackPayload(payloadJson, senderNxId)
            }
        }

        // Start unified offline-to-online FIFO reconnect flush observer
        networkReconnectFlushObserver = com.nexa.app.core.network.NetworkReconnectFlushObserver(
            context = this,
            webSocketManager = webSocketManager,
            flushMessages = { chatRepository.drainOutboxQueue() },
            flushMediaTransfers = { (p2pTransferRepository as? P2PTransferRepositoryImpl)?.flushQueuedOfflineTransfers() ?: 0 },
            scheduleBackgroundFallback = { com.nexa.app.core.network.OutboxReconnectFlushWorker.schedule(this) }
        ).also { it.start() }

        // Initialize E2EE Audio & Video Call Manager
        callManager = com.nexa.app.core.calling.CallManager(
            context = this,
            webSocketManager = webSocketManager,
            webRtcClient = webRtcClient,
            keystoreManager = keystoreManager,
            secureStorage = secureStorage,
            contactDao = database.contactDao(),
            ratchetDao = database.ratchetDao(),
            soundManager = soundManager,
            callDao = database.callDao()
        )

        // 11. Initialize Quarantine Sandbox, Swarm Coordinator & Secure File Transfer Repository
        quarantineSandbox = QuarantineSandbox(this)
        swarmSignalingClient = SwarmSignalingClient()
        swarmCoordinator = P2PSwarmCoordinator(
            signalingClient = swarmSignalingClient,
            swarmCacheDao = database.swarmCacheDao()
        )
        secureFileTransferRepository = SecureFileTransferRepositoryImpl(
            context = this,
            swarmCacheDao = database.swarmCacheDao(),
            quarantineSandbox = quarantineSandbox,
            swarmCoordinator = swarmCoordinator,
            secureStorage = secureStorage
        )

        // 12. Multi-Transport E2EE Router
        val internetTransport = InternetTransport(webSocketManager)
        val smsTransport = SmsTransport(dataSmsSender)
        val meshTransport = MeshTransport(dtnRepository)
        transportRouter = TransportRouter(
            internetTransport = internetTransport,
            smsTransport = smsTransport,
            meshTransport = meshTransport
        )

        secureMessageRepository = SecureMessageRepositoryImpl(
            messageDao = database.messageDao(),
            chatDao = database.chatDao(),
            doubleRatchetEngine = doubleRatchetEngine,
            transportRouter = transportRouter,
            secureStorage = secureStorage
        )

        val activeNxId = secureStorage.getActiveNxId()
        val sessionToken = secureStorage.getSessionToken()
        if (!activeNxId.isNullOrBlank()) {
            signalingClient.connect(activeNxId, sessionToken)
            swarmSignalingClient.connect(activeNxId, sessionToken)
        }

        // 12. Initialize Zero-Knowledge Google Drive Backup Subsystem
        backupPrefs = com.nexa.app.data.local.preferences.BackupPrefs(this)
        googleDriveAuthManager = com.nexa.app.data.drive.GoogleDriveAuthManager(this)
        backupCryptoEngine = com.nexa.app.core.backup.BackupCryptoEngine(this)
        driveAppDataService = com.nexa.app.data.drive.DriveAppDataService(googleDriveAuthManager)
        driveResumableUploader = com.nexa.app.data.drive.DriveResumableUploader()
        driveBackupRepository = com.nexa.app.data.repository.DriveBackupRepositoryImpl(
            context = this,
            database = database,
            backupCryptoEngine = backupCryptoEngine,
            driveService = driveAppDataService,
            resumableUploader = driveResumableUploader,
            backupPrefs = backupPrefs,
            secureStorage = secureStorage,
            authManager = googleDriveAuthManager
        )

        if (backupPrefs.autoBackupEnabled) {
            try {
                com.nexa.app.data.worker.ScheduledBackupWorker.scheduleNightlyBackup(this)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to schedule nightly backup worker", e)
            }
        }

        // 13. Initialize Contact Discovery & Anti-Spam Handshake Subsystem
        handshakeApi = com.nexa.app.data.remote.api.HandshakeApiImpl()
        activityNotificationRepository = com.nexa.app.data.repository.ActivityNotificationRepositoryImpl(
            dao = database.activityNotificationDao()
        )
        contactRepository = com.nexa.app.data.repository.ContactRepositoryImpl(
            context = this,
            contactDao = database.contactDao(),
            chatDao = database.chatDao(),
            handshakeApi = handshakeApi,
            secureStorage = secureStorage,
            keystoreManager = keystoreManager,
            doubleRatchetEngine = doubleRatchetEngine,
            userDao = database.userDao(),
            notificationDispatcher = notificationDispatcher,
            activityNotificationRepository = activityNotificationRepository
        )
        (chatRepository as? com.nexa.app.data.repository.ChatRepositoryImpl)?.peerKeyRefresher = { peerNxId ->
            contactRepository.refreshPeerPublicKey(peerNxId)
        }
        followRepository = com.nexa.app.data.repository.FollowRepositoryImpl(
            followDao = database.followDao(),
            secureStorage = secureStorage,
            chatPrivacyPrefs = chatPrivacyPrefs,
            activityNotificationDao = database.activityNotificationDao()
        )
        unifiedConnectionRequestManager = com.nexa.app.domain.manager.UnifiedConnectionRequestManager(
            contactRepository = contactRepository,
            followRepository = followRepository,
            activityNotificationRepository = activityNotificationRepository,
            ioDispatcher = Dispatchers.IO,
            chatRepository = chatRepository
        )
        (contactRepository as? com.nexa.app.data.repository.ContactRepositoryImpl)?.onConnectionAcceptedEvent = { peerNxId, peerName, isSelfAccepting ->
            unifiedConnectionRequestManager.recordAcceptedEvent(
                peerNxId = peerNxId,
                peerDisplayName = peerName,
                isSelfAccepting = isSelfAccepting
            )
        }
        (contactRepository as? com.nexa.app.data.repository.ContactRepositoryImpl)?.onPeerAcceptedDrainOutbox = {
            chatRepository.drainOutboxQueue()
        }
        unfollowResetManager = com.nexa.app.data.repository.UnfollowResetManager(
            purgeDao = database.unfollowPurgeDao(),
            followRepository = followRepository,
            clearChatUseCase = com.nexa.app.domain.usecase.ClearChatUseCase(
                purgeDao = database.unfollowPurgeDao(),
                chatDao = null
            )
        )
        statusRepository = com.nexa.app.data.repository.StatusRepositoryImpl(
            statusUpdateDao = database.statusUpdateDao(),
            statusViewDao = database.statusViewDao(),
            userDao = database.userDao(),
            contactDao = database.contactDao(),
            followDao = database.followDao(),
            statusVaultManager = status24hVaultManager
        )
        groupApiService = com.nexa.app.data.remote.api.GroupApiServiceImpl()
        // Group read watermarks: receivers report their high-watermark so senders see X/N counts.
        (chatRepository as? ChatRepositoryImpl)?.groupApiService = groupApiService
        groupSyncRepository = com.nexa.app.data.repository.GroupSyncRepository(
            groupApiService = groupApiService,
            chatDao = database.chatDao(),
            chatMemberDao = database.chatMemberDao(),
            contactDao = database.contactDao(),
            userDao = database.userDao(),
            messageDao = database.messageDao(),
            secureStorage = secureStorage,
            activityNotificationRepository = activityNotificationRepository,
            groupPowerStore = groupPowerStore,
            groupInviteRequestStore = groupInviteRequestStore
        )

        // Single-upload group media: register the R2 object once so the backend can enforce the
        // 20-day TTL and delete it after the last active member has downloaded it.
        (p2pTransferRepository as? com.nexa.app.data.repository.P2PTransferRepositoryImpl)?.apply {
            groupMediaRegistrar = { groupId, objectId, sha256, category, sentAt ->
                groupSyncRepository.registerGroupMediaRemote(
                    groupId = groupId,
                    objectId = objectId,
                    sha256 = sha256,
                    mediaCategory = com.nexa.app.core.group.GroupMediaCategory.fromWire(category),
                    sentAt = sentAt
                )
            }
            groupMediaDownloadConfirmer = { groupId, objectId ->
                groupSyncRepository.confirmGroupMediaDownloadRemote(groupId, objectId)
            }
            // Scenario 35: a blocked peer is never used as a group P2P seeder.
            isPeerBlocked = { nxId -> contactRepository.isUserBlocked(nxId) }
            // Scenario 3: after the 20-day buffer, pull from any online member that already has it.
            groupMediaSeederLookup = { groupId, transferId ->
                groupSyncRepository
                    .resolveGroupMediaSeeders(groupId = groupId, transferId = transferId)
                    .getOrNull()
                    ?.seeders
                    .orEmpty()
            }
        }
        backgroundSyncManager = com.nexa.app.core.sync.NexaBackgroundSyncManager(
            secureStorage = secureStorage,
            webSocketManager = webSocketManager,
            chatRepository = chatRepository,
            universalTransportIngest = universalTransportIngest,
            contactRepository = contactRepository,
            extraSyncHook = { runCatching { groupSyncRepository.syncMyGroupsFromBackend() } }
        )
        networkReconnectFlushObserver?.onValidatedNetworkHook = { reason ->
            backgroundSyncManager.onValidatedNetworkAvailable(reason)
        }

        // Real-time WebSocket JSON event ingestion (connections + groups) & post-auth pull sync
        CoroutineScope(Dispatchers.IO).launch {
            webSocketManager.realtimeEvents.collect { evt ->
                runCatching {
                    when (evt.type) {
                        "CONNECTION_REQUEST_RECEIVED",
                        "PACKET_CONNECTION_REQUEST",
                        "CONNECTION_REQUEST_ACCEPTED",
                        "PACKET_CONNECTION_ACCEPTED",
                        "CONNECTION_REQUEST_REJECTED",
                        "CONNECTION_REQUEST_CANCELLED",
                        "PACKET_CONNECTION_CANCELLED",
                        "CONNECTION_ESTABLISHED" -> {
                            (contactRepository as? com.nexa.app.data.repository.ContactRepositoryImpl)
                                ?.handleRealtimeConnectionEvent(evt.type, evt.payloadJson)
                        }
                        "GROUP_CREATED", "ADDED_TO_GROUP", "GROUP_UPDATED",
                        "GROUP_MEMBER_REMOVED", "GROUP_MEMBER_LEFT", "GROUP_LEFT",
                        "GROUP_MEMBERS_APPROVED", "GROUP_ROLE_CHANGED",
                        "GROUP_INVITE_REQUEST", "GROUP_PERSONA_UPDATED" -> {
                            groupSyncRepository.handleRealtimeEvent(evt.type, evt.payloadJson)
                        }
                        "PACKET_STATUS_VIEWED_ACK" -> {
                            val json = runCatching { org.json.JSONObject(evt.payloadJson) }.getOrNull()
                            val sid = json?.optString("status_id").orEmpty()
                            val viewer = json?.optString("viewer_nx_id").orEmpty()
                            if (sid.isNotBlank() && viewer.isNotBlank()) {
                                statusRepository.recordPeerStatusView(sid, viewer)
                            }
                        }
                        "PACKET_STATUS_REVOKE" -> {
                            val json = runCatching { org.json.JSONObject(evt.payloadJson) }.getOrNull()
                            val sid = json?.optString("status_id").orEmpty()
                            val gid = json?.optString("group_id").orEmpty()
                            if (sid.isNotBlank()) {
                                statusRepository.deleteStatus(sid)
                                if (gid.isNotBlank()) {
                                    com.nexa.app.core.group.GroupStatusManager.getInstance()
                                        .revokeGroupStatus(gid, sid, "", isAdmin = true)
                                }
                            }
                        }
                        "FOLLOW_CREATED",
                        "FOLLOW_REQUEST_RECEIVED",
                        "FOLLOW_REQUEST_ACCEPTED",
                        "FOLLOW_REMOVED" -> {
                            followRepository.handleRealtimeFollowEvent(evt.type, evt.payloadJson)
                        }
                        "ERR_CONNECTION_PENDING" -> {
                            val json = runCatching { org.json.JSONObject(evt.payloadJson) }.getOrNull()
                            val packetId = json?.optString("packet_id").orEmpty()
                            val recipientNxId = json?.optString("recipient_nx_id").orEmpty()
                            (chatRepository as? com.nexa.app.data.repository.ChatRepositoryImpl)
                                ?.handleConnectionPendingRejection(packetId, recipientNxId)
                        }
                        "PACKET_PRESENCE_UPDATE" -> {
                            val json = runCatching { org.json.JSONObject(evt.payloadJson) }.getOrNull()
                            val peerNxId = json?.optString("nx_id").orEmpty()
                            if (peerNxId.isNotBlank()) {
                                val statusStr = json?.optString("status").orEmpty()
                                val isHidden = statusStr.equals("HIDDEN", ignoreCase = true)
                                val isOnline = !isHidden && (json?.optBoolean("is_online", false) == true || statusStr.equals("ONLINE", ignoreCase = true))
                                val offlineMode = com.nexa.app.core.presence.OfflineStatusMode.fromWireValue(json?.optInt("offline_mode", 0) ?: 0)
                                val hasLastSeenMs = json?.has("last_seen_ms") == true
                                val ts = when {
                                    isHidden -> 0L
                                    hasLastSeenMs -> json?.optLong("last_seen_ms", 0L) ?: 0L
                                    isOnline -> System.currentTimeMillis()
                                    else -> 0L
                                }
                                com.nexa.app.core.presence.DefaultPresenceRepository.getInstance().updatePeerPresence(
                                    peerNxId = peerNxId,
                                    isOnline = isOnline,
                                    offlineMode = offlineMode,
                                    showOnlineStatus = !isHidden,
                                    timestamp = ts
                                )
                                (chatRepository as? com.nexa.app.data.repository.ChatRepositoryImpl)
                                    ?.notifyPresenceUpdate(peerNxId, isOnline)
                            }
                        }
                    }
                }.onFailure { err ->
                    Log.w(TAG, "Error handling realtime event ${evt.type}: ${err.message}")
                }
            }
        }
        webSocketManager.addOnAuthenticatedListener {
            CoroutineScope(Dispatchers.IO).launch {
                runCatching {
                    val myNxId = secureStorage.getActiveNxId() ?: database.userDao().getLocalProfile()?.nxId
                    if (!myNxId.isNullOrBlank()) {
                        val signKeys = keystoreManager.getOrCreateIdentityKeyPair(secureStorage)
                        val dhKeys = keystoreManager.getOrCreateDhIdentityKeyPair(secureStorage)
                        val spkSigHex = keystoreManager.withDecryptedPrivateKey(signKeys) { signPriv ->
                            com.nexa.app.core.crypto.Ed25519Signer.sign(
                                hexToBytes(dhKeys.publicKeyHex),
                                signPriv
                            ).joinToString("") { "%02x".format(it) }
                        }
                        handshakeApi.registerPrekeyBundle(
                            com.nexa.app.core.crypto.PrekeyBundle(
                                nxId = myNxId,
                                deviceId = secureStorage.getOrCreateDeviceId(),
                                identityKeyHex = dhKeys.publicKeyHex,
                                signingKeyHex = signKeys.publicKeyHex,
                                signedPrekeyHex = dhKeys.publicKeyHex,
                                signedPrekeySignatureHex = spkSigHex
                            )
                        )
                    }
                }
                runCatching { unifiedConnectionRequestManager.flushOfflineQueue() }
                runCatching { contactRepository.syncPendingRequests() }
                runCatching { groupSyncRepository.syncMyGroupsFromBackend() }
                runCatching { followRepository.syncMyFollowGraph() }
                runCatching { followRepository.syncMyFollowPolicy() }
                runCatching { backgroundSyncManager.syncNow("ws_authenticated") }
            }
        }

        try {
            com.nexa.app.data.remote.worker.RequestSyncWorker.schedulePeriodicSync(this)
            com.nexa.app.core.sync.NexaMailboxSyncWorker.schedulePeriodicSync(this)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to schedule sync workers", e)
        }

        // 14. Initialize Instant Cryptographic QR Contact Exchange & Day-0 Handshake Subsystem
        googleCodeScannerEngine = com.nexa.app.data.remote.scanner.GoogleCodeScannerEngine(this)
        qrSyncApi = com.nexa.app.data.remote.api.QrSyncApiImpl()
        qrHandshakeRepository = com.nexa.app.data.repository.QrHandshakeRepositoryImpl(
            context = this,
            contactDao = database.contactDao(),
            secureStorage = secureStorage,
            keystoreManager = keystoreManager,
            doubleRatchetEngine = doubleRatchetEngine,
            dtnRepository = dtnRepository,
            qrSyncApi = qrSyncApi,
            networkMonitor = networkMonitor
        )

        // 15. Initialize Hardware-Accelerated Video Compression & Perceptual Optimization Subsystem
        videoCompressionEngine = com.nexa.app.core.media.VideoCompressionEngine(this)
        mediaPrefs = com.nexa.app.data.local.preferences.MediaPrefs(this)
        mediaAutoReceivePrefs = com.nexa.app.data.local.preferences.MediaAutoReceivePreferences(this)
        storageAndDataPrefs = com.nexa.app.data.local.preferences.StorageAndDataPreferences(this)
        callManager.audioBitrateProvider = {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
            val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
            val isCellular = caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) == true
            val isRoaming = caps != null && !caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)
            storageAndDataPrefs.resolveCurrentOpusBitrate(isCellular = isCellular, isRoaming = isRoaming)
        }
        mediaProcessingRepository = com.nexa.app.data.repository.MediaProcessingRepositoryImpl(
            context = this,
            compressionEngine = videoCompressionEngine
        )

        // 16. Initialize Dual-Gate Client-Side Malware Scanning & Isolated Quarantine Subsystem
        threatBloomFilter = com.nexa.app.core.security.ThreatBloomFilter()
        yaraNativeBridge = com.nexa.app.core.security.YaraNativeBridge()
        dualScanEngine = com.nexa.app.core.security.DualScanEngine(
            context = this,
            bloomFilter = threatBloomFilter,
            yaraScanner = yaraNativeBridge
        )
        quarantineSandboxSink = com.nexa.app.data.remote.transfer.QuarantineSandboxSink(
            context = this,
            dualScanEngine = dualScanEngine
        )
        securityScannerRepository = com.nexa.app.data.repository.SecurityScannerRepositoryImpl(
            context = this,
            dualScanEngine = dualScanEngine,
            sandboxSink = quarantineSandboxSink,
            quarantineDao = database.quarantineDao()
        )
        nexaSecurityEngine = com.nexa.app.core.security.NexaSecurityEngine(this)
        try {
            com.nexa.app.data.remote.security.RuleSyncWorker.scheduleWeeklySync(this)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to schedule rule sync worker", e)
        }

        // 17. Initialize 50k-Scale Resilient P2P Transfer & Hardened MANET/DTN Mesh Subsystems
        memoryBufferPool = com.nexa.app.core.hardware.MemoryBufferPool()
        thermalThrottlingMonitor = com.nexa.app.core.hardware.ThermalThrottlingMonitor(this)
        chunkCipherEngine = com.nexa.app.core.crypto.ChunkCipherEngine()
        lanDiscoveryBridge = com.nexa.app.core.webrtc.LanDiscoveryBridge(this)
        robustTransferRepository = com.nexa.app.data.repository.RobustTransferRepositoryImpl(
            context = this,
            transferDao = database.transferSessionDao(),
            bufferPool = memoryBufferPool,
            thermalMonitor = thermalThrottlingMonitor,
            cipherEngine = chunkCipherEngine,
            lanDiscoveryBridge = lanDiscoveryBridge
        )

        lqiDecayEngine = com.nexa.app.core.mesh.engine.LqiDecayEngine()
        compositeMetricEngine = com.nexa.app.core.mesh.engine.CompositeMetricEngine(localPeerId = activeNxId ?: "ME")
        backpressureController = com.nexa.app.core.mesh.engine.BackpressureController()
        bloomDuplicateFilter = com.nexa.app.core.mesh.engine.BloomDuplicateFilter()
        custodyTransferManager = com.nexa.app.core.mesh.dtn.CustodyTransferManager(database.meshOutboxDao())

        try {
            com.nexa.app.data.worker.OrphanCleanupWorker.schedulePeriodicCleanup(this)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to schedule orphan cleanup worker", e)
        }
        try {
            com.nexa.app.data.worker.DtnOpportunisticDumpWorker.scheduleOpportunisticDump(this)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to schedule DTN opportunistic dump worker", e)
        }

        // 17b. Initialize Birthday +1 Age Auto-Increment Engine, Midnight Rollover Receiver & Daily Worker
        birthdayAgeSyncManager = com.nexa.app.core.identity.BirthdayAgeSyncManager(
            userDao = database.userDao(),
            authRepository = authRepository,
            pendingSyncStore = com.nexa.app.core.identity.SecurePrefsPendingAgeSyncStore(secureStorage)
        )
        try {
            com.nexa.app.data.worker.BirthdayAgeSyncWorker.scheduleDailySync(this)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to schedule daily birthday age sync worker", e)
        }
        try {
            val dateFilter = android.content.IntentFilter().apply {
                addAction(android.content.Intent.ACTION_DATE_CHANGED)
                addAction(android.content.Intent.ACTION_TIMEZONE_CHANGED)
                addAction(android.content.Intent.ACTION_TIME_CHANGED)
            }
            val dateReceiver = object : android.content.BroadcastReceiver() {
                override fun onReceive(ctx: android.content.Context?, intent: android.content.Intent?) {
                    CoroutineScope(Dispatchers.IO).launch {
                        runCatching { birthdayAgeSyncManager.verifyAndSyncAgeIfBirthday() }
                    }
                }
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(dateReceiver, dateFilter, android.content.Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(dateReceiver, dateFilter)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register birthday rollover receiver", e)
        }
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { birthdayAgeSyncManager.verifyAndSyncAgeIfBirthday() }
        }

        // 18. Initialize Privacy-First Push Notification Subsystem
        dynamicIslandMediaRepository = com.nexa.app.core.media.DynamicIslandMediaRepository(
            context = this
        )

        pushManager = com.nexa.app.data.remote.push.NexaPushManager(
            context = this,
            authApiService = apiService,
            secureStorage = secureStorage
        )

        instance = this

        // Keep WebSocket & offline mailbox sync alive across backgrounding & Recents transitions
        var startedActivityCount = 0
        registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: android.app.Activity, savedInstanceState: android.os.Bundle?) {}
            override fun onActivityStarted(activity: android.app.Activity) {
                if (startedActivityCount == 0) {
                    if (!secureStorage.getActiveNxId().isNullOrBlank()) {
                        runCatching { chatRepository.startConnection() }
                        backgroundSyncManager.onAppForegrounded()
                        runCatching {
                            startService(android.content.Intent(this@NexaApplication, com.nexa.app.core.sync.NexaSyncService::class.java))
                        }
                    }
                }
                startedActivityCount++
            }
            override fun onActivityResumed(activity: android.app.Activity) {}
            override fun onActivityPaused(activity: android.app.Activity) {}
            override fun onActivityStopped(activity: android.app.Activity) {
                startedActivityCount = (startedActivityCount - 1).coerceAtLeast(0)
            }
            override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: android.os.Bundle) {}
            override fun onActivityDestroyed(activity: android.app.Activity) {}
        })

        if (!activeNxId.isNullOrBlank()) {
            runCatching { chatRepository.startConnection() }
            runCatching {
                startService(android.content.Intent(this, com.nexa.app.core.sync.NexaSyncService::class.java))
            }
            backgroundSyncManager.onAppForegrounded()
        }

        // Apply Nearby Discovery opt-in across process restarts. Discovery stays OFF by default.
        if (nearbyMeshPrefs.state.value.nearbyDiscoveryEnabled) {
            try {
                dtnRepository.startMesh()
            } catch (e: Exception) {
                Log.w(TAG, "Failed to restore Nearby Mesh", e)
            }
        }

        // 19. Seed Development Demo Conversations if debug or auth bypass is enabled
        CoroutineScope(Dispatchers.IO).launch {
            try {
                com.nexa.app.core.demo.DemoDataSeeder.seedDemoConversations(database)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to seed demo conversations", e)
            }
        }
    }

    private fun bytesToHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    private fun hexToBytes(hex: String): ByteArray {
        val len = hex.length
        val data = ByteArray(len / 2)
        var i = 0
        while (i < len) {
            data[i / 2] = ((Character.digit(hex[i], 16) shl 4) + Character.digit(hex[i + 1], 16)).toByte()
            i += 2
        }
        return data
    }

    companion object {
        private const val TAG = "NexaApplication"
        lateinit var instance: NexaApplication
            private set
    }
}
