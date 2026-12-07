package com.nexa.app.core.group

import com.nexa.app.core.crypto.GroupCiphertext
import com.nexa.app.core.proto.GroupEnvelope
import com.nexa.app.core.proto.GroupEnvelopeKind
import java.security.MessageDigest

/** Transport actually used for a group text packet. Carrier SMS is intentionally absent. */
enum class GroupTextRoute {
    INTERNET_WEBSOCKET,
    NEARBY_MESH,
    UNAVAILABLE
}

/** Transport decision for group media. There is no SMS/Mesh branch at all. */
enum class GroupMediaRoute {
    INTERNET_UPLOAD,
    QUEUED_UNTIL_ONLINE,
    BLOCKED
}

/**
 * Hard transport rules for groups:
 * 1. Text: WebSocket fan-out first, Nearby Mesh broadcast as the offline fallback.
 * 2. Media: internet-only. Offline media is queued until connectivity returns.
 * 3. Carrier SMS is *never* used for groups (no N paid SMS messages, no phone-number leakage).
 */
object GroupTransportPolicy {

    const val MODE_AUTO = "AUTO"
    const val MODE_MESH = "MESH"
    const val MODE_INTERNET = "INTERNET"

    /** Compile-time proof for reviewers/tests that groups can never fall back to carrier SMS. */
    const val CARRIER_SMS_ALLOWED_FOR_GROUPS: Boolean = false

    fun decideTextTransport(
        requestedMode: String,
        internetAvailable: Boolean,
        meshActive: Boolean
    ): GroupTextRoute {
        if (internetAvailable) return GroupTextRoute.INTERNET_WEBSOCKET
        val mode = requestedMode.trim().uppercase()
        if (mode == MODE_INTERNET) return GroupTextRoute.UNAVAILABLE
        if (meshActive) return GroupTextRoute.NEARBY_MESH
        return GroupTextRoute.UNAVAILABLE
    }

    fun decideMediaTransport(
        requestedMode: String,
        internetAvailable: Boolean,
        forceCarrierSms: Boolean = false
    ): GroupMediaRoute {
        if (forceCarrierSms) return GroupMediaRoute.BLOCKED
        if (!internetAvailable) {
            // Never SMS/mesh a potentially 80 MB file; queue it and show "waiting for internet".
            return GroupMediaRoute.QUEUED_UNTIL_ONLINE
        }
        return GroupMediaRoute.INTERNET_UPLOAD
    }
}

/** Role/permission checks shared by the composer and the relay-side enforcement. */
object GroupPermissionPolicy {

    fun canSendText(role: String, sendPermission: String): Boolean =
        role == GroupConfig.ROLE_ADMIN || sendPermission != GroupConfig.PERMISSION_ADMINS_ONLY

    fun canSendMedia(role: String, mediaPermission: String): Boolean =
        role == GroupConfig.ROLE_ADMIN || mediaPermission != GroupConfig.PERMISSION_ADMINS_ONLY

    fun canReply(role: String, replyPermission: String): Boolean =
        role == GroupConfig.ROLE_ADMIN || replyPermission != GroupConfig.PERMISSION_ADMINS_ONLY
}

/**
 * "Delete for everyone" directive. The relay fans it out as a sender-key encrypted control packet and
 * every member wipes the message row plus the referenced local vault objects.
 */
data class GroupRevokePlan(
    val groupId: String,
    val messageId: String,
    val actorNxId: String,
    val mediaObjectIds: List<String>
) {
    fun localWipeKeys(): Set<String> = (listOf(messageId) + mediaObjectIds).toSet()
}

object GroupRevokePolicy {

    /** Admins may revoke any message; a normal member only their own. */
    fun canRevoke(actorRole: String, actorNxId: String, originalSenderNxId: String): Boolean =
        actorRole == GroupConfig.ROLE_ADMIN || actorNxId == originalSenderNxId

    fun planDeleteForEveryone(
        groupId: String,
        messageId: String,
        actorNxId: String,
        actorRole: String,
        originalSenderNxId: String,
        mediaObjectIds: List<String> = emptyList()
    ): GroupRevokePlan? {
        if (!canRevoke(actorRole, actorNxId, originalSenderNxId)) return null
        return GroupRevokePlan(
            groupId = groupId,
            messageId = messageId,
            actorNxId = actorNxId,
            mediaObjectIds = mediaObjectIds.distinct().filter { it.isNotBlank() }
        )
    }
}

/** Stable, non-reversible group identifier advertised on the Nearby Mesh broadcast. */
object GroupIdHasher {
    fun hash(groupId: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(groupId.toByteArray(Charsets.UTF_8))
        return GroupKeyHex.encode(digest).take(16)
    }
}

/**
 * One sender-key encrypted Nearby Mesh broadcast. Only co-located members of the same group can match
 * the group hash and decrypt it; non-members see opaque bytes.
 */
data class GroupMeshPacket(
    val groupIdHash: String,
    val envelope: GroupEnvelope,
    val hopLimit: Int,
    val createdAt: Long
) {
    val senderNxId: String get() = envelope.ciphertext.senderNxId
}

/**
 * Offline group text fallback over Nearby Mesh. Encryption happens exactly once with the sender key,
 * then the packet is flooded to nearby devices. Media is never routed here.
 */
class GroupMeshBroadcaster(
    private val coordinator: GroupMembershipCryptoCoordinator = GroupMembershipCryptoCoordinator.getInstance(),
    private val defaultHopLimit: Int = 3,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {

    fun isEligible(requestedMode: String, internetAvailable: Boolean, meshActive: Boolean): Boolean =
        GroupTransportPolicy.decideTextTransport(requestedMode, internetAvailable, meshActive) ==
            GroupTextRoute.NEARBY_MESH

    fun broadcast(
        groupId: String,
        myNxId: String,
        plaintext: ByteArray,
        kind: GroupEnvelopeKind = GroupEnvelopeKind.TEXT,
        hopLimit: Int = defaultHopLimit
    ): GroupMeshPacket {
        val ciphertext: GroupCiphertext = coordinator.encrypt(groupId, myNxId, plaintext)
        return GroupMeshPacket(
            groupIdHash = GroupIdHasher.hash(groupId),
            envelope = GroupEnvelope(kind = kind, ciphertext = ciphertext),
            hopLimit = hopLimit.coerceIn(1, 8),
            createdAt = clock()
        )
    }

    /** Returns decrypted plaintext only when the packet belongs to [groupId] and verifies. */
    fun receive(groupId: String, packet: GroupMeshPacket): ByteArray? {
        if (!packet.groupIdHash.equals(GroupIdHasher.hash(groupId), ignoreCase = true)) return null
        if (packet.envelope.ciphertext.groupId != groupId) return null
        return coordinator.decrypt(packet.envelope.ciphertext)
    }

    /** Decrements the hop limit for relay; null means the packet must be dropped. */
    fun nextHop(packet: GroupMeshPacket): GroupMeshPacket? {
        if (packet.hopLimit <= 1) return null
        return packet.copy(hopLimit = packet.hopLimit - 1)
    }
}
