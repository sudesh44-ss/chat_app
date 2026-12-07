package com.nexa.app.core.transfer

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32

/**
 * #36 — Per-chunk corruption recovery.
 *
 * A single bit-flipped 64 KB chunk currently fails the whole-file SHA-256 at the end of a 100 MB
 * transfer. Every chunk now carries a CRC32; the receiver verifies each chunk as it lands and
 * re-requests only the corrupt 64 KB, not the entire file.
 */
object ChunkChecksum {

    const val DEFAULT_CHUNK_SIZE = 64 * 1024

    data class Chunk(val index: Int, val bytes: ByteArray, val crc32: Long)

    sealed class VerifyResult {
        data object AllValid : VerifyResult()
        data class Corrupt(val indices: List<Int>) : VerifyResult()
    }

    fun crc32(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): Long {
        val crc = CRC32()
        crc.update(bytes, offset, length)
        return crc.value
    }

    /**
     * Split a payload into chunks, each with its own CRC32. Wire format: append the 4-byte big-endian
     * CRC to every chunk so a single chunk is self-verifying and independently retryable.
     */
    fun frame(bytes: ByteArray, chunkSize: Int = DEFAULT_CHUNK_SIZE): List<Chunk> {
        require(chunkSize > 0) { "chunkSize must be positive" }
        val out = ArrayList<Chunk>()
        var index = 0
        var offset = 0
        while (offset < bytes.size) {
            val len = minOf(chunkSize, bytes.size - offset)
            val payload = bytes.copyOfRange(offset, offset + len)
            out.add(Chunk(index, payload, crc32(payload)))
            offset += len
            index++
        }
        return out
    }

    /** 4-byte big-endian CRC suffix for a chunk body. */
    fun encodeChunkWithCrc(payload: ByteArray): ByteArray {
        val crc = crc32(payload)
        val out = ByteArrayOutputStream(payload.size + 4)
        out.write(payload)
        out.write(byteArrayOf(
            ((crc ushr 24) and 0xFF).toByte(),
            ((crc ushr 16) and 0xFF).toByte(),
            ((crc ushr 8) and 0xFF).toByte(),
            (crc and 0xFF).toByte()
        ))
        return out.toByteArray()
    }

    /** Verify a framed chunk; returns payload without the CRC suffix, or null when corrupt. */
    fun decodeAndVerify(framed: ByteArray): ByteArray? {
        if (framed.size < 4) return null
        val payload = framed.copyOfRange(0, framed.size - 4)
        val expected = ((framed[framed.size - 4].toLong() and 0xFF) shl 24) or
            ((framed[framed.size - 3].toLong() and 0xFF) shl 16) or
            ((framed[framed.size - 2].toLong() and 0xFF) shl 8) or
            (framed[framed.size - 1].toLong() and 0xFF)
        return if (crc32(payload) == expected) payload else null
    }

    /** Compare received chunks against the manifest; only corrupt indices are re-requested. */
    fun verify(expectedCrcs: List<Long>, received: Map<Int, ByteArray>): VerifyResult {
        val corrupt = expectedCrcs.indices.filter { index ->
            val chunk = received[index] ?: return@filter true
            crc32(chunk) != expectedCrcs[index]
        }
        return if (corrupt.isEmpty()) VerifyResult.AllValid else VerifyResult.Corrupt(corrupt)
    }
}
