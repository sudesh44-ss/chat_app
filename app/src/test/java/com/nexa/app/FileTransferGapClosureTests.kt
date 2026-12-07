package com.nexa.app

import com.nexa.app.core.group.GroupMediaCategory
import com.nexa.app.core.group.GroupMediaPolicy
import com.nexa.app.core.security.ChunkIntegrityVerifier
import com.nexa.app.core.security.ChunkVerificationResult
import com.nexa.app.core.security.FileSecurityManager
import com.nexa.app.core.security.LocalMediaSandboxManager
import com.nexa.app.core.security.OnDeviceMediaSecurityScanner
import com.nexa.app.core.security.QuarantineVaultManager
import com.nexa.app.core.security.SecurityPolicyManager
import com.nexa.app.core.sync.BootResumePlanner
import com.nexa.app.core.transfer.ChunkChecksum
import com.nexa.app.core.transfer.StorageHeadroomPolicy
import com.nexa.app.core.transfer.TransferLimits
import com.nexa.app.core.transfer.VaultDedupIndex
import com.nexa.app.core.webrtc.FileChunk
import com.nexa.app.data.remote.signaling.SignalingMessage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.MessageDigest

/**
 * Gap-closure audit for the 23-scenario file-sharing reference sheet.
 *
 * Covers the wiring that was missing before the audit: 100 MB ceiling consistency, the
 * `fileSize + 200 MB` storage guard, per-frame CRC32 + targeted repair, boot resume planning and
 * content-addressed vault dedup.
 */
class FileTransferGapClosureTests {

    // ---------- #17: one 100 MB ceiling everywhere ----------

    @Test
    fun fileSizeCeiling_is100MbAcrossAllTransferPaths() {
        assertEquals(100L * 1024L * 1024L, TransferLimits.MAX_FILE_BYTES)
        assertEquals(TransferLimits.MAX_FILE_BYTES, FileSecurityManager.MAX_FILE_SIZE_BYTES)
        assertEquals(TransferLimits.MAX_FILE_BYTES, OnDeviceMediaSecurityScanner.MAX_FILE_SIZE_BYTES)
        assertEquals(TransferLimits.MAX_FILE_BYTES, QuarantineVaultManager.MAX_FILE_SIZE_BYTES)
        assertEquals(TransferLimits.MAX_FILE_BYTES, SecurityPolicyManager.MAX_FILE_SIZE_BYTES)
        assertEquals(TransferLimits.MAX_FILE_BYTES, LocalMediaSandboxManager.MAX_FILE_SIZE_BYTES)
        assertEquals(TransferLimits.MAX_FILE_BYTES, GroupMediaPolicy.MAX_FILE_BYTES)
    }

    // ---------- #15: storage guard is `fileSize + 200 MB` (or 1.5x, whichever is stricter) ----------

    @Test
    fun storageGuard_requiresFileSizePlus200Mb() {
        val small = 5L * 1024L * 1024L
        assertEquals(small + StorageHeadroomPolicy.MIN_FREE_MARGIN_BYTES, StorageHeadroomPolicy.requiredFreeBytes(small))

        val large = 100L * 1024L * 1024L
        assertEquals(large + StorageHeadroomPolicy.MIN_FREE_MARGIN_BYTES, StorageHeadroomPolicy.requiredFreeBytes(large))

        assertTrue(
            StorageHeadroomPolicy.hasSufficientStorage(
                availableBytes = large + StorageHeadroomPolicy.MIN_FREE_MARGIN_BYTES,
                fileSizeBytes = large
            )
        )
        assertFalse(
            StorageHeadroomPolicy.hasSufficientStorage(
                availableBytes = large + StorageHeadroomPolicy.MIN_FREE_MARGIN_BYTES - 1,
                fileSizeBytes = large
            )
        )
    }

    @Test
    fun storageGuard_usesStricterOfMultiplierAndMargin() {
        // 400 MB file: 1.5x (600 MB) is stricter than +200 MB (600 MB) - equal here.
        val fourHundred = 400L * 1024L * 1024L
        assertEquals(600L * 1024L * 1024L, StorageHeadroomPolicy.requiredFreeBytes(fourHundred))

        // Zero/unknown size still needs the 200 MB working margin.
        assertEquals(StorageHeadroomPolicy.MIN_FREE_MARGIN_BYTES, StorageHeadroomPolicy.requiredFreeBytes(0L))
    }

    // ---------- #22: per-frame CRC32 + only that chunk re-requested ----------

    @Test
    fun fileChunk_serializesCrcAndDetectsBitFlip() {
        val payload = ByteArray(4096) { (it % 251).toByte() }
        val chunk = FileChunk(transferId = 7L, chunkIndex = 3, isEof = false, data = payload)
        val wire = chunk.serialize().array()

        val decoded = FileChunk.deserialize(ByteBuffer.wrap(wire))
        assertTrue(decoded.hasCrc)
        assertTrue(decoded.crcValid)
        assertEquals(3, decoded.chunkIndex)
        assertTrue(payload.contentEquals(decoded.data))
        assertEquals(ChunkChecksum.crc32(payload), decoded.expectedCrc32)

        // Flip one payload byte after the header: CRC must catch it.
        wire[FileChunk.HEADER_SIZE + 10] = (wire[FileChunk.HEADER_SIZE + 10].toInt() xor 0x01).toByte()
        val corrupted = FileChunk.deserialize(ByteBuffer.wrap(wire))
        assertTrue(corrupted.hasCrc)
        assertFalse(corrupted.crcValid)
        assertEquals(3, corrupted.chunkIndex)
    }

    @Test
    fun fileChunk_legacyFrameWithoutMagicStillParses() {
        val payload = ByteArray(16) { it.toByte() }
        val legacy = ByteBuffer.allocate(FileChunk.LEGACY_HEADER_SIZE + payload.size)
        legacy.putLong(9L)
        legacy.putInt(1)
        legacy.put(0)
        legacy.put(payload)
        legacy.flip()

        val decoded = FileChunk.deserialize(legacy)
        assertFalse(decoded.hasCrc)
        assertTrue(decoded.crcValid)
        assertEquals(9L, decoded.transferId)
        assertEquals(1, decoded.chunkIndex)
        assertTrue(payload.contentEquals(decoded.data))
    }

    @Test
    fun chunkVerifier_corruptFrameIsRepairableWithoutKillingTheTransfer() {
        val verifier = ChunkIntegrityVerifier()
        verifier.registerSession(
            transferId = 42L,
            senderNxId = "NX-SENDER",
            recipientNxId = "NX-RECEIVER",
            expectedTotalChunks = 2,
            expectedTotalBytes = 128L,
            expectedFileHash = "ab".repeat(32)
        )

        val corrupt = FileChunk(
            transferId = 42L,
            chunkIndex = 1,
            isEof = false,
            data = ByteArray(64),
            hasCrc = true,
            expectedCrc32 = 0L,
            crcValid = false
        )
        val corruptResult = verifier.verifyChunk(corrupt, "NX-SENDER", "NX-RECEIVER")
        assertEquals(ChunkVerificationResult.CorruptChunk(listOf(1)), corruptResult)

        // The same chunk was never marked received, so a valid resend is accepted.
        val repaired = FileChunk(
            transferId = 42L,
            chunkIndex = 1,
            isEof = false,
            data = ByteArray(64),
            hasCrc = true,
            expectedCrc32 = ChunkChecksum.crc32(ByteArray(64)),
            crcValid = true
        )
        assertEquals(
            ChunkVerificationResult.Valid,
            verifier.verifyChunk(repaired, "NX-SENDER", "NX-RECEIVER")
        )
        // ...and a second copy of the repaired frame is treated as a duplicate.
        assertEquals(
            ChunkVerificationResult.DuplicateOrReplayed,
            verifier.verifyChunk(repaired, "NX-SENDER", "NX-RECEIVER")
        )
    }

    @Test
    fun signaling_requestChunksRoundTrips() {
        val request = SignalingMessage.RequestChunks(
            transferId = 123L,
            chunkIndices = listOf(9, 3, 9, 1),
            senderNxId = "NX-RECEIVER",
            recipientNxId = "NX-SENDER"
        )
        val parsed = SignalingMessage.fromJson(request.toJson().toString())
        assertTrue(parsed is SignalingMessage.RequestChunks)
        val parsedRequest = parsed as SignalingMessage.RequestChunks
        assertEquals(123L, parsedRequest.transferId)
        assertEquals(listOf(1, 3, 9), parsedRequest.chunkIndices)
        assertEquals("REQUEST_CHUNKS", parsedRequest.action)
    }

    // ---------- #19: boot resume ----------

    @Test
    fun bootResume_mapsPersistedRowsAndFiltersCompletedStatuses() {
        val partial = BootResumePlanner.fromTransfer(
            transferId = "11",
            isIncoming = true,
            status = "PAUSED_DOWNLOAD",
            transferredBytes = 45_000L,
            chunksCompleted = 0,
            totalBytes = 100_000L,
            createdAtMs = 1_000L
        )
        assertNotNull(partial)
        assertEquals(45_000L, partial!!.transferredBytes)

        val completed = BootResumePlanner.fromTransfer(
            transferId = "12",
            isIncoming = true,
            status = "COMPLETED",
            transferredBytes = 100_000L,
            chunksCompleted = 2,
            totalBytes = 100_000L,
            createdAtMs = 1_000L
        )
        assertNull(completed)

        val chunkFallback = BootResumePlanner.fromTransfer(
            transferId = "13",
            isIncoming = false,
            status = "TRANSFERRING",
            transferredBytes = 0L,
            chunksCompleted = 2,
            totalBytes = 200_000L,
            createdAtMs = 1_000L
        )
        assertEquals(2L * 64L * 1024L, chunkFallback!!.transferredBytes)
    }

    @Test
    fun bootResume_expiredPartialIsMarkedExpiredNotResumed() {
        val now = 30L * 24 * 60 * 60 * 1000
        val expired = BootResumePlanner.fromTransfer(
            transferId = "21",
            isIncoming = true,
            status = "PAUSED_DOWNLOAD",
            transferredBytes = 50L,
            chunksCompleted = 0,
            totalBytes = 100L,
            createdAtMs = now - BootResumePlanner.BUFFER_TTL_MS - 1
        )!!
        assertTrue(BootResumePlanner.resumePlan(listOf(expired), now).isEmpty())
        assertEquals(listOf("21"), BootResumePlanner.expiredTransfers(listOf(expired), now).map { it.transferId })
    }

    // ---------- group single-upload: backend sees only a coarse category ----------

    @Test
    fun groupMediaCategory_registeredDescriptorIsCoarse() {
        assertEquals("IMAGE", GroupMediaCategory.fromMimeType("image/jpeg", "holiday-picture.jpg").wireName)
        assertEquals("VIDEO", GroupMediaCategory.fromMimeType("video/mp4", "clip.mp4").wireName)
        assertEquals("PDF", GroupMediaCategory.fromMimeType("application/pdf", "contract.pdf").wireName)
        assertEquals("DOCUMENT", GroupMediaCategory.fromMimeType(null, "notes.docx").wireName)
        assertEquals("VOICE_NOTE", GroupMediaCategory.fromMimeType("audio/ogg", "voice-note.ogg").wireName)
        assertEquals("FILE", GroupMediaCategory.fromMimeType(null, "archive.bin").wireName)
        // The coarse wire name must never contain the original filename or extension.
        assertFalse(GroupMediaCategory.fromMimeType(null, "secret-plan.docx").wireName.contains("docx"))
    }

    // ---------- #18: content-addressed vault dedup ----------
    @Test
    fun vaultPromotion_isContentAddressedAndReusesExistingCopy() = runBlocking {
        val root = Files.createTempDirectory("nexa_dedup").toFile()
        try {
            val manager = LocalMediaSandboxManager(baseDir = root)
            val bytes = ByteArray(8192) { (it % 97).toByte() }
            val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            val first = File(manager.outgoingDir, "first.mp4").apply { writeBytes(bytes) }

            val firstPromoted = manager.promoteToVerifiedLocalCopy(first, "movie.mp4", sha).getOrThrow()
            assertEquals("$sha.mp4", firstPromoted.name)
            assertEquals(manager.verifiedDir, firstPromoted.parentFile)
            assertFalse("outgoing copy must not survive promotion", first.exists())

            val second = File(manager.outgoingDir, "second.mp4").apply { writeBytes(bytes) }
            val secondPromoted = manager.promoteToVerifiedLocalCopy(second, "movie.mp4", sha).getOrThrow()
            assertEquals(firstPromoted.absolutePath, secondPromoted.absolutePath)
            assertFalse("duplicate copy must be shredded", second.exists())

            val lookup = VaultDedupIndex.lookup(manager.verifiedDir, sha, "mp4", bytes.size.toLong()) { true }
            assertEquals(VaultDedupIndex.VaultState.VERIFIED, lookup.state)
            assertTrue(lookup.skipScan && lookup.skipCopy)
        } finally {
            root.deleteRecursively()
        }
    }
}
