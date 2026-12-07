package com.nexa.app.core.group.privacy

import android.content.Context
import android.content.SharedPreferences
import com.nexa.app.data.local.entity.ChatEntity
import com.nexa.app.data.local.entity.ContactStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Signal-style Group Message Request held BEFORE auto-joining or distributing Sender Keys
 * when an unknown / non-contact user adds the local user to a group.
 */
data class PendingGroupInvite(
    val groupId: String,
    val groupTitle: String,
    val description: String = "",
    val memberCount: Int = 0,
    val addedByNxId: String,
    val addedByName: String,
    val mutualContactNames: List<String> = emptyList(),
    val receivedAtMs: Long = System.currentTimeMillis()
)

/**
 * Persists pending group message requests cleanly until the user explicitly chooses Accept,
 * Delete, or Block. Zero profile/key exposure happens before Accept.
 */
class GroupInviteRequestStore(private val prefs: SharedPreferences) {

    constructor(context: Context) : this(
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    )

    private val _invites = MutableStateFlow(loadAll())
    val invites: StateFlow<List<PendingGroupInvite>> = _invites.asStateFlow()

    fun shouldGateInvite(inviterContactStatus: ContactStatus?): Boolean {
        return inviterContactStatus != ContactStatus.MUTUAL_FRIEND &&
            inviterContactStatus != ContactStatus.CONTACT_VERIFIED
    }

    fun enqueueInvite(invite: PendingGroupInvite) {
        val current = loadAll().filterNot { it.groupId == invite.groupId }
        val next = listOf(invite) + current
        saveAll(next)
        _invites.value = next
    }

    fun consumeInvite(groupId: String): PendingGroupInvite? {
        val current = loadAll()
        val match = current.firstOrNull { it.groupId == groupId } ?: return null
        val next = current.filterNot { it.groupId == groupId }
        saveAll(next)
        _invites.value = next
        return match
    }

    fun deleteInvite(groupId: String) {
        consumeInvite(groupId)
    }

    fun isGroupPendingAcceptance(groupId: String): Boolean =
        _invites.value.any { it.groupId == groupId }

    private fun loadAll(): List<PendingGroupInvite> {
        val raw = prefs.getString(KEY_INVITES, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val obj = arr.getJSONObject(i)
                val mutualArr = obj.optJSONArray("mutuals") ?: JSONArray()
                val mutuals = (0 until mutualArr.length()).map { mutualArr.getString(it) }
                PendingGroupInvite(
                    groupId = obj.getString("groupId"),
                    groupTitle = obj.optString("title", "Group Invite"),
                    description = obj.optString("description", ""),
                    memberCount = obj.optInt("memberCount", 0),
                    addedByNxId = obj.optString("addedByNxId", ""),
                    addedByName = obj.optString("addedByName", "Unknown User"),
                    mutualContactNames = mutuals,
                    receivedAtMs = obj.optLong("receivedAt", System.currentTimeMillis())
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun saveAll(list: List<PendingGroupInvite>) {
        val arr = JSONArray()
        list.forEach { inv ->
            arr.put(
                JSONObject().apply {
                    put("groupId", inv.groupId)
                    put("title", inv.groupTitle)
                    put("description", inv.description)
                    put("memberCount", inv.memberCount)
                    put("addedByNxId", inv.addedByNxId)
                    put("addedByName", inv.addedByName)
                    put("mutuals", JSONArray(inv.mutualContactNames))
                    put("receivedAt", inv.receivedAtMs)
                }
            )
        }
        prefs.edit().putString(KEY_INVITES, arr.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "nexa_group_invite_requests_store"
        private const val KEY_INVITES = "pending_group_invites"

        @Volatile
        private var instance: GroupInviteRequestStore? = null

        fun getInstance(context: Context): GroupInviteRequestStore =
            instance ?: synchronized(this) {
                instance ?: GroupInviteRequestStore(context.applicationContext).also { instance = it }
            }
    }
}

/**
 * Signal-style encrypted personal vault chat ("Note to Self") stored purely in local SQLCipher.
 */
object NoteToSelfHelper {
    const val PREFIX = "note_to_self_"
    const val DISPLAY_TITLE = "Note to Self"

    fun conversationIdFor(myNxId: String): String =
        PREFIX + myNxId.ifBlank { "NX-LOCAL" }

    fun isNoteToSelf(conversationId: String?, participantNxId: String?, myNxId: String?): Boolean {
        if (!conversationId.isNullOrBlank() && conversationId.startsWith(PREFIX)) return true
        if (!myNxId.isNullOrBlank() && !participantNxId.isNullOrBlank() && participantNxId == myNxId) return true
        return false
    }

    fun buildChatEntity(myNxId: String, nowMs: Long = System.currentTimeMillis()): ChatEntity {
        val cid = conversationIdFor(myNxId)
        return ChatEntity(
            conversationId = cid,
            participantNxId = myNxId.ifBlank { "NX-LOCAL" },
            participantName = DISPLAY_TITLE,
            title = DISPLAY_TITLE,
            about = "Encrypted personal notes, links & files stored strictly on-device",
            chatType = "DIRECT",
            isPinned = true,
            pinPosition = -1,
            pinnedAt = nowMs,
            lastMessageText = "Encrypted local vault ready",
            lastMessageTimestamp = nowMs,
            createdAt = nowMs,
            updatedAt = nowMs
        )
    }
}
