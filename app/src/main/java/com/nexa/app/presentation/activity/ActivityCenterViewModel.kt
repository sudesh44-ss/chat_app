package com.nexa.app.presentation.activity

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.nexa.app.data.local.entity.ActivityActionState
import com.nexa.app.data.local.entity.ActivityCategory
import com.nexa.app.data.local.entity.ActivityNotificationEntity
import com.nexa.app.data.local.entity.ActivitySubType
import com.nexa.app.data.local.entity.ContactEntity
import com.nexa.app.data.local.entity.ContactStatus
import com.nexa.app.data.remote.dto.ConnectionRequestItemDto
import com.nexa.app.domain.repository.ActivityNotificationRepository
import com.nexa.app.domain.repository.FollowRepository
import com.nexa.app.presentation.contacts.ContactViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

enum class ActivityFilterTab {
    ALL,
    REQUESTS,
    GROUPS,
    PRIVACY_GHOST,
    FILES_SECURITY,
    CALLS
}

enum class RequestSubFilter {
    INCOMING,
    OUTGOING
}

data class ActivityItemUiModel(
    val id: String,
    val category: ActivityCategory,
    val subType: ActivitySubType,
    val peerNxId: String?,
    val groupId: String?,
    val title: String,
    val body: String,
    val metadataJson: String?,
    val isRead: Boolean,
    val actionState: ActivityActionState,
    val createdAt: Long,
    val formattedTime: String,
    val dateGroupHeader: String,
    val avatarUrl: String? = null,
    val rawRequestDto: ConnectionRequestItemDto? = null,
    val rawContactEntity: ContactEntity? = null
)

data class ActivityCategoryCounts(
    val allCount: Int = 0,
    val requestsCount: Int = 0,
    val incomingRequestsCount: Int = 0,
    val outgoingRequestsCount: Int = 0,
    val groupsCount: Int = 0,
    val privacyGhostCount: Int = 0,
    val filesSecurityCount: Int = 0,
    val callsCount: Int = 0,
    val totalUnreadCount: Int = 0
)

class ActivityCenterViewModel(
    private val notificationRepository: ActivityNotificationRepository,
    val contactViewModel: ContactViewModel,
    private val followRepository: FollowRepository? = null
) : ViewModel() {

    private val _selectedFilterTab = MutableStateFlow(ActivityFilterTab.ALL)
    val selectedFilterTab: StateFlow<ActivityFilterTab> = _selectedFilterTab.asStateFlow()

    private val _selectedRequestSubFilter = MutableStateFlow(RequestSubFilter.INCOMING)
    val selectedRequestSubFilter: StateFlow<RequestSubFilter> = _selectedRequestSubFilter.asStateFlow()

    init {
        contactViewModel.loadIncomingRequests()
        contactViewModel.loadOutgoingRequests()
        viewModelScope.launch {
            followRepository?.syncIncomingFollowRequests()
        }
        viewModelScope.launch {
            contactViewModel.uiState
                .map { it.pendingReceived.map { c -> c.nxId }.toSet() }
                .distinctUntilChanged()
                .collect { receivedIds ->
                    if (receivedIds.isNotEmpty()) {
                        contactViewModel.loadIncomingRequests()
                    }
                }
        }
    }

    private val dbNotificationsFlow = notificationRepository.getAllNotifications()
    private val contactUiStateFlow = contactViewModel.uiState

    val categoryCounts: StateFlow<ActivityCategoryCounts> = combine(
        dbNotificationsFlow,
        contactUiStateFlow
    ) { notifications, contactUi ->
        val incoming = contactUi.incomingRequests
        val incomingIds = incoming.map { it.senderNxId.uppercase() }.toSet()
        val fallbackIncoming = contactUi.pendingReceived.filter { it.nxId.uppercase() !in incomingIds }
        val followRequests = notifications.count {
            it.subType == ActivitySubType.FOLLOW_REQUEST_RECEIVED && it.actionState == ActivityActionState.PENDING
        }
        val followNotices = notifications.count {
            it.subType == ActivitySubType.FOLLOW_CREATED || it.subType == ActivitySubType.FOLLOW_REQUEST_ACCEPTED
        }
        val totalIncoming = incoming.size + fallbackIncoming.size + followRequests
        val outgoing = contactUi.pendingSent

        val groups = notifications.filter { it.category == ActivityCategory.GROUPS }
        val privacy = notifications.filter { it.category == ActivityCategory.PRIVACY_GHOST }
        val files = notifications.filter { it.category == ActivityCategory.FILES_SECURITY }
        val calls = notifications.filter { it.category == ActivityCategory.CALLS }

        val unreadNotifications = notifications.count { !it.isRead }
        val totalUnread = unreadNotifications + incoming.size + fallbackIncoming.size

        ActivityCategoryCounts(
            allCount = notifications.size + incoming.size + fallbackIncoming.size + outgoing.size,
            requestsCount = totalIncoming + outgoing.size + followNotices,
            incomingRequestsCount = totalIncoming,
            outgoingRequestsCount = outgoing.size,
            groupsCount = groups.size,
            privacyGhostCount = privacy.size,
            filesSecurityCount = files.size,
            callsCount = calls.size,
            totalUnreadCount = totalUnread
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ActivityCategoryCounts())

    val classifiedItems: StateFlow<List<ActivityItemUiModel>> = combine(
        dbNotificationsFlow,
        contactUiStateFlow,
        _selectedFilterTab,
        _selectedRequestSubFilter
    ) { notifications, contactUi, filterTab, subFilter ->
        val items = mutableListOf<ActivityItemUiModel>()
        val incomingSenderIds = hashSetOf<String>()

        // 1. Map incoming REST requests to UI models
        contactUi.incomingRequests.forEach { req ->
            incomingSenderIds.add(req.senderNxId.uppercase())
            val profile = req.profile
            val contactEntity = ContactEntity(
                nxId = req.senderNxId,
                displayName = profile?.displayName ?: req.senderNxId,
                publicKeyHex = profile?.publicKeyHex.orEmpty(),
                introMessage = req.introMessage,
                status = ContactStatus.REQUEST_RECEIVED,
                createdAtTimestamp = req.createdAt,
                nexaAvatarUrl = profile?.avatarUrl
            )

            items.add(
                ActivityItemUiModel(
                    id = "req_in_${req.id}",
                    category = ActivityCategory.REQUESTS,
                    subType = ActivitySubType.INCOMING_REQUEST,
                    peerNxId = req.senderNxId,
                    groupId = null,
                    title = profile?.displayName ?: req.senderNxId,
                    body = req.introMessage?.takeIf { it.isNotBlank() } ?: "Wants to connect on NEXA",
                    metadataJson = null,
                    isRead = false,
                    actionState = ActivityActionState.PENDING,
                    createdAt = req.createdAt,
                    formattedTime = formatTime(req.createdAt),
                    dateGroupHeader = formatDateGroup(req.createdAt),
                    avatarUrl = profile?.avatarUrl,
                    rawRequestDto = req,
                    rawContactEntity = contactEntity
                )
            )
        }

        // 1b. Merge reactive local REQUEST_RECEIVED entries not yet fetched via REST
        contactUi.pendingReceived.forEach { contact ->
            if (contact.nxId.uppercase() !in incomingSenderIds) {
                items.add(
                    ActivityItemUiModel(
                        id = "req_in_local_${contact.nxId}",
                        category = ActivityCategory.REQUESTS,
                        subType = ActivitySubType.INCOMING_REQUEST,
                        peerNxId = contact.nxId,
                        groupId = null,
                        title = contact.effectiveDisplayName,
                        body = contact.introMessage?.takeIf { it.isNotBlank() } ?: "Wants to connect on NEXA",
                        metadataJson = null,
                        isRead = false,
                        actionState = ActivityActionState.PENDING,
                        createdAt = contact.createdAtTimestamp,
                        formattedTime = formatTime(contact.createdAtTimestamp),
                        dateGroupHeader = formatDateGroup(contact.createdAtTimestamp),
                        avatarUrl = contact.effectiveAvatarUrl,
                        rawRequestDto = null,
                        rawContactEntity = contact
                    )
                )
            }
        }

        // 2. Map outgoing requests to UI models
        contactUi.pendingSent.forEach { contact ->
            items.add(
                ActivityItemUiModel(
                    id = "req_out_${contact.nxId}",
                    category = ActivityCategory.REQUESTS,
                    subType = ActivitySubType.OUTGOING_REQUEST,
                    peerNxId = contact.nxId,
                    groupId = null,
                    title = contact.effectiveDisplayName,
                    body = contact.introMessage?.takeIf { it.isNotBlank() }
                        ?.let { "⏳ Request Sent · Waiting for ${contact.effectiveDisplayName} to accept · \"$it\"" }
                        ?: "⏳ Request Sent · Waiting for ${contact.effectiveDisplayName} to accept",
                    metadataJson = null,
                    isRead = true,
                    actionState = ActivityActionState.PENDING,
                    createdAt = contact.createdAtTimestamp,
                    formattedTime = formatTime(contact.createdAtTimestamp),
                    dateGroupHeader = formatDateGroup(contact.createdAtTimestamp),
                    avatarUrl = contact.effectiveAvatarUrl,
                    rawRequestDto = null,
                    rawContactEntity = contact
                )
            )
        }

        // 3. Map DB notifications
        notifications.forEach { notif ->
            items.add(
                ActivityItemUiModel(
                    id = notif.id,
                    category = notif.category,
                    subType = notif.subType,
                    peerNxId = notif.peerNxId,
                    groupId = notif.groupId,
                    title = notif.title,
                    body = notif.body,
                    metadataJson = notif.metadataJson,
                    isRead = notif.isRead,
                    actionState = notif.actionState,
                    createdAt = notif.createdAt,
                    formattedTime = formatTime(notif.createdAt),
                    dateGroupHeader = formatDateGroup(notif.createdAt),
                    avatarUrl = null
                )
            )
        }

        // 4. Filter according to selected filter tab & sub-filter
        val filtered = when (filterTab) {
            ActivityFilterTab.ALL -> items
            ActivityFilterTab.REQUESTS -> {
                items.filter { item ->
                    item.category == ActivityCategory.REQUESTS &&
                        if (subFilter == RequestSubFilter.INCOMING) {
                            item.subType == ActivitySubType.INCOMING_REQUEST ||
                                item.subType == ActivitySubType.FOLLOW_REQUEST_RECEIVED ||
                                item.subType == ActivitySubType.FOLLOW_CREATED ||
                                item.subType == ActivitySubType.FOLLOW_REQUEST_ACCEPTED ||
                                (item.subType == ActivitySubType.CONNECTION_ACCEPTED && item.title.startsWith("✓"))
                        } else {
                            item.subType == ActivitySubType.OUTGOING_REQUEST ||
                                (item.subType == ActivitySubType.CONNECTION_ACCEPTED && !item.title.startsWith("✓"))
                        }
                }
            }
            ActivityFilterTab.GROUPS -> items.filter { it.category == ActivityCategory.GROUPS }
            ActivityFilterTab.PRIVACY_GHOST -> items.filter { it.category == ActivityCategory.PRIVACY_GHOST }
            ActivityFilterTab.FILES_SECURITY -> items.filter { it.category == ActivityCategory.FILES_SECURITY }
            ActivityFilterTab.CALLS -> items.filter { it.category == ActivityCategory.CALLS }
        }

        // Sort descending by timestamp
        filtered.sortedByDescending { it.createdAt }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun selectFilterTab(tab: ActivityFilterTab) {
        _selectedFilterTab.value = tab
    }

    fun selectRequestSubFilter(subFilter: RequestSubFilter) {
        _selectedRequestSubFilter.value = subFilter
    }

    fun markAllAsRead() {
        viewModelScope.launch {
            notificationRepository.markAllAsRead()
        }
    }

    fun clearReadHistory() {
        viewModelScope.launch {
            // Clears acknowledged informational notifications, preserving pending requests
            notificationRepository.clearReadHistory()
        }
    }

    fun markItemRead(id: String) {
        if (!id.startsWith("req_")) {
            viewModelScope.launch {
                notificationRepository.markAsRead(id)
            }
        }
    }

    fun acceptIncomingRequest(item: ActivityItemUiModel) {
        if (item.subType == ActivitySubType.FOLLOW_REQUEST_RECEIVED) {
            val followerNxId = item.peerNxId ?: return
            viewModelScope.launch {
                followRepository?.acceptFollowRequest(followerNxId)
            }
            return
        }
        val contact = item.rawContactEntity ?: return
        val req = item.rawRequestDto
        if (req != null) {
            contactViewModel.acceptConnectionRequest(req.id, contact)
        } else {
            contactViewModel.acceptRequest(contact)
        }
    }

    fun declineIncomingRequest(item: ActivityItemUiModel) {
        if (item.subType == ActivitySubType.FOLLOW_REQUEST_RECEIVED) {
            val followerNxId = item.peerNxId ?: return
            viewModelScope.launch {
                followRepository?.rejectFollowRequest(followerNxId)
            }
            return
        }
        val req = item.rawRequestDto
        val senderNxId = item.peerNxId ?: req?.senderNxId ?: return
        if (req != null) {
            contactViewModel.rejectConnectionRequest(req.id, senderNxId)
        } else {
            contactViewModel.rejectContact(senderNxId)
        }
    }

    fun cancelOutgoingRequest(item: ActivityItemUiModel) {
        val nxId = item.peerNxId ?: return
        contactViewModel.cancelOutgoingPeerRequest(nxId, item.rawRequestDto?.id)
        viewModelScope.launch {
            runCatching { followRepository?.unfollowUser(nxId) }
            runCatching { notificationRepository.deleteNotification("follow_out_$nxId") }
            runCatching { notificationRepository.deleteNotification("follow_out_${nxId.uppercase()}") }
        }
    }

    class Factory(
        private val notificationRepository: ActivityNotificationRepository,
        private val contactViewModel: ContactViewModel,
        private val followRepository: FollowRepository? = null
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return ActivityCenterViewModel(notificationRepository, contactViewModel, followRepository) as T
        }
    }
}

private fun formatTime(timestamp: Long): String {
    val sdf = SimpleDateFormat("h:mm a", Locale.getDefault())
    return sdf.format(Date(timestamp))
}

private fun formatDateGroup(timestamp: Long): String {
    val now = Calendar.getInstance()
    val time = Calendar.getInstance().apply { timeInMillis = timestamp }

    return when {
        now.get(Calendar.YEAR) == time.get(Calendar.YEAR) &&
            now.get(Calendar.DAY_OF_YEAR) == time.get(Calendar.DAY_OF_YEAR) -> {
            "TODAY"
        }
        now.get(Calendar.YEAR) == time.get(Calendar.YEAR) &&
            now.get(Calendar.DAY_OF_YEAR) - time.get(Calendar.DAY_OF_YEAR) == 1 -> {
            "YESTERDAY"
        }
        else -> {
            SimpleDateFormat("EEEE, d MMMM yyyy", Locale.getDefault()).format(Date(timestamp)).uppercase(Locale.getDefault())
        }
    }
}
