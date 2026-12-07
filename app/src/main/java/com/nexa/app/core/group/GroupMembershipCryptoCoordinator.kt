package com.nexa.app.core.group

import com.nexa.app.core.crypto.GroupCiphertext
import com.nexa.app.core.crypto.GroupSenderKeyEngine
import com.nexa.app.core.crypto.SenderKeyDistributionMessage
import java.util.concurrent.ConcurrentHashMap

/** The membership transition that triggered a sender-key rotation. */
enum class GroupMembershipEvent {
    MEMBER_JOINED,
    MEMBER_LEFT,
    MEMBER_REMOVED
}

/**
 * Result of rotating our own sender key after a membership change.
 *
 * [recipientNxIds] is the *exact* fan-out list: active members only, always excluding ourselves and
 * the departed member. The distribution must be delivered over an already-established pairwise E2EE
 * channel (Double Ratchet / X3DH), never in clear text and never through carrier SMS.
 */
data class GroupRotationOutcome(
    val groupId: String,
    val myNxId: String,
    val event: GroupMembershipEvent,
    val newEpoch: Long,
    val distribution: SenderKeyDistributionMessage,
    val recipientNxIds: List<String>,
    val excludedNxIds: List<String> = emptyList()
) {
    fun isRecipient(nxId: String): Boolean = recipientNxIds.contains(nxId)

    /** True when the rotated key must not be sent to this member (e.g. the removed member). */
    fun isExcluded(nxId: String): Boolean = excludedNxIds.contains(nxId)
}

/**
 * Coordinates Signal-style sender-key lifecycle with group membership changes.
 *
 * Rules implemented here:
 * 1. Every member owns one sender chain per group; messages/files are encrypted **once** per sender.
 * 2. On leave/kick we immediately rotate our own sender key (epoch + 1) and distribute it only to
 *    remaining active members. The departed member cannot decrypt anything sent afterwards.
 * 3. On join we rotate as well, so the newcomer only receives the *current* epoch and cannot read
 *    ciphertext produced before they joined (backward secrecy).
 * 4. Rotated keys are persisted with their exact iteration so a restart never re-uses a chain key.
 * 5. The departed member's sender key is evicted from our local store, so we also stop decrypting
 *    anything they send after removal.
 */
class GroupMembershipCryptoCoordinator(
    private val engine: GroupSenderKeyEngine = GroupSenderKeyEngine(),
    private val store: GroupSenderKeyStore = InMemoryGroupSenderKeyStore(),
    private val clock: () -> Long = { System.currentTimeMillis() }
) {

    /** Guards against two membership events racing and producing two different epoch-1 keys. */
    private val groupLocks = ConcurrentHashMap<String, Any>()

    private fun lockFor(groupId: String): Any = groupLocks.getOrPut(groupId) { Any() }

    /**
     * Restores our persisted sender key into the engine, or creates the first epoch when none exists.
     * Returns the current distribution message that must be shared with active members.
     */
    fun ensureInitialized(groupId: String, myNxId: String): SenderKeyDistributionMessage =
        synchronized(lockFor(groupId)) {
            val stored = store.load(groupId, myNxId)
            if (stored != null) {
                val record = stored.toRecord()
                val distribution = stored.toDistribution()
                if (record != null && distribution != null) {
                    engine.importRecord(groupId, myNxId, record)
                    return stored.toDistribution()!!
                }
            }
            val (record, distribution) = engine.createOrRotateSenderKey(groupId, myNxId)
            persist(groupId, myNxId, record)
            distribution
        }

    /**
     * Rotates our sender key after a join / leave / kick and returns the new distribution envelope.
     *
     * [activeMemberNxIds] must be the membership snapshot *after* the change (active members only).
     * [departedNxId] must be supplied for `MEMBER_LEFT` / `MEMBER_REMOVED`.
     */
    fun rotateForMembershipChange(
        groupId: String,
        myNxId: String,
        activeMemberNxIds: List<String>,
        event: GroupMembershipEvent,
        departedNxId: String? = null
    ): GroupRotationOutcome = synchronized(lockFor(groupId)) {
        // Hydrate the persisted chain first, otherwise createOrRotate would start a fresh epoch based
        // on the in-memory default (1) and silently skip an epoch after a process restart.
        ensureInitialized(groupId, myNxId)

        val (record, distribution) = engine.createOrRotateSenderKey(groupId, myNxId)
        persist(groupId, myNxId, record)

        val excluded = when {
            departedNxId.isNullOrBlank() -> emptyList()
            else -> listOf(departedNxId)
        }
        val recipients = activeMemberNxIds
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filter { it != myNxId }
            .filter { !excluded.contains(it) }
            .distinct()
            .toList()

        if (event != GroupMembershipEvent.MEMBER_JOINED) {
            // Forward secrecy: drop the departed member's sender chain locally.
            excluded.forEach { departed ->
                engine.removeSenderKey(groupId, departed)
                store.remove(groupId, departed)
            }
        }

        GroupRotationOutcome(
            groupId = groupId,
            myNxId = myNxId,
            event = event,
            newEpoch = distribution.epoch,
            distribution = distribution,
            recipientNxIds = recipients,
            excludedNxIds = excluded
        )
    }

    /**
     * Ingests a peer's sender-key distribution (received over pairwise E2EE). Returns true when the
     * key was accepted. Older/equal epochs are rejected to prevent rollback attacks.
     */
    fun acceptDistribution(message: SenderKeyDistributionMessage): Boolean {
        val groupId = message.groupId
        synchronized(lockFor(groupId)) {
            val existing = store.load(groupId, message.senderNxId)
            if (existing != null && message.epoch <= existing.epoch) {
                return false
            }
            engine.processSenderKeyDistribution(message)
            val record = engine.exportRecord(groupId, message.senderNxId) ?: return false
            persist(groupId, message.senderNxId, record)
            return true
        }
    }

    /** Encrypts once for the whole group using our sender chain (O(1), independent of member count). */
    fun encrypt(groupId: String, myNxId: String, plaintext: ByteArray): GroupCiphertext {
        val existing = engine.exportRecord(groupId, myNxId)
        if (existing == null) {
            ensureInitialized(groupId, myNxId)
        }
        val ciphertext = engine.encrypt(groupId, myNxId, plaintext)
        engine.exportRecord(groupId, myNxId)?.let { persist(groupId, myNxId, it) }
        return ciphertext
    }

    /** Decrypts a peer's group ciphertext, verifying the Ed25519 sender signature first. */
    fun decrypt(ciphertext: GroupCiphertext): ByteArray? = engine.decrypt(ciphertext)

    fun hasSenderKey(groupId: String, senderNxId: String): Boolean = engine.hasSenderKey(groupId, senderNxId)

    fun currentEpoch(groupId: String, senderNxId: String): Long? = engine.epochOf(groupId, senderNxId)

    /** Total number of persisted sender chains for a group (one per member who shared a key). */
    fun storedKeyCount(groupId: String): Int = store.keysForGroup(groupId).size

    /** Restores every persisted sender key for a group into the engine (called after app start). */
    fun restoreGroup(groupId: String): Int {
        var restored = 0
        for (stored in store.keysForGroup(groupId)) {
            val record = stored.toRecord() ?: continue
            engine.importRecord(groupId, stored.senderNxId, record)
            restored++
        }
        return restored
    }

    /** Wipes all group key material after "delete for everyone" / leaving the group permanently. */
    fun forgetGroup(groupId: String) {
        engine.clearGroup(groupId)
        store.removeGroup(groupId)
        groupLocks.remove(groupId)
    }

    private fun persist(groupId: String, senderNxId: String, record: com.nexa.app.core.crypto.SenderKeyRecord) {
        store.save(
            StoredGroupSenderKey.fromRecord(
                groupId = groupId,
                senderNxId = senderNxId,
                record = record,
                updatedAt = clock()
            )
        )
    }

    companion object {
        @Volatile
        private var instance: GroupMembershipCryptoCoordinator? = null

        /**
         * Process-wide coordinator used by the app. Tests should construct their own instances so the
         * in-memory key material never leaks between test cases.
         */
        fun getInstance(): GroupMembershipCryptoCoordinator =
            instance ?: synchronized(this) {
                instance ?: GroupMembershipCryptoCoordinator().also { instance = it }
            }
    }
}
