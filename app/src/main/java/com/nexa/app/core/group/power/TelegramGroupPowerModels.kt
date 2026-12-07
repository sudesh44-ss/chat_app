package com.nexa.app.core.group.power

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * A named sub-thread inside a Group when Forum Mode (`topicsEnabled`) is active.
 */
data class GroupTopic(
    val topicId: String,
    val title: String,
    val iconEmoji: String = "#",
    val pinnedMessageId: String? = null,
    val unreadCount: Int = 0,
    val createdAt: Long = System.currentTimeMillis()
) {
    companion object {
        const val GENERAL_TOPIC_ID = "topic_general"
        const val ANNOUNCEMENTS_TOPIC_ID = "topic_announcements"
        const val RESOURCES_TOPIC_ID = "topic_resources"

        fun defaultTopics(nowMs: Long = System.currentTimeMillis()): List<GroupTopic> = listOf(
            GroupTopic(topicId = GENERAL_TOPIC_ID, title = "General", iconEmoji = "#", createdAt = nowMs),
            GroupTopic(topicId = RESOURCES_TOPIC_ID, title = "Notes-PDFs", iconEmoji = "📚", createdAt = nowMs + 1),
            GroupTopic(topicId = ANNOUNCEMENTS_TOPIC_ID, title = "Announcements", iconEmoji = "📣", createdAt = nowMs + 2)
        )
    }
}

enum class RestrictionDuration(val durationMs: Long?, val label: String) {
    ONE_HOUR(3_600_000L, "1 Hour"),
    TWENTY_FOUR_HOURS(86_400_000L, "24 Hours"),
    SEVEN_DAYS(604_800_000L, "7 Days"),
    PERMANENT(null, "Forever")
}

/**
 * Granular non-destructive per-member permissions inside a group.
 */
data class GroupMemberRestrictions(
    val userNxId: String,
    val canSendText: Boolean = true,
    val canSendMedia: Boolean = true,
    val canSendLinks: Boolean = true,
    val canCreatePolls: Boolean = true,
    val restrictedUntilEpochMs: Long? = null // null while restricted flag = false => Permanent
) {
    fun hasAnyRestriction(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (canSendText && canSendMedia && canSendLinks && canCreatePolls) return false
        val until = restrictedUntilEpochMs
        return until == null || nowMs < until
    }

    fun validateTextMessage(text: String, nowMs: Long = System.currentTimeMillis()): String? {
        if (!hasAnyRestriction(nowMs)) return null
        if (!canSendText) return "You are restricted from sending messages in this group."
        if (!canSendLinks && containsUrl(text)) {
            return "You are restricted from sending links in this group."
        }
        return null
    }

    fun validateMediaUpload(nowMs: Long = System.currentTimeMillis()): String? {
        if (!hasAnyRestriction(nowMs)) return null
        return if (!canSendMedia) "You are restricted from sending media/files in this group." else null
    }

    fun validateCreatePoll(nowMs: Long = System.currentTimeMillis()): String? {
        if (!hasAnyRestriction(nowMs)) return null
        return if (!canCreatePolls) "You are restricted from creating polls in this group." else null
    }

    fun summaryLabel(): String {
        val blocked = mutableListOf<String>()
        if (!canSendText) blocked += "Text"
        if (!canSendMedia) blocked += "Media"
        if (!canSendLinks) blocked += "Links"
        if (!canCreatePolls) blocked += "Polls"
        return if (blocked.isEmpty()) "Restricted" else "No ${blocked.joinToString(", ")}"
    }

    companion object {
        private val URL_REGEX = Regex("""(https?://|www\.)\S+""", RegexOption.IGNORE_CASE)
        fun containsUrl(text: String): Boolean = URL_REGEX.containsMatchIn(text)
    }
}

data class GroupPollOption(
    val index: Int,
    val text: String,
    val voteCount: Int = 0
)

/**
 * Interactive Group Poll supporting Anonymous Voting and Quiz Mode (1 correct answer + explanation).
 */
data class GroupPoll(
    val pollId: String,
    val groupId: String,
    val topicId: String = GroupTopic.GENERAL_TOPIC_ID,
    val question: String,
    val options: List<String>,
    val isAnonymous: Boolean = false,
    val isQuizMode: Boolean = false,
    val correctOptionIndex: Int? = null,
    val explanation: String = "",
    val votesByUser: Map<String, Int> = emptyMap(),
    val createdByNxId: String = "",
    val createdAt: Long = System.currentTimeMillis()
) {
    val totalVotes: Int get() = votesByUser.size

    fun countForOption(index: Int): Int = votesByUser.values.count { it == index }

    fun userVote(userNxId: String): Int? = votesByUser[userNxId]

    fun didUserAnswerCorrectly(userNxId: String): Boolean? {
        if (!isQuizMode) return null
        val chosen = votesByUser[userNxId] ?: return null
        val expected = correctOptionIndex ?: return null
        return chosen == expected
    }

    /** Hides voter NX-IDs whenever `isAnonymous` is enabled. */
    fun visibleVotersForOption(index: Int): List<String> =
        if (isAnonymous) emptyList() else votesByUser.filterValues { it == index }.keys.toList()
}

data class BubbleSenderPresentation(
    val displayName: String,
    val customAdminTitle: String? = null,
    val isAnonymousGroupPost: Boolean = false,
    val underlyingNxId: String
)

/**
 * Parsed segment for `||spoiler||` rich text rendering.
 */
sealed class TextSpoilerSegment {
    data class Plain(val text: String) : TextSpoilerSegment()
    data class Spoiler(val index: Int, val text: String) : TextSpoilerSegment()
}

object SpoilerTextParser {
    private val SPOILER_REGEX = Regex("""\|\|(.+?)\|\|""", setOf(RegexOption.DOT_MATCHES_ALL))
    const val SPOILER_MEDIA_MARKER = "[[NXG_MEDIA_SPOILER]]"

    fun hasSpoilers(text: String): Boolean = SPOILER_REGEX.containsMatchIn(text)

    fun parse(text: String): List<TextSpoilerSegment> {
        if (text.isEmpty() || !text.contains("||")) {
            return listOf(TextSpoilerSegment.Plain(text))
        }
        val segments = mutableListOf<TextSpoilerSegment>()
        var lastIndex = 0
        var spoilerIdx = 0
        for (match in SPOILER_REGEX.findAll(text)) {
            if (match.range.first > lastIndex) {
                segments += TextSpoilerSegment.Plain(text.substring(lastIndex, match.range.first))
            }
            val inner = match.groupValues[1]
            segments += TextSpoilerSegment.Spoiler(index = spoilerIdx++, text = inner)
            lastIndex = match.range.last + 1
        }
        if (lastIndex < text.length) {
            segments += TextSpoilerSegment.Plain(text.substring(lastIndex))
        }
        return if (segments.isEmpty()) listOf(TextSpoilerSegment.Plain(text)) else segments
    }

    fun isSpoilerMediaCaption(caption: String?): Boolean =
        caption?.contains(SPOILER_MEDIA_MARKER) == true

    fun tagMediaCaption(caption: String?, isSpoiler: Boolean): String {
        val clean = stripMediaSpoilerMarker(caption)
        return if (!isSpoiler) clean
        else if (clean.isBlank()) SPOILER_MEDIA_MARKER
        else "$SPOILER_MEDIA_MARKER $clean"
    }

    fun stripMediaSpoilerMarker(caption: String?): String =
        caption.orEmpty().replace(SPOILER_MEDIA_MARKER, "").trim()
}

enum class GroupSlashCommand(
    val command: String,
    val title: String,
    val subtitle: String
) {
    RULES("/rules", "Group Rules", "View pinned community guidelines"),
    POLL("/poll", "Create Poll / Quiz", "Launch anonymous poll or quiz mode"),
    EVENT("/event", "Create Group Event", "Schedule meeting with RSVP"),
    PINNED("/pinned", "Pinned Messages", "Jump to pinned messages"),
    NOTES("/notes", "Open #Notes-PDFs", "Filter to shared notes & documents"),
    MUTE("/mute", "Mute Notifications", "Toggle notifications for this group");

    companion object {
        fun matching(inputText: String, isGroup: Boolean): List<GroupSlashCommand> {
            if (!isGroup) return emptyList()
            val trimmed = inputText.trimStart()
            if (!trimmed.startsWith("/") || trimmed.contains(" ")) return emptyList()
            val query = trimmed.lowercase()
            return entries.filter { it.command.startsWith(query) }
        }
    }
}

/**
 * Encrypted-payload wire envelope metadata so Topic ID, Anonymous Admin flag, Custom Title,
 * and Polls travel strictly inside Sender-Key ciphertext without exposing metadata to relay servers.
 */
data class GroupPowerMessageMeta(
    val topicId: String = GroupTopic.GENERAL_TOPIC_ID,
    val isAnonymousAdmin: Boolean = false,
    val customAdminTitle: String? = null,
    val cleanBody: String = ""
)

object GroupPowerWireCodec {
    private const val META_PREFIX = "[[NXG_META:"
    private const val META_SUFFIX = "]]\n"
    private const val POLL_PREFIX = "[[NXG_POLL:"
    private const val POLL_SUFFIX = "]]"
    private const val VOTE_PREFIX = "[[NXG_POLL_VOTE:"
    private const val VOTE_SUFFIX = "]]"

    fun wrapMessage(
        body: String,
        topicId: String?,
        isAnonymousAdmin: Boolean = false,
        customAdminTitle: String? = null
    ): String {
        val cleanTopic = topicId?.takeIf { it.isNotBlank() } ?: GroupTopic.GENERAL_TOPIC_ID
        if (cleanTopic == GroupTopic.GENERAL_TOPIC_ID && !isAnonymousAdmin && customAdminTitle.isNullOrBlank()) {
            return body
        }
        val json = JSONObject().apply {
            put("t", cleanTopic)
            if (isAnonymousAdmin) put("anon", true)
            if (!customAdminTitle.isNullOrBlank()) put("title", customAdminTitle.trim())
        }
        return "$META_PREFIX$json$META_SUFFIX$body"
    }

    fun unwrapMessage(rawText: String): GroupPowerMessageMeta {
        if (!rawText.startsWith(META_PREFIX)) {
            return GroupPowerMessageMeta(cleanBody = rawText)
        }
        val endIdx = rawText.indexOf(META_SUFFIX)
        if (endIdx <= META_PREFIX.length) {
            return GroupPowerMessageMeta(cleanBody = rawText)
        }
        val jsonStr = rawText.substring(META_PREFIX.length, endIdx)
        val body = rawText.substring(endIdx + META_SUFFIX.length)
        return runCatching {
            val obj = JSONObject(jsonStr)
            GroupPowerMessageMeta(
                topicId = obj.optString("t", GroupTopic.GENERAL_TOPIC_ID),
                isAnonymousAdmin = obj.optBoolean("anon", false),
                customAdminTitle = obj.optString("title").takeIf { it.isNotBlank() },
                cleanBody = body
            )
        }.getOrDefault(GroupPowerMessageMeta(cleanBody = rawText))
    }

    fun encodePoll(poll: GroupPoll): String {
        val obj = JSONObject().apply {
            put("pollId", poll.pollId)
            put("groupId", poll.groupId)
            put("topicId", poll.topicId)
            put("question", poll.question)
            put("options", JSONArray(poll.options))
            put("anon", poll.isAnonymous)
            put("quiz", poll.isQuizMode)
            if (poll.correctOptionIndex != null) put("correct", poll.correctOptionIndex)
            if (poll.explanation.isNotBlank()) put("exp", poll.explanation)
            put("creator", poll.createdByNxId)
            put("createdAt", poll.createdAt)
        }
        return "$POLL_PREFIX$obj$POLL_SUFFIX"
    }

    fun decodePoll(rawText: String, fallbackGroupId: String = ""): GroupPoll? {
        val unwrapped = unwrapMessage(rawText).cleanBody.trim()
        if (!unwrapped.startsWith(POLL_PREFIX) || !unwrapped.endsWith(POLL_SUFFIX)) return null
        val jsonStr = unwrapped.removePrefix(POLL_PREFIX).removeSuffix(POLL_SUFFIX)
        return runCatching {
            val obj = JSONObject(jsonStr)
            val optsArr = obj.getJSONArray("options")
            val opts = (0 until optsArr.length()).map { optsArr.getString(it) }
            GroupPoll(
                pollId = obj.optString("pollId").ifBlank { "poll_" + UUID.randomUUID().toString().take(8) },
                groupId = obj.optString("groupId", fallbackGroupId),
                topicId = obj.optString("topicId", GroupTopic.GENERAL_TOPIC_ID),
                question = obj.getString("question"),
                options = opts,
                isAnonymous = obj.optBoolean("anon", false),
                isQuizMode = obj.optBoolean("quiz", false),
                correctOptionIndex = if (obj.has("correct")) obj.optInt("correct") else null,
                explanation = obj.optString("exp", ""),
                createdByNxId = obj.optString("creator", ""),
                createdAt = obj.optLong("createdAt", System.currentTimeMillis())
            )
        }.getOrNull()
    }

    fun encodePollVote(pollId: String, voterNxId: String, optionIndex: Int): String {
        val obj = JSONObject().apply {
            put("pollId", pollId)
            put("voter", voterNxId)
            put("idx", optionIndex)
        }
        return "$VOTE_PREFIX$obj$VOTE_SUFFIX"
    }

    fun decodePollVote(rawText: String): Triple<String, String, Int>? {
        val clean = unwrapMessage(rawText).cleanBody.trim()
        if (!clean.startsWith(VOTE_PREFIX) || !clean.endsWith(VOTE_SUFFIX)) return null
        val jsonStr = clean.removePrefix(VOTE_PREFIX).removeSuffix(VOTE_SUFFIX)
        return runCatching {
            val obj = JSONObject(jsonStr)
            Triple(obj.getString("pollId"), obj.optString("voter", ""), obj.getInt("idx"))
        }.getOrNull()
    }
}

/**
 * One-shot handoff so tapping "View Messages in Group" in GroupProfileScreen opens ChatScreen
 * pre-filtered to that member's messages without complicating NavGraph routes.
 */
object ViewByMemberHandoff {
    @Volatile
    private var pending: Pair<String, Pair<String, String>>? = null // groupId -> (nxId, displayName)

    fun stash(groupId: String, memberNxId: String, displayName: String) {
        if (groupId.isNotBlank() && memberNxId.isNotBlank()) {
            pending = groupId to (memberNxId to displayName)
        }
    }

    fun consume(groupId: String): Pair<String, String>? {
        val current = pending ?: return null
        if (current.first == groupId) {
            pending = null
            return current.second
        }
        return null
    }
}
