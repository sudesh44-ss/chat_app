package com.nexa.app.data.remote.api

import android.util.Log
import com.nexa.app.core.group.power.GroupMemberRestrictions
import com.nexa.app.core.group.power.GroupTopic
import com.nexa.app.core.network.ServerEndpointConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class RemoteGroupMemberDto(
    val userNxId: String,
    val displayName: String,
    val avatarUrl: String? = null,
    val publicKeyHex: String = "",
    val dhKeyHex: String = "",
    val role: String = "MEMBER",
    val addedByNxId: String? = null,
    val addedByName: String? = null,
    val joinedAt: Long = System.currentTimeMillis(),
    val membershipState: String = "ACTIVE",
    val customTitle: String? = null,
    val remainAnonymous: Boolean = false
)

data class RemoteGroupDto(
    val groupId: String,
    val title: String,
    val description: String,
    val avatarUrl: String? = null,
    val inviteToken: String,
    val creatorNxId: String,
    val creatorName: String,
    val addedByNxId: String? = null,
    val addedByName: String? = null,
    val sendPermission: String = "EVERYONE",
    val replyPermission: String = "EVERYONE",
    /** TEXT_ONLY or HIDDEN - admin-controlled pre-join history visibility for new members. */
    val newMemberHistoryMode: String = "HIDDEN",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val members: List<RemoteGroupMemberDto> = emptyList(),
    /** Durable governance state persisted on the group row (survives backend restarts). */
    val roleEpoch: Long = 0L,
    val approveNewMembers: Boolean = false,
    val pendingJoins: List<String> = emptyList(),
    /** Admin-set per-member posting interval in seconds (0 = off). */
    val slowModeSeconds: Long = 0L,
    /** Telegram-exclusive power features hydrated from backend governance store. */
    val topicsEnabled: Boolean = false,
    val hideServiceMessages: Boolean = false,
    val rulesText: String = "",
    val topics: List<GroupTopic> = emptyList(),
    val restrictions: List<GroupMemberRestrictions> = emptyList()
)

/** Aggregate group delivery/read counts for one message sequence (backend `/api/v1/groups/receipts`). */
data class RemoteGroupReceiptDto(
    val groupId: String,
    val seq: Long = 0L,
    val delivered: Int = 0,
    val readCount: Int = 0,
    val totalMembers: Int = 0,
    val roleEpoch: Long = 0L
) {
    val total: Int get() = totalMembers
}

/** Reply of the invite governance endpoints: rotation, approval gate, approval queue. */
data class RemoteInviteStateDto(
    val groupId: String,
    val inviteToken: String? = null,
    val approveNewMembers: Boolean = false,
    val pendingJoins: List<String> = emptyList(),
    val approved: List<String> = emptyList(),
    val roleEpoch: Long = 0L,
    val slowModeSeconds: Long = 0L
)

/**
 * Reference-counted metadata for a single group R2 object. The blob is uploaded once; this record
 * only tracks how many active members still owe a download before the object is deleted.
 */
data class RemoteGroupMediaRefDto(
    val objectId: String,
    val groupId: String,
    val sha256: String = "",
    val remainingDownloads: Int = 0,
    val totalRecipients: Int = 0,
    val expiresAt: Long = 0L
)

data class RemoteGroupMediaDownloadDto(
    val objectId: String,
    val remainingDownloads: Int = 0,
    val deleteNow: Boolean = false,
    val expiresAt: Long = 0L
)

/**
 * Sanitized descriptor for media shared before the viewer joined. The backend never includes an R2
 * object id, SHA-256 hash, download URL or CEK here.
 */
data class RemoteGroupHistoryStubDto(
    val stubId: String,
    val groupId: String,
    val mediaCategory: String,
    val senderDisplayName: String = "Group member",
    val sentAt: Long = 0L
)

/**
 * Who can still serve a group attachment once the 20-day R2 buffer is gone (or while it is alive).
 * Only NX-IDs are returned: no URL, no CEK, no ciphertext.
 */
data class RemoteGroupMediaSeedersDto(
    val groupId: String,
    val objectId: String,
    val sha256: String = "",
    val senderNxId: String = "",
    val transferId: String = "",
    val seeders: List<String> = emptyList(),
    val expiresAt: Long = 0L,
    val availableInBuffer: Boolean = false
)

interface GroupApiService {
    suspend fun createGroup(
        sessionToken: String,
        groupId: String?,
        title: String,
        description: String,
        memberNxIds: List<String>,
        avatarUrl: String? = null
    ): Result<RemoteGroupDto>

    suspend fun getMyGroups(sessionToken: String): Result<List<RemoteGroupDto>>

    suspend fun addMembers(
        sessionToken: String,
        groupId: String,
        memberNxIds: List<String>
    ): Result<RemoteGroupDto>

    suspend fun updatePermissions(
        sessionToken: String,
        groupId: String,
        sendPermission: String,
        replyPermission: String,
        newMemberHistoryMode: String? = null
    ): Result<RemoteGroupDto>

    suspend fun updateInfo(
        sessionToken: String,
        groupId: String,
        title: String,
        description: String,
        avatarUrl: String? = null
    ): Result<RemoteGroupDto>

    /**
     * Admin-only kick. The backend broadcasts `GROUP_MEMBER_REMOVED` with `rotate_sender_keys=true`
     * to the removed member and every remaining member.
     *
     * Defaulted so existing fakes/test doubles keep compiling; the production implementation talks
     * to `POST /api/v1/groups/members/remove`.
     */
    suspend fun removeMembers(
        sessionToken: String,
        groupId: String,
        memberNxIds: List<String>
    ): Result<Unit> = Result.failure(UnsupportedOperationException("removeMembers not supported"))

    /** Voluntary leave; broadcasts `GROUP_MEMBER_LEFT` rotation triggers to remaining members. */
    suspend fun leaveGroup(
        sessionToken: String,
        groupId: String
    ): Result<Unit> = Result.failure(UnsupportedOperationException("leaveGroup not supported"))

    /** Registers the single R2 upload and starts the recipient reference counter. */
    suspend fun registerGroupMedia(
        sessionToken: String,
        groupId: String,
        objectId: String,
        sha256: String,
        mediaCategory: String? = null,
        senderDisplayName: String? = null,
        sentAt: Long = 0L
    ): Result<RemoteGroupMediaRefDto> =
        Result.failure(UnsupportedOperationException("registerGroupMedia not supported"))

    /**
     * Returns sanitized `<= 4 KB` stubs for media shared strictly before [joinedAt]. No download URL,
     * SHA-256 or CEK is present, so the client can only render an "expired" card.
     */
    suspend fun getPreJoinMediaStubs(
        sessionToken: String,
        groupId: String,
        joinedAt: Long
    ): Result<List<RemoteGroupHistoryStubDto>> =
        Result.success(emptyList())

    /**
     * Confirms a completed (and SHA-256 verified) download. Returns `deleteNow=true` when every
     * active member has downloaded, so the R2 object can be deleted immediately.
     */
    suspend fun confirmGroupMediaDownload(
        sessionToken: String,
        groupId: String,
        objectId: String
    ): Result<RemoteGroupMediaDownloadDto> =
        Result.failure(UnsupportedOperationException("confirmGroupMediaDownload not supported"))

    /**
     * Resolves the original sender plus every active member that already holds a verified vault copy,
     * so a download after the 20-day buffer expiry never depends on the sender/admin being online.
     */
    suspend fun fetchGroupMediaSeeders(
        sessionToken: String,
        groupId: String,
        objectId: String? = null,
        transferId: String? = null
    ): Result<RemoteGroupMediaSeedersDto> =
        Result.failure(UnsupportedOperationException("fetchGroupMediaSeeders not supported"))

    /** Fetches one group (with role_epoch, approval gate and pending joins) from the backend. */
    suspend fun getGroup(sessionToken: String, groupId: String): Result<RemoteGroupDto> =
        Result.failure(UnsupportedOperationException("getGroup not supported"))

    /**
     * Reports this device's delivery/read high-watermark for a group conversation. The backend keeps
     * one integer per member, so the sender can render "Delivered to X/N · Read by Y/N".
     */
    suspend fun postGroupReceipt(
        sessionToken: String,
        groupId: String,
        seq: Long,
        read: Boolean
    ): Result<RemoteGroupReceiptDto> =
        Result.failure(UnsupportedOperationException("postGroupReceipt not supported"))

    /** Rotates (revokes) the invite link; every previously shared link stops working. */
    suspend fun resetInviteToken(
        sessionToken: String,
        groupId: String,
        roleEpoch: Long
    ): Result<RemoteInviteStateDto> =
        Result.failure(UnsupportedOperationException("resetInviteToken not supported"))

    /** Toggles the "Approve New Members" gate for invite joins. */
    suspend fun setInviteApproval(
        sessionToken: String,
        groupId: String,
        approveNewMembers: Boolean,
        roleEpoch: Long
    ): Result<RemoteInviteStateDto> =
        Result.failure(UnsupportedOperationException("setInviteApproval not supported"))

    /** Admits waiting joiners; they only receive Sender Keys after this succeeds. */
    suspend fun approveJoinRequests(
        sessionToken: String,
        groupId: String,
        memberNxIds: List<String>,
        roleEpoch: Long
    ): Result<RemoteInviteStateDto> =
        Result.failure(UnsupportedOperationException("approveJoinRequests not supported"))

    /** Drops waiting joiners from the admin approval queue without admitting them. */
    suspend fun declineJoinRequests(
        sessionToken: String,
        groupId: String,
        memberNxIds: List<String>,
        roleEpoch: Long
    ): Result<RemoteInviteStateDto> =
        Result.failure(UnsupportedOperationException("declineJoinRequests not supported"))

    /** Sets the per-member posting interval (admin only). Admins are never throttled. */
    suspend fun setSlowMode(
        sessionToken: String,
        groupId: String,
        slowModeSeconds: Long,
        roleEpoch: Long
    ): Result<RemoteInviteStateDto> =
        Result.failure(UnsupportedOperationException("setSlowMode not supported"))

    /** Joins through an invite link: admitted, queued for approval, or rejected. */
    suspend fun joinGroupWithInvite(
        sessionToken: String,
        groupId: String,
        inviteToken: String
    ): Result<RemoteGroupDto> =
        Result.failure(UnsupportedOperationException("joinGroupWithInvite not supported"))

    suspend fun updatePowerSettings(
        sessionToken: String,
        groupId: String,
        topicsEnabled: Boolean? = null,
        hideServiceMessages: Boolean? = null,
        rulesText: String? = null,
        roleEpoch: Long = 0L
    ): Result<Unit> = Result.success(Unit)

    suspend fun createTopic(
        sessionToken: String,
        groupId: String,
        topicId: String,
        title: String,
        iconEmoji: String = "#"
    ): Result<Unit> = Result.success(Unit)

    suspend fun updateAdminBadge(
        sessionToken: String,
        groupId: String,
        targetNxId: String,
        customTitle: String? = null,
        remainAnonymous: Boolean? = null
    ): Result<Unit> = Result.success(Unit)

    suspend fun restrictMember(
        sessionToken: String,
        groupId: String,
        restriction: GroupMemberRestrictions,
        durationSeconds: Long
    ): Result<Unit> = Result.success(Unit)

    suspend fun respondGroupInvite(
        sessionToken: String,
        groupId: String,
        action: String // ACCEPT, DELETE, BLOCK
    ): Result<Unit> = Result.success(Unit)

    /**
     * Sets (or clears, with a blank nickname) the caller's per-group persona.
     * Never changes the global NEXA profile and never sends a phone number.
     */
    suspend fun setGroupPersona(
        sessionToken: String,
        groupId: String,
        nickname: String
    ): Result<String> = Result.failure(UnsupportedOperationException("setGroupPersona not supported"))

    /** Returns `nxId -> nickname` overrides for one group. */
    suspend fun getGroupPersonas(
        sessionToken: String,
        groupId: String
    ): Result<Map<String, String>> =
        Result.failure(UnsupportedOperationException("getGroupPersonas not supported"))
}

class GroupApiServiceImpl(
    private val baseUrl: String = ServerEndpointConfig.httpBaseUrl,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()
) : GroupApiService {

    companion object {
        private const val TAG = "GroupApiService"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        fun parseGroupJson(json: JSONObject): RemoteGroupDto {
            val membersArr = json.optJSONArray("members") ?: JSONArray()
            val members = ArrayList<RemoteGroupMemberDto>(membersArr.length())
            for (i in 0 until membersArr.length()) {
                val m = membersArr.optJSONObject(i) ?: continue
                members.add(
                    RemoteGroupMemberDto(
                        userNxId = m.optString("user_nx_id"),
                        displayName = m.optString("display_name").ifBlank { m.optString("user_nx_id") },
                        avatarUrl = m.optString("avatar_url").takeIf { it.isNotBlank() },
                        publicKeyHex = m.optString("public_key_hex"),
                        dhKeyHex = m.optString("dh_key_hex"),
                        role = m.optString("role", "MEMBER"),
                        addedByNxId = m.optString("added_by_nx_id").takeIf { it.isNotBlank() },
                        addedByName = m.optString("added_by_name").takeIf { it.isNotBlank() },
                        joinedAt = m.optLong("joined_at", System.currentTimeMillis()),
                        membershipState = m.optString("membership_state", "ACTIVE"),
                        customTitle = m.optString("custom_title").takeIf { it.isNotBlank() },
                        remainAnonymous = m.optBoolean("remain_anonymous", false)
                    )
                )
            }
            val parsedTopics = json.optJSONArray("topics")?.let { arr ->
                ArrayList<GroupTopic>(arr.length()).apply {
                    for (i in 0 until arr.length()) {
                        val t = arr.optJSONObject(i) ?: continue
                        val id = t.optString("topic_id")
                        val title = t.optString("title")
                        if (id.isNotBlank() && title.isNotBlank()) {
                            add(
                                GroupTopic(
                                    topicId = id,
                                    title = title,
                                    iconEmoji = t.optString("icon_emoji", "#").ifBlank { "#" },
                                    pinnedMessageId = t.optString("pinned_message_id").takeIf { it.isNotBlank() },
                                    createdAt = t.optLong("created_at", System.currentTimeMillis())
                                )
                            )
                        }
                    }
                }
            } ?: emptyList()
            val parsedRestrictions = json.optJSONArray("restrictions")?.let { arr ->
                ArrayList<GroupMemberRestrictions>(arr.length()).apply {
                    for (i in 0 until arr.length()) {
                        val r = arr.optJSONObject(i) ?: continue
                        val nxId = r.optString("user_nx_id")
                        if (nxId.isNotBlank()) {
                            val until = r.optLong("restricted_until", 0L).takeIf { it > 0L }
                            add(
                                GroupMemberRestrictions(
                                    userNxId = nxId,
                                    canSendText = r.optBoolean("can_send_text", true),
                                    canSendMedia = r.optBoolean("can_send_media", true),
                                    canSendLinks = r.optBoolean("can_send_links", true),
                                    canCreatePolls = r.optBoolean("can_create_polls", true),
                                    restrictedUntilEpochMs = until
                                )
                            )
                        }
                    }
                }
            } ?: emptyList()
            return RemoteGroupDto(
                groupId = json.optString("group_id"),
                title = json.optString("title", "NEXA Group"),
                description = json.optString("description"),
                avatarUrl = json.optString("avatar_url").takeIf { it.isNotBlank() },
                inviteToken = json.optString("invite_token"),
                creatorNxId = json.optString("creator_nx_id"),
                creatorName = json.optString("creator_name"),
                addedByNxId = json.optString("added_by_nx_id").takeIf { it.isNotBlank() },
                addedByName = json.optString("added_by_name").takeIf { it.isNotBlank() },
                sendPermission = json.optString("send_permission", "EVERYONE"),
                replyPermission = json.optString("reply_permission", "EVERYONE"),
                newMemberHistoryMode = json.optString("new_member_history_mode", "HIDDEN")
                    .takeIf { it.isNotBlank() } ?: "HIDDEN",
                createdAt = json.optLong("created_at", System.currentTimeMillis()),
                updatedAt = json.optLong("updated_at", System.currentTimeMillis()),
                members = members,
                roleEpoch = json.optLong("role_epoch", 0L),
                approveNewMembers = json.optBoolean("approve_new_members", false),
                slowModeSeconds = json.optLong("slow_mode_seconds", 0L),
                pendingJoins = json.optJSONArray("pending_joins")?.let { arr ->
                    ArrayList<String>(arr.length()).apply {
                        for (i in 0 until arr.length()) {
                            val id = arr.optString(i).trim()
                            if (id.isNotEmpty()) add(id)
                        }
                    }
                } ?: emptyList(),
                topicsEnabled = json.optBoolean("topics_enabled", false),
                hideServiceMessages = json.optBoolean("hide_service_messages", false),
                rulesText = json.optString("rules_text", ""),
                topics = parsedTopics,
                restrictions = parsedRestrictions
            )
        }

        fun parseInviteState(json: JSONObject): RemoteInviteStateDto {
            fun readList(key: String): List<String> {
                val arr = json.optJSONArray(key) ?: return emptyList()
                val out = ArrayList<String>(arr.length())
                for (i in 0 until arr.length()) {
                    val id = arr.optString(i).trim()
                    if (id.isNotEmpty()) out.add(id)
                }
                return out
            }
            return RemoteInviteStateDto(
                groupId = json.optString("group_id"),
                inviteToken = json.optString("invite_token").takeIf { it.isNotBlank() },
                approveNewMembers = json.optBoolean("approve_new_members", false),
                pendingJoins = readList("pending_joins"),
                approved = readList("approved"),
                roleEpoch = json.optLong("role_epoch", 0L),
                slowModeSeconds = json.optLong("slow_mode_seconds", 0L)
            )
        }
    }

    override suspend fun createGroup(
        sessionToken: String,
        groupId: String?,
        title: String,
        description: String,
        memberNxIds: List<String>,
        avatarUrl: String?
    ): Result<RemoteGroupDto> = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                if (!groupId.isNullOrBlank()) put("group_id", groupId)
                put("title", title)
                put("description", description)
                if (!avatarUrl.isNullOrBlank()) put("avatar_url", avatarUrl)
                put("member_nx_ids", JSONArray(memberNxIds))
            }
            val request = Request.Builder()
                .url("$baseUrl/api/v1/groups")
                .addHeader("Authorization", "Bearer $sessionToken")
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IOException("createGroup HTTP ${resp.code}: $body"))
                }
                Result.success(parseGroupJson(JSONObject(body)))
            }
        } catch (e: Exception) {
            Log.w(TAG, "createGroup failed: ${e.message}")
            Result.failure(e)
        }
    }

    override suspend fun getMyGroups(sessionToken: String): Result<List<RemoteGroupDto>> = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url("$baseUrl/api/v1/groups/my")
                .addHeader("Authorization", "Bearer $sessionToken")
                .get()
                .build()
            client.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IOException("getMyGroups HTTP ${resp.code}: $body"))
                }
                val arr = JSONObject(body).optJSONArray("groups") ?: JSONArray()
                val out = ArrayList<RemoteGroupDto>(arr.length())
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { out.add(parseGroupJson(it)) }
                }
                Result.success(out)
            }
        } catch (e: Exception) {
            Log.w(TAG, "getMyGroups failed: ${e.message}")
            Result.failure(e)
        }
    }

    override suspend fun addMembers(
        sessionToken: String,
        groupId: String,
        memberNxIds: List<String>
    ): Result<RemoteGroupDto> = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("group_id", groupId)
                put("member_nx_ids", JSONArray(memberNxIds))
            }
            val request = Request.Builder()
                .url("$baseUrl/api/v1/groups/members/add")
                .addHeader("Authorization", "Bearer $sessionToken")
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IOException("addMembers HTTP ${resp.code}: $body"))
                }
                Result.success(parseGroupJson(JSONObject(body)))
            }
        } catch (e: Exception) {
            Log.w(TAG, "addMembers failed: ${e.message}")
            Result.failure(e)
        }
    }

    override suspend fun updatePermissions(
        sessionToken: String,
        groupId: String,
        sendPermission: String,
        replyPermission: String,
        newMemberHistoryMode: String?
    ): Result<RemoteGroupDto> = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("group_id", groupId)
                put("send_permission", sendPermission)
                put("reply_permission", replyPermission)
                if (!newMemberHistoryMode.isNullOrBlank()) {
                    put("new_member_history_mode", newMemberHistoryMode)
                }
            }
            val request = Request.Builder()
                .url("$baseUrl/api/v1/groups/permissions")
                .addHeader("Authorization", "Bearer $sessionToken")
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IOException("updatePermissions HTTP ${resp.code}: $body"))
                }
                Result.success(parseGroupJson(JSONObject(body)))
            }
        } catch (e: Exception) {
            Log.w(TAG, "updatePermissions failed: ${e.message}")
            Result.failure(e)
        }
    }

    override suspend fun updateInfo(
        sessionToken: String,
        groupId: String,
        title: String,
        description: String,
        avatarUrl: String?
    ): Result<RemoteGroupDto> = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("group_id", groupId)
                put("title", title)
                put("description", description)
                if (!avatarUrl.isNullOrBlank()) put("avatar_url", avatarUrl)
            }
            val request = Request.Builder()
                .url("$baseUrl/api/v1/groups/info")
                .addHeader("Authorization", "Bearer $sessionToken")
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IOException("updateInfo HTTP ${resp.code}: $body"))
                }
                Result.success(parseGroupJson(JSONObject(body)))
            }
        } catch (e: Exception) {
            Log.w(TAG, "updateInfo failed: ${e.message}")
            Result.failure(e)
        }
    }

    override suspend fun setGroupPersona(
        sessionToken: String,
        groupId: String,
        nickname: String
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply { put("nickname", nickname) }
            val request = Request.Builder()
                .url("$baseUrl/api/v1/groups/${encodePathSegment(groupId)}/persona")
                .addHeader("Authorization", "Bearer $sessionToken")
                .patch(payload.toString().toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IOException("setGroupPersona HTTP ${resp.code}: $body"))
                }
                Result.success(JSONObject(body).optString("nickname"))
            }
        } catch (e: Exception) {
            Log.w(TAG, "setGroupPersona failed: ${e.message}")
            Result.failure(e)
        }
    }

    override suspend fun getGroupPersonas(
        sessionToken: String,
        groupId: String
    ): Result<Map<String, String>> = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url("$baseUrl/api/v1/groups/${encodePathSegment(groupId)}/persona")
                .addHeader("Authorization", "Bearer $sessionToken")
                .get()
                .build()
            client.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IOException("getGroupPersonas HTTP ${resp.code}: $body"))
                }
                val personas = LinkedHashMap<String, String>()
                val array = JSONObject(body).optJSONArray("personas") ?: JSONArray()
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val nxId = item.optString("user_nx_id")
                    val nickname = item.optString("nickname")
                    if (nxId.isNotBlank() && nickname.isNotBlank()) personas[nxId] = nickname
                }
                Result.success(personas)
            }
        } catch (e: Exception) {
            Log.w(TAG, "getGroupPersonas failed: ${e.message}")
            Result.failure(e)
        }
    }

    private fun encodePathSegment(value: String): String =
        java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    override suspend fun removeMembers(
        sessionToken: String,
        groupId: String,
        memberNxIds: List<String>
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("group_id", groupId)
                put("member_nx_ids", JSONArray(memberNxIds))
            }
            val request = Request.Builder()
                .url("$baseUrl/api/v1/groups/members/remove")
                .addHeader("Authorization", "Bearer $sessionToken")
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IOException("removeMembers HTTP ${resp.code}: $body"))
                }
                Result.success(Unit)
            }
        } catch (e: Exception) {
            Log.w(TAG, "removeMembers failed: ${e.message}")
            Result.failure(e)
        }
    }

    override suspend fun leaveGroup(
        sessionToken: String,
        groupId: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply { put("group_id", groupId) }
            val request = Request.Builder()
                .url("$baseUrl/api/v1/groups/members/leave")
                .addHeader("Authorization", "Bearer $sessionToken")
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IOException("leaveGroup HTTP ${resp.code}: $body"))
                }
                Result.success(Unit)
            }
        } catch (e: Exception) {
            Log.w(TAG, "leaveGroup failed: ${e.message}")
            Result.failure(e)
        }
    }

    override suspend fun registerGroupMedia(
        sessionToken: String,
        groupId: String,
        objectId: String,
        sha256: String,
        mediaCategory: String?,
        senderDisplayName: String?,
        sentAt: Long
    ): Result<RemoteGroupMediaRefDto> = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("group_id", groupId)
                put("object_id", objectId)
                put("sha256", sha256)
                if (!mediaCategory.isNullOrBlank()) put("media_category", mediaCategory)
                if (!senderDisplayName.isNullOrBlank()) put("sender_display_name", senderDisplayName)
                if (sentAt > 0L) put("sent_at", sentAt)
            }
            val request = Request.Builder()
                .url("$baseUrl/api/v1/groups/media/register")
                .addHeader("Authorization", "Bearer $sessionToken")
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IOException("registerGroupMedia HTTP ${resp.code}: $body"))
                }
                val json = JSONObject(body)
                Result.success(
                    RemoteGroupMediaRefDto(
                        objectId = json.optString("object_id", objectId),
                        groupId = json.optString("group_id", groupId),
                        sha256 = json.optString("sha256", sha256),
                        remainingDownloads = json.optInt("remaining_downloads", 0),
                        totalRecipients = json.optInt("total_recipients", 0),
                        expiresAt = json.optLong("expires_at", 0L)
                    )
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "registerGroupMedia failed: ${e.message}")
            Result.failure(e)
        }
    }

    override suspend fun confirmGroupMediaDownload(
        sessionToken: String,
        groupId: String,
        objectId: String
    ): Result<RemoteGroupMediaDownloadDto> = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("group_id", groupId)
                put("object_id", objectId)
            }
            val request = Request.Builder()
                .url("$baseUrl/api/v1/groups/media/downloaded")
                .addHeader("Authorization", "Bearer $sessionToken")
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IOException("confirmGroupMediaDownload HTTP ${resp.code}: $body"))
                }
                val json = JSONObject(body)
                Result.success(
                    RemoteGroupMediaDownloadDto(
                        objectId = json.optString("object_id", objectId),
                        remainingDownloads = json.optInt("remaining_downloads", 0),
                        deleteNow = json.optBoolean("delete_now", false),
                        expiresAt = json.optLong("expires_at", 0L)
                    )
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "confirmGroupMediaDownload failed: ${e.message}")
            Result.failure(e)
        }
    }

    override suspend fun fetchGroupMediaSeeders(
        sessionToken: String,
        groupId: String,
        objectId: String?,
        transferId: String?
    ): Result<RemoteGroupMediaSeedersDto> = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("group_id", groupId)
                if (!objectId.isNullOrBlank()) put("object_id", objectId)
                if (!transferId.isNullOrBlank()) put("transfer_id", transferId)
            }
            val request = Request.Builder()
                .url("$baseUrl/api/v1/groups/media/seeders")
                .addHeader("Authorization", "Bearer $sessionToken")
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IOException("fetchGroupMediaSeeders HTTP ${resp.code}: $body"))
                }
                val json = JSONObject(body)
                val seedersArr = json.optJSONArray("seeders") ?: JSONArray()
                val seeders = ArrayList<String>(seedersArr.length())
                for (i in 0 until seedersArr.length()) {
                    val id = seedersArr.optString(i).trim()
                    if (id.isNotEmpty()) seeders.add(id)
                }
                Result.success(
                    RemoteGroupMediaSeedersDto(
                        groupId = json.optString("group_id", groupId),
                        objectId = json.optString("object_id", objectId.orEmpty()),
                        sha256 = json.optString("sha256"),
                        senderNxId = json.optString("sender_nx_id"),
                        transferId = json.optString("transfer_id"),
                        seeders = seeders,
                        expiresAt = json.optLong("expires_at", 0L),
                        availableInBuffer = json.optBoolean("available_in_buffer", false)
                    )
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "fetchGroupMediaSeeders failed: ${e.message}")
            Result.failure(e)
        }
    }

    override suspend fun getGroup(
        sessionToken: String,
        groupId: String
    ): Result<RemoteGroupDto> = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url("$baseUrl/api/v1/groups?group_id=${java.net.URLEncoder.encode(groupId, "UTF-8")}")
                .addHeader("Authorization", "Bearer $sessionToken")
                .get()
                .build()
            client.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IOException("getGroup HTTP ${resp.code}: $body"))
                }
                Result.success(parseGroupJson(JSONObject(body)))
            }
        } catch (e: Exception) {
            Log.w(TAG, "getGroup failed: ${e.message}")
            Result.failure(e)
        }
    }

    override suspend fun postGroupReceipt(
        sessionToken: String,
        groupId: String,
        seq: Long,
        read: Boolean
    ): Result<RemoteGroupReceiptDto> = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("group_id", groupId)
                put("seq", seq)
                put("read", read)
            }
            val request = Request.Builder()
                .url("$baseUrl/api/v1/groups/receipts")
                .addHeader("Authorization", "Bearer $sessionToken")
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IOException("postGroupReceipt HTTP ${resp.code}: $body"))
                }
                val json = JSONObject(body)
                Result.success(
                    RemoteGroupReceiptDto(
                        groupId = json.optString("group_id", groupId),
                        seq = json.optLong("seq", seq),
                        delivered = json.optInt("delivered", 0),
                        readCount = json.optInt("read_count", 0),
                        totalMembers = json.optInt("total_members", 0),
                        roleEpoch = json.optLong("role_epoch", 0L)
                    )
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "postGroupReceipt failed: ${e.message}")
            Result.failure(e)
        }
    }

    override suspend fun resetInviteToken(
        sessionToken: String,
        groupId: String,
        roleEpoch: Long
    ): Result<RemoteInviteStateDto> = withContext(Dispatchers.IO) {
        postInviteState(sessionToken, "/api/v1/groups/invite/reset", buildJson {
            put("group_id", groupId)
            if (roleEpoch > 0L) put("role_epoch", roleEpoch)
        })
    }

    override suspend fun setInviteApproval(
        sessionToken: String,
        groupId: String,
        approveNewMembers: Boolean,
        roleEpoch: Long
    ): Result<RemoteInviteStateDto> = withContext(Dispatchers.IO) {
        postInviteState(sessionToken, "/api/v1/groups/invite/settings", buildJson {
            put("group_id", groupId)
            put("approve_new_members", approveNewMembers)
            if (roleEpoch > 0L) put("role_epoch", roleEpoch)
        })
    }

    override suspend fun approveJoinRequests(
        sessionToken: String,
        groupId: String,
        memberNxIds: List<String>,
        roleEpoch: Long
    ): Result<RemoteInviteStateDto> = withContext(Dispatchers.IO) {
        postInviteState(sessionToken, "/api/v1/groups/invite/approve", buildJson {
            put("group_id", groupId)
            put("member_nx_ids", JSONArray(memberNxIds))
            if (roleEpoch > 0L) put("role_epoch", roleEpoch)
        })
    }

    override suspend fun declineJoinRequests(
        sessionToken: String,
        groupId: String,
        memberNxIds: List<String>,
        roleEpoch: Long
    ): Result<RemoteInviteStateDto> = withContext(Dispatchers.IO) {
        postInviteState(sessionToken, "/api/v1/groups/invite/decline", buildJson {
            put("group_id", groupId)
            put("member_nx_ids", JSONArray(memberNxIds))
            if (roleEpoch > 0L) put("role_epoch", roleEpoch)
        })
    }

    override suspend fun setSlowMode(
        sessionToken: String,
        groupId: String,
        slowModeSeconds: Long,
        roleEpoch: Long
    ): Result<RemoteInviteStateDto> = withContext(Dispatchers.IO) {
        postInviteState(sessionToken, "/api/v1/groups/slow-mode", buildJson {
            put("group_id", groupId)
            put("slow_mode_seconds", slowModeSeconds)
            if (roleEpoch > 0L) put("role_epoch", roleEpoch)
        })
    }

    override suspend fun joinGroupWithInvite(
        sessionToken: String,
        groupId: String,
        inviteToken: String
    ): Result<RemoteGroupDto> = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("group_id", groupId)
                put("invite_token", inviteToken)
            }
            val request = Request.Builder()
                .url("$baseUrl/api/v1/groups/join")
                .addHeader("Authorization", "Bearer $sessionToken")
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IOException("joinGroup HTTP ${resp.code}: $body"))
                }
                val json = JSONObject(body)
                // PENDING_APPROVAL has no group payload: the caller is not a member yet.
                val groupJson = json.optJSONObject("group")
                    ?: return@withContext Result.failure(IOException("join_pending_approval"))
                Result.success(parseGroupJson(groupJson))
            }
        } catch (e: Exception) {
            Log.w(TAG, "joinGroup failed: ${e.message}")
            Result.failure(e)
        }
    }

    private fun buildJson(block: JSONObject.() -> Unit): JSONObject = JSONObject().apply(block)

    private fun postInviteState(
        sessionToken: String,
        path: String,
        payload: JSONObject
    ): Result<RemoteInviteStateDto> {
        return try {
            val request = Request.Builder()
                .url("$baseUrl$path")
                .addHeader("Authorization", "Bearer $sessionToken")
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    Result.failure(IOException("inviteGovernance HTTP ${resp.code}: $body"))
                } else {
                    Result.success(parseInviteState(JSONObject(body)))
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "inviteGovernance failed: ${e.message}")
            Result.failure(e)
        }
    }

    override suspend fun getPreJoinMediaStubs(
        sessionToken: String,
        groupId: String,
        joinedAt: Long
    ): Result<List<RemoteGroupHistoryStubDto>> = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("group_id", groupId)
                put("joined_at", joinedAt)
            }
            val request = Request.Builder()
                .url("$baseUrl/api/v1/groups/history/stubs")
                .addHeader("Authorization", "Bearer $sessionToken")
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IOException("getPreJoinMediaStubs HTTP ${resp.code}: $body"))
                }
                val json = JSONObject(body)
                val arr = json.optJSONArray("stubs") ?: JSONArray()
                val stubs = ArrayList<RemoteGroupHistoryStubDto>(arr.length())
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val category = item.optString("media_category")
                    if (category.isBlank()) continue
                    stubs.add(
                        RemoteGroupHistoryStubDto(
                            stubId = item.optString("stub_id"),
                            groupId = item.optString("group_id", groupId),
                            mediaCategory = category,
                            senderDisplayName = item.optString("sender_display_name", "Group member"),
                            sentAt = item.optLong("sent_at", 0L)
                        )
                    )
                }
                Result.success(stubs)
            }
        } catch (e: Exception) {
            Log.w(TAG, "getPreJoinMediaStubs failed: ${e.message}")
            Result.failure(e)
        }
    }

    override suspend fun updatePowerSettings(
        sessionToken: String,
        groupId: String,
        topicsEnabled: Boolean?,
        hideServiceMessages: Boolean?,
        rulesText: String?,
        roleEpoch: Long
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("group_id", groupId)
            if (topicsEnabled != null) put("topics_enabled", topicsEnabled)
            if (hideServiceMessages != null) put("hide_service_messages", hideServiceMessages)
            if (rulesText != null) put("rules_text", rulesText)
            if (roleEpoch > 0L) put("role_epoch", roleEpoch)
        }
        postPowerMutation(sessionToken, "/api/v1/groups/power/settings", payload)
    }

    override suspend fun createTopic(
        sessionToken: String,
        groupId: String,
        topicId: String,
        title: String,
        iconEmoji: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("group_id", groupId)
            put("topic_id", topicId)
            put("title", title)
            put("icon_emoji", iconEmoji)
        }
        postPowerMutation(sessionToken, "/api/v1/groups/topics/create", payload)
    }

    override suspend fun updateAdminBadge(
        sessionToken: String,
        groupId: String,
        targetNxId: String,
        customTitle: String?,
        remainAnonymous: Boolean?
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("group_id", groupId)
            put("target_nx_id", targetNxId)
            if (customTitle != null) put("custom_title", customTitle)
            if (remainAnonymous != null) put("remain_anonymous", remainAnonymous)
        }
        postPowerMutation(sessionToken, "/api/v1/groups/admin/badge", payload)
    }

    override suspend fun restrictMember(
        sessionToken: String,
        groupId: String,
        restriction: GroupMemberRestrictions,
        durationSeconds: Long
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("group_id", groupId)
            put("target_nx_id", restriction.userNxId)
            put("can_send_text", restriction.canSendText)
            put("can_send_media", restriction.canSendMedia)
            put("can_send_links", restriction.canSendLinks)
            put("can_create_polls", restriction.canCreatePolls)
            put("duration_seconds", durationSeconds)
        }
        postPowerMutation(sessionToken, "/api/v1/groups/members/restrict", payload)
    }

    override suspend fun respondGroupInvite(
        sessionToken: String,
        groupId: String,
        action: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("group_id", groupId)
            put("action", action)
        }
        postPowerMutation(sessionToken, "/api/v1/groups/invites/respond", payload)
    }

    private fun postPowerMutation(
        sessionToken: String,
        path: String,
        payload: JSONObject
    ): Result<Unit> {
        return try {
            val request = Request.Builder()
                .url("$baseUrl$path")
                .addHeader("Authorization", "Bearer $sessionToken")
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    Result.failure(IOException("powerMutation HTTP ${resp.code}: $body"))
                } else {
                    Result.success(Unit)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "powerMutation($path) failed: ${e.message}")
            Result.failure(e)
        }
    }
}
