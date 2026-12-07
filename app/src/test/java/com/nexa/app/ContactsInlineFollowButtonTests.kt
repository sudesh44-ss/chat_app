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
import com.nexa.app.domain.repository.PeerFollowSummary
import com.nexa.app.presentation.contacts.NexaContactRowActionState
import com.nexa.app.presentation.contacts.NexaContactsActionEvaluator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ContactsInlineFollowButtonTests {

    private val dispatcher = StandardTestDispatcher()

    private class FakeFollowRepository : FollowRepository {
        val followedTargets = mutableListOf<String>()
        val activeFollowing = mutableSetOf<String>()

        override fun observeFollowSummary(targetNxId: String): Flow<PeerFollowSummary> =
            flowOf(PeerFollowSummary(targetNxId = targetNxId))

        override fun observeActiveFollowingIds(): Flow<List<String>> = flowOf(activeFollowing.toList())
        override suspend fun isMutualFollow(peerNxId: String): Boolean = false
        override suspend fun refreshFollowStats(targetNxId: String): Result<FollowStatsDto> =
            Result.success(FollowStatsDto(targetNxId))

        override suspend fun followUser(targetNxId: String, displayName: String?, avatarUrl: String?): Result<FollowStatsDto> {
            followedTargets.add(targetNxId)
            return Result.success(
                FollowStatsDto(
                    nxId = targetNxId,
                    followersCount = 0,
                    isFollowing = false,
                    followStatus = FollowEdgeStatus.PENDING_APPROVAL
                )
            )
        }

        override suspend fun unfollowUser(targetNxId: String): Result<FollowStatsDto> {
            activeFollowing.remove(targetNxId)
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

    private class FakeContactRepository : ContactRepository {
        val contacts = mutableMapOf<String, ContactEntity>()
        val friendRequestsSent = mutableListOf<String>()

        override suspend fun loadDeviceContacts(): Result<List<DeviceContact>> = Result.success(emptyList())
        override suspend fun syncPendingRequests(): Int = 0
        override suspend fun lookupSinglePhone(phoneNumber: String): Result<DeviceContact?> = Result.success(null)
        override suspend fun sendFriendRequest(targetNxId: String, introMessage: String?): Result<Unit> {
            friendRequestsSent.add(targetNxId)
            contacts[targetNxId] = ContactEntity(
                nxId = targetNxId,
                displayName = "Bob",
                publicKeyHex = "pub_bob",
                status = ContactStatus.REQUEST_SENT
            )
            return Result.success(Unit)
        }
        override suspend fun acceptFriendRequest(contact: ContactEntity): Result<Unit> = Result.success(Unit)
        override suspend fun rejectOrBlockContact(nxId: String, block: Boolean): Result<Unit> = Result.success(Unit)
        override suspend fun setContactNickname(nxId: String, customNickname: String?): Result<Unit> = Result.success(Unit)
        override suspend fun getContact(nxId: String): ContactEntity? = contacts[nxId]
        override fun getContactsByStatus(status: ContactStatus): Flow<List<ContactEntity>> =
            flowOf(contacts.values.filter { it.status == status })
        override fun getPendingCount(): Flow<Int> = flowOf(0)
        override fun getAllContacts(): Flow<List<ContactEntity>> = flowOf(contacts.values.toList())
        override fun searchContacts(query: String): Flow<List<ContactEntity>> = flowOf(emptyList())
        override suspend fun discoverUser(nxId: String): Result<DiscoveredUserDto> = Result.failure(UnsupportedOperationException())
        override suspend fun getIncomingConnectionRequests(): Result<List<ConnectionRequestItemDto>> = Result.success(emptyList())
        override suspend fun getOutgoingConnectionRequests(): Result<List<ConnectionRequestItemDto>> = Result.success(emptyList())
    }

    private class FakePurgeDao(
        val contacts: MutableMap<String, ContactEntity>,
        val chatsRemaining: MutableSet<String> = mutableSetOf("dm_alice_bob"),
        val followEdges: MutableSet<String> = mutableSetOf("NX-BOB0001")
    ) : UnfollowPurgeDao {
        override suspend fun getDirectConversationIdsForPeer(peerNxId: String): List<String> =
            if (chatsRemaining.contains("dm_alice_bob")) listOf("dm_alice_bob") else emptyList()
        override suspend fun getTransferLocalUris(conversationId: String): List<String> = emptyList()
        override suspend fun getTransferQuarantinePaths(conversationId: String): List<String> = emptyList()
        override suspend fun getAttachmentLocalPaths(conversationId: String): List<String> = emptyList()
        override suspend fun getAttachmentThumbnailPaths(conversationId: String): List<String> = emptyList()
        override suspend fun deleteAttachmentsForConversation(conversationId: String): Int = 0
        override suspend fun deleteReactionsForConversation(conversationId: String): Int = 0
        override suspend fun deleteReceiptsForConversation(conversationId: String): Int = 0
        override suspend fun deleteTransfersForConversation(conversationId: String): Int = 0
        override suspend fun deleteMessagesForConversation(conversationId: String): Int = 1
        override suspend fun deleteDraftForConversation(conversationId: String): Int = 0
        override suspend fun deleteScheduledForConversation(conversationId: String): Int = 0
        override suspend fun deleteSequenceStateForConversation(conversationId: String): Int = 1
        override suspend fun deleteReorderEntriesForConversation(conversationId: String): Int = 0
        override suspend fun deleteChatById(conversationId: String): Int = if (chatsRemaining.remove(conversationId)) 1 else 0
        override suspend fun deleteRatchetSessionForPeer(peerNxId: String): Int = 1
        override suspend fun deleteSkippedKeysForPeer(peerNxId: String): Int = 0
        override suspend fun deleteSmsSessionForPeer(peerNxId: String): Int = 0
        override suspend fun deleteContactForPeer(peerNxId: String): Int = if (contacts.remove(peerNxId) != null) 1 else 0
        override suspend fun deleteAllFollowEdgesForPeer(peerNxId: String): Int = if (followEdges.remove(peerNxId)) 1 else 0
        override suspend fun deleteFollowStatsForPeer(peerNxId: String): Int = 1
    }

    @Test
    fun savedPhoneContactWithNoPriorChat_rendersFollow_transitionsInlineToRequestSent_thenAcceptFlipsToChat() = runTest(dispatcher) {
        val followRepo = FakeFollowRepository()
        val contactRepo = FakeContactRepository()
        val savedPhoneContact = DeviceContact(
            id = "dev-1",
            displayName = "Bob",
            phoneNumber = "+919876543210",
            normalizedNumber = "+919876543210",
            isNexaUser = true,
            nexaNxId = "NX-BOB0001"
        )

        // State A: saved in phonebook, zero prior chat/follow/request -> "+ Follow"
        val initial = NexaContactsActionEvaluator.resolveRowActionState(
            nxId = savedPhoneContact.nexaNxId,
            mutualContacts = emptyList(),
            pendingSentContacts = emptyList(),
            outgoingRequests = emptyList(),
            activeFollowingNxIds = emptySet(),
            activeChatParticipantNxIds = emptySet()
        )
        assertEquals(NexaContactRowActionState.FOLLOW, initial)
        assertEquals("+ Follow", initial.label)

        // Tap "+ Follow" -> inline dispatch without opening popup -> transitions to "⏳ Request Sent"
        val inlineRes = NexaContactsActionEvaluator.executeInlineFollow(
            nxId = savedPhoneContact.nexaNxId!!,
            displayName = savedPhoneContact.displayName,
            avatarUrl = savedPhoneContact.avatarUri,
            followRepository = followRepo,
            contactRepository = contactRepo
        )
        assertTrue(inlineRes.isSuccess)
        assertEquals(NexaContactRowActionState.REQUEST_SENT, inlineRes.getOrNull())
        assertEquals(listOf("NX-BOB0001"), followRepo.followedTargets)
        assertEquals(listOf("NX-BOB0001"), contactRepo.friendRequestsSent)

        // State B: pending outgoing request -> "⏳ Request Sent"
        val afterTap = NexaContactsActionEvaluator.resolveRowActionState(
            nxId = savedPhoneContact.nexaNxId,
            mutualContacts = emptyList(),
            pendingSentContacts = contactRepo.contacts.values.filter { it.status == ContactStatus.REQUEST_SENT },
            activeFollowingNxIds = followRepo.activeFollowing,
            activeChatParticipantNxIds = emptySet()
        )
        assertEquals(NexaContactRowActionState.REQUEST_SENT, afterTap)
        assertEquals("⏳ Request Sent", afterTap.label)

        // State C: peer accepts -> flips automatically to "Chat"
        contactRepo.contacts["NX-BOB0001"] = contactRepo.contacts["NX-BOB0001"]!!.copy(status = ContactStatus.MUTUAL_FRIEND)
        val afterAccept = NexaContactsActionEvaluator.resolveRowActionState(
            nxId = savedPhoneContact.nexaNxId,
            mutualContacts = contactRepo.contacts.values.filter { it.status == ContactStatus.MUTUAL_FRIEND },
            pendingSentContacts = emptyList(),
            activeFollowingNxIds = followRepo.activeFollowing,
            activeChatParticipantNxIds = setOf("NX-BOB0001")
        )
        assertEquals(NexaContactRowActionState.CHAT, afterAccept)
        assertEquals("Chat", afterAccept.label)
    }

    @Test
    fun activeOrPreviouslyChattedContact_rendersChat_andRevertsToFollowAfterUnfollowReset() = runTest(dispatcher) {
        val followRepo = FakeFollowRepository().apply { activeFollowing.add("NX-BOB0001") }
        val contactMap = mutableMapOf(
            "NX-BOB0001" to ContactEntity(
                nxId = "NX-BOB0001",
                displayName = "Bob",
                publicKeyHex = "pub_bob",
                status = ContactStatus.MUTUAL_FRIEND
            )
        )
        val purgeDao = FakePurgeDao(contacts = contactMap)
        val savedPhoneContact = DeviceContact(
            id = "dev-1",
            displayName = "Bob",
            phoneNumber = "+919876543210",
            normalizedNumber = "+919876543210",
            isNexaUser = true,
            nexaNxId = "NX-BOB0001"
        )

        // Active / already talked before -> "Chat"
        val beforeUnfollow = NexaContactsActionEvaluator.resolveRowActionState(
            nxId = savedPhoneContact.nexaNxId,
            mutualContacts = contactMap.values.toList(),
            pendingSentContacts = emptyList(),
            activeFollowingNxIds = followRepo.activeFollowing,
            activeChatParticipantNxIds = setOf("NX-BOB0001")
        )
        assertEquals(NexaContactRowActionState.CHAT, beforeUnfollow)

        // Execute Unfollow hard reset -> wipes chat/contact/follow while saved DeviceContact stays in contacts list
        val resetManager = UnfollowResetManager(
            purgeDao = purgeDao,
            followRepository = followRepo,
            fileDeleter = {},
            ioDispatcher = dispatcher
        )
        assertTrue(resetManager.unfollowAndHardReset("NX-BOB0001", "dm_alice_bob").isSuccess)
        assertFalse(purgeDao.chatsRemaining.contains("dm_alice_bob"))
        assertFalse(contactMap.containsKey("NX-BOB0001"))

        val afterUnfollow = NexaContactsActionEvaluator.resolveRowActionState(
            nxId = savedPhoneContact.nexaNxId,
            mutualContacts = contactMap.values.toList(),
            pendingSentContacts = emptyList(),
            activeFollowingNxIds = followRepo.activeFollowing,
            activeChatParticipantNxIds = emptySet()
        )
        assertEquals(NexaContactRowActionState.FOLLOW, afterUnfollow)
        assertEquals("+ Follow", afterUnfollow.label)
    }
}
