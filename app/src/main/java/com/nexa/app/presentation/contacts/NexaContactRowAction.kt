package com.nexa.app.presentation.contacts

import com.nexa.app.data.local.entity.ContactEntity
import com.nexa.app.data.local.entity.ContactStatus
import com.nexa.app.data.remote.dto.ConnectionRequestItemDto
import com.nexa.app.domain.manager.RequestEntrySource
import com.nexa.app.domain.manager.UnifiedConnectionRequestManager
import com.nexa.app.domain.manager.UnifiedRequestOutcome
import com.nexa.app.domain.repository.ContactRepository
import com.nexa.app.domain.repository.FollowRepository

enum class NexaContactRowActionState(val label: String) {
    FOLLOW("+ Follow"),
    REQUEST_SENT("⏳ Request Sent"),
    CHAT("Chat")
}

/**
 * Resolves the exact right-side inline pill state for a registered NEXA contact row
 * on `ContactListScreen` and performs the inline one-tap `+ Follow` dispatch without
 * opening an intermediate popup.
 */
object NexaContactsActionEvaluator {

    fun resolveRowActionState(
        nxId: String?,
        mutualContacts: List<ContactEntity>,
        pendingSentContacts: List<ContactEntity>,
        outgoingRequests: List<ConnectionRequestItemDto> = emptyList(),
        activeFollowingNxIds: Set<String> = emptySet(),
        activeChatParticipantNxIds: Set<String> = emptySet(),
        locallySentRequestNxIds: Set<String> = emptySet()
    ): NexaContactRowActionState {
        val clean = nxId?.trim().orEmpty()
        if (clean.isBlank()) return NexaContactRowActionState.FOLLOW

        val isConnected = mutualContacts.any {
            it.nxId.equals(clean, ignoreCase = true) &&
                (it.status == ContactStatus.MUTUAL_FRIEND || it.status == ContactStatus.CONTACT_VERIFIED)
        }
        val hasActiveChat = activeChatParticipantNxIds.any { it.equals(clean, ignoreCase = true) }
        val isFollowing = activeFollowingNxIds.any { it.equals(clean, ignoreCase = true) }
        val isRequestPending = locallySentRequestNxIds.any { it.equals(clean, ignoreCase = true) } ||
            pendingSentContacts.any {
                it.nxId.equals(clean, ignoreCase = true) && it.status == ContactStatus.REQUEST_SENT
            } ||
            outgoingRequests.any { it.recipientNxId.equals(clean, ignoreCase = true) }

        return when {
            isConnected || hasActiveChat || (isFollowing && !isRequestPending) -> NexaContactRowActionState.CHAT
            isRequestPending -> NexaContactRowActionState.REQUEST_SENT
            else -> NexaContactRowActionState.FOLLOW
        }
    }

    suspend fun executeInlineFollowOutcome(
        nxId: String,
        displayName: String,
        avatarUrl: String?,
        followRepository: FollowRepository?,
        contactRepository: ContactRepository?,
        requestManager: UnifiedConnectionRequestManager? = null
    ): Result<Pair<NexaContactRowActionState, UnifiedRequestOutcome>> {
        val manager = requestManager ?: UnifiedConnectionRequestManager(
            contactRepository = contactRepository,
            followRepository = followRepository
        )
        val res = manager.dispatchRequest(
            targetNxId = nxId,
            displayName = displayName,
            avatarUrl = avatarUrl,
            source = RequestEntrySource.CONTACTS_LIST
        )
        return res.map { outcome ->
            val state = if (outcome.isMutual ||
                outcome.resultingStatus == ContactStatus.MUTUAL_FRIEND ||
                outcome.resultingStatus == ContactStatus.CONTACT_VERIFIED
            ) {
                NexaContactRowActionState.CHAT
            } else {
                NexaContactRowActionState.REQUEST_SENT
            }
            state to outcome
        }
    }

    suspend fun executeInlineFollow(
        nxId: String,
        displayName: String,
        avatarUrl: String?,
        followRepository: FollowRepository?,
        contactRepository: ContactRepository?,
        requestManager: UnifiedConnectionRequestManager? = null
    ): Result<NexaContactRowActionState> =
        executeInlineFollowOutcome(
            nxId = nxId,
            displayName = displayName,
            avatarUrl = avatarUrl,
            followRepository = followRepository,
            contactRepository = contactRepository,
            requestManager = requestManager
        ).map { it.first }
}
