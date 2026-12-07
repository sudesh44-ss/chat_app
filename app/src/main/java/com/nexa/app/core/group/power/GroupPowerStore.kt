package com.nexa.app.core.group.power

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class GroupPowerState(
    val groupId: String,
    val topicsEnabled: Boolean = false,
    val activeTopicId: String = GroupTopic.GENERAL_TOPIC_ID,
    val topics: List<GroupTopic> = emptyList(),
    val hideServiceMessages: Boolean = false,
    val rulesText: String = "",
    val anonymousAdminNxIds: Set<String> = emptySet(),
    val customAdminTitles: Map<String, String> = emptyMap(),
    val restrictionsByMember: Map<String, GroupMemberRestrictions> = emptyMap(),
    val pollsById: Map<String, GroupPoll> = emptyMap(),
    val messageTopicByPacketId: Map<String, String> = emptyMap()
)

/**
 * Reactive local store for Telegram-exclusive Group Power Features:
 * Forum Topics, Anonymous Admin mode, Custom Admin Titles, Granular Member Restrictions,
 * Service message cleanup, Rules text, and Quiz/Anonymous Polls.
 *
 * Stored as encrypted-device SharedPreferences JSON so no Room schema migration is needed and
 * zero extra plaintext metadata leaks to the relay server.
 */
class GroupPowerStore(private val prefs: SharedPreferences) {

    constructor(context: Context) : this(
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    )

    private val flows = ConcurrentHashMap<String, MutableStateFlow<GroupPowerState>>()

    fun observe(groupId: String): StateFlow<GroupPowerState> = flowFor(groupId).asStateFlow()

    fun get(groupId: String): GroupPowerState = flowFor(groupId).value

    private fun flowFor(groupId: String): MutableStateFlow<GroupPowerState> =
        flows.computeIfAbsent(groupId) { MutableStateFlow(loadState(groupId)) }

    private fun updateState(groupId: String, transform: (GroupPowerState) -> GroupPowerState): GroupPowerState {
        val flow = flowFor(groupId)
        val next = transform(flow.value)
        flow.value = next
        saveState(next)
        return next
    }

    fun setTopicsEnabled(groupId: String, enabled: Boolean) {
        updateState(groupId) { current ->
            val topics = if (enabled && current.topics.isEmpty()) {
                GroupTopic.defaultTopics()
            } else {
                current.topics
            }
            val activeTopic = if (topics.any { it.topicId == current.activeTopicId }) {
                current.activeTopicId
            } else {
                topics.firstOrNull()?.topicId ?: GroupTopic.GENERAL_TOPIC_ID
            }
            current.copy(
                topicsEnabled = enabled,
                topics = topics,
                activeTopicId = activeTopic
            )
        }
    }

    fun setActiveTopic(groupId: String, topicId: String) {
        updateState(groupId) { current ->
            val updatedTopics = current.topics.map { t ->
                if (t.topicId == topicId) t.copy(unreadCount = 0) else t
            }
            current.copy(activeTopicId = topicId, topics = updatedTopics)
        }
    }

    fun createTopic(groupId: String, title: String, iconEmoji: String = "#"): GroupTopic {
        val cleanTitle = title.trim().ifBlank { "Topic" }
        val cleanIcon = iconEmoji.trim().ifBlank { "#" }
        val topicId = "topic_" + UUID.randomUUID().toString().take(8)
        val topic = GroupTopic(topicId = topicId, title = cleanTitle, iconEmoji = cleanIcon)
        updateState(groupId) { current ->
            val base = if (current.topics.isEmpty()) GroupTopic.defaultTopics() else current.topics
            current.copy(
                topicsEnabled = true,
                topics = base + topic
            )
        }
        return topic
    }

    fun setTopicPinnedMessage(groupId: String, topicId: String, packetId: String?) {
        updateState(groupId) { current ->
            val updated = current.topics.map { t ->
                if (t.topicId == topicId) t.copy(pinnedMessageId = packetId) else t
            }
            current.copy(topics = updated)
        }
    }

    fun recordIncomingTopicMessage(groupId: String, packetId: String, topicId: String) {
        if (packetId.isBlank()) return
        val cleanTopic = topicId.ifBlank { GroupTopic.GENERAL_TOPIC_ID }
        updateState(groupId) { current ->
            val nextMap = current.messageTopicByPacketId + (packetId to cleanTopic)
            val nextTopics = if (current.topicsEnabled && cleanTopic != current.activeTopicId) {
                current.topics.map { t ->
                    if (t.topicId == cleanTopic) t.copy(unreadCount = t.unreadCount + 1) else t
                }
            } else {
                current.topics
            }
            current.copy(messageTopicByPacketId = nextMap, topics = nextTopics)
        }
    }

    fun topicIdForMessage(groupId: String, packetId: String, rawText: String): String {
        val meta = GroupPowerWireCodec.unwrapMessage(rawText)
        if (meta.topicId != GroupTopic.GENERAL_TOPIC_ID || rawText.startsWith("[[NXG_META:")) {
            return meta.topicId
        }
        return get(groupId).messageTopicByPacketId[packetId] ?: GroupTopic.GENERAL_TOPIC_ID
    }

    fun setHideServiceMessages(groupId: String, hide: Boolean) {
        updateState(groupId) { it.copy(hideServiceMessages = hide) }
    }

    fun setRulesText(groupId: String, rules: String) {
        updateState(groupId) { it.copy(rulesText = rules.trim()) }
    }

    fun setRemainAnonymous(groupId: String, adminNxId: String, remainAnonymous: Boolean) {
        updateState(groupId) { current ->
            val next = if (remainAnonymous) {
                current.anonymousAdminNxIds + adminNxId
            } else {
                current.anonymousAdminNxIds - adminNxId
            }
            current.copy(anonymousAdminNxIds = next)
        }
    }

    fun isRemainAnonymous(groupId: String, adminNxId: String): Boolean =
        adminNxId in get(groupId).anonymousAdminNxIds

    fun setCustomAdminTitle(groupId: String, adminNxId: String, title: String?) {
        val clean = title?.trim().orEmpty()
        updateState(groupId) { current ->
            val next = if (clean.isBlank()) {
                current.customAdminTitles - adminNxId
            } else {
                current.customAdminTitles + (adminNxId to clean)
            }
            current.copy(customAdminTitles = next)
        }
    }

    fun restrictMember(groupId: String, restriction: GroupMemberRestrictions) {
        updateState(groupId) { current ->
            val next = if (!restriction.hasAnyRestriction()) {
                current.restrictionsByMember - restriction.userNxId
            } else {
                current.restrictionsByMember + (restriction.userNxId to restriction)
            }
            current.copy(restrictionsByMember = next)
        }
    }

    fun activeRestrictionFor(
        groupId: String,
        userNxId: String,
        nowMs: Long = System.currentTimeMillis()
    ): GroupMemberRestrictions? {
        val r = get(groupId).restrictionsByMember[userNxId] ?: return null
        return if (r.hasAnyRestriction(nowMs)) r else null
    }

    fun savePoll(poll: GroupPoll) {
        updateState(poll.groupId) { current ->
            val existing = current.pollsById[poll.pollId]
            val mergedVotes = existing?.votesByUser.orEmpty() + poll.votesByUser
            current.copy(
                pollsById = current.pollsById + (poll.pollId to poll.copy(votesByUser = mergedVotes))
            )
        }
    }

    fun castVote(groupId: String, pollId: String, voterNxId: String, optionIndex: Int): GroupPoll? {
        if (voterNxId.isBlank()) return null
        var updatedPoll: GroupPoll? = null
        updateState(groupId) { current ->
            val existing = current.pollsById[pollId] ?: return@updateState current
            if (optionIndex !in existing.options.indices) return@updateState current
            val next = existing.copy(votesByUser = existing.votesByUser + (voterNxId to optionIndex))
            updatedPoll = next
            current.copy(pollsById = current.pollsById + (pollId to next))
        }
        return updatedPoll
    }

    /**
     * Resolves how a group message header should appear cleanly respecting Anonymous Admin
     * identity masking (`Post as Group Identity`) and Custom Admin Titles (`Founder`, `Tech Lead`, etc.).
     */
    fun resolveBubbleSenderDisplay(
        groupId: String,
        groupTitle: String,
        senderNxId: String,
        senderResolvedName: String,
        rawMessageText: String
    ): BubbleSenderPresentation {
        val state = get(groupId)
        val wireMeta = GroupPowerWireCodec.unwrapMessage(rawMessageText)
        val isAnon = wireMeta.isAnonymousAdmin || (senderNxId in state.anonymousAdminNxIds)
        val customTitle = wireMeta.customAdminTitle ?: state.customAdminTitles[senderNxId]
        return if (isAnon) {
            BubbleSenderPresentation(
                displayName = groupTitle.ifBlank { "Group Admin" },
                customAdminTitle = customTitle,
                isAnonymousGroupPost = true,
                underlyingNxId = senderNxId
            )
        } else {
            BubbleSenderPresentation(
                displayName = senderResolvedName.ifBlank { senderNxId },
                customAdminTitle = customTitle,
                isAnonymousGroupPost = false,
                underlyingNxId = senderNxId
            )
        }
    }

    fun applyRemotePowerSync(
        groupId: String,
        topicsEnabled: Boolean,
        hideServiceMessages: Boolean,
        rulesText: String,
        topics: List<GroupTopic>,
        customTitles: Map<String, String>,
        anonymousAdminNxIds: Set<String>,
        restrictions: List<GroupMemberRestrictions>
    ) {
        updateState(groupId) { current ->
            current.copy(
                topicsEnabled = topicsEnabled,
                hideServiceMessages = hideServiceMessages,
                rulesText = rulesText,
                topics = if (topics.isNotEmpty()) topics else current.topics,
                customAdminTitles = current.customAdminTitles + customTitles,
                anonymousAdminNxIds = anonymousAdminNxIds,
                restrictionsByMember = restrictions.associateBy { it.userNxId }
            )
        }
    }

    private fun loadState(groupId: String): GroupPowerState {
        val raw = prefs.getString(KEY_PREFIX + groupId, null) ?: return GroupPowerState(groupId = groupId)
        return runCatching {
            val obj = JSONObject(raw)
            val topicsArr = obj.optJSONArray("topics") ?: JSONArray()
            val topics = (0 until topicsArr.length()).mapNotNull { i ->
                val t = topicsArr.getJSONObject(i)
                GroupTopic(
                    topicId = t.getString("id"),
                    title = t.getString("title"),
                    iconEmoji = t.optString("emoji", "#"),
                    pinnedMessageId = t.optString("pinned").takeIf { it.isNotBlank() },
                    unreadCount = t.optInt("unread", 0),
                    createdAt = t.optLong("createdAt", 0L)
                )
            }
            val anonArr = obj.optJSONArray("anon") ?: JSONArray()
            val anonSet = (0 until anonArr.length()).map { anonArr.getString(it) }.toSet()

            val titlesObj = obj.optJSONObject("titles") ?: JSONObject()
            val titlesMap = mutableMapOf<String, String>()
            titlesObj.keys().forEach { k -> titlesMap[k] = titlesObj.getString(k) }

            val restObj = obj.optJSONObject("restrictions") ?: JSONObject()
            val restMap = mutableMapOf<String, GroupMemberRestrictions>()
            restObj.keys().forEach { nxId ->
                val r = restObj.getJSONObject(nxId)
                restMap[nxId] = GroupMemberRestrictions(
                    userNxId = nxId,
                    canSendText = r.optBoolean("text", true),
                    canSendMedia = r.optBoolean("media", true),
                    canSendLinks = r.optBoolean("links", true),
                    canCreatePolls = r.optBoolean("polls", true),
                    restrictedUntilEpochMs = if (r.has("until") && !r.isNull("until")) r.getLong("until") else null
                )
            }

            val pollsArr = obj.optJSONArray("polls") ?: JSONArray()
            val pollsMap = mutableMapOf<String, GroupPoll>()
            for (i in 0 until pollsArr.length()) {
                val p = pollsArr.getJSONObject(i)
                val optsArr = p.getJSONArray("options")
                val opts = (0 until optsArr.length()).map { optsArr.getString(it) }
                val votesObj = p.optJSONObject("votes") ?: JSONObject()
                val votes = mutableMapOf<String, Int>()
                votesObj.keys().forEach { k -> votes[k] = votesObj.getInt(k) }
                val poll = GroupPoll(
                    pollId = p.getString("id"),
                    groupId = groupId,
                    topicId = p.optString("topicId", GroupTopic.GENERAL_TOPIC_ID),
                    question = p.getString("question"),
                    options = opts,
                    isAnonymous = p.optBoolean("anon", false),
                    isQuizMode = p.optBoolean("quiz", false),
                    correctOptionIndex = if (p.has("correct") && !p.isNull("correct")) p.getInt("correct") else null,
                    explanation = p.optString("exp", ""),
                    votesByUser = votes,
                    createdByNxId = p.optString("creator", ""),
                    createdAt = p.optLong("createdAt", 0L)
                )
                pollsMap[poll.pollId] = poll
            }

            val msgTopicObj = obj.optJSONObject("msgTopics") ?: JSONObject()
            val msgTopicMap = mutableMapOf<String, String>()
            msgTopicObj.keys().forEach { k -> msgTopicMap[k] = msgTopicObj.getString(k) }

            GroupPowerState(
                groupId = groupId,
                topicsEnabled = obj.optBoolean("topicsEnabled", false),
                activeTopicId = obj.optString("activeTopic", GroupTopic.GENERAL_TOPIC_ID),
                topics = topics,
                hideServiceMessages = obj.optBoolean("hideService", false),
                rulesText = obj.optString("rules", ""),
                anonymousAdminNxIds = anonSet,
                customAdminTitles = titlesMap,
                restrictionsByMember = restMap,
                pollsById = pollsMap,
                messageTopicByPacketId = msgTopicMap
            )
        }.getOrDefault(GroupPowerState(groupId = groupId))
    }

    private fun saveState(state: GroupPowerState) {
        val obj = JSONObject().apply {
            put("topicsEnabled", state.topicsEnabled)
            put("activeTopic", state.activeTopicId)
            put("hideService", state.hideServiceMessages)
            put("rules", state.rulesText)
            put("anon", JSONArray(state.anonymousAdminNxIds.toList()))
            put("titles", JSONObject().apply {
                state.customAdminTitles.forEach { (k, v) -> put(k, v) }
            })
            put("topics", JSONArray().apply {
                state.topics.forEach { t ->
                    put(JSONObject().apply {
                        put("id", t.topicId)
                        put("title", t.title)
                        put("emoji", t.iconEmoji)
                        if (t.pinnedMessageId != null) put("pinned", t.pinnedMessageId)
                        put("unread", t.unreadCount)
                        put("createdAt", t.createdAt)
                    })
                }
            })
            put("restrictions", JSONObject().apply {
                state.restrictionsByMember.forEach { (nxId, r) ->
                    put(nxId, JSONObject().apply {
                        put("text", r.canSendText)
                        put("media", r.canSendMedia)
                        put("links", r.canSendLinks)
                        put("polls", r.canCreatePolls)
                        if (r.restrictedUntilEpochMs != null) put("until", r.restrictedUntilEpochMs)
                    })
                }
            })
            put("polls", JSONArray().apply {
                state.pollsById.values.forEach { p ->
                    put(JSONObject().apply {
                        put("id", p.pollId)
                        put("topicId", p.topicId)
                        put("question", p.question)
                        put("options", JSONArray(p.options))
                        put("anon", p.isAnonymous)
                        put("quiz", p.isQuizMode)
                        if (p.correctOptionIndex != null) put("correct", p.correctOptionIndex)
                        put("exp", p.explanation)
                        put("creator", p.createdByNxId)
                        put("createdAt", p.createdAt)
                        put("votes", JSONObject().apply {
                            p.votesByUser.forEach { (k, v) -> put(k, v) }
                        })
                    })
                }
            })
            put("msgTopics", JSONObject().apply {
                state.messageTopicByPacketId.entries.toList().takeLast(500).forEach { (k, v) -> put(k, v) }
            })
        }
        prefs.edit().putString(KEY_PREFIX + state.groupId, obj.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "nexa_group_power_features_store"
        private const val KEY_PREFIX = "group_power_"

        @Volatile
        private var sharedInstance: GroupPowerStore? = null

        fun getInstance(context: Context): GroupPowerStore =
            sharedInstance ?: synchronized(this) {
                sharedInstance ?: GroupPowerStore(context.applicationContext).also { sharedInstance = it }
            }
    }
}
