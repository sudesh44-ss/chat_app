package com.nexa.app.core.security

import android.content.Context
import android.net.Uri
import android.util.Log
import com.nexa.app.core.transfer.VaultDedupIndex
import com.nexa.app.core.util.FileShredder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID

data class IsolatedSandboxCopy(
    val sandboxFile: File,
    val originalFileName: String,
    val sanitizedFileName: String,
    val sizeBytes: Long,
    val sha256Hex: String,
    val mimeType: String?
)

/**
 * Isolated Local Media Sandbox Manager (`filesDir/nexa_media_vault/`).
 *
 * Enforces Stage 1 & Stage 2 local isolation before any network/P2P/offline routing:
 * 1. Copies the user-selected URI/stream into NEXA's private `nexa_media_vault/outgoing/`
 *    directory using a UUID filename so the original gallery/storage file is never touched,
 *    locked, or modified.
 * 2. Strips sensitive EXIF/GPS/XMP metadata from JPEG images inside the sandbox copy only.
 * 3. Promotes clean scanned copies to `nexa_media_vault/verified/` or cryptographically
 *    shreds blocked copies on threat detection.
 */
class LocalMediaSandboxManager(
    private val context: Context? = null,
    private val baseDir: File? = null
) {

    companion object {
        private const val TAG = "LocalMediaSandbox"
        private const val BUFFER_SIZE = 64 * 1024
        const val MAX_VIDEO_SIZE_BYTES = com.nexa.app.core.transfer.TransferLimits.MAX_FILE_BYTES
        const val MAX_FILE_SIZE_BYTES = com.nexa.app.core.transfer.TransferLimits.MAX_FILE_BYTES
    }

    val vaultRootDir: File by lazy {
        val root = baseDir ?: context?.filesDir
            ?: File(System.getProperty("java.io.tmpdir"), "nexa_media_vault_root")
        File(root, "nexa_media_vault").apply { if (!exists()) mkdirs() }
    }

    val outgoingDir: File by lazy {
        File(vaultRootDir, "outgoing").apply { if (!exists()) mkdirs() }
    }

    val verifiedDir: File by lazy {
        File(vaultRootDir, "verified").apply { if (!exists()) mkdirs() }
    }

    /**
     * Copies a system content [Uri] or file URI into `filesDir/nexa_media_vault/outgoing/<uuid>.<ext>`
     * without modifying or locking the original gallery/storage file.
     */
    suspend fun copyUriToOutgoingSandbox(
        uri: Uri,
        declaredFileName: String
    ): Result<IsolatedSandboxCopy> = withContext(Dispatchers.IO) {
        val stream = try {
            context?.contentResolver?.openInputStream(uri)
        } catch (_: Exception) {
            null
        } ?: try {
            val path = uri.path
            if (path != null) {
                File(path).takeIf { it.exists() && it.isFile }?.inputStream()
            } else {
                null
            }
        } catch (_: Exception) {
            null
        } ?: return@withContext Result.failure(IllegalStateException("Unable to read selected file from storage"))

        val mimeType = try {
            context?.contentResolver?.getType(uri)
        } catch (_: Exception) {
            null
        }
        copyStreamToOutgoingSandbox(stream, declaredFileName, mimeType)
    }

    /**
     * Copies a physical [File] into `filesDir/nexa_media_vault/outgoing/<uuid>.<ext>`.
     */
    suspend fun copyFileToOutgoingSandbox(
        sourceFile: File,
        declaredFileName: String = sourceFile.name,
        mimeType: String? = null
    ): Result<IsolatedSandboxCopy> = withContext(Dispatchers.IO) {
        if (!sourceFile.exists() || !sourceFile.isFile) {
            return@withContext Result.failure(IllegalArgumentException("Source file does not exist: ${sourceFile.absolutePath}"))
        }
        copyStreamToOutgoingSandbox(FileInputStream(sourceFile), declaredFileName, mimeType)
    }

    suspend fun copyStreamToOutgoingSandbox(
        inputStream: InputStream,
        declaredFileName: String,
        mimeType: String? = null
    ): Result<IsolatedSandboxCopy> = withContext(Dispatchers.IO) {
        val sanitizedName = sanitizeFileName(declaredFileName)
        val ext = sanitizedName.substringAfterLast('.', "").lowercase()
            .replace(Regex("[^a-z0-9]"), "")
            .take(10)
        val uuidFileName = if (ext.isNotBlank()) {
            "${UUID.randomUUID()}.$ext"
        } else {
            UUID.randomUUID().toString()
        }
        val destFile = File(outgoingDir, uuidFileName)

        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var totalBytes = 0L
            val buffer = ByteArray(BUFFER_SIZE)

            FileOutputStream(destFile).use { fos ->
                inputStream.use { input ->
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        totalBytes += read
                        if (totalBytes > MAX_FILE_SIZE_BYTES) {
                            FileShredder.shred(destFile)
                            return@withContext Result.failure(
                                SecurityException("File exceeds maximum allowed transfer size")
                            )
                        }
                        digest.update(buffer, 0, read)
                        fos.write(buffer, 0, read)
                    }
                }
                fos.flush()
            }

            if (totalBytes == 0L) {
                FileShredder.shred(destFile)
                return@withContext Result.failure(IllegalArgumentException("Selected file is empty (0 bytes)"))
            }

            val sha256Hex = digest.digest().joinToString("") { "%02x".format(it) }
            Result.success(
                IsolatedSandboxCopy(
                    sandboxFile = destFile,
                    originalFileName = declaredFileName,
                    sanitizedFileName = sanitizedName,
                    sizeBytes = totalBytes,
                    sha256Hex = sha256Hex,
                    mimeType = mimeType
                )
            )
        } catch (e: Exception) {
            if (destFile.exists()) FileShredder.shred(destFile)
            Log.e(TAG, "Failed copying stream to isolated outgoing sandbox", e)
            Result.failure(e)
        }
    }

    /**
     * Strips sensitive EXIF / GPS / XMP metadata segments (`0xFF 0xE1` APP1) from a clean JPEG
     * inside the sandbox directory without touching the original gallery file.
     * Returns the updated SHA-256 hex of the sandbox file.
     */
    suspend fun scrubImageMetadataInPlace(
        sandboxFile: File,
        declaredExtension: String
    ): String = withContext(Dispatchers.IO) {
        val ext = declaredExtension.lowercase().removePrefix(".").trim()
        if (ext in setOf("jpg", "jpeg") && sandboxFile.exists() && sandboxFile.length() > 4) {
            runCatching {
                stripJpegApp1Segments(sandboxFile)
            }.onFailure { e ->
                Log.w(TAG, "Non-fatal EXIF scrub skip for ${sandboxFile.name}: ${e.message}")
            }
        }
        computeSha256(sandboxFile)
    }

    /**
     * Promotes a verified clean sandbox copy from `outgoing/` into `verified/` using a
     * content-addressed `<sha256>.<ext>` name. If the same content already exists, the outgoing
     * copy is shredded and the existing file is reused (forwarding does not re-copy or re-scan).
     */
    suspend fun promoteToVerifiedLocalCopy(
        outgoingSandboxFile: File,
        sanitizedFileName: String,
        sha256Hex: String = ""
    ): Result<File> = withContext(Dispatchers.IO) {
        if (!outgoingSandboxFile.exists() || !outgoingSandboxFile.isFile) {
            return@withContext Result.failure(IllegalStateException("Sandbox copy missing for promotion"))
        }
        val ext = sanitizedFileName.substringAfterLast('.', "").lowercase()
            .replace(Regex("[^a-z0-9]"), "")
            .take(10)
            .ifBlank { "bin" }
        val digest = sha256Hex.trim().ifBlank { computeSha256(outgoingSandboxFile) }
        val destFile = VaultDedupIndex.contentAddressedFile(verifiedDir, digest, ext)
        return@withContext try {
            if (destFile.exists() && destFile.isFile && destFile.absolutePath != outgoingSandboxFile.absolutePath) {
                FileShredder.shred(outgoingSandboxFile)
                Result.success(destFile)
            } else {
                if (!outgoingSandboxFile.renameTo(destFile)) {
                    FileInputStream(outgoingSandboxFile).use { input ->
                        FileOutputStream(destFile).use { output ->
                            input.copyTo(output)
                            output.flush()
                        }
                    }
                    FileShredder.shred(outgoingSandboxFile)
                }
                Result.success(destFile)
            }
        } catch (e: Exception) {
            if (destFile.exists()) destFile.delete()
            Result.failure(e)
        }
    }

    fun purgeSandboxCopy(file: File?) {
        if (file != null && file.exists()) {
            FileShredder.shred(file)
        }
    }

    private fun stripJpegApp1Segments(jpegFile: File) {
        val bytes = jpegFile.readBytes()
        if (bytes.size < 4 || bytes[0] != 0xFF.toByte() || bytes[1] != 0xD8.toByte()) return

        val out = ByteArrayOutputStream(bytes.size)
        out.write(0xFF)
        out.write(0xD8)

        var pos = 2
        var strippedAny = false
        while (pos < bytes.size) {
            if (bytes[pos] != 0xFF.toByte()) {
                // Unexpected non-marker before SOS; abort safely without modifying file
                return
            }
            // Skip fill 0xFF bytes
            while (pos + 1 < bytes.size && bytes[pos + 1] == 0xFF.toByte()) {
                pos++
            }
            if (pos + 1 >= bytes.size) break
            val marker = bytes[pos + 1].toInt() and 0xFF

            // Start of Scan (0xDA) or End of Image (0xD9): copy remainder verbatim
            if (marker == 0xDA || marker == 0xD9) {
                out.write(bytes, pos, bytes.size - pos)
                break
            }

            // Standalone markers without length
            if (marker == 0x00 || marker == 0x01 || marker in 0xD0..0xD7) {
                out.write(0xFF)
                out.write(marker)
                pos += 2
                continue
            }

            if (pos + 3 >= bytes.size) return
            val segLen = ((bytes[pos + 2].toInt() and 0xFF) shl 8) or (bytes[pos + 3].toInt() and 0xFF)
            if (segLen < 2 || pos + 2 + segLen > bytes.size) return

            // 0xE1 = APP1 (EXIF / GPS / XMP), 0xED = APP13 (IPTC)
            if (marker == 0xE1 || marker == 0xED) {
                strippedAny = true
                pos += 2 + segLen
            } else {
                out.write(bytes, pos, 2 + segLen)
                pos += 2 + segLen
            }
        }

        if (strippedAny) {
            val cleaned = out.toByteArray()
            if (cleaned.size >= 4) {
                FileOutputStream(jpegFile).use { fos ->
                    fos.write(cleaned)
                    fos.flush()
                }
            }
        }
    }

    private fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_SIZE)
        FileInputStream(file).use { fis ->
            var r: Int
            while (fis.read(buffer).also { r = it } != -1) {
                digest.update(buffer, 0, r)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sanitizeFileName(name: String): String {
        return name
            .replace(Regex("[\u202A-\u202E\u2066-\u2069\u200E\u200F]"), "")
            .replace("\u0000", "")
            .replace(Regex("[/\\\\:*?\"<>|]"), "_")
            .trim('.')
            .take(128)
            .ifBlank { "media_${System.currentTimeMillis()}" }
    }
}
