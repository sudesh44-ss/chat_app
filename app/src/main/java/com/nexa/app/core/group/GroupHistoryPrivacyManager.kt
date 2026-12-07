package com.nexa.app.core.group

import java.security.MessageDigest
import java.nio.charset.StandardCharsets

/**
 * Media buckets a pre-join history stub may reference.
 *
 * The wire name is deliberately coarse (`IMAGE`, `VIDEO`, ...) and never carries a filename,
 * MIME subtype, R2 object id, SHA-256 or any decryption material.
 */
enum class GroupMediaCategory(val wireName: String, val messageTypeName: String) {
    IMAGE("IMAGE", "IMAGE"),
    VIDEO("VIDEO", "VIDEO"),
    AUDIO("AUDIO", "AUDIO"),
    VOICE_NOTE("VOICE_NOTE", "VOICE"),
    PDF("PDF", "DOCUMENT"),
    DOCUMENT("DOCUMENT", "DOCUMENT"),
    FILE("FILE", "FILE");

    /** Muted Liquid Glass card label, e.g. `Video · Expired`. */
    fun cardLabel(): String = when (this) {
        IMAGE -> "Photo · Expired"
        VIDEO -> "Video · Expired"
        AUDIO, VOICE_NOTE -> "Audio · Expired"
        PDF, DOCUMENT -> "Document · Expired"
        FILE -> "File · Expired"
    }

    /** Exact, media-type-specific tap prompt. */
    fun expiredMessage(): String = when (this) {
        IMAGE -> "This image has expired"
        VIDEO -> "This video has expired"
        AUDIO, VOICE_NOTE -> "This audio has expired"
        PDF, DOCUMENT -> "This document has expired"
        FILE -> "This file has expired"
    }

    companion object {
        fun fromWire(value: String?): GroupMediaCategory? {
            val normalized = value?.trim()?.uppercase() ?: return null
            return entries.firstOrNull { it.wireName == normalized }
        }

        fun fromMessageType(value: String?): GroupMediaCategory? = when (value?.trim()?.uppercase()) {
            "IMAGE", "GIF", "MEME" -> IMAGE
            "VIDEO" -> VIDEO
            "AUDIO" -> AUDIO
            "VOICE" -> VOICE_NOTE
            "PDF" -> PDF
            "DOCUMENT" -> DOCUMENT
            "FILE" -> FILE
            else -> null
        }

        fun fromMimeType(mimeType: String?, fileName: String? = null): GroupMediaCategory {
            val mime = mimeType?.trim()?.lowercase().orEmpty()
            val name = fileName?.trim()?.lowercase().orEmpty()
            return when {
                mime.startsWith("image/") -> IMAGE
                mime.startsWith("video/") -> VIDEO
                mime == "application/pdf" || name.endsWith(".pdf") -> PDF
                mime.startsWith("audio/") && (name.contains("voice") || name.startsWith("ptt")) -> VOICE_NOTE
                mime.startsWith("audio/") -> AUDIO
                mime.startsWith("text/") -> DOCUMENT
                name.endsWith(".doc") || name.endsWith(".docx") ||
                    name.endsWith(".xls") || name.endsWith(".xlsx") ||
                    name.endsWith(".ppt") || name.endsWith(".pptx") ||
                    name.endsWith(".txt") || name.endsWith(".csv") -> DOCUMENT
                else -> FILE
            }
        }
    }
}

/**
 * A sanitized, key-stripped, `<= 4 KB` descriptor for media shared **before** a member joined.
 *
 * It intentionally contains *only*:
 *  - a non-reversible stub id,
 *  - the group id,
 *  - a coarse media category,
 *  - the sender's display name,
 *  - the original send timestamp.
 *
 * It can never contain an R2 object URL, a `CEK` decryption key, a SHA-256 swarm hash, a filename
 * path or raw preview bytes, which is why tapping it can only show an "expired" prompt and never
 * trigger a download or `PACKET_GROUP_SILENT_P2P_PULL`.
 */
data class GroupExpiredMediaStub(
    val stubId: String,
    val groupId: String,
    val mediaCategory: GroupMediaCategory,
    val senderDisplayName: String,
    val sentAt: Long
) {
    /** Deterministic line format (same spirit as [GroupMediaCard.serializeMetadataCard]). */
    fun serialize(): String = buildString {
        append(GroupHistoryPrivacyManager.STUB_MAGIC).append('\n')
        append("v=").append(GroupHistoryPrivacyManager.STUB_SCHEMA_VERSION).append('\n')
        append("id=").append(stubId).append('\n')
        append("gid=").append(groupId).append('\n')
        append("cat=").append(mediaCategory.wireName).append('\n')
        append("from=").append(escapeValue(senderDisplayName)).append('\n')
        append("sent=").append(sentAt).append('\n')
    }

    fun sizeBytes(): Int = serialize().toByteArray(StandardCharsets.UTF_8).size

    /** e.g. `Video · Expired` / `Document · Expired`. */
    fun cardLabel(): String = mediaCategory.cardLabel()

    /** e.g. `This video has expired`. */
    fun expiredMessage(): String = mediaCategory.expiredMessage()

    fun caption(): String = GroupHistoryPrivacyManager.EXPIRED_CAPTION

    /** Pre-join history is view-only: no bytes and no keys exist on this device. */
    fun canDownload(): Boolean = false

    fun canSwarmPull(): Boolean = false

    fun hasKeyMaterial(): Boolean = false

    private fun escapeValue(value: String): String = value
        .replace("\\", "\\\\")
        .replace("\r", "\\r")
        .replace("\n", "\\n")
}

/**
 * Central policy for new-group-member history privacy.
 *
 * Rules:
 *  1. Only current/future sender keys are distributed on join; historical sender keys and file
 *     `CEK`s are never shared (enforced by [GroupMembershipCryptoCoordinator]).
 *  2. Text sent before `joinedAt` is suppressed for the new member; a single system pill is shown
 *     instead: [JOIN_SYSTEM_PILL].
 *  3. Media sent before `joinedAt` is represented by a sanitized [GroupExpiredMediaStub] only.
 *  4. Stubs never authorize an R2 fetch or a silent P2P swarm pull.
 */
object GroupHistoryPrivacyManager {

    const val STUB_MAGIC: String = "NXSTUB1"
    const val STUB_SCHEMA_VERSION: Int = 1

    /** Hard cap from the product spec: the stub envelope must stay `<= 4 KB`. */
    const val MAX_STUB_BYTES: Int = 4 * 1024

    /** `MessageEntity.mediaStage` marker that identifies a pre-join expired media stub row. */
    const val MEDIA_STAGE_PRE_JOIN: String = "EXPIRED_PRE_JOIN"

    /** System pill shown in place of pre-join text. */
    const val JOIN_SYSTEM_PILL: String =
        "You joined the group · Earlier messages are end-to-end encrypted"

    /** Secondary caption shown under the type-specific expiry prompt. */
    const val EXPIRED_CAPTION: String =
        "Media shared before you joined this group is no longer available."

    private const val MAX_DISPLAY_NAME_CHARS: Int = 80

    /** Strictly-before-join is history; exactly-at-join and later are visible normally. */
    fun isPreJoin(sentAt: Long, joinedAt: Long): Boolean = joinedAt > 0L && sentAt < joinedAt

    /** Pre-join text must never be rendered for the new member. */
    fun shouldDeliverText(sentAt: Long, joinedAt: Long): Boolean = !isPreJoin(sentAt, joinedAt)

    /** Normal media may be downloaded only when it was sent at/after the member's join time. */
    fun canRequestDownload(sentAt: Long, joinedAt: Long): Boolean = !isPreJoin(sentAt, joinedAt)

    /** Silent peer-swarm pull is explicitly forbidden for pre-join media. */
    fun canRequestP2PPull(sentAt: Long, joinedAt: Long): Boolean = !isPreJoin(sentAt, joinedAt)

    /**
     * Builds a sanitized stub for pre-join media, or `null` when the media is not pre-join or the
     * sanitized envelope would exceed the `<= 4 KB` cap.
     *
     * [sourceRef] is only used to derive a stable id; it is hashed and never serialized, so an R2
     * object id or message id cannot leak through the stub.
     */
    fun buildPreJoinMediaStub(
        groupId: String,
        sourceRef: String,
        mediaCategory: GroupMediaCategory,
        senderDisplayName: String,
        sentAt: Long,
        joinedAt: Long
    ): GroupExpiredMediaStub? {
        if (groupId.isBlank() || !isPreJoin(sentAt, joinedAt)) return null
        val stub = GroupExpiredMediaStub(
            stubId = stableStubId(groupId, sourceRef, sentAt, mediaCategory),
            groupId = groupId,
            mediaCategory = mediaCategory,
            senderDisplayName = sanitizeDisplayName(senderDisplayName),
            sentAt = sentAt
        )
        return stub.takeIf { it.sizeBytes() <= MAX_STUB_BYTES }
    }

    /** Convenience bridge from a full [GroupMediaCard]: only the sanitized stub survives. */
    fun sanitizeCardForNewJoiner(card: GroupMediaCard, joinedAt: Long): GroupExpiredMediaStub? =
        buildPreJoinMediaStub(
            groupId = card.groupId,
            sourceRef = card.messageId,
            mediaCategory = GroupMediaCategory.fromMimeType(card.mimeType, card.fileName),
            senderDisplayName = card.senderNxId,
            sentAt = card.uploadedAt,
            joinedAt = joinedAt
        )

    /** Rebuilds a stub from a trusted backend DTO without trusting any file/key fields. */
    fun stubFromBackend(
        stubId: String,
        groupId: String,
        mediaCategory: String?,
        senderDisplayName: String?,
        sentAt: Long
    ): GroupExpiredMediaStub? {
        val category = GroupMediaCategory.fromWire(mediaCategory) ?: return null
        if (groupId.isBlank() || sentAt <= 0L) return null
        val resolvedId = stubId.trim().ifBlank {
            stableStubId(groupId, "", sentAt, category)
        }
        val stub = GroupExpiredMediaStub(
            stubId = resolvedId.take(96),
            groupId = groupId,
            mediaCategory = category,
            senderDisplayName = sanitizeDisplayName(senderDisplayName.orEmpty()),
            sentAt = sentAt
        )
        return stub.takeIf { it.sizeBytes() <= MAX_STUB_BYTES }
    }

    /** Stable, idempotent packet id for the join system pill. */
    fun buildJoinPillMessageId(groupId: String): String =
        "sys_join_" + sha256Hex(groupId).take(16)

    /** True when [content] is a serialized expired-media stub rather than user text. */
    fun isStubContent(content: String?): Boolean =
        content?.startsWith("$STUB_MAGIC\n") == true

    /** Parses a stub previously produced by [GroupExpiredMediaStub.serialize]. */
    fun parseStub(content: String?): GroupExpiredMediaStub? {
        if (content.isNullOrBlank() || !isStubContent(content)) return null
        val values = HashMap<String, String>()
        for (line in content.lineSequence()) {
            val idx = line.indexOf('=')
            if (idx <= 0) continue
            values[line.substring(0, idx)] = line.substring(idx + 1)
        }
        val version = values["v"]?.toIntOrNull() ?: return null
        if (version != STUB_SCHEMA_VERSION) return null
        val category = GroupMediaCategory.fromWire(values["cat"]) ?: return null
        val stubId = values["id"]?.takeIf { it.isNotBlank() } ?: return null
        val groupId = values["gid"]?.takeIf { it.isNotBlank() } ?: return null
        val sentAt = values["sent"]?.toLongOrNull() ?: return null
        if (sentAt <= 0L) return null
        val stub = GroupExpiredMediaStub(
            stubId = stubId.take(96),
            groupId = groupId.take(128),
            mediaCategory = category,
            senderDisplayName = sanitizeDisplayName(unescapeValue(values["from"].orEmpty())),
            sentAt = sentAt
        )
        return stub.takeIf { it.sizeBytes() <= MAX_STUB_BYTES }
    }

    private fun sanitizeDisplayName(raw: String): String {
        val cleaned = raw
            .map { if (it.isISOControl()) ' ' else it }
            .filterNot { it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069' }
            .joinToString("")
            .replace(Regex("\\s+"), " ")
            .trim()
        return cleaned.ifBlank { "Group member" }.take(MAX_DISPLAY_NAME_CHARS)
    }

    private fun unescapeValue(value: String): String = value
        .replace("\\n", "\n")
        .replace("\\r", "\r")
        .replace("\\\\", "\\")

    private fun stableStubId(
        groupId: String,
        sourceRef: String,
        sentAt: Long,
        category: GroupMediaCategory
    ): String = "stub_" + sha256Hex("$groupId|$sourceRef|$sentAt|${category.wireName}").take(20)

    private fun sha256Hex(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(StandardCharsets.UTF_8))
        return GroupKeyHex.encode(digest)
    }
}
