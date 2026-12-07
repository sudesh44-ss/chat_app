package com.nexa.app.core.group.nexa

import java.util.ArrayDeque

/**
 * Envelope exchanged by co-located NEXA group members over Bluetooth / Wi-Fi Direct.
 * The payload is already Sender-Key encrypted by the caller; this layer only prevents
 * loops and bounds the number of wireless relays.
 */
data class MeshGroupEnvelope(
    val packetId: String,
    val groupId: String,
    val originNxId: String,
    val remainingHops: Int,
    val ciphertext: ByteArray,
    val createdAtEpochMs: Long
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MeshGroupEnvelope) return false
        return packetId == other.packetId &&
            groupId == other.groupId &&
            originNxId == other.originNxId &&
            remainingHops == other.remainingHops &&
            createdAtEpochMs == other.createdAtEpochMs &&
            ciphertext.contentEquals(other.ciphertext)
    }

    override fun hashCode(): Int {
        var result = packetId.hashCode()
        result = 31 * result + groupId.hashCode()
        result = 31 * result + originNxId.hashCode()
        result = 31 * result + remainingHops
        result = 31 * result + createdAtEpochMs.hashCode()
        result = 31 * result + ciphertext.contentHashCode()
        return result
    }
}

data class MeshAdmission(
    val accepted: Boolean,
    val duplicate: Boolean,
    val reason: String?,
    /** Envelope to relay with the hop counter already decremented; null when terminal. */
    val forwardEnvelope: MeshGroupEnvelope?,
    val knownPeers: Int
)

/**
 * Offline "group room" router. It accepts at most [maxHops] wireless relays, drops
 * duplicates (same packet id), and never relays across group boundaries. With zero
 * internet the local room still delivers to every peer in radio range; when one peer
 * regains connectivity it may become the optional gateway.
 *
 * One router instance must be used per physical device: the duplicate filter is local
 * to that device and is never shared across relays.
 */
class GroupMeshRoomRouter(
    private val maxHops: Int = DEFAULT_MAX_HOPS,
    private val seenCapacity: Int = 512
) {
    companion object {
        const val DEFAULT_MAX_HOPS = 3
    }

    private val seen = ArrayDeque<String>()
    private val seenLookup = HashSet<String>()

    fun knownPacketCount(): Int = seenLookup.size

    fun reset() {
        seen.clear()
        seenLookup.clear()
    }

    fun admit(envelope: MeshGroupEnvelope): MeshAdmission {
        if (envelope.packetId.isBlank() || envelope.groupId.isBlank() || envelope.originNxId.isBlank()) {
            return MeshAdmission(false, false, "malformed_envelope", null, seenLookup.size)
        }
        if (envelope.remainingHops !in 0..maxHops) {
            return MeshAdmission(false, false, "hop_budget_exceeded", null, seenLookup.size)
        }
        if (seenLookup.contains(envelope.packetId)) {
            return MeshAdmission(true, true, "duplicate", null, seenLookup.size)
        }
        remember(envelope.packetId)

        val forwarded = if (envelope.remainingHops > 0) {
            envelope.copy(remainingHops = envelope.remainingHops - 1)
        } else {
            null
        }
        return MeshAdmission(true, false, null, forwarded, seenLookup.size)
    }

    /** Banner shown above the composer while the room is active. */
    fun banner(peerCount: Int): String {
        val peers = peerCount.coerceAtLeast(0)
        return "Offline Mesh Room \u00B7 $peers Peers"
    }

    /**
     * A gateway sync is only offered when the local device has internet, or when at
     * least one room peer has confirmed connectivity and can relay on our behalf.
     */
    fun gatewaySyncAvailable(hasInternet: Boolean, peersWithInternet: Int): Boolean =
        hasInternet || peersWithInternet > 0

    private fun remember(packetId: String) {
        if (seenLookup.add(packetId)) {
            seen.addLast(packetId)
            while (seen.size > seenCapacity) {
                val evicted = seen.removeFirst()
                seenLookup.remove(evicted)
            }
        }
    }
}
