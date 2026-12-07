package com.nexa.app.core.proto

import com.nexa.app.core.crypto.GroupCiphertext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * Logical payload carried inside a sender-key encrypted group envelope.
 * The kind is *not* sensitive (it only selects how the decrypted plaintext is rendered), while the
 * actual content stays inside the ChaCha20-Poly1305 ciphertext.
 */
enum class GroupEnvelopeKind(val code: Int) {
    TEXT(1),
    MEDIA_CARD(2),
    CONTROL_MEMBER_REMOVED(3),
    CONTROL_MEMBER_LEFT(4),
    CONTROL_REVOKE(5),
    CONTROL_SILENT_P2P_PULL(6),
    CONTROL_KEY_DISTRIBUTION(7);

    companion object {
        fun fromCode(code: Int): GroupEnvelopeKind? = entries.firstOrNull { it.code == code }
    }
}

/**
 * Self-describing group envelope: one sender-key ciphertext plus the routing/epoch metadata needed to
 * decrypt it. A single envelope is fanned out to every member, which is why a 200-member group costs
 * exactly one encryption and one wire payload.
 */
data class GroupEnvelope(
    val kind: GroupEnvelopeKind,
    val ciphertext: GroupCiphertext
) {
    fun encode(): ByteArray = GroupEnvelopeCodec.encode(this)

    companion object {
        fun decode(bytes: ByteArray): GroupEnvelope? = GroupEnvelopeCodec.decode(bytes)
    }
}

/**
 * Binary codec for [GroupEnvelope].
 *
 * Wire layout (big-endian, length-prefixed):
 * ```
 * magic      : 4 bytes "NXG1"
 * version    : uint8
 * kind       : uint8
 * groupId    : UTF string
 * senderNxId : UTF string
 * epoch      : int64
 * iteration  : int32
 * nonce      : length-prefixed bytes (12)
 * ciphertext : length-prefixed bytes
 * authTag    : length-prefixed bytes (16)
 * signature  : length-prefixed bytes (64)
 * ```
 * The envelope is placed in [EncryptedMessagePayload.ciphertext] of a normal `PACKET_MESSAGE` whose
 * `group_id` is set and whose recipient is the group id. No protobuf schema change is required, so old
 * clients safely ignore it and the Go relay's membership/permission checks keep working unchanged.
 */
object GroupEnvelopeCodec {

    private val MAGIC = byteArrayOf(0x4E, 0x58, 0x47, 0x31) // "NXG1"
    private const val VERSION: Int = 1
    private const val MAX_ENVELOPE_BYTES = 2 * 1024 * 1024
    private const val MAX_GROUP_ID_BYTES = 256
    private const val MAX_NX_ID_BYTES = 256
    private const val MAX_NONCE_BYTES = 64
    private const val MAX_AUTH_TAG_BYTES = 64
    private const val MAX_SIGNATURE_BYTES = 256
    private const val MAX_CIPHERTEXT_BYTES = 1_500_000

    fun encode(envelope: GroupEnvelope): ByteArray {
        val out = ByteArrayOutputStream(256 + envelope.ciphertext.ciphertext.size)
        val data = DataOutputStream(out)
        data.write(MAGIC)
        data.writeByte(VERSION)
        data.writeByte(envelope.kind.code)
        writeBytes(data, envelope.ciphertext.groupId.toByteArray(Charsets.UTF_8))
        writeBytes(data, envelope.ciphertext.senderNxId.toByteArray(Charsets.UTF_8))
        data.writeLong(envelope.ciphertext.epoch)
        data.writeInt(envelope.ciphertext.iteration)
        writeBytes(data, envelope.ciphertext.nonce)
        writeBytes(data, envelope.ciphertext.ciphertext)
        writeBytes(data, envelope.ciphertext.authTag)
        writeBytes(data, envelope.ciphertext.signature)
        data.flush()
        return out.toByteArray()
    }

    fun decode(bytes: ByteArray): GroupEnvelope? {
        if (bytes.size < 7 || bytes.size > MAX_ENVELOPE_BYTES) return null
        return try {
            val data = DataInputStream(ByteArrayInputStream(bytes))
            val magic = ByteArray(MAGIC.size)
            data.readFully(magic)
            if (!magic.contentEquals(MAGIC)) return null
            val version = data.readUnsignedByte()
            if (version != VERSION) return null
            val kind = GroupEnvelopeKind.fromCode(data.readUnsignedByte()) ?: return null
            val groupId = readUtf(data, MAX_GROUP_ID_BYTES) ?: return null
            val senderNxId = readUtf(data, MAX_NX_ID_BYTES) ?: return null
            val epoch = data.readLong()
            val iteration = data.readInt()
            if (epoch < 0L || iteration < 0) return null
            val nonce = readBytes(data, MAX_NONCE_BYTES) ?: return null
            val ciphertext = readBytes(data, MAX_CIPHERTEXT_BYTES) ?: return null
            val authTag = readBytes(data, MAX_AUTH_TAG_BYTES) ?: return null
            val signature = readBytes(data, MAX_SIGNATURE_BYTES) ?: return null
            if (groupId.isBlank() || senderNxId.isBlank()) return null
            if (ciphertext.isEmpty() || nonce.isEmpty() || authTag.isEmpty()) return null
            GroupEnvelope(
                kind = kind,
                ciphertext = GroupCiphertext(
                    groupId = groupId,
                    senderNxId = senderNxId,
                    epoch = epoch,
                    iteration = iteration,
                    ciphertext = ciphertext,
                    authTag = authTag,
                    nonce = nonce,
                    signature = signature
                )
            )
        } catch (_: Exception) {
            null
        }
    }

    /** Wraps an envelope into a group-addressed `PACKET_MESSAGE` ready for WebSocket / mesh fan-out. */
    fun toWirePacket(
        envelope: GroupEnvelope,
        packetId: String,
        timestamp: Long
    ): NexaWirePacket = NexaWirePacket(
        packetId = packetId,
        type = PacketType.PACKET_MESSAGE,
        senderNxId = envelope.ciphertext.senderNxId,
        recipientNxId = envelope.ciphertext.groupId,
        timestamp = timestamp,
        groupId = envelope.ciphertext.groupId,
        message = EncryptedMessagePayload(
            conversationSeq = envelope.ciphertext.iteration.toLong(),
            ciphertext = envelope.encode()
        )
    )

    /** Returns the envelope carried by [packet], or null when this is not a sender-key group packet. */
    fun fromWirePacket(packet: NexaWirePacket): GroupEnvelope? {
        if (packet.groupId.isBlank()) return null
        val payload = packet.message ?: return null
        if (payload.ciphertext.isEmpty()) return null
        val envelope = decode(payload.ciphertext) ?: return null
        if (envelope.ciphertext.groupId != packet.groupId) return null
        return envelope
    }

    fun isGroupEnvelope(packet: NexaWirePacket): Boolean {
        if (packet.groupId.isBlank()) return false
        val bytes = packet.message?.ciphertext ?: return false
        if (bytes.size < MAGIC.size) return false
        for (i in MAGIC.indices) {
            if (bytes[i] != MAGIC[i]) return false
        }
        return true
    }

    private fun writeBytes(data: DataOutputStream, value: ByteArray) {
        data.writeInt(value.size)
        if (value.isNotEmpty()) data.write(value)
    }

    private fun readBytes(data: DataInputStream, max: Int): ByteArray? {
        val length = data.readInt()
        if (length < 0 || length > max) return null
        val value = ByteArray(length)
        data.readFully(value)
        return value
    }

    private fun readUtf(data: DataInputStream, maxBytes: Int): String? {
        val bytes = readBytes(data, maxBytes) ?: return null
        return try {
            String(bytes, Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }
}
