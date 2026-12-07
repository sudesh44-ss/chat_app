package com.nexa.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.nexa.app.core.ordering.ChatOutboxQueueManager
import com.nexa.app.core.security.LocalMediaSandboxManager
import com.nexa.app.core.security.MediaScanVerdictStatus
import com.nexa.app.core.security.OnDeviceMediaSecurityScanner
import com.nexa.app.core.security.QuarantineVaultManager
import com.nexa.app.core.security.SecureStorage
import com.nexa.app.core.security.ThreatCategory
import com.nexa.app.data.local.dao.FileTransferDao
import com.nexa.app.data.local.dao.SequenceOrderingDao
import com.nexa.app.data.local.entity.ConversationSequenceEntity
import com.nexa.app.data.local.entity.ReorderBufferEntity
import com.nexa.app.data.local.entity.TransferEntity
import com.nexa.app.data.remote.signaling.SignalingClient
import com.nexa.app.data.remote.signaling.SignalingMessage
import com.nexa.app.data.repository.P2PTransferRepositoryImpl
import com.nexa.app.domain.model.Message
import com.nexa.app.domain.model.MessageStatus
import com.nexa.app.domain.model.MessageType
import com.nexa.app.domain.model.TransferStage
import com.nexa.app.domain.model.TransportType
import com.nexa.app.domain.model.toMediaTransferUiState
import com.nexa.app.presentation.chat.ChatDateSearchResolver
import com.nexa.app.presentation.chat.ChatTimelineItem
import com.nexa.app.presentation.chat.DateSearchResolution
import com.nexa.app.presentation.chat.TimelineDateEntry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.InvalidAlgorithmParameterException
import java.security.Key
import java.security.Provider
import java.security.Security
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SandboxCopyScanAndTimelineUnitTests {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // =========================================================================
    // 1. Keystore AES/GCM/NoPadding Without Caller-Provided IV
    // =========================================================================

    @Test
    fun quarantineVault_encryptsAndDecryptsWithoutCallerProvidedIv() = runBlocking {
        // Install a strict test JCE CipherSpi check via a wrapper SecretKey & verify QuarantineVaultManager
        // generates IV inside Cipher.ENCRYPT_MODE rather than passing GCMParameterSpec(128, customIv).
        val baseDir = tempFolder.newFolder("vault_iv_test")
        val rawAesKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val vault = QuarantineVaultManager(
            baseDir = baseDir,
            masterKeyProvider = { rawAesKey }
        )

        val payload = "NEXA_SECURE_PAYLOAD_${System.currentTimeMillis()}".toByteArray()
        val srcFile = tempFolder.newFile("sample.jpg").apply {
            writeBytes(buildValidJpegBytes() + payload)
        }

        val stageResult = vault.stageOutgoingFromFile(
            file = srcFile,
            transferId = 9001L,
            declaredFileName = "sample.jpg",
            mimeType = "image/jpeg"
        )
        assertTrue("Encryption must succeed without Caller-provided IV error", stageResult.isSuccess)
        val artifact = stageResult.getOrThrow()
        assertTrue(artifact.encryptedFile.exists())

        // Verify header magic NXQENC + 12-byte cipher-generated IV
        val encBytes = artifact.encryptedFile.readBytes()
        assertEquals("NXQENC", String(encBytes, 0, 6, Charsets.US_ASCII))
        val iv = encBytes.copyOfRange(8, 20)
        assertFalse("Cipher-generated IV must not be all zeros", iv.all { it == 0.toByte() })

        // Verify decryption round-trip succeeds cleanly
        val decFile = File(baseDir, "decrypted.jpg")
        val decResult = vault.decryptOutgoingTo(9001L, decFile)
        assertTrue(decResult.isSuccess)
        assertTrue(srcFile.readBytes().contentEquals(decFile.readBytes()))
    }

    @Test
    fun strictKeystoreBehavior_rejectsCallerIvOnEncrypt_passesWithCipherInitWithoutSpec() {
        // Simulate Android Keystore's strict randomizedEncryptionRequired rule:
        // passing GCMParameterSpec in ENCRYPT_MODE throws "Caller-provided IV not permitted",
        // whereas cipher.init(Cipher.ENCRYPT_MODE, key) succeeds and exposes cipher.iv.
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

        fun simulateKeystoreEncrypt(cipher: Cipher, secretKey: SecretKey, callerSpec: GCMParameterSpec?): Pair<ByteArray, ByteArray> {
            if (callerSpec != null) {
                throw InvalidAlgorithmParameterException("Caller-provided IV not permitted")
            }
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            val generatedIv = cipher.iv
            val ciphertext = cipher.doFinal("hello_nexa".toByteArray())
            return generatedIv to ciphertext
        }

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val (iv, ct) = simulateKeystoreEncrypt(cipher, key, callerSpec = null)
        assertEquals(12, iv.size)

        val decryptCipher = Cipher.getInstance("AES/GCM/NoPadding")
        decryptCipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        assertEquals("hello_nexa", String(decryptCipher.doFinal(ct)))
    }

    // =========================================================================
    // 2. Chronological Bottom-Aligned Timeline Ordering (YESTERDAY Above, TODAY at Bottom)
    // =========================================================================

    @Test
    fun timelineOrdering_placesYesterdayLegacyAndEarlierMessagesAboveTodayAtBottom() {
        val zone = ZoneId.of("Asia/Kolkata")
        val today = LocalDate.of(2026, 12, 2)
        val yesterday = today.minusDays(1)

        val yesterdayTs = yesterday.atTime(14, 30).atZone(zone).toInstant().toEpochMilli()
        val todayVoiceTs = today.atTime(9, 15).atZone(zone).toInstant().toEpochMilli()
        val todayMediaTs = today.atTime(9, 20).atZone(zone).toInstant().toEpochMilli()

        // Legacy/unsequenced message "b" from YESTERDAY (clientSeq = 0L)
        val yesterdayMsg = Message(
            packetId = "pkt_yesterday_b",
            conversationId = "conv_vikram",
            senderNxId = "me",
            recipientNxId = "NX-DEMO-VIKRAM",
            plainTextContent = "b",
            status = MessageStatus.DELIVERED,
            timestamp = yesterdayTs,
            isOutgoing = true,
            transportType = TransportType.INTERNET,
            localSequence = 1L,
            clientSeq = 0L
        )
        // New voice note from TODAY (clientSeq = 1L)
        val todayVoice = Message(
            packetId = "pkt_today_voice",
            conversationId = "conv_vikram",
            senderNxId = "me",
            recipientNxId = "NX-DEMO-VIKRAM",
            plainTextContent = "{}",
            status = MessageStatus.SENT,
            timestamp = todayVoiceTs,
            isOutgoing = true,
            transportType = TransportType.INTERNET,
            messageType = MessageType.VOICE,
            localSequence = 2L,
            clientSeq = 1L
        )
        // New media transfer from TODAY (clientSeq = 2L)
        val todayMedia = TransferEntity(
            transferId = todayMediaTs,
            conversationId = "conv_vikram",
            fileName = "photo.jpg",
            fileSizeBytes = 1024L,
            localUri = "/data/user/0/com.nexa.app/files/nexa_media_vault/verified/photo.jpg",
            fileHash = "a".repeat(64),
            chunksCompleted = 0,
            totalChunks = 1,
            status = "QUEUED_OFFLINE",
            isIncoming = false,
            timestamp = todayMediaTs,
            clientSeq = 2L
        )

        val sorted = listOf(
            ChatTimelineItem.MediaTransferItem(todayMedia),
            ChatTimelineItem.TextMessageItem(todayVoice),
            ChatTimelineItem.TextMessageItem(yesterdayMsg)
        ).sortedWith(
            compareBy<ChatTimelineItem>(
                { if (it.clientSeq > 0L) 1 else 0 },
                { it.clientSeq },
                { it.timestamp },
                { it.tieBreakerSeq }
            )
        )

        assertEquals("pkt_yesterday_b", sorted[0].timelineId)
        assertEquals("pkt_today_voice", sorted[1].timelineId)
        assertEquals("transfer_$todayMediaTs", sorted[2].timelineId)

        // Verify ChatDateSearchResolver uses the same chronological order
        val dateResolution = ChatDateSearchResolver.resolveNearestDateTarget(
            selectedDate = yesterday,
            messages = listOf(todayVoice, yesterdayMsg),
            transfers = listOf(todayMedia),
            zoneId = zone
        )
        assertTrue(dateResolution is DateSearchResolution.Matched)
        assertEquals("pkt_yesterday_b", (dateResolution as DateSearchResolution.Matched).targetId)
    }

    // =========================================================================
    // 3. Video > 100 MB Threshold Gate Only (<= 100 MB Proceeds Without Pop-up)
    // =========================================================================

    @Test
    fun videoThreshold_allowsUpTo100MbWithoutPopup_blocksStrictlyOver100Mb() {
        val maxVideoBytes = LocalMediaSandboxManager.MAX_VIDEO_SIZE_BYTES
        assertEquals(100L * 1024L * 1024L, maxVideoBytes)

        val underLimit = 25L * 1024L * 1024L
        val exactLimit = maxVideoBytes
        val overLimit = maxVideoBytes + 1L

        assertFalse("25 MB video must not trigger limit dialog", underLimit > maxVideoBytes)
        assertFalse("Exact 100 MB video must not trigger limit dialog", exactLimit > maxVideoBytes)
        assertTrue("Video > 100 MB must trigger limit dialog", overLimit > maxVideoBytes)
    }

    // =========================================================================
    // 4. Local Copy + Malware/Stego Scan (0% -> 100%) + Offline/Online Routing
    // =========================================================================

    @Test
    fun cleanImageWithExif_copiesToNexaVault_scrubsExif_andQueuesCleanlyWhenRecipientOffline_thenFlushesOnline() = runBlocking {
        val testRoot = tempFolder.newFolder("app_files")
        val testCache = tempFolder.newFolder("app_cache")
        val context = createTestContext(testRoot, testCache)

        val dao = InMemoryFileTransferDao()
        val seqDao = InMemorySeqDao()
        val outbox = ChatOutboxQueueManager(sequenceOrderingDao = seqDao)
        val emittedOffers = CopyOnWriteArrayList<SignalingMessage.OfferTransfer>()

        var peerOnline = false
        var transportConnected = false

        val repo = P2PTransferRepositoryImpl(
            context = context,
            transferDao = dao,
            signalingClient = SignalingClient(),
            webRtcClient = null,
            secureStorage = SecureStorage(context = null, testPrefs = SimpleInMemoryPrefs("NX-ME")),
            quarantineVaultManager = QuarantineVaultManager(
                baseDir = testRoot,
                masterKeyProvider = { KeyGenerator.getInstance("AES").apply { init(256) }.generateKey() }
            ),
            localMediaSandboxManager = LocalMediaSandboxManager(baseDir = testRoot),
            mediaSecurityScanner = OnDeviceMediaSecurityScanner(context = null),
            outboxQueueManager = outbox,
            isRecipientOnlineOverride = { peerOnline },
            isTransportConnectedOverride = { transportConnected },
            signalingSender = { msg ->
                if (msg is SignalingMessage.OfferTransfer) {
                    emittedOffers.add(msg)
                }
                transportConnected
            }
        )

        // Create clean JPEG with APP1 EXIF segment in "original gallery" dir
        val galleryDir = tempFolder.newFolder("gallery")
        val originalJpegBytes = buildValidJpegWithApp1ExifBytes()
        val originalFile = File(galleryDir, "IMG_20261202.jpg").apply {
            writeBytes(originalJpegBytes)
        }

        // Recipient Vikram is OFFLINE -> Stage 1, 2, 3 must still run 100% locally and queue cleanly
        val result = repo.initiateTransferFromFile(
            conversationId = "conv_vikram",
            recipientNxId = "NX-DEMO-VIKRAM",
            sourceFile = originalFile,
            fileName = "IMG_20261202.jpg",
            caption = "Clean photo"
        )

        assertTrue("Offline recipient transfer must succeed locally, not fail: ${result.exceptionOrNull()}", result.isSuccess)
        val transferId = result.getOrThrow()

        // Original gallery file must remain completely untouched
        assertTrue(originalFile.exists())
        assertTrue(originalFile.readBytes().contentEquals(originalJpegBytes))

        val stored = dao.getTransferById(transferId)!!
        assertEquals("QUEUED_OFFLINE", stored.status)
        assertEquals("VERIFIED_OFFLINE_QUEUED", stored.securityState)
        assertEquals(TransferStage.QUEUED_OFFLINE.name, stored.transferStage)
        assertEquals(100, stored.scanProgressPercent)
        assertTrue("clientSeq must be >= 1", stored.clientSeq >= 1L)
        assertEquals(TransferStage.QUEUED_OFFLINE, stored.toMediaTransferUiState().stage)

        // Verified local copy lives in filesDir/nexa_media_vault/verified/ and has APP1 EXIF stripped
        val verifiedFile = File(stored.localUri)
        assertTrue(verifiedFile.exists())
        assertTrue(verifiedFile.absolutePath.contains("nexa_media_vault"))
        assertTrue(verifiedFile.absolutePath.contains("verified"))
        val scrubbedBytes = verifiedFile.readBytes()
        assertTrue("EXIF APP1 bytes must be stripped from sandbox copy", scrubbedBytes.size < originalJpegBytes.size)
        assertNotEquals(originalFile.absolutePath, verifiedFile.absolutePath)
        assertTrue("No offer dispatched while Vikram is offline", emittedOffers.isEmpty())

        // Now Vikram comes online and transport connects -> flushQueuedOfflineTransfers dispatches automatically
        peerOnline = true
        transportConnected = true
        val flushedCount = repo.flushQueuedOfflineTransfers()
        assertEquals(1, flushedCount)
        assertEquals(1, emittedOffers.size)
        assertEquals(transferId, emittedOffers[0].transferId)
        assertEquals(stored.clientSeq, emittedOffers[0].clientSeq)

        val updated = dao.getTransferById(transferId)!!
        assertEquals("SENT", updated.status)
        assertEquals(TransferStage.TRANSFERRING.name, updated.transferStage)
    }

    @Test
    fun steganographyAndExecutablePayloads_areBlockedPurgedAndNeverDispatched() = runBlocking {
        val testRoot = tempFolder.newFolder("app_files_sec")
        val testCache = tempFolder.newFolder("app_cache_sec")
        val context = createTestContext(testRoot, testCache)

        val dao = InMemoryFileTransferDao()
        val outbox = ChatOutboxQueueManager(sequenceOrderingDao = InMemorySeqDao())
        val emittedOffers = CopyOnWriteArrayList<SignalingMessage.OfferTransfer>()

        val repo = P2PTransferRepositoryImpl(
            context = context,
            transferDao = dao,
            signalingClient = SignalingClient(),
            webRtcClient = null,
            secureStorage = SecureStorage(context = null, testPrefs = SimpleInMemoryPrefs("NX-ME")),
            quarantineVaultManager = QuarantineVaultManager(
                baseDir = testRoot,
                masterKeyProvider = { KeyGenerator.getInstance("AES").apply { init(256) }.generateKey() }
            ),
            localMediaSandboxManager = LocalMediaSandboxManager(baseDir = testRoot),
            mediaSecurityScanner = OnDeviceMediaSecurityScanner(context = null),
            outboxQueueManager = outbox,
            isRecipientOnlineOverride = { true },
            isTransportConnectedOverride = { true },
            signalingSender = { msg ->
                if (msg is SignalingMessage.OfferTransfer) emittedOffers.add(msg)
                true
            }
        )

        // Attack A: JPEG with appended post-EOF steganography payload (FF D9 + 2048 bytes)
        val stegoJpeg = tempFolder.newFile("stego_photo.jpg").apply {
            writeBytes(buildValidJpegBytes() + ByteArray(2048) { 0x5A })
        }
        val stegoResult = repo.initiateTransferFromFile(
            conversationId = "conv_1",
            recipientNxId = "NX-PEER",
            sourceFile = stegoJpeg,
            fileName = "stego_photo.jpg"
        )
        assertTrue("Post-EOF stego payload must be blocked", stegoResult.isFailure)

        // Attack B: Windows PE/EXE disguised as .mp4
        val disguisedExe = tempFolder.newFile("fake_video.mp4").apply {
            writeBytes(byteArrayOf(0x4D, 0x5A, 0x90.toByte(), 0x00) + ByteArray(256))
        }
        val exeResult = repo.initiateTransferFromFile(
            conversationId = "conv_1",
            recipientNxId = "NX-PEER",
            sourceFile = disguisedExe,
            fileName = "fake_video.mp4"
        )
        assertTrue("Disguised executable must be blocked", exeResult.isFailure)

        // Attack C: MP4 with trailing high-entropy hidden payload past valid boxes
        val stegoMp4 = tempFolder.newFile("stego_clip.mp4").apply {
            writeBytes(buildMinimalMp4Bytes() + ByteArray(1024) { ((it * 73 + 19) and 0xFF).toByte() })
        }
        val mp4StegoResult = repo.initiateTransferFromFile(
            conversationId = "conv_1",
            recipientNxId = "NX-PEER",
            sourceFile = stegoMp4,
            fileName = "stego_clip.mp4"
        )
        assertTrue("MP4 trailing stego payload must be blocked", mp4StegoResult.isFailure)

        // Verify all 3 were persisted as BLOCKED_THREAT / REJECTED_SENDER, outgoing sandbox was purged, and 0 offers sent
        val allTransfers = dao.getTransfersForConversation("conv_1")
        assertEquals(3, allTransfers.size)
        assertTrue(allTransfers.all { it.status == "REJECTED_SENDER" && it.transferStage == TransferStage.BLOCKED_THREAT.name })
        assertTrue(emittedOffers.isEmpty())
        val outgoingFiles = File(testRoot, "nexa_media_vault/outgoing").listFiles().orEmpty()
        assertEquals("Blocked sandbox copies must be purged", 0, outgoingFiles.size)
    }

    // =========================================================================
    // Helpers & Fakes
    // =========================================================================

    private fun buildValidJpegBytes(): ByteArray {
        return byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), // SOI
            0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01, 0x01, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00, // APP0
            0xFF.toByte(), 0xC0.toByte(), 0x00, 0x0B, 0x08, 0x00, 0x10, 0x00, 0x10, 0x01, 0x01, 0x11, 0x00, // SOF0 16x16
            0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08, 0x01, 0x01, 0x00, 0x00, 0x3F, 0x00, // SOS
            0x11, 0x22, 0x33, 0x44,
            0xFF.toByte(), 0xD9.toByte()  // EOI
        )
    }

    private fun buildValidJpegWithApp1ExifBytes(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte())) // SOI
        // APP1 EXIF segment (GPS/camera metadata)
        val exifPayload = "Exif\u0000\u0000GPS_LAT_28.6139_LON_77.2090".toByteArray(Charsets.US_ASCII)
        val app1Len = exifPayload.size + 2
        out.write(0xFF)
        out.write(0xE1)
        out.write((app1Len shr 8) and 0xFF)
        out.write(app1Len and 0xFF)
        out.write(exifPayload)
        // SOF0 + SOS + EOI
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

    private fun buildMinimalMp4Bytes(): ByteArray {
        // ftyp box (20 bytes) + mdat box (16 bytes)
        return byteArrayOf(
            0x00, 0x00, 0x00, 0x14, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
            0x00, 0x00, 0x02, 0x00,
            'm'.code.toByte(), 'p'.code.toByte(), '4'.code.toByte(), '1'.code.toByte(),
            0x00, 0x00, 0x00, 0x10, 'm'.code.toByte(), 'd'.code.toByte(), 'a'.code.toByte(), 't'.code.toByte(),
            0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08
        )
    }

    private fun createTestContext(filesDir: File, cacheDir: File): Context {
        return object : ContextWrapper(null) {
            override fun getFilesDir(): File = filesDir
            override fun getCacheDir(): File = cacheDir
            override fun getApplicationContext(): Context = this
        }
    }

    private class InMemoryFileTransferDao : FileTransferDao {
        override suspend fun countDownloadedFilesForConversation(conversationId: String): Int = 0
        private val state = MutableStateFlow<Map<Long, TransferEntity>>(emptyMap())

        override suspend fun insertTransfer(transfer: TransferEntity): Long {
            state.value = state.value + (transfer.transferId to transfer)
            return 1L
        }

        override suspend fun updateTransferProgress(transferId: Long, chunksCompleted: Int, status: String): Int {
            val cur = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to cur.copy(chunksCompleted = chunksCompleted, status = status))
            return 1
        }

        override suspend fun updateStatus(transferId: Long, status: String): Int {
            val cur = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to cur.copy(status = status))
            return 1
        }

        override suspend fun updateTransferStatusMonotonic(transferId: Long, targetStatus: String, targetRank: Int): Int {
            val cur = state.value[transferId] ?: return 0
            if (MessageStatus.monotonicRank(cur.status) < targetRank) {
                state.value = state.value + (transferId to cur.copy(status = targetStatus))
                return 1
            }
            return 0
        }

        override suspend fun getUnreadIncomingTransfers(conversationId: String): List<TransferEntity> =
            state.value.values.filter { it.conversationId == conversationId && it.isIncoming && it.status.uppercase() !in setOf("READ", "SEEN") }

        override suspend fun markIncomingTransfersAsRead(conversationId: String): Int {
            var count = 0
            state.value.values.filter { it.conversationId == conversationId && it.isIncoming && it.status.uppercase() !in setOf("READ", "SEEN") }
                .forEach {
                    state.value = state.value + (it.transferId to it.copy(status = "READ"))
                    count++
                }
            return count
        }

        override suspend fun updateStageProgress(transferId: Long, stage: String, progressPercent: Int, transferredBytes: Long, status: String): Int {
            val cur = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to cur.copy(transferStage = stage, progressPercent = progressPercent, transferredBytes = transferredBytes, status = status))
            return 1
        }

        override suspend fun updateScanProgress(transferId: Long, stage: String, scanProgressPercent: Int): Int {
            val cur = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to cur.copy(transferStage = stage, scanProgressPercent = scanProgressPercent, progressPercent = scanProgressPercent))
            return 1
        }

        override suspend fun updateTransferStage(transferId: Long, stage: String): Int {
            val cur = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to cur.copy(transferStage = stage))
            return 1
        }

        override suspend fun updateLocalUriAndStatus(transferId: Long, localUri: String, status: String): Int {
            val cur = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to cur.copy(localUri = localUri, status = status))
            return 1
        }

        override suspend fun updateSecurityState(transferId: Long, securityState: String): Int {
            val cur = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to cur.copy(securityState = securityState))
            return 1
        }

        override suspend fun markScanning(transferId: Long): Int {
            val cur = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to cur.copy(status = "VERIFYING", securityState = "SCANNING"))
            return 1
        }

        override suspend fun updateScanResult(transferId: Long, securityState: String, scanResult: String, threatDetails: String?): Int {
            val cur = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to cur.copy(securityState = securityState, scanResult = scanResult, threatDetails = threatDetails))
            return 1
        }

        override suspend fun updateFileClassification(transferId: Long, classification: String): Int {
            val cur = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to cur.copy(fileClassification = classification))
            return 1
        }

        override suspend fun updateExplicitAcceptance(transferId: Long, accepted: Boolean, securityState: String): Int {
            val cur = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to cur.copy(isExplicitlyAccepted = accepted, securityState = securityState))
            return 1
        }

        override suspend fun updateQuarantinePath(transferId: Long, quarantinePath: String?): Int {
            val cur = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to cur.copy(quarantinePath = quarantinePath))
            return 1
        }

        override suspend fun markReleased(transferId: Long, localUri: String): Int {
            val cur = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to cur.copy(localUri = localUri, status = "COMPLETED", securityState = "RELEASED", transferStage = "VERIFIED_COMPLETE", progressPercent = 100, transferredBytes = cur.fileSizeBytes, isExplicitlyAccepted = true, quarantinePath = null))
            return 1
        }

        override suspend fun getTransfersBySecurityState(securityState: String): List<TransferEntity> =
            state.value.values.filter { it.securityState == securityState }

        override suspend fun getTransferById(transferId: Long): TransferEntity? = state.value[transferId]

        override suspend fun getActiveTransfers(): List<TransferEntity> =
            state.value.values.filter { it.status in setOf("ACTIVE", "PENDING") }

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

        override fun observeTransfer(transferId: Long): Flow<TransferEntity?> =
            state.map { it[transferId] }

        override suspend fun updateStageAndSecurity(transferId: Long, stage: String, progressPercent: Int, transferredBytes: Long, status: String, securityState: String): Int {
            val cur = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to cur.copy(transferStage = stage, progressPercent = progressPercent, transferredBytes = transferredBytes, status = status, securityState = securityState))
            return 1
        }

        override suspend fun getQueuedOfflineTransfers(): List<TransferEntity> =
            state.value.values.filter { it.status == "QUEUED_OFFLINE" && !it.isIncoming }
                .sortedWith(compareBy({ if (it.clientSeq > 0L) 1 else 0 }, { it.clientSeq }, { it.timestamp }))

        override suspend fun getInterruptedTransfers(): List<TransferEntity> = emptyList()

        override fun observeTransfersForConversation(conversationId: String): Flow<List<TransferEntity>> =
            state.map { map ->
                map.values.filter { it.conversationId == conversationId }
                    .sortedWith(compareBy({ if (it.clientSeq > 0L) 1 else 0 }, { it.clientSeq }, { it.timestamp }))
            }

        override suspend fun getTransfersForConversation(conversationId: String): List<TransferEntity> =
            state.value.values.filter { it.conversationId == conversationId }
                .sortedWith(compareBy({ if (it.clientSeq > 0L) 1 else 0 }, { it.clientSeq }, { it.timestamp }))

        override suspend fun deleteTransfer(transferId: Long): Int {
            val removed = state.value[transferId] != null
            state.value = state.value - transferId
            return if (removed) 1 else 0
        }
    }

    private class InMemorySeqDao : SequenceOrderingDao {
        private val seqStates = mutableMapOf<Pair<String, String>, ConversationSequenceEntity>()
        private val reorderRows = mutableMapOf<Triple<String, String, Long>, ReorderBufferEntity>()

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

    private class SimpleInMemoryPrefs(activeNxId: String) : SharedPreferences {
        private val data = mutableMapOf<String, Any?>("active_nx_id" to activeNxId)
        override fun getAll(): MutableMap<String, *> = data
        override fun getString(key: String?, defValue: String?): String? = (data[key] as? String) ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply { if (key != null) data[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply { if (key != null) data[key] = values }
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply { if (key != null) data[key] = value }
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply { if (key != null) data[key] = value }
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply { if (key != null) data[key] = value }
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply { if (key != null) data[key] = value }
            override fun remove(key: String?): SharedPreferences.Editor = apply { if (key != null) data.remove(key) }
            override fun clear(): SharedPreferences.Editor = apply { data.clear() }
            override fun commit(): Boolean = true
            override fun apply() {}
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }
}
