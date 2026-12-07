package com.nexa.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.google.crypto.tink.subtle.X25519
import com.nexa.app.core.crypto.DoubleRatchetEngine
import com.nexa.app.core.crypto.Ed25519Signer
import com.nexa.app.core.dtn.DtnBloomFilter
import com.nexa.app.core.dtn.DtnConstants
import com.nexa.app.core.dtn.DtnEnvelope
import com.nexa.app.core.media.BlindMediaVaultEngine
import com.nexa.app.core.media.MediaRoutingCoordinator
import com.nexa.app.core.media.MediaTransferResult
import com.nexa.app.core.ordering.ChatOutboxQueueManager
import com.nexa.app.core.proto.AckStatus
import com.nexa.app.core.proto.DeliveryAckPayload
import com.nexa.app.core.proto.NexaWirePacket
import com.nexa.app.core.proto.PacketType
import com.nexa.app.core.security.LocalMediaSandboxManager
import com.nexa.app.core.security.OnDeviceMediaSecurityScanner
import com.nexa.app.core.security.QuarantineVaultManager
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
import com.nexa.app.core.sms.nx1.SmsSegmentCalculator
import com.nexa.app.core.transport.NexaUniversalTransportIngest
import com.nexa.app.core.transport.TransportMedium
import com.nexa.app.data.local.dao.ChatDao
import com.nexa.app.data.local.dao.FileTransferDao
import com.nexa.app.data.local.dao.MessageDao
import com.nexa.app.data.local.dao.RatchetDao
import com.nexa.app.data.local.dao.SequenceOrderingDao
import com.nexa.app.data.local.dao.UserDao
import com.nexa.app.data.local.entity.ChatEntity
import com.nexa.app.data.local.entity.ConversationSequenceEntity
import com.nexa.app.data.local.entity.MessageEntity
import com.nexa.app.data.local.entity.RatchetStateEntity
import com.nexa.app.data.local.entity.ReorderBufferEntity
import com.nexa.app.data.local.entity.SkippedKeyEntity
import com.nexa.app.data.local.entity.TransferEntity
import com.nexa.app.data.local.entity.UserEntity
import com.nexa.app.data.remote.media.PurgeAckResponse
import com.nexa.app.data.remote.media.R2FallbackUploadResult
import com.nexa.app.data.remote.media.R2MediaFallbackService
import com.nexa.app.data.remote.media.UploadTicketResponse
import com.nexa.app.data.remote.signaling.SignalingClient
import com.nexa.app.data.remote.signaling.SignalingMessage
import com.nexa.app.data.repository.P2PTransferRepositoryImpl
import com.nexa.app.data.transport.InternetTransport
import com.nexa.app.data.transport.MediaAttachmentKind
import com.nexa.app.data.transport.MeshTransport
import com.nexa.app.data.transport.OutboundRoute
import com.nexa.app.data.transport.SmsTransport
import com.nexa.app.data.transport.TransportRouter
import com.nexa.app.domain.model.MessageStatus
import com.nexa.app.domain.model.TransferStage
import com.nexa.app.domain.model.TransportType
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.KeyGenerator

/**
 * End-to-End Audit Verification Suite covering:
 * 1. Files & Media strictly Internet-only (never routed over SMS or Nearby Mesh), plus offline queueing.
 * 2. WebRTC P2P ICE 4.5s circuit breaker -> Cloudflare R2 client-side AES-256-GCM blind upload
 *    -> Double Ratchet E2EE metadata relay -> Receiver download, SHA-256 verify, 2nd sandbox scan, & purge ACK.
 * 3. Internet E2EE Double Ratchet messaging + 4-state tick progression (Clock -> Single -> Double -> Blue).
 * 4. Carrier SMS E2EE (`NX1:` compact authenticated cipher + GSM-7 segment calculation + multipart reassembly).
 * 5. Nearby Mesh DTN E2EE (`NXDT` v1 Ed25519-signed multi-hop envelope + 64-byte Bloom deduplication + E2EE ingest).
 */
class TransportAndE2eeEndToEndAuditTests {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // =========================================================================
    // 1. Files & Media: Strictly Internet-Only Policy (No SMS / No Mesh)
    // =========================================================================

    @Test
    fun filesAndMedia_neverRouteOverSmsOrMesh_andWaitOfflineUntilInternetRestored() = runBlocking {
        // Explicit policy check across all media attachment kinds
        for (kind in MediaAttachmentKind.entries) {
            val fromSms = TransportRouter.enforceFileMediaInternetOnly(OutboundRoute.DATA_SMS, kind)
            assertEquals("Kind $kind must override DATA_SMS -> INTERNET", OutboundRoute.INTERNET, fromSms.effectiveRoute)
            assertEquals(OutboundRoute.DATA_SMS, fromSms.overriddenFrom)

            val fromMesh = TransportRouter.enforceFileMediaInternetOnly(OutboundRoute.BLE_MESH, kind)
            assertEquals("Kind $kind must override BLE_MESH -> INTERNET", OutboundRoute.INTERNET, fromMesh.effectiveRoute)
            assertEquals(OutboundRoute.BLE_MESH, fromMesh.overriddenFrom)

            val fromInternet = TransportRouter.enforceFileMediaInternetOnly(OutboundRoute.INTERNET, kind)
            assertEquals(OutboundRoute.INTERNET, fromInternet.effectiveRoute)
            assertNull(fromInternet.overriddenFrom)
        }

        // Repository check: offline transfer stays QUEUED_OFFLINE even if Internet transport is down
        val senderFiles = tempFolder.newFolder("sender_files")
        val senderCache = tempFolder.newFolder("sender_cache")
        val dao = InMemoryFileTransferDao()
        val outbox = ChatOutboxQueueManager(sequenceOrderingDao = InMemorySeqDao())
        val sentSignaling = CopyOnWriteArrayList<SignalingMessage>()
        var internetTransportUp = false
        var peerOnline = false

        val repo = buildTestTransferRepo(
            filesDir = senderFiles,
            cacheDir = senderCache,
            nxId = "NX-ALICE",
            dao = dao,
            outbox = outbox,
            r2Service = null,
            isPeerOnline = { peerOnline },
            isTransportConnected = { internetTransportUp },
            signalingSender = { msg ->
                sentSignaling.add(msg)
                internetTransportUp
            }
        )

        val galleryDir = tempFolder.newFolder("gallery_src")
        val photoFile = File(galleryDir, "audit_photo.jpg").apply {
            writeBytes(buildValidJpegBytes())
        }

        val queuedRes = repo.initiateTransferFromFile(
            conversationId = "NX-ALICE_NX-VIKRAM",
            recipientNxId = "NX-VIKRAM",
            sourceFile = photoFile,
            fileName = "audit_photo.jpg"
        )
        assertTrue(queuedRes.isSuccess)
        val transferId = queuedRes.getOrThrow()

        // While Internet is OFF (even if user selected Mesh/SMS in UI), 0 transfers flush
        assertEquals(0, repo.flushQueuedOfflineTransfers())
        assertEquals(0, sentSignaling.size)
        assertEquals("QUEUED_OFFLINE", dao.getTransferById(transferId)?.status)

        // When Internet + Peer come back online, flushQueuedOfflineTransfers dispatches over Internet signaling
        internetTransportUp = true
        peerOnline = true
        val flushed = repo.flushQueuedOfflineTransfers()
        assertEquals(1, flushed)
        assertEquals(1, sentSignaling.count { it is SignalingMessage.OfferTransfer })
        assertEquals("SENT", dao.getTransferById(transferId)?.status)
    }

    // =========================================================================
    // 2. WebRTC ICE 4.5s Circuit Breaker -> Cloudflare R2 Encrypted Fallback
    // =========================================================================

    @Test
    fun webrtcIceTimeout_tripsCircuitBreaker_uploadsEncryptedR2Blob_andReceiverDecryptsScansAndPurges() = runBlocking {
        val r2VaultDir = tempFolder.newFolder("mock_r2_bucket")
        val purgedKeys = CopyOnWriteArrayList<String>()
        val fakeR2 = MockInMemoryR2Service(r2VaultDir, purgedKeys)

        val aliceFiles = tempFolder.newFolder("alice_files")
        val aliceCache = tempFolder.newFolder("alice_cache")
        val vikramFiles = tempFolder.newFolder("vikram_files")
        val vikramCache = tempFolder.newFolder("vikram_cache")

        val aliceDao = InMemoryFileTransferDao()
        val vikramDao = InMemoryFileTransferDao()

        val aliceDhPriv = X25519.generatePrivateKey()
        val aliceDhPub = X25519.publicFromPrivate(aliceDhPriv)
        val vikramDhPriv = X25519.generatePrivateKey()
        val vikramDhPub = X25519.publicFromPrivate(vikramDhPriv)

        val aliceRatchet = DoubleRatchetEngine(InMemoryRatchetDao()) { aliceDhPriv to aliceDhPub }
        val vikramRatchet = DoubleRatchetEngine(InMemoryRatchetDao()) { vikramDhPriv to vikramDhPub }

        val vikramDeliveredAcks = CopyOnWriteArrayList<Pair<Long, String>>()
        val vikramRepo = buildTestTransferRepo(
            filesDir = vikramFiles,
            cacheDir = vikramCache,
            nxId = "NX-VIKRAM",
            dao = vikramDao,
            outbox = ChatOutboxQueueManager(InMemorySeqDao()),
            r2Service = fakeR2,
            isPeerOnline = { true },
            isTransportConnected = { true },
            signalingSender = { true }
        ).apply {
            sessionTokenProvider = { "vikram-jwt-token" }
            deliveryAckSender = { transferId, peerNxId ->
                vikramDeliveredAcks.add(transferId to peerNxId)
                true
            }
        }

        val vikramIngest = NexaUniversalTransportIngest(
            messageDao = InMemoryMessageDao(),
            chatDao = InMemoryChatDao(),
            userDao = InMemoryUserDao(
                UserEntity(
                    nxId = "NX-VIKRAM",
                    fullName = "Vikram",
                    phoneNumber = "+910002",
                    age = null,
                    gender = null,
                    bio = null,
                    publicKeyHex = "pub_v",
                    isVerified = true
                )
            ),
            contactDao = null,
            doubleRatchetEngine = vikramRatchet
        ).apply {
            r2FallbackPayloadHandler = { senderNxId, payloadJson ->
                vikramRepo.handleIncomingR2FallbackPayload(payloadJson, senderNxId)
            }
        }

        val relayedWirePackets = CopyOnWriteArrayList<NexaWirePacket>()
        val aliceRepo = buildTestTransferRepo(
            filesDir = aliceFiles,
            cacheDir = aliceCache,
            nxId = "NX-ALICE",
            dao = aliceDao,
            outbox = ChatOutboxQueueManager(InMemorySeqDao()),
            r2Service = fakeR2,
            isPeerOnline = { false },
            isTransportConnected = { true },
            signalingSender = { true }
        ).apply {
            sessionTokenProvider = { "alice-jwt-token" }
            r2RelayPacketSender = { recipientNxId, payloadJson ->
                val env = aliceRatchet.ratchetEncrypt(
                    recipientNxId,
                    payloadJson.toByteArray(StandardCharsets.UTF_8),
                    vikramDhPub
                )
                val packet = NexaWirePacket(
                    packetId = UUID.randomUUID().toString(),
                    type = PacketType.PACKET_MESSAGE,
                    senderNxId = "NX-ALICE",
                    recipientNxId = recipientNxId,
                    timestamp = System.currentTimeMillis(),
                    message = env.toProtobufPayload(clientSeq = 7L)
                )
                relayedWirePackets.add(packet)
                vikramIngest.ingestWirePacket(packet, TransportMedium.INTERNET_WS)
            }
        }

        // Source clean JPEG inside temp dir
        val jpegBytes = buildValidJpegBytes()
        val srcFile = File(tempFolder.newFolder("src_media"), "secret_scan.jpg").apply {
            writeBytes(jpegBytes)
        }
        val sha256 = sha256Hex(srcFile)

        // Simulate WebRTC P2P ICE gathering hang hitting circuit breaker -> automatic R2 fallback
        val circuitResult = MediaRoutingCoordinator.executeWithIceCircuitBreaker(
            sourceFile = srcFile,
            timeoutMs = 80L,
            onP2PAttempt = {
                delay(500L)
                1L
            },
            onR2Fallback = {
                val uploaded = aliceRepo.executeR2EncryptedFallback(
                    transferId = 7701L,
                    sourceFile = srcFile,
                    recipientNxId = "NX-VIKRAM",
                    conversationId = "NX-ALICE_NX-VIKRAM",
                    fileName = "secret_scan.jpg",
                    fileHash = sha256,
                    clientSeq = 7L,
                    prevMessageId = null,
                    caption = "Encrypted R2 Fallback Audit"
                ).getOrThrow()
                MediaTransferResult.BlindR2FallbackSuccess(
                    objectKey = uploaded.objectKey,
                    cipherHash = uploaded.cipherHash,
                    mediaKey = uploaded.mediaKey,
                    iv = uploaded.iv,
                    sizeBytes = uploaded.sizeBytes
                )
            }
        )

        assertTrue("Circuit breaker must return BlindR2FallbackSuccess", circuitResult is MediaTransferResult.BlindR2FallbackSuccess)
        val fallbackMeta = circuitResult as MediaTransferResult.BlindR2FallbackSuccess

        // Verify key/IV/objectKey stayed strictly inside E2EE Double Ratchet packet
        assertEquals(1, relayedWirePackets.size)
        val wireCiphertext = relayedWirePackets.first().message!!.ciphertext
        assertFalse(
            "Wire E2EE packet must not expose plain objectKey in cleartext",
            wireCiphertext.toString(StandardCharsets.UTF_8).contains(fallbackMeta.objectKey)
        )

        // Zero-wait async delivery: the recipient first gets a metadata-only card; 0 bytes downloaded.
        val vikramTransfer = vikramDao.getTransferById(7701L)
        assertNotNull("Receiver must persist incoming R2 transfer entity", vikramTransfer)
        assertEquals("OFFERED", vikramTransfer!!.status)
        assertEquals("AWAITING_DOWNLOAD", vikramTransfer.securityState)
        assertEquals("", vikramTransfer.localUri)

        // Recipient taps Download -> fetch + decrypt + SHA-256 verify + 2nd receiver sandbox scan.
        assertTrue("Recipient download must succeed", vikramRepo.acceptTransfer(7701L).isSuccess)
        val scanned = vikramDao.getTransferById(7701L)!!
        assertEquals("SCAN_PASSED", scanned.status)
        assertEquals("WAITING_FOR_USER_ACCEPTANCE", scanned.securityState)
        assertEquals("SAFE", scanned.scanResult)
        assertEquals(TransferStage.VERIFIED_COMPLETE.name, scanned.transferStage)
        assertNotNull(scanned.quarantinePath)
        assertTrue(File(scanned.quarantinePath!!).exists())
        assertTrue(File(scanned.quarantinePath!!).readBytes().contentEquals(jpegBytes))

        // Verify receiver emitted Delivery ACK & purged ephemeral R2 object (Zero Retention)
        assertEquals(listOf(7701L to "NX-ALICE"), vikramDeliveredAcks.toList())
        assertTrue("Receiver must send R2 Purge ACK", purgedKeys.contains(fallbackMeta.objectKey))
        assertFalse("R2 ciphertext blob must be deleted after Purge ACK", File(r2VaultDir, fallbackMeta.objectKey).exists())
    }

    // =========================================================================
    // 3. Internet E2EE Double Ratchet + 4-State Tick Progression
    // =========================================================================

    @Test
    fun internetE2ee_doubleRatchetAnd4StateAckProgression() = runBlocking {
        val aliceDhPriv = X25519.generatePrivateKey()
        val aliceDhPub = X25519.publicFromPrivate(aliceDhPriv)
        val bobDhPriv = X25519.generatePrivateKey()
        val bobDhPub = X25519.publicFromPrivate(bobDhPriv)

        val aliceRatchet = DoubleRatchetEngine(InMemoryRatchetDao()) { aliceDhPriv to aliceDhPub }
        val bobRatchet = DoubleRatchetEngine(InMemoryRatchetDao()) { bobDhPriv to bobDhPub }

        val aliceMsgDao = InMemoryMessageDao()
        val bobMsgDao = InMemoryMessageDao()
        val bobAckPackets = CopyOnWriteArrayList<NexaWirePacket>()

        val bobIngest = NexaUniversalTransportIngest(
            messageDao = bobMsgDao,
            chatDao = InMemoryChatDao(),
            userDao = InMemoryUserDao(
                UserEntity(
                    nxId = "NX-BOB",
                    fullName = "Bob",
                    phoneNumber = "+910002",
                    age = null,
                    gender = null,
                    bio = null,
                    publicKeyHex = "pub_b",
                    isVerified = true
                )
            ),
            contactDao = null,
            doubleRatchetEngine = bobRatchet,
            ackDispatcher = { ack, _ -> bobAckPackets.add(ack) }
        )

        val aliceIngest = NexaUniversalTransportIngest(
            messageDao = aliceMsgDao,
            chatDao = InMemoryChatDao(),
            userDao = InMemoryUserDao(
                UserEntity(
                    nxId = "NX-ALICE",
                    fullName = "Alice",
                    phoneNumber = "+910001",
                    age = null,
                    gender = null,
                    bio = null,
                    publicKeyHex = "pub_a",
                    isVerified = true
                )
            ),
            contactDao = null,
            doubleRatchetEngine = aliceRatchet
        )

        val packetId = UUID.randomUUID().toString()
        val convId = "NX-ALICE_NX-BOB"
        val secretText = "Zero-disk RAM relay E2EE audit message"

        // Stage 1: Offline/Pending (Clock)
        aliceMsgDao.insertMessage(
            MessageEntity(
                packetId = packetId,
                conversationId = convId,
                senderNxId = "NX-ALICE",
                recipientNxId = "NX-BOB",
                plainTextContent = secretText,
                status = MessageStatus.PENDING.name,
                timestamp = System.currentTimeMillis(),
                isOutgoing = true,
                transportType = TransportType.INTERNET.name,
                clientSeq = 1L
            )
        )
        assertEquals(MessageStatus.PENDING.name, aliceMsgDao.getMessageByPacketId(packetId)?.status)

        // Stage 2: Server relay accepted (Single Grey Tick)
        aliceMsgDao.updateMessageStatusMonotonic(packetId, MessageStatus.SENT.name, MessageStatus.monotonicRank(MessageStatus.SENT))
        assertEquals(MessageStatus.SENT.name, aliceMsgDao.getMessageByPacketId(packetId)?.status)

        // Dispatch real Double Ratchet ciphertext over WebSocket medium
        val envelope = aliceRatchet.ratchetEncrypt("NX-BOB", secretText.toByteArray(StandardCharsets.UTF_8), bobDhPub)
        assertFalse(envelope.ciphertext.toString(StandardCharsets.UTF_8).contains(secretText))

        val wirePacket = NexaWirePacket(
            packetId = packetId,
            type = PacketType.PACKET_MESSAGE,
            senderNxId = "NX-ALICE",
            recipientNxId = "NX-BOB",
            timestamp = System.currentTimeMillis(),
            message = envelope.toProtobufPayload(clientSeq = 1L)
        )
        assertTrue(bobIngest.ingestWirePacket(wirePacket, TransportMedium.INTERNET_WS))
        assertEquals(secretText, bobMsgDao.getMessageByPacketId(packetId)?.plainTextContent)
        assertEquals(1, bobAckPackets.size)

        // Stage 3: Recipient Device Delivery ACK (Double Grey Tick)
        assertTrue(aliceIngest.ingestWirePacket(bobAckPackets.first(), TransportMedium.INTERNET_WS))
        assertEquals(MessageStatus.DELIVERED.name, aliceMsgDao.getMessageByPacketId(packetId)?.status)

        // Stage 4: Recipient Read Receipt (Double Blue Tick) + monotonic downgrade protection
        val readAck = NexaWirePacket(
            packetId = UUID.randomUUID().toString(),
            type = PacketType.PACKET_ACK,
            senderNxId = "NX-BOB",
            recipientNxId = "NX-ALICE",
            timestamp = System.currentTimeMillis(),
            ack = DeliveryAckPayload(
                originalPacketId = packetId,
                recipientNxId = "NX-BOB",
                timestamp = System.currentTimeMillis(),
                status = AckStatus.ACK_DEVICE_READ
            )
        )
        assertTrue(aliceIngest.ingestWirePacket(readAck, TransportMedium.INTERNET_WS))
        assertEquals(MessageStatus.READ.name, aliceMsgDao.getMessageByPacketId(packetId)?.status)

        // Stale DELIVERED ACK cannot downgrade READ back to DELIVERED
        assertTrue(aliceIngest.ingestWirePacket(bobAckPackets.first(), TransportMedium.INTERNET_WS))
        assertEquals(MessageStatus.READ.name, aliceMsgDao.getMessageByPacketId(packetId)?.status)
    }

    // =========================================================================
    // 4. Carrier SMS E2EE (`NX1:`) Multipart Encode / Assemble / Decrypt
    // =========================================================================

    @Test
    fun carrierSmsE2ee_nx1EncryptsMultipartGsm7_assemblesOutOfOrder_andRejectsTamper() = runBlocking {
        val aliceNxId = "NX-ALICE-01"
        val bobNxId = "NX-BOB-02"
        val alicePriv = X25519.generatePrivateKey()
        val alicePub = X25519.publicFromPrivate(alicePriv)
        val bobPriv = X25519.generatePrivateKey()
        val bobPub = X25519.publicFromPrivate(bobPriv)

        val aliceShared = X25519.computeSharedSecret(alicePriv, bobPub)
        val bobShared = X25519.computeSharedSecret(bobPriv, alicePub)

        val aliceRoot = Nx1KeySchedule.deriveSessionRoot(aliceShared, aliceNxId, bobNxId, keyVersion = 1)
        val bobRoot = Nx1KeySchedule.deriveSessionRoot(bobShared, bobNxId, aliceNxId, keyVersion = 1)
        val aliceKeys = Nx1KeySchedule.deriveDirectionKeys(aliceRoot, aliceNxId, bobNxId, keyVersion = 1)
        val bobKeys = Nx1KeySchedule.deriveDirectionKeys(bobRoot, bobNxId, aliceNxId, keyVersion = 1)

        val longPlaintext = "Carrier SMS Offline Fallback E2EE Audit Payload — meeting at Sector 18 @ 18:30 IST! ".repeat(3)
        val messageId = Nx1Codec.newMessageId()
        val ciphertext = Nx1Cipher.encryptPart(
            keys = aliceKeys,
            counter = 1L,
            messageId = messageId,
            senderNxId = aliceNxId,
            recipientNxId = bobNxId,
            plaintext = longPlaintext.toByteArray(StandardCharsets.UTF_8)
        )

        // Split ciphertext into GSM-7 NX1 part tokens
        val maxCipherBytesPerPart = 90
        val chunks = ciphertext.toList().chunked(maxCipherBytesPerPart).map { it.toByteArray() }
        assertTrue("Multipart SMS must require >= 2 parts for audit", chunks.size >= 2)

        val tokens = chunks.mapIndexed { idx, partBytes ->
            val token = Nx1Codec.encodeMessage(
                Nx1MessagePacket(
                    messageId = messageId,
                    partIndex = idx,
                    totalParts = chunks.size,
                    payload = partBytes
                )
            )
            assertTrue("NX1 wire token must be GSM-7 ASCII", SmsSegmentCalculator.isGsm7(token))
            token
        }

        val receivedBody = tokens.joinToString(" ")
        val parsed = Nx1Codec.parseBody(receivedBody)
        assertEquals(chunks.size, parsed.size)

        val assembler = SmsMultipartAssembler(InMemorySmsInboundPartStore())
        var assembledBytes: ByteArray? = null
        val nowMs = System.currentTimeMillis()
        val reversedPackets = parsed.filterIsInstance<Nx1ParseResult.Message>().reversed()
        for ((step, item) in reversedPackets.withIndex()) {
            val outcome = assembler.accept(
                Nx1InboundPart(
                    messageId = item.packet.messageId,
                    senderNxId = aliceNxId,
                    partIndex = item.packet.partIndex,
                    totalParts = item.packet.totalParts,
                    payload = item.packet.payload,
                    receivedAt = nowMs + step
                ),
                now = nowMs + step
            )
            if (outcome.status == SmsAssemblyStatus.COMPLETE) {
                assembledBytes = outcome.assembled
            }
        }
        assertNotNull(assembledBytes)

        val decrypted = Nx1Cipher.decryptPart(
            keys = bobKeys,
            messageId = messageId,
            senderNxId = aliceNxId,
            recipientNxId = bobNxId,
            payload = assembledBytes!!
        )
        assertTrue("Expected Success decrypt result", decrypted is Nx1DecryptResult.Success)
        assertEquals(longPlaintext, (decrypted as Nx1DecryptResult.Success).plaintext.toString(StandardCharsets.UTF_8))

        // Flip 1 bit of ciphertext -> AEAD tag check MUST fail
        val tampered = assembledBytes.copyOf().apply { this[this.size - 1] = (this[this.size - 1].toInt() xor 0x01).toByte() }
        val tamperRes = Nx1Cipher.decryptPart(bobKeys, messageId, aliceNxId, bobNxId, tampered)
        assertTrue("Tampered NX1 SMS ciphertext must fail authentication", tamperRes is Nx1DecryptResult.Failure)
    }

    // =========================================================================
    // 5. Nearby Mesh DTN E2EE: Multi-Hop Ed25519 Envelope + Bloom Dedup
    // =========================================================================

    @Test
    fun nearbyMeshE2ee_multiHopSignedEnvelope_bloomFilterDedup_andDoubleRatchetIngest() = runBlocking {
        val aliceDhPriv = X25519.generatePrivateKey()
        val aliceDhPub = X25519.publicFromPrivate(aliceDhPriv)
        val bobDhPriv = X25519.generatePrivateKey()
        val bobDhPub = X25519.publicFromPrivate(bobDhPriv)

        val aliceRatchet = DoubleRatchetEngine(InMemoryRatchetDao()) { aliceDhPriv to aliceDhPub }
        val bobRatchet = DoubleRatchetEngine(InMemoryRatchetDao()) { bobDhPriv to bobDhPub }
        val bobMsgDao = InMemoryMessageDao()

        val bobIngest = NexaUniversalTransportIngest(
            messageDao = bobMsgDao,
            chatDao = InMemoryChatDao(),
            userDao = InMemoryUserDao(
                UserEntity(
                    nxId = "NX-BOB",
                    fullName = "Bob",
                    phoneNumber = "+910002",
                    age = null,
                    gender = null,
                    bio = null,
                    publicKeyHex = "pub_b",
                    isVerified = true
                )
            ),
            contactDao = null,
            doubleRatchetEngine = bobRatchet
        )

        val packetId = UUID.randomUUID().toString()
        val meshSecret = "Offline Nearby Mesh Multi-Hop E2EE Delivery!"
        val ratchetEnv = aliceRatchet.ratchetEncrypt("NX-BOB", meshSecret.toByteArray(StandardCharsets.UTF_8), bobDhPub)
        val wireBytes = NexaWirePacket(
            packetId = packetId,
            type = PacketType.PACKET_MESSAGE,
            senderNxId = "NX-ALICE",
            recipientNxId = "NX-BOB",
            timestamp = System.currentTimeMillis(),
            message = ratchetEnv.toProtobufPayload(clientSeq = 11L)
        ).encode()

        // Sign DTN envelope with Alice's Ed25519 keypair (DEFAULT_HOP_LIMIT = 7)
        val aliceIdPriv = ByteArray(32) { 0x33.toByte() }
        val aliceIdPub = Ed25519Signer.derivePublicKey(aliceIdPriv)
        val blindToken = ByteArray(16) { 0x7F.toByte() }

        val originEnvelope = DtnEnvelope.createAuthenticated(
            blindToken = blindToken,
            encryptedPayload = wireBytes,
            senderPrivateKey = aliceIdPriv,
            senderPublicKey = aliceIdPub,
            hopLimit = DtnConstants.DEFAULT_HOP_LIMIT,
            ttlSeconds = DtnConstants.DEFAULT_TTL_SECONDS
        )
        assertTrue("Origin DTN envelope Ed25519 signature must verify", originEnvelope.verifySignature())
        assertEquals(DtnConstants.DEFAULT_HOP_LIMIT, originEnvelope.hopLimit)

        // Relay Node 1 receives serialized bytes, deduplicates via 64-byte Bloom filter, decrements hop
        val relayWire = originEnvelope.serialize()
        val relayParsed = DtnEnvelope.deserialize(relayWire)
        assertNotNull(relayParsed)
        assertTrue(relayParsed!!.verifySignature())

        val relayBloom = DtnBloomFilter()
        assertFalse(relayBloom.contains(relayParsed.envelopeIdHex))
        relayBloom.add(relayParsed.envelopeIdHex)
        assertTrue(relayBloom.contains(relayParsed.envelopeIdHex))

        val forwardedHop1 = relayParsed.withDecrementedHop()
        assertNotNull(forwardedHop1)
        assertEquals((DtnConstants.DEFAULT_HOP_LIMIT - 1).toByte(), forwardedHop1!!.hopLimit)
        assertEquals(1.toByte(), forwardedHop1.hopCount)
        assertTrue("Hop decrement must preserve canonical Ed25519 signature", forwardedHop1.verifySignature())

        // Relay Node 2 -> Target Recipient Bob
        val forwardedHop2 = forwardedHop1.withDecrementedHop()!!
        val bobReceived = DtnEnvelope.deserialize(forwardedHop2.serialize())!!
        assertTrue(bobReceived.verifySignature())

        // Decode inner wire packet and ingest via OFFLINE_MESH transport
        val recoveredPacket = NexaWirePacket.decode(bobReceived.encryptedPayload)
        assertTrue(bobIngest.ingestWirePacket(recoveredPacket, TransportMedium.OFFLINE_MESH))
        assertEquals(meshSecret, bobMsgDao.getMessageByPacketId(packetId)?.plainTextContent)

        // Tamper check on ciphertext breaks Ed25519 signature
        val forged = bobReceived.copy(
            encryptedPayload = bobReceived.encryptedPayload.copyOf().apply { this[0] = (this[0].toInt() xor 0xFF).toByte() }
        )
        assertFalse("Modified DTN ciphertext must fail Ed25519 verification", forged.verifySignature())
    }

    @Test
    fun onlineSenderWithOfflinePeerOrGroup_immediatelyExecutesEncryptedR2Fallback() = runBlocking {
        val r2VaultDir = tempFolder.newFolder("mock_r2_immediate")
        val purgedKeys = CopyOnWriteArrayList<String>()
        val fakeR2 = MockInMemoryR2Service(r2VaultDir, purgedKeys)

        val aliceFiles = tempFolder.newFolder("alice_imm_files")
        val aliceCache = tempFolder.newFolder("alice_imm_cache")
        val bobFiles = tempFolder.newFolder("bob_imm_files")
        val bobCache = tempFolder.newFolder("bob_imm_cache")

        val aliceDao = InMemoryFileTransferDao()
        val bobDao = InMemoryFileTransferDao()

        val aliceDhPriv = X25519.generatePrivateKey()
        val aliceDhPub = X25519.publicFromPrivate(aliceDhPriv)
        val bobDhPriv = X25519.generatePrivateKey()
        val bobDhPub = X25519.publicFromPrivate(bobDhPriv)

        val aliceRatchet = DoubleRatchetEngine(InMemoryRatchetDao()) { aliceDhPriv to aliceDhPub }
        val bobRatchet = DoubleRatchetEngine(InMemoryRatchetDao()) { bobDhPriv to bobDhPub }

        val bobRepo = buildTestTransferRepo(
            filesDir = bobFiles,
            cacheDir = bobCache,
            nxId = "NX-BOB",
            dao = bobDao,
            outbox = ChatOutboxQueueManager(InMemorySeqDao()),
            r2Service = fakeR2,
            isPeerOnline = { true },
            isTransportConnected = { true },
            signalingSender = { true }
        ).apply {
            sessionTokenProvider = { "bob-jwt" }
        }

        val bobIngest = NexaUniversalTransportIngest(
            messageDao = InMemoryMessageDao(),
            chatDao = InMemoryChatDao(),
            userDao = InMemoryUserDao(
                UserEntity(
                    nxId = "NX-BOB",
                    fullName = "Bob",
                    phoneNumber = "+910002",
                    age = null,
                    gender = null,
                    bio = null,
                    publicKeyHex = "pub_b",
                    isVerified = true
                )
            ),
            contactDao = null,
            doubleRatchetEngine = bobRatchet
        ).apply {
            r2FallbackPayloadHandler = { senderNxId, payloadJson ->
                bobRepo.handleIncomingR2FallbackPayload(payloadJson, senderNxId)
            }
        }

        val sentOffers = CopyOnWriteArrayList<SignalingMessage>()
        val aliceRepo = buildTestTransferRepo(
            filesDir = aliceFiles,
            cacheDir = aliceCache,
            nxId = "NX-ALICE",
            dao = aliceDao,
            outbox = ChatOutboxQueueManager(InMemorySeqDao()),
            r2Service = fakeR2,
            isPeerOnline = { false }, // Recipient offline while sender has Internet
            isTransportConnected = { true },
            signalingSender = { msg ->
                sentOffers.add(msg)
                true
            }
        ).apply {
            sessionTokenProvider = { "alice-jwt" }
            r2RelayPacketSender = { recipientNxId, payloadJson ->
                val env = aliceRatchet.ratchetEncrypt(recipientNxId, payloadJson.toByteArray(StandardCharsets.UTF_8), bobDhPub)
                val packet = NexaWirePacket(
                    packetId = UUID.randomUUID().toString(),
                    type = PacketType.PACKET_MESSAGE,
                    senderNxId = "NX-ALICE",
                    recipientNxId = recipientNxId,
                    timestamp = System.currentTimeMillis(),
                    message = env.toProtobufPayload(clientSeq = 1L)
                )
                bobIngest.ingestWirePacket(packet, TransportMedium.INTERNET_WS)
            }
        }

        val jpegBytes = buildValidJpegBytes()
        val srcFile = File(tempFolder.newFolder("imm_src"), "offline_peer_doc.jpg").apply {
            writeBytes(jpegBytes)
        }

        val transferId = aliceRepo.initiateTransferFromFile(
            conversationId = "NX-ALICE_NX-BOB",
            recipientNxId = "NX-BOB",
            sourceFile = srcFile,
            fileName = "offline_peer_doc.jpg"
        ).getOrThrow()

        // Must immediately upload via R2 fallback rather than sending P2P OfferTransfer or waiting in QUEUED_OFFLINE
        assertTrue("Offline peer must bypass P2P OfferTransfer", sentOffers.isEmpty())
        assertEquals("SENT", aliceDao.getTransferById(transferId)?.status)
        assertEquals(TransferStage.VERIFIED_COMPLETE.name, aliceDao.getTransferById(transferId)?.transferStage)

        val received = bobDao.getTransferById(transferId)
        assertNotNull("Recipient must receive the ephemeral metadata card", received)
        assertEquals("OFFERED", received!!.status)
        assertEquals("AWAITING_DOWNLOAD", received.securityState)

        // Recipient taps Download -> download + scan, and the ephemeral blob is purged immediately.
        assertTrue("Recipient download must succeed", bobRepo.acceptTransfer(transferId).isSuccess)
        assertEquals("SCAN_PASSED", bobDao.getTransferById(transferId)?.status)
        assertEquals(1, purgedKeys.size)
    }

    @Test
    fun meshAndSignalingAudit_batchedSignalingParsesAllFrames_andMeshAckReconcilesOriginalPacketId() = runBlocking {
        val batchedJson = listOf(
            SignalingMessage.SignalingSdp(101L, "offer", "v=0", "NX-A", "NX-B").toJson().toString(),
            SignalingMessage.SignalingIce(101L, "0", 0, "candidate:1", "NX-A", "NX-B").toJson().toString()
        ).joinToString("\n")
        val parsedLines = batchedJson.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .mapNotNull { SignalingMessage.fromJson(it) }
            .toList()
        assertEquals(2, parsedLines.size)
        assertTrue(parsedLines[0] is SignalingMessage.SignalingSdp)
        assertTrue(parsedLines[1] is SignalingMessage.SignalingIce)

        // Verify Mesh Delivery ACK reconciles back to sender's original packetId (SENT -> DELIVERED)
        val aliceMsgDao = InMemoryMessageDao()
        val aliceDhPriv = X25519.generatePrivateKey()
        val aliceDhPub = X25519.publicFromPrivate(aliceDhPriv)
        val aliceRatchet = DoubleRatchetEngine(InMemoryRatchetDao()) { aliceDhPriv to aliceDhPub }
        val aliceIngest = NexaUniversalTransportIngest(
            messageDao = aliceMsgDao,
            chatDao = InMemoryChatDao(),
            userDao = InMemoryUserDao(
                UserEntity(
                    nxId = "NX-ALICE",
                    fullName = "Alice",
                    phoneNumber = "+910001",
                    age = null,
                    gender = null,
                    bio = null,
                    publicKeyHex = "pub_a",
                    isVerified = true
                )
            ),
            contactDao = null,
            doubleRatchetEngine = aliceRatchet
        )

        val originalPacketId = UUID.randomUUID().toString()
        aliceMsgDao.insertMessage(
            MessageEntity(
                packetId = originalPacketId,
                conversationId = "NX-ALICE_NX-BOB",
                senderNxId = "NX-ALICE",
                recipientNxId = "NX-BOB",
                plainTextContent = "Mesh ACK target",
                status = MessageStatus.SENT.name,
                timestamp = System.currentTimeMillis(),
                isOutgoing = true,
                transportType = TransportType.DTN_MESH.name,
                clientSeq = 4L
            )
        )

        val meshDeliveryAck = NexaWirePacket(
            packetId = UUID.randomUUID().toString(),
            type = PacketType.PACKET_ACK,
            senderNxId = "NX-BOB",
            recipientNxId = "NX-ALICE",
            timestamp = System.currentTimeMillis(),
            ack = DeliveryAckPayload(
                originalPacketId = originalPacketId,
                recipientNxId = "NX-BOB",
                timestamp = System.currentTimeMillis(),
                status = AckStatus.ACK_DEVICE_DELIVERED
            )
        )
        assertTrue(aliceIngest.ingestWirePacket(meshDeliveryAck, TransportMedium.OFFLINE_MESH))
        assertEquals(MessageStatus.DELIVERED.name, aliceMsgDao.getMessageByPacketId(originalPacketId)?.status)
    }

    // =========================================================================
    // Test Helpers & In-Memory Fakes
    // =========================================================================

    private fun buildTestTransferRepo(
        filesDir: File,
        cacheDir: File,
        nxId: String,
        dao: InMemoryFileTransferDao,
        outbox: ChatOutboxQueueManager,
        r2Service: R2MediaFallbackService?,
        isPeerOnline: (String) -> Boolean,
        isTransportConnected: () -> Boolean,
        signalingSender: (SignalingMessage) -> Boolean,
        // Legacy opt-in for the removed R2 upload pipeline. Production builds use the zero-cloud
        // default (disabled); this flag only exists so the historical R2 crypto/receive tests can run.
        allowCloudStorageUploads: Boolean = true
    ): P2PTransferRepositoryImpl {
        val ctx = createTestContext(filesDir, cacheDir)
        return P2PTransferRepositoryImpl(
            context = ctx,
            transferDao = dao,
            signalingClient = SignalingClient(),
            webRtcClient = null,
            secureStorage = SecureStorage(context = null, testPrefs = InMemorySharedPrefs(nxId)).apply {
                saveActiveNxId(nxId)
            },
            r2FallbackService = r2Service,
            quarantineVaultManager = QuarantineVaultManager(
                baseDir = filesDir,
                masterKeyProvider = { KeyGenerator.getInstance("AES").apply { init(256) }.generateKey() }
            ),
            localMediaSandboxManager = LocalMediaSandboxManager(baseDir = filesDir),
            mediaSecurityScanner = OnDeviceMediaSecurityScanner(context = null),
            outboxQueueManager = outbox,
            isRecipientOnlineOverride = isPeerOnline,
            isTransportConnectedOverride = isTransportConnected,
            signalingSender = signalingSender,
            allowCloudStorageUploads = allowCloudStorageUploads
        )
    }

    private fun createTestContext(filesDir: File, cacheDir: File): Context =
        object : ContextWrapper(null) {
            override fun getFilesDir(): File = filesDir
            override fun getCacheDir(): File = cacheDir
            override fun getApplicationContext(): Context = this
        }

    private fun buildValidJpegBytes(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        out.write(
            byteArrayOf(
                0xFF.toByte(), 0xC0.toByte(), 0x00, 0x0B, 0x08, 0x00, 0x10, 0x00, 0x10, 0x01, 0x01, 0x11, 0x00,
                0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08, 0x01, 0x01, 0x00, 0x00, 0x3F, 0x00,
                0x11, 0x22, 0x33, 0x44,
                0xFF.toByte(), 0xD9.toByte()
            )
        )
        return out.toByteArray()
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(file.readBytes())
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private class MockInMemoryR2Service(
        private val bucketDir: File,
        private val purgedKeys: CopyOnWriteArrayList<String>
    ) : R2MediaFallbackService {
        private val uploadedObjects = mutableMapOf<String, File>()

        override suspend fun requestUploadTicket(
            sessionToken: String,
            nxId: String,
            sizeBytes: Long,
            cipherHash: String
        ): Result<UploadTicketResponse> {
            val key = "media_${UUID.randomUUID()}.enc"
            return Result.success(
                UploadTicketResponse(
                    status = "ok",
                    objectKey = key,
                    uploadUrl = "https://mock-r2.nexa.local/$key",
                    expiresInSecs = 3600,
                    maxAllowedBytes = 100L * 1024L * 1024L,
                    ttlPolicy = "EPHEMERAL_ZERO_RETENTION",
                    timestamp = System.currentTimeMillis()
                )
            )
        }

        override suspend fun uploadEncryptedBlob(
            uploadUrl: String,
            encryptedFile: File,
            onProgress: ((bytesSent: Long, totalBytes: Long) -> Unit)?
        ): Result<Unit> {
            val key = uploadUrl.substringAfterLast('/')
            val stored = File(bucketDir, key)
            encryptedFile.copyTo(stored, overwrite = true)
            uploadedObjects[uploadUrl] = stored
            onProgress?.invoke(stored.length(), stored.length())
            return Result.success(Unit)
        }

        override suspend fun downloadEncryptedBlob(
            downloadUrl: String,
            destinationFile: File,
            onProgress: ((bytesRead: Long, totalBytes: Long) -> Unit)?
        ): Result<File> {
            val stored = uploadedObjects[downloadUrl]
                ?: File(bucketDir, downloadUrl.substringAfterLast('/'))
            stored.copyTo(destinationFile, overwrite = true)
            onProgress?.invoke(destinationFile.length(), destinationFile.length())
            return Result.success(destinationFile)
        }

        override suspend fun sendPurgeAck(
            sessionToken: String,
            objectKey: String,
            recipientNxId: String
        ): Result<PurgeAckResponse> {
            File(bucketDir, objectKey).delete()
            purgedKeys.add(objectKey)
            return Result.success(
                PurgeAckResponse(
                    status = "purged",
                    objectKey = objectKey,
                    retainedBytes = 0L,
                    storageCost = "$0.00",
                    timestamp = System.currentTimeMillis()
                )
            )
        }

        override suspend fun executeFallbackUpload(
            sessionToken: String,
            nxId: String,
            sourceFile: File,
            onProgress: ((bytesSent: Long, totalBytes: Long) -> Unit)?
        ): Result<R2FallbackUploadResult> {
            val encOut = File.createTempFile("r2_enc_", ".enc", bucketDir)
            val enc = BlindMediaVaultEngine.encryptMediaStream(sourceFile, encOut)
            val ticket = requestUploadTicket(sessionToken, nxId, enc.sizeBytes, enc.cipherHash).getOrThrow()
            uploadEncryptedBlob(ticket.uploadUrl, enc.encryptedFile, onProgress).getOrThrow()
            encOut.delete()
            return Result.success(
                R2FallbackUploadResult(
                    objectKey = ticket.objectKey,
                    uploadUrl = ticket.uploadUrl,
                    cipherHash = enc.cipherHash,
                    mediaKey = enc.mediaKey,
                    iv = enc.iv,
                    sizeBytes = enc.sizeBytes
                )
            )
        }

        override suspend fun executeFallbackDownload(
            downloadUrl: String,
            expectedCipherHash: String,
            mediaKey: ByteArray,
            iv: ByteArray,
            destinationDecryptedFile: File,
            onProgress: ((bytesRead: Long, totalBytes: Long) -> Unit)?
        ): Result<File> {
            val encTmp = File.createTempFile("r2_dl_", ".enc", bucketDir)
            downloadEncryptedBlob(downloadUrl, encTmp, onProgress).getOrThrow()
            val decrypted = BlindMediaVaultEngine.decryptMediaStream(
                encryptedSourceFile = encTmp,
                destinationPlainFile = destinationDecryptedFile,
                mediaKey = mediaKey,
                iv = iv,
                expectedCipherHash = expectedCipherHash
            )
            encTmp.delete()
            return if (decrypted) {
                Result.success(destinationDecryptedFile)
            } else {
                Result.failure(SecurityException("Ciphertext hash or GCM authentication tag verification failed"))
            }
        }
    }

    private class InMemorySharedPrefs(nxId: String) : SharedPreferences {
        private val map = mutableMapOf<String, Any?>("active_nx_id" to nxId)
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

    private class InMemoryFileTransferDao : FileTransferDao {
        override suspend fun countDownloadedFilesForConversation(conversationId: String): Int = 0
        private val state = MutableStateFlow<Map<Long, TransferEntity>>(emptyMap())
        override suspend fun insertTransfer(transfer: TransferEntity): Long { state.value = state.value + (transfer.transferId to transfer); return 1L }
        override suspend fun updateTransferProgress(transferId: Long, chunksCompleted: Int, status: String): Int {
            val c = state.value[transferId] ?: return 0; state.value = state.value + (transferId to c.copy(chunksCompleted = chunksCompleted, status = status)); return 1
        }
        override suspend fun updateStatus(transferId: Long, status: String): Int {
            val c = state.value[transferId] ?: return 0; state.value = state.value + (transferId to c.copy(status = status)); return 1
        }
        override suspend fun updateTransferStatusMonotonic(transferId: Long, targetStatus: String, targetRank: Int): Int {
            val c = state.value[transferId] ?: return 0
            return if (MessageStatus.monotonicRank(c.status) < targetRank) { state.value = state.value + (transferId to c.copy(status = targetStatus)); 1 } else 0
        }
        override suspend fun getUnreadIncomingTransfers(conversationId: String): List<TransferEntity> = emptyList()
        override suspend fun markIncomingTransfersAsRead(conversationId: String): Int = 0
        override suspend fun updateStageProgress(transferId: Long, stage: String, progressPercent: Int, transferredBytes: Long, status: String): Int {
            val c = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to c.copy(transferStage = stage, progressPercent = progressPercent, transferredBytes = transferredBytes, status = status)); return 1
        }
        override suspend fun updateScanProgress(transferId: Long, stage: String, scanProgressPercent: Int): Int {
            val c = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to c.copy(transferStage = stage, scanProgressPercent = scanProgressPercent)); return 1
        }
        override suspend fun updateTransferStage(transferId: Long, stage: String): Int {
            val c = state.value[transferId] ?: return 0; state.value = state.value + (transferId to c.copy(transferStage = stage)); return 1
        }
        override suspend fun updateLocalUriAndStatus(transferId: Long, localUri: String, status: String): Int {
            val c = state.value[transferId] ?: return 0; state.value = state.value + (transferId to c.copy(localUri = localUri, status = status)); return 1
        }
        override suspend fun updateSecurityState(transferId: Long, securityState: String): Int {
            val c = state.value[transferId] ?: return 0; state.value = state.value + (transferId to c.copy(securityState = securityState)); return 1
        }
        override suspend fun markScanning(transferId: Long): Int {
            val c = state.value[transferId] ?: return 0; state.value = state.value + (transferId to c.copy(status = "VERIFYING", securityState = "SCANNING")); return 1
        }
        override suspend fun updateScanResult(transferId: Long, securityState: String, scanResult: String, threatDetails: String?): Int {
            val c = state.value[transferId] ?: return 0; state.value = state.value + (transferId to c.copy(securityState = securityState, scanResult = scanResult, threatDetails = threatDetails)); return 1
        }
        override suspend fun updateFileClassification(transferId: Long, classification: String): Int {
            val c = state.value[transferId] ?: return 0; state.value = state.value + (transferId to c.copy(fileClassification = classification)); return 1
        }
        override suspend fun updateExplicitAcceptance(transferId: Long, accepted: Boolean, securityState: String): Int {
            val c = state.value[transferId] ?: return 0; state.value = state.value + (transferId to c.copy(isExplicitlyAccepted = accepted, securityState = securityState)); return 1
        }
        override suspend fun updateQuarantinePath(transferId: Long, quarantinePath: String?): Int {
            val c = state.value[transferId] ?: return 0; state.value = state.value + (transferId to c.copy(quarantinePath = quarantinePath)); return 1
        }
        override suspend fun markReleased(transferId: Long, localUri: String): Int {
            val c = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to c.copy(localUri = localUri, status = "COMPLETED", securityState = "RELEASED", transferStage = "VERIFIED_COMPLETE", progressPercent = 100, isExplicitlyAccepted = true, quarantinePath = null))
            return 1
        }
        override suspend fun getTransfersBySecurityState(securityState: String): List<TransferEntity> = emptyList()
        override suspend fun getTransferById(transferId: Long): TransferEntity? = state.value[transferId]
        override suspend fun getActiveTransfers(): List<TransferEntity> = emptyList()
        override suspend fun getAutoRecoverableDownloads(): List<TransferEntity> =
            state.value.values.filter {
                it.isIncoming &&
                    it.status in setOf("PAUSED_DOWNLOAD", "RECONNECTING_DOWNLOAD") &&
                    it.securityState.startsWith("PARTIAL_DOWNLOAD")
            }.sortedBy { it.transferId }
        override suspend fun countDownloadedMediaForConversation(conversationId: String): Int =
            state.value.values.count {
                it.conversationId == conversationId && it.isIncoming && it.status == "COMPLETED"
            }
        override fun observeTransfer(transferId: Long): Flow<TransferEntity?> = state.map { it[transferId] }
        override suspend fun updateStageAndSecurity(transferId: Long, stage: String, progressPercent: Int, transferredBytes: Long, status: String, securityState: String): Int {
            val c = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to c.copy(transferStage = stage, progressPercent = progressPercent, transferredBytes = transferredBytes, status = status, securityState = securityState))
            return 1
        }
        override suspend fun getQueuedOfflineTransfers(): List<TransferEntity> =
            state.value.values.filter { it.status == "QUEUED_OFFLINE" && !it.isIncoming }.sortedBy { it.clientSeq }
        override suspend fun getInterruptedTransfers(): List<TransferEntity> = emptyList()
        override fun observeTransfersForConversation(conversationId: String): Flow<List<TransferEntity>> =
            state.map { map -> map.values.filter { it.conversationId == conversationId }.sortedBy { it.clientSeq } }
        override suspend fun getTransfersForConversation(conversationId: String): List<TransferEntity> =
            state.value.values.filter { it.conversationId == conversationId }.sortedBy { it.clientSeq }
        override suspend fun deleteTransfer(transferId: Long): Int = 0
    }

    private class InMemorySeqDao : SequenceOrderingDao {
        private val seqStates = mutableMapOf<Pair<String, String>, ConversationSequenceEntity>()
        override suspend fun getSequenceState(conversationId: String, peerNxId: String): ConversationSequenceEntity? =
            seqStates[conversationId to peerNxId]
        override suspend fun upsertSequenceState(state: ConversationSequenceEntity): Long {
            seqStates[state.conversationId to state.peerNxId] = state
            return 1L
        }
        override suspend fun getMaxMessageClientSeq(conversationId: String): Long = 0L
        override suspend fun getMaxTransferClientSeq(conversationId: String): Long = 0L
        override suspend fun getLatestOutgoingMessageId(conversationId: String): String? = null
        override suspend fun upsertReorderEntry(entry: ReorderBufferEntity): Long = 1L
        override suspend fun getReorderEntries(conversationId: String, senderNxId: String): List<ReorderBufferEntity> = emptyList()
        override suspend fun getStaleReorderEntries(cutoffTimestamp: Long): List<ReorderBufferEntity> = emptyList()
        override suspend fun deleteReorderEntry(conversationId: String, senderNxId: String, clientSeq: Long): Int = 0
        override suspend fun getBufferedCount(conversationId: String, senderNxId: String): Int = 0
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
        override fun getChatsFlow(): Flow<List<ChatEntity>> = flowOf(chats.values.toList())
        override fun getArchivedChatsFlow(): Flow<List<ChatEntity>> = flowOf(emptyList())
        override fun getChatsByTypeFlow(chatType: String): Flow<List<ChatEntity>> = flowOf(emptyList())
        override suspend fun upsertChat(chat: ChatEntity): Long { chats[chat.conversationId] = chat; return 1L }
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
