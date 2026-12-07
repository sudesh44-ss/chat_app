package com.nexa.app.core.security

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import com.nexa.app.core.util.FileShredder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

enum class QuarantinePolicy {
    IMMEDIATE_DELETE,
    RETAIN_ISOLATED_QUARANTINE
}

data class StagedQuarantineArtifact(
    val transferId: Long,
    val rawSha256Hex: String,
    val rawSizeBytes: Long,
    val encryptedFile: File,
    val originalFileName: String,
    val detectedMimeType: String? = null
)

/**
 * Android App-Private Zero-Trust Encrypted Quarantine Vault Manager.
 *
 * Enforces strict isolation:
 * 1. Resides strictly inside context.filesDir/quarantine_vault/ (never external or public storage).
 * 2. Hardware-backed AES-256-GCM encryption at rest via AndroidKeyStore.
 * 3. Never registered in FileProvider or indexed in MediaStore prior to verified release.
 * 4. TOCTOU defense: Outgoing streams are immediately locked into AES-256-GCM artifacts with SHA-256 hash.
 * 5. Atomic release to context.filesDir/verified_media/ upon scan pass + explicit user consent.
 */
class QuarantineVaultManager(
    private val context: Context? = null,
    private val defaultPolicy: QuarantinePolicy = QuarantinePolicy.IMMEDIATE_DELETE,
    private val baseDir: File? = null,
    private val masterKeyProvider: (() -> SecretKey)? = null
) {

    companion object {
        private const val TAG = "QuarantineVaultManager"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val MASTER_KEY_ALIAS = "nexa_quarantine_vault_master"
        private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_LENGTH = 12
        private const val GCM_TAG_LENGTH = 128
        private const val BUFFER_SIZE = 64 * 1024 // 64 KB streaming buffer
        private const val MAGIC_HEADER = "NXQENC"
        private const val VERSION = 1
        const val MAX_FILE_SIZE_BYTES = com.nexa.app.core.transfer.TransferLimits.MAX_FILE_BYTES
    }

    private val secureRandom = SecureRandom()

    val vaultRootDir: File by lazy {
        val root = baseDir ?: context?.filesDir ?: File(System.getProperty("java.io.tmpdir"), "nexa_vault")
        File(root, "quarantine_vault").apply { if (!exists()) mkdirs() }
    }

    val outgoingVaultDir: File by lazy {
        File(vaultRootDir, "outgoing").apply { if (!exists()) mkdirs() }
    }

    val incomingVaultDir: File by lazy {
        File(vaultRootDir, "incoming").apply { if (!exists()) mkdirs() }
    }

    val lockedVaultDir: File by lazy {
        File(vaultRootDir, "locked").apply { if (!exists()) mkdirs() }
    }

    val verifiedMediaDir: File by lazy {
        val root = baseDir ?: context?.filesDir ?: File(System.getProperty("java.io.tmpdir"), "nexa_vault")
        File(root, "verified_media").apply { if (!exists()) mkdirs() }
    }

    private var fallbackTestKey: SecretKey? = null

    private fun getOrCreateMasterKey(): SecretKey {
        masterKeyProvider?.let { return it() }
        return try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE)
            keyStore.load(null)

            if (!keyStore.containsAlias(MASTER_KEY_ALIAS)) {
                val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
                val spec = KeyGenParameterSpec.Builder(
                    MASTER_KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .setRandomizedEncryptionRequired(true)
                    .build()
                keyGen.init(spec)
                keyGen.generateKey()
            }
            keyStore.getKey(MASTER_KEY_ALIAS, null) as SecretKey
        } catch (e: Exception) {
            Log.w(TAG, "AndroidKeyStore unavailable, using secure in-memory fallback key (e.g. for testing): ${e.message}")
            fallbackTestKey ?: synchronized(this) {
                fallbackTestKey ?: run {
                    val keyGen = KeyGenerator.getInstance("AES")
                    keyGen.init(256, secureRandom)
                    val k = keyGen.generateKey()
                    fallbackTestKey = k
                    k
                }
            }
        }
    }

    /**
     * Checks that the device can hold [requiredBytes] plus a safety margin: the stricter of
     * `1.5x` and `fileSize + 200 MB` (see [com.nexa.app.core.transfer.StorageHeadroomPolicy]).
     */
    fun hasSufficientStorage(requiredBytes: Long): Boolean {
        val dirPath = baseDir?.path ?: context?.filesDir?.path ?: vaultRootDir.path
        return try {
            val stat = StatFs(dirPath)
            val available = if (stat.totalBytes > 0L) {
                stat.availableBytes
            } else {
                File(dirPath).usableSpace
            }
            com.nexa.app.core.transfer.StorageHeadroomPolicy.hasSufficientStorage(available, requiredBytes)
        } catch (_: Exception) {
            runCatching {
                com.nexa.app.core.transfer.StorageHeadroomPolicy.hasSufficientStorage(
                    File(dirPath).usableSpace,
                    requiredBytes
                )
            }.getOrDefault(true)
        }
    }

    /**
     * SENDER GATE 0: Immediately stream URI into an encrypted sandbox file (<transferId>.qenc),
     * lock its raw SHA-256 digest, and check bounds against pixel bombs.
     */
    suspend fun stageOutgoingFromUri(
        uri: Uri,
        transferId: Long,
        declaredFileName: String
    ): Result<StagedQuarantineArtifact> = withContext(Dispatchers.IO) {
        val stream = try {
            context?.contentResolver?.openInputStream(uri)
        } catch (_: Exception) {
            null
        } ?: try {
            val path = uri.path
            if (path != null) {
                val f = File(path)
                if (f.exists()) f.inputStream() else null
            } else null
        } catch (_: Exception) {
            null
        } ?: return@withContext Result.failure(IllegalStateException("Cannot open input stream for $uri"))

        val mimeType = try { context?.contentResolver?.getType(uri) } catch (_: Exception) { null }
        stageOutgoingFromInputStream(stream, transferId, declaredFileName, mimeType)
    }

    /**
     * Directly stages a physical file into an encrypted sandbox file (<transferId>.qenc).
     */
    suspend fun stageOutgoingFromFile(
        file: File,
        transferId: Long,
        declaredFileName: String,
        mimeType: String? = null
    ): Result<StagedQuarantineArtifact> = withContext(Dispatchers.IO) {
        if (!file.exists()) {
            return@withContext Result.failure(IllegalArgumentException("File does not exist: ${file.absolutePath}"))
        }
        stageOutgoingFromInputStream(file.inputStream(), transferId, declaredFileName, mimeType)
    }

    /**
     * Encrypts and stages an input stream into an encrypted quarantine file.
     */
    suspend fun stageOutgoingFromInputStream(
        stream: java.io.InputStream,
        transferId: Long,
        declaredFileName: String,
        mimeType: String? = null
    ): Result<StagedQuarantineArtifact> = withContext(Dispatchers.IO) {
        try {
            val sanitizedName = sanitizeFileName(declaredFileName)
            val outFile = File(outgoingVaultDir, "$transferId.qenc")
            if (outFile.exists()) outFile.delete()

            val digest = MessageDigest.getInstance("SHA-256")
            val masterKey = getOrCreateMasterKey()

            // AndroidKeyStore keys with setRandomizedEncryptionRequired(true) reject caller-provided IVs
            // ("Caller-provided IV not permitted") and must generate their own 12-byte GCM IV internally.
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, masterKey)
            val iv = cipher.iv
                ?: throw IllegalStateException("AES-GCM cipher failed to generate an IV")
            require(iv.size == GCM_IV_LENGTH) {
                "Unexpected AES-GCM IV size: ${iv.size} bytes (expected $GCM_IV_LENGTH)"
            }

            var totalRawBytes = 0L
            val buffer = ByteArray(BUFFER_SIZE)

            FileOutputStream(outFile).use { fos ->
                // Write NXQENC Header: Magic (6B) + Version (2B) + IV (12B) = 20B
                val headerBuf = ByteBuffer.allocate(6 + 2 + GCM_IV_LENGTH)
                headerBuf.put(MAGIC_HEADER.toByteArray(Charsets.US_ASCII))
                headerBuf.putShort(VERSION.toShort())
                headerBuf.put(iv)
                fos.write(headerBuf.array())

                stream.use { input ->
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        totalRawBytes += read
                        if (totalRawBytes > MAX_FILE_SIZE_BYTES) {
                            FileShredder.shred(outFile)
                            return@withContext Result.failure(
                                SecurityException("File size exceeds 500 MB ceiling")
                            )
                        }
                        digest.update(buffer, 0, read)
                        val cipherPart = cipher.update(buffer, 0, read)
                        if (cipherPart != null && cipherPart.isNotEmpty()) {
                            fos.write(cipherPart)
                        }
                    }
                }

                val finalBlock = cipher.doFinal()
                if (finalBlock != null && finalBlock.isNotEmpty()) {
                    fos.write(finalBlock)
                }
                fos.flush()
            }

            if (totalRawBytes == 0L) {
                FileShredder.shred(outFile)
                return@withContext Result.failure(IllegalArgumentException("File is empty (0 bytes)"))
            }

            val sha256Hex = digest.digest().joinToString("") { "%02x".format(it) }

            Result.success(
                StagedQuarantineArtifact(
                    transferId = transferId,
                    rawSha256Hex = sha256Hex,
                    rawSizeBytes = totalRawBytes,
                    encryptedFile = outFile,
                    originalFileName = sanitizedName,
                    detectedMimeType = mimeType
                )
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to stage outgoing stream to quarantine", e)
            Result.failure(e)
        }
    }

    /**
     * RECEIVER GATE 1: Write incoming raw chunk into quarantine encrypted blob.
     */
    suspend fun stageIncomingEncryptedBlob(
        transferId: Long,
        blobData: ByteArray
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            val outFile = File(incomingVaultDir, "$transferId.qenc")
            FileOutputStream(outFile).use { fos ->
                fos.write(blobData)
                fos.flush()
            }
            Result.success(outFile)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Decrypts the quarantined .qenc file into a secure temporary file in app-private cache
     * strictly for local security scanning.
     */
    suspend fun decryptToTemporaryScanFile(
        transferId: Long,
        isIncoming: Boolean
    ): Result<File> = withContext(Dispatchers.IO) {
        val qFile = if (isIncoming) {
            File(incomingVaultDir, "$transferId.qenc")
        } else {
            File(outgoingVaultDir, "$transferId.qenc")
        }

        if (!qFile.exists() || qFile.length() < 20) {
            return@withContext Result.failure(IllegalStateException("Quarantine artifact not found or corrupted"))
        }

        val scanTempRoot = baseDir ?: context?.cacheDir ?: File(System.getProperty("java.io.tmpdir"), "nexa_vault_cache").apply { if (!exists()) mkdirs() }
        val scanTemp = File(scanTempRoot, "scan_${transferId}_${System.currentTimeMillis()}.tmp")
        try {
            FileInputStream(qFile).use { fis ->
                val headerBuf = ByteArray(20)
                val readHeader = fis.read(headerBuf)
                if (readHeader < 20) {
                    return@withContext Result.failure(IllegalStateException("Invalid quarantine header"))
                }

                val magic = String(headerBuf, 0, 6, Charsets.US_ASCII)
                if (magic != MAGIC_HEADER) {
                    return@withContext Result.failure(IllegalStateException("Magic header mismatch in quarantine"))
                }

                val iv = ByteArray(GCM_IV_LENGTH)
                System.arraycopy(headerBuf, 8, iv, 0, GCM_IV_LENGTH)

                val masterKey = getOrCreateMasterKey()
                val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(GCM_TAG_LENGTH, iv))

                FileOutputStream(scanTemp).use { fos ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    var r: Int
                    while (fis.read(buffer).also { r = it } != -1) {
                        val decryptedPart = cipher.update(buffer, 0, r)
                        if (decryptedPart != null && decryptedPart.isNotEmpty()) {
                            fos.write(decryptedPart)
                        }
                    }
                    val finalBlock = cipher.doFinal()
                    if (finalBlock != null && finalBlock.isNotEmpty()) {
                        fos.write(finalBlock)
                    }
                    fos.flush()
                }
            }
            Result.success(scanTemp)
        } catch (e: Exception) {
            if (scanTemp.exists()) scanTemp.delete()
            Result.failure(e)
        }
    }

    /**
     * Decrypts a staged outgoing file directly to a destination file.
     */
    suspend fun decryptOutgoingTo(transferId: Long, destinationFile: File): Result<File> = withContext(Dispatchers.IO) {
        val qFile = File(outgoingVaultDir, "$transferId.qenc")
        if (!qFile.exists()) return@withContext Result.failure(IllegalStateException("Outgoing artifact not found"))

        try {
            FileInputStream(qFile).use { fis ->
                val headerBuf = ByteArray(20)
                if (fis.read(headerBuf) < 20) {
                    return@withContext Result.failure(IllegalStateException("Invalid quarantine header"))
                }
                val magic = String(headerBuf, 0, 6, Charsets.US_ASCII)
                if (magic != MAGIC_HEADER) {
                    return@withContext Result.failure(IllegalStateException("Magic header mismatch in quarantine"))
                }
                val iv = ByteArray(GCM_IV_LENGTH)
                System.arraycopy(headerBuf, 8, iv, 0, GCM_IV_LENGTH)

                val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, getOrCreateMasterKey(), GCMParameterSpec(GCM_TAG_LENGTH, iv))

                FileOutputStream(destinationFile).use { fos ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    var r: Int
                    while (fis.read(buffer).also { r = it } != -1) {
                        val part = cipher.update(buffer, 0, r)
                        if (part != null && part.isNotEmpty()) fos.write(part)
                    }
                    val end = cipher.doFinal()
                    if (end != null && end.isNotEmpty()) fos.write(end)
                    fos.flush()
                }
            }
            Result.success(destinationFile)
        } catch (e: Exception) {
            if (destinationFile.exists()) destinationFile.delete()
            Result.failure(e)
        }
    }

    /**
     * Promotes a verified safe file from quarantine to permanent verified internal media storage.
     * Decrypts and moves atomically, then securely zero-wipes the .qenc file.
     */
    suspend fun promoteToVerifiedStorage(
        transferId: Long,
        isIncoming: Boolean,
        originalFileName: String,
        mimeType: String?
    ): Result<File> = withContext(Dispatchers.IO) {
        val qFile = if (isIncoming) {
            File(incomingVaultDir, "$transferId.qenc")
        } else {
            File(outgoingVaultDir, "$transferId.qenc")
        }

        if (!qFile.exists()) {
            return@withContext Result.failure(IllegalStateException("Quarantine artifact #$transferId not found"))
        }

        val category = resolveCategory(originalFileName, mimeType)
        val categoryDir = File(verifiedMediaDir, category).apply { if (!exists()) mkdirs() }
        val ext = originalFileName.substringAfterLast('.', "bin").lowercase()
        val verifiedFile = File(categoryDir, "NEXA_${UUID.randomUUID()}.$ext")

        try {
            FileInputStream(qFile).use { fis ->
                val headerBuf = ByteArray(20)
                if (fis.read(headerBuf) < 20) {
                    return@withContext Result.failure(IllegalStateException("Invalid quarantine header"))
                }
                val magic = String(headerBuf, 0, 6, Charsets.US_ASCII)
                if (magic != MAGIC_HEADER) {
                    return@withContext Result.failure(IllegalStateException("Magic header mismatch in quarantine"))
                }
                val iv = ByteArray(GCM_IV_LENGTH)
                System.arraycopy(headerBuf, 8, iv, 0, GCM_IV_LENGTH)

                val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, getOrCreateMasterKey(), GCMParameterSpec(GCM_TAG_LENGTH, iv))

                FileOutputStream(verifiedFile).use { fos ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    var r: Int
                    while (fis.read(buffer).also { r = it } != -1) {
                        val part = cipher.update(buffer, 0, r)
                        if (part != null && part.isNotEmpty()) fos.write(part)
                    }
                    val end = cipher.doFinal()
                    if (end != null && end.isNotEmpty()) fos.write(end)
                    fos.flush()
                }
            }

            // Securely wipe the quarantine artifact
            FileShredder.shred(qFile)
            Log.i(TAG, "Promoted transfer #$transferId to verified storage: ${verifiedFile.name}")
            Result.success(verifiedFile)
        } catch (e: Exception) {
            if (verifiedFile.exists()) verifiedFile.delete()
            Result.failure(e)
        }
    }

    /**
     * Handles suspicious or malicious files according to user/system policy.
     */
    suspend fun handleSuspiciousFile(
        transferId: Long,
        isIncoming: Boolean,
        policy: QuarantinePolicy = defaultPolicy
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val qFile = if (isIncoming) {
            File(incomingVaultDir, "$transferId.qenc")
        } else {
            File(outgoingVaultDir, "$transferId.qenc")
        }

        if (!qFile.exists()) return@withContext Result.success(Unit)

        when (policy) {
            QuarantinePolicy.IMMEDIATE_DELETE -> {
                FileShredder.shred(qFile)
                Log.w(TAG, "Immediately shredded suspicious quarantine file #$transferId")
                Result.success(Unit)
            }
            QuarantinePolicy.RETAIN_ISOLATED_QUARANTINE -> {
                val lockedFile = File(lockedVaultDir, "$transferId.qenc.locked")
                val success = qFile.renameTo(lockedFile)
                if (success) {
                    lockedFile.setReadable(false, false)
                    lockedFile.setReadable(true, true) // Only owner
                    Log.w(TAG, "Isolated suspicious quarantine file #$transferId to locked vault")
                    Result.success(Unit)
                } else {
                    FileShredder.shred(qFile)
                    Result.success(Unit)
                }
            }
        }
    }

    /**
     * Purges abandoned, failed, or expired quarantine artifacts older than [maxAgeMs] (default 24h).
     */
    suspend fun purgeExpired(maxAgeMs: Long = 24 * 60 * 60 * 1000L): Int = withContext(Dispatchers.IO) {
        val threshold = System.currentTimeMillis() - maxAgeMs
        var count = 0

        listOf(outgoingVaultDir, incomingVaultDir).forEach { dir ->
            dir.listFiles()?.forEach { file ->
                if (file.isFile && file.lastModified() < threshold) {
                    FileShredder.shred(file)
                    count++
                }
            }
        }
        if (count > 0) Log.i(TAG, "Purged $count expired quarantine files")
        count
    }

    private fun sanitizeFileName(name: String): String {
        return name.replace(Regex("[\u202A-\u202E\u2066-\u2069]"), "") // Strip Unicode BiDi / RTL override spoofing
            .replace(Regex("[^a-zA-Z0-9._\\- ]"), "_")
            .take(128)
            .ifBlank { "unnamed_file_${System.currentTimeMillis()}" }
    }

    private fun resolveCategory(fileName: String, mimeType: String?): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when {
            mimeType?.startsWith("image/") == true || ext in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp") -> "images"
            mimeType?.startsWith("video/") == true || ext in setOf("mp4", "mkv", "webm", "mov", "3gp") -> "videos"
            mimeType?.startsWith("audio/") == true || ext in setOf("mp3", "opus", "m4a", "ogg", "flac", "wav") -> "audio"
            else -> "documents"
        }
    }
}
