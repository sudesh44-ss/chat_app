package com.nexa.app.presentation.group

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexa.app.core.group.GroupConfig
import com.nexa.app.core.group.HistorySnapshotOptions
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
    private val fileTransferDao: FileTransferDao? = null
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
                    val mediaCount = try {
                        fileTransferDao?.getTransfersForConversation(groupId)?.count { it.status == "COMPLETED" } ?: 0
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
                                pinnedMessagesCount = pinnedCount,
                                sharedMediaCount = mediaCount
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
                            isOnline = isOnline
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
                            it.userNxId != myNxId &&
                            it.userNxId != "NX-USER-SUDESH"
                    }
                    val addedByName = if (!isCurrentUserAdmin && adminOther != null) {
                        val c = contactDao.getContact(adminOther.userNxId)
                        c?.effectiveDisplayName ?: c?.displayName ?: "Rahul"
                    } else if (!isCurrentUserAdmin) {
                        "Rahul"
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
                val current = _uiState.value
                val chat = chatDao.getChatById(groupId) ?: chatDao.getChatByParticipant(groupId)
                if (chat != null) {
                    chatDao.upsertChat(
                        chat.copy(
                            participantName = newTitle.trim(),
                            about = newAbout.trim(),
                            updatedAt = System.currentTimeMillis()
                        )
                    )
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

    fun updatePermissions(sendPerm: String, replyPerm: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val chat = chatDao.getChatById(groupId) ?: chatDao.getChatByParticipant(groupId)
                if (chat != null) {
                    chatDao.upsertChat(
                        chat.copy(
                            sendPermission = sendPerm,
                            replyPermission = replyPerm,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                }
                _uiState.update {
                    it.copy(
                        sendPermission = sendPerm,
                        replyPermission = replyPerm
                    )
                }
            }
        }
    }

    fun addMemberWithHistory(userNxId: String, options: HistorySnapshotOptions) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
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
                chatMemberDao.updateMembershipState(
                    chatId = groupId,
                    userNxId = userNxId,
                    state = GroupConfig.STATE_REMOVED,
                    leftAt = System.currentTimeMillis()
                )
            }
        }
    }

    fun leaveGroup() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val myProfile = userDao.getLocalProfile()
                val myNxId = myProfile?.nxId ?: "NX-DEV-USER"
                chatMemberDao.updateMembershipState(
                    chatId = groupId,
                    userNxId = myNxId,
                    state = GroupConfig.STATE_LEFT,
                    leftAt = System.currentTimeMillis()
                )
            }
        }
    }

    fun regenerateInviteToken() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val newToken = "nexa.me/join/grp_${java.util.UUID.randomUUID().toString().take(8)}"
                val chat = chatDao.getChatById(groupId) ?: chatDao.getChatByParticipant(groupId)
                if (chat != null) {
                    chatDao.upsertChat(
                        chat.copy(
                            inviteToken = newToken,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                }
                _uiState.update { it.copy(inviteToken = newToken) }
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
