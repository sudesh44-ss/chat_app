package com.nexa.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.nexa.app.data.local.entity.MessageEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface MessageDao {

    @Query("""
        SELECT * FROM messages 
        WHERE conversationId = :conversationId AND isDeleted = 0 
        ORDER BY timestamp ASC, CASE WHEN clientSeq > 0 THEN 1 ELSE 0 END ASC, clientSeq ASC, localSequence ASC, rowid ASC
    """)
    fun getMessagesFlow(conversationId: String): Flow<List<MessageEntity>>

    @Query("""
        SELECT * FROM messages 
        WHERE conversationId = :conversationId AND isDeleted = 0 
        ORDER BY timestamp DESC, CASE WHEN clientSeq > 0 THEN 1 ELSE 0 END DESC, clientSeq DESC, localSequence DESC, rowid DESC 
        LIMIT :limit OFFSET :offset
    """)
    suspend fun getMessagesPaged(conversationId: String, limit: Int, offset: Int): List<MessageEntity>

    @Query("SELECT COALESCE(MAX(localSequence), 0) + 1 FROM messages WHERE conversationId = :conversationId")
    suspend fun getNextLocalSequence(conversationId: String): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: MessageEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMessageIfNotExists(message: MessageEntity): Long

    @Query("UPDATE messages SET status = :status WHERE packetId = :packetId")
    suspend fun updateMessageStatus(packetId: String, status: String): Int

    @Query("""
        UPDATE messages
        SET status = :targetStatus
        WHERE packetId = :packetId
          AND CASE UPPER(status)
                WHEN 'CREATED' THEN 1
                WHEN 'PENDING' THEN 1
                WHEN 'PENDING_ACCEPTANCE' THEN 1
                WHEN 'QUEUED' THEN 1
                WHEN 'SENT' THEN 2
                WHEN 'RELAYED' THEN 2
                WHEN 'DELIVERED' THEN 3
                WHEN 'READ' THEN 4
                WHEN 'SEEN' THEN 4
                ELSE 0
              END < :targetRank
    """)
    suspend fun updateMessageStatusMonotonic(packetId: String, targetStatus: String, targetRank: Int): Int

    @Query("UPDATE messages SET plainTextContent = :newContent, editedAt = :editedAt WHERE packetId = :packetId")
    suspend fun updateMessageContent(packetId: String, newContent: String, editedAt: Long): Int

    @Query("UPDATE messages SET plainTextContent = :tombstoneText, isDeleted = 1 WHERE packetId = :packetId")
    suspend fun tombstoneMessage(packetId: String, tombstoneText: String = "This message was deleted"): Int

    @Query("SELECT packetId FROM messages WHERE conversationId = :conversationId AND isOutgoing = 0 AND status NOT IN ('READ', 'SEEN')")
    suspend fun getUnreadIncomingPacketIds(conversationId: String): List<String>

    /** Disappearing messages: hard-delete everything older than the cutoff instant. */
    @Query("DELETE FROM messages WHERE conversationId = :conversationId AND timestamp < :cutoff")
    suspend fun deleteMessagesOlderThan(conversationId: String, cutoff: Long): Int

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId AND isOutgoing = 0 AND status NOT IN ('READ', 'SEEN') ORDER BY timestamp ASC, CASE WHEN clientSeq > 0 THEN 1 ELSE 0 END ASC, clientSeq ASC, localSequence ASC")
    suspend fun getUnreadIncomingMessages(conversationId: String): List<MessageEntity>

    @Query("UPDATE messages SET isDeleted = 1 WHERE packetId = :packetId")
    suspend fun softDeleteMessage(packetId: String): Int

    @Query("UPDATE messages SET isStarred = :isStarred WHERE packetId = :packetId")
    suspend fun updateStarredStatus(packetId: String, isStarred: Boolean): Int

    @Query("SELECT * FROM messages WHERE status IN ('PENDING', 'PENDING_ACCEPTANCE', 'CREATED', 'QUEUED') AND isOutgoing = 1 ORDER BY CASE WHEN clientSeq > 0 THEN 1 ELSE 0 END ASC, clientSeq ASC, timestamp ASC, localSequence ASC")
    suspend fun getPendingOutgoingMessages(): List<MessageEntity>

    @Query("UPDATE messages SET status = 'READ' WHERE conversationId = :conversationId AND isOutgoing = 0 AND status != 'READ'")
    suspend fun markMessagesAsRead(conversationId: String): Int

    @Query("SELECT * FROM messages WHERE packetId = :packetId LIMIT 1")
    suspend fun getMessageByPacketId(packetId: String): MessageEntity?

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId AND isDeleted = 0 ORDER BY timestamp DESC, CASE WHEN clientSeq > 0 THEN 1 ELSE 0 END DESC, clientSeq DESC, localSequence DESC, rowid DESC LIMIT 1")
    suspend fun getLatestMessage(conversationId: String): MessageEntity?

    @Query("""
        SELECT * FROM messages 
        WHERE conversationId = :conversationId 
          AND isPinned = 1 
          AND isDeleted = 0
          AND (pinnedExpiresAt IS NULL OR pinnedExpiresAt > :currentTimeMillis)
        ORDER BY pinnedAt DESC, timestamp DESC 
        LIMIT 4
    """)
    fun getPinnedMessagesFlow(conversationId: String, currentTimeMillis: Long): Flow<List<MessageEntity>>

    @Query("""
        SELECT * FROM messages 
        WHERE conversationId = :conversationId 
          AND isPinned = 1 
          AND isDeleted = 0
          AND (pinnedExpiresAt IS NULL OR pinnedExpiresAt > :currentTimeMillis)
        ORDER BY pinnedAt DESC, timestamp DESC 
        LIMIT 4
    """)
    suspend fun getPinnedMessages(conversationId: String, currentTimeMillis: Long): List<MessageEntity>

    @Query("""
        SELECT COUNT(*) FROM messages 
        WHERE conversationId = :conversationId 
          AND isPinned = 1 
          AND isDeleted = 0
          AND (pinnedExpiresAt IS NULL OR pinnedExpiresAt > :currentTimeMillis)
    """)
    suspend fun getPinnedMessagesCount(conversationId: String, currentTimeMillis: Long): Int

    /** Shared Links count: live text messages that carry a URL (indexed scan, no row loading). */
    @Query(
        """
        SELECT COUNT(*) FROM messages
        WHERE conversationId = :conversationId
          AND isDeleted = 0
          AND messageType = 'TEXT'
          AND (LOWER(plainTextContent) LIKE '%http://%'
               OR LOWER(plainTextContent) LIKE '%https://%'
               OR LOWER(plainTextContent) LIKE '%www.%')
        """
    )
    suspend fun countLinkMessages(conversationId: String): Int

    @Query("UPDATE messages SET isPinned = :isPinned, pinnedExpiresAt = :pinnedExpiresAt, pinnedAt = :pinnedAt WHERE packetId = :packetId")
    suspend fun updatePinStatus(packetId: String, isPinned: Boolean, pinnedExpiresAt: Long?, pinnedAt: Long?): Int

    @Query("UPDATE messages SET isPinned = 0, pinnedExpiresAt = NULL, pinnedAt = NULL WHERE packetId = :packetId")
    suspend fun unpinMessage(packetId: String): Int

    @Query("""
        UPDATE messages 
        SET isPinned = 0, pinnedExpiresAt = NULL, pinnedAt = NULL 
        WHERE conversationId = :conversationId 
        AND isPinned = 1 
        AND pinnedExpiresAt IS NOT NULL 
        AND pinnedExpiresAt <= :currentTimeMillis
    """)
    suspend fun clearExpiredPins(conversationId: String, currentTimeMillis: Long): Int

    @Query("DELETE FROM messages WHERE conversationId = :conversationId")
    suspend fun deleteMessagesForConversation(conversationId: String): Int

    @Query("SELECT packetId FROM messages WHERE conversationId = :conversationId AND timestamp > :afterTimestamp AND isDeleted = 0 ORDER BY timestamp ASC LIMIT :limit")
    suspend fun getMessageIdsAfterTimestamp(conversationId: String, afterTimestamp: Long, limit: Int): List<String>

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId AND timestamp > :afterTimestamp AND isDeleted = 0 ORDER BY timestamp ASC LIMIT :limit")
    suspend fun getMessagesAfterTimestamp(conversationId: String, afterTimestamp: Long, limit: Int): List<MessageEntity>

    @Query("""
        SELECT * FROM messages 
        WHERE conversationId = :conversationId 
          AND isDeleted = 0
          AND plainTextContent LIKE '%' || :query || '%' 
        ORDER BY timestamp DESC, CASE WHEN clientSeq > 0 THEN 1 ELSE 0 END DESC, clientSeq DESC, localSequence DESC
    """)
    suspend fun searchMessagesInConversation(conversationId: String, query: String): List<MessageEntity>

    @Query("""
        SELECT * FROM messages 
        WHERE conversationId = :conversationId 
          AND isDeleted = 0
          AND timestamp >= :startOfDay 
          AND timestamp < :endOfDay 
        ORDER BY timestamp ASC, CASE WHEN clientSeq > 0 THEN 1 ELSE 0 END ASC, clientSeq ASC, localSequence ASC 
        LIMIT 1
    """)
    suspend fun getFirstMessageOnDate(conversationId: String, startOfDay: Long, endOfDay: Long): MessageEntity?

    @Query("""
        SELECT * FROM messages 
        WHERE conversationId = :conversationId 
          AND isDeleted = 0
          AND timestamp >= :startOfDay 
          AND timestamp < :endOfDay 
        ORDER BY timestamp ASC, CASE WHEN clientSeq > 0 THEN 1 ELSE 0 END ASC, clientSeq ASC, localSequence ASC
    """)
    suspend fun getMessagesOnDate(conversationId: String, startOfDay: Long, endOfDay: Long): List<MessageEntity>

    @Query("""
        SELECT COUNT(*) FROM messages 
        WHERE conversationId = :conversationId 
          AND isDeleted = 0
          AND timestamp >= :startOfDay 
          AND timestamp < :endOfDay
    """)
    suspend fun countMessagesOnDate(conversationId: String, startOfDay: Long, endOfDay: Long): Int

    @Query("""
        SELECT COUNT(*) FROM messages 
        WHERE conversationId = :conversationId 
          AND isDeleted = 0
          AND timestamp < :timestamp
    """)
    suspend fun countMessagesBeforeTimestamp(conversationId: String, timestamp: Long): Int
}
