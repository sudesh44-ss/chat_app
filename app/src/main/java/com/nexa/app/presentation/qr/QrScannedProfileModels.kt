package com.nexa.app.presentation.qr

import com.nexa.app.core.identity.PeerIdentityResolver
import com.nexa.app.core.qr.QrPeerPayload
import com.nexa.app.data.local.entity.ContactEntity
import com.nexa.app.data.local.entity.ContactStatus
import com.nexa.app.data.local.entity.FollowEdgeStatus
import com.nexa.app.data.remote.dto.UserResolveDto
import com.nexa.app.domain.manager.RequestEntrySource
import com.nexa.app.domain.manager.UnifiedConnectionRequestManager
import com.nexa.app.domain.repository.ContactRepository
import com.nexa.app.domain.repository.FollowRepository
import com.nexa.app.domain.repository.NexaUserLookupResult
import kotlinx.coroutines.flow.firstOrNull

enum class QrFollowActionState(val buttonLabel: String) {
    FOLLOW("+ Follow"),
    REQUEST_SENT("✓ Request Sent"),
    FOLLOWING("✓ Following"),
    MUTUAL("⇄ Mutual")
}

data class QrScannedProfilePreview(
    val nxId: String,
    val displayName: String,
    val registeredName: String,
    val visibleAvatarUrl: String?,
    val visiblePhoneNumber: String?,
    val visibleAboutText: String?,
    val followActionState: QrFollowActionState = QrFollowActionState.FOLLOW,
    val isPhoneInLocalAddressBook: Boolean = false,
    val isPhoneSharedByPeer: Boolean = false,
    val customEnteredName: String? = null,
    val rawPeerPayload: QrPeerPayload? = null,
    val confirmationToast: String? = null
)

object QrProfilePrivacyEvaluator {

    fun isVisibleUnderPolicy(
        visibilityPolicy: String?,
        isLocalOrConnected: Boolean
    ): Boolean = when (visibilityPolicy?.trim()?.uppercase()) {
        "NOBODY" -> false
        "CONTACTS", "CONTACTS_ONLY", "MY_CONTACTS" -> isLocalOrConnected
        else -> true
    }

    fun resolve(
        nxId: String,
        lookup: UserResolveDto?,
        fallbackName: String,
        localContact: ContactEntity?,
        isPhoneInLocalAddressBook: Boolean,
        followStatus: String = FollowEdgeStatus.NONE,
        isMutualFollow: Boolean = false,
        enteredDisplayName: String? = null,
        rawPeerPayload: QrPeerPayload? = null
    ): QrScannedProfilePreview {
        val registeredName = lookup?.name?.takeIf { it.isNotBlank() }
            ?: localContact?.displayName?.takeIf { it.isNotBlank() }
            ?: fallbackName.ifBlank { nxId }

        val customOverride = enteredDisplayName?.trim()?.takeIf { it.isNotBlank() }
        val resolvedIdentity = PeerIdentityResolver.resolveIdentityDisplay(
            customNickname = customOverride ?: localContact?.customNickname,
            deviceContactName = localContact?.deviceContactName,
            originalRegisteredName = registeredName,
            nxId = nxId
        )
        val primaryDisplayName = customOverride ?: resolvedIdentity.primaryDisplayName

        val matchedLocalBook = isPhoneInLocalAddressBook || (localContact?.isPhoneInLocalAddressBook == true)
        val sharedByPeer = (lookup?.isPhoneSharedByPeer == true) || (localContact?.isPhoneSharedByPeer == true)
        val isFriendOrContact = matchedLocalBook || (lookup?.isFriend == true)

        val candidateAvatar = lookup?.avatarUrl ?: localContact?.effectiveAvatarUrl
        val visibleAvatar = if (isVisibleUnderPolicy(lookup?.photoVisibility, isFriendOrContact)) {
            candidateAvatar?.takeIf { it.isNotBlank() }
        } else {
            null
        }

        val candidatePhone = lookup?.phoneNumber?.takeIf { it.isNotBlank() }
            ?: localContact?.phoneNumber?.takeIf { it.isNotBlank() }
        val visiblePhone = if (matchedLocalBook || sharedByPeer) candidatePhone else null

        val candidateAbout = lookup?.bio?.takeIf { it.isNotBlank() }
        val visibleAbout = if (isVisibleUnderPolicy(lookup?.aboutVisibility, isFriendOrContact)) {
            candidateAbout
        } else {
            null
        }

        val actionState = when {
            isMutualFollow -> QrFollowActionState.MUTUAL
            followStatus == FollowEdgeStatus.PENDING_APPROVAL -> QrFollowActionState.REQUEST_SENT
            followStatus == FollowEdgeStatus.ACTIVE -> QrFollowActionState.FOLLOWING
            else -> QrFollowActionState.FOLLOW
        }

        return QrScannedProfilePreview(
            nxId = nxId,
            displayName = primaryDisplayName,
            registeredName = registeredName,
            visibleAvatarUrl = visibleAvatar,
            visiblePhoneNumber = visiblePhone,
            visibleAboutText = visibleAbout,
            followActionState = actionState,
            isPhoneInLocalAddressBook = matchedLocalBook,
            isPhoneSharedByPeer = sharedByPeer,
            customEnteredName = customOverride,
            rawPeerPayload = rawPeerPayload
        )
    }

    suspend fun resolveFromManualLookup(
        found: NexaUserLookupResult.Found,
        enteredDisplayName: String?,
        contactRepository: ContactRepository?,
        followRepository: FollowRepository?,
        isPhoneMatchedInLocalBook: Boolean = false
    ): QrScannedProfilePreview {
        val localContact = runCatching { contactRepository?.getContact(found.nxId) }.getOrNull()
        val refreshedStats = runCatching { followRepository?.refreshFollowStats(found.nxId)?.getOrNull() }.getOrNull()
        val summary = runCatching { followRepository?.observeFollowSummary(found.nxId)?.firstOrNull() }.getOrNull()

        val dto = UserResolveDto(
            nxId = found.nxId,
            name = found.displayName,
            avatarUrl = found.avatarUrl,
            bio = found.bio,
            isFriend = found.isFriend,
            isSelf = false,
            publicKeyHex = found.publicKeyHex,
            phoneNumber = found.phoneNumber,
            isPhoneSharedByPeer = found.isPhoneSharedByPeer,
            photoVisibility = found.photoVisibility,
            aboutVisibility = found.aboutVisibility
        )

        return resolve(
            nxId = found.nxId,
            lookup = dto,
            fallbackName = found.displayName.ifBlank { found.nxId },
            localContact = localContact,
            isPhoneInLocalAddressBook = isPhoneMatchedInLocalBook || (localContact?.isPhoneInLocalAddressBook == true),
            followStatus = refreshedStats?.followStatus ?: summary?.followStatus ?: FollowEdgeStatus.NONE,
            isMutualFollow = refreshedStats?.isMutual ?: summary?.isMutual ?: false,
            enteredDisplayName = enteredDisplayName
        )
    }

    suspend fun performPopupFollow(
        preview: QrScannedProfilePreview,
        followRepository: FollowRepository?,
        contactRepository: ContactRepository?,
        requestManager: UnifiedConnectionRequestManager? = null,
        source: RequestEntrySource = RequestEntrySource.QR_SCAN
    ): Result<QrScannedProfilePreview> {
        val manager = requestManager ?: UnifiedConnectionRequestManager(
            contactRepository = contactRepository,
            followRepository = followRepository
        )
        val dispatchRes = manager.dispatchRequest(
            targetNxId = preview.nxId,
            displayName = preview.displayName,
            avatarUrl = preview.visibleAvatarUrl,
            customNickname = preview.customEnteredName,
            source = source
        )
        if (dispatchRes.isFailure) {
            return Result.failure(dispatchRes.exceptionOrNull() ?: Exception("Failed to follow user"))
        }

        val outcome = dispatchRes.getOrThrow()
        val nextAction = when {
            outcome.isMutual -> QrFollowActionState.MUTUAL
            outcome.resultingStatus == ContactStatus.MUTUAL_FRIEND ||
                outcome.resultingStatus == ContactStatus.CONTACT_VERIFIED -> QrFollowActionState.FOLLOWING
            else -> QrFollowActionState.REQUEST_SENT
        }

        return Result.success(
            preview.copy(
                followActionState = nextAction,
                confirmationToast = outcome.confirmationToast
            )
        )
    }

    /**
     * Returns true ONLY if peer has an active connection in NEXA DB (or mutual follow).
     * Explicitly overrides raw phone-number matching after Unfollow so reconnecting
     * routes back through the Profile Preview Popup (+ Follow -> Request Sent -> Accept).
     */
    fun isPeerActivelyConnectedInNexa(
        nxId: String?,
        mutualContacts: List<ContactEntity>,
        isMutualFollow: Boolean = false
    ): Boolean {
        val clean = nxId?.trim().orEmpty()
        if (clean.isBlank()) return false
        if (isMutualFollow) return true
        return mutualContacts.any {
            it.nxId.equals(clean, ignoreCase = true) &&
                (it.status == ContactStatus.MUTUAL_FRIEND || it.status == ContactStatus.CONTACT_VERIFIED)
        }
    }
}
