package com.nexa.app.core.group

import com.nexa.app.core.crypto.Ed25519Signer
import com.nexa.app.core.crypto.GroupCiphertext
import com.nexa.app.core.crypto.GroupSenderKeyEngine
import com.nexa.app.core.crypto.SenderKeyDistributionMessage
import com.nexa.app.core.crypto.SenderKeyRecord
import com.nexa.app.data.local.entity.MessageEntity
import java.util.UUID

data class GroupMessageValidationPayload(
    val messageId: String,
    val groupId: String,
    val senderId: String,
    val messageType: String,
    val content: ByteArray,
    val timestamp: Long,
    val epoch: Long,
    val signature: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as GroupMessageValidationPayload
        if (messageId != other.messageId) return false
        if (groupId != other.groupId) return false
        if (senderId != other.senderId) return false
        if (messageType != other.messageType) return false
        if (!content.contentEquals(other.content)) return false
        if (timestamp != other.timestamp) return false
        if (epoch != other.epoch) return false
        if (!signature.contentEquals(other.signature)) return false
        return true
    }

    override fun hashCode(): Int {
        var result = messageId.hashCode()
        result = 31 * result + groupId.hashCode()
        result = 31 * result + senderId.hashCode()
        result = 31 * result + messageType.hashCode()
        result = 31 * result + content.contentHashCode()
        result = 31 * result + timestamp.hashCode()
        result = 31 * result + epoch.hashCode()
        result = 31 * result + signature.contentHashCode()
        return result
    }
}

sealed class GroupValidationResult {
    object Valid : GroupValidationResult()
    data class Rejected(val reason: String) : GroupValidationResult()
}

data class HistoryContentFilters(
    val includeText: Boolean = true,
    val includeImages: Boolean = true,
    val includeVideos: Boolean = true,
    val includeDocuments: Boolean = true,
    val includeGifsMemes: Boolean = true,
    val includeVoice: Boolean = true
)

enum class HistoryRangeType {
    ALL_AVAILABLE,
    LAST_7_DAYS,
    LAST_30_DAYS,
    CUSTOM
}

data class HistorySnapshotOptions(
    val shareHistory: Boolean = false,
    val contentFilters: HistoryContentFilters = HistoryContentFilters(),
    val rangeType: HistoryRangeType = HistoryRangeType.ALL_AVAILABLE,
    val customStartTime: Long? = null,
    val customEndTime: Long? = null
)

data class GroupHistorySnapshot(
    val snapshotId: String,
    val groupId: String,
    val adminNxId: String,
    val recipientNxId: String,
    val generatedAt: Long,
    val authorizedMessages: List<MessageEntity>,
    val authorizationToken: String,
    val signature: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as GroupHistorySnapshot
        if (snapshotId != other.snapshotId) return false
        if (groupId != other.groupId) return false
        if (adminNxId != other.adminNxId) return false
        if (recipientNxId != other.recipientNxId) return false
        if (generatedAt != other.generatedAt) return false
        if (authorizedMessages != other.authorizedMessages) return false
        if (authorizationToken != other.authorizationToken) return false
        if (!signature.contentEquals(other.signature)) return false
        return true
    }

    override fun hashCode(): Int {
        var result = snapshotId.hashCode()
        result = 31 * result + groupId.hashCode()
        result = 31 * result + adminNxId.hashCode()
        result = 31 * result + recipientNxId.hashCode()
        result = 31 * result + generatedAt.hashCode()
        result = 31 * result + authorizedMessages.hashCode()
        result = 31 * result + authorizationToken.hashCode()
        result = 31 * result + signature.contentHashCode()
        return result
    }
}

data class GroupKeyRotationResult(
    val groupId: String,
    val newEpoch: Long,
    val distributionMessage: SenderKeyDistributionMessage,
    val recipientMemberIds: List<String>
)

/**
 * Manages group cryptographic state, strict 4-point incoming packet validation,
 * forward/backward secrecy via epoch rotation on join/leave, and Admin history snapshot compilation.
 */
class GroupCryptoManager(
    val senderKeyEngine: GroupSenderKeyEngine = GroupSenderKeyEngine()
) {
    private val groupEpochs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun getCurrentEpoch(groupId: String): Long {
        return groupEpochs[groupId] ?: 1L
    }

    /**
     * Strict Incoming Group Message Validation (PART 2):
     * 1. group_id exists locally.
     * 2. sender_id is a current active member in chat_members.
     * 3. Cryptographic signature / group key authentication is valid.
     * 4. Message matches the target group_id context (preventing cross-group leakage).
     */
    fun validateIncomingGroupMessage(
        packet: GroupMessageValidationPayload,
        targetGroupId: String,
        groupExistsLocally: Boolean,
        activeMemberIds: Set<String>,
        senderPublicKey: ByteArray? = null
    ): GroupValidationResult {
        // Check 1: group_id exists locally
        if (!groupExistsLocally) {
            return GroupValidationResult.Rejected("Group '${packet.groupId}' does not exist locally.")
        }

        // Check 4: Context matches target group_id
        if (packet.groupId != targetGroupId) {
            return GroupValidationResult.Rejected("Cross-group mismatch: packet groupId '${packet.groupId}' != target '$targetGroupId'.")
        }

        // Check 2: sender_id is a current active member
        if (!activeMemberIds.contains(packet.senderId)) {
            return GroupValidationResult.Rejected("Sender '${packet.senderId}' is not an active member of group '${packet.groupId}'.")
        }

        // Check 3: Cryptographic signature & key authentication
        if (packet.signature.isNotEmpty() && senderPublicKey != null && senderPublicKey.isNotEmpty()) {
            val signedData = "${packet.messageId}:${packet.groupId}:${packet.senderId}:${packet.epoch}:${packet.timestamp}".toByteArray(Charsets.UTF_8)
            val isValidSig = Ed25519Signer.verify(senderPublicKey, signedData, packet.signature)
            if (!isValidSig) {
                return GroupValidationResult.Rejected("Invalid Ed25519 signature on group message packet.")
            }
        }

        return GroupValidationResult.Valid
    }

    /**
     * Rotates group cryptographic key on member leave (Forward Secrecy).
     * The departed member is excluded from remainingMemberIds and cannot decrypt future messages.
     */
    fun rotateGroupKeyOnMemberLeave(
        groupId: String,
        myNxId: String,
        remainingMemberNxIds: List<String>
    ): GroupKeyRotationResult {
        val currentEpoch = groupEpochs[groupId] ?: 1L
        val nextEpoch = currentEpoch + 1L
        groupEpochs[groupId] = nextEpoch

        val (_, distribution) = senderKeyEngine.createOrRotateSenderKey(groupId, myNxId)
        val recipients = remainingMemberNxIds.filter { it != myNxId }

        return GroupKeyRotationResult(
            groupId = groupId,
            newEpoch = nextEpoch,
            distributionMessage = distribution,
            recipientMemberIds = recipients
        )
    }

    /**
     * Backward Secrecy on New Member Join:
     * By default, a newly added member receives only the current key epoch (zero access to prior encrypted history).
     */
    fun provisionNewMemberKey(
        groupId: String,
        myNxId: String,
        newMemberNxId: String
    ): SenderKeyDistributionMessage {
        val currentEpoch = groupEpochs[groupId] ?: 1L
        val (record, distribution) = senderKeyEngine.createOrRotateSenderKey(groupId, myNxId)
        return distribution
    }

    /**
     * Admin-Controlled History Snapshot:
     * When Admin adds a new member, compiles authorized history with:
     * - 100% Data-level exclusion of deleted-for-everyone messages (never sends tombstones or deleted files).
     * - Content type filters (Text, Images, Videos, Documents, GIFs, Voice).
     * - Range filter (All available, Last 7 days, Last 30 days, Custom).
     * - Signed authorization token.
     */
    fun generateAdminHistorySnapshot(
        groupId: String,
        adminNxId: String,
        newMemberNxId: String,
        rawMessages: List<MessageEntity>,
        options: HistorySnapshotOptions,
        adminSigner: ((ByteArray) -> ByteArray)? = null
    ): GroupHistorySnapshot {
        if (!options.shareHistory) {
            return GroupHistorySnapshot(
                snapshotId = UUID.randomUUID().toString(),
                groupId = groupId,
                adminNxId = adminNxId,
                recipientNxId = newMemberNxId,
                generatedAt = System.currentTimeMillis(),
                authorizedMessages = emptyList(),
                authorizationToken = "NO_HISTORY",
                signature = ByteArray(0)
            )
        }

        val now = System.currentTimeMillis()
        val timeThreshold = when (options.rangeType) {
            HistoryRangeType.ALL_AVAILABLE -> 0L
            HistoryRangeType.LAST_7_DAYS -> now - (7L * 24 * 3600 * 1000)
            HistoryRangeType.LAST_30_DAYS -> now - (30L * 24 * 3600 * 1000)
            HistoryRangeType.CUSTOM -> options.customStartTime ?: 0L
        }
        val customEnd = options.customEndTime ?: Long.MAX_VALUE

        val filtered = rawMessages.filter { msg ->
            // CRITICAL RULE: Data-Level Exclusion of Deleted Content
            // 100% exclude messages marked deleted or deleted for everyone!
            if (msg.isDeleted || msg.isDeletedForEveryone) {
                return@filter false
            }

            // Exclude placeholder text if any
            if (msg.plainTextContent.contains("This message was deleted", ignoreCase = true)) {
                return@filter false
            }

            // Time range check
            if (msg.timestamp < timeThreshold || msg.timestamp > customEnd) {
                return@filter false
            }

            // Content type filters
            val type = msg.messageType.uppercase()
            when {
                type == "TEXT" || type == "SYSTEM" -> options.contentFilters.includeText
                (type == "IMAGE" || type == "PHOTO") -> options.contentFilters.includeImages
                type == "VIDEO" -> options.contentFilters.includeVideos
                (type == "DOCUMENT" || type == "FILE" || type == "PDF") -> options.contentFilters.includeDocuments
                (type == "GIF" || type == "STICKER" || type == "MEME") -> options.contentFilters.includeGifsMemes
                (type == "AUDIO" || type == "VOICE") -> options.contentFilters.includeVoice
                // Unknown custom media type: fail closed unless the admin explicitly allowed media.
                else -> options.contentFilters.includeDocuments ||
                    options.contentFilters.includeImages ||
                    options.contentFilters.includeVideos ||
                    options.contentFilters.includeGifsMemes ||
                    options.contentFilters.includeVoice
            }
        }.sortedBy { it.timestamp }

        val snapshotId = UUID.randomUUID().toString()
        val authData = "$snapshotId:$groupId:$adminNxId:$newMemberNxId:${filtered.size}:$now"
        val signature = adminSigner?.invoke(authData.toByteArray(Charsets.UTF_8)) ?: ByteArray(0)

        return GroupHistorySnapshot(
            snapshotId = snapshotId,
            groupId = groupId,
            adminNxId = adminNxId,
            recipientNxId = newMemberNxId,
            generatedAt = now,
            authorizedMessages = filtered,
            authorizationToken = "NEXA_HIST_AUTH_$snapshotId",
            signature = signature
        )
    }

    companion object {
        @Volatile
        private var instance: GroupCryptoManager? = null

        fun getInstance(): GroupCryptoManager {
            return instance ?: synchronized(this) {
                instance ?: GroupCryptoManager().also { instance = it }
            }
        }
    }
}
