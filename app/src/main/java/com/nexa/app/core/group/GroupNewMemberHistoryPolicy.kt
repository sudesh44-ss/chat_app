package com.nexa.app.core.group

import com.nexa.app.data.local.entity.MessageEntity

/**
 * Admin-controlled visibility of history for members who join a group **after** the fact.
 *
 * - [TEXT_ONLY]: the newcomer may read earlier *text* (and system) messages. Earlier media is
 *   represented only by sanitized `<= 4 KB` expired stubs - no `CEK`, R2 URL or SHA-256 is ever
 *   shared, so old files can never be downloaded or swarm-pulled.
 * - [HIDDEN]: earlier text is not shown either. The newcomer sees a single join pill:
 *   [GroupHistoryPrivacyManager.JOIN_SYSTEM_PILL].
 */
enum class NewMemberHistoryMode(val wireName: String) {
    TEXT_ONLY("TEXT_ONLY"),
    HIDDEN("HIDDEN");

    /** Segmented control label shown in Group Info. */
    val displayLabel: String
        get() = when (this) {
            TEXT_ONLY -> "Text Only"
            HIDDEN -> "Hidden"
        }

    /** Dynamic subtitle shown under `Chat History for New Members`. */
    val subtitle: String
        get() = when (this) {
            TEXT_ONLY -> "New members can read past text messages (prior media expired)"
            HIDDEN -> "Earlier messages are hidden for new members"
        }

    val allowsPreJoinText: Boolean get() = this == TEXT_ONLY

    val requiresJoinPill: Boolean get() = this == HIDDEN

    companion object {
        /** Unknown / missing values fail closed to [HIDDEN] so history is never leaked by accident. */
        fun fromWire(value: String?): NewMemberHistoryMode = when (value?.trim()?.uppercase()) {
            TEXT_ONLY.wireName -> TEXT_ONLY
            else -> HIDDEN
        }
    }
}

/**
 * Result of applying the current admin setting to a new member's join.
 *
 * [visibleTextMessages] is empty in [NewMemberHistoryMode.HIDDEN]; media never appears here at all -
 * pre-join media can only ever surface as a sanitized [GroupExpiredMediaStub].
 */
data class NewMemberHistoryPlan(
    val mode: NewMemberHistoryMode,
    val visibleTextMessages: List<MessageEntity>,
    val expiredMediaStubs: List<GroupExpiredMediaStub>,
    val showJoinPill: Boolean,
    val includeHistoricalText: Boolean
)

/**
 * Pure policy for the `Chat History for New Members` admin toggle.
 *
 * The policy is deliberately independent from transport so both the Android client and tests can
 * verify exactly what a newcomer is allowed to see, without requiring keys or network state.
 */
object GroupNewMemberHistoryPolicy {

    /** Only an active group admin may change the setting. */
    fun canToggle(role: String?): Boolean =
        role?.trim()?.uppercase() == GroupConfig.ROLE_ADMIN

    /** Text is visible when the group opted into [NewMemberHistoryMode.TEXT_ONLY], never in HIDDEN. */
    fun textVisibleToNewMember(
        mode: NewMemberHistoryMode,
        sentAt: Long,
        joinedAt: Long
    ): Boolean {
        // Strictly-earlier text depends on the admin mode; text at/after the join is always normal.
        val preJoin = GroupHistoryPrivacyManager.isPreJoin(sentAt, joinedAt)
        return if (preJoin) mode.allowsPreJoinText else true
    }

    /** Pre-join media can never be downloaded, regardless of the history mode. */
    fun canDownloadPreJoinMedia(@Suppress("UNUSED_PARAMETER") mode: NewMemberHistoryMode): Boolean = false

    /** Pre-join media can never trigger a silent peer-swarm pull, regardless of the history mode. */
    fun canSwarmPullPreJoinMedia(@Suppress("UNUSED_PARAMETER") mode: NewMemberHistoryMode): Boolean = false

    /**
     * Builds the exact timeline a newcomer may see.
     *
     * [messages] is the (decrypted) local history the admin device holds. Strictly-earlier text is
     * only included for [NewMemberHistoryMode.TEXT_ONLY]; every earlier media row is collapsed into
     * a sanitized, key-stripped stub.
     */
    fun planForNewMember(
        mode: NewMemberHistoryMode,
        groupId: String,
        joinedAt: Long,
        messages: List<MessageEntity>,
        senderDisplayNames: Map<String, String> = emptyMap()
    ): NewMemberHistoryPlan {
        val preJoin = messages
            .asSequence()
            .filter { GroupHistoryPrivacyManager.isPreJoin(it.timestamp, joinedAt) }
            .filterNot { it.isDeleted || it.isDeletedForEveryone }
            .sortedBy { it.timestamp }
            .toList()

        val visibleText = if (mode.allowsPreJoinText) {
            preJoin.filter { it.messageType.uppercase() == "TEXT" }
        } else {
            emptyList()
        }

        val stubs = preJoin.mapNotNull { entity ->
            val category = GroupMediaCategory.fromMessageType(entity.messageType) ?: return@mapNotNull null
            val displayName = senderDisplayNames[entity.senderNxId]
                ?.takeIf { it.isNotBlank() }
                ?: entity.senderNxId
            GroupHistoryPrivacyManager.buildPreJoinMediaStub(
                groupId = groupId,
                sourceRef = entity.packetId,
                mediaCategory = category,
                senderDisplayName = displayName,
                sentAt = entity.timestamp,
                joinedAt = joinedAt
            )
        }

        return NewMemberHistoryPlan(
            mode = mode,
            visibleTextMessages = visibleText,
            expiredMediaStubs = stubs,
            showJoinPill = mode.requiresJoinPill,
            includeHistoricalText = mode.allowsPreJoinText
        )
    }

    /**
     * Narrows an admin's manual history-share options to what the mode permits.
     *
     * In `TEXT_ONLY` every media filter is forced off so a snapshot can never carry a file or its
     * `CEK`; in `HIDDEN` history sharing is disabled entirely.
     */
    fun constrainedSnapshotOptions(
        mode: NewMemberHistoryMode,
        requested: HistorySnapshotOptions
    ): HistorySnapshotOptions = when (mode) {
        NewMemberHistoryMode.HIDDEN -> requested.copy(shareHistory = false)
        NewMemberHistoryMode.TEXT_ONLY -> requested.copy(
            shareHistory = true,
            contentFilters = HistoryContentFilters(
                includeText = true,
                includeImages = false,
                includeVideos = false,
                includeDocuments = false,
                includeGifsMemes = false,
                includeVoice = false
            )
        )
    }
}
