package com.nexa.app

import com.nexa.app.core.media.MediaCompressionMode
import com.nexa.app.core.media.OnDeviceMediaCompressor
import com.nexa.app.core.security.MediaScanVerdictStatus
import com.nexa.app.core.security.OnDeviceMediaSecurityScanner
import com.nexa.app.core.security.QuarantinePolicy
import com.nexa.app.core.security.QuarantineVaultManager
import com.nexa.app.core.security.ThreatCategory
import com.nexa.app.core.webrtc.FileChunk
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.FileOutputStream

class QuarantinePipelineUnitTests {

    private lateinit var testBaseDir: File
    private lateinit var testCacheDir: File
    private lateinit var vaultManager: QuarantineVaultManager
    private lateinit var scanner: OnDeviceMediaSecurityScanner
    private lateinit var compressor: OnDeviceMediaCompressor

    @Before
    fun setUp() {
        testBaseDir = File(System.getProperty("java.io.tmpdir"), "nexa_test_vault_${System.currentTimeMillis()}").apply {
            mkdirs()
        }
        testCacheDir = File(testBaseDir, "cache").apply { mkdirs() }

        vaultManager = QuarantineVaultManager(baseDir = testBaseDir)
        scanner = OnDeviceMediaSecurityScanner()
        compressor = OnDeviceMediaCompressor(cacheDir = testCacheDir)
    }

    @After
    fun tearDown() {
        testBaseDir.deleteRecursively()
    }

    @Test
    fun quarantineVault_encryptionAndDecryption_preservesRawPayload() {
        runBlocking {
            val transferId = 123456789L
            val testContent = "NEXA Zero-Trust Encrypted Sandbox Test Payload ${System.currentTimeMillis()}".toByteArray()

            val tempRawFile = File(testCacheDir, "raw_test_$transferId.tmp").apply {
                writeBytes(testContent)
            }

            val stageResult = vaultManager.stageOutgoingFromFile(
                file = tempRawFile,
                transferId = transferId,
                declaredFileName = "document.txt"
            )
            assertTrue(stageResult.isSuccess)
            val artifact = stageResult.getOrThrow()

            // 1. Encrypted file exists on disk and is NOT cleartext
            assertTrue(artifact.encryptedFile.exists())
            val encryptedBytes = artifact.encryptedFile.readBytes()
            assertFalse(String(encryptedBytes).contains("NEXA Zero-Trust"))

            // 2. Decrypt to temporary scan file
            val decryptResult = vaultManager.decryptToTemporaryScanFile(transferId, isIncoming = false)
            assertTrue(decryptResult.isSuccess)
            val decryptedFile = decryptResult.getOrThrow()
            assertTrue(decryptedFile.exists())
            assertEquals(String(testContent), String(decryptedFile.readBytes()))

            decryptedFile.delete()
            tempRawFile.delete()
        }
    }

    @Test
    fun quarantineVault_atomicPromotion_movesToVerifiedStorageAndShredsQuarantine() {
        runBlocking {
            val transferId = 987654321L
            val content = "Verified Clean Document".toByteArray()

            val tempRaw = File(testCacheDir, "clean_$transferId.tmp").apply { writeBytes(content) }
            val stage = vaultManager.stageOutgoingFromFile(tempRaw, transferId, "clean.txt").getOrThrow()

            assertTrue(stage.encryptedFile.exists())

            // Promote to verified storage
            val promoteResult = vaultManager.promoteToVerifiedStorage(transferId, isIncoming = false, "clean.txt", "text/plain")
            assertTrue(promoteResult.isSuccess)
            val verifiedFile = promoteResult.getOrThrow()

            assertTrue(verifiedFile.exists())
            assertTrue(verifiedFile.absolutePath.contains("verified_media"))
            assertEquals(String(content), String(verifiedFile.readBytes()))

            // Staged quarantine file was shredded
            assertFalse(stage.encryptedFile.exists())
            tempRaw.delete()
        }
    }

    @Test
    fun quarantineVault_suspiciousHandling_immediateDeletePolicyShredsArtifact() {
        runBlocking {
            val transferId = 555666777L
            val tempRaw = File(testCacheDir, "bad_$transferId.tmp").apply { writeBytes(ByteArray(1024)) }
            val stage = vaultManager.stageOutgoingFromFile(tempRaw, transferId, "bad.txt").getOrThrow()

            assertTrue(stage.encryptedFile.exists())
            vaultManager.handleSuspiciousFile(transferId, isIncoming = false, QuarantinePolicy.IMMEDIATE_DELETE)

            assertFalse(stage.encryptedFile.exists())
            tempRaw.delete()
        }
    }

    @Test
    fun securityScanner_bannedExecutableExtension_rejectedImmediately() {
        runBlocking {
            val file = File(testCacheDir, "payload.exe").apply {
                writeBytes("MZ fake payload".toByteArray())
            }

            val report = scanner.scanFile(file, "payload.exe")
            assertTrue(report.isRejected)
            assertEquals(MediaScanVerdictStatus.MALICIOUS, report.status)
            assertEquals(ThreatCategory.BANNED_EXECUTABLE, report.threatCategory)

            file.delete()
        }
    }

    @Test
    fun securityScanner_mimeExtensionSpoofing_detectsZipDisguisedAsJpeg() {
        runBlocking {
            // ZIP magic bytes PK\x03\x04
            val zipHeader = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x00, 0x00, 0x00, 0x00)
            val file = File(testCacheDir, "spoofed_image.jpg").apply {
                writeBytes(zipHeader + ByteArray(100))
            }

            val report = scanner.scanFile(file, "spoofed_image.jpg")
            assertTrue(report.isRejected)
            assertEquals(MediaScanVerdictStatus.SUSPICIOUS, report.status)
            assertEquals(ThreatCategory.MIME_SPOOFING, report.threatCategory)

            file.delete()
        }
    }

    @Test
    fun securityScanner_trailingEofOverlay_detectsStegoPayloadAppendedPastJpegMarker() {
        runBlocking {
            // Valid minimal JPEG: FF D8 FF E0 ... FF D9 + 2048 bytes hidden payload
            val jpegHeader = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10, 0x4A, 0x46, 0x49, 0x46)
            val jpegEof = byteArrayOf(0xFF.toByte(), 0xD9.toByte())
            val hiddenPayload = ByteArray(2048) { 0x41 } // 2 KB appended past EOF

            val file = File(testCacheDir, "stego_test.jpg").apply {
                FileOutputStream(this).use { fos ->
                    fos.write(jpegHeader)
                    fos.write(ByteArray(64))
                    fos.write(jpegEof)
                    fos.write(hiddenPayload)
                }
            }

            val report = scanner.scanFile(file, "stego_test.jpg")
            assertTrue(report.isRejected)
            assertEquals(MediaScanVerdictStatus.SUSPICIOUS, report.status)
            assertEquals(ThreatCategory.STEGANOGRAPHY_TRAILING_DATA, report.threatCategory)
            assertTrue(report.trailingBytesCount >= 2048)

            file.delete()
        }
    }

    @Test
    fun securityScanner_unicodeRtlOverrideFilename_isSanitizedCleanly() {
        // RTL override character \u202E (e.g. "Invoice\u202Efdp.exe" which renders visually as "Invoiceexe.pdf")
        val maliciousName = "Important_Document\u202Efdp.exe"
        val sanitized = scanner.sanitizeFileName(maliciousName)

        assertFalse(sanitized.contains("\u202E"))
        assertFalse(sanitized.contains("\u202A"))
        assertFalse(sanitized.contains("\u2066"))
    }

    @Test
    fun mediaCompressor_smartDefault_discardsIfCompressedIsLargerOrSame() {
        runBlocking {
            // A small already-compressed text file
            val originalFile = File(testCacheDir, "data.txt").apply {
                writeBytes("Pre-compressed content".toByteArray())
            }

            val result = compressor.processMedia(originalFile, "data.txt", MediaCompressionMode.SMART_DEFAULT)
            assertTrue(result.isSuccess)
            val comp = result.getOrThrow()

            // Uncompressed / non-image documents are safely passed through without size explosion
            assertEquals(originalFile.length(), comp.compressedSizeBytes)
            assertFalse(comp.isCompressed)

            originalFile.delete()
        }
    }

    @Test
    fun fileChunk_64KB_integrityAndReconstruction() {
        val transferId = 888999L
        val data = ByteArray(64 * 1024) { (it % 256).toByte() }

        val chunk = FileChunk(
            transferId = transferId,
            chunkIndex = 0,
            isEof = false,
            data = data
        )

        val serialized = chunk.serialize()
        val deserialized = FileChunk.deserialize(serialized)

        assertEquals(transferId, deserialized.transferId)
        assertEquals(0, deserialized.chunkIndex)
        assertFalse(deserialized.isEof)
        assertTrue(data.contentEquals(deserialized.data))
    }
}
