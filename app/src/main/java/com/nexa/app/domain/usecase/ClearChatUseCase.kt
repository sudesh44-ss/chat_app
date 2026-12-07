package com.nexa.app.domain.usecase

import com.nexa.app.core.util.FileShredder
import com.nexa.app.data.local.dao.ChatDao
import com.nexa.app.data.local.dao.UnfollowPurgeDao
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Messages-Only Clear Chat Use Case (`Clear Chat` action).
 *
 * Strictly isolated from follow / connection / E2EE session state:
 * - Deletes ONLY local messages (including pinned items), attachments, reactions,
 *   receipts, transfers, drafts, scheduled messages, and local NEXA media vault files
 *   for the specified `conversationId`.
 * - NEVER modifies follow state (`user_follows`, `user_follow_stats`), contact state
 *   (`contacts`), active E2EE session keys (`ratchet_sessions`, `skipped_message_keys`,
 *   `sms_sessions`, `chat_sequence_state`), or removes the `chats` Home entry.
 */
class ClearChatUseCase(
    private val purgeDao: UnfollowPurgeDao,
    private val chatDao: ChatDao? = null,
    private val fileDeleter: (String) -> Unit = ::shredLocalPathIfPresent,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    suspend operator fun invoke(conversationId: String): Result<Unit> = withContext(ioDispatcher) {
        val cleanId = conversationId.trim()
        if (cleanId.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Conversation ID cannot be blank"))
        }
        runCatching {
            clearConversationContentAndMedia(cleanId)
            chatDao?.clearLastMessageText(cleanId)
            Unit
        }
    }

    /**
     * Shared content + media vault wipe used by both `ClearChatUseCase` and
     * `UnfollowResetManager` so message/media purge logic lives in one place.
     */
    internal suspend fun clearConversationContentAndMedia(conversationId: String) {
        val mediaPaths = buildList {
            addAll(purgeDao.getTransferLocalUris(conversationId))
            addAll(purgeDao.getTransferQuarantinePaths(conversationId))
            addAll(purgeDao.getAttachmentLocalPaths(conversationId))
            addAll(purgeDao.getAttachmentThumbnailPaths(conversationId))
        }.distinct()

        for (path in mediaPaths) {
            fileDeleter(path)
        }

        purgeDao.deleteAttachmentsForConversation(conversationId)
        purgeDao.deleteReactionsForConversation(conversationId)
        purgeDao.deleteReceiptsForConversation(conversationId)
        purgeDao.deleteTransfersForConversation(conversationId)
        purgeDao.deleteMessagesForConversation(conversationId)
        purgeDao.deleteDraftForConversation(conversationId)
        purgeDao.deleteScheduledForConversation(conversationId)
    }

    companion object {
        fun shredLocalPathIfPresent(path: String) {
            runCatching {
                val clean = path.removePrefix("file://").trim()
                if (clean.isNotBlank() && !clean.startsWith("content://")) {
                    val file = File(clean)
                    if (file.exists()) FileShredder.shred(file)
                }
            }
        }
    }
}
