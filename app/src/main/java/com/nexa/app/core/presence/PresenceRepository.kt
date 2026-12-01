package com.nexa.app.core.presence

import com.nexa.app.data.local.preferences.OnlinePrivacyMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.util.concurrent.ConcurrentHashMap

data class PeerPresenceRecord(
    val nxId: String,
    val isOnline: Boolean = false,
    val isTyping: Boolean = false,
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
        val updated = existing.copy(isTyping = isTyping)
        records[peerNxId] = updated
        _presenceState.value = HashMap(records)
    }

    override fun clear() {
        records.clear()
        _presenceState.value = emptyMap()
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
