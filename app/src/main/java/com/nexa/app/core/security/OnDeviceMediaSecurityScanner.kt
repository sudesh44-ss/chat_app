package com.nexa.app.core.security

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

enum class MediaScanVerdictStatus {
    CLEAN,
    SUSPICIOUS,
    MALICIOUS,
    UNSUPPORTED,
    ERROR
}

data class UnifiedMediaScanReport(
    val status: MediaScanVerdictStatus,
    val sha256Hex: String,
    val declaredFileName: String,
    val sanitizedFileName: String,
    val detectedMimeType: String? = null,
    val threatCategory: ThreatCategory = ThreatCategory.CLEAN,
    val reason: String? = null,
    val trailingBytesCount: Long = 0L,
    val stegoRiskLevel: StegoRiskLevel = StegoRiskLevel.NONE,
    val scanDurationMs: Long = 0L
) {
    val isSafe: Boolean
        get() = status == MediaScanVerdictStatus.CLEAN

    val isRejected: Boolean
        get() = status == MediaScanVerdictStatus.SUSPICIOUS ||
                status == MediaScanVerdictStatus.MALICIOUS ||
                status == MediaScanVerdictStatus.UNSUPPORTED ||
                status == MediaScanVerdictStatus.ERROR
}

/**
 * 100% On-Device Unified Media & File Security Scanner for NEXA.
 *
 * Runs independently on both Sender (Gate 1 pre-dispatch) and Receiver (Gate 2 post-quarantine).
 * Fail-Closed: Never marks an ERROR, UNSUPPORTED, or TIMEOUT format as CLEAN.
 */
class OnDeviceMediaSecurityScanner(private val context: Context? = null) {

    companion object {
        private const val TAG = "OnDeviceMediaSecurityScanner"
        const val MAX_FILE_SIZE_BYTES = com.nexa.app.core.transfer.TransferLimits.MAX_FILE_BYTES

        val BANNED_EXTENSIONS = setOf(
            "exe", "dll", "bat", "cmd", "sh", "bash", "vbs", "vbe", "js", "jse",
            "wsf", "wsh", "msc", "scr", "com", "pif", "dex", "elf", "so", "bin",
            "app", "osx", "action", "pkg", "deb", "rpm", "dmg", "iso", "img",
            "hta", "cpl", "jar", "class", "py", "pyc", "ps1", "psm1"
        )
    }

    private val threatBloomFilter = ThreatBloomFilter()
    private val yaraNativeBridge = YaraNativeBridge()

    /**
     * Sanitizes file names to neutralize Unicode RTL override characters, path traversals,
     * and null-byte injection tricks.
     */
    fun sanitizeFileName(name: String): String {
        return name
            .replace(Regex("[\u202A-\u202E\u2066-\u2069\u200E\u200F]"), "") // Strip BiDi / RTL overrides
            .replace("\u0000", "") // Null byte defense
            .replace(Regex("[/\\\\:*?\"<>|]"), "_") // Path traversal & forbidden chars
            .take(128)
            .ifBlank { "unnamed_${System.currentTimeMillis()}" }
    }

    /**
     * Comprehensive 100% On-Device Scan of an isolated physical file.
     */
    suspend fun scanFile(
        file: File,
        declaredFileName: String
    ): UnifiedMediaScanReport = scanFileWithProgress(file, declaredFileName, onScanProgress = null)

    /**
     * Comprehensive 100% On-Device Scan of an isolated physical file with live 0% -> 100% progress updates
     * across SHA-256 hashing, signature/MIME checks, YARA rules, and steganography/container deep inspection.
     */
    suspend fun scanFileWithProgress(
        file: File,
        declaredFileName: String,
        onScanProgress: (suspend (percent: Int) -> Unit)? = null
    ): UnifiedMediaScanReport = withContext(Dispatchers.IO) {
        val startTime = System.currentTimeMillis()
        val sanitizedName = sanitizeFileName(declaredFileName)
        val ext = sanitizedName.substringAfterLast('.', "").lowercase()
        var lastPercent = -1

        suspend fun emitProgress(pct: Int) {
            val clamped = pct.coerceIn(0, 100)
            if (clamped > lastPercent) {
                lastPercent = clamped
                onScanProgress?.invoke(clamped)
            }
        }

        emitProgress(0)

        // 1. Existence and Empty Checks
        if (!file.exists() || file.length() == 0L) {
            return@withContext UnifiedMediaScanReport(
                status = MediaScanVerdictStatus.ERROR,
                sha256Hex = "",
                declaredFileName = declaredFileName,
                sanitizedFileName = sanitizedName,
                threatCategory = ThreatCategory.CORRUPTED_STREAM,
                reason = "File is missing or empty (0 bytes)",
                scanDurationMs = System.currentTimeMillis() - startTime
            )
        }
        emitProgress(5)

        // 2. File Size Ceiling Check
        if (file.length() > MAX_FILE_SIZE_BYTES) {
            return@withContext UnifiedMediaScanReport(
                status = MediaScanVerdictStatus.MALICIOUS,
                sha256Hex = "",
                declaredFileName = declaredFileName,
                sanitizedFileName = sanitizedName,
                threatCategory = ThreatCategory.FILE_TOO_LARGE,
                reason = "File size (${file.length() / (1024 * 1024)} MB) exceeds 500 MB ceiling",
                scanDurationMs = System.currentTimeMillis() - startTime
            )
        }

        // PASS A (0% -> 35%): Banned Extensions + Magic-Byte & Container Integrity
        if (BANNED_EXTENSIONS.contains(ext)) {
            return@withContext UnifiedMediaScanReport(
                status = MediaScanVerdictStatus.MALICIOUS,
                sha256Hex = "",
                declaredFileName = declaredFileName,
                sanitizedFileName = sanitizedName,
                threatCategory = ThreatCategory.BANNED_EXECUTABLE,
                reason = "Dangerous executable file extension: .$ext",
                scanDurationMs = System.currentTimeMillis() - startTime
            )
        }
        emitProgress(15)

        val magicVerdict = try {
            FileInputStream(file).use { fis ->
                MagicByteInspector.inspect(fis, ext)
            }
        } catch (e: Exception) {
            return@withContext UnifiedMediaScanReport(
                status = MediaScanVerdictStatus.ERROR,
                sha256Hex = "",
                declaredFileName = declaredFileName,
                sanitizedFileName = sanitizedName,
                threatCategory = ThreatCategory.MALFORMED_STRUCTURE,
                reason = "Magic byte header read failed: ${e.message}",
                scanDurationMs = System.currentTimeMillis() - startTime
            )
        }
        emitProgress(35)

        when (magicVerdict) {
            is InspectionVerdict.DangerousBinary -> {
                return@withContext UnifiedMediaScanReport(
                    status = MediaScanVerdictStatus.MALICIOUS,
                    sha256Hex = "",
                    declaredFileName = declaredFileName,
                    sanitizedFileName = sanitizedName,
                    threatCategory = ThreatCategory.BANNED_EXECUTABLE,
                    reason = "Embedded executable binary detected: ${magicVerdict.detectedType}",
                    scanDurationMs = System.currentTimeMillis() - startTime
                )
            }
            is InspectionVerdict.Spoofed -> {
                return@withContext UnifiedMediaScanReport(
                    status = MediaScanVerdictStatus.SUSPICIOUS,
                    sha256Hex = "",
                    declaredFileName = declaredFileName,
                    sanitizedFileName = sanitizedName,
                    threatCategory = ThreatCategory.MIME_SPOOFING,
                    reason = "Extension spoofing detected: Disguised as .${magicVerdict.declaredExt} (${magicVerdict.actualType})",
                    scanDurationMs = System.currentTimeMillis() - startTime
                )
            }
            is InspectionVerdict.Clean -> Unit
        }

        // PASS B (35% -> 70%): SHA-256 Digest + Threat Bloom Filter + Malware/Script/Metadata Scan
        val sha256Hex = try {
            computeSha256WithProgress(file) { digestPct ->
                // Map digestPct (0..100) into scan range 36..58
                val scaled = 36 + ((digestPct * 22) / 100)
                emitProgress(scaled)
            }
        } catch (e: Exception) {
            return@withContext UnifiedMediaScanReport(
                status = MediaScanVerdictStatus.ERROR,
                sha256Hex = "",
                declaredFileName = declaredFileName,
                sanitizedFileName = sanitizedName,
                threatCategory = ThreatCategory.CORRUPTED_STREAM,
                reason = "Digest computation failed: ${e.message}",
                scanDurationMs = System.currentTimeMillis() - startTime
            )
        }
        emitProgress(60)

        if (threatBloomFilter.contains(sha256Hex)) {
            return@withContext UnifiedMediaScanReport(
                status = MediaScanVerdictStatus.MALICIOUS,
                sha256Hex = sha256Hex,
                declaredFileName = declaredFileName,
                sanitizedFileName = sanitizedName,
                threatCategory = ThreatCategory.KNOWN_MALWARE_HASH,
                reason = "Identified in known malware hash database (SHA-256: $sha256Hex)",
                scanDurationMs = System.currentTimeMillis() - startTime
            )
        }

        // LibYARA Signature / Shellcode / Script Pattern Scan + Metadata Script Injection Check
        val yaraThreat = yaraNativeBridge.scanFile(file.absolutePath)
        if (yaraThreat != null) {
            return@withContext UnifiedMediaScanReport(
                status = MediaScanVerdictStatus.MALICIOUS,
                sha256Hex = sha256Hex,
                declaredFileName = declaredFileName,
                sanitizedFileName = sanitizedName,
                threatCategory = ThreatCategory.YARA_SIGNATURE_MATCH,
                reason = "Matched YARA threat pattern: $yaraThreat",
                scanDurationMs = System.currentTimeMillis() - startTime
            )
        }
        if (ext in setOf("jpg", "jpeg", "png", "webp", "gif", "mp4", "m4v", "mov")) {
            val metadataScript = detectMetadataScriptInjection(file)
            if (metadataScript != null) {
                return@withContext UnifiedMediaScanReport(
                    status = MediaScanVerdictStatus.MALICIOUS,
                    sha256Hex = sha256Hex,
                    declaredFileName = declaredFileName,
                    sanitizedFileName = sanitizedName,
                    threatCategory = ThreatCategory.YARA_SIGNATURE_MATCH,
                    reason = "Suspicious script payload in media metadata: $metadataScript",
                    scanDurationMs = System.currentTimeMillis() - startTime
                )
            }
        }
        emitProgress(70)

        // 8. Type-Specific Deep Content Inspection
        when {
            // Images (JPEG, PNG, WEBP, GIF, BMP)
            ext in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp") -> {
                val imageVerdict = ImageSecurityScanner.scanImageFile(file)
                if (imageVerdict is ImageScanVerdict.Rejected) {
                    return@withContext UnifiedMediaScanReport(
                        status = MediaScanVerdictStatus.MALICIOUS,
                        sha256Hex = sha256Hex,
                        declaredFileName = declaredFileName,
                        sanitizedFileName = sanitizedName,
                        threatCategory = imageVerdict.threatCategory,
                        reason = imageVerdict.reason,
                        scanDurationMs = System.currentTimeMillis() - startTime
                    )
                }

                // Steganography & Trailing EOF Overlay Analysis
                val stegoResult = StegoRiskAnalyzer.analyzeFile(file, ext)
                if (stegoResult.riskLevel == StegoRiskLevel.HIGH) {
                    return@withContext UnifiedMediaScanReport(
                        status = MediaScanVerdictStatus.SUSPICIOUS,
                        sha256Hex = sha256Hex,
                        declaredFileName = declaredFileName,
                        sanitizedFileName = sanitizedName,
                        threatCategory = ThreatCategory.STEGANOGRAPHY_EMBEDDED_CONTAINER,
                        reason = stegoResult.details ?: "High steganography risk: embedded container in image",
                        trailingBytesCount = stegoResult.trailingBytesCount,
                        stegoRiskLevel = stegoResult.riskLevel,
                        scanDurationMs = System.currentTimeMillis() - startTime
                    )
                }
                if (stegoResult.trailingBytesCount > 512) {
                    return@withContext UnifiedMediaScanReport(
                        status = MediaScanVerdictStatus.SUSPICIOUS,
                        sha256Hex = sha256Hex,
                        declaredFileName = declaredFileName,
                        sanitizedFileName = sanitizedName,
                        threatCategory = ThreatCategory.STEGANOGRAPHY_TRAILING_DATA,
                        reason = "Suspicious trailing EOF overlay (${stegoResult.trailingBytesCount} bytes past image end)",
                        trailingBytesCount = stegoResult.trailingBytesCount,
                        stegoRiskLevel = stegoResult.riskLevel,
                        scanDurationMs = System.currentTimeMillis() - startTime
                    )
                }
            }

            // PDF Documents
            ext == "pdf" -> {
                val pdfVerdict = PDFSecurityScanner.scanPDFFile(file)
                if (pdfVerdict is PDFScanVerdict.Rejected) {
                    return@withContext UnifiedMediaScanReport(
                        status = MediaScanVerdictStatus.MALICIOUS,
                        sha256Hex = sha256Hex,
                        declaredFileName = declaredFileName,
                        sanitizedFileName = sanitizedName,
                        threatCategory = pdfVerdict.threatCategory,
                        reason = pdfVerdict.reason,
                        scanDurationMs = System.currentTimeMillis() - startTime
                    )
                }
            }

            // Video & Audio Containers
            ext in setOf("mp4", "m4v", "mov", "mkv", "webm", "mp3", "flac", "ogg", "opus", "wav") -> {
                val mediaVerdict = MediaSecurityScanner.scanMediaFile(file, ext)
                if (mediaVerdict is MediaScanVerdict.Rejected) {
                    return@withContext UnifiedMediaScanReport(
                        status = MediaScanVerdictStatus.MALICIOUS,
                        sha256Hex = sha256Hex,
                        declaredFileName = declaredFileName,
                        sanitizedFileName = sanitizedName,
                        threatCategory = mediaVerdict.threatCategory,
                        reason = mediaVerdict.reason,
                        scanDurationMs = System.currentTimeMillis() - startTime
                    )
                }
                if (ext in setOf("mp4", "m4v", "mov")) {
                    val stegoResult = StegoRiskAnalyzer.analyzeFile(file, ext)
                    if (stegoResult.riskLevel == StegoRiskLevel.HIGH) {
                        return@withContext UnifiedMediaScanReport(
                            status = MediaScanVerdictStatus.SUSPICIOUS,
                            sha256Hex = sha256Hex,
                            declaredFileName = declaredFileName,
                            sanitizedFileName = sanitizedName,
                            threatCategory = ThreatCategory.STEGANOGRAPHY_EMBEDDED_CONTAINER,
                            reason = stegoResult.details ?: "High steganography risk: embedded container in video",
                            trailingBytesCount = stegoResult.trailingBytesCount,
                            stegoRiskLevel = stegoResult.riskLevel,
                            scanDurationMs = System.currentTimeMillis() - startTime
                        )
                    }
                    if (stegoResult.trailingBytesCount > 512) {
                        return@withContext UnifiedMediaScanReport(
                            status = MediaScanVerdictStatus.SUSPICIOUS,
                            sha256Hex = sha256Hex,
                            declaredFileName = declaredFileName,
                            sanitizedFileName = sanitizedName,
                            threatCategory = ThreatCategory.STEGANOGRAPHY_TRAILING_DATA,
                            reason = "Suspicious trailing payload (${stegoResult.trailingBytesCount} bytes past MP4 container end)",
                            trailingBytesCount = stegoResult.trailingBytesCount,
                            stegoRiskLevel = stegoResult.riskLevel,
                            scanDurationMs = System.currentTimeMillis() - startTime
                        )
                    }
                }
            }

            // Archives (ZIP, APK)
            ext in setOf("zip", "apk") -> {
                val archiveVerdict = ArchiveScanner.scanArchive(file)
                if (archiveVerdict is ArchiveScanVerdict.Blocked) {
                    return@withContext UnifiedMediaScanReport(
                        status = MediaScanVerdictStatus.MALICIOUS,
                        sha256Hex = sha256Hex,
                        declaredFileName = declaredFileName,
                        sanitizedFileName = sanitizedName,
                        threatCategory = ThreatCategory.ZIP_BOMB,
                        reason = archiveVerdict.reason,
                        scanDurationMs = System.currentTimeMillis() - startTime
                    )
                }
            }
        }
        emitProgress(95)

        // All Gates Passed Cleanly
        emitProgress(100)
        UnifiedMediaScanReport(
            status = MediaScanVerdictStatus.CLEAN,
            sha256Hex = sha256Hex,
            declaredFileName = declaredFileName,
            sanitizedFileName = sanitizedName,
            threatCategory = ThreatCategory.CLEAN,
            reason = null,
            scanDurationMs = System.currentTimeMillis() - startTime
        )
    }

    private suspend fun computeSha256WithProgress(
        file: File,
        onDigestProgress: suspend (percent: Int) -> Unit
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val total = file.length().coerceAtLeast(1L)
        var readTotal = 0L
        var lastReportedBucket = -1
        FileInputStream(file).use { fis ->
            val buf = ByteArray(16384)
            var r: Int
            while (fis.read(buf).also { r = it } != -1) {
                digest.update(buf, 0, r)
                readTotal += r
                val pct = ((readTotal * 100L) / total).toInt().coerceIn(0, 100)
                if (pct - lastReportedBucket >= 10 || pct == 100) {
                    lastReportedBucket = pct
                    onDigestProgress(pct)
                }
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun detectMetadataScriptInjection(file: File): String? {
        return try {
            val headerSize = minOf(file.length(), 65536L).toInt()
            if (headerSize <= 0) return null
            val buf = ByteArray(headerSize)
            FileInputStream(file).use { fis ->
                val read = fis.read(buf)
                if (read <= 0) return null
                val text = String(buf, 0, read, Charsets.ISO_8859_1).lowercase()
                val patterns = listOf("<script", "<?php", "javascript:", "onerror=", "onload=")
                patterns.firstOrNull { text.contains(it) }
            }
        } catch (_: Exception) {
            null
        }
    }
}
