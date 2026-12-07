package com.nexa.app.core.group

import java.util.UUID

/**
 * Single-upload, reference-counted, 20-day ephemeral media policy for groups.
 *
 * A group file is encrypted **once** with a fresh content-encryption key (CEK), uploaded **once** to
 * the 20-day (480h) R2 buffer, and only a tiny (<= 4 KB) sender-key encrypted metadata card is fanned
 * out to members. Nothing is auto-downloaded and the R2 object is deleted as soon as every active
 * member has downloaded it, or when the TTL expires - whichever comes first.
 */
object GroupMediaPolicy {
    /** Hard cap for a single group attachment (existing 1-to-1 sandbox limit). */
    const val MAX_FILE_BYTES: Long = com.nexa.app.core.transfer.TransferLimits.MAX_FILE_BYTES

    /** Metadata card must stay a lightweight control message. */
    const val METADATA_CARD_MAX_BYTES: Int = 4 * 1024

    /** 20 days = 480 hours of ephemeral R2 retention. */
    const val EPHEMERAL_TTL_HOURS: Int = 480
    const val EPHEMERAL_TTL_MS: Long = EPHEMERAL_TTL_HOURS * 60L * 60L * 1000L

    /** Group media never travels over SMS or Nearby Mesh. */
    const val TRANSPORT_INTERNET: String = "INTERNET_ONLY"

    /** Wall-clock granularity used by the backend reference counter. */
    const val CARD_SCHEMA_VERSION: Int = 1
}

/** Human-readable rejection reasons surfaced to the composer and the Go backend. */
enum class GroupMediaRejection {
    EMPTY_FILE,
    FILE_TOO_LARGE,
    INVALID_SHA256,
    NO_ACTIVE_RECIPIENTS,
    TRANSPORT_FORBIDDEN,
    MEDIA_RESTRICTED_TO_ADMINS,
    METADATA_TOO_LARGE
}

/** A verified R2 object already known to this device (content-addressable vault reuse). */
data class GroupMediaObjectRef(
    val objectId: String,
    val sha256: String,
    val sizeBytes: Long,
    val uploadedAt: Long
)

/** Upload decision: reuse the vault copy for the same SHA-256, or upload exactly one new object. */
sealed class GroupMediaUploadPlan {
    data class ReuseExisting(val objectRef: GroupMediaObjectRef) : GroupMediaUploadPlan()
    data class UploadOnce(val objectId: String, val ttlHours: Int) : GroupMediaUploadPlan()
}

/** The tiny, E2EE-fanned-out metadata card that recipients render as a `⬇️ Download` bubble. */
data class GroupMediaCard(
    val messageId: String,
    val groupId: String,
    val senderNxId: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val sha256: String,
    val objectId: String,
    val cekEnvelopeHex: String,
    val uploadedAt: Long,
    val expiresAt: Long,
    val remainingDownloads: Int,
    val totalRecipients: Int,
    val autoDownload: Boolean = false,
    val downloadedBy: Set<String> = emptySet(),
    val transport: String = GroupMediaPolicy.TRANSPORT_INTERNET
) {
    /** Stable, deterministic serialization used to prove the card stays <= 4 KB. */
    fun serializeMetadataCard(): String = buildString {
        append("v=").append(GroupMediaPolicy.CARD_SCHEMA_VERSION).append('\n')
        append("mid=").append(messageId).append('\n')
        append("gid=").append(groupId).append('\n')
        append("from=").append(senderNxId).append('\n')
        append("name=").append(fileName).append('\n')
        append("mime=").append(mimeType).append('\n')
        append("size=").append(sizeBytes).append('\n')
        append("sha256=").append(sha256).append('\n')
        append("obj=").append(objectId).append('\n')
        append("cek=").append(cekEnvelopeHex).append('\n')
        append("uploaded=").append(uploadedAt).append('\n')
        append("expires=").append(expiresAt).append('\n')
        append("remaining=").append(remainingDownloads).append('\n')
        append("recipients=").append(totalRecipients).append('\n')
        append("auto=").append(autoDownload).append('\n')
        append("transport=").append(transport).append('\n')
    }

    fun metadataCardSizeBytes(): Int = serializeMetadataCard().toByteArray(Charsets.UTF_8).size
}

sealed class GroupMediaShareResult {
    data class Allowed(
        val card: GroupMediaCard,
        val upload: GroupMediaUploadPlan
    ) : GroupMediaShareResult()

    data class Rejected(
        val reason: GroupMediaRejection,
        val message: String
    ) : GroupMediaShareResult()
}

/** A peer that can serve a late (> 20 day) silent P2P pull for a verified SHA-256. */
data class GroupPeerHolder(
    val nxId: String,
    val isSender: Boolean,
    val isOnline: Boolean,
    val hasVerifiedSha256: Boolean
)

sealed class GroupMediaDownloadPlan {
    /** R2 object is still inside the 20-day window - download on demand with byte-range resume. */
    data class FromEphemeralBuffer(
        val objectId: String,
        val supportsRangeResume: Boolean = true
    ) : GroupMediaDownloadPlan()

    /** R2 object expired - silently swarm-pull from the sender's vault or any verified online peer. */
    data class PeerSwarmPull(
        val sha256: String,
        val preferredPeerNxId: String,
        val candidatePeerNxIds: List<String>
    ) : GroupMediaDownloadPlan()

    data object Unavailable : GroupMediaDownloadPlan()
}

/** Result of a completed group download, with the R2 delete decision. */
data class GroupMediaDownloadResult(
    val card: GroupMediaCard,
    val deleteObjectNow: Boolean,
    val alreadyCounted: Boolean
)

/** Resume request for a partially downloaded group file (`.part` + HTTP `Range`). */
data class GroupResumeRequest(
    val offsetBytes: Long,
    val rangeHeader: String
)

class GroupMediaSharingPolicy(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val maxFileBytes: Long = GroupMediaPolicy.MAX_FILE_BYTES,
    private val ttlMs: Long = GroupMediaPolicy.EPHEMERAL_TTL_MS,
    private val metadataCardMaxBytes: Int = GroupMediaPolicy.METADATA_CARD_MAX_BYTES
) {

    /**
     * Validates a group attachment and produces the metadata card + upload plan.
     *
     * - Enforces the internet-only transport lock.
     * - Enforces admin-only media permission at the policy layer (the Go relay re-checks it too).
     * - Encrypts/upload exactly once; a matching SHA-256 in the local vault is reused with 0 upload.
     * - `remainingDownloads` starts at the active member count and is deducted per verified download.
     */
    fun planShare(
        groupId: String,
        senderNxId: String,
        senderRole: String,
        mediaPermission: String,
        fileName: String,
        mimeType: String,
        sizeBytes: Long,
        sha256: String,
        activeMemberNxIds: List<String>,
        cekEnvelope: ByteArray,
        transport: String = GroupMediaPolicy.TRANSPORT_INTERNET,
        existingObject: GroupMediaObjectRef? = null
    ): GroupMediaShareResult {
        val normalizedSha = sha256.trim().lowercase()
        val recipients = activeMemberNxIds
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != senderNxId }
            .distinct()
            .toList()

        if (!isInternetOnly(transport)) {
            return GroupMediaShareResult.Rejected(
                GroupMediaRejection.TRANSPORT_FORBIDDEN,
                "Group files are internet-only and can never be sent over SMS or Nearby Mesh."
            )
        }
        if (senderRole != GroupConfig.ROLE_ADMIN &&
            mediaPermission == GroupConfig.PERMISSION_ADMINS_ONLY
        ) {
            return GroupMediaShareResult.Rejected(
                GroupMediaRejection.MEDIA_RESTRICTED_TO_ADMINS,
                "Only admins can send media in this group."
            )
        }
        if (sizeBytes <= 0L) {
            return GroupMediaShareResult.Rejected(
                GroupMediaRejection.EMPTY_FILE,
                "Empty files cannot be shared."
            )
        }
        if (sizeBytes > maxFileBytes) {
            return GroupMediaShareResult.Rejected(
                GroupMediaRejection.FILE_TOO_LARGE,
                "Group files are limited to ${maxFileBytes / (1024 * 1024)} MB."
            )
        }
        if (!isSha256Hex(normalizedSha)) {
            return GroupMediaShareResult.Rejected(
                GroupMediaRejection.INVALID_SHA256,
                "A verified 64-character SHA-256 is required before sharing."
            )
        }
        if (recipients.isEmpty()) {
            return GroupMediaShareResult.Rejected(
                GroupMediaRejection.NO_ACTIVE_RECIPIENTS,
                "There are no other active members to share this file with."
            )
        }

        val now = clock()
        val reuse = existingObject?.takeIf {
            it.sha256.equals(normalizedSha, ignoreCase = true) && it.sizeBytes == sizeBytes
        }
        val upload: GroupMediaUploadPlan = if (reuse != null) {
            GroupMediaUploadPlan.ReuseExisting(reuse)
        } else {
            GroupMediaUploadPlan.UploadOnce(
                objectId = "r2_grp_" + UUID.randomUUID().toString().replace("-", "").take(24),
                ttlHours = GroupMediaPolicy.EPHEMERAL_TTL_HOURS
            )
        }
        val objectId = when (upload) {
            is GroupMediaUploadPlan.ReuseExisting -> upload.objectRef.objectId
            is GroupMediaUploadPlan.UploadOnce -> upload.objectId
        }

        val card = GroupMediaCard(
            messageId = "gmsg_" + UUID.randomUUID().toString().replace("-", "").take(20),
            groupId = groupId,
            senderNxId = senderNxId,
            fileName = sanitizeFileName(fileName),
            mimeType = mimeType.ifBlank { "application/octet-stream" },
            sizeBytes = sizeBytes,
            sha256 = normalizedSha,
            objectId = objectId,
            cekEnvelopeHex = GroupKeyHex.encode(cekEnvelope),
            uploadedAt = now,
            expiresAt = now + ttlMs,
            remainingDownloads = recipients.size,
            totalRecipients = recipients.size,
            autoDownload = false,
            downloadedBy = emptySet(),
            transport = GroupMediaPolicy.TRANSPORT_INTERNET
        )

        if (card.metadataCardSizeBytes() > metadataCardMaxBytes) {
            return GroupMediaShareResult.Rejected(
                GroupMediaRejection.METADATA_TOO_LARGE,
                "Attachment metadata exceeds the 4 KB group card limit."
            )
        }
        return GroupMediaShareResult.Allowed(card, upload)
    }

    /**
     * Reference-counted download completion. Idempotent per member and never lets the counter go
     * negative. The sender's own vault copy does not consume a recipient slot.
     */
    fun onDownloadCompleted(card: GroupMediaCard, memberNxId: String): GroupMediaDownloadResult {
        if (memberNxId == card.senderNxId || card.downloadedBy.contains(memberNxId)) {
            return GroupMediaDownloadResult(
                card = card,
                deleteObjectNow = card.remainingDownloads <= 0,
                alreadyCounted = true
            )
        }
        val updatedDownloads = card.downloadedBy + memberNxId
        val remaining = (card.remainingDownloads - 1).coerceAtLeast(0)
        val updated = card.copy(
            remainingDownloads = remaining,
            downloadedBy = updatedDownloads
        )
        return GroupMediaDownloadResult(
            card = updated,
            deleteObjectNow = remaining <= 0,
            alreadyCounted = false
        )
    }

    /** True once the 20-day ephemeral buffer window has elapsed. */
    fun isExpired(card: GroupMediaCard, now: Long = clock()): Boolean = now >= card.expiresAt

    /** True when the R2 object may be deleted immediately (all downloads done, or TTL expired). */
    fun shouldDeleteObject(card: GroupMediaCard, now: Long = clock()): Boolean =
        card.remainingDownloads <= 0 || isExpired(card, now)

    /**
     * Resolves what tapping `⬇️ Download` should do right now:
     * - inside 20 days: signed-URL R2 download with `Range` resume support;
     * - after 20 days: silent WebRTC P2P pull from the sender's vault first, else any online member
     *   that already holds the verified SHA-256.
     */
    fun resolveDownload(
        card: GroupMediaCard,
        requestingMemberNxId: String,
        peerHolders: List<GroupPeerHolder> = emptyList(),
        now: Long = clock()
    ): GroupMediaDownloadPlan {
        if (!isExpired(card, now)) {
            return GroupMediaDownloadPlan.FromEphemeralBuffer(card.objectId, supportsRangeResume = true)
        }

        val verifiedOnline = peerHolders.asSequence()
            .filter { it.isOnline && it.hasVerifiedSha256 }
            .filter { it.nxId.isNotBlank() && it.nxId != requestingMemberNxId }
            .distinctBy { it.nxId }
            .toList()
        if (verifiedOnline.isEmpty()) return GroupMediaDownloadPlan.Unavailable

        val preferred = verifiedOnline.firstOrNull { it.isSender }
            ?: verifiedOnline.first()
        return GroupMediaDownloadPlan.PeerSwarmPull(
            sha256 = card.sha256,
            preferredPeerNxId = preferred.nxId,
            candidatePeerNxIds = verifiedOnline.map { it.nxId }
        )
    }

    /** Builds the resumable HTTP header used after a network drop, e.g. at 45%. */
    fun resumeRequest(bytesDownloaded: Long, totalBytes: Long): GroupResumeRequest? {
        if (bytesDownloaded <= 0L || totalBytes <= 0L) return null
        if (bytesDownloaded >= totalBytes) return null
        return GroupResumeRequest(
            offsetBytes = bytesDownloaded,
            rangeHeader = "bytes=$bytesDownloaded-"
        )
    }

    /** Cards whose R2 objects can be garbage-collected now. */
    fun expiredObjectIds(cards: List<GroupMediaCard>, now: Long = clock()): List<String> =
        cards.filter { shouldDeleteObject(it, now) }
            .map { it.objectId }
            .distinct()

    private fun isInternetOnly(transport: String): Boolean {
        val normalized = transport.trim().uppercase()
        return normalized == GroupMediaPolicy.TRANSPORT_INTERNET ||
            normalized == "INTERNET" ||
            normalized == "WEBSOCKET"
    }

    private fun isSha256Hex(value: String): Boolean =
        value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }

    private fun sanitizeFileName(raw: String): String {
        val trimmed = raw.trim().ifBlank { "attachment" }
        // Strip path separators, control characters and Unicode bidi overrides.
        val cleaned = trimmed
            .replace(Regex("[\\\\/]"), "_")
            .replace(Regex("[\\u0000-\\u001F\\u007F]"), "")
            .replace(Regex("[\\u202A-\\u202E\\u2066-\\u2069]"), "")
        return cleaned.take(180)
    }
}
