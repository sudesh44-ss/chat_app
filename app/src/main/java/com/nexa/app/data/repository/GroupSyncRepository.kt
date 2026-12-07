package com.nexa.app.data.repository

import android.util.Log
import com.nexa.app.core.group.GroupConfig
import com.nexa.app.core.group.power.GroupMemberRestrictions
import com.nexa.app.core.group.power.GroupPowerStore
import com.nexa.app.core.group.power.GroupTopic
import com.nexa.app.core.group.power.RestrictionDuration
import com.nexa.app.core.group.privacy.GroupInviteRequestStore
import com.nexa.app.core.group.privacy.PendingGroupInvite
import com.nexa.app.core.security.SafetyNumberEngine
import com.nexa.app.core.group.GroupHistoryPrivacyManager
import com.nexa.app.core.group.GroupMediaCategory
import com.nexa.app.core.group.GroupMembershipCryptoCoordinator
import com.nexa.app.core.group.GroupMembershipEvent
import com.nexa.app.core.group.GroupNewMemberHistoryPolicy
import com.nexa.app.core.group.NewMemberHistoryMode
import com.nexa.app.core.security.SecureStorage
import com.nexa.app.data.local.dao.ChatDao
import com.nexa.app.data.local.dao.ChatMemberDao
import com.nexa.app.data.local.dao.ContactDao
import com.nexa.app.data.local.dao.MessageDao
import com.nexa.app.data.local.dao.UserDao
import com.nexa.app.data.local.entity.ActivitySubType
import com.nexa.app.data.local.entity.ChatEntity
import com.nexa.app.data.local.entity.ChatMemberEntity
import com.nexa.app.data.local.entity.ContactEntity
import com.nexa.app.data.local.entity.ContactStatus
import com.nexa.app.data.local.entity.MessageEntity
import com.nexa.app.data.remote.api.GroupApiService
import com.nexa.app.data.remote.api.GroupApiServiceImpl
import com.nexa.app.data.remote.api.RemoteGroupDto
import com.nexa.app.domain.model.MessageStatus
import com.nexa.app.domain.model.TransportType
import com.nexa.app.domain.repository.ActivityNotificationRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.UUID

/**
 * End-to-End Group Creation, Membership Sync, Attribution & Permission Coordinator.
 * Synchronizes groups across the Go backend (`POST /api/v1/groups`, `GET /api/v1/groups/my`),
 * real-time WebSocket push events (`GROUP_CREATED`, `ADDED_TO_GROUP`, `GROUP_UPDATED`),
 * local Room `chats` & `chat_members` tables, and `ActivityNotificationRepository`.
 */
class GroupSyncRepository(
    private val groupApiService: GroupApiService,
    private val chatDao: ChatDao,
    private val chatMemberDao: ChatMemberDao,
    private val contactDao: ContactDao,
    private val userDao: UserDao,
    private val messageDao: MessageDao,
    private val secureStorage: SecureStorage,
    private val activityNotificationRepository: ActivityNotificationRepository? = null,
    private val groupPowerStore: GroupPowerStore? = null,
    private val groupInviteRequestStore: GroupInviteRequestStore? = null,
    private val context: android.content.Context? = null
) {
    companion object {
        private const val TAG = "GroupSyncRepo"
    }

    suspend fun createGroup(
        groupName: String,
        groupAbout: String,
        memberNxIds: List<String>,
        avatarUrl: String? = null
    ): Result<RemoteGroupDto> = withContext(Dispatchers.IO) {
        val myProfile = userDao.getLocalProfile()
        val myNxId = secureStorage.getActiveNxId() ?: myProfile?.nxId ?: "NX-DEV-USER"
        val myName = myProfile?.fullName?.takeIf { it.isNotBlank() } ?: myNxId
        val desiredGroupId = "GRP-" + UUID.randomUUID().toString().replace("-", "").take(12).uppercase()
        val cleanAbout = groupAbout.ifBlank { "NEXA Encrypted Group" }
        val now = System.currentTimeMillis()

        val token = secureStorage.getSessionToken()
        val remoteDto = if (!token.isNullOrBlank()) {
            val remoteRes = groupApiService.createGroup(
                sessionToken = token,
                groupId = desiredGroupId,
                title = groupName.trim(),
                description = cleanAbout,
                memberNxIds = memberNxIds,
                avatarUrl = avatarUrl
            )
            remoteRes.getOrElse { err ->
                Log.w(TAG, "Remote createGroup degraded to local persistence: ${err.message}")
                null
            }
        } else {
            null
        }

        val effectiveGroup = remoteDto ?: RemoteGroupDto(
            groupId = desiredGroupId,
            title = groupName.trim(),
            description = cleanAbout,
            avatarUrl = avatarUrl,
            inviteToken = "nexa.me/join/$desiredGroupId",
            creatorNxId = myNxId,
            creatorName = myName,
            addedByNxId = myNxId,
            addedByName = myName,
            sendPermission = GroupConfig.PERMISSION_EVERYONE,
            replyPermission = GroupConfig.PERMISSION_EVERYONE,
            newMemberHistoryMode = GroupConfig.HISTORY_HIDDEN,
            createdAt = now,
            updatedAt = now,
            members = buildList {
                add(
                    com.nexa.app.data.remote.api.RemoteGroupMemberDto(
                        userNxId = myNxId,
                        displayName = myName,
                        role = GroupConfig.ROLE_ADMIN,
                        addedByNxId = myNxId,
                        addedByName = myName,
                        joinedAt = now,
                        membershipState = GroupConfig.STATE_ACTIVE
                    )
                )
                for (mId in memberNxIds.distinct()) {
                    if (mId != myNxId) {
                        add(
                            com.nexa.app.data.remote.api.RemoteGroupMemberDto(
                                userNxId = mId,
                                displayName = mId,
                                role = GroupConfig.ROLE_MEMBER,
                                addedByNxId = myNxId,
                                addedByName = myName,
                                joinedAt = now,
                                membershipState = GroupConfig.STATE_ACTIVE
                            )
                        )
                    }
                }
            }
        )

        persistSyncedGroup(effectiveGroup, myNxId, emitAddedNotification = false)

        val introMsg = MessageEntity(
            packetId = "msg_init_" + UUID.randomUUID().toString().take(8),
            conversationId = effectiveGroup.groupId,
            senderNxId = myNxId,
            recipientNxId = effectiveGroup.groupId,
            plainTextContent = "$myName created group \"${effectiveGroup.title}\"",
            status = MessageStatus.DELIVERED.name,
            timestamp = effectiveGroup.createdAt,
            isOutgoing = true,
            transportType = TransportType.INTERNET.name,
            messageType = "SYSTEM"
        )
        messageDao.insertMessageIfNotExists(introMsg)
        Result.success(effectiveGroup)
    }

    suspend fun syncMyGroupsFromBackend(): Int = withContext(Dispatchers.IO) {
        val token = secureStorage.getSessionToken()
        if (token.isNullOrBlank()) return@withContext 0
        val myNxId = secureStorage.getActiveNxId() ?: userDao.getLocalProfile()?.nxId.orEmpty()
        val remoteList = groupApiService.getMyGroups(token).getOrElse { return@withContext 0 }
        var synced = 0
        for (group in remoteList) {
            val isNew = chatDao.getChatById(group.groupId) == null
            persistSyncedGroup(
                group = group,
                myNxId = myNxId,
                emitAddedNotification = isNew && group.creatorNxId != myNxId
            )
            synced++
        }
        synced
    }

    suspend fun handleRealtimeEvent(eventType: String, payloadJson: String): Boolean = withContext(Dispatchers.IO) {
        val isMembershipEvent = eventType == "GROUP_MEMBER_REMOVED" ||
            eventType == "GROUP_MEMBER_LEFT" ||
            eventType == "GROUP_LEFT"
        val isRosterEvent = eventType == "GROUP_MEMBERS_APPROVED" || eventType == "GROUP_ROLE_CHANGED"
        if (eventType == "GROUP_PERSONA_UPDATED") {
            val json = runCatching { JSONObject(payloadJson) }.getOrNull() ?: return@withContext false
            val gid = json.optString("group_id").ifBlank { json.optString("groupId") }
            val nxId = json.optString("user_nx_id").ifBlank { json.optString("userNxId") }
            val nickname = json.optString("nickname")
            if (gid.isBlank() || nxId.isBlank()) return@withContext false
            runCatching {
                val app = (context as? com.nexa.app.NexaApplication) ?: com.nexa.app.NexaApplication.instance
                com.nexa.app.core.group.nexa.GroupPersonaPolicy.setOverride(
                    overrides = app.groupPersonaOverrides,
                    groupId = gid,
                    nxId = nxId,
                    rawNickname = nickname
                )
            }
            return@withContext true
        }
        if (eventType == "GROUP_INVITE_REQUEST") {
            val json = runCatching { JSONObject(payloadJson) }.getOrNull() ?: return@withContext false
            val gid = json.optString("group_id").ifBlank { json.optString("groupId") }
            if (gid.isBlank()) return@withContext false
            val mutualList = mutableListOf<String>()
            val mutualArr = json.optJSONArray("mutual_contacts")
            if (mutualArr != null) {
                for (i in 0 until mutualArr.length()) {
                    val m = mutualArr.optString(i).trim()
                    if (m.isNotEmpty()) mutualList.add(m)
                }
            }
            val addedBy = json.optString("added_by_nx_id").ifBlank { json.optString("inviter_nx_id") }
            val addedByName = json.optString("added_by_name")
                .ifBlank { json.optString("inviter_name") }
                .ifBlank { addedBy }
            groupInviteRequestStore?.enqueueInvite(
                PendingGroupInvite(
                    groupId = gid,
                    groupTitle = json.optString("group_title").ifBlank { json.optString("title").ifBlank { "Encrypted Group" } },
                    description = json.optString("description"),
                    memberCount = json.optInt("member_count", 1).coerceAtLeast(1),
                    addedByNxId = addedBy,
                    addedByName = addedByName,
                    mutualContactNames = mutualList
                )
            )
            return@withContext true
        }
        if (eventType != "GROUP_CREATED" && eventType != "ADDED_TO_GROUP" && eventType != "GROUP_UPDATED" &&
            !isMembershipEvent && !isRosterEvent
        ) {
            return@withContext false
        }
        val json = runCatching { JSONObject(payloadJson) }.getOrNull() ?: return@withContext false
        val myNxId = secureStorage.getActiveNxId() ?: userDao.getLocalProfile()?.nxId.orEmpty()

        if (isRosterEvent) {
            return@withContext handleRosterEvent(eventType, json)
        }
        if (isMembershipEvent) {
            return@withContext handleMembershipEvent(eventType, json, myNxId)
        }

        val dto = GroupApiServiceImpl.parseGroupJson(json)
        if (dto.groupId.isBlank()) return@withContext false

        val isNewLocal = chatDao.getChatById(dto.groupId) == null
        val shouldNotify = (eventType == "ADDED_TO_GROUP" || eventType == "GROUP_CREATED") &&
            isNewLocal && dto.creatorNxId != myNxId

        persistSyncedGroup(dto, myNxId, emitAddedNotification = shouldNotify)
        true
    }

    /**
     * Join / promote system pills: approved joiners become ACTIVE members with a "joined" pill and
     * a role change leaves "X is now an admin" / "X is no longer an admin".
     */
    private suspend fun handleRosterEvent(eventType: String, json: JSONObject): Boolean {
        val groupId = json.optString("group_id").ifBlank { json.optString("groupId") }
        if (groupId.isBlank()) return false
        val now = System.currentTimeMillis()

        if (eventType == "GROUP_MEMBERS_APPROVED") {
            val ids = json.optJSONArray("member_nx_ids") ?: return false
            var changed = false
            for (i in 0 until ids.length()) {
                val nxId = ids.optString(i).trim()
                if (nxId.isEmpty()) continue
                chatMemberDao.upsertMember(
                    ChatMemberEntity(
                        chatId = groupId,
                        userNxId = nxId,
                        role = GroupConfig.ROLE_MEMBER,
                        joinedAt = now,
                        membershipState = GroupConfig.STATE_ACTIVE
                    )
                )
                val name = runCatching { contactDao.getContact(nxId) }.getOrNull()
                    ?.effectiveDisplayName?.takeIf { it.isNotBlank() } ?: nxId
                insertMembershipPill(groupId, "$nxId-APPROVED", "$name joined the group")
                changed = true
            }
            return changed
        }

        // GROUP_ROLE_CHANGED
        val nxId = json.optString("member_nx_id").ifBlank { json.optString("memberNxId") }
        if (nxId.isBlank()) return false
        val role = json.optString("role", GroupConfig.ROLE_MEMBER)
        chatMemberDao.updateMemberRole(groupId, nxId, role)
        val name = runCatching { contactDao.getContact(nxId) }.getOrNull()
            ?.effectiveDisplayName?.takeIf { it.isNotBlank() } ?: nxId
        insertMembershipPill(
            groupId,
            "$nxId-ROLE-$role",
            if (role == GroupConfig.ROLE_ADMIN) "$name is now an admin" else "$name is no longer an admin"
        )
        return true
    }

    /**
     * Applies a realtime membership change locally, then rotates the local sender key so the
     * departed member can never decrypt anything sent afterwards (forward secrecy).
     *
     * Two backend payload shapes are tolerated:
     *  - a full group record (contains `members`) for remaining members, and
     *  - a compact event (`group_id`, `member_nx_id`, `membership_state`).
     */
    private suspend fun handleMembershipEvent(
        eventType: String,
        json: JSONObject,
        myNxId: String
    ): Boolean {
        val groupId = json.optString("group_id").ifBlank { json.optString("groupId") }
        if (groupId.isBlank()) return false

        if (eventType == "GROUP_LEFT") {
            // The backend confirmed our leave: mark it locally and wipe our group key material.
            chatMemberDao.updateMembershipState(
                chatId = groupId,
                userNxId = myNxId,
                state = GroupConfig.STATE_LEFT,
                leftAt = System.currentTimeMillis()
            )
            GroupMembershipCryptoCoordinator.getInstance().forgetGroup(groupId)
            return true
        }

        val memberNxId = json.optString("member_nx_id").ifBlank { json.optString("memberNxId") }
        val hasRoster = json.has("members")

        if (hasRoster) {
            // Full roster view: upsert every member (including their updated membership state).
            val dto = GroupApiServiceImpl.parseGroupJson(json)
            if (dto.groupId.isNotBlank()) {
                persistSyncedGroup(dto, myNxId, emitAddedNotification = false)
            }
        }

        if (memberNxId.isNotBlank() && memberNxId != myNxId) {
            chatMemberDao.updateMembershipState(
                chatId = groupId,
                userNxId = memberNxId,
                state = if (eventType == "GROUP_MEMBER_REMOVED") GroupConfig.STATE_REMOVED else GroupConfig.STATE_LEFT,
                leftAt = System.currentTimeMillis()
            )
            val displayName = runCatching { contactDao.getContact(memberNxId) }.getOrNull()
                ?.effectiveDisplayName?.takeIf { it.isNotBlank() } ?: memberNxId
            insertMembershipPill(
                groupId = groupId,
                eventKey = "$memberNxId-$eventType",
                text = if (eventType == "GROUP_MEMBER_REMOVED") {
                    "$displayName was removed from the group"
                } else {
                    "$displayName left the group"
                }
            )
        }

        // If we ourselves were removed, stop sending/decrypting immediately.
        if (memberNxId.isNotBlank() && memberNxId == myNxId) {
            GroupMembershipCryptoCoordinator.getInstance().forgetGroup(groupId)
            return true
        }

        rotateSenderKeyAfterMembershipChange(
            groupId = groupId,
            myNxId = myNxId,
            event = if (eventType == "GROUP_MEMBER_REMOVED") {
                GroupMembershipEvent.MEMBER_REMOVED
            } else {
                GroupMembershipEvent.MEMBER_LEFT
            },
            departedNxId = memberNxId.takeIf { it.isNotBlank() }
        )
        return true
    }

    /**
     * Rotates the local sender key against the *current* active roster. Safe to call even when the
     * backend portion of an operation failed: local forward secrecy must never depend on network
     * availability. The fresh distribution is delivered pairwise on the next group send.
     */
    suspend fun rotateSenderKeyAfterMembershipChange(
        groupId: String,
        myNxId: String,
        event: GroupMembershipEvent,
        departedNxId: String? = null
    ): Long? {
        val activeMembers = chatMemberDao.getActiveMembers(groupId).map { it.userNxId }
        if (activeMembers.isEmpty() && myNxId.isBlank()) return null
        val roster = (activeMembers + myNxId).filter { it.isNotBlank() }.distinct()
        return runCatching {
            val outcome = GroupMembershipCryptoCoordinator.getInstance().rotateForMembershipChange(
                groupId = groupId,
                myNxId = myNxId,
                activeMemberNxIds = roster,
                event = event,
                departedNxId = departedNxId?.takeIf { it.isNotBlank() && it != myNxId }
            )
            Log.d(
                TAG,
                "Rotated sender key for $groupId after $event -> epoch ${outcome.newEpoch}, " +
                    "recipients=${outcome.recipientNxIds.size}, excluded=${outcome.excludedNxIds}"
            )
            outcome.newEpoch
        }.getOrElse {
            Log.w(TAG, "Sender-key rotation failed for $groupId after $event: ${it.message}")
            null
        }
    }

    suspend fun removeMembersRemoteAndLocal(
        groupId: String,
        memberNxIds: List<String>
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val cleanIds = memberNxIds.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (cleanIds.isEmpty()) return@withContext Result.success(Unit)

        val myProfile = userDao.getLocalProfile()
        val myNxId = secureStorage.getActiveNxId() ?: myProfile?.nxId.orEmpty()
        val token = secureStorage.getSessionToken()

        val remoteResult = if (!token.isNullOrBlank()) {
            runCatching { groupApiService.removeMembers(token, groupId, cleanIds) }.getOrNull()
        } else {
            null
        }

        // Local state is authoritative even if the backend call degraded: mark the members removed
        // and rotate immediately so their old keys cannot read new messages.
        val now = System.currentTimeMillis()
        for (id in cleanIds) {
            if (id == myNxId) continue
            chatMemberDao.updateMembershipState(
                chatId = groupId,
                userNxId = id,
                state = GroupConfig.STATE_REMOVED,
                leftAt = now
            )
        }
        rotateSenderKeyAfterMembershipChange(
            groupId = groupId,
            myNxId = myNxId,
            event = GroupMembershipEvent.MEMBER_REMOVED,
            departedNxId = cleanIds.firstOrNull()
        )

        val failure = remoteResult?.exceptionOrNull()
        if (failure != null) {
            Log.w(TAG, "removeMembers remote degraded for $groupId: ${failure.message}")
        }
        Result.success(Unit)
    }

    suspend fun leaveGroupRemoteAndLocal(groupId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val myProfile = userDao.getLocalProfile()
        val myNxId = secureStorage.getActiveNxId() ?: myProfile?.nxId.orEmpty()
        val token = secureStorage.getSessionToken()

        val remoteResult = if (!token.isNullOrBlank()) {
            runCatching { groupApiService.leaveGroup(token, groupId) }.getOrNull()
        } else {
            null
        }

        chatMemberDao.updateMembershipState(
            chatId = groupId,
            userNxId = myNxId,
            state = GroupConfig.STATE_LEFT,
            leftAt = System.currentTimeMillis()
        )
        // Wipe every sender chain for this group: we must not be able to send or decrypt after leaving.
        GroupMembershipCryptoCoordinator.getInstance().forgetGroup(groupId)

        remoteResult?.exceptionOrNull()?.let {
            Log.w(TAG, "leaveGroup remote degraded for $groupId: ${it.message}")
        }
        Result.success(Unit)
    }

    suspend fun registerGroupMediaRemote(
        groupId: String,
        objectId: String,
        sha256: String,
        mediaCategory: GroupMediaCategory? = null,
        senderDisplayName: String? = null,
        sentAt: Long = 0L
    ): Result<com.nexa.app.data.remote.api.RemoteGroupMediaRefDto?> = withContext(Dispatchers.IO) {
        val token = secureStorage.getSessionToken()
        if (token.isNullOrBlank()) return@withContext Result.success(null)
        // Supplying the coarse category makes the backend record a sanitized history descriptor so
        // members who join later see an "expired" stub instead of a file or key.
        val result = groupApiService.registerGroupMedia(
            token,
            groupId,
            objectId,
            sha256,
            mediaCategory?.wireName,
            senderDisplayName,
            sentAt
        )
        Result.success(result.getOrNull())
    }

    /**
     * Who can serve a group attachment right now (sender + members who already downloaded).
     * Used when the R2 buffer expired so the pull does not depend on the original sender being online.
     */
    suspend fun resolveGroupMediaSeeders(
        groupId: String,
        objectId: String? = null,
        transferId: String? = null
    ): Result<com.nexa.app.data.remote.api.RemoteGroupMediaSeedersDto?> = withContext(Dispatchers.IO) {
        val token = secureStorage.getSessionToken()
        if (token.isNullOrBlank()) return@withContext Result.success(null)
        val result = groupApiService.fetchGroupMediaSeeders(token, groupId, objectId, transferId)
        result.exceptionOrNull()?.let { Log.w(TAG, "resolveGroupMediaSeeders degraded for $groupId: ${it.message}") }
        Result.success(result.getOrNull())
    }

    suspend fun confirmGroupMediaDownloadRemote(
        groupId: String,
        objectId: String
    ): Result<com.nexa.app.data.remote.api.RemoteGroupMediaDownloadDto?> = withContext(Dispatchers.IO) {
        val token = secureStorage.getSessionToken()
        if (token.isNullOrBlank()) return@withContext Result.success(null)
        val result = groupApiService.confirmGroupMediaDownload(token, groupId, objectId)
        Result.success(result.getOrNull())
    }

    suspend fun addMembersRemoteAndLocal(groupId: String, memberNxIds: List<String>): Result<RemoteGroupDto?> =
        withContext(Dispatchers.IO) {
            val myProfile = userDao.getLocalProfile()
            val myNxId = secureStorage.getActiveNxId() ?: myProfile?.nxId.orEmpty()
            val token = secureStorage.getSessionToken()
            val remote = if (!token.isNullOrBlank()) {
                groupApiService.addMembers(token, groupId, memberNxIds).getOrNull()
            } else {
                null
            }
            if (remote != null) {
                persistSyncedGroup(remote, myNxId, emitAddedNotification = false)
            } else {
                val now = System.currentTimeMillis()
                for (id in memberNxIds) {
                    chatMemberDao.upsertMember(
                        ChatMemberEntity(
                            chatId = groupId,
                            userNxId = id.trim(),
                            role = GroupConfig.ROLE_MEMBER,
                            joinedAt = now,
                            membershipState = GroupConfig.STATE_ACTIVE
                        )
                    )
                }
            }
            Result.success(remote)
        }

    suspend fun setPowerSettingsRemoteAndLocal(
        groupId: String,
        topicsEnabled: Boolean? = null,
        hideServiceMessages: Boolean? = null,
        rulesText: String? = null,
        roleEpoch: Long = 0L
    ): Result<Unit> = withContext(Dispatchers.IO) {
        topicsEnabled?.let { groupPowerStore?.setTopicsEnabled(groupId, it) }
        hideServiceMessages?.let { groupPowerStore?.setHideServiceMessages(groupId, it) }
        rulesText?.let { groupPowerStore?.setRulesText(groupId, it) }
        val token = secureStorage.getSessionToken()
        if (!token.isNullOrBlank()) {
            groupApiService.updatePowerSettings(
                token,
                groupId,
                topicsEnabled,
                hideServiceMessages,
                rulesText,
                roleEpoch
            )
        }
        Result.success(Unit)
    }

    suspend fun createTopicRemoteAndLocal(
        groupId: String,
        title: String,
        iconEmoji: String = "#"
    ): Result<GroupTopic?> = withContext(Dispatchers.IO) {
        val created = groupPowerStore?.createTopic(groupId, title, iconEmoji)
        val token = secureStorage.getSessionToken()
        if (!token.isNullOrBlank() && created != null) {
            groupApiService.createTopic(token, groupId, created.topicId, created.title, created.iconEmoji)
        }
        Result.success(created)
    }

    suspend fun updateAdminBadgeRemoteAndLocal(
        groupId: String,
        targetNxId: String,
        customTitle: String? = null,
        remainAnonymous: Boolean? = null
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (customTitle != null) groupPowerStore?.setCustomAdminTitle(groupId, targetNxId, customTitle)
        if (remainAnonymous != null) groupPowerStore?.setRemainAnonymous(groupId, targetNxId, remainAnonymous)
        val token = secureStorage.getSessionToken()
        if (!token.isNullOrBlank()) {
            groupApiService.updateAdminBadge(token, groupId, targetNxId, customTitle, remainAnonymous)
        }
        Result.success(Unit)
    }

    suspend fun restrictMemberRemoteAndLocal(
        groupId: String,
        targetNxId: String,
        canSendText: Boolean,
        canSendMedia: Boolean,
        canSendLinks: Boolean,
        canCreatePolls: Boolean,
        duration: RestrictionDuration
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val untilMs = duration.durationMs?.let { System.currentTimeMillis() + it }
        val restriction = GroupMemberRestrictions(
            userNxId = targetNxId,
            canSendText = canSendText,
            canSendMedia = canSendMedia,
            canSendLinks = canSendLinks,
            canCreatePolls = canCreatePolls,
            restrictedUntilEpochMs = untilMs
        )
        groupPowerStore?.restrictMember(groupId, restriction)
        val token = secureStorage.getSessionToken()
        if (!token.isNullOrBlank()) {
            val durSec = (duration.durationMs ?: 0L) / 1000L
            groupApiService.restrictMember(token, groupId, restriction, durSec)
        }
        Result.success(Unit)
    }

    suspend fun updatePermissionsRemoteAndLocal(
        groupId: String,
        sendPerm: String,
        replyPerm: String,
        newMemberHistoryMode: String? = null
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val normalizedMode = newMemberHistoryMode?.let {
            NewMemberHistoryMode.fromWire(it).wireName
        }
        val chat = chatDao.getChatById(groupId) ?: chatDao.getChatByParticipant(groupId)
        if (chat != null) {
            chatDao.upsertChat(
                chat.copy(
                    sendPermission = sendPerm,
                    replyPermission = replyPerm,
                    newMemberHistoryMode = normalizedMode ?: chat.newMemberHistoryMode,
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
        val token = secureStorage.getSessionToken()
        if (!token.isNullOrBlank()) {
            groupApiService.updatePermissions(
                token,
                groupId,
                sendPerm,
                replyPerm,
                normalizedMode
            )
        }
        Result.success(Unit)
    }

    suspend fun updateInfoRemoteAndLocal(
        groupId: String,
        newTitle: String,
        newAbout: String,
        newAvatarUrl: String? = null
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val chat = chatDao.getChatById(groupId) ?: chatDao.getChatByParticipant(groupId)
        if (chat != null) {
            chatDao.upsertChat(
                chat.copy(
                    participantName = newTitle.trim(),
                    title = newTitle.trim(),
                    about = newAbout.trim(),
                    avatarUrl = newAvatarUrl ?: chat.avatarUrl,
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
        val token = secureStorage.getSessionToken()
        if (!token.isNullOrBlank()) {
            groupApiService.updateInfo(token, groupId, newTitle.trim(), newAbout.trim(), newAvatarUrl)
        }
        Result.success(Unit)
    }

    /**
     * Reports this device's delivery/read high-watermark for a group conversation. The backend keeps
     * one integer per member, so the sender's "Delivered to X/N · Read by Y/N" can be populated
     * without one row per message per recipient.
     */
    suspend fun reportGroupReceipt(
        groupId: String,
        seq: Long,
        read: Boolean
    ): com.nexa.app.data.remote.api.RemoteGroupReceiptDto? = withContext(Dispatchers.IO) {
        if (groupId.isBlank() || seq <= 0L) return@withContext null
        val token = secureStorage.getSessionToken()
        if (token.isNullOrBlank()) return@withContext null
        val result = groupApiService.postGroupReceipt(token, groupId, seq, read)
        result.exceptionOrNull()?.let { Log.w(TAG, "reportGroupReceipt degraded for $groupId: ${it.message}") }
        result.getOrNull()
    }

    /** Fetches the live group record, including role_epoch, the approval gate and pending joins. */
    suspend fun fetchGroupRemote(groupId: String): RemoteGroupDto? = withContext(Dispatchers.IO) {
        if (groupId.isBlank()) return@withContext null
        val token = secureStorage.getSessionToken()
        if (token.isNullOrBlank()) return@withContext null
        val result = groupApiService.getGroup(token, groupId)
        result.exceptionOrNull()?.let { Log.w(TAG, "fetchGroupRemote degraded for $groupId: ${it.message}") }
        result.getOrNull()
    }

    /**
     * Revokes the current invite link on the backend. Only the rotated token is valid afterwards, so
     * every previously shared link stops working immediately.
     */
    suspend fun resetInviteTokenRemote(
        groupId: String,
        roleEpoch: Long
    ): com.nexa.app.data.remote.api.RemoteInviteStateDto? = withContext(Dispatchers.IO) {
        val token = secureStorage.getSessionToken()
        if (token.isNullOrBlank()) return@withContext null
        val result = groupApiService.resetInviteToken(token, groupId, roleEpoch)
        result.exceptionOrNull()?.let { Log.w(TAG, "resetInviteToken degraded for $groupId: ${it.message}") }
        result.getOrNull()
    }

    /** Toggles the admin approval gate for invite joins. */
    suspend fun setApproveNewMembersRemote(
        groupId: String,
        approveNewMembers: Boolean,
        roleEpoch: Long
    ): com.nexa.app.data.remote.api.RemoteInviteStateDto? = withContext(Dispatchers.IO) {
        val token = secureStorage.getSessionToken()
        if (token.isNullOrBlank()) return@withContext null
        val result = groupApiService.setInviteApproval(token, groupId, approveNewMembers, roleEpoch)
        result.exceptionOrNull()?.let { Log.w(TAG, "setInviteApproval degraded for $groupId: ${it.message}") }
        result.getOrNull()
    }

    /** Admin-only: sets the per-member posting interval for this group. */
    suspend fun setSlowModeRemote(
        groupId: String,
        slowModeSeconds: Long,
        roleEpoch: Long
    ): com.nexa.app.data.remote.api.RemoteInviteStateDto? = withContext(Dispatchers.IO) {
        val token = secureStorage.getSessionToken()
        if (token.isNullOrBlank()) return@withContext null
        val result = groupApiService.setSlowMode(token, groupId, slowModeSeconds, roleEpoch)
        result.exceptionOrNull()?.let { Log.w(TAG, "setSlowMode degraded for $groupId: ${it.message}") }
        result.getOrNull()
    }

    /** Admits waiting joiners; they only receive Sender Keys after this succeeds. */
    suspend fun approveJoinRequestsRemote(
        groupId: String,
        memberNxIds: List<String>,
        roleEpoch: Long
    ): com.nexa.app.data.remote.api.RemoteInviteStateDto? = withContext(Dispatchers.IO) {
        if (memberNxIds.isEmpty()) return@withContext null
        val token = secureStorage.getSessionToken()
        if (token.isNullOrBlank()) return@withContext null
        val result = groupApiService.approveJoinRequests(token, groupId, memberNxIds, roleEpoch)
        result.exceptionOrNull()?.let { Log.w(TAG, "approveJoinRequests degraded for $groupId: ${it.message}") }
        result.getOrNull()
    }

    /** Drops waiting joiners from the approval queue; no Sender Keys are distributed. */
    suspend fun declineJoinRequestsRemote(
        groupId: String,
        memberNxIds: List<String>,
        roleEpoch: Long
    ): com.nexa.app.data.remote.api.RemoteInviteStateDto? = withContext(Dispatchers.IO) {
        if (memberNxIds.isEmpty()) return@withContext null
        val token = secureStorage.getSessionToken()
        if (token.isNullOrBlank()) return@withContext null
        val result = groupApiService.declineJoinRequests(token, groupId, memberNxIds, roleEpoch)
        result.exceptionOrNull()?.let { Log.w(TAG, "declineJoinRequests degraded for $groupId: ${it.message}") }
        result.getOrNull()
    }

    private suspend fun persistSyncedGroup(
        group: RemoteGroupDto,
        myNxId: String,
        emitAddedNotification: Boolean,
        bypassInviteGate: Boolean = false
    ) {
        val existingChat = chatDao.getChatById(group.groupId)
        // Backward secrecy: remember who was already active *before* this roster update so a new
        // joiner can only ever receive the current/future sender-key epoch.
        val previousActiveIds = runCatching {
            chatMemberDao.getActiveMembers(group.groupId).map { it.userNxId }.toSet()
        }.getOrDefault(emptySet())
        val creatorLabel = group.addedByName?.takeIf { it.isNotBlank() }
            ?: group.creatorName.takeIf { it.isNotBlank() }
            ?: group.creatorNxId
        if (!bypassInviteGate &&
            emitAddedNotification &&
            existingChat == null &&
            previousActiveIds.isEmpty() &&
            group.creatorNxId != myNxId
        ) {
            val adderNxId = group.addedByNxId?.takeIf { it.isNotBlank() } ?: group.creatorNxId
            val adderContact = runCatching { contactDao.getContact(adderNxId) }.getOrNull()
            if (groupInviteRequestStore?.shouldGateInvite(adderContact?.status) == true) {
                val mutualNames = mutableListOf<String>()
                for (member in group.members) {
                    if (member.userNxId.isBlank() || member.userNxId == myNxId || member.userNxId == adderNxId) {
                        continue
                    }
                    val contact = runCatching { contactDao.getContact(member.userNxId) }.getOrNull()
                    if (contact?.status == ContactStatus.MUTUAL_FRIEND ||
                        contact?.status == ContactStatus.CONTACT_VERIFIED
                    ) {
                        val name = contact.effectiveDisplayName.takeIf { it.isNotBlank() }
                            ?: member.displayName.takeIf { it.isNotBlank() }
                            ?: member.userNxId
                        mutualNames.add(name)
                    }
                }
                groupInviteRequestStore.enqueueInvite(
                    PendingGroupInvite(
                        groupId = group.groupId,
                        groupTitle = group.title,
                        description = group.description,
                        memberCount = group.members.count { it.membershipState == GroupConfig.STATE_ACTIVE }
                            .coerceAtLeast(group.members.size),
                        addedByNxId = adderNxId,
                        addedByName = creatorLabel,
                        mutualContactNames = mutualNames
                    )
                )
                return
            }
        }
        val summaryText = existingChat?.lastMessageText?.takeIf { it.isNotBlank() }
            ?: if (group.creatorNxId == myNxId) "Group created" else "Added by $creatorLabel"

        chatDao.upsertChat(
            (existingChat ?: ChatEntity(
                conversationId = group.groupId,
                participantNxId = group.groupId
            )).copy(
                participantNxId = group.groupId,
                participantName = group.title,
                title = group.title,
                avatarUrl = group.avatarUrl ?: existingChat?.avatarUrl,
                about = group.description,
                inviteToken = group.inviteToken,
                chatType = GroupConfig.CHAT_TYPE_GROUP,
                sendPermission = group.sendPermission,
                replyPermission = group.replyPermission,
                newMemberHistoryMode = if (group.newMemberHistoryMode == GroupConfig.HISTORY_TEXT_ONLY) {
                    GroupConfig.HISTORY_TEXT_ONLY
                } else {
                    GroupConfig.HISTORY_HIDDEN
                },
                lastMessageText = summaryText,
                lastMessageTimestamp = existingChat?.lastMessageTimestamp?.takeIf { it > 0L } ?: group.updatedAt,
                createdAt = existingChat?.createdAt ?: group.createdAt,
                updatedAt = group.updatedAt
            )
        )

        for (member in group.members) {
            chatMemberDao.upsertMember(
                ChatMemberEntity(
                    chatId = group.groupId,
                    userNxId = member.userNxId,
                    role = member.role,
                    joinedAt = member.joinedAt,
                    membershipState = member.membershipState
                )
            )
            // Cache peer key material so E2EE group fan-out works immediately for all members
            val preferredKey = member.dhKeyHex.ifBlank { member.publicKeyHex }
            if (member.userNxId.isNotBlank() && member.userNxId != myNxId && preferredKey.isNotBlank()) {
                val existingContact = contactDao.getContact(member.userNxId)
                if (existingContact == null) {
                    contactDao.upsertContact(
                        ContactEntity(
                            nxId = member.userNxId,
                            displayName = member.displayName.ifBlank { member.userNxId },
                            publicKeyHex = preferredKey,
                            status = ContactStatus.MUTUAL_FRIEND,
                            nexaAvatarUrl = member.avatarUrl
                        )
                    )
                } else if (existingContact.publicKeyHex.isBlank()) {
                    contactDao.upsertContact(existingContact.copy(publicKeyHex = preferredKey))
                } else if (!existingContact.publicKeyHex.equals(preferredKey, ignoreCase = true)) {
                    contactDao.upsertContact(existingContact.copy(publicKeyHex = preferredKey))
                    val appCtx = context ?: runCatching { com.nexa.app.NexaApplication.instance }.getOrNull()
                    val localPub = runCatching { userDao.getLocalProfile()?.publicKeyHex }.getOrNull().orEmpty()
                    if (appCtx != null) {
                        SafetyNumberEngine.detectKeyChangeAndNotify(
                            prefs = SafetyNumberEngine.prefs(appCtx),
                            localNxId = myNxId,
                            localPubKeyHex = localPub,
                            peerNxId = member.userNxId,
                            peerName = member.displayName.ifBlank { existingContact.effectiveDisplayName },
                            newRemotePubKeyHex = preferredKey
                        )
                    }
                }
            }
        }

        // Sync Telegram-exclusive group power metadata from backend record into local GroupPowerStore
        val customTitles = group.members
            .mapNotNull { m -> m.customTitle?.takeIf { it.isNotBlank() }?.let { m.userNxId to it } }
            .toMap()
        val anonSet = group.members.filter { it.remainAnonymous }.map { it.userNxId }.toSet()
        groupPowerStore?.applyRemotePowerSync(
            groupId = group.groupId,
            topicsEnabled = group.topicsEnabled,
            hideServiceMessages = group.hideServiceMessages,
            rulesText = group.rulesText,
            topics = group.topics,
            customTitles = customTitles,
            anonymousAdminNxIds = anonSet,
            restrictions = group.restrictions
        )

        if (emitAddedNotification) {
            // New-group-member history privacy: the admin setting decides whether earlier text is
            // visible. Media is *always* reduced to sanitized stubs (never historical keys/CEKs).
            val historyMode = NewMemberHistoryMode.fromWire(group.newMemberHistoryMode)
            val myMember = group.members.firstOrNull { it.userNxId == myNxId }
            val joinedAt = myMember?.joinedAt?.takeIf { it > 0L } ?: System.currentTimeMillis()
            if (historyMode.requiresJoinPill) {
                insertJoinPrivacyPill(group.groupId, joinedAt)
            }
            syncPreJoinMediaStubs(group.groupId, joinedAt, historyMode)

            activityNotificationRepository?.recordGroupAlert(
                groupId = group.groupId,
                groupTitle = group.title,
                adminName = creatorLabel,
                alertText = "$creatorLabel added you to \"${group.title}\"",
                subType = ActivitySubType.GROUP_ADDED
            )
        } else if (previousActiveIds.isNotEmpty()) {
            // A brand-new active member appeared in the roster: rotate our sender key immediately so
            // the newcomer receives only the new epoch and cannot decrypt anything sent before it.
            val currentActiveIds = group.members
                .filter {
                    it.membershipState == GroupConfig.STATE_ACTIVE &&
                        it.userNxId.isNotBlank() &&
                        it.userNxId != myNxId
                }
                .map { it.userNxId }
                .toSet()
            if ((currentActiveIds - previousActiveIds).isNotEmpty()) {
                rotateSenderKeyAfterMembershipChange(
                    groupId = group.groupId,
                    myNxId = myNxId,
                    event = GroupMembershipEvent.MEMBER_JOINED
                )
            }
        }
    }

    /**
     * Inserts the "You joined the group · Earlier messages are end-to-end encrypted" pill so a new
     * member never sees an empty, unexplained timeline. Idempotent by deterministic packet id.
     */
    /**
     * Inserts a centered system pill for a group roster change ("Rahul left the group") so the
     * timeline explains why someone disappeared. The deterministic packet id keeps replays idempotent.
     */
    private suspend fun insertMembershipPill(
        groupId: String,
        eventKey: String,
        text: String,
        at: Long = System.currentTimeMillis()
    ) {
        runCatching {
            messageDao.insertMessageIfNotExists(
                MessageEntity(
                    packetId = "sys-$groupId-$eventKey",
                    conversationId = groupId,
                    senderNxId = "",
                    recipientNxId = groupId,
                    plainTextContent = text,
                    status = MessageStatus.DELIVERED.name,
                    timestamp = at,
                    isOutgoing = false,
                    transportType = TransportType.INTERNET.name,
                    messageType = "SYSTEM"
                )
            )
        }.onFailure { Log.w(TAG, "Failed to insert membership pill for $groupId: ${it.message}") }
    }

    private suspend fun insertJoinPrivacyPill(groupId: String, joinedAt: Long) {
        runCatching {
            messageDao.insertMessageIfNotExists(
                MessageEntity(
                    packetId = GroupHistoryPrivacyManager.buildJoinPillMessageId(groupId),
                    conversationId = groupId,
                    senderNxId = "",
                    recipientNxId = groupId,
                    plainTextContent = GroupHistoryPrivacyManager.JOIN_SYSTEM_PILL,
                    status = MessageStatus.DELIVERED.name,
                    timestamp = joinedAt,
                    isOutgoing = false,
                    transportType = TransportType.INTERNET.name,
                    messageType = "SYSTEM"
                )
            )
        }.onFailure { Log.w(TAG, "Failed to insert join privacy pill for $groupId: ${it.message}") }
    }

    /**
     * Pulls sanitized `<= 4 KB` pre-join media stubs. The backend never returns an R2 URL, SHA-256 or
     * CEK, so these rows can only render an "expired" card and can never be downloaded or swarm-pulled.
     */
    private suspend fun syncPreJoinMediaStubs(
        groupId: String,
        joinedAt: Long,
        historyMode: NewMemberHistoryMode
    ) {
        // Media is always replaced by sanitized stubs. In TEXT_ONLY the newcomer additionally sees
        // earlier text; in HIDDEN only the join pill remains. Either way no media key is fetched.
        if (!GroupNewMemberHistoryPolicy.canDownloadPreJoinMedia(historyMode)) {
            Log.d(TAG, "Pre-join media for $groupId rendered as expired stubs (mode=${historyMode.wireName})")
        }
        val token = secureStorage.getSessionToken()
        if (token.isNullOrBlank()) return
        val stubs = runCatching {
            groupApiService.getPreJoinMediaStubs(token, groupId, joinedAt).getOrNull()
        }.getOrNull().orEmpty()
        if (stubs.isEmpty()) return

        for (dto in stubs) {
            val category = GroupMediaCategory.fromWire(dto.mediaCategory) ?: continue
            val stub = GroupHistoryPrivacyManager.stubFromBackend(
                stubId = dto.stubId,
                groupId = dto.groupId.ifBlank { groupId },
                mediaCategory = dto.mediaCategory,
                senderDisplayName = dto.senderDisplayName,
                sentAt = dto.sentAt
            ) ?: continue

            runCatching {
                messageDao.insertMessageIfNotExists(
                    MessageEntity(
                        packetId = stub.stubId,
                        conversationId = groupId,
                        senderNxId = "",
                        recipientNxId = groupId,
                        plainTextContent = stub.serialize(),
                        status = MessageStatus.EXPIRED.name,
                        timestamp = stub.sentAt,
                        isOutgoing = false,
                        transportType = TransportType.INTERNET.name,
                        messageType = category.messageTypeName,
                        mediaStage = GroupHistoryPrivacyManager.MEDIA_STAGE_PRE_JOIN
                    )
                )
            }.onFailure { Log.w(TAG, "Failed to persist pre-join media stub ${stub.stubId}: ${it.message}") }
        }
    }

    /**
     * Accepts a held Group Message Request: notifies backend (`ACCEPT`), hydrates the full roster
     * (bypassing the invite gate), and rotates local Sender Keys for forward secrecy.
     */
    suspend fun acceptPendingGroupInvite(groupId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val invite = groupInviteRequestStore?.consumeInvite(groupId)
        val myNxId = secureStorage.getActiveNxId() ?: userDao.getLocalProfile()?.nxId.orEmpty()
        val token = secureStorage.getSessionToken()
        if (!token.isNullOrBlank()) {
            groupApiService.respondGroupInvite(token, groupId, "ACCEPT")
                .onFailure { Log.w(TAG, "respondGroupInvite(ACCEPT) degraded for $groupId: ${it.message}") }
        }
        val remoteDto = if (!token.isNullOrBlank()) {
            groupApiService.getGroup(token, groupId).getOrNull()
        } else {
            null
        }
        if (remoteDto != null) {
            persistSyncedGroup(remoteDto, myNxId, emitAddedNotification = true, bypassInviteGate = true)
        } else if (invite != null) {
            val now = System.currentTimeMillis()
            val addedLabel = invite.addedByName.ifBlank { invite.addedByNxId }.ifBlank { "Member" }
            chatDao.upsertChat(
                ChatEntity(
                    conversationId = invite.groupId,
                    participantNxId = invite.groupId,
                    participantName = invite.groupTitle,
                    title = invite.groupTitle,
                    about = invite.description,
                    chatType = GroupConfig.CHAT_TYPE_GROUP,
                    lastMessageText = "Added by $addedLabel",
                    lastMessageTimestamp = now,
                    createdAt = now,
                    updatedAt = now
                )
            )
            if (myNxId.isNotBlank()) {
                chatMemberDao.upsertMember(
                    ChatMemberEntity(
                        chatId = invite.groupId,
                        userNxId = myNxId,
                        role = GroupConfig.ROLE_MEMBER,
                        joinedAt = now,
                        membershipState = GroupConfig.STATE_ACTIVE
                    )
                )
            }
        }
        rotateSenderKeyAfterMembershipChange(
            groupId = groupId,
            myNxId = myNxId,
            event = GroupMembershipEvent.MEMBER_JOINED
        )
        Result.success(Unit)
    }

    /**
     * Deletes or blocks a pending Group Message Request without revealing Sender Keys or accepting
     * group membership. Optionally blocks the inviter locally too.
     */
    suspend fun declinePendingGroupInvite(
        groupId: String,
        alsoBlockInviter: Boolean = false
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val invite = groupInviteRequestStore?.consumeInvite(groupId)
        val action = if (alsoBlockInviter) "BLOCK" else "DELETE"
        val token = secureStorage.getSessionToken()
        if (!token.isNullOrBlank()) {
            groupApiService.respondGroupInvite(token, groupId, action)
                .onFailure { Log.w(TAG, "respondGroupInvite($action) degraded for $groupId: ${it.message}") }
        }
        if (alsoBlockInviter && invite != null && invite.addedByNxId.isNotBlank()) {
            val existing = runCatching { contactDao.getContact(invite.addedByNxId) }.getOrNull()
            if (existing != null) {
                contactDao.updateStatus(invite.addedByNxId, ContactStatus.BLOCKED)
            } else {
                contactDao.upsertContact(
                    ContactEntity(
                        nxId = invite.addedByNxId,
                        displayName = invite.addedByName.ifBlank { invite.addedByNxId },
                        publicKeyHex = "",
                        status = ContactStatus.BLOCKED
                    )
                )
            }
        }
        Result.success(Unit)
    }

    /**
     * Sets or clears the caller's per-group custom identity persona (never modifies global profile or phone).
     */
    suspend fun setGroupPersonaRemote(groupId: String, rawNickname: String): Result<String> = withContext(Dispatchers.IO) {
        val validation = com.nexa.app.core.group.nexa.GroupPersonaPolicy.validate(rawNickname)
        if (validation is com.nexa.app.core.group.nexa.PersonaValidation.Invalid) {
            return@withContext Result.failure(IllegalArgumentException(validation.reason))
        }
        val clean = (validation as com.nexa.app.core.group.nexa.PersonaValidation.Valid).nickname
        val myNxId = secureStorage.getActiveNxId() ?: userDao.getLocalProfile()?.nxId.orEmpty()
        runCatching {
            val app = (context as? com.nexa.app.NexaApplication) ?: com.nexa.app.NexaApplication.instance
            com.nexa.app.core.group.nexa.GroupPersonaPolicy.setOverride(app.groupPersonaOverrides, groupId, myNxId, clean)
        }
        val token = secureStorage.getSessionToken()
        if (!token.isNullOrBlank()) {
            groupApiService.setGroupPersona(token, groupId, clean)
                .onFailure { Log.w(TAG, "setGroupPersona degraded to local override for $groupId: ${it.message}") }
        }
        Result.success(clean)
    }

    suspend fun fetchGroupPersonasRemote(groupId: String): Map<String, String> = withContext(Dispatchers.IO) {
        val token = secureStorage.getSessionToken()
        if (token.isNullOrBlank()) return@withContext emptyMap()
        val remote = groupApiService.getGroupPersonas(token, groupId).getOrNull().orEmpty()
        runCatching {
            val app = (context as? com.nexa.app.NexaApplication) ?: com.nexa.app.NexaApplication.instance
            for ((nxId, nick) in remote) {
                com.nexa.app.core.group.nexa.GroupPersonaPolicy.setOverride(app.groupPersonaOverrides, groupId, nxId, nick)
            }
        }
        remote
    }
}
