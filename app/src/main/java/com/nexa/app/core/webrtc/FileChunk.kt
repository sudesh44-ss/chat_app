package com.nexa.app.core.webrtc

import com.nexa.app.core.transfer.ChunkChecksum
import java.nio.ByteBuffer

/**
 * Binary Chunk Wire Format for WebRTC RTCDataChannel Streaming.
 *
 * Current header (19 bytes):
 * `[Magic: 2B "NX"][Transfer ID: 8B][Chunk Index: 4B][Is EOF: 1B][CRC32: 4B][Payload]`
 *
 * A per-chunk CRC32 lets the receiver detect a bit-flip in one 64 KB frame and re-request only
 * that chunk instead of discarding the whole file. Frames without the `NX` magic are still parsed
 * with the legacy 13-byte header (whole-file SHA-256 remains the final integrity gate), so an
 * in-flight transfer from an older build does not break.
 */
data class FileChunk(
    val transferId: Long,
    val chunkIndex: Int,
    val isEof: Boolean,
    val data: ByteArray,
    /** True when the frame carried a CRC32 trailer/header field. */
    val hasCrc: Boolean = false,
    /** CRC32 advertised by the sender, or null for legacy frames. */
    val expectedCrc32: Long? = null,
    /** False when [expectedCrc32] does not match the payload. */
    val crcValid: Boolean = true
) {
    /**
     * Serializes this chunk into a binary ByteBuffer ready for DataChannel transmission.
     */
    fun serialize(): ByteBuffer {
        val buffer = ByteBuffer.allocate(HEADER_SIZE + data.size)
        buffer.put(MAGIC_0)
        buffer.put(MAGIC_1)
        buffer.putLong(transferId)
        buffer.putInt(chunkIndex)
        buffer.put(if (isEof) 1.toByte() else 0.toByte())
        buffer.putInt(ChunkChecksum.crc32(data).toInt())
        buffer.put(data)
        buffer.flip()
        return buffer
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as FileChunk
        if (transferId != other.transferId) return false
        if (chunkIndex != other.chunkIndex) return false
        if (isEof != other.isEof) return false
        if (!data.contentEquals(other.data)) return false
        return true
    }

    override fun hashCode(): Int {
        var result = transferId.hashCode()
        result = 31 * result + chunkIndex
        result = 31 * result + isEof.hashCode()
        result = 31 * result + data.contentHashCode()
        return result
    }

    companion object {
        const val MAGIC_0: Byte = 0x4E // 'N'
        const val MAGIC_1: Byte = 0x58 // 'X'

        /** Legacy header: 8B transfer id + 4B index + 1B EOF. */
        const val LEGACY_HEADER_SIZE = 8 + 4 + 1 // 13 bytes
        /** Current header adds the 2-byte magic prefix and a 4-byte CRC32. */
        const val HEADER_SIZE = 2 + 8 + 4 + 1 + 4 // 19 bytes
        const val DEFAULT_CHUNK_SIZE = 64 * 1024 // 64 KB sweet spot

        /**
         * Deserializes a binary ByteBuffer received from an incoming RTCDataChannel frame.
         */
        fun deserialize(buffer: ByteBuffer): FileChunk {
            val probe = buffer.duplicate()
            val hasMagic = probe.remaining() >= 2 &&
                probe.get() == MAGIC_0 &&
                probe.get() == MAGIC_1
            if (hasMagic) {
                require(buffer.remaining() >= HEADER_SIZE) {
                    "Malformed FileChunk: buffer remaining ${buffer.remaining()} is less than header size $HEADER_SIZE"
                }
                buffer.get() // magic 0
                buffer.get() // magic 1
                val transferId = buffer.long
                val chunkIndex = buffer.int
                val isEof = buffer.get() == 1.toByte()
                val expectedCrc = buffer.int.toLong() and 0xFFFFFFFFL
                val payload = ByteArray(buffer.remaining())
                buffer.get(payload)
                val actualCrc = ChunkChecksum.crc32(payload)
                return FileChunk(
                    transferId = transferId,
                    chunkIndex = chunkIndex,
                    isEof = isEof,
                    data = payload,
                    hasCrc = true,
                    expectedCrc32 = expectedCrc,
                    crcValid = actualCrc == expectedCrc
                )
            }

            require(buffer.remaining() >= LEGACY_HEADER_SIZE) {
                "Malformed FileChunk: buffer remaining ${buffer.remaining()} is less than header size $LEGACY_HEADER_SIZE"
            }
            val transferId = buffer.long
            val chunkIndex = buffer.int
            val isEof = buffer.get() == 1.toByte()
            val payload = ByteArray(buffer.remaining())
            buffer.get(payload)
            return FileChunk(transferId, chunkIndex, isEof, payload)
        }
    }
}
