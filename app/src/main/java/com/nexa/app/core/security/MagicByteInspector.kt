package com.nexa.app.core.security

import java.io.InputStream

sealed interface InspectionVerdict {
    data object Clean : InspectionVerdict
    data class Spoofed(val declaredExt: String, val actualType: String) : InspectionVerdict
    data class DangerousBinary(val detectedType: String) : InspectionVerdict
}

/**
 * Gate 1 & Gate 2 Security Inspector: Inspects first 32 bytes against declared file extensions.
 * Never blindly trusts file extensions; catches hidden executables and spoofed containers.
 */
object MagicByteInspector {

    private val SIG_PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val SIG_JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())
    private val SIG_GIF = byteArrayOf(0x47, 0x49, 0x46, 0x38)       // GIF8
    private val SIG_RIFF = byteArrayOf(0x52, 0x49, 0x46, 0x46)      // RIFF
    private val SIG_WEBP = byteArrayOf(0x57, 0x45, 0x42, 0x50)      // WEBP
    private val SIG_PDF = byteArrayOf(0x25, 0x50, 0x44, 0x46)       // %PDF
    private val SIG_DEX = byteArrayOf(0x64, 0x65, 0x78, 0x0A)       // dex\n (Android Executable)
    private val SIG_MZ  = byteArrayOf(0x4D, 0x5A)                   // MZ (Windows PE Executable)
    private val SIG_ELF = byteArrayOf(0x7F, 0x45, 0x4C, 0x46)       // .ELF (Linux Binary)
    private val SIG_ZIP = byteArrayOf(0x50, 0x4B, 0x03, 0x04)       // PK.. (ZIP / APK / DOCX)
    private val SIG_ZIP_EMPTY = byteArrayOf(0x50, 0x4B, 0x05, 0x06)
    private val SIG_RAR = byteArrayOf(0x52, 0x61, 0x72, 0x21)       // Rar!
    private val SIG_7Z = byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C)
    private val SIG_EBML = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) // MKV / WebM
    private val SIG_FTYP = byteArrayOf(0x66, 0x74, 0x79, 0x70)      // ftyp (MP4 / M4V / MOV)

    private val MEDIA_AND_DOC_EXTENSIONS = setOf(
        "jpg", "jpeg", "png", "gif", "webp", "bmp",
        "txt", "pdf", "mp3", "wav", "ogg", "opus", "flac",
        "mp4", "m4v", "mov", "mkv", "webm"
    )

    fun inspect(inputStream: InputStream, declaredExtension: String): InspectionVerdict {
        val header = ByteArray(64)
        val readCount = inputStream.read(header)
        if (readCount < 2) return InspectionVerdict.Clean

        val ext = declaredExtension.lowercase().removePrefix(".").trim()

        // 1. Direct Executable Injection Check
        if (matches(header, readCount, SIG_DEX)) {
            return if (ext == "apk") InspectionVerdict.Clean else InspectionVerdict.DangerousBinary("Android DEX")
        }
        if (matches(header, readCount, SIG_MZ)) {
            return InspectionVerdict.DangerousBinary("Windows PE / EXE")
        }
        if (matches(header, readCount, SIG_ELF)) {
            return InspectionVerdict.DangerousBinary("Linux ELF Binary")
        }

        // 1b. Disguised Shell / Script Payloads masquerading as media or documents
        if (ext in MEDIA_AND_DOC_EXTENSIONS && ext != "txt") {
            val headerAscii = String(header, 0, minOf(readCount, 64), Charsets.US_ASCII).trimStart().lowercase()
            if (headerAscii.startsWith("#!/") ||
                headerAscii.startsWith("<?php") ||
                headerAscii.startsWith("<script") ||
                headerAscii.startsWith("javascript:")
            ) {
                return InspectionVerdict.DangerousBinary("Disguised Script Payload")
            }
        }

        // 2. Anti-Spoofing Checks for Archives Disguised as Media / Text
        if (ext in MEDIA_AND_DOC_EXTENSIONS &&
            (matches(header, readCount, SIG_ZIP) ||
                matches(header, readCount, SIG_ZIP_EMPTY) ||
                matches(header, readCount, SIG_RAR) ||
                matches(header, readCount, SIG_7Z))
        ) {
            return InspectionVerdict.Spoofed(ext, "ZIP/Archive Container")
        }

        // 3. Document Anti-Spoofing Check
        if (ext == "pdf" && !matches(header, readCount, SIG_PDF)) {
            return InspectionVerdict.Spoofed(ext, "Non-PDF File Header")
        }

        // 4. Image Anti-Spoofing Checks
        if (ext == "png" && !matches(header, readCount, SIG_PNG)) {
            return InspectionVerdict.Spoofed(ext, "Non-PNG File Header")
        }
        if ((ext == "jpg" || ext == "jpeg") && !matches(header, readCount, SIG_JPEG)) {
            return InspectionVerdict.Spoofed(ext, "Non-JPEG File Header")
        }
        if (ext == "gif" && !matches(header, readCount, SIG_GIF)) {
            return InspectionVerdict.Spoofed(ext, "Non-GIF File Header")
        }
        if (ext == "webp" && readCount >= 12 &&
            !(matches(header, readCount, SIG_RIFF) && matchesAt(header, readCount, 8, SIG_WEBP))
        ) {
            return InspectionVerdict.Spoofed(ext, "Non-WebP Image Header")
        }

        // 5. Video Container Anti-Spoofing Checks
        if (ext in setOf("mp4", "m4v", "mov") && readCount >= 12 &&
            !matchesAt(header, readCount, 4, SIG_FTYP)
        ) {
            return InspectionVerdict.Spoofed(ext, "Non-MP4 Container Header")
        }
        if (ext in setOf("mkv", "webm") && readCount >= 4 &&
            !matches(header, readCount, SIG_EBML)
        ) {
            return InspectionVerdict.Spoofed(ext, "Non-Matroska/WebM Header")
        }

        return InspectionVerdict.Clean
    }

    private fun matches(buffer: ByteArray, readCount: Int, signature: ByteArray): Boolean {
        return matchesAt(buffer, readCount, 0, signature)
    }

    private fun matchesAt(buffer: ByteArray, readCount: Int, offset: Int, signature: ByteArray): Boolean {
        if (offset < 0 || readCount < offset + signature.size) return false
        for (i in signature.indices) {
            if (buffer[offset + i] != signature[i]) return false
        }
        return true
    }
}
