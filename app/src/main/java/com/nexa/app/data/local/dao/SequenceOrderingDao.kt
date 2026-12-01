package com.nexa.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.nexa.app.data.local.entity.ConversationSequenceEntity
import com.nexa.app.data.local.entity.ReorderBufferEntity

@Dao
interface SequenceOrderingDao {

    @Query("SELECT * FROM chat_sequence_state WHERE conversationId = :conversationId AND peerNxId = :peerNxId LIMIT 1")
    suspend fun getSequenceState(conversationId: String, peerNxId: String): ConversationSequenceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSequenceState(state: ConversationSequenceEntity): Long

    @Query("SELECT COALESCE(MAX(clientSeq), 0) FROM messages WHERE conversationId = :conversationId")
    suspend fun getMaxMessageClientSeq(conversationId: String): Long

    @Query("SELECT COALESCE(MAX(clientSeq), 0) FROM file_transfers WHERE conversationId = :conversationId")
    suspend fun getMaxTransferClientSeq(conversationId: String): Long

    @Query("SELECT packetId FROM messages WHERE conversationId = :conversationId AND isOutgoing = 1 ORDER BY clientSeq DESC, localSequence DESC, rowid DESC LIMIT 1")
    suspend fun getLatestOutgoingMessageId(conversationId: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertReorderEntry(entry: ReorderBufferEntity): Long

    @Query("SELECT * FROM reorder_buffer WHERE conversationId = :conversationId AND senderNxId = :senderNxId ORDER BY clientSeq ASC")
    suspend fun getReorderEntries(conversationId: String, senderNxId: String): List<ReorderBufferEntity>

    @Query("SELECT * FROM reorder_buffer WHERE receivedAt <= :cutoffTimestamp ORDER BY clientSeq ASC")
    suspend fun getStaleReorderEntries(cutoffTimestamp: Long): List<ReorderBufferEntity>

    @Query("DELETE FROM reorder_buffer WHERE conversationId = :conversationId AND senderNxId = :senderNxId AND clientSeq = :clientSeq")
    suspend fun deleteReorderEntry(conversationId: String, senderNxId: String, clientSeq: Long): Int

    @Query("SELECT COUNT(*) FROM reorder_buffer WHERE conversationId = :conversationId AND senderNxId = :senderNxId")
    suspend fun getBufferedCount(conversationId: String, senderNxId: String): Int
}
