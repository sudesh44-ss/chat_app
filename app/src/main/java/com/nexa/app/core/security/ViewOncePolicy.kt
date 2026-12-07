package com.nexa.app.core.security

import java.io.File

/**
 * #35 — View Once / sensitive media protection.
 *
 * A 1x photo must not be screenshot-able, must not land in the gallery, and must be destroyed
 * from the local vault the moment the viewer closes.
 */
object ViewOncePolicy {

    /** `FLAG_SECURE` is applied while a view-once viewer (or heavily sensitive chat) is on screen. */
    fun requiresFlagSecure(isViewOnceMessage: Boolean, sensitiveChat: Boolean = false): Boolean =
        isViewOnceMessage || sensitiveChat

    /** View-once media never gets copied into the MediaStore/gallery. */
    fun canExportToGallery(isViewOnceMessage: Boolean): Boolean = !isViewOnceMessage

    /** Re-download allowed only while still unopened and inside the buffer TTL. */
    fun canReopen(isAlreadyOpened: Boolean, downloadedAtMs: Long, nowMs: Long, ttlMs: Long): Boolean =
        !isAlreadyOpened && nowMs - downloadedAtMs < ttlMs

    /** Shown once after closing the viewer. */
    const val CLOSED_NOTICE = "Photo opened · Removed from this device"

    /**
     * Cryptographic zero-fill delete: overwrite the file with zeros (and its length), fsync, then
     * delete. On flash storage this is best-effort for physical recovery, but it removes the
     * recoverable plaintext from the app sandbox immediately.
     */
    fun zeroFillAndDelete(file: File): Boolean {
        if (!file.exists() || !file.isFile) return false
        return runCatching {
            val length = file.length()
            java.io.RandomAccessFile(file, "rws").use { raf ->
                val buffer = ByteArray(8 * 1024)
                var remaining = length
                while (remaining > 0) {
                    val chunk = minOf(buffer.size.toLong(), remaining).toInt()
                    raf.write(buffer, 0, chunk)
                    remaining -= chunk
                }
                raf.fd.sync()
            }
            file.delete()
        }.getOrDefault(false)
    }
}
