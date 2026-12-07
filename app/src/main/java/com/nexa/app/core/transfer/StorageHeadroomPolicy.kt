package com.nexa.app.core.transfer

/**
 * Storage guard used before any download/decrypt starts.
 *
 * The reference architecture requires `availableBytes > fileSize + 200 MB` headroom so a 100 MB
 * file cannot fill the disk mid-write and corrupt the staged `.part` file. The older sandbox rule
 * only required `fileSize * 1.5`, which is too small for small files and too large for some edge
 * cases; the final rule is the stricter of the two.
 */
object StorageHeadroomPolicy {

    const val MIN_FREE_MARGIN_BYTES: Long = 200L * 1024L * 1024L // 200 MB
    const val HEADROOM_MULTIPLIER: Double = 1.5

    /** Bytes that must remain free before accepting a file of [requiredBytes]. */
    fun requiredFreeBytes(requiredBytes: Long): Long {
        if (requiredBytes <= 0L) return MIN_FREE_MARGIN_BYTES
        val multiplied = Math.ceil(requiredBytes.toDouble() * HEADROOM_MULTIPLIER).toLong()
        val withMargin = requiredBytes + MIN_FREE_MARGIN_BYTES
        return maxOf(multiplied, withMargin)
    }

    fun hasSufficientStorage(availableBytes: Long, fileSizeBytes: Long): Boolean =
        availableBytes >= requiredFreeBytes(fileSizeBytes)
}
