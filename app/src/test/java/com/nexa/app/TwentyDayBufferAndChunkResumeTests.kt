package com.nexa.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.nexa.app.core.media.BlindMediaVaultEngine
import com.nexa.app.core.ordering.ChatOutboxQueueManager
import com.nexa.app.core.security.LocalMediaSandboxManager
import com.nexa.app.core.security.OnDeviceMediaSecurityScanner
import com.nexa.app.core.security.QuarantineVaultManager
import com.nexa.app.core.security.SecureStorage
import com.nexa.app.core.transfer.EphemeralBufferPolicy
import com.nexa.app.data.local.dao.FileTransferDao
import com.nexa.app.data.local.dao.SequenceOrderingDao
import com.nexa.app.data.local.entity.ConversationSequenceEntity
import com.nexa.app.data.local.entity.ReorderBufferEntity
import com.nexa.app.data.local.entity.TransferEntity
import com.nexa.app.data.remote.media.PurgeAckResponse
import com.nexa.app.data.remote.media.R2FallbackUploadResult
import com.nexa.app.data.remote.media.R2MediaFallbackService
import com.nexa.app.data.remote.media.UploadTicketResponse
import com.nexa.app.data.remote.signaling.SignalingClient
import com.nexa.app.data.remote.signaling.SignalingMessage
import com.nexa.app.data.repository.P2PTransferRepositoryImpl
import com.nexa.app.domain.model.MessageStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator

/**
 * 30-Day Ephemeral Buffer + Silent Background P2P Pull (WhatsApp-parity retention).
 *
 * 1. Offline recipient -> sender immediately gets `✓` (Sent); only ciphertext goes to the ephemeral buffer.
 * 2. Recipient receives a metadata-only card: nothing is downloaded (0 bytes) until they tap Download.
 * 3. Tapping Download fetches + decrypts + SHA-256 verifies + scans, then purges the cloud copy at once.
 * 4. The buffer keeps the file for 30 days (720h), so a download even weeks later still succeeds instantly.
 * 5. After 30 days (or a lost CEK) the card waits and a silent SILENT_P2P_PULL streams the file straight
 *    from the sender's local vault over WebRTC P2P - the recipient never asks for an awkward re-send.
 */
class TwentyDayBufferAndChunkResumeTests {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun ephemeralPolicy_isBoundedToTwentyDays() {
        assertTrue(EphemeralBufferPolicy.ENABLED)
        assertEquals(20L * 24L * 60L * 60L * 1000L, EphemeralBufferPolicy.TTL_MS)
        assertEquals(480L * 60L * 60L * 1000L, EphemeralBufferPolicy.TTL_MS)
        val now = 1_000_000L
        val expiresAt = EphemeralBufferPolicy.expiresAt(now)
        assertFalse(EphemeralBufferPolicy.isExpired(expiresAt, now + 1_000L))
        // A 5-day-late download is still inside the retention window.
        assertFalse(EphemeralBufferPolicy.isExpired(expiresAt, now + 5L * 24L * 60L * 60L * 1000L))
        assertTrue(EphemeralBufferPolicy.isExpired(expiresAt, now + EphemeralBufferPolicy.TTL_MS + 1L))
        assertEquals(479L, EphemeralBufferPolicy.remainingHours(expiresAt, now + 3_600_000L))
    }

    @Test
    fun downloadFiveDaysLater_stillSucceedsAndPurgesImmediately() = runTest {
        val bucket = tempFolder.newFolder("bucket_late")
        val cloud = FakeEphemeralR2(bucket)
        val vikramDao = InMemoryFileTransferDao()
        val vikramSignaling = CopyOnWriteArrayList<SignalingMessage>()

        val vikram = buildRepo(
            filesDir = tempFolder.newFolder("vikram_late_files"),
            cacheDir = tempFolder.newFolder("vikram_late_cache"),
            nxId = "NX-VIKRAM",
            dao = vikramDao,
            cloud = cloud,
            isPeerOnline = { true },
            isTransportConnected = { true },
            signalingSender = { msg -> vikramSignaling.add(msg); true }
        ).apply { sessionTokenProvider = { "vikram-token" } }

        // File was published 5 days ago inside the 30-day window: plenty of retention remains.
        val payload = buildEphemeralPayload(
            transferId = 5555L,
            fileName = "five_days_later.pdf",
            bucketDir = bucket,
            expiresAt = System.currentTimeMillis() + 2L * 24L * 60L * 60L * 1000L
        )
        assertTrue(vikram.handleIncomingR2FallbackPayload(payload, "NX-ALICE").isSuccess)
        assertEquals("OFFERED", vikramDao.getTransferById(5555L)?.status)
        assertEquals(0, cloud.downloadCalls.get())

        val accepted = vikram.acceptTransfer(5555L)
        assertTrue("5-day-late download must succeed: ${accepted.exceptionOrNull()?.message}", accepted.isSuccess)
        assertEquals(1, cloud.downloadCalls.get())
        assertEquals(1, cloud.purgeCalls.get())
        assertTrue(cloud.bucketFiles().none { it.name == "payload_5555.enc" })
        assertEquals(0, vikramSignaling.count { it is SignalingMessage.FileReRequest })
    }

    @Test
    fun offlineRecipient_senderGetsImmediateSentTick_withSingleEphemeralUpload() = runTest {
        val cloud = FakeEphemeralR2(tempFolder.newFolder("bucket_send"))
        val dao = InMemoryFileTransferDao()
        val relayed = CopyOnWriteArrayList<String>()

        val alice = buildRepo(
            filesDir = tempFolder.newFolder("alice_files"),
            cacheDir = tempFolder.newFolder("alice_cache"),
            nxId = "NX-ALICE",
            dao = dao,
            cloud = cloud,
            isPeerOnline = { false },
            isTransportConnected = { true },
            signalingSender = { true }
        ).apply {
            sessionTokenProvider = { "alice-token" }
            r2RelayPacketSender = { _, payloadJson -> relayed.add(payloadJson); true }
        }

        val photo = File(tempFolder.newFolder("gallery"), "async_photo.jpg").apply {
            writeBytes(buildValidJpegBytes())
        }

        val result = alice.initiateTransferFromFile(
            conversationId = "NX-ALICE_NX-VIKRAM",
            recipientNxId = "NX-VIKRAM",
            sourceFile = photo,
            fileName = "async_photo.jpg"
        )
        assertTrue(result.isSuccess)
        val transferId = result.getOrThrow()

        // Sender must NOT wait: bubble immediately shows ✓ (Sent) with zero P2P peer.
        assertEquals("SENT", dao.getTransferById(transferId)?.status)
        assertEquals(1, cloud.uploadCalls.get())
        assertEquals(1, relayed.size)
        assertTrue(relayed.first().contains("expiresAt"))
    }

    @Test
    fun interruptedAt45Percent_resumesFromExactByte_andPurgesOnlyAfterComplete() = runTest {
        val bucket = tempFolder.newFolder("bucket_resume")
        val cloud = FakeEphemeralR2(bucket)
        val vikramDao = InMemoryFileTransferDao()

        val vikram = buildRepo(
            filesDir = tempFolder.newFolder("vikram_resume_files"),
            cacheDir = tempFolder.newFolder("vikram_resume_cache"),
            nxId = "NX-VIKRAM",
            dao = vikramDao,
            cloud = cloud,
            isPeerOnline = { true },
            isTransportConnected = { true },
            signalingSender = { true }
        ).apply { sessionTokenProvider = { "vikram-token" } }

        val payload = buildEphemeralPayload(
            transferId = 6666L,
            fileName = "resume_45.jpg",
            bucketDir = bucket,
            expiresAt = System.currentTimeMillis() + 5L * 24L * 60L * 60L * 1000L
        )
        assertTrue(vikram.handleIncomingR2FallbackPayload(payload, "NX-ALICE").isSuccess)

        val cipherFile = File(bucket, "payload_6666.enc")
        val cipherSize = cipherFile.length()
        val interruptAt = (cipherSize * 45L) / 100L
        cloud.interruptAfterBytes = interruptAt

        // 1st tap: network drops around 45% -> progress preserved, nothing purged.
        val firstAttempt = vikram.acceptTransfer(6666L)
        assertTrue(firstAttempt.isFailure)
        val paused = vikramDao.getTransferById(6666L)!!
        assertEquals("PAUSED_DOWNLOAD", paused.status)
        assertEquals("PARTIAL_DOWNLOAD", paused.securityState)
        assertEquals(interruptAt, paused.transferredBytes)
        assertEquals(0, cloud.purgeCalls.get())
        assertTrue(cipherFile.exists())
        val partFile = File(tempFolder.root, "vikram_resume_files").walk().first {
            it.name.endsWith(".enc.part")
        }
        assertEquals(interruptAt, partFile.length())

        // 2nd tap: resumes from the exact byte offset (Range), then completes + verifies + purges.
        cloud.interruptAfterBytes = -1L
        val resumed = vikram.acceptTransfer(6666L)
        assertTrue("Resume must succeed: ${resumed.exceptionOrNull()?.message}", resumed.isSuccess)
        assertEquals(interruptAt, cloud.requestedRanges.last())
        assertEquals(1, cloud.purgeCalls.get())
        assertFalse(cipherFile.exists())
        val finished = vikramDao.getTransferById(6666L)!!
        assertEquals("SCAN_PASSED", finished.status)
        assertFalse(partFile.exists())
    }

    @Test
    fun expiredSignedUrl_refreshesAndResumesFromSameOffset_neverRestartsAtZero() = runTest {
        val bucket = tempFolder.newFolder("bucket_forbidden")
        val cloud = FakeEphemeralR2(bucket)
        val vikramDao = InMemoryFileTransferDao()

        val vikram = buildRepo(
            filesDir = tempFolder.newFolder("vikram_forbidden_files"),
            cacheDir = tempFolder.newFolder("vikram_forbidden_cache"),
            nxId = "NX-VIKRAM",
            dao = vikramDao,
            cloud = cloud,
            isPeerOnline = { true },
            isTransportConnected = { true },
            signalingSender = { true }
        ).apply { sessionTokenProvider = { "vikram-token" } }

        val payload = buildEphemeralPayload(
            transferId = 8888L,
            fileName = "forbidden_45.jpg",
            bucketDir = bucket,
            expiresAt = System.currentTimeMillis() + 5L * 24L * 60L * 60L * 1000L
        )
        assertTrue(vikram.handleIncomingR2FallbackPayload(payload, "NX-ALICE").isSuccess)

        val cipherFile = File(bucket, "payload_8888.enc")
        val forbiddenAt = (cipherFile.length() * 45L) / 100L
        cloud.forbiddenAfterBytes = forbiddenAt

        val result = vikram.acceptTransfer(8888L)
        assertTrue("403 must be recovered: ${result.exceptionOrNull()?.message}", result.isSuccess)
        assertEquals(1, cloud.refreshCalls.get())
        assertEquals(forbiddenAt, cloud.requestedRanges[1]) // same byte offset, not 0
        assertEquals(1, cloud.purgeCalls.get())
        val finished = vikramDao.getTransferById(8888L)!!
        assertEquals("SCAN_PASSED", finished.status)
    }

    @Test
    fun ipChangeDuringDownload_autoResumesOnSameTap_andPurgesOnlyAfterComplete() = runTest {
        val bucket = tempFolder.newFolder("bucket_handoff")
        val cloud = FakeEphemeralR2(bucket)
        val vikramDao = InMemoryFileTransferDao()

        val vikram = buildRepo(
            filesDir = tempFolder.newFolder("vikram_handoff_files"),
            cacheDir = tempFolder.newFolder("vikram_handoff_cache"),
            nxId = "NX-VIKRAM",
            dao = vikramDao,
            cloud = cloud,
            isPeerOnline = { true },
            isTransportConnected = { true },
            signalingSender = { true }
        ).apply { sessionTokenProvider = { "vikram-token" } }

        val payload = buildEphemeralPayload(
            transferId = 7777L,
            fileName = "handoff_45.jpg",
            bucketDir = bucket,
            expiresAt = System.currentTimeMillis() + 5L * 24L * 60L * 60L * 1000L
        )
        assertTrue(vikram.handleIncomingR2FallbackPayload(payload, "NX-ALICE").isSuccess)

        val cipherFile = File(bucket, "payload_7777.enc")
        val interruptAt = (cipherFile.length() * 45L) / 100L
        cloud.interruptAfterBytes = interruptAt
        cloud.interruptOnce = true // Wi-Fi -> 5G handover: socket dies once, new IP works

        // A single tap must recover automatically: no failure surfaced, no reset to 0%.
        val result = vikram.acceptTransfer(7777L)
        assertTrue("handover must auto-resume: ${result.exceptionOrNull()?.message}", result.isSuccess)

        assertEquals(2, cloud.downloadCalls.get()) // stale socket dropped + immediate Range re-issue
        assertEquals(interruptAt, cloud.requestedRanges[1]) // resumed from the exact staged byte
        assertEquals(1, cloud.purgeCalls.get())
        assertFalse(cipherFile.exists())
        val finished = vikramDao.getTransferById(7777L)!!
        assertEquals("SCAN_PASSED", finished.status)
    }

    @Test
    fun recipient_downloadsNothingUntilTappingDownload_thenPurgesCloudCopy() = runTest {
        val bucket = tempFolder.newFolder("bucket_flow")
        val cloud = FakeEphemeralR2(bucket)
        val aliceDao = InMemoryFileTransferDao()
        val relayed = CopyOnWriteArrayList<String>()

        val alice = buildRepo(
            filesDir = tempFolder.newFolder("alice_files2"),
            cacheDir = tempFolder.newFolder("alice_cache2"),
            nxId = "NX-ALICE",
            dao = aliceDao,
            cloud = cloud,
            isPeerOnline = { false },
            isTransportConnected = { true },
            signalingSender = { true }
        ).apply {
            sessionTokenProvider = { "alice-token" }
            r2RelayPacketSender = { _, payloadJson -> relayed.add(payloadJson); true }
        }

        val jpeg = File(tempFolder.newFolder("gallery2"), "async_flow.jpg").apply {
            writeBytes(buildValidJpegBytes())
        }
        val transferId = alice.initiateTransferFromFile(
            conversationId = "NX-ALICE_NX-VIKRAM",
            recipientNxId = "NX-VIKRAM",
            sourceFile = jpeg,
            fileName = "async_flow.jpg"
        ).getOrThrow()

        val vikramDao = InMemoryFileTransferDao()
        val vikramSignaling = CopyOnWriteArrayList<SignalingMessage>()
        val vikram = buildRepo(
            filesDir = tempFolder.newFolder("vikram_files"),
            cacheDir = tempFolder.newFolder("vikram_cache"),
            nxId = "NX-VIKRAM",
            dao = vikramDao,
            cloud = cloud,
            isPeerOnline = { true },
            isTransportConnected = { true },
            signalingSender = { msg -> vikramSignaling.add(msg); true }
        ).apply { sessionTokenProvider = { "vikram-token" } }

        val offerRes = vikram.handleIncomingR2FallbackPayload(relayed.first(), "NX-ALICE")
        assertTrue(offerRes.isSuccess)

        val offered = vikramDao.getTransferById(transferId)
        assertNotNull(offered)
        assertEquals("OFFERED", offered!!.status)
        assertEquals("AWAITING_DOWNLOAD", offered.securityState)
        assertEquals("", offered.localUri)
        assertTrue(offered.expiryTimestamp > 0L)
        assertEquals("Metadata card must not download anything", 0, cloud.downloadCalls.get())
        assertTrue(
            "No quarantine file may exist before tapping Download",
            File(tempFolder.root, "vikram_files").walk().none { it.name.startsWith("quarantine_") }
        )

        // Recipient taps Download -> download + verify + scan, then the cloud blob is deleted instantly.
        val accepted = vikram.acceptTransfer(transferId)
        assertTrue("Download should succeed: ${accepted.exceptionOrNull()?.message}", accepted.isSuccess)
        assertEquals(1, cloud.downloadCalls.get())
        assertEquals("Ephemeral cloud copy must be purged right after download", 1, cloud.purgeCalls.get())
        assertTrue(cloud.bucketFiles().isEmpty())

        val after = vikramDao.getTransferById(transferId)
        assertFalse(after!!.securityState == "AWAITING_DOWNLOAD")
        assertEquals("PASSED", after.senderScanReported)
        assertTrue("Recipient-side scan must have run", after.scanProgressPercent >= 0)
    }

    @Test
    fun expiredOffer_neverDownloads_andRequestsFreshCopyFromSender() = runTest {
        val cloud = FakeEphemeralR2(tempFolder.newFolder("bucket_expired"))
        val vikramDao = InMemoryFileTransferDao()
        val vikramSignaling = CopyOnWriteArrayList<SignalingMessage>()

        val vikram = buildRepo(
            filesDir = tempFolder.newFolder("vikram_files2"),
            cacheDir = tempFolder.newFolder("vikram_cache2"),
            nxId = "NX-VIKRAM",
            dao = vikramDao,
            cloud = cloud,
            isPeerOnline = { true },
            isTransportConnected = { true },
            signalingSender = { msg -> vikramSignaling.add(msg); true }
        ).apply { sessionTokenProvider = { "vikram-token" } }

        val expiredPayload = JSONObject().apply {
            put("type", "R2_MEDIA_FALLBACK")
            put("transferId", 4242L)
            put("conversationId", "NX-ALICE_NX-VIKRAM")
            put("fileName", "expired.pdf")
            put("fileSizeBytes", 2048L)
            put("fileHash", "a".repeat(64))
            put("objectKey", "ephemeral/expired.enc")
            put("downloadUrl", "https://ephemeral.invalid/expired.enc")
            put("cipherHash", "b".repeat(64))
            put("mediaKeyBase64", java.util.Base64.getEncoder().encodeToString(ByteArray(32)))
            put("ivBase64", java.util.Base64.getEncoder().encodeToString(ByteArray(12)))
            put("expiresAt", System.currentTimeMillis() - 60_000L)
        }.toString()

        assertTrue(vikram.handleIncomingR2FallbackPayload(expiredPayload, "NX-ALICE").isSuccess)
        assertEquals("OFFERED", vikramDao.getTransferById(4242L)?.status)

        val accepted = vikram.acceptTransfer(4242L)
        assertTrue(accepted.isFailure)
        assertEquals("Expired offer must never download", 0, cloud.downloadCalls.get())

        val after = vikramDao.getTransferById(4242L)
        assertEquals("WAITING_FOR_SENDER", after?.status)
        assertEquals("WAITING_FOR_SENDER_SYNC", after?.securityState)
        assertEquals(1, vikramSignaling.count { it is SignalingMessage.FileReRequest })
        assertEquals("SILENT_P2P_PULL", vikramSignaling.filterIsInstance<SignalingMessage.FileReRequest>().first().action)
    }

    // =========================================================================
    // Helpers & fakes
    // =========================================================================

    private fun buildRepo(
        filesDir: File,
        cacheDir: File,
        nxId: String,
        dao: InMemoryFileTransferDao,
        cloud: R2MediaFallbackService,
        isPeerOnline: (String) -> Boolean,
        isTransportConnected: () -> Boolean,
        signalingSender: (SignalingMessage) -> Boolean
    ): P2PTransferRepositoryImpl {
        val ctx: Context = object : ContextWrapper(null) {
            override fun getFilesDir(): File = filesDir
            override fun getCacheDir(): File = cacheDir
            override fun getApplicationContext(): Context = this
        }
        return P2PTransferRepositoryImpl(
            context = ctx,
            transferDao = dao,
            signalingClient = SignalingClient(),
            webRtcClient = null,
            secureStorage = SecureStorage(context = null, testPrefs = InMemorySharedPrefs(nxId)).apply {
                saveActiveNxId(nxId)
            },
            r2FallbackService = cloud,
            quarantineVaultManager = QuarantineVaultManager(
                baseDir = filesDir,
                masterKeyProvider = { KeyGenerator.getInstance("AES").apply { init(256) }.generateKey() }
            ),
            localMediaSandboxManager = LocalMediaSandboxManager(baseDir = filesDir),
            mediaSecurityScanner = OnDeviceMediaSecurityScanner(context = null),
            outboxQueueManager = ChatOutboxQueueManager(sequenceOrderingDao = InMemorySeqDao()),
            isRecipientOnlineOverride = isPeerOnline,
            isTransportConnectedOverride = isTransportConnected,
            signalingSender = signalingSender
        )
    }

    /** Encrypts [bucketDir] content and builds the E2EE metadata payload used by the ephemeral buffer. */
    private fun buildEphemeralPayload(
        transferId: Long,
        fileName: String,
        bucketDir: File,
        expiresAt: Long
    ): String {
        val plainBytes = buildValidJpegBytes() + ByteArray(200 * 1024) { (it % 251).toByte() }
        val plain = File(bucketDir, "plain_$transferId.bin").apply { writeBytes(plainBytes) }
        val encOut = File(bucketDir, "payload_$transferId.enc")
        val enc = BlindMediaVaultEngine.encryptMediaStream(plain, encOut)
        plain.delete()
        val b64 = java.util.Base64.getEncoder()
        return JSONObject().apply {
            put("type", "R2_MEDIA_FALLBACK")
            put("transferId", transferId)
            put("conversationId", "NX-ALICE_NX-VIKRAM")
            put("fileName", fileName)
            put("fileSizeBytes", plainBytes.size.toLong())
            put("fileHash", sha256HexOf(plainBytes))
            put("objectKey", encOut.name)
            put("downloadUrl", "https://ephemeral.nexa.local/${encOut.name}")
            put("cipherHash", enc.cipherHash)
            put("mediaKeyBase64", b64.encodeToString(enc.mediaKey))
            put("ivBase64", b64.encodeToString(enc.iv))
            put("expiresAt", expiresAt)
        }.toString()
    }

    private fun sha256HexOf(bytes: ByteArray): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        return digest.digest(bytes).joinToString("") { "%02x".format(it) }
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

    /** Self-destructing encrypted blob bucket used by the ephemeral-buffer flow. */
    private class FakeEphemeralR2(private val bucketDir: File) : R2MediaFallbackService {
        val uploadCalls = AtomicInteger(0)
        val downloadCalls = AtomicInteger(0)
        val purgeCalls = AtomicInteger(0)
        /** Simulates a network drop after this many bytes; -1 disables it. */
        @Volatile var interruptAfterBytes: Long = -1L
        /** Simulates a one-off IP/interface handover (stale socket) instead of a permanent outage. */
        @Volatile var interruptOnce: Boolean = false
        /** Simulates an expired signed URL (HTTP 403) after this many bytes; -1 disables it. */
        @Volatile var forbiddenAfterBytes: Long = -1L
        val requestedRanges = CopyOnWriteArrayList<Long>()
        val refreshCalls = AtomicInteger(0)
        private val objects = mutableMapOf<String, File>()

        override suspend fun refreshDownloadUrl(sessionToken: String, objectKey: String): Result<String> {
            refreshCalls.incrementAndGet()
            return Result.success("https://blob.example/fresh/$objectKey")
        }

        override suspend fun downloadCiphertextResumable(
            downloadUrl: String,
            destinationCipherFile: File,
            rangeStart: Long,
            stallTimeoutMs: Long,
            onProgress: ((bytesReceived: Long, totalExpectedBytes: Long) -> Unit)?
        ): Result<File> {
            downloadCalls.incrementAndGet()
            requestedRanges.add(rangeStart)
            val stored = objects[downloadUrl] ?: File(bucketDir, downloadUrl.substringAfterLast('/'))
            if (!stored.exists()) return Result.failure(IllegalStateException("ephemeral blob gone"))
            val append = rangeStart > 0L
            var written = if (append) rangeStart else 0L
            java.io.FileOutputStream(destinationCipherFile, append).use { out ->
                java.io.FileInputStream(stored).use { input ->
                    input.channel.position(written)
                    val buffer = ByteArray(8192)
                    var n: Int
                    while (input.read(buffer).also { n = it } != -1) {
                        val forbidden = forbiddenAfterBytes
                        if (forbidden in 0..(written + n - 1)) {
                            val allowed = (forbidden - written).toInt().coerceAtLeast(0)
                            if (allowed > 0) out.write(buffer, 0, allowed)
                            out.flush()
                            out.fd.sync()
                            forbiddenAfterBytes = -1L
                            return Result.failure(
                                com.nexa.app.data.remote.media.HttpStatusException(403, "signed URL expired mid-transfer")
                            )
                        }
                        val limit = interruptAfterBytes
                        if (limit in 0..(written + n - 1)) {
                            val allowed = (limit - written).toInt().coerceAtLeast(0)
                            if (allowed > 0) out.write(buffer, 0, allowed)
                            out.flush()
                            out.fd.sync()
                            if (interruptOnce) interruptAfterBytes = -1L
                            return Result.failure(java.io.IOException("simulated network handover drop at 45%"))
                        }
                        out.write(buffer, 0, n)
                        written += n
                        onProgress?.invoke(written, stored.length())
                    }
                }
            }
            return Result.success(destinationCipherFile)
        }

        fun bucketFiles(): List<File> = bucketDir.listFiles()?.toList().orEmpty()

        override suspend fun requestUploadTicket(
            sessionToken: String,
            nxId: String,
            sizeBytes: Long,
            cipherHash: String
        ): Result<UploadTicketResponse> {
            val key = "ephemeral_${UUID.randomUUID()}.enc"
            return Result.success(
                UploadTicketResponse(
                    status = "TICKET_ISSUED",
                    objectKey = key,
                    uploadUrl = "https://ephemeral.nexa.local/$key",
                    expiresInSecs = 900,
                    maxAllowedBytes = 100L * 1024L * 1024L,
                    ttlPolicy = "EPHEMERAL_24H",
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
            objects[uploadUrl] = stored
            onProgress?.invoke(stored.length(), stored.length())
            return Result.success(Unit)
        }

        override suspend fun downloadEncryptedBlob(
            downloadUrl: String,
            destinationFile: File,
            onProgress: ((bytesRead: Long, totalBytes: Long) -> Unit)?
        ): Result<File> {
            downloadCalls.incrementAndGet()
            val stored = objects[downloadUrl] ?: File(bucketDir, downloadUrl.substringAfterLast('/'))
            if (!stored.exists()) return Result.failure(IllegalStateException("ephemeral blob gone"))
            stored.copyTo(destinationFile, overwrite = true)
            onProgress?.invoke(destinationFile.length(), destinationFile.length())
            return Result.success(destinationFile)
        }

        override suspend fun sendPurgeAck(
            sessionToken: String,
            objectKey: String,
            recipientNxId: String
        ): Result<PurgeAckResponse> {
            purgeCalls.incrementAndGet()
            File(bucketDir, objectKey).delete()
            return Result.success(
                PurgeAckResponse(
                    status = "PURGED",
                    objectKey = objectKey,
                    retainedBytes = 0L,
                    storageCost = "₹0",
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
            uploadCalls.incrementAndGet()
            val encOut = File.createTempFile("eph_enc_", ".enc", bucketDir)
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
            val encTmp = File.createTempFile("eph_dl_", ".enc", bucketDir)
            downloadEncryptedBlob(downloadUrl, encTmp, onProgress).getOrThrow()
            val ok = BlindMediaVaultEngine.decryptMediaStream(
                encryptedSourceFile = encTmp,
                destinationPlainFile = destinationDecryptedFile,
                mediaKey = mediaKey,
                iv = iv,
                expectedCipherHash = expectedCipherHash
            )
            encTmp.delete()
            return if (ok) Result.success(destinationDecryptedFile)
            else Result.failure(SecurityException("Ciphertext hash or GCM tag verification failed"))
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
        override suspend fun insertTransfer(transfer: TransferEntity): Long {
            state.value = state.value + (transfer.transferId to transfer); return 1L
        }
        override suspend fun updateTransferProgress(transferId: Long, chunksCompleted: Int, status: String): Int {
            val c = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to c.copy(chunksCompleted = chunksCompleted, status = status)); return 1
        }
        override suspend fun updateStatus(transferId: Long, status: String): Int {
            val c = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to c.copy(status = status)); return 1
        }
        override suspend fun updateTransferStatusMonotonic(transferId: Long, targetStatus: String, targetRank: Int): Int {
            val c = state.value[transferId] ?: return 0
            return if (MessageStatus.monotonicRank(c.status) < targetRank) {
                state.value = state.value + (transferId to c.copy(status = targetStatus)); 1
            } else 0
        }
        override suspend fun getUnreadIncomingTransfers(conversationId: String): List<TransferEntity> = emptyList()
        override suspend fun markIncomingTransfersAsRead(conversationId: String): Int = 0
        override suspend fun updateStageProgress(
            transferId: Long,
            stage: String,
            progressPercent: Int,
            transferredBytes: Long,
            status: String
        ): Int {
            val c = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to c.copy(
                transferStage = stage,
                progressPercent = progressPercent,
                transferredBytes = transferredBytes,
                status = status
            )); return 1
        }
        override suspend fun updateScanProgress(transferId: Long, stage: String, scanProgressPercent: Int): Int {
            val c = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to c.copy(transferStage = stage, scanProgressPercent = scanProgressPercent)); return 1
        }
        override suspend fun updateTransferStage(transferId: Long, stage: String): Int {
            val c = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to c.copy(transferStage = stage)); return 1
        }
        override suspend fun updateLocalUriAndStatus(transferId: Long, localUri: String, status: String): Int {
            val c = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to c.copy(localUri = localUri, status = status)); return 1
        }
        override suspend fun updateSecurityState(transferId: Long, securityState: String): Int {
            val c = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to c.copy(securityState = securityState)); return 1
        }
        override suspend fun markScanning(transferId: Long): Int {
            val c = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to c.copy(status = "VERIFYING", securityState = "SCANNING")); return 1
        }
        override suspend fun updateScanResult(
            transferId: Long,
            securityState: String,
            scanResult: String,
            threatDetails: String?
        ): Int {
            val c = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to c.copy(
                securityState = securityState,
                scanResult = scanResult,
                threatDetails = threatDetails
            )); return 1
        }
        override suspend fun updateFileClassification(transferId: Long, classification: String): Int {
            val c = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to c.copy(fileClassification = classification)); return 1
        }
        override suspend fun updateExplicitAcceptance(transferId: Long, accepted: Boolean, securityState: String): Int {
            val c = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to c.copy(isExplicitlyAccepted = accepted, securityState = securityState)); return 1
        }
        override suspend fun updateQuarantinePath(transferId: Long, quarantinePath: String?): Int {
            val c = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to c.copy(quarantinePath = quarantinePath)); return 1
        }
        override suspend fun markReleased(transferId: Long, localUri: String): Int {
            val c = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to c.copy(
                localUri = localUri,
                status = "COMPLETED",
                securityState = "RELEASED",
                transferStage = "VERIFIED_COMPLETE",
                progressPercent = 100,
                isExplicitlyAccepted = true,
                quarantinePath = null
            ))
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
        override suspend fun updateStageAndSecurity(
            transferId: Long,
            stage: String,
            progressPercent: Int,
            transferredBytes: Long,
            status: String,
            securityState: String
        ): Int {
            val c = state.value[transferId] ?: return 0
            state.value = state.value + (transferId to c.copy(
                transferStage = stage,
                progressPercent = progressPercent,
                transferredBytes = transferredBytes,
                status = status,
                securityState = securityState
            ))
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
}
