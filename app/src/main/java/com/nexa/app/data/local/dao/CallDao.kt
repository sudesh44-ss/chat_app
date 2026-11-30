package com.nexa.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.nexa.app.data.local.entity.CallHistoryEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface CallDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCall(call: CallHistoryEntity): Long

    @Query("SELECT * FROM call_history ORDER BY timestamp DESC")
    fun getAllCalls(): Flow<List<CallHistoryEntity>>

    @Query("SELECT * FROM call_history WHERE status = 'MISSED' ORDER BY timestamp DESC")
    fun getMissedCalls(): Flow<List<CallHistoryEntity>>

    @Query("SELECT * FROM call_history WHERE isVideo = 0 ORDER BY timestamp DESC")
    fun getVoiceCalls(): Flow<List<CallHistoryEntity>>

    @Query("SELECT * FROM call_history WHERE isVideo = 1 ORDER BY timestamp DESC")
    fun getVideoCalls(): Flow<List<CallHistoryEntity>>

    @Query("SELECT COUNT(*) FROM call_history WHERE status = 'MISSED' AND isSeenByUser = 0")
    fun getUnseenMissedCallsCount(): Flow<Int>

    @Query("UPDATE call_history SET isSeenByUser = 1 WHERE status = 'MISSED' AND isSeenByUser = 0")
    suspend fun markMissedCallsAsSeen(): Int

    @Query("SELECT * FROM call_history WHERE peerNxId = :peerNxId ORDER BY timestamp DESC")
    fun getCallsForPeer(peerNxId: String): Flow<List<CallHistoryEntity>>

    @Query("SELECT * FROM call_history WHERE callId = :callId LIMIT 1")
    suspend fun getCallById(callId: String): CallHistoryEntity?

    @Query("DELETE FROM call_history WHERE callId = :callId")
    suspend fun deleteCall(callId: String): Int

    @Query("DELETE FROM call_history")
    suspend fun clearAll(): Int
}
