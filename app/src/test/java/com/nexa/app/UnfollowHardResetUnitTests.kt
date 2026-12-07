package com.nexa.app

import com.nexa.app.data.local.dao.UnfollowPurgeDao
import com.nexa.app.data.local.entity.ContactEntity
import com.nexa.app.data.local.entity.ContactStatus
import com.nexa.app.data.local.entity.FollowEdgeStatus
import com.nexa.app.data.local.preferences.FollowDiscoveryPolicy
import com.nexa.app.data.remote.dto.ConnectionRequestItemDto
import com.nexa.app.data.remote.dto.DiscoveredUserDto
import com.nexa.app.data.remote.dto.FollowStatsDto
import com.nexa.app.data.remote.dto.FollowUserProfileDto
import com.nexa.app.data.repository.UnfollowResetManager
import com.nexa.app.domain.model.DeviceContact
import com.nexa.app.domain.repository.ContactRepository
import com.nexa.app.domain.repository.FollowRepository
import com.nexa.app.domain.repository.NexaUserLookupResult
import com.nexa.app.domain.repository.PeerFollowSummary
import com.nexa.app.presentation.qr.QrFollowActionState
import com.nexa.app.presentation.qr.QrProfilePrivacyEvaluator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UnfollowHardResetUnitTests {

    private val dispatcher = StandardTestDispatcher()

    private class FakeUnfollowPurgeDao : UnfollowPurgeDao {
        val directChats = mutableMapOf("NX-BOB0001" to listOf("dm_alice_bob"))
        val chatsRemaining = mutableSetOf("dm_alice_bob", "GRP-WORK-1")
        val messagesRemaining = mutableMapOf("dm_alice_bob" to 12, "GRP-WORK-1" to 4)
        val pinnedCount = mutableMapOf("dm_alice_bob" to 2)
        val draftsRemaining = mutableSetOf("dm_alice_bob")
        val transfersRemaining = mutableSetOf("dm_alice_bob")
        val attachmentsRemaining = mutableSetOf("dm_alice_bob")
        val reactionsRemaining = mutableSetOf("dm_alice_bob")
        val receiptsRemaining = mutableSetOf("dm_alice_bob")
        val scheduledRemaining = mutableSetOf("dm_alice_bob")
        val seqStateRemaining = mutableSetOf("dm_alice_bob")
        val reorderRemaining = mutableSetOf("dm_alice_bob")
        val ratchetSessions = mutableSetOf("NX-BOB0001")
        val skippedKeys = mutableSetOf("NX-BOB0001")
        val smsSessions = mutableSetOf("NX-BOB0001")
        val contacts = mutableSetOf("NX-BOB0001")
        val followEdges = mutableSetOf("NX-BOB0001")
        val followStats = mutableSetOf("NX-BOB0001")

        override suspend fun getDirectConversationIdsForPeer(peerNxId: String): List<String> =
            directChats[peerNxId].orEmpty()

        override suspend fun getTransferLocalUris(conversationId: String): List<String> =
            if (conversationId == "dm_alice_bob") listOf("/data/user/0/com.nexa.app/files/vault/photo_1.enc") else emptyList()

        override suspend fun getTransferQuarantinePaths(conversationId: String): List<String> =
            if (conversationId == "dm_alice_bob") listOf("/data/user/0/com.nexa.app/cache/quarantine_1.bin") else emptyList()

        override suspend fun getAttachmentLocalPaths(conversationId: String): List<String> =
            if (conversationId == "dm_alice_bob") listOf("file:///data/user/0/com.nexa.app/files/media/att_1.jpg") else emptyList()

        override suspend fun getAttachmentThumbnailPaths(conversationId: String): List<String> =
            if (conversationId == "dm_alice_bob") listOf("/data/user/0/com.nexa.app/files/media/thumb_1.jpg") else emptyList()

        override suspend fun deleteAttachmentsForConversation(conversationId: String): Int =
            if (attachmentsRemaining.remove(conversationId)) 1 else 0

        override suspend fun deleteReactionsForConversation(conversationId: String): Int =
            if (reactionsRemaining.remove(conversationId)) 1 else 0

        override suspend fun deleteReceiptsForConversation(conversationId: String): Int =
            if (receiptsRemaining.remove(conversationId)) 1 else 0

        override suspend fun deleteTransfersForConversation(conversationId: String): Int =
            if (transfersRemaining.remove(conversationId)) 1 else 0

        override suspend fun deleteMessagesForConversation(conversationId: String): Int {
            pinnedCount.remove(conversationId)
            return messagesRemaining.remove(conversationId) ?: 0
        }

        override suspend fun deleteDraftForConversation(conversationId: String): Int =
            if (draftsRemaining.remove(conversationId)) 1 else 0

        override suspend fun deleteScheduledForConversation(conversationId: String): Int =
            if (scheduledRemaining.remove(conversationId)) 1 else 0

        override suspend fun deleteSequenceStateForConversation(conversationId: String): Int =
            if (seqStateRemaining.remove(conversationId)) 1 else 0

        override suspend fun deleteReorderEntriesForConversation(conversationId: String): Int =
            if (reorderRemaining.remove(conversationId)) 1 else 0

        override suspend fun deleteChatById(conversationId: String): Int =
            if (chatsRemaining.remove(conversationId)) 1 else 0

        override suspend fun deleteRatchetSessionForPeer(peerNxId: String): Int =
            if (ratchetSessions.remove(peerNxId)) 1 else 0

        override suspend fun deleteSkippedKeysForPeer(peerNxId: String): Int =
            if (skippedKeys.remove(peerNxId)) 1 else 0

        override suspend fun deleteSmsSessionForPeer(peerNxId: String): Int =
            if (smsSessions.remove(peerNxId)) 1 else 0

        override suspend fun deleteContactForPeer(peerNxId: String): Int =
            if (contacts.remove(peerNxId)) 1 else 0

        override suspend fun deleteAllFollowEdgesForPeer(peerNxId: String): Int =
            if (followEdges.remove(peerNxId)) 1 else 0

        override suspend fun deleteFollowStatsForPeer(peerNxId: String): Int =
            if (followStats.remove(peerNxId)) 1 else 0
    }

    private class FakeResetFollowRepo : FollowRepository {
        var unfollowedTarget: String? = null
        var followedTarget: String? = null
        override fun observeFollowSummary(targetNxId: String): Flow<PeerFollowSummary> =
            flowOf(PeerFollowSummary(targetNxId = targetNxId))
        override fun observeActiveFollowingIds(): Flow<List<String>> = flowOf(emptyList())
        override suspend fun isMutualFollow(peerNxId: String): Boolean = false
        override suspend fun refreshFollowStats(targetNxId: String): Result<FollowStatsDto> =
            Result.success(FollowStatsDto(targetNxId))
        override suspend fun followUser(targetNxId: String, displayName: String?, avatarUrl: String?): Result<FollowStatsDto> {
            followedTarget = targetNxId
            return Result.success(FollowStatsDto(targetNxId, followStatus = FollowEdgeStatus.ACTIVE))
        }
        override suspend fun unfollowUser(targetNxId: String): Result<FollowStatsDto> {
            unfollowedTarget = targetNxId
            return Result.success(FollowStatsDto(targetNxId, followStatus = FollowEdgeStatus.NONE))
        }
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

    private class FakeResetContactRepo : ContactRepository {
        val sentRequests = mutableListOf<String>()
        var savedContact: ContactEntity? = null

        override suspend fun loadDeviceContacts(): Result<List<DeviceContact>> = Result.success(emptyList())
        override suspend fun syncPendingRequests(): Int = 0
        override suspend fun lookupSinglePhone(phoneNumber: String): Result<DeviceContact?> = Result.success(null)
        override suspend fun sendFriendRequest(targetNxId: String, introMessage: String?): Result<Unit> {
            sentRequests.add(targetNxId)
            return Result.success(Unit)
        }
        override suspend fun acceptFriendRequest(contact: ContactEntity): Result<Unit> {
            savedContact = contact.copy(status = ContactStatus.MUTUAL_FRIEND)
            return Result.success(Unit)
        }
        override suspend fun rejectOrBlockContact(nxId: String, block: Boolean): Result<Unit> = Result.success(Unit)
        override suspend fun setContactNickname(nxId: String, customNickname: String?): Result<Unit> = Result.success(Unit)
        override suspend fun getContact(nxId: String): ContactEntity? = savedContact?.takeIf { it.nxId == nxId }
        override fun getContactsByStatus(status: ContactStatus): Flow<List<ContactEntity>> = flowOf(emptyList())
        override fun getPendingCount(): Flow<Int> = flowOf(0)
        override fun getAllContacts(): Flow<List<ContactEntity>> = flowOf(emptyList())
        override fun searchContacts(query: String): Flow<List<ContactEntity>> = flowOf(emptyList())
        override suspend fun discoverUser(nxId: String): Result<DiscoveredUserDto> = Result.failure(UnsupportedOperationException())
        override suspend fun getIncomingConnectionRequests(): Result<List<ConnectionRequestItemDto>> = Result.success(emptyList())
        override suspend fun getOutgoingConnectionRequests(): Result<List<ConnectionRequestItemDto>> = Result.success(emptyList())
    }

    @Test
    fun unfollowHardReset_purgesChatMediaPinsDraftsSequenceKeysAndHomeChatList() = runTest(dispatcher) {
        val purgeDao = FakeUnfollowPurgeDao()
        val followRepo = FakeResetFollowRepo()
        val deletedFiles = mutableListOf<String>()
        val manager = UnfollowResetManager(
            purgeDao = purgeDao,
            followRepository = followRepo,
            fileDeleter = { deletedFiles.add(it) },
            ioDispatcher = dispatcher
        )

        val result = manager.unfollowAndHardReset("NX-BOB0001")
        assertTrue(result.isSuccess)
        assertEquals("NX-BOB0001", followRepo.unfollowedTarget)

        // All 1:1 artifacts purged; group chats remain untouched
        assertFalse(purgeDao.chatsRemaining.contains("dm_alice_bob"))
        assertTrue(purgeDao.chatsRemaining.contains("GRP-WORK-1"))
        assertNull(purgeDao.messagesRemaining["dm_alice_bob"])
        assertEquals(4, purgeDao.messagesRemaining["GRP-WORK-1"])
        assertNull(purgeDao.pinnedCount["dm_alice_bob"])
        assertTrue(purgeDao.draftsRemaining.isEmpty())
        assertTrue(purgeDao.transfersRemaining.isEmpty())
        assertTrue(purgeDao.attachmentsRemaining.isEmpty())
        assertTrue(purgeDao.reactionsRemaining.isEmpty())
        assertTrue(purgeDao.receiptsRemaining.isEmpty())
        assertTrue(purgeDao.scheduledRemaining.isEmpty())
        assertTrue(purgeDao.seqStateRemaining.isEmpty())
        assertTrue(purgeDao.reorderRemaining.isEmpty())

        // All vault/media files shredded
        assertEquals(4, deletedFiles.size)

        // Session keys, SMS keys, Contact & Follow state wiped
        assertTrue(purgeDao.ratchetSessions.isEmpty())
        assertTrue(purgeDao.skippedKeys.isEmpty())
        assertTrue(purgeDao.smsSessions.isEmpty())
        assertTrue(purgeDao.contacts.isEmpty())
        assertTrue(purgeDao.followEdges.isEmpty())
        assertTrue(purgeDao.followStats.isEmpty())
    }

    @Test
    fun reconnectAfterUnfollow_evenWhenPhoneIsSavedInContacts_forcesProfilePopupAndFreshRequest() = runTest(dispatcher) {
        val purgeDao = FakeUnfollowPurgeDao()
        val followRepo = FakeResetFollowRepo()
        val contactRepo = FakeResetContactRepo()
        val manager = UnfollowResetManager(
            purgeDao = purgeDao,
            followRepository = followRepo,
            fileDeleter = {},
            ioDispatcher = dispatcher
        )

        manager.unfollowAndHardReset("NX-BOB0001")
        contactRepo.savedContact = null // Local contact relationship cleared

        // Even though Bob's phone number is STILL saved in device ContactsContract, NEXA does not treat him as connected
        assertFalse(
            QrProfilePrivacyEvaluator.isPeerActivelyConnectedInNexa(
                nxId = "NX-BOB0001",
                mutualContacts = emptyList(),
                isMutualFollow = false
            )
        )

        val lookupFound = NexaUserLookupResult.Found(
            nxId = "NX-BOB0001",
            displayName = "Bob",
            phoneNumber = "+919876543210",
            isPhoneSharedByPeer = false
        )
        val preview = QrProfilePrivacyEvaluator.resolveFromManualLookup(
            found = lookupFound,
            enteredDisplayName = null,
            contactRepository = contactRepo,
            followRepository = followRepo,
            isPhoneMatchedInLocalBook = true
        )
        assertEquals(QrFollowActionState.FOLLOW, preview.followActionState)
        assertEquals("+ Follow", preview.followActionState.buttonLabel)

        // Tapping + Follow dispatches fresh request -> transitions in place to Request Sent without opening chat
        val afterFollow = QrProfilePrivacyEvaluator.performPopupFollow(
            preview = preview,
            followRepository = followRepo,
            contactRepository = contactRepo
        ).getOrThrow()

        assertEquals(QrFollowActionState.REQUEST_SENT, afterFollow.followActionState)
        assertEquals("✓ Request Sent", afterFollow.followActionState.buttonLabel)
        assertEquals(listOf("NX-BOB0001"), contactRepo.sentRequests)
    }
}
