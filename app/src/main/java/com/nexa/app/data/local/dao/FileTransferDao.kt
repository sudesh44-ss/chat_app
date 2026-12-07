package com.nexa.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.nexa.app.data.local.entity.TransferEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface FileTransferDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTransfer(transfer: TransferEntity): Long

    @Query("UPDATE file_transfers SET chunksCompleted = :chunksCompleted, status = :status WHERE transferId = :transferId")
    suspend fun updateTransferProgress(transferId: Long, chunksCompleted: Int, status: String): Int

    @Query("UPDATE file_transfers SET status = :status WHERE transferId = :transferId")
    suspend fun updateStatus(transferId: Long, status: String): Int

    @Query("""
        UPDATE file_transfers
        SET status = :targetStatus
        WHERE transferId = :transferId
          AND CASE UPPER(status)
                WHEN 'PREPARING' THEN 0
                WHEN 'PENDING' THEN 1
                WHEN 'QUEUED_OFFLINE' THEN 1
                WHEN 'CONNECTING' THEN 1
                WHEN 'TRANSFERRING' THEN 1
                WHEN 'SENT' THEN 2
                WHEN 'COMPLETED' THEN 2
                WHEN 'DELIVERED' THEN 3
                WHEN 'READ' THEN 4
                WHEN 'SEEN' THEN 4
                ELSE 0
              END < :targetRank
    """)
    suspend fun updateTransferStatusMonotonic(transferId: Long, targetStatus: String, targetRank: Int): Int

    @Query("SELECT * FROM file_transfers WHERE conversationId = :conversationId AND isIncoming = 1 AND UPPER(status) NOT IN ('READ', 'SEEN') ORDER BY CASE WHEN clientSeq > 0 THEN 1 ELSE 0 END ASC, clientSeq ASC, timestamp ASC")
    suspend fun getUnreadIncomingTransfers(conversationId: String): List<TransferEntity>

    @Query("UPDATE file_transfers SET status = 'READ' WHERE conversationId = :conversationId AND isIncoming = 1 AND UPPER(status) NOT IN ('READ', 'SEEN')")
    suspend fun markIncomingTransfersAsRead(conversationId: String): Int

    @Query("""
        UPDATE file_transfers
        SET transferStage = :stage, progressPercent = :progressPercent,
            transferredBytes = :transferredBytes, status = :status
        WHERE transferId = :transferId
    """)
    suspend fun updateStageProgress(
        transferId: Long,
        stage: String,
        progressPercent: Int,
        transferredBytes: Long,
        status: String
    ): Int

    @Query("""
        UPDATE file_transfers
        SET transferStage = :stage, scanProgressPercent = :scanProgressPercent, progressPercent = :scanProgressPercent
        WHERE transferId = :transferId
    """)
    suspend fun updateScanProgress(
        transferId: Long,
        stage: String,
        scanProgressPercent: Int
    ): Int

    @Query("UPDATE file_transfers SET transferStage = :stage WHERE transferId = :transferId")
    suspend fun updateTransferStage(transferId: Long, stage: String): Int

    @Query("UPDATE file_transfers SET localUri = :localUri, status = :status WHERE transferId = :transferId")
    suspend fun updateLocalUriAndStatus(transferId: Long, localUri: String, status: String): Int

    @Query("UPDATE file_transfers SET securityState = :securityState WHERE transferId = :transferId")
    suspend fun updateSecurityState(transferId: Long, securityState: String): Int

    @Query("UPDATE file_transfers SET status = 'VERIFYING', securityState = 'SCANNING' WHERE transferId = :transferId")
    suspend fun markScanning(transferId: Long): Int

    @Query("UPDATE file_transfers SET securityState = :securityState, scanResult = :scanResult, threatDetails = :threatDetails WHERE transferId = :transferId")
    suspend fun updateScanResult(transferId: Long, securityState: String, scanResult: String, threatDetails: String?): Int

    @Query("UPDATE file_transfers SET fileClassification = :classification WHERE transferId = :transferId")
    suspend fun updateFileClassification(transferId: Long, classification: String): Int

    @Query("UPDATE file_transfers SET isExplicitlyAccepted = :accepted, securityState = :securityState WHERE transferId = :transferId")
    suspend fun updateExplicitAcceptance(transferId: Long, accepted: Boolean, securityState: String): Int

    @Query("UPDATE file_transfers SET quarantinePath = :quarantinePath WHERE transferId = :transferId")
    suspend fun updateQuarantinePath(transferId: Long, quarantinePath: String?): Int

    @Query("""
        UPDATE file_transfers
        SET localUri = :localUri, status = 'COMPLETED', securityState = 'RELEASED',
            transferStage = 'VERIFIED_COMPLETE', progressPercent = 100, transferredBytes = fileSizeBytes,
            isExplicitlyAccepted = 1, quarantinePath = NULL
        WHERE transferId = :transferId AND isIncoming = 1
          AND ((status = 'SCAN_PASSED' AND scanResult = 'SAFE')
            OR (status = 'REJECTED_MALICIOUS' AND scanResult = 'MALICIOUS'))
    """)
    suspend fun markReleased(transferId: Long, localUri: String): Int

    @Query("SELECT * FROM file_transfers WHERE securityState = :securityState")
    suspend fun getTransfersBySecurityState(securityState: String): List<TransferEntity>

    @Query("SELECT * FROM file_transfers WHERE transferId = :transferId LIMIT 1")
    suspend fun getTransferById(transferId: Long): TransferEntity?

    @Query("SELECT * FROM file_transfers WHERE status IN ('ACTIVE', 'PENDING')")
    suspend fun getActiveTransfers(): List<TransferEntity>

    /**
     * Downloads that were interrupted at N% (network drop, VPN toggle, process death) and must be
     * resumed automatically — survives app restarts, unlike the in-memory offer map.
     */
    @Query(
        """
        SELECT * FROM file_transfers
        WHERE isIncoming = 1
          AND status IN ('PAUSED_DOWNLOAD', 'RECONNECTING_DOWNLOAD')
          AND securityState LIKE 'PARTIAL_DOWNLOAD%'
        ORDER BY transferId ASC
        """
    )
    suspend fun getAutoRecoverableDownloads(): List<TransferEntity>

    @Query("SELECT * FROM file_transfers WHERE transferId = :transferId LIMIT 1")
    fun observeTransfer(transferId: Long): Flow<TransferEntity?>

    @Query("""
        UPDATE file_transfers
        SET transferStage = :stage, progressPercent = :progressPercent,
            transferredBytes = :transferredBytes, status = :status, securityState = :securityState
        WHERE transferId = :transferId
    """)
    suspend fun updateStageAndSecurity(
        transferId: Long,
        stage: String,
        progressPercent: Int,
        transferredBytes: Long,
        status: String,
        securityState: String
    ): Int

    @Query("SELECT * FROM file_transfers WHERE status = 'QUEUED_OFFLINE' AND isIncoming = 0 ORDER BY CASE WHEN clientSeq > 0 THEN 1 ELSE 0 END ASC, clientSeq ASC, timestamp ASC")
    suspend fun getQueuedOfflineTransfers(): List<TransferEntity>

    /**
     * Transfers that were interrupted by a process death / reboot. The repository feeds these to
     * [com.nexa.app.core.sync.BootResumePlanner] so outgoing work is resumed before incoming.
     */
    @Query(
        """
        SELECT * FROM file_transfers
        WHERE totalChunks > 0
          AND status IN (
            'TRANSFERRING', 'PAUSED', 'PAUSED_DOWNLOAD', 'RECONNECTING_DOWNLOAD',
            'QUEUED_OFFLINE', 'WAITING_FOR_SENDER', 'WAITING_FOR_SENDER_SYNC'
          )
        ORDER BY timestamp ASC, transferId ASC
        """
    )
    suspend fun getInterruptedTransfers(): List<TransferEntity>

    @Query("SELECT * FROM file_transfers WHERE conversationId = :conversationId ORDER BY CASE WHEN clientSeq > 0 THEN 1 ELSE 0 END ASC, clientSeq ASC, timestamp ASC")
    fun observeTransfersForConversation(conversationId: String): Flow<List<TransferEntity>>

    @Query("SELECT * FROM file_transfers WHERE conversationId = :conversationId ORDER BY CASE WHEN clientSeq > 0 THEN 1 ELSE 0 END ASC, clientSeq ASC, timestamp ASC")
    suspend fun getTransfersForConversation(conversationId: String): List<TransferEntity>

    /**
     * Scenario 20: Shared Media count needs only locally downloaded files. An indexed COUNT keeps the
     * group profile instant even in a 5,000-message group (no full row deserialization).
     */
    @Query(
        """
        SELECT COUNT(*) FROM file_transfers
        WHERE conversationId = :conversationId AND isIncoming = 1 AND status = 'COMPLETED'
        """
    )
    suspend fun countDownloadedMediaForConversation(conversationId: String): Int

    /**
     * Shared Files count: completed transfers that are not photo/video/audio media, so the Files tab
     * shows real numbers instead of a demo placeholder.
     */
    @Query(
        """
        SELECT COUNT(*) FROM file_transfers
        WHERE conversationId = :conversationId AND status = 'COMPLETED'
          AND fileClassification NOT IN ('IMAGE', 'VIDEO', 'AUDIO', 'VOICE')
        """
    )
    suspend fun countDownloadedFilesForConversation(conversationId: String): Int

    @Query("DELETE FROM file_transfers WHERE transferId = :transferId")
    suspend fun deleteTransfer(transferId: Long): Int
}
