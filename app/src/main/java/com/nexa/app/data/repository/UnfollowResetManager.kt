package com.nexa.app.data.repository

import com.nexa.app.data.local.dao.UnfollowPurgeDao
import com.nexa.app.domain.repository.FollowRepository
import com.nexa.app.domain.usecase.ClearChatUseCase
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Coordinates strict **Hard Reset / Fresh Start on Unfollow**:
 * 1. Dispatches backend unfollow + connection removal (`DELETE /api/v1/users/{nxId}/follow`).
 * 2. Purges all 1:1 messages, pinned messages, drafts, attachments, scheduled items, and
 *    shreds local NEXA media vault copies via shared `ClearChatUseCase`.
 * 3. Clears Double Ratchet sequence/reorder state and removes the conversation from Home Screen Chats (`chats` table).
 * 4. Invalidates/deletes active E2EE Ratchet & SMS session keys + local Contact & Follow state so any future
 *    reconnect via QR, Find & Connect, or saved local phone contacts starts fresh from scratch.
 */
class UnfollowResetManager(
    private val purgeDao: UnfollowPurgeDao,
    private val followRepository: FollowRepository,
    private val fileDeleter: (String) -> Unit = ClearChatUseCase::shredLocalPathIfPresent,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clearChatUseCase: ClearChatUseCase = ClearChatUseCase(
        purgeDao = purgeDao,
        chatDao = null,
        fileDeleter = fileDeleter,
        ioDispatcher = ioDispatcher
    )
) {
    suspend fun unfollowAndHardReset(
        peerNxId: String,
        knownConversationId: String? = null
    ): Result<Unit> = withContext(ioDispatcher) {
        val cleanNxId = peerNxId.trim()
        if (cleanNxId.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Peer NX-ID cannot be blank"))
        }

        // 1. Remote unfollow & connection reset
        val remoteRes = followRepository.unfollowUser(cleanNxId)
        if (remoteRes.isFailure) {
            return@withContext Result.failure(
                remoteRes.exceptionOrNull() ?: IllegalStateException("Failed to unfollow user")
            )
        }

        // 2. Discover all 1-to-1 conversations for this peer (never touch GROUP conversations)
        val directConversations = LinkedHashSet<String>().apply {
            addAll(purgeDao.getDirectConversationIdsForPeer(cleanNxId))
            knownConversationId?.trim()?.takeIf { it.isNotBlank() && !it.startsWith("GRP-", ignoreCase = true) }?.let {
                add(it)
            }
        }

        // 3. Shred media & purge per-chat messages/drafts/pins, plus sequence/reorder state & Home chat row
        for (convId in directConversations) {
            clearChatUseCase.clearConversationContentAndMedia(convId)
            purgeDao.deleteSequenceStateForConversation(convId)
            purgeDao.deleteReorderEntriesForConversation(convId)
            purgeDao.deleteChatById(convId)
        }

        // 4. Purge E2EE Ratchet & SMS session keys + local Contact/Follow state -> Brand-new stranger
        purgeDao.deleteRatchetSessionForPeer(cleanNxId)
        purgeDao.deleteSkippedKeysForPeer(cleanNxId)
        purgeDao.deleteSmsSessionForPeer(cleanNxId)
        purgeDao.deleteContactForPeer(cleanNxId)
        purgeDao.deleteAllFollowEdgesForPeer(cleanNxId)
        purgeDao.deleteFollowStatsForPeer(cleanNxId)

        Result.success(Unit)
    }
}
