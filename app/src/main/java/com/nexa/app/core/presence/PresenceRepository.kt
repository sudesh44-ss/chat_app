package com.nexa.app.core.presence

import com.nexa.app.core.proto.TypingAction
import com.nexa.app.data.local.preferences.OnlinePrivacyMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.util.concurrent.ConcurrentHashMap

data class PeerTypingState(
    val conversationId: String,
    val senderNxId: String,
    val senderDisplayName: String = "",
    val action: TypingAction = TypingAction.IDLE,
    val isGroup: Boolean = false,
    val updatedAtMs: Long = System.currentTimeMillis()
)

object ChatTypingFormatter {
    fun format1to1Label(action: TypingAction): String? = when (action) {
        TypingAction.RECORDING_AUDIO -> "recording voice..."
        TypingAction.TYPING -> "typing..."
        TypingAction.IDLE -> null
    }

    fun formatGroupLabel(
        typers: List<PeerTypingState>,
        resolveDisplayName: (PeerTypingState) -> String = { state ->
            state.senderDisplayName.trim().ifBlank { state.senderNxId }
        }
    ): String? {
        val active = typers.filter { it.action.isActive }
        if (active.isEmpty()) return null
        val names = active
            .map { resolveDisplayName(it).trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        if (names.isEmpty()) return null

        val allRecording = active.all { it.action == TypingAction.RECORDING_AUDIO }
        val verbSingular = if (allRecording) "recording voice..." else "typing..."
        val verbPlural = if (allRecording) "are recording voice..." else "are typing..."

        return when (names.size) {
            1 -> "${names[0]} is $verbSingular"
            2 -> "${names[0]}, ${names[1]} $verbPlural"
            else -> "${names[0]}, ${names[1]} and ${names.size - 2} other${if (names.size - 2 > 1) "s" else ""} $verbPlural"
        }
    }

    fun formatHomeSnippet(
        typers: List<PeerTypingState>,
        isGroup: Boolean,
        typingReciprocityAllows: Boolean,
        resolveDisplayName: (PeerTypingState) -> String = { state ->
            state.senderDisplayName.trim().ifBlank { state.senderNxId }
        }
    ): String? {
        if (!typingReciprocityAllows) return null
        val active = typers.filter { it.action.isActive }
        if (active.isEmpty()) return null
        return if (isGroup) {
            formatGroupLabel(active, resolveDisplayName)
        } else {
            format1to1Label(active.last().action)
        }
    }
}

data class PeerPresenceRecord(
    val nxId: String,
    val isOnline: Boolean = false,
    val isTyping: Boolean = false,
    val typingAction: TypingAction = TypingAction.IDLE,
    val showOnlineStatus: Boolean = true,
    val onlinePrivacyMode: OnlinePrivacyMode = OnlinePrivacyMode.EVERYONE,
    val allowedViewerNxIds: Set<String> = emptySet(),
    val offlineMode: OfflineStatusMode = OfflineStatusMode.OFFLINE,
    val lastSeenTimestamp: Long = 0L
)

interface PresenceRepository {
    fun observePeerPresence(peerNxId: String): Flow<PeerPresenceRecord>
    fun observeAllPresence(): StateFlow<Map<String, PeerPresenceRecord>>
    fun getPeerPresence(peerNxId: String): PeerPresenceRecord
    fun updatePeerPresence(
        peerNxId: String,
        isOnline: Boolean,
        offlineMode: OfflineStatusMode = OfflineStatusMode.OFFLINE,
        timestamp: Long = System.currentTimeMillis()
    )
    fun updatePeerPresence(
        peerNxId: String,
        isOnline: Boolean,
        offlineMode: OfflineStatusMode = OfflineStatusMode.OFFLINE,
        showOnlineStatus: Boolean = true,
        onlinePrivacyMode: OnlinePrivacyMode = OnlinePrivacyMode.EVERYONE,
        allowedViewerNxIds: Set<String> = emptySet(),
        timestamp: Long = System.currentTimeMillis()
    )
    fun updatePeerPrivacy(
        peerNxId: String,
        showOnlineStatus: Boolean,
        onlinePrivacyMode: OnlinePrivacyMode,
        allowedViewerNxIds: Set<String> = emptySet()
    )
    fun updatePeerTyping(peerNxId: String, isTyping: Boolean)
    fun clear()
}

class DefaultPresenceRepository private constructor() : PresenceRepository {
    private val records = ConcurrentHashMap<String, PeerPresenceRecord>()
    private val _presenceState = MutableStateFlow<Map<String, PeerPresenceRecord>>(emptyMap())
    private val conversationTypers = ConcurrentHashMap<String, ConcurrentHashMap<String, PeerTypingState>>()
    private val _conversationTypersState = MutableStateFlow<Map<String, List<PeerTypingState>>>(emptyMap())

    fun observeConversationTypers(): StateFlow<Map<String, List<PeerTypingState>>> =
        _conversationTypersState.asStateFlow()

    fun getConversationTypers(conversationId: String): List<PeerTypingState> =
        _conversationTypersState.value[conversationId].orEmpty()

    fun updateConversationTypingState(
        conversationId: String,
        senderNxId: String,
        senderDisplayName: String = "",
        action: TypingAction,
        isGroup: Boolean
    ) {
        if (conversationId.isBlank() || senderNxId.isBlank()) return
        val convMap = conversationTypers.computeIfAbsent(conversationId) { ConcurrentHashMap() }
        if (!action.isActive) {
            convMap.remove(senderNxId)
        } else {
            convMap[senderNxId] = PeerTypingState(
                conversationId = conversationId,
                senderNxId = senderNxId,
                senderDisplayName = senderDisplayName,
                action = action,
                isGroup = isGroup,
                updatedAtMs = System.currentTimeMillis()
            )
        }
        val snapshot = HashMap<String, List<PeerTypingState>>()
        conversationTypers.forEach { (cid, map) ->
            if (map.isNotEmpty()) {
                snapshot[cid] = map.values.sortedBy { it.updatedAtMs }
            }
        }
        _conversationTypersState.value = snapshot

        if (!isGroup) {
            val existing = records[senderNxId] ?: PeerPresenceRecord(nxId = senderNxId)
            val updated = existing.copy(isTyping = action.isActive, typingAction = action)
            records[senderNxId] = updated
            _presenceState.value = HashMap(records)
        }
    }

    override fun observeAllPresence(): StateFlow<Map<String, PeerPresenceRecord>> =
        _presenceState.asStateFlow()

    override fun observePeerPresence(peerNxId: String): Flow<PeerPresenceRecord> {
        return _presenceState.map { map ->
            map[peerNxId] ?: PeerPresenceRecord(nxId = peerNxId)
        }.distinctUntilChanged()
    }

    override fun getPeerPresence(peerNxId: String): PeerPresenceRecord {
        return records[peerNxId] ?: PeerPresenceRecord(nxId = peerNxId)
    }

    override fun updatePeerPresence(
        peerNxId: String,
        isOnline: Boolean,
        offlineMode: OfflineStatusMode,
        timestamp: Long
    ) {
        val existing = records[peerNxId]
        updatePeerPresence(
            peerNxId = peerNxId,
            isOnline = isOnline,
            offlineMode = offlineMode,
            showOnlineStatus = existing?.showOnlineStatus ?: true,
            onlinePrivacyMode = existing?.onlinePrivacyMode ?: OnlinePrivacyMode.EVERYONE,
            allowedViewerNxIds = existing?.allowedViewerNxIds ?: emptySet(),
            timestamp = timestamp
        )
    }

    override fun updatePeerPresence(
        peerNxId: String,
        isOnline: Boolean,
        offlineMode: OfflineStatusMode,
        showOnlineStatus: Boolean,
        onlinePrivacyMode: OnlinePrivacyMode,
        allowedViewerNxIds: Set<String>,
        timestamp: Long
    ) {
        if (peerNxId.isBlank()) return
        val existing = records[peerNxId] ?: PeerPresenceRecord(nxId = peerNxId)
        val updated = existing.copy(
            isOnline = isOnline,
            offlineMode = offlineMode,
            showOnlineStatus = showOnlineStatus,
            onlinePrivacyMode = onlinePrivacyMode,
            allowedViewerNxIds = if (allowedViewerNxIds.isNotEmpty()) allowedViewerNxIds else existing.allowedViewerNxIds,
            lastSeenTimestamp = if (timestamp > 0) timestamp else System.currentTimeMillis()
        )
        records[peerNxId] = updated
        _presenceState.value = HashMap(records)
    }

    override fun updatePeerPrivacy(
        peerNxId: String,
        showOnlineStatus: Boolean,
        onlinePrivacyMode: OnlinePrivacyMode,
        allowedViewerNxIds: Set<String>
    ) {
        if (peerNxId.isBlank()) return
        val existing = records[peerNxId] ?: PeerPresenceRecord(nxId = peerNxId)
        val updated = existing.copy(
            showOnlineStatus = showOnlineStatus,
            onlinePrivacyMode = onlinePrivacyMode,
            allowedViewerNxIds = allowedViewerNxIds
        )
        records[peerNxId] = updated
        _presenceState.value = HashMap(records)
    }

    override fun updatePeerTyping(peerNxId: String, isTyping: Boolean) {
        if (peerNxId.isBlank()) return
        val existing = records[peerNxId] ?: PeerPresenceRecord(nxId = peerNxId)
        val nextAction = if (isTyping) {
            if (existing.typingAction.isActive) existing.typingAction else TypingAction.TYPING
        } else {
            TypingAction.IDLE
        }
        val updated = existing.copy(isTyping = isTyping, typingAction = nextAction)
        records[peerNxId] = updated
        _presenceState.value = HashMap(records)
    }

    override fun clear() {
        records.clear()
        conversationTypers.clear()
        _presenceState.value = emptyMap()
        _conversationTypersState.value = emptyMap()
    }

    fun getPeerPresenceUiState(
        peerNxId: String,
        viewerNxId: String,
        isViewerInContacts: Boolean,
        peerDisplayName: String
    ): PeerPresenceUiState {
        val record = getPeerPresence(peerNxId)
        return PresencePolicyEvaluator.evaluatePeerPresence(
            actualOnline = record.isOnline,
            isTyping = record.isTyping,
            showOnlineStatus = record.showOnlineStatus,
            onlinePrivacyMode = record.onlinePrivacyMode,
            viewerNxId = viewerNxId,
            isViewerInContacts = isViewerInContacts,
            selectedAllowedNxIds = record.allowedViewerNxIds,
            offlineMode = record.offlineMode,
            peerDisplayName = peerDisplayName
        )
    }

    companion object {
        @Volatile
        private var instance: DefaultPresenceRepository? = null

        fun getInstance(): DefaultPresenceRepository {
            return instance ?: synchronized(this) {
                instance ?: DefaultPresenceRepository().also { instance = it }
            }
        }

        fun resetForTests() {
            synchronized(this) {
                instance = null
            }
        }
    }
}
