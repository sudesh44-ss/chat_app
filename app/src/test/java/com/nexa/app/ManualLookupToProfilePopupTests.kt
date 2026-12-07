package com.nexa.app

import com.nexa.app.data.local.entity.ContactEntity
import com.nexa.app.data.local.entity.ContactStatus
import com.nexa.app.data.local.entity.FollowEdgeStatus
import com.nexa.app.data.local.preferences.FollowDiscoveryPolicy
import com.nexa.app.data.remote.dto.ConnectionRequestItemDto
import com.nexa.app.data.remote.dto.DiscoveredUserDto
import com.nexa.app.data.remote.dto.FollowStatsDto
import com.nexa.app.data.remote.dto.FollowUserProfileDto
import com.nexa.app.domain.model.DeviceContact
import com.nexa.app.domain.repository.ContactRepository
import com.nexa.app.domain.repository.FollowRepository
import com.nexa.app.domain.repository.NexaUserLookupResult
import com.nexa.app.domain.repository.PeerFollowSummary
import com.nexa.app.presentation.dashboard.components.NewEncryptedConversationValidator
import com.nexa.app.presentation.qr.QrFollowActionState
import com.nexa.app.presentation.qr.QrProfilePrivacyEvaluator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ManualLookupToProfilePopupTests {

    private class TrackingContactRepository(
        private val existingContact: ContactEntity? = null
    ) : ContactRepository {
        val updatedNicknames = mutableMapOf<String, String?>()

        override suspend fun loadDeviceContacts(): Result<List<DeviceContact>> = Result.success(emptyList())
        override suspend fun syncPendingRequests(): Int = 0
        override suspend fun lookupSinglePhone(phoneNumber: String): Result<DeviceContact?> = Result.success(null)
        override suspend fun sendFriendRequest(targetNxId: String, introMessage: String?): Result<Unit> = Result.success(Unit)
        override suspend fun acceptFriendRequest(contact: ContactEntity): Result<Unit> = Result.success(Unit)
        override suspend fun rejectOrBlockContact(nxId: String, block: Boolean): Result<Unit> = Result.success(Unit)
        override suspend fun setContactNickname(nxId: String, customNickname: String?): Result<Unit> {
            updatedNicknames[nxId] = customNickname
            return Result.success(Unit)
        }
        override suspend fun getContact(nxId: String): ContactEntity? = existingContact?.takeIf { it.nxId == nxId }
        override fun getContactsByStatus(status: ContactStatus): Flow<List<ContactEntity>> = flowOf(emptyList())
        override fun getPendingCount(): Flow<Int> = flowOf(0)
        override fun getAllContacts(): Flow<List<ContactEntity>> = flowOf(emptyList())
        override fun searchContacts(query: String): Flow<List<ContactEntity>> = flowOf(emptyList())
        override suspend fun discoverUser(nxId: String): Result<DiscoveredUserDto> = Result.failure(UnsupportedOperationException())
        override suspend fun getIncomingConnectionRequests(): Result<List<ConnectionRequestItemDto>> = Result.success(emptyList())
        override suspend fun getOutgoingConnectionRequests(): Result<List<ConnectionRequestItemDto>> = Result.success(emptyList())
    }

    private class FakeLookupFollowRepo(
        private val nextFollowStatus: String = FollowEdgeStatus.PENDING_APPROVAL
    ) : FollowRepository {
        var followedNxIds = mutableListOf<Pair<String, String?>>()
        private val flow = MutableStateFlow(PeerFollowSummary(targetNxId = "NX-29AB731Q"))

        override fun observeFollowSummary(targetNxId: String): Flow<PeerFollowSummary> = flow
        override fun observeActiveFollowingIds(): Flow<List<String>> = flowOf(emptyList())
        override suspend fun isMutualFollow(peerNxId: String): Boolean = false
        override suspend fun refreshFollowStats(targetNxId: String): Result<FollowStatsDto> =
            Result.success(FollowStatsDto(nxId = targetNxId, followStatus = FollowEdgeStatus.NONE))
        override suspend fun followUser(targetNxId: String, displayName: String?, avatarUrl: String?): Result<FollowStatsDto> {
            followedNxIds.add(targetNxId to displayName)
            return Result.success(
                FollowStatsDto(
                    nxId = targetNxId,
                    followersCount = if (nextFollowStatus == FollowEdgeStatus.ACTIVE) 1 else 0,
                    isFollowing = nextFollowStatus == FollowEdgeStatus.ACTIVE,
                    followStatus = nextFollowStatus
                )
            )
        }
        override suspend fun unfollowUser(targetNxId: String): Result<FollowStatsDto> = Result.success(FollowStatsDto(targetNxId))
        override suspend fun fetchFollowers(targetNxId: String): Result<List<FollowUserProfileDto>> = Result.success(emptyList())
        override suspend fun fetchFollowing(targetNxId: String): Result<List<FollowUserProfileDto>> = Result.success(emptyList())
        override suspend fun syncIncomingFollowRequests(): Result<List<FollowUserProfileDto>> = Result.success(emptyList())
        override suspend fun acceptFollowRequest(followerNxId: String): Result<FollowStatsDto> = Result.success(FollowStatsDto(followerNxId))
        override suspend fun rejectFollowRequest(followerNxId: String): Result<Unit> = Result.success(Unit)
        override suspend fun syncMyFollowGraph(): Result<Unit> = Result.success(Unit)
        override suspend fun updateMyFollowPolicy(policy: FollowDiscoveryPolicy) = Result.success(policy)
        override suspend fun syncMyFollowPolicy() = Result.success(FollowDiscoveryPolicy.EVERYONE)
        override suspend fun handleRealtimeFollowEvent(eventType: String, payloadJson: String): Boolean = false
    }

    @Test
    fun validator_enablesFindAndConnect_whenEitherNxIdOrPhoneProvided() {
        assertFalse(NewEncryptedConversationValidator.canStartConversation("", ""))
        assertTrue(NewEncryptedConversationValidator.canStartConversation("NX-29AB731Q", ""))
        assertTrue(NewEncryptedConversationValidator.canStartConversation("", "+919876543210"))
    }

    @Test
    fun manualLookup_customEnteredDisplayNameOverridesRegisteredAndLocalNames_andHidesUnsharedPhone() = runTest {
        val found = NexaUserLookupResult.Found(
            nxId = "NX-29AB731Q",
            displayName = "Ravi Registered",
            avatarUrl = "https://cdn.example/ravi.jpg",
            bio = "Zero-knowledge architect",
            phoneNumber = "+919876543210",
            isPhoneSharedByPeer = false,
            photoVisibility = "EVERYONE",
            aboutVisibility = "EVERYONE"
        )
        val contactRepo = TrackingContactRepository(
            existingContact = ContactEntity(
                nxId = "NX-29AB731Q",
                displayName = "Ravi Registered",
                deviceContactName = "Ravi Saved Local",
                publicKeyHex = "aa"
            )
        )
        val followRepo = FakeLookupFollowRepo()

        // Case 1: Sender typed custom Display Name -> overrides registered & local names
        val previewWithCustomName = QrProfilePrivacyEvaluator.resolveFromManualLookup(
            found = found,
            enteredDisplayName = "  Rahul Office  ",
            contactRepository = contactRepo,
            followRepository = followRepo,
            isPhoneMatchedInLocalBook = false
        )
        assertEquals("Rahul Office", previewWithCustomName.displayName)
        assertEquals("Ravi Registered", previewWithCustomName.registeredName)
        assertEquals("NX-29AB731Q", previewWithCustomName.nxId)
        assertNull("Unshared phone number must remain hidden", previewWithCustomName.visiblePhoneNumber)
        assertEquals("Zero-knowledge architect", previewWithCustomName.visibleAboutText)
        assertEquals(QrFollowActionState.FOLLOW, previewWithCustomName.followActionState)

        // Case 2: Blank custom name -> falls back to 3-tier hierarchy (Saved Local -> Registered)
        val previewWithoutCustomName = QrProfilePrivacyEvaluator.resolveFromManualLookup(
            found = found,
            enteredDisplayName = "",
            contactRepository = contactRepo,
            followRepository = followRepo,
            isPhoneMatchedInLocalBook = false
        )
        assertEquals("Ravi Saved Local", previewWithoutCustomName.displayName)
    }

    @Test
    fun manualLookup_followSavesCustomNicknameAndTransitionsToRequestSentInPlace() = runTest {
        val found = NexaUserLookupResult.Found(
            nxId = "NX-29AB731Q",
            displayName = "Ravi",
            avatarUrl = "https://cdn.example/ravi.jpg",
            bio = "About Ravi"
        )
        val contactRepo = TrackingContactRepository()
        val followRepo = FakeLookupFollowRepo(nextFollowStatus = FollowEdgeStatus.PENDING_APPROVAL)

        val initialPreview = QrProfilePrivacyEvaluator.resolveFromManualLookup(
            found = found,
            enteredDisplayName = "Rahul Office",
            contactRepository = contactRepo,
            followRepository = followRepo,
            isPhoneMatchedInLocalBook = false
        )
        assertEquals("+ Follow", initialPreview.followActionState.buttonLabel)

        val afterFollowRes = QrProfilePrivacyEvaluator.performPopupFollow(
            preview = initialPreview,
            followRepository = followRepo,
            contactRepository = contactRepo
        )
        assertTrue(afterFollowRes.isSuccess)
        val updatedPreview = afterFollowRes.getOrThrow()

        assertEquals(QrFollowActionState.REQUEST_SENT, updatedPreview.followActionState)
        assertEquals("✓ Request Sent", updatedPreview.followActionState.buttonLabel)
        assertEquals("Rahul Office", contactRepo.updatedNicknames["NX-29AB731Q"])
        assertEquals("NX-29AB731Q" to "Rahul Office", followRepo.followedNxIds.single())
    }
}
