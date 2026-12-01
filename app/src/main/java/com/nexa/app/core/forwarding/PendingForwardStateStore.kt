package com.nexa.app.core.forwarding

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Lightweight persisted snapshot of an interrupted Forward flow so the user can pick up
 * exactly where they left off (same forwarded item(s) + selected target IDs) after backgrounding,
 * navigation, or process death.
 *
 * Ghost Chat items are never persisted here.
 */
data class PendingForwardState(
    val sourceChatId: String,
    val forwardedMessageIds: List<String> = emptyList(),
    val forwardedTransferIds: List<Long> = emptyList(),
    val selectedTargetChatIds: List<String> = emptyList(),
    val createdAt: Long = System.currentTimeMillis()
) {
    fun hasPayload(): Boolean {
        return sourceChatId.isNotBlank() &&
            (forwardedMessageIds.isNotEmpty() || forwardedTransferIds.isNotEmpty())
    }
}

interface ForwardStateStorage {
    fun readJson(): String?
    fun writeJson(json: String?)
}

class SharedPrefsForwardStateStorage(context: Context) : ForwardStateStorage {
    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    override fun readJson(): String? = prefs.getString(KEY_PENDING_FORWARD, null)

    override fun writeJson(json: String?) {
        if (json == null) {
            prefs.edit().remove(KEY_PENDING_FORWARD).apply()
        } else {
            prefs.edit().putString(KEY_PENDING_FORWARD, json).apply()
        }
    }

    companion object {
        private const val PREFS_NAME = "nexa_pending_forward_state"
        private const val KEY_PENDING_FORWARD = "pending_forward_state"
    }
}

class InMemoryForwardStateStorage : ForwardStateStorage {
    private var stored: String? = null
    override fun readJson(): String? = stored
    override fun writeJson(json: String?) {
        stored = json
    }
}

class PendingForwardStateStore(
    private val storage: ForwardStateStorage
) {
    constructor(context: Context) : this(SharedPrefsForwardStateStorage(context))

    private val _pendingForwardState = MutableStateFlow<PendingForwardState?>(readFromStorage())
    val pendingForwardState: StateFlow<PendingForwardState?> = _pendingForwardState.asStateFlow()

    fun isGhostSource(sourceChatId: String, isGhostChat: Boolean = false): Boolean {
        return isGhostChat || sourceChatId.startsWith("ghost_", ignoreCase = true)
    }

    @Synchronized
    fun savePendingForward(
        sourceChatId: String,
        forwardedMessageIds: List<String>,
        forwardedTransferIds: List<Long>,
        selectedTargetChatIds: List<String> = emptyList(),
        isGhostChat: Boolean = false
    ) {
        if (isGhostSource(sourceChatId, isGhostChat)) {
            return
        }
        val cleanMsgIds = forwardedMessageIds.filter { it.isNotBlank() }.distinct()
        val cleanTransferIds = forwardedTransferIds.filter { it > 0L }.distinct()
        if (sourceChatId.isBlank() || (cleanMsgIds.isEmpty() && cleanTransferIds.isEmpty())) {
            clearPendingForward()
            return
        }
        val state = PendingForwardState(
            sourceChatId = sourceChatId,
            forwardedMessageIds = cleanMsgIds,
            forwardedTransferIds = cleanTransferIds,
            selectedTargetChatIds = selectedTargetChatIds.filter { it.isNotBlank() }.distinct(),
            createdAt = System.currentTimeMillis()
        )
        storage.writeJson(serialize(state))
        _pendingForwardState.value = state
    }

    @Synchronized
    fun updateSelectedTargets(
        sourceChatId: String,
        selectedTargetChatIds: List<String>,
        isGhostChat: Boolean = false
    ) {
        if (isGhostSource(sourceChatId, isGhostChat)) return
        val current = getPendingForward() ?: return
        if (current.sourceChatId != sourceChatId) return
        val updated = current.copy(
            selectedTargetChatIds = selectedTargetChatIds.filter { it.isNotBlank() }.distinct()
        )
        storage.writeJson(serialize(updated))
        _pendingForwardState.value = updated
    }

    @Synchronized
    fun getPendingForward(sourceChatId: String? = null): PendingForwardState? {
        val current = _pendingForwardState.value ?: readFromStorage()?.also {
            _pendingForwardState.value = it
        } ?: return null
        if (!current.hasPayload() || isGhostSource(current.sourceChatId)) {
            clearPendingForward()
            return null
        }
        if (sourceChatId != null && current.sourceChatId != sourceChatId) {
            return null
        }
        return current
    }

    @Synchronized
    fun clearPendingForward() {
        storage.writeJson(null)
        _pendingForwardState.value = null
    }

    private fun readFromStorage(): PendingForwardState? {
        val raw = storage.readJson()?.takeIf { it.isNotBlank() } ?: return null
        return deserialize(raw)
    }

    companion object {
        fun serialize(state: PendingForwardState): String {
            return JSONObject().apply {
                put("sourceChatId", state.sourceChatId)
                put("forwardedMessageIds", JSONArray(state.forwardedMessageIds))
                put("forwardedTransferIds", JSONArray(state.forwardedTransferIds))
                put("selectedTargetChatIds", JSONArray(state.selectedTargetChatIds))
                put("createdAt", state.createdAt)
            }.toString()
        }

        fun deserialize(raw: String): PendingForwardState? {
            return try {
                val obj = JSONObject(raw)
                val sourceChatId = obj.optString("sourceChatId", "")
                val msgIdsJson = obj.optJSONArray("forwardedMessageIds") ?: JSONArray()
                val msgIds = buildList {
                    for (i in 0 until msgIdsJson.length()) {
                        val value = msgIdsJson.optString(i, "")
                        if (value.isNotBlank()) add(value)
                    }
                }
                val transferIdsJson = obj.optJSONArray("forwardedTransferIds") ?: JSONArray()
                val transferIds = buildList {
                    for (i in 0 until transferIdsJson.length()) {
                        val value = transferIdsJson.optLong(i, -1L)
                        if (value > 0L) add(value)
                    }
                }
                val targetIdsJson = obj.optJSONArray("selectedTargetChatIds") ?: JSONArray()
                val targetIds = buildList {
                    for (i in 0 until targetIdsJson.length()) {
                        val value = targetIdsJson.optString(i, "")
                        if (value.isNotBlank()) add(value)
                    }
                }
                val createdAt = obj.optLong("createdAt", 0L)
                PendingForwardState(
                    sourceChatId = sourceChatId,
                    forwardedMessageIds = msgIds,
                    forwardedTransferIds = transferIds,
                    selectedTargetChatIds = targetIds,
                    createdAt = createdAt
                ).takeIf { it.hasPayload() }
            } catch (_: Exception) {
                null
            }
        }
    }
}
