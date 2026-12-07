package com.nexa.app

import android.content.SharedPreferences
import com.nexa.app.core.group.power.GroupMemberRestrictions
import com.nexa.app.core.group.power.GroupPoll
import com.nexa.app.core.group.power.GroupPowerStore
import com.nexa.app.core.group.power.GroupPowerWireCodec
import com.nexa.app.core.group.power.GroupSlashCommand
import com.nexa.app.core.group.power.GroupTopic
import com.nexa.app.core.group.power.SpoilerTextParser
import com.nexa.app.core.group.power.TextSpoilerSegment
import com.nexa.app.core.group.power.ViewByMemberHandoff
import com.nexa.app.presentation.chat.ChatUiEvent
import com.nexa.app.presentation.chat.ChatViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TelegramExclusiveGroupFeaturesTests {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var store: GroupPowerStore

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        store = GroupPowerStore(InMemorySharedPrefs())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun topicsForumMode_routesAndTracksPerTopicUnreads_andStripsWireMeta() {
        val groupId = "GRP-FORUM-1"
        store.setTopicsEnabled(groupId, true)
        val created = store.createTopic(groupId, "Doubts", "❓")
        assertTrue(store.get(groupId).topics.any { it.topicId == created.topicId && it.title == "Doubts" })

        val wrapped = GroupPowerWireCodec.wrapMessage(
            body = "How does Sender Key rotation work?",
            topicId = created.topicId,
            isAnonymousAdmin = false,
            customAdminTitle = "Core Architect"
        )
        val meta = GroupPowerWireCodec.unwrapMessage(wrapped)
        assertEquals(created.topicId, meta.topicId)
        assertEquals("How does Sender Key rotation work?", meta.cleanBody)
        assertEquals("Core Architect", meta.customAdminTitle)

        // Incoming message into inactive topic increments unread count; switching clears it
        store.setActiveTopic(groupId, GroupTopic.GENERAL_TOPIC_ID)
        store.recordIncomingTopicMessage(groupId, "pkt_doubt_1", created.topicId)
        assertEquals(1, store.get(groupId).topics.first { it.topicId == created.topicId }.unreadCount)

        store.setActiveTopic(groupId, created.topicId)
        assertEquals(0, store.get(groupId).topics.first { it.topicId == created.topicId }.unreadCount)
    }

    @Test
    fun anonymousAdminMasking_andCustomAdminTitles_behaveCorrectly() {
        val groupId = "GRP-GOV-1"
        store.setCustomAdminTitle(groupId, "NX-ASHU", "Tech Lead")
        store.setRemainAnonymous(groupId, "NX-ASHU", true)

        val anonBubble = store.resolveBubbleSenderDisplay(
            groupId = groupId,
            groupTitle = "NEXA Core Team",
            senderNxId = "NX-ASHU",
            senderResolvedName = "Ashu",
            rawMessageText = "Pinned release notes"
        )
        assertTrue(anonBubble.isAnonymousGroupPost)
        assertEquals("NEXA Core Team", anonBubble.displayName)
        assertEquals("Tech Lead", anonBubble.customAdminTitle)

        // Turning off Remain Anonymous shows personal name + Custom Admin Title
        store.setRemainAnonymous(groupId, "NX-ASHU", false)
        val namedBubble = store.resolveBubbleSenderDisplay(
            groupId = groupId,
            groupTitle = "NEXA Core Team",
            senderNxId = "NX-ASHU",
            senderResolvedName = "Ashu",
            rawMessageText = "Normal update"
        )
        assertFalse(namedBubble.isAnonymousGroupPost)
        assertEquals("Ashu", namedBubble.displayName)
        assertEquals("Tech Lead", namedBubble.customAdminTitle)
    }

    @Test
    fun granularMemberRestrictions_blockSelectedCapabilitiesAndExpireCleanly() {
        val nowMs = 1_700_000_000_000L
        val r = GroupMemberRestrictions(
            userNxId = "NX-MOD-TEST",
            canSendText = true,
            canSendMedia = false,
            canSendLinks = false,
            canCreatePolls = false,
            restrictedUntilEpochMs = nowMs + 3_600_000L
        )
        assertTrue(r.hasAnyRestriction(nowMs + 1000))
        assertNull(r.validateTextMessage("Hello everyone!", nowMs + 1000))
        assertNotNull(r.validateTextMessage("Check https://example.com", nowMs + 1000))
        assertNotNull(r.validateMediaUpload(nowMs + 1000))
        assertNotNull(r.validateCreatePoll(nowMs + 1000))

        // After restriction window elapses, member is automatically unrestricted
        assertFalse(r.hasAnyRestriction(nowMs + 3_600_001L))
        assertNull(r.validateTextMessage("Check https://example.com", nowMs + 3_600_001L))
        assertNull(r.validateMediaUpload(nowMs + 3_600_001L))
    }

    @Test
    fun quizModeAndAnonymousPoll_validateCorrectOptionAndHideVoterIdentities() {
        val poll = GroupPoll(
            pollId = "poll_e2ee_quiz",
            groupId = "GRP-STUDY",
            topicId = GroupTopic.GENERAL_TOPIC_ID,
            question = "Which cipher encrypts NEXA group envelopes?",
            options = listOf("ROT13", "ChaCha20-Poly1305", "DES"),
            isAnonymous = true,
            isQuizMode = true,
            correctOptionIndex = 1,
            explanation = "Sender Keys derive ChaCha20-Poly1305 keys for single-envelope fan-out.",
            createdByNxId = "NX-ADMIN"
        )
        val encoded = GroupPowerWireCodec.encodePoll(poll)
        val decoded = GroupPowerWireCodec.decodePoll(encoded, "GRP-STUDY")
        assertNotNull(decoded)
        store.savePoll(decoded!!)

        val afterAlice = store.castVote("GRP-STUDY", poll.pollId, "NX-ALICE", 1)!!
        val afterBob = store.castVote("GRP-STUDY", poll.pollId, "NX-BOB", 0)!!

        assertEquals(true, afterAlice.didUserAnswerCorrectly("NX-ALICE"))
        assertEquals(false, afterBob.didUserAnswerCorrectly("NX-BOB"))
        assertEquals(2, afterBob.totalVotes)
        assertEquals(1, afterBob.countForOption(1))
        // Anonymous voting never leaks individual voter NX-IDs
        assertTrue(afterBob.visibleVotersForOption(1).isEmpty())
        assertTrue(afterBob.visibleVotersForOption(0).isEmpty())
    }

    @Test
    fun spoilerTextAndMediaMarker_parseAndToggleCleanly() {
        val parsed = SpoilerTextParser.parse("Exam answer is ||42|| and backup pin is ||9981||!")
        assertEquals(5, parsed.size)
        assertTrue(parsed[0] is TextSpoilerSegment.Plain)
        assertEquals("42", (parsed[1] as TextSpoilerSegment.Spoiler).text)
        assertEquals("9981", (parsed[3] as TextSpoilerSegment.Spoiler).text)

        val taggedCaption = SpoilerTextParser.tagMediaCaption("Lab Notes Page 4", isSpoiler = true)
        assertTrue(SpoilerTextParser.isSpoilerMediaCaption(taggedCaption))
        assertEquals("Lab Notes Page 4", SpoilerTextParser.stripMediaSpoilerMarker(taggedCaption))
    }

    @Test
    fun slashCommands_andViewMessagesByMemberFilter_workInGroupsOnly() = runTest(testDispatcher) {
        val dmMatches = GroupSlashCommand.matching("/p", isGroup = false)
        assertTrue("Slash commands must not open in 1-to-1 DMs", dmMatches.isEmpty())

        val allGroup = GroupSlashCommand.matching("/", isGroup = true)
        assertEquals(GroupSlashCommand.entries.size, allGroup.size)
        val pollMatches = GroupSlashCommand.matching("/po", isGroup = true)
        assertEquals(listOf(GroupSlashCommand.POLL), pollMatches)

        val rulesMatches = GroupSlashCommand.matching("/ru", isGroup = true)
        assertEquals(listOf(GroupSlashCommand.RULES), rulesMatches)

        // Member filter handoff + ChatViewModel filter event
        ViewByMemberHandoff.stash("GRP-STUDY", "NX-RAHUL", "Rahul")
        val consumed = ViewByMemberHandoff.consume("GRP-STUDY")
        assertEquals("NX-RAHUL" to "Rahul", consumed)
        assertNull("Handoff must be one-shot", ViewByMemberHandoff.consume("GRP-STUDY"))
    }

    private class InMemorySharedPrefs : SharedPreferences {
        private val map = mutableMapOf<String, Any?>()
        override fun getAll(): MutableMap<String, *> = map.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private val removals = mutableSetOf<String>()
            private var clearAll = false
            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removals.add(key) }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (clearAll) map.clear()
                removals.forEach { map.remove(it) }
                pending.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
            }
        }
    }
}
