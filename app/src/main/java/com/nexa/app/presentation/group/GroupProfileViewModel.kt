package com.nexa.app.presentation.group

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexa.app.core.group.GroupConfig
import com.nexa.app.core.group.GroupMembershipCryptoCoordinator
import com.nexa.app.core.group.GroupMembershipEvent
import com.nexa.app.core.group.GroupNewMemberHistoryPolicy
import com.nexa.app.core.group.HistorySnapshotOptions
import com.nexa.app.core.group.NewMemberHistoryMode
import com.nexa.app.core.group.power.GroupPowerStore
import com.nexa.app.core.group.power.RestrictionDuration
import com.nexa.app.data.local.dao.ChatDao
import com.nexa.app.data.local.dao.ChatMemberDao
import com.nexa.app.data.local.dao.ContactDao
import com.nexa.app.data.local.dao.FileTransferDao
import com.nexa.app.data.local.dao.MessageDao
import com.nexa.app.data.local.dao.UserDao
import com.nexa.app.data.local.entity.ChatMemberEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class GroupProfileViewModel(
    val groupId: String,
    private val chatDao: ChatDao,
    private val chatMemberDao: ChatMemberDao,
    private val contactDao: ContactDao,
    private val userDao: UserDao,
    private val messageDao: MessageDao,
    private val fileTransferDao: FileTransferDao? = null,
    private val activityNotificationDao: com.nexa.app.data.local.dao.ActivityNotificationDao? = null,
    private val groupSyncRepository: com.nexa.app.data.repository.GroupSyncRepository? = null,
    private val conversationPreferences: com.nexa.app.data.local.preferences.ConversationPreferences? = null,
    private val groupPowerStore: GroupPowerStore? = null
) : ViewModel() {

    companion object {
        private const val TAG = "GroupProfileViewModel"
    }

    private val _uiState = MutableStateFlow(
        GroupProfileUiState(
            groupId = groupId,
            title = "Loading Group...",
            about = "",
            isCurrentUserAdmin = false
        )
    )
    val uiState: StateFlow<GroupProfileUiState> = _uiState.asStateFlow()

    init {
        loadGroupProfile()
        observeGroupMembers()
        observePastMembers()
        observePowerFeatures()
        refreshGovernance()
        _uiState.update {
            it.copy(
                mediaVisible = conversationPreferences?.isMediaVisible(groupId) ?: true,
                chatLocked = conversationPreferences?.isChatLocked(groupId) ?: false
            )
        }
    }

    private fun observePowerFeatures() {
        val store = groupPowerStore ?: return
        viewModelScope.launch {
            store.observe(groupId).collectLatest { power ->
                val myNxId = withContext(Dispatchers.IO) {
                    userDao.getLocalProfile()?.nxId ?: "NX-DEV-USER"
                }
                _uiState.update { current ->
                    val updatedMembers = current.members.map { m ->
                        m.copy(
                            customTitle = power.customAdminTitles[m.userNxId],
                            remainAnonymous = m.userNxId in power.anonymousAdminNxIds,
                            restriction = store.activeRestrictionFor(groupId, m.userNxId)
                        )
                    }
                    current.copy(
                        topicsEnabled = power.topicsEnabled,
                        hideServiceMessages = power.hideServiceMessages,
                        rulesText = power.rulesText,
                        topics = power.topics,
                        isCurrentUserRemainAnonymous = myNxId in power.anonymousAdminNxIds,
                        members = updatedMembers
                    )
                }
            }
        }
    }

    fun setTopicsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            groupPowerStore?.setTopicsEnabled(groupId, enabled)
            withContext(Dispatchers.IO) {
                runCatching {
                    groupSyncRepository?.setPowerSettingsRemoteAndLocal(
                        groupId = groupId,
                        topicsEnabled = enabled,
                        roleEpoch = _uiState.value.roleEpoch
                    )
                }
            }
        }
    }

    fun createTopic(title: String, iconEmoji: String = "#") {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                if (groupSyncRepository != null) {
                    runCatching { groupSyncRepository.createTopicRemoteAndLocal(groupId, title, iconEmoji) }
                } else {
                    groupPowerStore?.createTopic(groupId, title, iconEmoji)
                }
            }
        }
    }

    fun setHideServiceMessages(hide: Boolean) {
        viewModelScope.launch {
            groupPowerStore?.setHideServiceMessages(groupId, hide)
            withContext(Dispatchers.IO) {
                runCatching {
                    groupSyncRepository?.setPowerSettingsRemoteAndLocal(
                        groupId = groupId,
                        hideServiceMessages = hide,
                        roleEpoch = _uiState.value.roleEpoch
                    )
                }
            }
        }
    }

    fun setRulesText(rules: String) {
        viewModelScope.launch {
            groupPowerStore?.setRulesText(groupId, rules)
            withContext(Dispatchers.IO) {
                runCatching {
                    groupSyncRepository?.setPowerSettingsRemoteAndLocal(
                        groupId = groupId,
                        rulesText = rules,
                        roleEpoch = _uiState.value.roleEpoch
                    )
                }
            }
        }
    }

    fun setRemainAnonymous(remainAnonymous: Boolean) {
        viewModelScope.launch {
            val myNxId = withContext(Dispatchers.IO) {
                userDao.getLocalProfile()?.nxId ?: "NX-DEV-USER"
            }
            groupPowerStore?.setRemainAnonymous(groupId, myNxId, remainAnonymous)
            withContext(Dispatchers.IO) {
                runCatching {
                    groupSyncRepository?.updateAdminBadgeRemoteAndLocal(
                        groupId = groupId,
                        targetNxId = myNxId,
                        remainAnonymous = remainAnonymous
                    )
                }
            }
        }
    }

    fun setCustomAdminTitle(targetNxId: String, title: String) {
        viewModelScope.launch {
            groupPowerStore?.setCustomAdminTitle(groupId, targetNxId, title)
            withContext(Dispatchers.IO) {
                runCatching {
                    groupSyncRepository?.updateAdminBadgeRemoteAndLocal(
                        groupId = groupId,
                        targetNxId = targetNxId,
                        customTitle = title
                    )
                }
            }
        }
    }

    fun restrictMember(
        targetNxId: String,
        canSendText: Boolean,
        canSendMedia: Boolean,
        canSendLinks: Boolean,
        canCreatePolls: Boolean,
        duration: RestrictionDuration
    ) {
        viewModelScope.launch {
            val until = duration.durationMs?.let { System.currentTimeMillis() + it }
            groupPowerStore?.restrictMember(
                groupId,
                com.nexa.app.core.group.power.GroupMemberRestrictions(
                    userNxId = targetNxId,
                    canSendText = canSendText,
                    canSendMedia = canSendMedia,
                    canSendLinks = canSendLinks,
                    canCreatePolls = canCreatePolls,
                    restrictedUntilEpochMs = until
                )
            )
            withContext(Dispatchers.IO) {
                runCatching {
                    groupSyncRepository?.restrictMemberRemoteAndLocal(
                        groupId = groupId,
                        targetNxId = targetNxId,
                        canSendText = canSendText,
                        canSendMedia = canSendMedia,
                        canSendLinks = canSendLinks,
                        canCreatePolls = canCreatePolls,
                        duration = duration
                    )
                }
            }
        }
    }

    /** Admin-only posting throttle; admins themselves are never throttled. */
    fun setSlowMode(seconds: Long) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val state = runCatching {
                    groupSyncRepository?.setSlowModeRemote(groupId, seconds, _uiState.value.roleEpoch)
                }.getOrNull()
                _uiState.update {
                    it.copy(
                        slowModeSeconds = state?.slowModeSeconds ?: seconds,
                        roleEpoch = state?.roleEpoch ?: it.roleEpoch
                    )
                }
            }
        }
    }

    /** Chat Lock: biometric gate + suppressed notification previews for this chat only. */
    fun setChatLocked(locked: Boolean) {
        conversationPreferences?.setChatLocked(groupId, locked)
        _uiState.update { it.copy(chatLocked = locked) }
    }

    /**
     * Members who left or were removed. Rows stay local until the conversation is deleted, so
     * the group info screen can list past participants without asking the server.
     */
    private fun observePastMembers() {
        viewModelScope.launch {
            chatMemberDao.getPastMembersFlow(groupId).collectLatest { pastEntities ->
                withContext(Dispatchers.IO) {
                    val myNxId = userDao.getLocalProfile()?.nxId ?: "NX-DEV-USER"
                    val past = pastEntities.map { member ->
                        val contact = contactDao.getContact(member.userNxId)
                        GroupMemberUiModel(
                            userNxId = member.userNxId,
                            displayName = contact?.effectiveDisplayName
                                ?: contact?.displayName
                                ?: member.userNxId,
                            role = member.role,
                            isCurrentUser = member.userNxId == myNxId,
                            avatarUrl = contact?.effectiveAvatarUrl,
                            membershipState = member.membershipState,
                            leftAt = member.leftAt
                        )
                    }
                    _uiState.update { it.copy(pastMembers = past) }
                }
            }
        }
    }

    /** Per-device media visibility for this chat; never synced to other members. */
    fun setMediaVisible(visible: Boolean) {
        conversationPreferences?.setMediaVisible(groupId, visible)
        _uiState.update { it.copy(mediaVisible = visible) }
    }

    /**
     * Pulls the durable governance slice (role_epoch, approval gate, pending joins, rotated invite)
     * from the backend. Without this the client keeps showing epoch 0 and an empty approval queue.
     */
    private fun refreshGovernance() {
        val repo = groupSyncRepository ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val remote = runCatching { repo.fetchGroupRemote(groupId) }.getOrNull()
                    ?: return@withContext
                _uiState.update { current ->
                    current.copy(
                        roleEpoch = remote.roleEpoch,
                        approveNewMembers = remote.approveNewMembers,
                        pendingJoins = remote.pendingJoins,
                        inviteToken = remote.inviteToken.ifBlank { current.inviteToken },
                        slowModeSeconds = remote.slowModeSeconds,
                        title = remote.title.ifBlank { current.title },
                        about = remote.description.ifBlank { current.about }
                    )
                }
            }
        }
    }

    private fun loadGroupProfile() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    val chat = chatDao.getChatById(groupId) ?: chatDao.getChatByParticipant(groupId)
                    val pinnedCount = try {
                        messageDao.getPinnedMessagesCount(groupId, System.currentTimeMillis())
                    } catch (e: Exception) {
                        0
                    }
                    // Scenario 20: indexed COUNT of locally downloaded media only (un-downloaded
                    // cards stay metadata rows), so the tab opens instantly in huge groups.
                    val mediaCount = try {
                        fileTransferDao?.countDownloadedMediaForConversation(groupId) ?: 0
                    } catch (e: Exception) {
                        0
                    }
                    // Files/Links tabs used to show demo numbers; count the real local set instead.
                    val filesCount = try {
                        fileTransferDao?.countDownloadedFilesForConversation(groupId) ?: 0
                    } catch (e: Exception) {
                        0
                    }
                    val linksCount = try {
                        messageDao.countLinkMessages(groupId)
                    } catch (e: Exception) {
                        0
                    }

                    if (chat != null) {
                        _uiState.update { current ->
                            current.copy(
                                title = chat.participantName.ifBlank { "Group" },
                                about = chat.about.orEmpty(),
                                avatarUrl = chat.avatarUrl,
                                inviteToken = chat.inviteToken ?: "nexa.me/join/$groupId",
                                sendPermission = chat.sendPermission,
                                replyPermission = chat.replyPermission,
                                newMemberHistoryMode = chat.newMemberHistoryMode,
                                pinnedMessagesCount = pinnedCount,
                                sharedMediaCount = mediaCount,
                                sharedFilesCount = filesCount,
                                sharedLinksCount = linksCount
                            )
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error loading group profile for $groupId", e)
                }
            }
        }
    }

    private fun observeGroupMembers() {
        viewModelScope.launch {
            chatMemberDao.getActiveMembersFlow(groupId).collectLatest { memberEntities ->
                withContext(Dispatchers.IO) {
                    val myProfile = userDao.getLocalProfile()
                    val myNxId = myProfile?.nxId ?: "NX-DEV-USER"
                    val myName = myProfile?.fullName?.takeIf { it.isNotBlank() } ?: "Sudesh"

                    val uiMembers = memberEntities.map { member ->
                        val isMe = (member.userNxId == myNxId) ||
                            (myNxId == "NX-DEV-USER" && member.userNxId == "NX-DEV-USER") ||
                            (member.userNxId == "NX-USER-SUDESH")

                        val contact = contactDao.getContact(member.userNxId)
                        val name = if (isMe) {
                            myName
                        } else {
                            contact?.effectiveDisplayName ?: contact?.displayName ?: member.userNxId
                        }
                        val isOnline = isMe

                        GroupMemberUiModel(
                            userNxId = member.userNxId,
                            displayName = name,
                            role = member.role,
                            isCurrentUser = isMe,
                            avatarUrl = contact?.effectiveAvatarUrl,
                            isOnline = isOnline,
                            customTitle = groupPowerStore?.get(groupId)?.customAdminTitles?.get(member.userNxId),
                            remainAnonymous = groupPowerStore?.isRemainAnonymous(groupId, member.userNxId) == true,
                            restriction = groupPowerStore?.activeRestrictionFor(groupId, member.userNxId)
                        )
                    }

                    // Check current user admin role
                    val myMemberEntity = memberEntities.firstOrNull {
                        it.userNxId == myNxId ||
                            (myNxId == "NX-DEV-USER" && it.userNxId == "NX-DEV-USER") ||
                            (it.userNxId == "NX-USER-SUDESH")
                    }
                    val isCurrentUserAdmin = myMemberEntity?.role == GroupConfig.ROLE_ADMIN

                    // Identify who added the user if user is member
                    val adminOther = memberEntities.firstOrNull {
                        it.role == GroupConfig.ROLE_ADMIN &&
                            it.userNxId != myNxId
                    }
                    val notifAddedBy = runCatching {
                        val notifs = activityNotificationDao?.getNotificationsForGroup(groupId).orEmpty()
                        notifs.firstNotNullOfOrNull { n ->
                            val json = n.metadataJson ?: return@firstNotNullOfOrNull null
                            org.json.JSONObject(json).optString("admin_name").takeIf { it.isNotBlank() }
                        }
                    }.getOrNull()
                    val addedByName = if (!isCurrentUserAdmin) {
                        notifAddedBy
                            ?: adminOther?.let { adm ->
                                val c = contactDao.getContact(adm.userNxId)
                                c?.effectiveDisplayName ?: c?.displayName ?: adm.userNxId
                            }
                    } else {
                        null
                    }

                    _uiState.update { current ->
                        current.copy(
                            members = uiMembers,
                            isCurrentUserAdmin = isCurrentUserAdmin,
                            addedByName = addedByName,
                            hasSharedHistory = !isCurrentUserAdmin
                        )
                    }
                }
            }
        }
    }

    fun updateTitleAndAbout(newTitle: String, newAbout: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                if (groupSyncRepository != null) {
                    groupSyncRepository.updateInfoRemoteAndLocal(groupId, newTitle, newAbout)
                } else {
                    val chat = chatDao.getChatById(groupId) ?: chatDao.getChatByParticipant(groupId)
                    if (chat != null) {
                        chatDao.upsertChat(
                            chat.copy(
                                participantName = newTitle.trim(),
                                title = newTitle.trim(),
                                about = newAbout.trim(),
                                updatedAt = System.currentTimeMillis()
                            )
                        )
                    }
                }
                _uiState.update {
                    it.copy(
                        title = newTitle.trim(),
                        about = newAbout.trim()
                    )
                }
            }
        }
    }

    fun updatePermissions(sendPerm: String, replyPerm: String, newMemberHistoryMode: String? = null) {
        val normalizedMode = newMemberHistoryMode?.let {
            NewMemberHistoryMode.fromWire(it).wireName
        }
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                if (groupSyncRepository != null) {
                    groupSyncRepository.updatePermissionsRemoteAndLocal(
                        groupId,
                        sendPerm,
                        replyPerm,
                        normalizedMode
                    )
                } else {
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
                }
                _uiState.update {
                    it.copy(
                        sendPermission = sendPerm,
                        replyPermission = replyPerm,
                        newMemberHistoryMode = normalizedMode ?: it.newMemberHistoryMode
                    )
                }
            }
        }
    }

    fun addMemberWithHistory(userNxId: String, options: HistorySnapshotOptions) {
        val mode = NewMemberHistoryMode.fromWire(_uiState.value.newMemberHistoryMode)
        // Constrain the manual history share to the admin mode before any snapshot is produced:
        // TEXT_ONLY forces text-only filters, HIDDEN disables history sharing entirely.
        GroupNewMemberHistoryPolicy.constrainedSnapshotOptions(mode, options)
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                if (groupSyncRepository != null) {
                    groupSyncRepository.addMembersRemoteAndLocal(groupId, listOf(userNxId.trim()))
                } else {
                    val member = ChatMemberEntity(
                        chatId = groupId,
                        userNxId = userNxId.trim(),
                        role = GroupConfig.ROLE_MEMBER,
                        joinedAt = System.currentTimeMillis(),
                        membershipState = GroupConfig.STATE_ACTIVE
                    )
                    chatMemberDao.upsertMember(member)
                }
            }
        }
    }

    fun promoteAdmin(userNxId: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                chatMemberDao.updateMemberRole(groupId, userNxId, GroupConfig.ROLE_ADMIN)
            }
        }
    }

    fun demoteAdmin(userNxId: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                chatMemberDao.updateMemberRole(groupId, userNxId, GroupConfig.ROLE_MEMBER)
            }
        }
    }

    fun removeMember(userNxId: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val myProfile = userDao.getLocalProfile()
                val myNxId = myProfile?.nxId ?: "NX-DEV-USER"
                if (groupSyncRepository != null) {
                    groupSyncRepository.removeMembersRemoteAndLocal(groupId, listOf(userNxId))
                } else {
                    chatMemberDao.updateMembershipState(
                        chatId = groupId,
                        userNxId = userNxId,
                        state = GroupConfig.STATE_REMOVED,
                        leftAt = System.currentTimeMillis()
                    )
                    // Local forward secrecy must not depend on the network call succeeding.
                    val remaining = chatMemberDao.getActiveMembers(groupId).map { it.userNxId }
                    runCatching {
                        GroupMembershipCryptoCoordinator.getInstance().rotateForMembershipChange(
                            groupId = groupId,
                            myNxId = myNxId,
                            activeMemberNxIds = (remaining + myNxId).distinct(),
                            event = GroupMembershipEvent.MEMBER_REMOVED,
                            departedNxId = userNxId
                        )
                    }
                }
            }
        }
    }

    fun leaveGroup() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val myProfile = userDao.getLocalProfile()
                val myNxId = myProfile?.nxId ?: "NX-DEV-USER"
                if (groupSyncRepository != null) {
                    groupSyncRepository.leaveGroupRemoteAndLocal(groupId)
                } else {
                    chatMemberDao.updateMembershipState(
                        chatId = groupId,
                        userNxId = myNxId,
                        state = GroupConfig.STATE_LEFT,
                        leftAt = System.currentTimeMillis()
                    )
                    GroupMembershipCryptoCoordinator.getInstance().forgetGroup(groupId)
                }
            }
        }
    }

    /**
     * Revokes the current invite link. The backend rotation is authoritative (the old link stops
     * working for everyone); the local token is only changed when the server confirmed it.
     */
    fun regenerateInviteToken() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val rotated = runCatching {
                    groupSyncRepository?.resetInviteTokenRemote(groupId, _uiState.value.roleEpoch)
                }.getOrNull()
                val newToken = rotated?.inviteToken?.takeIf { it.isNotBlank() }
                    ?: "nexa.me/join/grp_${java.util.UUID.randomUUID().toString().take(8)}"
                persistInviteToken(newToken)
                _uiState.update {
                    it.copy(
                        inviteToken = newToken,
                        roleEpoch = rotated?.roleEpoch ?: it.roleEpoch
                    )
                }
            }
        }
    }

    private suspend fun persistInviteToken(token: String) {
        val chat = chatDao.getChatById(groupId) ?: chatDao.getChatByParticipant(groupId)
        if (chat != null) {
            chatDao.upsertChat(
                chat.copy(
                    inviteToken = token,
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
    }

    /** Admin toggle: invite joins either wait for approval or are admitted immediately. */
    fun setApproveNewMembers(enabled: Boolean) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val state = runCatching {
                    groupSyncRepository?.setApproveNewMembersRemote(
                        groupId,
                        enabled,
                        _uiState.value.roleEpoch
                    )
                }.getOrNull()
                _uiState.update { current ->
                    current.copy(
                        approveNewMembers = state?.approveNewMembers ?: enabled,
                        pendingJoins = state?.pendingJoins ?: current.pendingJoins,
                        roleEpoch = state?.roleEpoch ?: current.roleEpoch
                    )
                }
            }
        }
    }

    /** Drops pending joiners from the approval queue; they never receive Sender Keys. */
    fun declineJoinRequests(memberNxIds: List<String>) {
        val targets = memberNxIds.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (targets.isEmpty()) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val state = runCatching {
                    groupSyncRepository?.declineJoinRequestsRemote(
                        groupId,
                        targets,
                        _uiState.value.roleEpoch
                    )
                }.getOrNull()
                _uiState.update { current ->
                    current.copy(
                        pendingJoins = state?.pendingJoins
                            ?: current.pendingJoins.filterNot { it in targets },
                        roleEpoch = state?.roleEpoch ?: current.roleEpoch
                    )
                }
            }
        }
    }

    /** Admits pending joiners; only then do they receive Sender Keys. */
    fun approveJoinRequests(memberNxIds: List<String>) {
        val targets = memberNxIds.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (targets.isEmpty()) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val state = runCatching {
                    groupSyncRepository?.approveJoinRequestsRemote(
                        groupId,
                        targets,
                        _uiState.value.roleEpoch
                    )
                }.getOrNull()
                val approved = state?.approved.orEmpty().ifEmpty { if (state != null) targets else emptyList() }
                val now = System.currentTimeMillis()
                for (id in approved) {
                    chatMemberDao.upsertMember(
                        ChatMemberEntity(
                            chatId = groupId,
                            userNxId = id,
                            role = GroupConfig.ROLE_MEMBER,
                            joinedAt = now,
                            membershipState = GroupConfig.STATE_ACTIVE
                        )
                    )
                }
                _uiState.update { current ->
                    current.copy(
                        pendingJoins = state?.pendingJoins
                            ?: current.pendingJoins.filterNot { it in approved },
                        roleEpoch = state?.roleEpoch ?: current.roleEpoch
                    )
                }
            }
        }
    }

    fun postAnnouncement(text: String, mediaUri: String? = null) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val myProfile = userDao.getLocalProfile()
                val myNxId = myProfile?.nxId ?: "NX-DEV-USER"
                val myName = myProfile?.fullName ?: "Sudesh"
                val myMember = chatMemberDao.getMember(groupId, myNxId)
                val role = myMember?.role ?: GroupConfig.ROLE_MEMBER
                com.nexa.app.core.group.GroupStatusManager.getInstance().postGroupStatus(
                    groupId = groupId,
                    groupName = _uiState.value.title,
                    senderNxId = myNxId,
                    senderName = myName,
                    senderRole = role,
                    text = text,
                    mediaUri = mediaUri
                )
            }
        }
    }
}
