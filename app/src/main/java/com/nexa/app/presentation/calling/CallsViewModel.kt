package com.nexa.app.presentation.calling

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.nexa.app.data.local.dao.CallDao
import com.nexa.app.data.local.entity.CallDirection
import com.nexa.app.data.local.entity.CallHistoryStatus
import com.nexa.app.domain.repository.AuthRepository
import com.nexa.app.domain.repository.ContactRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

enum class CallFilter {
    ALL,
    MISSED,
    VOICE,
    VIDEO
}

data class CallUiItem(
    val callId: String,
    val peerNxId: String,
    val displayName: String,
    val avatarUrl: String?,
    val deviceContactPhotoUri: String?,
    val isVideo: Boolean,
    val direction: CallDirection,
    val status: CallHistoryStatus,
    val durationSeconds: Int,
    val timestamp: Long,
    val formattedTimestamp: String,
    val durationText: String,
    val isSeenByUser: Boolean
)

class CallsViewModel(
    private val callDao: CallDao,
    private val contactRepository: ContactRepository?,
    val authRepository: AuthRepository?
) : ViewModel() {

    private val _selectedFilter = MutableStateFlow(CallFilter.ALL)
    val selectedFilter: StateFlow<CallFilter> = _selectedFilter.asStateFlow()

    private val callsFlow = callDao.getAllCalls()
    private val contactsFlow = contactRepository?.getAllContacts() ?: flowOf(emptyList())

    val allContacts: StateFlow<List<com.nexa.app.data.local.entity.ContactEntity>> = contactsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val unreadMissedCallsCount: StateFlow<Int> = callDao.getUnseenMissedCallsCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val filteredCalls: StateFlow<List<CallUiItem>> = combine(
        callsFlow,
        contactsFlow,
        _selectedFilter
    ) { calls, contacts, filter ->
        val contactMap = contacts.associateBy { it.nxId }
        val mapped = calls.map { entity ->
            val contact = contactMap[entity.peerNxId]
            val resolvedName = contact?.effectiveDisplayName ?: entity.peerNxId.take(8)
            val avatar = contact?.effectiveAvatarUrl
            val photo = contact?.deviceContactPhotoUri

            CallUiItem(
                callId = entity.callId,
                peerNxId = entity.peerNxId,
                displayName = resolvedName,
                avatarUrl = avatar,
                deviceContactPhotoUri = photo,
                isVideo = entity.isVideo,
                direction = entity.direction,
                status = entity.status,
                durationSeconds = entity.durationSeconds,
                timestamp = entity.timestamp,
                formattedTimestamp = formatCallTimestamp(entity.timestamp),
                durationText = formatCallDuration(entity.status, entity.durationSeconds),
                isSeenByUser = entity.isSeenByUser
            )
        }

        when (filter) {
            CallFilter.ALL -> mapped
            CallFilter.MISSED -> mapped.filter { it.status == CallHistoryStatus.MISSED }
            CallFilter.VOICE -> mapped.filter { !it.isVideo }
            CallFilter.VIDEO -> mapped.filter { it.isVideo }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun setFilter(filter: CallFilter) {
        _selectedFilter.value = filter
    }

    fun markMissedCallsAsSeen() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                callDao.markMissedCallsAsSeen()
            } catch (e: Exception) {
                // Ignore
            }
        }
    }

    fun deleteCall(callId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                callDao.deleteCall(callId)
            } catch (e: Exception) {
                // Ignore
            }
        }
    }

    fun clearCallLog() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                callDao.clearAll()
            } catch (e: Exception) {
                // Ignore
            }
        }
    }

    class Factory(
        private val callDao: CallDao,
        private val contactRepository: ContactRepository?,
        private val authRepository: AuthRepository?
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return CallsViewModel(callDao, contactRepository, authRepository) as T
        }
    }
}

private fun formatCallTimestamp(timestamp: Long): String {
    val now = Calendar.getInstance()
    val callTime = Calendar.getInstance().apply { timeInMillis = timestamp }
    val timeFormat = SimpleDateFormat("h:mm a", Locale.getDefault())
    val formattedTime = timeFormat.format(Date(timestamp))

    return when {
        now.get(Calendar.YEAR) == callTime.get(Calendar.YEAR) &&
            now.get(Calendar.DAY_OF_YEAR) == callTime.get(Calendar.DAY_OF_YEAR) -> {
            "Today, $formattedTime"
        }
        now.get(Calendar.YEAR) == callTime.get(Calendar.YEAR) &&
            now.get(Calendar.DAY_OF_YEAR) - callTime.get(Calendar.DAY_OF_YEAR) == 1 -> {
            "Yesterday, $formattedTime"
        }
        now.get(Calendar.YEAR) == callTime.get(Calendar.YEAR) -> {
            val dateFormat = SimpleDateFormat("MMM d", Locale.getDefault())
            "${dateFormat.format(Date(timestamp))}, $formattedTime"
        }
        else -> {
            val dateFormat = SimpleDateFormat("MMM d, yyyy", Locale.getDefault())
            "${dateFormat.format(Date(timestamp))}, $formattedTime"
        }
    }
}

private fun formatCallDuration(status: CallHistoryStatus, durationSeconds: Int): String {
    return when (status) {
        CallHistoryStatus.MISSED -> "Missed"
        CallHistoryStatus.REJECTED -> "Declined"
        CallHistoryStatus.BUSY -> "Busy"
        CallHistoryStatus.FAILED -> "Failed"
        CallHistoryStatus.COMPLETED -> {
            val mins = durationSeconds / 60
            val secs = durationSeconds % 60
            if (mins > 0) "${mins} min ${secs} sec" else "${secs} sec"
        }
    }
}
