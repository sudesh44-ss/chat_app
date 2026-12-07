package com.nexa.app.core.group

import com.nexa.app.core.crypto.SenderKeyDistributionMessage
import com.nexa.app.core.crypto.SenderKeyRecord
import java.util.concurrent.ConcurrentHashMap

/**
 * Durable, member-scoped persistence for Signal-style group sender keys.
 *
 * The crypto engine keeps sender keys in memory for speed. Without a durable mirror a process
 * restart would either lose the chain (members can no longer decrypt) or - worse - regenerate an
 * epoch from scratch and re-use key material. [StoredGroupSenderKey] captures the *exact* epoch,
 * iteration, chain key and signing key so the engine can be rehydrated without weakening forward
 * secrecy.
 *
 * Implementations may be Room-backed, file-backed or (for tests / fallback) in-memory. The store is
 * deliberately keyed by `(groupId, senderNxId)` because every member owns an independent sender chain.
 */
interface GroupSenderKeyStore {

    fun load(groupId: String, senderNxId: String): StoredGroupSenderKey?

    fun save(key: StoredGroupSenderKey)

    fun remove(groupId: String, senderNxId: String)

    fun removeGroup(groupId: String)

    fun keysForGroup(groupId: String): List<StoredGroupSenderKey>

    /** Highest epoch known for a group, used to detect rollback / replay of distributions. */
    fun currentEpoch(groupId: String): Long

    fun advanceEpoch(groupId: String, atLeast: Long): Long
}

/**
 * Immutable serializable snapshot of a sender key. Key material is stored as hex so it can be written
 * into `SharedPreferences`, SQLCipher or a JSON payload without depending on Android-only Base64.
 */
data class StoredGroupSenderKey(
    val groupId: String,
    val senderNxId: String,
    val epoch: Long,
    val iteration: Int,
    val chainKeyHex: String,
    val signingPublicKeyHex: String,
    val signingPrivateKeyHex: String? = null,
    val updatedAt: Long = 0L
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as StoredGroupSenderKey
        if (groupId != other.groupId) return false
        if (senderNxId != other.senderNxId) return false
        if (epoch != other.epoch) return false
        if (iteration != other.iteration) return false
        if (chainKeyHex != other.chainKeyHex) return false
        if (signingPublicKeyHex != other.signingPublicKeyHex) return false
        if (signingPrivateKeyHex != other.signingPrivateKeyHex) return false
        return true
    }

    override fun hashCode(): Int {
        var result = groupId.hashCode()
        result = 31 * result + senderNxId.hashCode()
        result = 31 * result + epoch.hashCode()
        result = 31 * result + iteration
        result = 31 * result + chainKeyHex.hashCode()
        result = 31 * result + signingPublicKeyHex.hashCode()
        result = 31 * result + (signingPrivateKeyHex?.hashCode() ?: 0)
        return result
    }

    fun toRecord(): SenderKeyRecord? {
        val chain = GroupKeyHex.decode(chainKeyHex) ?: return null
        val publicKey = GroupKeyHex.decode(signingPublicKeyHex) ?: return null
        val privateKey = signingPrivateKeyHex?.let { GroupKeyHex.decode(it) }
        return SenderKeyRecord(
            epoch = epoch,
            iteration = iteration,
            chainKey = chain,
            signingPrivateKey = privateKey,
            signingPublicKey = publicKey
        )
    }

    fun toDistribution(): SenderKeyDistributionMessage? {
        val chain = GroupKeyHex.decode(chainKeyHex) ?: return null
        val publicKey = GroupKeyHex.decode(signingPublicKeyHex) ?: return null
        return SenderKeyDistributionMessage(
            groupId = groupId,
            senderNxId = senderNxId,
            epoch = epoch,
            iteration = iteration,
            chainKey = chain,
            signingPublicKey = publicKey
        )
    }

    companion object {
        fun fromRecord(
            groupId: String,
            senderNxId: String,
            record: SenderKeyRecord,
            updatedAt: Long = System.currentTimeMillis()
        ): StoredGroupSenderKey = StoredGroupSenderKey(
            groupId = groupId,
            senderNxId = senderNxId,
            epoch = record.epoch,
            iteration = record.iteration,
            chainKeyHex = GroupKeyHex.encode(record.chainKey),
            signingPublicKeyHex = GroupKeyHex.encode(record.signingPublicKey),
            signingPrivateKeyHex = record.signingPrivateKey?.let { GroupKeyHex.encode(it) },
            updatedAt = updatedAt
        )
    }
}

/**
 * Thread-safe in-memory store. It is the default fallback and the backbone used by unit tests; a
 * Room-backed implementation can be swapped in without touching the coordinator.
 */
class InMemoryGroupSenderKeyStore : GroupSenderKeyStore {

    private data class Key(val groupId: String, val senderNxId: String)

    private val keys = ConcurrentHashMap<Key, StoredGroupSenderKey>()
    private val epochs = ConcurrentHashMap<String, Long>()

    override fun load(groupId: String, senderNxId: String): StoredGroupSenderKey? =
        keys[Key(groupId, senderNxId)]

    override fun save(key: StoredGroupSenderKey) {
        keys[Key(key.groupId, key.senderNxId)] = key
        advanceEpoch(key.groupId, key.epoch)
    }

    override fun remove(groupId: String, senderNxId: String) {
        keys.remove(Key(groupId, senderNxId))
    }

    override fun removeGroup(groupId: String) {
        val iterator = keys.keys.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().groupId == groupId) iterator.remove()
        }
        epochs.remove(groupId)
    }

    override fun keysForGroup(groupId: String): List<StoredGroupSenderKey> =
        keys.entries.filter { it.key.groupId == groupId }.map { it.value }

    override fun currentEpoch(groupId: String): Long = epochs[groupId] ?: 1L

    override fun advanceEpoch(groupId: String, atLeast: Long): Long =
        epochs.merge(groupId, atLeast) { current, candidate -> maxOf(current, candidate) } ?: atLeast
}

/** Hex helpers shared by the store and envelope codec. */
object GroupKeyHex {

    private const val HEX = "0123456789abcdef"

    fun encode(bytes: ByteArray): String {
        val out = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            out.append(HEX[v ushr 4])
            out.append(HEX[v and 0x0F])
        }
        return out.toString()
    }

    fun decode(hex: String): ByteArray? {
        if (hex.length % 2 != 0) return null
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(hex[i * 2], 16)
            val lo = Character.digit(hex[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }
}
