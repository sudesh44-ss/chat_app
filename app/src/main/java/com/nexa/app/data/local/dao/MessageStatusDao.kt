package com.nexa.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.nexa.app.data.local.entity.MessageStatusEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface MessageStatusDao {

    @Query("SELECT * FROM message_status_receipts WHERE messageId = :messageId")
    fun getReceiptsFlowForMessage(messageId: String): Flow<List<MessageStatusEntity>>

    @Query("SELECT * FROM message_status_receipts WHERE messageId = :messageId")
    suspend fun getReceiptsForMessage(messageId: String): List<MessageStatusEntity>

    @Query("SELECT * FROM message_status_receipts WHERE messageId = :messageId AND userNxId = :userNxId LIMIT 1")
    suspend fun getReceipt(messageId: String, userNxId: String): MessageStatusEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertReceipt(receipt: MessageStatusEntity): Long

    @Query("""
        UPDATE message_status_receipts 
        SET deliveredAt = :timestamp 
        WHERE messageId = :messageId AND userNxId = :userNxId AND deliveredAt IS NULL
    """)
    suspend fun markDelivered(messageId: String, userNxId: String, timestamp: Long): Int

    @Query("""
        UPDATE message_status_receipts 
        SET readAt = :timestamp 
        WHERE messageId = :messageId AND userNxId = :userNxId AND readAt IS NULL
    """)
    suspend fun markRead(messageId: String, userNxId: String, timestamp: Long): Int

    @Query("DELETE FROM message_status_receipts WHERE messageId = :messageId")
    suspend fun deleteReceiptsForMessage(messageId: String): Int
}
