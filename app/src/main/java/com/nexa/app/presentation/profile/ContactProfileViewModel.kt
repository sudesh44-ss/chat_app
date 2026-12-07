package com.nexa.app.presentation.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexa.app.core.contacts.ContactVisibilityResolver
import com.nexa.app.data.local.dao.ChatDao
import com.nexa.app.data.local.dao.ContactDao
import com.nexa.app.data.local.dao.FileTransferDao
import com.nexa.app.data.local.dao.MessageDao
import com.nexa.app.data.local.dao.UserDao
import com.nexa.app.data.local.entity.ContactStatus
import com.nexa.app.data.local.preferences.ChatPrivacyPrefs
import com.nexa.app.data.local.preferences.ConversationPreferences
import com.nexa.app.data.local.preferences.OfflinePresenceMode
import com.nexa.app.data.local.preferences.OnlinePrivacyMode
import com.nexa.app.data.local.preferences.TypingPrivacyMode
import com.nexa.app.domain.model.ConversationBackupPolicy
import com.nexa.app.domain.model.ConversationCustomCategories
import com.nexa.app.domain.repository.ChatRepository
import com.nexa.app.domain.repository.ContactRepository
import com.nexa.app.domain.repository.FollowRelationshipState
import com.nexa.app.domain.repository.FollowRepository
import com.nexa.app.domain.repository.StatusRepository
import com.nexa.app.data.remote.dto.FollowUserProfileDto
import com.nexa.app.data.repository.UnfollowResetManager
import com.nexa.app.presentation.profile.components.FollowSheetMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ContactProfileViewModel(
    private val participantNxId: String,
    private val initialConversationId: String,
    private val contactRepository: ContactRepository,
    private val chatRepository: ChatRepository,
    private val contactDao: ContactDao,
    private val chatDao: ChatDao,
    private val messageDao: MessageDao,
    private val fileTransferDao: FileTransferDao,
    private val userDao: UserDao,
    private val chatPrivacyPrefs: ChatPrivacyPrefs,
    private val conversationPreferences: ConversationPreferences,
    private val statusRepository: StatusRepository? = null,
    private val followRepository: FollowRepository? = null,
    private val unfollowResetManager: UnfollowResetManager? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        ContactProfileUiState(
            nxId = participantNxId,
            conversationId = initialConversationId
        )
    )
    val uiState: StateFlow<ContactProfileUiState> = _uiState.asStateFlow()

    @Volatile
    private var isSelfProfile: Boolean = false

    init {
        loadContactProfile()
        observePinnedMessages()
        observeMedia()
        observeStatuses()
        observeFollowSummary()
    }

    private fun observeFollowSummary() {
        val repo = followRepository ?: return
        if (participantNxId.isBlank()) return
        viewModelScope.launch {
            repo.refreshFollowStats(participantNxId)
        }
        viewModelScope.launch {
            repo.observeFollowSummary(participantNxId).collect { summary ->
                _uiState.update { it.copy(followSummary = summary) }
            }
        }
    }

    private fun loadContactProfile() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val contact = contactDao.getContact(participantNxId)
                val myProfile = userDao.getLocalProfile()
                val isSelf = participantNxId == myProfile?.nxId
                isSelfProfile = isSelf
                val chat = if (initialConversationId.isNotBlank()) {
                    chatDao.getChatById(initialConversationId)
                } else {
                    chatDao.getChatByParticipant(participantNxId)
                }

                val effectiveName = when {
                    isSelf -> myProfile?.fullName ?: participantNxId
                    contact != null -> contact.effectiveDisplayName
                    chat != null -> chat.participantName
                    else -> participantNxId
                }

                val originalName = if (isSelf) (myProfile?.fullName ?: effectiveName) else (contact?.displayName ?: effectiveName)
                val nickname = if (isSelf) null else contact?.customNickname
                val deviceContactName = if (isSelf) null else contact?.deviceContactName

                // Contact Visibility Evaluation (3-Level: Contacts / Everyone / Nobody)
                val rawPhone = if (isSelf) myProfile?.phoneNumber else contact?.phoneNumber
                val rawEmail = if (isSelf) myProfile?.email else null

                val visibilityResult = ContactVisibilityResolver.resolveVisibility(
                    visibilityMode = chatPrivacyPrefs.contactInfoVisibility,
                    phoneNumber = rawPhone,
                    email = rawEmail,
                    isPhoneInLocalAddressBook = if (isSelf) true else (contact?.isPhoneInLocalAddressBook ?: false),
                    isPhoneSharedByPeer = if (isSelf) true else (contact?.isPhoneSharedByPeer ?: false),
                    connectionSource = if (isSelf) "ADDRESS_BOOK" else contact?.connectionSource
                )

                val phone = visibilityResult.visiblePhoneNumber
                val visibleEmail = visibilityResult.visibleEmail
                val about = if (isSelf) (myProfile?.bio ?: "Hey there! I am using NEXA encrypted chat.") else "Hey there! I am using NEXA encrypted chat."
                val avatar = contact?.effectiveAvatarUrl
                val photoUri = if (isSelf) null else contact?.deviceContactPhotoUri

                val isMuted = conversationPreferences.isMuted(initialConversationId)
                val muteUntil = conversationPreferences.getMuteUntil(initialConversationId)
                val wallpaper = conversationPreferences.getWallpaper(initialConversationId)
                val customTone = conversationPreferences.getCustomTone(initialConversationId)
                val isVibration = conversationPreferences.isVibrationEnabled(initialConversationId)
                val isBlocked = contact?.status == ContactStatus.BLOCKED

                val parsedPolicy = chat?.backupPolicy?.let { raw ->
                    runCatching { ConversationBackupPolicy.valueOf(raw.trim().uppercase()) }.getOrNull()
                } ?: (if (chat?.isPriorityBackup == true) ConversationBackupPolicy.PRIORITY else ConversationBackupPolicy.DEFAULT)
                val parsedCategories = chat?.customBackupCategories?.let { ConversationCustomCategories.fromJson(it) }

                val myNxId = myProfile?.nxId ?: ""
                val isContact = contact != null
                val peerPresence = com.nexa.app.core.presence.DefaultPresenceRepository.getInstance().getPeerPresence(participantNxId)
                val initialPresenceUi = if (isSelf) {
                    val canView = chatPrivacyPrefs.showOnlineStatus && chatPrivacyPrefs.onlinePresenceMode != OnlinePrivacyMode.NOBODY
                    com.nexa.app.core.presence.PeerPresenceUiState(
                        isOnline = canView,
                        isTyping = false,
                        statusText = if (canView) "Online" else chatPrivacyPrefs.offlineStatusMode.formatStatus(effectiveName),
                        isGreenDotVisible = canView,
                        isDotBlinking = false
                    )
                } else {
                    com.nexa.app.core.presence.PresencePolicyEvaluator.evaluatePeerPresence(
                        actualOnline = peerPresence.isOnline,
                        isTyping = peerPresence.isTyping,
                        showOnlineStatus = peerPresence.showOnlineStatus,
                        onlinePrivacyMode = peerPresence.onlinePrivacyMode,
                        viewerNxId = myNxId,
                        isViewerInContacts = isContact,
                        selectedAllowedNxIds = peerPresence.allowedViewerNxIds,
                        offlineMode = peerPresence.offlineMode,
                        peerDisplayName = effectiveName
                    )
                }

                _uiState.update { current ->
                    current.copy(
                        myNxId = myNxId,
                        isSelfProfile = isSelf,
                        displayName = effectiveName,
                        customNickname = nickname,
                        originalRegisteredName = originalName,
                        deviceContactName = deviceContactName,
                        phoneNumber = phone,
                        showPhoneNumber = visibilityResult.showPhoneNumber,
                        showEmail = visibilityResult.showEmail,
                        visiblePhoneNumber = visibilityResult.visiblePhoneNumber,
                        visibleEmail = visibilityResult.visibleEmail,
                        contactVisibilityReason = visibilityResult.visibilityReason,
                        connectedEmail = visibleEmail,
                        aboutText = about,
                        avatarUrl = avatar,
                        deviceContactPhotoUri = photoUri,
                        isOnline = initialPresenceUi.isGreenDotVisible,
                        isTyping = initialPresenceUi.isTyping,
                        lastSeenText = initialPresenceUi.statusText,
                        isMuted = isMuted,
                        muteUntil = muteUntil,
                        wallpaper = wallpaper,
                        customTone = customTone,
                        isVibrationEnabled = isVibration,
                        isBlocked = isBlocked,
                        backupPolicy = parsedPolicy,
                        customBackupCategories = parsedCategories,
                        showOnlineStatus = chatPrivacyPrefs.showOnlineStatus,
                        onlinePrivacyMode = chatPrivacyPrefs.onlinePresenceMode,
                        offlinePresenceMode = chatPrivacyPrefs.offlinePresenceMode,
                        selectedOnlineStatusContacts = chatPrivacyPrefs.selectedOnlineStatusContacts.toList(),
                        typingPrivacyMode = chatPrivacyPrefs.typingIndicatorMode,
                        isPhoneInAddressBook = contact?.isPhoneInLocalAddressBook ?: false
                    )
                }
                if (!isSelf) {
                    observePeerPresence(participantNxId)
                }
            }
        }
    }

    private var peerPresenceJob: kotlinx.coroutines.Job? = null

    private fun observePeerPresence(nxId: String) {
        peerPresenceJob?.cancel()
        peerPresenceJob = viewModelScope.launch {
            val myNxId = withContext(Dispatchers.IO) { userDao.getLocalProfile()?.nxId } ?: ""
            val isContact = withContext(Dispatchers.IO) { contactRepository.getContact(nxId) != null }
            com.nexa.app.core.presence.DefaultPresenceRepository.getInstance()
                .observePeerPresence(nxId)
                .collect { record ->
                    val presenceUi = com.nexa.app.core.presence.PresencePolicyEvaluator.evaluatePeerPresence(
                        actualOnline = record.isOnline,
                        isTyping = record.isTyping,
                        showOnlineStatus = record.showOnlineStatus,
                        onlinePrivacyMode = record.onlinePrivacyMode,
                        viewerNxId = myNxId,
                        isViewerInContacts = isContact,
                        selectedAllowedNxIds = record.allowedViewerNxIds,
                        offlineMode = record.offlineMode,
                        peerDisplayName = _uiState.value.displayName
                    )
                    _uiState.update { current ->
                        current.copy(
                            isOnline = presenceUi.isGreenDotVisible,
                            isTyping = presenceUi.isTyping,
                            lastSeenText = presenceUi.statusText
                        )
                    }
                }
        }
    }

    private fun observePinnedMessages() {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            messageDao.getPinnedMessagesFlow(initialConversationId, now).collect { pinnedList ->
                _uiState.update { current ->
                    current.copy(
                        pinnedCount = pinnedList.size,
                        latestPinnedText = pinnedList.firstOrNull()?.plainTextContent
                    )
                }
            }
        }
    }

    private fun observeMedia() {
        viewModelScope.launch {
            fileTransferDao.observeTransfersForConversation(initialConversationId).collect { transfers ->
                _uiState.update { current ->
                    current.copy(mediaItems = transfers)
                }
            }
        }
    }

    private fun observeStatuses() {
        val repository = statusRepository ?: return
        viewModelScope.launch {
            repository.getStatusesForUserFlow(participantNxId).collect { statuses ->
                _uiState.update { it.copy(activeStatuses = statuses) }
            }
        }
    }

    fun markStatusViewed(statusId: String) {
        viewModelScope.launch {
            statusRepository?.markStatusViewed(statusId)
        }
    }

    fun refreshStatusAvailability() {
        viewModelScope.launch {
            statusRepository?.refreshAvailability()
        }
    }

    fun saveCustomNickname(nickname: String?) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                contactDao.updateNickname(participantNxId, nickname)
                contactRepository.setContactNickname(participantNxId, nickname)
            }
            loadContactProfile()
            _uiState.update { it.copy(snackbarMessage = "Updated alias") }
        }
    }

    fun setMuteDuration(durationMillis: Long) {
        val until = when (durationMillis) {
            0L -> 0L
            -1L -> -1L
            else -> System.currentTimeMillis() + durationMillis
        }
        val isMuted = durationMillis != 0L
        conversationPreferences.setMuted(initialConversationId, isMuted, until)
        viewModelScope.launch {
            chatRepository.muteConversation(
                initialConversationId,
                isMuted,
                if (until == -1L) 0L else until
            )
        }
        _uiState.update {
            it.copy(
                isMuted = isMuted,
                muteUntil = until,
                snackbarMessage = if (isMuted) "Notifications muted" else "Notifications unmuted"
            )
        }
    }

    fun saveCustomNotifications(tone: String, vibration: Boolean) {
        conversationPreferences.setCustomTone(initialConversationId, tone)
        conversationPreferences.setVibrationEnabled(initialConversationId, vibration)
        _uiState.update {
            it.copy(
                customTone = tone,
                isVibrationEnabled = vibration,
                snackbarMessage = "Saved custom notification preferences"
            )
        }
    }

    fun setShowOnlineStatus(show: Boolean) {
        chatPrivacyPrefs.showOnlineStatus = show
        _uiState.update { current ->
            if (isSelfProfile) {
                val canView = show && current.onlinePrivacyMode != OnlinePrivacyMode.NOBODY
                val selfStatusText = if (canView) "Online" else chatPrivacyPrefs.offlineStatusMode.formatStatus(current.displayName)
                current.copy(showOnlineStatus = show, isOnline = canView, lastSeenText = selfStatusText)
            } else {
                current.copy(showOnlineStatus = show)
            }
        }
        val effectiveStatus = if (show && chatPrivacyPrefs.onlinePresenceMode != OnlinePrivacyMode.NOBODY) {
            com.nexa.app.core.proto.PresenceStatus.PRESENCE_ONLINE
        } else {
            com.nexa.app.core.proto.PresenceStatus.PRESENCE_HIDDEN
        }
        chatRepository.sendPresenceStatus(effectiveStatus)
    }

    fun setPresenceMode(mode: OnlinePrivacyMode) {
        chatPrivacyPrefs.onlinePresenceMode = mode
        _uiState.update { current ->
            if (isSelfProfile) {
                val canView = current.showOnlineStatus && mode != OnlinePrivacyMode.NOBODY
                val selfStatusText = if (canView) "Online" else chatPrivacyPrefs.offlineStatusMode.formatStatus(current.displayName)
                current.copy(onlinePrivacyMode = mode, isOnline = canView, lastSeenText = selfStatusText)
            } else {
                current.copy(onlinePrivacyMode = mode)
            }
        }
        val effectiveStatus = if (chatPrivacyPrefs.showOnlineStatus && mode != OnlinePrivacyMode.NOBODY) {
            com.nexa.app.core.proto.PresenceStatus.PRESENCE_ONLINE
        } else {
            com.nexa.app.core.proto.PresenceStatus.PRESENCE_HIDDEN
        }
        chatRepository.sendPresenceStatus(effectiveStatus)
    }

    fun setOfflinePresenceMode(mode: OfflinePresenceMode) {
        chatPrivacyPrefs.offlinePresenceMode = mode
        _uiState.update { current ->
            if (isSelfProfile && !current.isOnline) {
                current.copy(offlinePresenceMode = mode, lastSeenText = mode.toOfflineStatusMode().formatStatus(current.displayName))
            } else {
                current.copy(offlinePresenceMode = mode)
            }
        }
        val effectiveStatus = if (chatPrivacyPrefs.showOnlineStatus && chatPrivacyPrefs.onlinePresenceMode != OnlinePrivacyMode.NOBODY) {
            com.nexa.app.core.proto.PresenceStatus.PRESENCE_ONLINE
        } else {
            com.nexa.app.core.proto.PresenceStatus.PRESENCE_HIDDEN
        }
        chatRepository.sendPresenceStatus(effectiveStatus)
    }

    fun setSelectedOnlineStatusContacts(contacts: Set<String>) {
        chatPrivacyPrefs.selectedOnlineStatusContacts = contacts
        _uiState.update { it.copy(selectedOnlineStatusContacts = contacts.toList()) }
        val effectiveStatus = if (chatPrivacyPrefs.showOnlineStatus && chatPrivacyPrefs.onlinePresenceMode != OnlinePrivacyMode.NOBODY) {
            com.nexa.app.core.proto.PresenceStatus.PRESENCE_ONLINE
        } else {
            com.nexa.app.core.proto.PresenceStatus.PRESENCE_HIDDEN
        }
        chatRepository.sendPresenceStatus(effectiveStatus)
    }

    fun setTypingMode(mode: TypingPrivacyMode) {
        chatPrivacyPrefs.typingIndicatorMode = mode
        _uiState.update { it.copy(typingPrivacyMode = mode) }
    }

    fun clearChatMessages() {
        val convId = _uiState.value.conversationId.ifBlank { initialConversationId }
        if (convId.isBlank()) return
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                chatRepository.clearChatMessages(convId)
            }
            _uiState.update {
                it.copy(
                    snackbarMessage = if (res.isSuccess) {
                        "Chat cleared"
                    } else {
                        res.exceptionOrNull()?.localizedMessage ?: "Unable to clear chat"
                    }
                )
            }
        }
    }

    fun blockContact(alsoReport: Boolean, deleteChat: Boolean) {
        viewModelScope.launch {
            val convId = _uiState.value.conversationId
            withContext(Dispatchers.IO) {
                contactRepository.blockUser(participantNxId)
                if (deleteChat && convId.isNotBlank()) {
                    chatRepository.deleteChat(convId)
                }
            }
            _uiState.update {
                it.copy(
                    isBlocked = true,
                    showBlockDialog = false,
                    snackbarMessage = if (alsoReport) {
                        "Contact blocked. Report feature is not supported in this build."
                    } else {
                        "Contact blocked"
                    }
                )
            }
        }
    }

    fun unblockContact() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                contactRepository.unblockUser(participantNxId)
            }
            _uiState.update {
                it.copy(
                    isBlocked = false,
                    showUnblockDialog = false,
                    snackbarMessage = "Contact unblocked"
                )
            }
        }
    }

    fun toggleBlockContact() {
        if (_uiState.value.isBlocked) {
            setUnblockDialogVisible(true)
        } else {
            setBlockDialogVisible(true)
        }
    }

    fun setEditNicknameDialogVisible(visible: Boolean) {
        _uiState.update { it.copy(showEditNicknameDialog = visible) }
    }

    fun setBackupPolicyDialogVisible(visible: Boolean) {
        _uiState.update { it.copy(showBackupPolicyDialog = visible) }
    }

    fun setBackupPolicy(policy: ConversationBackupPolicy, customCategories: ConversationCustomCategories?) {
        val convId = _uiState.value.conversationId
        if (convId.isBlank()) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val json = customCategories?.toJson()
                val isPriority = policy == ConversationBackupPolicy.PRIORITY
                chatDao.setConversationBackupPolicy(convId, policy.name, json, isPriority)
            }
            _uiState.update {
                it.copy(
                    backupPolicy = policy,
                    customBackupCategories = customCategories,
                    showBackupPolicyDialog = false,
                    snackbarMessage = "Backup policy updated"
                )
            }
        }
    }

    fun setMuteDialogVisible(visible: Boolean) {
        _uiState.update { it.copy(showMuteDialog = visible) }
    }

    fun setCustomNotificationsDialogVisible(visible: Boolean) {
        _uiState.update { it.copy(showCustomNotificationsDialog = visible) }
    }

    fun setClearChatDialogVisible(visible: Boolean) {
        _uiState.update { it.copy(showClearChatDialog = visible) }
    }

    fun setBlockDialogVisible(visible: Boolean) {
        _uiState.update { it.copy(showBlockDialog = visible) }
    }

    fun setUnblockDialogVisible(visible: Boolean) {
        _uiState.update { it.copy(showUnblockDialog = visible) }
    }

    fun setPhotoViewerVisible(visible: Boolean) {
        _uiState.update { it.copy(showPhotoViewer = visible) }
    }

    fun clearSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    fun onFollowButtonTapped() {
        val state = _uiState.value
        if (state.isSelfProfile || state.isFollowMutating) return
        when (state.followSummary.state) {
            FollowRelationshipState.NOT_FOLLOWING -> performFollow()
            FollowRelationshipState.PENDING_APPROVAL,
            FollowRelationshipState.FOLLOWING,
            FollowRelationshipState.MUTUAL -> _uiState.update { it.copy(showUnfollowDialog = true) }
        }
    }

    fun dismissUnfollowDialog() {
        _uiState.update { it.copy(showUnfollowDialog = false) }
    }

    fun confirmUnfollow() {
        val repo = followRepository ?: return
        val convId = _uiState.value.conversationId
        _uiState.update { it.copy(showUnfollowDialog = false, isFollowMutating = true) }
        viewModelScope.launch {
            val res = if (unfollowResetManager != null) {
                unfollowResetManager.unfollowAndHardReset(participantNxId, convId)
            } else {
                repo.unfollowUser(participantNxId).map { Unit }
            }
            _uiState.update {
                if (res.isSuccess) {
                    it.copy(
                        isFollowMutating = false,
                        didUnfollowHardReset = true,
                        snackbarMessage = "Unfollowed ${it.displayName} & cleared chat"
                    )
                } else {
                    it.copy(
                        isFollowMutating = false,
                        snackbarMessage = res.exceptionOrNull()?.localizedMessage ?: "Unable to unfollow"
                    )
                }
            }
        }
    }

    private fun performFollow() {
        val repo = followRepository ?: return
        val current = _uiState.value
        _uiState.update { it.copy(isFollowMutating = true) }
        viewModelScope.launch {
            val res = repo.followUser(
                targetNxId = participantNxId,
                displayName = current.displayName,
                avatarUrl = current.avatarUrl
            )
            _uiState.update {
                val stats = res.getOrNull()
                val msg = when {
                    res.isFailure -> res.exceptionOrNull()?.localizedMessage ?: "Could not follow user"
                    stats?.isMutual == true -> "Mutual follow active with ${it.displayName}"
                    stats?.followStatus == com.nexa.app.data.local.entity.FollowEdgeStatus.PENDING_APPROVAL ->
                        "Follow request sent to ${it.displayName}"
                    else -> "Following ${it.displayName}"
                }
                it.copy(isFollowMutating = false, snackbarMessage = msg)
            }
        }
    }

    fun openFollowersSheet() {
        val repo = followRepository ?: return
        _uiState.update {
            it.copy(followSheetMode = FollowSheetMode.FOLLOWERS, followSheetUsers = emptyList(), isFollowSheetLoading = true)
        }
        viewModelScope.launch {
            val res = repo.fetchFollowers(participantNxId)
            _uiState.update {
                it.copy(
                    isFollowSheetLoading = false,
                    followSheetUsers = res.getOrDefault(emptyList()),
                    snackbarMessage = if (res.isFailure) "Unable to load followers" else it.snackbarMessage
                )
            }
        }
    }

    fun openFollowingSheet() {
        val repo = followRepository ?: return
        _uiState.update {
            it.copy(followSheetMode = FollowSheetMode.FOLLOWING, followSheetUsers = emptyList(), isFollowSheetLoading = true)
        }
        viewModelScope.launch {
            val res = repo.fetchFollowing(participantNxId)
            _uiState.update {
                it.copy(
                    isFollowSheetLoading = false,
                    followSheetUsers = res.getOrDefault(emptyList()),
                    snackbarMessage = if (res.isFailure) "Unable to load following list" else it.snackbarMessage
                )
            }
        }
    }

    fun closeFollowSheet() {
        _uiState.update { it.copy(followSheetMode = null, followSheetUsers = emptyList(), isFollowSheetLoading = false) }
    }

    fun toggleFollowForListUser(user: FollowUserProfileDto) {
        val repo = followRepository ?: return
        val state = _uiState.value
        if (state.followSheetBusyIds.contains(user.nxId)) return
        _uiState.update { it.copy(followSheetBusyIds = it.followSheetBusyIds + user.nxId) }
        viewModelScope.launch {
            val result = if (user.isFollowedByMe) {
                if (unfollowResetManager != null) {
                    unfollowResetManager.unfollowAndHardReset(user.nxId).map { null }
                } else {
                    repo.unfollowUser(user.nxId)
                }
            } else {
                repo.followUser(user.nxId, user.displayName, user.avatarUrl)
            }
            _uiState.update { current ->
                val updatedList = if (result.isSuccess) {
                    val nowFollowing = !user.isFollowedByMe && result.getOrNull()?.followStatus != com.nexa.app.data.local.entity.FollowEdgeStatus.PENDING_APPROVAL
                    current.followSheetUsers.map { item ->
                        if (item.nxId == user.nxId) {
                            item.copy(
                                isFollowedByMe = nowFollowing,
                                isMutual = nowFollowing && item.followsMe
                            )
                        } else {
                            item
                        }
                    }
                } else {
                    current.followSheetUsers
                }
                current.copy(
                    followSheetBusyIds = current.followSheetBusyIds - user.nxId,
                    followSheetUsers = updatedList,
                    snackbarMessage = result.exceptionOrNull()?.localizedMessage ?: current.snackbarMessage
                )
            }
        }
    }
}
