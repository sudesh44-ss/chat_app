package com.nexa.app.data.local.dao

import androidx.room.Dao
import androidx.room.Query

@Dao
interface UnfollowPurgeDao {

    @Query("SELECT conversationId FROM chats WHERE participantNxId = :peerNxId AND chatType != 'GROUP'")
    suspend fun getDirectConversationIdsForPeer(peerNxId: String): List<String>

    @Query("SELECT localUri FROM file_transfers WHERE conversationId = :conversationId AND localUri != ''")
    suspend fun getTransferLocalUris(conversationId: String): List<String>

    @Query("SELECT quarantinePath FROM file_transfers WHERE conversationId = :conversationId AND quarantinePath IS NOT NULL")
    suspend fun getTransferQuarantinePaths(conversationId: String): List<String>

    @Query(
        "SELECT localPathReference FROM message_attachments " +
            "WHERE messageId IN (SELECT packetId FROM messages WHERE conversationId = :conversationId) " +
            "AND localPathReference IS NOT NULL"
    )
    suspend fun getAttachmentLocalPaths(conversationId: String): List<String>

    @Query(
        "SELECT thumbnailReference FROM message_attachments " +
            "WHERE messageId IN (SELECT packetId FROM messages WHERE conversationId = :conversationId) " +
            "AND thumbnailReference IS NOT NULL"
    )
    suspend fun getAttachmentThumbnailPaths(conversationId: String): List<String>

    @Query("DELETE FROM message_attachments WHERE messageId IN (SELECT packetId FROM messages WHERE conversationId = :conversationId)")
    suspend fun deleteAttachmentsForConversation(conversationId: String): Int

    @Query("DELETE FROM message_reactions WHERE messageId IN (SELECT packetId FROM messages WHERE conversationId = :conversationId)")
    suspend fun deleteReactionsForConversation(conversationId: String): Int

    @Query("DELETE FROM message_status_receipts WHERE messageId IN (SELECT packetId FROM messages WHERE conversationId = :conversationId)")
    suspend fun deleteReceiptsForConversation(conversationId: String): Int

    @Query("DELETE FROM file_transfers WHERE conversationId = :conversationId")
    suspend fun deleteTransfersForConversation(conversationId: String): Int

    @Query("DELETE FROM messages WHERE conversationId = :conversationId")
    suspend fun deleteMessagesForConversation(conversationId: String): Int

    @Query("DELETE FROM chat_drafts WHERE conversationId = :conversationId")
    suspend fun deleteDraftForConversation(conversationId: String): Int

    @Query("DELETE FROM scheduled_messages WHERE chatId = :conversationId")
    suspend fun deleteScheduledForConversation(conversationId: String): Int

    @Query("DELETE FROM chat_sequence_state WHERE conversationId = :conversationId")
    suspend fun deleteSequenceStateForConversation(conversationId: String): Int

    @Query("DELETE FROM reorder_buffer WHERE conversationId = :conversationId")
    suspend fun deleteReorderEntriesForConversation(conversationId: String): Int

    @Query("DELETE FROM chats WHERE conversationId = :conversationId")
    suspend fun deleteChatById(conversationId: String): Int

    @Query("DELETE FROM ratchet_sessions WHERE contactNxId = :peerNxId")
    suspend fun deleteRatchetSessionForPeer(peerNxId: String): Int

    @Query("DELETE FROM skipped_message_keys WHERE contactNxId = :peerNxId")
    suspend fun deleteSkippedKeysForPeer(peerNxId: String): Int

    @Query("DELETE FROM sms_sessions WHERE peerNxId = :peerNxId")
    suspend fun deleteSmsSessionForPeer(peerNxId: String): Int

    @Query("DELETE FROM contacts WHERE nxId = :peerNxId")
    suspend fun deleteContactForPeer(peerNxId: String): Int

    @Query("DELETE FROM user_follows WHERE follower_nx_id = :peerNxId OR following_nx_id = :peerNxId")
    suspend fun deleteAllFollowEdgesForPeer(peerNxId: String): Int

    @Query("DELETE FROM user_follow_stats WHERE nx_id = :peerNxId")
    suspend fun deleteFollowStatsForPeer(peerNxId: String): Int
}
