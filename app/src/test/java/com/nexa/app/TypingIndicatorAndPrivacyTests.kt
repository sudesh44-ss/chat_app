package com.nexa.app

import android.content.SharedPreferences
import com.nexa.app.core.network.ConnectionState
import com.nexa.app.core.presence.ChatTypingFormatter
import com.nexa.app.core.presence.DefaultPresenceRepository
import com.nexa.app.core.presence.PeerTypingState
import com.nexa.app.core.proto.NexaWirePacket
import com.nexa.app.core.proto.PacketType
import com.nexa.app.core.proto.TypingAction
import com.nexa.app.core.proto.TypingPayload
import com.nexa.app.data.local.preferences.ChatPrivacyPrefs
import com.nexa.app.data.local.preferences.TypingPrivacyMode
import com.nexa.app.domain.model.ChatConversation
import com.nexa.app.domain.model.Message
import com.nexa.app.domain.model.MessageStatus
import com.nexa.app.domain.model.TransportType
import com.nexa.app.domain.repository.ChatRepository
import com.nexa.app.presentation.chat.ChatUiEvent
import com.nexa.app.presentation.chat.ChatViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TypingIndicatorAndPrivacyTests {

    private val testDispatcher = StandardTestDispatcher()
    private val vmStore = androidx.lifecycle.ViewModelStore()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        DefaultPresenceRepository.getInstance().clear()
    }

    @After
    fun tearDown() {
        vmStore.clear()
        testDispatcher.scheduler.advanceUntilIdle()
        Dispatchers.resetMain()
        DefaultPresenceRepository.getInstance().clear()
    }

    @Test
    fun wirePacketRoundTripsTypingRecordingIdleAndGroupMetadata() {
        val original = NexaWirePacket(
            packetId = "typ_rt_1",
            type = PacketType.PACKET_TYPING,
            senderNxId = "NX-RAHUL",
            recipientNxId = "GRP-TEAM-99",
            groupId = "GRP-TEAM-99",
            timestamp = 1_750_000_000_000L,
            typing = TypingPayload(
                conversationId = "GRP-TEAM-99",
                isTyping = true,
                action = TypingAction.RECORDING_AUDIO.wireValue,
                isGroup = true,
                senderDisplayName = "Rahul"
            )
        )

        val decoded = NexaWirePacket.decode(original.encode())
        assertEquals(PacketType.PACKET_TYPING, decoded.type)
        assertEquals("GRP-TEAM-99", decoded.typing?.conversationId)
        assertEquals(TypingAction.RECORDING_AUDIO, decoded.typing?.resolvedAction)
        assertTrue(decoded.typing?.isTyping == true)
        assertTrue(decoded.typing?.isGroup == true)
        assertEquals("Rahul", decoded.typing?.senderDisplayName)

        val idleDecoded = NexaWirePacket.decode(
            original.copy(
                typing = TypingPayload(
                    conversationId = "GRP-TEAM-99",
                    isTyping = false,
                    action = TypingAction.IDLE.wireValue,
                    isGroup = true
                )
            ).encode()
        )
        assertEquals(TypingAction.IDLE, idleDecoded.typing?.resolvedAction)
        assertFalse(idleDecoded.typing?.isTyping == true)
    }

    @Test
    fun groupAndHomeFormattingDisplaysSingleMultiUserAndVoiceRecordingLabels() {
        assertEquals("typing...", ChatTypingFormatter.format1to1Label(TypingAction.TYPING))
        assertEquals("recording voice...", ChatTypingFormatter.format1to1Label(TypingAction.RECORDING_AUDIO))
        assertNull(ChatTypingFormatter.format1to1Label(TypingAction.IDLE))

        val rahulTyping = PeerTypingState("GRP-1", "NX-1", "Rahul", TypingAction.TYPING, isGroup = true, updatedAtMs = 1L)
        val amitTyping = PeerTypingState("GRP-1", "NX-2", "Amit", TypingAction.TYPING, isGroup = true, updatedAtMs = 2L)
        val priyaRecording = PeerTypingState("GRP-1", "NX-3", "Priya", TypingAction.RECORDING_AUDIO, isGroup = true, updatedAtMs = 3L)

        assertEquals("Rahul is typing...", ChatTypingFormatter.formatGroupLabel(listOf(rahulTyping)))
        assertEquals("Rahul, Amit are typing...", ChatTypingFormatter.formatGroupLabel(listOf(rahulTyping, amitTyping)))
        assertEquals("Priya is recording voice...", ChatTypingFormatter.formatGroupLabel(listOf(priyaRecording)))

        // Home snippet enforces viewer reciprocity
        assertEquals(
            "Rahul, Amit are typing...",
            ChatTypingFormatter.formatHomeSnippet(listOf(rahulTyping, amitTyping), isGroup = true, typingReciprocityAllows = true)
        )
        assertNull(
            ChatTypingFormatter.formatHomeSnippet(listOf(rahulTyping, amitTyping), isGroup = true, typingReciprocityAllows = false)
        )
    }

    @Test
    fun privacySettingDefaultsToOnAndEnforcesBidirectionalReciprocity() = runTest(testDispatcher) {
        val prefs = ChatPrivacyPrefs(InMemorySharedPreferences())
        assertTrue("Typing & Recording Indicators must default to ON", prefs.typingIndicatorsEnabled)
        assertEquals(TypingPrivacyMode.EVERYONE, prefs.typingIndicatorMode)

        val repo = RecordingFakeChatRepository()
        val vm = ChatViewModel(
            chatRepository = repo,
            chatPrivacyPrefs = prefs,
            ioDispatcher = testDispatcher
        )
        vmStore.put("typing_reciprocity", vm)
        vm.onEvent(ChatUiEvent.Init("conv_1", "NX-PEER1", "Vikram"))
        advanceUntilIdle()

        // Default ON -> peer typing shows in UI & outgoing typing fires
        DefaultPresenceRepository.getInstance().updateConversationTypingState(
            conversationId = "conv_1",
            senderNxId = "NX-PEER1",
            senderDisplayName = "Vikram",
            action = TypingAction.RECORDING_AUDIO,
            isGroup = false
        )
        advanceUntilIdle()
        assertTrue(vm.uiState.value.isPeerTyping)
        assertTrue(vm.uiState.value.isPeerRecordingVoice)
        assertEquals("recording voice...", vm.uiState.value.peerTypingLabel)

        // Toggle OFF -> outgoing blocked AND peer's incoming typing hidden by reciprocity
        prefs.typingIndicatorsEnabled = false
        assertEquals(TypingPrivacyMode.NOBODY, prefs.typingIndicatorMode)

        repo.emittedActions.clear()
        vm.onEvent(ChatUiEvent.OnInputTextChanged("hello"))
        vm.onEvent(ChatUiEvent.OnVoiceRecordingStateChanged(true))
        advanceUntilIdle()
        assertTrue("No outgoing typing/recording events allowed when disabled", repo.emittedActions.isEmpty())

        DefaultPresenceRepository.getInstance().updateConversationTypingState(
            conversationId = "conv_1",
            senderNxId = "NX-PEER1",
            senderDisplayName = "Vikram",
            action = TypingAction.TYPING,
            isGroup = false
        )
        advanceUntilIdle()
        assertFalse("Reciprocity must hide incoming typing indicator when disabled", vm.uiState.value.isPeerTyping)
        assertNull(vm.uiState.value.peerTypingLabel)
    }

    @Test
    fun typingThrottlesAt2500MsAutoClearsAt4sClearsOnSendAndHandlesRecording() = runTest(testDispatcher) {
        val prefs = ChatPrivacyPrefs(InMemorySharedPreferences())
        val repo = RecordingFakeChatRepository()
        val vm = ChatViewModel(
            chatRepository = repo,
            chatPrivacyPrefs = prefs,
            ioDispatcher = testDispatcher
        )
        vmStore.put("typing_throttle", vm)
        vm.onEvent(ChatUiEvent.Init("GRP-TEAM-1", "GRP-TEAM-1", "NEXA Core"))
        advanceUntilIdle()

        // Multi-user incoming group typing updates ChatUiState.peerTypingLabel
        DefaultPresenceRepository.getInstance().updateConversationTypingState(
            conversationId = "GRP-TEAM-1",
            senderNxId = "NX-RAHUL",
            senderDisplayName = "Rahul",
            action = TypingAction.TYPING,
            isGroup = true
        )
        DefaultPresenceRepository.getInstance().updateConversationTypingState(
            conversationId = "GRP-TEAM-1",
            senderNxId = "NX-AMIT",
            senderDisplayName = "Amit",
            action = TypingAction.TYPING,
            isGroup = true
        )
        advanceUntilIdle()
        assertTrue(vm.uiState.value.isPeerTyping)
        assertEquals("Rahul, Amit are typing...", vm.uiState.value.peerTypingLabel)

        // 1. Keystroke dispatches TYPING once, rapid typing within 2.5s is throttled
        vm.onEvent(ChatUiEvent.OnInputTextChanged("H"))
        vm.onEvent(ChatUiEvent.OnInputTextChanged("He"))
        vm.onEvent(ChatUiEvent.OnInputTextChanged("Hel"))
        assertEquals(listOf(TypingAction.TYPING to true), repo.emittedActions)

        // 2. After 4s inactivity, automatically sends IDLE
        advanceTimeBy(4_001L)
        advanceUntilIdle()
        assertEquals(
            listOf(TypingAction.TYPING to true, TypingAction.IDLE to true),
            repo.emittedActions
        )

        // 3. Voice recording sends RECORDING_AUDIO, stopping sends IDLE immediately
        repo.emittedActions.clear()
        vm.onEvent(ChatUiEvent.OnVoiceRecordingStateChanged(true))
        advanceTimeBy(100L)
        assertEquals(listOf(TypingAction.RECORDING_AUDIO to true), repo.emittedActions)

        vm.onEvent(ChatUiEvent.OnVoiceRecordingStateChanged(false))
        advanceUntilIdle()
        assertEquals(
            listOf(TypingAction.RECORDING_AUDIO to true, TypingAction.IDLE to true),
            repo.emittedActions
        )

        // 4. Sending message dismisses TYPING immediately with IDLE
        repo.emittedActions.clear()
        vm.onEvent(ChatUiEvent.OnInputTextChanged("Ping!"))
        vm.onEvent(ChatUiEvent.SendMessage)
        advanceUntilIdle()
        assertEquals(
            listOf(TypingAction.TYPING to true, TypingAction.IDLE to true),
            repo.emittedActions
        )
    }

    private class RecordingFakeChatRepository : ChatRepository {
        val emittedActions = mutableListOf<Pair<TypingAction, Boolean>>()
        private val _typingFlow = MutableSharedFlow<Pair<String, Boolean>>(extraBufferCapacity = 16)
        private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Connected)

        override fun sendTypingIndicator(recipientNxId: String, conversationId: String, isTyping: Boolean) {
            emittedActions.add((if (isTyping) TypingAction.TYPING else TypingAction.IDLE) to conversationId.startsWith("GRP-"))
        }

        override fun sendTypingIndicator(
            recipientNxId: String,
            conversationId: String,
            action: TypingAction,
            isGroup: Boolean
        ) {
            emittedActions.add(action to isGroup)
        }

        override fun getTypingEvents(): Flow<Pair<String, Boolean>> = _typingFlow.asSharedFlow()
        override fun getMessages(conversationId: String): Flow<List<Message>> = flowOf(emptyList())
        override fun getConversations(): Flow<List<ChatConversation>> = flowOf(emptyList())
        override suspend fun sendMessage(
            recipientNxId: String,
            text: String,
            transport: TransportType,
            destinationPhone: String?
        ): Result<Message> = Result.success(
            Message(
                packetId = "pkt_1",
                conversationId = recipientNxId,
                senderNxId = "NX-ME",
                recipientNxId = recipientNxId,
                plainTextContent = text,
                timestamp = System.currentTimeMillis(),
                isOutgoing = true,
                status = MessageStatus.SENT,
                transportType = transport
            )
        )

        override suspend fun markConversationRead(conversationId: String) {}
        override suspend fun createOrGetConversation(participantNxId: String, participantName: String?): ChatConversation {
            return ChatConversation(
                conversationId = participantNxId,
                participantNxId = participantNxId,
                participantName = participantName ?: participantNxId,
                lastMessageText = "",
                lastMessageTimestamp = 0L,
                unreadCount = 0
            )
        }

        override fun startConnection() {}
        override fun stopConnection() {}
        override fun getConnectionState(): StateFlow<ConnectionState> = _connectionState
        override suspend fun handleIncomingDataSmsPacket(packet: NexaWirePacket) {}
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = HashMap(data)
        override fun getString(key: String?, defValue: String?): String? = (data[key] as? String) ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (data[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private var clearAll = false
            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply { if (key != null) pending[key] = values?.toSet() }
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?): SharedPreferences.Editor = apply { if (key != null) pending[key] = null }
            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) data.clear()
                pending.forEach { (k, v) -> if (v == null) data.remove(k) else data[k] = v }
            }
        }
    }
}
