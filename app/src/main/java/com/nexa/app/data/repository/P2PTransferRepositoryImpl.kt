package com.nexa.app.data.repository

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import com.nexa.app.core.dtn.BlindTokenGenerator
import com.nexa.app.core.media.OnDeviceMediaCompressor
import com.nexa.app.core.security.ChunkIntegrityVerifier
import com.nexa.app.core.security.ChunkVerificationResult
import com.nexa.app.core.security.FileClassification
import com.nexa.app.core.security.FileReleaseClassifier
import com.nexa.app.core.security.FileReleasePolicy
import com.nexa.app.core.security.FileSecurityManager
import com.nexa.app.core.security.OnDeviceMediaSecurityScanner
import com.nexa.app.core.security.QuarantinePolicy
import com.nexa.app.core.security.QuarantineVaultManager
import com.nexa.app.core.security.ReleaseAuthorization
import com.nexa.app.core.security.SecureStorage
import com.nexa.app.core.security.SecurityScanResult
import com.nexa.app.core.security.ThreatType
import com.nexa.app.core.security.TransferCompletionResult
import com.nexa.app.core.util.FileShredder
import com.nexa.app.core.webrtc.FileChunk
import com.nexa.app.core.webrtc.FileDataChannelBridge
import com.nexa.app.core.webrtc.PeerLifecycleState
import com.nexa.app.core.webrtc.WebRtcClient
import com.nexa.app.core.webrtc.WebRtcSession
import com.nexa.app.data.local.dao.FileTransferDao
import com.nexa.app.data.local.entity.TransferEntity
import com.nexa.app.data.remote.media.R2MediaFallbackService
import com.nexa.app.data.remote.service.P2PTransferService
import com.nexa.app.data.remote.signaling.SignalingClient
import com.nexa.app.data.remote.signaling.SignalingMessage
import com.nexa.app.domain.repository.P2PTransferRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.PeerConnection
import org.webrtc.SessionDescription
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import com.nexa.app.core.network.NetworkChangeEvent
import com.nexa.app.core.network.NetworkMonitor
import com.nexa.app.core.network.NetworkTypeState
import com.nexa.app.core.ordering.ChatOutboxQueueManager
import com.nexa.app.core.ordering.IncomingSequenceReorderBuffer
import com.nexa.app.core.ordering.OrderedIncomingItem
import com.nexa.app.core.transfer.ChunkedMediaTransferEngine
import com.nexa.app.data.local.entity.ReorderBufferEntity
import com.nexa.app.domain.model.TransferStage

class P2PTransferRepositoryImpl(
    private val context: Context,
    private val transferDao: FileTransferDao,
    private val signalingClient: SignalingClient,
    private val webRtcClient: WebRtcClient,
    private val secureStorage: SecureStorage,
    private val networkMonitor: NetworkMonitor? = null,
    private val r2FallbackService: R2MediaFallbackService? = null,
    private val fileSecurityManager: FileSecurityManager = FileSecurityManager(context),
    private val chunkIntegrityVerifier: ChunkIntegrityVerifier = ChunkIntegrityVerifier(),
    val quarantineVaultManager: QuarantineVaultManager = QuarantineVaultManager(context),
    val mediaSecurityScanner: OnDeviceMediaSecurityScanner = OnDeviceMediaSecurityScanner(context),
    val mediaCompressor: OnDeviceMediaCompressor = OnDeviceMediaCompressor(context),
    private val outboxQueueManager: ChatOutboxQueueManager = ChatOutboxQueueManager(),
    private val incomingReorderBuffer: IncomingSequenceReorderBuffer? = null,
    val chunkedTransferEngine: ChunkedMediaTransferEngine = ChunkedMediaTransferEngine()
) : P2PTransferRepository {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var networkDebounceJob: Job? = null

    private val _incomingOffers = MutableSharedFlow<SignalingMessage.OfferTransfer>(extraBufferCapacity = 16)

    // Active WebRTC PeerConnections, DataChannels, Sessions and file handles indexed by transferId
    private val activePeerConnections = ConcurrentHashMap<Long, PeerConnection>()
    private val activeDataChannels = ConcurrentHashMap<Long, DataChannel>()
    private val activeSessions = ConcurrentHashMap<Long, WebRtcSession>()
    private val activeFileDescriptors = ConcurrentHashMap<Long, ParcelFileDescriptor>()
    private val activeRandomAccessFiles = ConcurrentHashMap<Long, RandomAccessFile>()

    init {
        incomingReorderBuffer?.registerDefaultCommitHandler(ReorderBufferEntity.TYPE_TRANSFER) { item ->
            if (item is OrderedIncomingItem.TransferOfferItem) {
                commitIncomingTransferOffer(item)
            }
        }
        observeSignalingMessages()
        observeNetworkChanges()
        recoverInterruptedQuarantineScans()
    }

    override fun observeTransfer(transferId: Long): Flow<TransferEntity?> {
        return transferDao.observeTransfer(transferId)
    }

    override fun observeTransfersForConversation(conversationId: String): Flow<List<TransferEntity>> {
        return transferDao.observeTransfersForConversation(conversationId)
    }

    override fun observeIncomingOffers(): Flow<SignalingMessage.OfferTransfer> {
        return _incomingOffers.asSharedFlow()
    }

    override suspend fun initiateTransfer(
        conversationId: String,
        recipientNxId: String,
        fileUri: Uri,
        fileName: String,
        fileSizeBytes: Long,
        caption: String?,
        isOriginalQuality: Boolean,
        isForwarded: Boolean
    ): Result<Long> = withContext(Dispatchers.IO) {
        try {
            val myNxId = getMyNxId()
            val transferId = System.currentTimeMillis()
            val messageId = "transfer_$transferId"

            val transferResult: Result<Long> = outboxQueueManager.reserveAndEnqueue(
                conversationId = conversationId,
                messageId = messageId,
                onReserved = { allocated ->
                    // 0. Immediately persist initial entity with FIFO queue awareness & stage tracking
                    val isQueuedBehindEarlier = outboxQueueManager.hasActiveWork(conversationId)
                    val initialStage = if (isQueuedBehindEarlier) {
                        TransferStage.QUEUED_IN_FIFO
                    } else {
                        TransferStage.SANDBOX_SCANNING
                    }
                    val initialEntity = TransferEntity(
                        transferId = transferId,
                        conversationId = conversationId,
                        fileName = fileName,
                        fileSizeBytes = fileSizeBytes,
                        localUri = fileUri.toString(),
                        fileHash = "PREPARING",
                        chunksCompleted = 0,
                        totalChunks = 1,
                        status = "PREPARING",
                        isIncoming = false,
                        timestamp = transferId,
                        clientSeq = allocated.clientSeq,
                        prevMessageId = allocated.prevMessageId,
                        securityState = "PREPARING",
                        scanResult = "SCANNING",
                        caption = caption,
                        isExplicitlyAccepted = true,
                        transferStage = initialStage.name,
                        progressPercent = 0,
                        scanProgressPercent = 0,
                        transferredBytes = 0L,
                        isForwarded = isForwarded
                    )
                    transferDao.insertTransfer(initialEntity)
                    chunkedTransferEngine.updateStageProgress(
                        transferId = transferId,
                        fileName = fileName,
                        stage = initialStage,
                        transferredBytes = 0L,
                        totalBytes = fileSizeBytes,
                        isIncoming = false,
                        overridePercent = 0
                    )
                },
                onDispatch = { allocated ->
                    // 1. Storage Headroom Validation
                    transferDao.updateScanProgress(transferId, TransferStage.SANDBOX_SCANNING.name, 0)
                    if (!quarantineVaultManager.hasSufficientStorage(fileSizeBytes)) {
                        transferDao.updateStageProgress(transferId, TransferStage.FAILED.name, 0, 0L, "FAILED")
                        return@reserveAndEnqueue Result.failure(
                            IllegalStateException("Insufficient storage space to secure file in sandbox")
                        )
                    }

                    // 2. STAGE 1: Lock raw bytes into AES-256-GCM app-private quarantine vault (Anti-TOCTOU)
                    val stageResult = quarantineVaultManager.stageOutgoingFromUri(
                        uri = fileUri,
                        transferId = transferId,
                        declaredFileName = fileName
                    )
                    val stagedArtifact = stageResult.getOrElse { error ->
                        transferDao.updateStageProgress(transferId, TransferStage.FAILED.name, 0, 0L, "FAILED")
                        return@reserveAndEnqueue Result.failure(error)
                    }

                    // 3. STAGE 2: Decrypt to sandbox temporary file for 100% on-device deep scan
                    transferDao.markScanning(transferId)
                    transferDao.updateScanProgress(transferId, TransferStage.SANDBOX_SCANNING.name, 2)
                    val scanTempResult = quarantineVaultManager.decryptToTemporaryScanFile(transferId, isIncoming = false)
                    val scanTempFile = scanTempResult.getOrElse { error ->
                        quarantineVaultManager.handleSuspiciousFile(transferId, isIncoming = false)
                        transferDao.updateStageProgress(transferId, TransferStage.FAILED.name, 0, 0L, "FAILED")
                        return@reserveAndEnqueue Result.failure(error)
                    }

                    // 4. GATE 1 SENDER PRE-DISPATCH LOCAL SECURITY SCAN (with granular 0% -> 100% progress)
                    val scanReport = mediaSecurityScanner.scanFileWithProgress(
                        file = scanTempFile,
                        declaredFileName = stagedArtifact.originalFileName
                    ) { scanPct ->
                        transferDao.updateScanProgress(
                            transferId = transferId,
                            stage = TransferStage.SANDBOX_SCANNING.name,
                            scanProgressPercent = scanPct
                        )
                        chunkedTransferEngine.updateStageProgress(
                            transferId = transferId,
                            fileName = stagedArtifact.originalFileName,
                            stage = TransferStage.SANDBOX_SCANNING,
                            transferredBytes = 0L,
                            totalBytes = stagedArtifact.rawSizeBytes,
                            isIncoming = false,
                            overridePercent = scanPct
                        )
                    }
                    if (scanTempFile.exists()) scanTempFile.delete()

                    if (scanReport.isRejected) {
                        Log.w(TAG, "Gate 1 rejected file '$fileName': ${scanReport.reason} (threat=${scanReport.threatCategory})")
                        quarantineVaultManager.handleSuspiciousFile(transferId, isIncoming = false)
                        val entity = TransferEntity(
                            transferId = transferId,
                            conversationId = conversationId,
                            fileName = stagedArtifact.originalFileName,
                            fileSizeBytes = stagedArtifact.rawSizeBytes,
                            localUri = fileUri.toString(),
                            fileHash = "BLOCKED_${scanReport.threatCategory}",
                            chunksCompleted = 0,
                            totalChunks = 0,
                            status = "REJECTED_SENDER",
                            isIncoming = false,
                            timestamp = transferId,
                            clientSeq = allocated.clientSeq,
                            prevMessageId = allocated.prevMessageId,
                            securityState = "SCAN_REJECTED",
                            scanResult = "MALICIOUS",
                            threatDetails = scanReport.reason,
                            caption = caption,
                            transferStage = TransferStage.BLOCKED_THREAT.name,
                            progressPercent = 100,
                            scanProgressPercent = 100,
                            transferredBytes = 0L
                        )
                        transferDao.insertTransfer(entity)
                        return@reserveAndEnqueue Result.failure(
                            SecurityException("File transfer blocked by security policy: ${scanReport.reason}")
                        )
                    }

                    // 5. STAGE 3: Type-aware compression & metadata stripping (EXIF/GPS)
                    var effectiveFileSizeBytes = stagedArtifact.rawSizeBytes
                    var effectiveFileHash = stagedArtifact.rawSha256Hex
                    val compressedStagingFile = File(context.cacheDir, "outgoing_staged_${transferId}.tmp")
                    val decryptForCompressResult = quarantineVaultManager.decryptOutgoingTo(transferId, compressedStagingFile)
                    if (decryptForCompressResult.isSuccess) {
                        val compressionMode = if (isOriginalQuality) {
                            com.nexa.app.core.media.MediaCompressionMode.ORIGINAL_QUALITY
                        } else {
                            com.nexa.app.core.media.MediaCompressionMode.SMART_DEFAULT
                        }
                        val compResult = mediaCompressor.processMedia(compressedStagingFile, stagedArtifact.originalFileName, mode = compressionMode)
                        if (compResult.isSuccess) {
                            val comp = compResult.getOrThrow()
                            if (comp.isCompressed && comp.compressedSizeBytes < stagedArtifact.rawSizeBytes) {
                                val reStage = quarantineVaultManager.stageOutgoingFromUri(
                                    uri = Uri.fromFile(comp.processedFile),
                                    transferId = transferId,
                                    declaredFileName = stagedArtifact.originalFileName
                                )
                                if (reStage.isSuccess) {
                                    effectiveFileSizeBytes = comp.compressedSizeBytes
                                    effectiveFileHash = reStage.getOrThrow().rawSha256Hex
                                    Log.i(TAG, "Optimized media artifact #$transferId: ${stagedArtifact.rawSizeBytes} -> $effectiveFileSizeBytes bytes")
                                }
                            }
                        }
                    }
                    if (compressedStagingFile.exists()) compressedStagingFile.delete()

                    val totalChunks = ((effectiveFileSizeBytes + FileChunk.DEFAULT_CHUNK_SIZE - 1) / FileChunk.DEFAULT_CHUNK_SIZE).toInt()

                    // 6. Persist in local SQLCipher DB preserving causal clientSeq & resetting stage to TRANSFERRING (0%)
                    val entity = TransferEntity(
                        transferId = transferId,
                        conversationId = conversationId,
                        fileName = stagedArtifact.originalFileName,
                        fileSizeBytes = effectiveFileSizeBytes,
                        localUri = fileUri.toString(),
                        fileHash = effectiveFileHash,
                        chunksCompleted = 0,
                        totalChunks = totalChunks,
                        status = "PENDING",
                        isIncoming = false,
                        timestamp = transferId,
                        clientSeq = allocated.clientSeq,
                        prevMessageId = allocated.prevMessageId,
                        securityState = "WAITING_FOR_RECEIVER",
                        scanResult = "SAFE",
                        senderScanReported = "SAFE",
                        isExplicitlyAccepted = true,
                        caption = caption,
                        transferStage = TransferStage.TRANSFERRING.name,
                        progressPercent = 0,
                        scanProgressPercent = 100,
                        transferredBytes = 0L,
                        isForwarded = isForwarded
                    )
                    transferDao.insertTransfer(entity)
                    chunkedTransferEngine.updateStageProgress(
                        transferId = transferId,
                        fileName = stagedArtifact.originalFileName,
                        stage = TransferStage.TRANSFERRING,
                        transferredBytes = 0L,
                        totalBytes = effectiveFileSizeBytes,
                        isIncoming = false,
                        overridePercent = 0
                    )

                    // 7. Send Offer envelope over Signaling WebSocket carrying authenticated causal sequence
                    val offer = SignalingMessage.OfferTransfer(
                        transferId = transferId,
                        fileName = stagedArtifact.originalFileName,
                        fileSizeBytes = effectiveFileSizeBytes,
                        fileHash = effectiveFileHash,
                        senderNxId = myNxId,
                        recipientNxId = recipientNxId,
                        senderScanStatus = "PASSED",
                        caption = caption,
                        clientSeq = allocated.clientSeq,
                        prevMessageId = allocated.prevMessageId,
                        conversationId = conversationId,
                        isForwarded = isForwarded
                    )
                    signalingClient.sendMessage(offer)

                    // 8. Start Foreground Service
                    P2PTransferService.start(context, transferId, stagedArtifact.originalFileName)

                    Log.i(TAG, "Initiated P2P file transfer #$transferId (seq=${allocated.clientSeq}) for ${stagedArtifact.originalFileName} ($effectiveFileSizeBytes bytes, hash=$effectiveFileHash)")
                    Result.success(transferId)
                }
            )
            transferResult
        } catch (e: Exception) {
            Log.e(TAG, "Error initiating P2P transfer", e)
            Result.failure(e)
        }
    }

    override suspend fun acceptTransfer(transferId: Long): Result<Unit> = withContext(Dispatchers.IO) {
        val transfer = transferDao.getTransferById(transferId)
            ?: return@withContext Result.failure(IllegalArgumentException("Transfer not found"))

        if (!quarantineVaultManager.hasSufficientStorage(transfer.fileSizeBytes)) {
            return@withContext Result.failure(IllegalStateException("Not enough storage space on device to receive this file"))
        }

        val myNxId = getMyNxId()
        val peerNxId = extractPeerNxId(transfer.conversationId, myNxId)
        chunkIntegrityVerifier.registerSession(
            transferId = transferId,
            senderNxId = peerNxId,
            recipientNxId = myNxId,
            expectedTotalChunks = transfer.totalChunks,
            expectedTotalBytes = transfer.fileSizeBytes,
            expectedFileHash = transfer.fileHash
        )

        transferDao.updateSecurityState(transferId, "TRANSFERRING")
        transferDao.updateStageProgress(transferId, TransferStage.TRANSFERRING.name, 0, 0L, "CONNECTING")

        // 1. Initialize WebRTC PeerConnection for Receiver
        val pc = setupReceiverPeerConnection(transferId, transfer)
        if (pc == null) {
            transferDao.updateSecurityState(transferId, "FAILED")
            transferDao.updateStatus(transferId, "FAILED")
            return@withContext Result.failure(IllegalStateException("Failed to create PeerConnection"))
        }
        activePeerConnections[transferId] = pc

        // 2. Send Accept message over Signaling
        val acceptMsg = SignalingMessage.AcceptTransfer(
            transferId = transferId,
            senderNxId = peerNxId,
            recipientNxId = myNxId
        )
        signalingClient.sendMessage(acceptMsg)

        // 3. Start Foreground Service
        P2PTransferService.start(context, transferId, transfer.fileName)
        Log.i(TAG, "Accepted incoming transfer #$transferId for ${transfer.fileName}")
        Result.success(Unit)
    }

    override suspend fun declineTransfer(transferId: Long): Result<Unit> = withContext(Dispatchers.IO) {
        val transfer = transferDao.getTransferById(transferId) ?: return@withContext Result.success(Unit)
        val myNxId = getMyNxId()
        val peerNxId = extractPeerNxId(transfer.conversationId, myNxId)
        transferDao.updateSecurityState(transferId, "DECLINED")
        transferDao.updateStatus(transferId, "DECLINED")

        val declineMsg = SignalingMessage.DeclineTransfer(
            transferId = transferId,
            senderNxId = peerNxId,
            recipientNxId = myNxId
        )
        signalingClient.sendMessage(declineMsg)
        cleanupTransfer(transferId)
        shredTransferQuarantine(transferId)
        P2PTransferService.stop(context, transferId)
        Log.i(TAG, "Declined incoming transfer #$transferId (zero bytes retained)")
        Result.success(Unit)
    }

    override suspend fun pauseTransfer(transferId: Long): Result<Unit> = withContext(Dispatchers.IO) {
        transferDao.updateStatus(transferId, "PAUSED")
        cleanupTransfer(transferId)
        Result.success(Unit)
    }

    override suspend fun resumeTransfer(transferId: Long): Result<Unit> = withContext(Dispatchers.IO) {
        val transfer = transferDao.getTransferById(transferId)
            ?: return@withContext Result.failure(IllegalArgumentException("Transfer not found"))

        val myNxId = getMyNxId()
        val peerNxId = extractPeerNxId(transfer.conversationId, myNxId)
        val resumeMsg = SignalingMessage.ResumeFromChunk(
            transferId = transferId,
            startChunkIndex = transfer.chunksCompleted,
            senderNxId = peerNxId,
            recipientNxId = myNxId
        )
        signalingClient.sendMessage(resumeMsg)
        Result.success(Unit)
    }

    override suspend fun retryTransfer(transferId: Long): Result<Unit> = withContext(Dispatchers.IO) {
        val transfer = transferDao.getTransferById(transferId)
            ?: return@withContext Result.failure(IllegalArgumentException("Transfer not found"))
        if (transfer.isIncoming) {
            return@withContext acceptTransfer(transferId)
        }
        val uriStr = transfer.localUri
        if (uriStr.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Original file URI is no longer available to retry"))
        }
        val myNxId = getMyNxId()
        val peerNxId = extractPeerNxId(transfer.conversationId, myNxId)
        transferDao.deleteTransfer(transferId)
        initiateTransfer(
            conversationId = transfer.conversationId,
            recipientNxId = peerNxId,
            fileUri = Uri.parse(uriStr),
            fileName = transfer.fileName,
            fileSizeBytes = transfer.fileSizeBytes,
            caption = transfer.caption
        ).map { Unit }
    }

    override suspend fun cancelTransfer(transferId: Long): Result<Unit> = withContext(Dispatchers.IO) {
        val transfer = transferDao.getTransferById(transferId)
        transferDao.updateStatus(transferId, "CANCELLED")
        cleanupTransfer(transferId)
        if (transfer?.isIncoming == true) {
            val quarantineFile = File(incomingQuarantineDirectory(), "quarantine_${transferId}.tmp")
            if (quarantineFile.exists() && !FileShredder.shred(quarantineFile)) {
                return@withContext Result.failure(IllegalStateException("Unable to purge cancelled transfer quarantine"))
            }
            transferDao.updateQuarantinePath(transferId, null)
            transferDao.updateScanResult(transferId, "CANCELLED", "CANCELLED", "Receiver cancelled the transfer")
        }
        P2PTransferService.stop(context, transferId)
        Result.success(Unit)
    }

    private fun observeSignalingMessages() {
        scope.launch {
            signalingClient.incomingMessages.collect { msg ->
                try {
                    when (msg) {
                        is SignalingMessage.OfferTransfer -> handleIncomingOffer(msg)
                        is SignalingMessage.AcceptTransfer -> handleSenderAccepted(msg)
                        is SignalingMessage.DeclineTransfer -> handleSenderDeclined(msg)
                        is SignalingMessage.SignalingSdp -> handleIncomingSdp(msg)
                        is SignalingMessage.SignalingIce -> handleIncomingIce(msg)
                        is SignalingMessage.ResumeFromChunk -> handleResumeRequest(msg)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error handling signaling message: ${msg.action}", e)
                }
            }
        }
    }

    private suspend fun handleIncomingOffer(offer: SignalingMessage.OfferTransfer) {
        if (transferDao.getTransferById(offer.transferId) != null) {
            Log.w(TAG, "Rejected duplicate incoming transfer id ${offer.transferId}")
            return
        }
        if (offer.transferId <= 0L ||
            offer.fileSizeBytes !in 1..OnDeviceMediaSecurityScanner.MAX_FILE_SIZE_BYTES ||
            !offer.fileHash.matches(Regex("(?i)[0-9a-f]{64}"))
        ) {
            Log.w(TAG, "Rejected incoming transfer offer with invalid metadata")
            return
        }
        val myNxId = getMyNxId()
        val resolvedConvId = offer.conversationId?.takeIf { it.isNotBlank() }
            ?: deriveConversationId(myNxId, offer.senderNxId)
        val totalChunks = ((offer.fileSizeBytes + FileChunk.DEFAULT_CHUNK_SIZE - 1) / FileChunk.DEFAULT_CHUNK_SIZE).toInt()
        val sanitizedName = mediaSecurityScanner.sanitizeFileName(offer.fileName)
        val scanReported = offer.senderScanStatus
            ?.uppercase()
            ?.takeIf { it in setOf("PASSED", "FAILED", "UNKNOWN") }
            ?: "UNKNOWN"

        val orderedItem = OrderedIncomingItem.TransferOfferItem(
            conversationId = resolvedConvId,
            senderNxId = offer.senderNxId,
            transferId = offer.transferId,
            recipientNxId = offer.recipientNxId,
            fileName = sanitizedName,
            fileSizeBytes = offer.fileSizeBytes,
            fileHash = offer.fileHash,
            totalChunks = totalChunks,
            senderScanReported = scanReported,
            caption = offer.caption,
            clientSeq = offer.clientSeq,
            prevMessageId = offer.prevMessageId,
            timestamp = System.currentTimeMillis(),
            isForwarded = offer.isForwarded
        )

        val reorderBuffer = incomingReorderBuffer
        if (reorderBuffer != null && orderedItem.clientSeq > 0L) {
            reorderBuffer.submit(orderedItem) { readyItem ->
                if (readyItem is OrderedIncomingItem.TransferOfferItem) {
                    commitIncomingTransferOffer(readyItem, offer)
                }
            }
        } else {
            commitIncomingTransferOffer(orderedItem, offer)
        }
    }

    private suspend fun commitIncomingTransferOffer(
        item: OrderedIncomingItem.TransferOfferItem,
        originalOffer: SignalingMessage.OfferTransfer? = null
    ) {
        if (transferDao.getTransferById(item.transferId) != null) return
        val entity = TransferEntity(
            transferId = item.transferId,
            conversationId = item.conversationId,
            fileName = item.fileName,
            fileSizeBytes = item.fileSizeBytes,
            localUri = "",
            fileHash = item.fileHash,
            chunksCompleted = 0,
            totalChunks = item.totalChunks,
            status = "OFFERED",
            isIncoming = true,
            timestamp = item.timestamp,
            clientSeq = item.clientSeq,
            prevMessageId = item.prevMessageId,
            securityState = "OFFERED",
            scanResult = "SCANNING",
            senderScanReported = item.senderScanReported,
            isExplicitlyAccepted = false,
            caption = item.caption,
            isForwarded = item.isForwarded
        )
        transferDao.insertTransfer(entity)
        val offerToEmit = originalOffer ?: SignalingMessage.OfferTransfer(
            transferId = item.transferId,
            fileName = item.fileName,
            fileSizeBytes = item.fileSizeBytes,
            fileHash = item.fileHash,
            senderNxId = item.senderNxId,
            recipientNxId = item.recipientNxId,
            senderScanStatus = item.senderScanReported,
            caption = item.caption,
            clientSeq = item.clientSeq,
            prevMessageId = item.prevMessageId,
            conversationId = item.conversationId
        )
        _incomingOffers.emit(offerToEmit)
    }

    private fun deriveConversationId(id1: String, id2: String): String {
        val left = id1.trim()
        val right = id2.trim()
        return if (left < right) "${left}_$right" else "${right}_$left"
    }

    private fun extractPeerNxId(conversationId: String, myNxId: String): String {
        if (conversationId.startsWith("${myNxId}_")) {
            return conversationId.removePrefix("${myNxId}_")
        }
        if (conversationId.endsWith("_${myNxId}")) {
            return conversationId.removeSuffix("_${myNxId}")
        }
        return conversationId
    }

    private suspend fun handleSenderAccepted(msg: SignalingMessage.AcceptTransfer) {
        val transferId = msg.transferId
        val transfer = transferDao.getTransferById(transferId) ?: return

        transferDao.updateStatus(transferId, "CONNECTING")

        // 1. Build Sender PeerConnection
        val pc = setupSenderPeerConnection(transferId, transfer) ?: return
        activePeerConnections[transferId] = pc

        // 2. Create SCTP DataChannel: "file_stream"
        val dataChannel = webRtcClient.createDataChannel(pc, WebRtcClient.DATA_CHANNEL_LABEL)
        if (dataChannel != null) {
            activeDataChannels[transferId] = dataChannel
            activeSessions[transferId]?.dataChannel = dataChannel
            dataChannel.registerObserver(object : DataChannel.Observer {
                override fun onBufferedAmountChange(previousAmount: Long) {}
                override fun onStateChange() {
                    if (dataChannel.state() == DataChannel.State.OPEN) {
                        Log.i(TAG, "DataChannel is OPEN on Sender! Commencing stream from quarantine artifact...")
                        startSenderStreaming(transferId, transfer, dataChannel)
                    }
                }

                override fun onMessage(buffer: DataChannel.Buffer) {}
            })
        }

        // 3. Generate SDP Offer
        val offerResult = webRtcClient.createOffer(pc)
        offerResult.onSuccess { sdpOffer ->
            webRtcClient.setLocalDescription(pc, sdpOffer)
            val sdpMsg = SignalingMessage.SignalingSdp(
                transferId = transferId,
                sdpType = "offer",
                sdpDescription = sdpOffer.description,
                senderNxId = getMyNxId(),
                recipientNxId = msg.recipientNxId
            )
            signalingClient.sendMessage(sdpMsg)
            Log.d(TAG, "Dispatched SDP Offer to ${msg.recipientNxId}")
        }
    }

    private suspend fun handleSenderDeclined(msg: SignalingMessage.DeclineTransfer) {
        transferDao.updateStatus(msg.transferId, "DECLINED")
        cleanupTransfer(msg.transferId)
    }

    private suspend fun handleIncomingSdp(msg: SignalingMessage.SignalingSdp) {
        val transferId = msg.transferId
        val pc = activePeerConnections[transferId] ?: return

        val sdpType = if (msg.sdpType.equals("offer", ignoreCase = true)) {
            SessionDescription.Type.OFFER
        } else {
            SessionDescription.Type.ANSWER
        }
        val sdp = SessionDescription(sdpType, msg.sdpDescription)
        webRtcClient.setRemoteDescription(pc, sdp)

        // If we are Receiver and received an Offer, generate Answer
        if (sdpType == SessionDescription.Type.OFFER) {
            val answerResult = webRtcClient.createAnswer(pc)
            answerResult.onSuccess { sdpAnswer ->
                webRtcClient.setLocalDescription(pc, sdpAnswer)
                val answerMsg = SignalingMessage.SignalingSdp(
                    transferId = transferId,
                    sdpType = "answer",
                    sdpDescription = sdpAnswer.description,
                    senderNxId = getMyNxId(),
                    recipientNxId = msg.senderNxId
                )
                signalingClient.sendMessage(answerMsg)
            }
        }
    }

    private suspend fun handleIncomingIce(msg: SignalingMessage.SignalingIce) {
        val transferId = msg.transferId
        val pc = activePeerConnections[transferId] ?: return

        val candidate = IceCandidate(msg.sdpMid, msg.sdpMLineIndex, msg.sdpCandidate)
        pc.addIceCandidate(candidate)
    }

    private suspend fun handleResumeRequest(msg: SignalingMessage.ResumeFromChunk) {
        val transfer = transferDao.getTransferById(msg.transferId) ?: return
        val channel = activeDataChannels[msg.transferId] ?: return
        startSenderStreaming(msg.transferId, transfer, channel, msg.startChunkIndex)
    }

    private fun setupSenderPeerConnection(transferId: Long, transfer: TransferEntity): PeerConnection? {
        val pc = webRtcClient.buildPeerConnection(object : SimplePeerConnectionObserver() {
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                val session = activeSessions[transferId]
                val hasTurn = session?.hasTurnConfig?.get() ?: false
                val diag = WebRtcClient.determineDiagnostic(state, session?.activeCandidateType, hasTurn)
                session?.updateDiagnostic(diag)
                Log.d(TAG, "Sender transfer #$transferId ICE state: $state, diagnostic: $diag")

                when (state) {
                    PeerConnection.IceConnectionState.CONNECTED,
                    PeerConnection.IceConnectionState.COMPLETED -> {
                        session?.transitionTo(PeerLifecycleState.CONNECTED)
                    }
                    PeerConnection.IceConnectionState.DISCONNECTED -> {
                        session?.transitionTo(PeerLifecycleState.DISCONNECTED)
                        Log.w(TAG, "Sender transfer #$transferId ICE disconnected")
                    }
                    PeerConnection.IceConnectionState.FAILED -> {
                        session?.transitionTo(PeerLifecycleState.FAILED)
                        Log.w(TAG, "Sender transfer #$transferId ICE failed. Triggering controlled ICE restart...")
                        scope.launch {
                            triggerIceRestart(transferId, transfer)
                        }
                    }
                    PeerConnection.IceConnectionState.CLOSED -> {
                        session?.transitionTo(PeerLifecycleState.CLOSED)
                    }
                    else -> {}
                }
            }

            override fun onIceCandidate(candidate: IceCandidate) {
                val session = activeSessions[transferId]
                if (candidate.sdp.contains("typ relay", ignoreCase = true)) {
                    session?.activeCandidateType = "relay"
                } else if (session?.activeCandidateType == null) {
                    session?.activeCandidateType = if (candidate.sdp.contains("typ srflx", ignoreCase = true)) "srflx" else "host"
                }
                val myNxId = getMyNxId()
                val iceMsg = SignalingMessage.SignalingIce(
                    transferId = transferId,
                    sdpMid = candidate.sdpMid,
                    sdpMLineIndex = candidate.sdpMLineIndex,
                    sdpCandidate = candidate.sdp,
                    senderNxId = myNxId,
                    recipientNxId = extractPeerNxId(transfer.conversationId, myNxId)
                )
                signalingClient.sendMessage(iceMsg)
            }
        }) ?: return null

        val session = WebRtcSession(transferId, pc)
        session.hasTurnConfig.set(com.nexa.app.core.webrtc.TurnConfigManager.turnConfigs.isNotEmpty())
        session.transitionTo(PeerLifecycleState.INITIALIZING)
        activeSessions[transferId] = session
        return pc
    }

    private fun observeNetworkChanges() {
        val monitor = networkMonitor ?: return
        scope.launch {
            monitor.networkChangeEvents.collect { event ->
                onNetworkInterfaceChanged(event)
            }
        }
    }

    private fun onNetworkInterfaceChanged(event: NetworkChangeEvent) {
        networkDebounceJob?.cancel()
        networkDebounceJob = scope.launch {
            delay(800)

            if (!event.isOnline && event.networkState is NetworkTypeState.Disconnected) {
                Log.d(TAG, "Network disconnected, holding active P2P transfers in pending state...")
                return@launch
            }

            Log.i(TAG, "Network interface transition detected: ${event.networkState} (handle=${event.networkHandle})")

            for ((transferId, session) in activeSessions) {
                val pc = activePeerConnections[transferId] ?: continue
                if (session.isClosed.get()) continue

                val transfer = transferDao.getTransferById(transferId) ?: continue
                val status = transfer.status
                if (status != "CONNECTING" && status != "TRANSFERRING") {
                    continue
                }

                val iceState = pc.iceConnectionState()
                val needsRestart = iceState == PeerConnection.IceConnectionState.DISCONNECTED ||
                        iceState == PeerConnection.IceConnectionState.FAILED ||
                        (session.activeNetworkHandle != 0L && session.activeNetworkHandle != event.networkHandle)

                if (needsRestart) {
                    Log.i(TAG, "Triggering controlled ICE restart for transfer #$transferId due to network change")
                    session.activeNetworkHandle = event.networkHandle
                    triggerIceRestart(transferId, transfer)
                } else {
                    Log.d(TAG, "Transfer #$transferId connection is healthy ($iceState), skipping unnecessary restart")
                }
            }
        }
    }

    private suspend fun triggerIceRestart(transferId: Long, transfer: TransferEntity) {
        val pc = activePeerConnections[transferId] ?: return
        val session = activeSessions[transferId] ?: return

        if (!session.isRestartingIce.compareAndSet(false, true)) {
            Log.d(TAG, "ICE restart already in progress for transfer #$transferId")
            return
        }

        val now = System.currentTimeMillis()
        if (now - session.lastRestartTimestamp < 3000L) {
            session.isRestartingIce.set(false)
            return
        }
        session.lastRestartTimestamp = now

        try {
            session.transitionTo(PeerLifecycleState.RECONNECTING)
            val offerResult = webRtcClient.restartIce(pc)
            offerResult.onSuccess { sdpOffer ->
                val myNxId = getMyNxId()
                val sdpMsg = SignalingMessage.SignalingSdp(
                    transferId = transferId,
                    sdpType = "offer",
                    sdpDescription = sdpOffer.description,
                    senderNxId = myNxId,
                    recipientNxId = extractPeerNxId(transfer.conversationId, myNxId)
                )
                signalingClient.sendMessage(sdpMsg)
                Log.d(TAG, "Dispatched controlled ICE restart offer for transfer #$transferId")
            }.onFailure { e ->
                Log.e(TAG, "ICE restart failed for transfer #$transferId", e)
                session.transitionTo(PeerLifecycleState.FAILED)
            }
        } finally {
            scope.launch {
                delay(2000)
                session.isRestartingIce.set(false)
            }
        }
    }

    private fun setupReceiverPeerConnection(transferId: Long, transfer: TransferEntity): PeerConnection? {
        require(fileSecurityManager.validateFileSize(transfer.fileSizeBytes))
        val quarantineDir = incomingQuarantineDirectory().apply {
            check(exists() || mkdirs()) { "Unable to create private quarantine storage" }
        }
        val tmpFile = File(quarantineDir, "quarantine_${transferId}.tmp")
        val randomAccessFile = RandomAccessFile(tmpFile, "rw")
        randomAccessFile.setLength(transfer.fileSizeBytes)
        activeRandomAccessFiles[transferId] = randomAccessFile

        val pc = webRtcClient.buildPeerConnection(object : SimplePeerConnectionObserver() {
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                val session = activeSessions[transferId]
                val hasTurn = session?.hasTurnConfig?.get() ?: false
                val diag = WebRtcClient.determineDiagnostic(state, session?.activeCandidateType, hasTurn)
                session?.updateDiagnostic(diag)
                Log.d(TAG, "Receiver transfer #$transferId ICE state: $state, diagnostic: $diag")

                when (state) {
                    PeerConnection.IceConnectionState.CONNECTED,
                    PeerConnection.IceConnectionState.COMPLETED -> {
                        session?.transitionTo(PeerLifecycleState.CONNECTED)
                    }
                    PeerConnection.IceConnectionState.DISCONNECTED -> {
                        session?.transitionTo(PeerLifecycleState.DISCONNECTED)
                    }
                    PeerConnection.IceConnectionState.FAILED -> {
                        session?.transitionTo(PeerLifecycleState.FAILED)
                        Log.w(TAG, "Receiver transfer #$transferId ICE failed. Requesting sender resume...")
                        scope.launch {
                            val currentTransfer = transferDao.getTransferById(transferId)
                            if (currentTransfer != null) {
                                val myNxId = getMyNxId()
                                val resumeMsg = SignalingMessage.ResumeFromChunk(
                                    transferId = transferId,
                                    startChunkIndex = currentTransfer.chunksCompleted,
                                    senderNxId = myNxId,
                                    recipientNxId = extractPeerNxId(currentTransfer.conversationId, myNxId)
                                )
                                signalingClient.sendMessage(resumeMsg)
                            }
                        }
                    }
                    PeerConnection.IceConnectionState.CLOSED -> {
                        session?.transitionTo(PeerLifecycleState.CLOSED)
                    }
                    else -> {}
                }
            }

            override fun onIceCandidate(candidate: IceCandidate) {
                val session = activeSessions[transferId]
                if (candidate.sdp.contains("typ relay", ignoreCase = true)) {
                    session?.activeCandidateType = "relay"
                } else if (session?.activeCandidateType == null) {
                    session?.activeCandidateType = if (candidate.sdp.contains("typ srflx", ignoreCase = true)) "srflx" else "host"
                }
                val myNxId = getMyNxId()
                val iceMsg = SignalingMessage.SignalingIce(
                    transferId = transferId,
                    sdpMid = candidate.sdpMid,
                    sdpMLineIndex = candidate.sdpMLineIndex,
                    sdpCandidate = candidate.sdp,
                    senderNxId = myNxId,
                    recipientNxId = extractPeerNxId(transfer.conversationId, myNxId)
                )
                signalingClient.sendMessage(iceMsg)
            }

            override fun onDataChannel(dataChannel: DataChannel) {
                Log.i(TAG, "Receiver accepted DataChannel: ${dataChannel.label()}")
                activeDataChannels[transferId] = dataChannel
                activeSessions[transferId]?.dataChannel = dataChannel

                dataChannel.registerObserver(object : DataChannel.Observer {
                    override fun onBufferedAmountChange(previousAmount: Long) {}
                    override fun onStateChange() {
                        Log.d(TAG, "Receiver DataChannel state: ${dataChannel.state()}")
                    }

                    override fun onMessage(buffer: DataChannel.Buffer) {
                        scope.launch {
                            try {
                                val chunk = FileChunk.deserialize(buffer.data)
                                val myNxId = getMyNxId()

                                // CHECKPOINT 2: TRANSFER-TIME CHUNK INTEGRITY VERIFICATION
                                val verifyResult = chunkIntegrityVerifier.verifyChunk(
                                    chunk = chunk,
                                    senderNxId = extractPeerNxId(transfer.conversationId, myNxId),
                                    recipientNxId = myNxId
                                )

                                when (verifyResult) {
                                    is ChunkVerificationResult.DuplicateOrReplayed -> {
                                        Log.w(TAG, "Transfer #$transferId duplicate chunk #${chunk.chunkIndex} dropped")
                                        return@launch
                                    }
                                    is ChunkVerificationResult.Rejected -> {
                                        Log.e(TAG, "Transfer #$transferId Checkpoint 2 rejection on chunk #${chunk.chunkIndex}: ${verifyResult.reason}")
                                        try {
                                            activeRandomAccessFiles.remove(transferId)?.close()
                                        } catch (e: Exception) {
                                            Log.w(TAG, "Error closing RAF", e)
                                        }
                                        FileShredder.shred(tmpFile)
                                        chunkIntegrityVerifier.unregisterSession(transferId)
                                        transferDao.updateScanResult(
                                            transferId = transferId,
                                            securityState = "REJECTED_TRANSFER",
                                            scanResult = "MALICIOUS",
                                            threatDetails = verifyResult.reason
                                        )
                                        transferDao.updateStatus(transferId, "REJECTED_CORRUPTED")
                                        cleanupTransfer(transferId)
                                        return@launch
                                    }
                                    is ChunkVerificationResult.Valid -> {}
                                }

                                val offset = chunk.chunkIndex.toLong() * FileChunk.DEFAULT_CHUNK_SIZE
                                randomAccessFile.seek(offset)
                                randomAccessFile.write(chunk.data)

                                val completed = chunk.chunkIndex + 1
                                val receivedBytes = (offset + chunk.data.size.toLong()).coerceIn(0L, transfer.fileSizeBytes)
                                val percent = ChunkedMediaTransferEngine.computeProgressPercent(receivedBytes, transfer.fileSizeBytes)
                                transferDao.updateTransferProgress(transferId, completed, "TRANSFERRING")
                                transferDao.updateStageProgress(
                                    transferId = transferId,
                                    stage = TransferStage.TRANSFERRING.name,
                                    progressPercent = percent,
                                    transferredBytes = receivedBytes,
                                    status = "TRANSFERRING"
                                )
                                chunkedTransferEngine.updateStageProgress(
                                    transferId = transferId,
                                    fileName = transfer.fileName,
                                    stage = TransferStage.TRANSFERRING,
                                    transferredBytes = receivedBytes,
                                    totalBytes = transfer.fileSizeBytes,
                                    isIncoming = true,
                                    overridePercent = percent
                                )

                                P2PTransferService.updateProgress(context, transferId, percent)

                                if (chunk.isEof) {
                                    Log.i(TAG, "Receiver reached EOF for transfer #$transferId. Finalizing...")
                                    try {
                                        activeRandomAccessFiles.remove(transferId)?.close()
                                    } catch (e: Exception) {
                                        Log.w(TAG, "Error closing RAF on EOF", e)
                                    }

                                    val completionResult = chunkIntegrityVerifier.finalizeSession(transferId)
                                    chunkIntegrityVerifier.unregisterSession(transferId)

                                    when (completionResult) {
                                        is TransferCompletionResult.Incomplete -> {
                                            Log.e(TAG, "Transfer #$transferId EOF reached but missing chunks")
                                            FileShredder.shred(tmpFile)
                                            transferDao.updateScanResult(
                                                transferId = transferId,
                                                securityState = "FAILED",
                                                scanResult = "CORRUPTED",
                                                threatDetails = "Incomplete transfer"
                                            )
                                            transferDao.updateStatus(transferId, "REJECTED_CORRUPTED")
                                            cleanupTransfer(transferId)
                                            return@launch
                                        }
                                        is TransferCompletionResult.Corrupted -> {
                                            Log.e(TAG, "Transfer #$transferId verification corrupted: ${completionResult.reason}")
                                            FileShredder.shred(tmpFile)
                                            transferDao.updateScanResult(
                                                transferId = transferId,
                                                securityState = "FAILED",
                                                scanResult = "CORRUPTED",
                                                threatDetails = completionResult.reason
                                            )
                                            transferDao.updateStatus(transferId, "REJECTED_CORRUPTED")
                                            cleanupTransfer(transferId)
                                            return@launch
                                        }
                                        is TransferCompletionResult.Verified -> {
                                            Log.i(TAG, "Transfer #$transferId Checkpoint 2 passed. Running Checkpoint 3 independent 2nd scan...")
                                            finalizeIncomingFile(transferId, transfer, tmpFile)
                                        }
                                    }
                                }
                            } catch (e: Exception) {
                                Log.e(TAG, "Error writing incoming file chunk", e)
                            }
                        }
                    }
                })
            }
        }) ?: return null

        val session = WebRtcSession(transferId, pc)
        session.hasTurnConfig.set(com.nexa.app.core.webrtc.TurnConfigManager.turnConfigs.isNotEmpty())
        session.transitionTo(PeerLifecycleState.INITIALIZING)
        activeSessions[transferId] = session
        return pc
    }

    private fun startSenderStreaming(
        transferId: Long,
        transfer: TransferEntity,
        dataChannel: DataChannel,
        startChunk: Int = 0
    ) {
        scope.launch {
            val decryptedStreamFile = File(context.cacheDir, "stream_sender_${transferId}.tmp")
            try {
                transferDao.updateStageProgress(
                    transferId = transferId,
                    stage = TransferStage.TRANSFERRING.name,
                    progressPercent = 0,
                    transferredBytes = 0L,
                    status = "TRANSFERRING"
                )
                val bridge = FileDataChannelBridge(dataChannel)

                // Decrypt staged artifact to an internal stream file
                val decryptResult = quarantineVaultManager.decryptOutgoingTo(transferId, decryptedStreamFile)
                if (decryptResult.isFailure) {
                    throw IllegalStateException("Failed to decrypt staged outgoing artifact #$transferId")
                }

                var lastEmittedPercent = -1
                var lastDbPersistMs = 0L
                bridge.streamFromFile(
                    file = decryptedStreamFile,
                    transferId = transferId,
                    startChunkIndex = startChunk
                ) { sentBytes, totalBytes, chunkIndex ->
                    val percent = ChunkedMediaTransferEngine.computeProgressPercent(sentBytes, totalBytes)
                    val nowMs = System.currentTimeMillis()
                    if (percent != lastEmittedPercent || nowMs - lastDbPersistMs >= 150L || sentBytes >= totalBytes) {
                        lastEmittedPercent = percent
                        lastDbPersistMs = nowMs
                        chunkedTransferEngine.updateStageProgress(
                            transferId = transferId,
                            fileName = transfer.fileName,
                            stage = TransferStage.TRANSFERRING,
                            transferredBytes = sentBytes,
                            totalBytes = totalBytes,
                            isIncoming = false,
                            overridePercent = percent
                        )
                        scope.launch {
                            transferDao.updateTransferProgress(transferId, chunkIndex, "TRANSFERRING")
                            transferDao.updateStageProgress(
                                transferId = transferId,
                                stage = TransferStage.TRANSFERRING.name,
                                progressPercent = percent,
                                transferredBytes = sentBytes,
                                status = "TRANSFERRING"
                            )
                            P2PTransferService.updateProgress(context, transferId, percent)
                        }
                    }
                }

                transferDao.updateStageProgress(
                    transferId = transferId,
                    stage = TransferStage.VERIFIED_COMPLETE.name,
                    progressPercent = 100,
                    transferredBytes = transfer.fileSizeBytes,
                    status = "COMPLETED"
                )
                chunkedTransferEngine.updateStageProgress(
                    transferId = transferId,
                    fileName = transfer.fileName,
                    stage = TransferStage.VERIFIED_COMPLETE,
                    transferredBytes = transfer.fileSizeBytes,
                    totalBytes = transfer.fileSizeBytes,
                    isIncoming = false,
                    overridePercent = 100
                )
                P2PTransferService.stop(context, transferId)
                Log.i(TAG, "P2P transfer #$transferId completed successfully on Sender side!")
            } catch (e: Exception) {
                Log.e(TAG, "Error during sender file streaming", e)
                transferDao.updateStageProgress(
                    transferId = transferId,
                    stage = TransferStage.FAILED.name,
                    progressPercent = 0,
                    transferredBytes = 0L,
                    status = "FAILED"
                )
                P2PTransferService.stop(context, transferId)
            } finally {
                if (decryptedStreamFile.exists()) decryptedStreamFile.delete()
            }
        }
    }

    private suspend fun finalizeIncomingFile(
        transferId: Long,
        transfer: TransferEntity,
        tmpFile: File
    ) = withContext(Dispatchers.IO) {
        try {
            transferDao.markScanning(transferId)
            transferDao.updateScanProgress(transferId, TransferStage.SANDBOX_SCANNING.name, 0)
            chunkedTransferEngine.updateStageProgress(
                transferId = transferId,
                fileName = transfer.fileName,
                stage = TransferStage.SANDBOX_SCANNING,
                transferredBytes = transfer.fileSizeBytes,
                totalBytes = transfer.fileSizeBytes,
                isIncoming = true,
                overridePercent = 0
            )
            if (tmpFile.length() != transfer.fileSizeBytes) {
                FileShredder.shred(tmpFile)
                transferDao.updateScanResult(
                    transferId,
                    "FAILED",
                    "CORRUPTED",
                    "Received file size does not match the offered size"
                )
                transferDao.updateStageProgress(transferId, TransferStage.FAILED.name, 0, 0L, "REJECTED_CORRUPTED")
                P2PTransferService.stop(context, transferId)
                return@withContext
            }

            // 1. Whole-File SHA-256 Verification
            val actualHash = computeFileSha256(tmpFile)
            if (!actualHash.equals(transfer.fileHash, ignoreCase = true)) {
                Log.e(TAG, "Transfer #$transferId hash mismatch: Expected ${transfer.fileHash} got $actualHash")
                FileShredder.shred(tmpFile)
                transferDao.updateScanResult(
                    transferId = transferId,
                    securityState = "FAILED",
                    scanResult = "MALICIOUS",
                    threatDetails = "SHA-256 digest mismatch ($actualHash != ${transfer.fileHash})"
                )
                transferDao.updateStageProgress(transferId, TransferStage.BLOCKED_THREAT.name, 100, 0L, "REJECTED_CORRUPTED")
                P2PTransferService.stop(context, transferId)
                return@withContext
            }

            var classification = FileReleaseClassifier.classify(tmpFile, transfer.fileName)
            transferDao.updateFileClassification(transferId, classification.name)

            // 2. GATE 2: Independent 2nd On-Device Malware & Steganography Scan with granular 0% -> 100% progress
            val scanReport = mediaSecurityScanner.scanFileWithProgress(
                file = tmpFile,
                declaredFileName = transfer.fileName
            ) { scanPct ->
                transferDao.updateScanProgress(
                    transferId = transferId,
                    stage = TransferStage.SANDBOX_SCANNING.name,
                    scanProgressPercent = scanPct
                )
                chunkedTransferEngine.updateStageProgress(
                    transferId = transferId,
                    fileName = transfer.fileName,
                    stage = TransferStage.SANDBOX_SCANNING,
                    transferredBytes = transfer.fileSizeBytes,
                    totalBytes = transfer.fileSizeBytes,
                    isIncoming = true,
                    overridePercent = scanPct
                )
            }

            if (scanReport.isSafe) {
                transferDao.updateQuarantinePath(transferId, tmpFile.absolutePath)
                transferDao.updateScanResult(
                    transferId = transferId,
                    securityState = "WAITING_FOR_USER_ACCEPTANCE",
                    scanResult = "SAFE",
                    threatDetails = null
                )
                transferDao.updateFileClassification(transferId, classification.name)
                transferDao.updateStageProgress(
                    transferId = transferId,
                    stage = TransferStage.VERIFIED_COMPLETE.name,
                    progressPercent = 100,
                    transferredBytes = transfer.fileSizeBytes,
                    status = "SCAN_PASSED"
                )
                chunkedTransferEngine.updateStageProgress(
                    transferId = transferId,
                    fileName = transfer.fileName,
                    stage = TransferStage.VERIFIED_COMPLETE,
                    transferredBytes = transfer.fileSizeBytes,
                    totalBytes = transfer.fileSizeBytes,
                    isIncoming = true,
                    overridePercent = 100
                )
                P2PTransferService.stop(context, transferId)
                Log.i(TAG, "Incoming file #$transferId passed the receiver 2nd scan; awaiting user acceptance.")
            } else {
                transferDao.updateTransferStage(transferId, TransferStage.BLOCKED_THREAT.name)
                Log.w(TAG, "Quarantined file #$transferId security scan rejected: ${scanReport.reason}")
                FileShredder.shred(tmpFile)
                transferDao.updateQuarantinePath(transferId, null)
                transferDao.updateScanResult(
                    transferId = transferId,
                    securityState = "SCAN_REJECTED",
                    scanResult = "MALICIOUS",
                    threatDetails = scanReport.reason
                )
                transferDao.updateStatus(transferId, "REJECTED_MALICIOUS")
                P2PTransferService.stop(context, transferId)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error finalizing incoming file", e)
            if (tmpFile.exists()) FileShredder.shred(tmpFile)
            transferDao.updateScanResult(
                transferId,
                "RESTRICTED",
                "INCONCLUSIVE",
                e.localizedMessage ?: "Receiver scan failed"
            )
            transferDao.updateStatus(transferId, "SCAN_ERROR")
            P2PTransferService.stop(context, transferId)
        }
    }

    override suspend fun releaseTransfer(
        transferId: Long,
        authorization: ReleaseAuthorization
    ): Result<File> = withContext(Dispatchers.IO) {
        val transfer = transferDao.getTransferById(transferId)
            ?: return@withContext Result.failure(IllegalArgumentException("Transfer #$transferId not found"))

        if (!transfer.isIncoming) {
            return@withContext Result.failure(SecurityException("Only received files can be released from quarantine"))
        }

        val quarantineDir = incomingQuarantineDirectory()
        val tmpFile = File(quarantineDir, "quarantine_${transferId}.tmp")
        if (!tmpFile.exists() || !tmpFile.isFile || tmpFile.length() != transfer.fileSizeBytes) {
            return@withContext Result.failure(IllegalStateException("Quarantined payload missing or incomplete for transfer #$transferId"))
        }

        try {
            val classification = FileReleaseClassifier.classify(tmpFile, transfer.fileName)
            if (classification.name != transfer.fileClassification) {
                return@withContext Result.failure(SecurityException("File type changed after the receiver scan"))
            }

            if (!FileReleasePolicy.isAuthorized(
                    classification,
                    transfer.status,
                    transfer.scanResult,
                    authorization
                )
            ) {
                return@withContext Result.failure(
                    SecurityException("The scan result, file type, or confirmation policy does not permit release")
                )
            }

            val actualHash = computeFileSha256(tmpFile)
            if (!actualHash.equals(transfer.fileHash, ignoreCase = true)) {
                FileShredder.shred(tmpFile)
                transferDao.updateScanResult(transferId, "SCAN_INVALIDATED", "INCONCLUSIVE", "File changed after scanning")
                transferDao.updateStatus(transferId, "REJECTED_CORRUPTED")
                return@withContext Result.failure(SecurityException("File changed after scanning; release was blocked"))
            }

            val verifiedDir = File(context.filesDir, "verified_media/${classification.name.lowercase()}").apply {
                if (!exists()) mkdirs()
            }
            val sanitizedName = mediaSecurityScanner.sanitizeFileName(transfer.fileName)
            val ext = sanitizedName.substringAfterLast('.', "bin").lowercase()
            val safeDestination = File(verifiedDir, "NEXA_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}.$ext")

            val stagingFile = File.createTempFile("release_${transferId}_", ".tmp", verifiedDir)
            try {
                FileInputStream(tmpFile).use { input ->
                    java.io.FileOutputStream(stagingFile).use { output ->
                        input.copyTo(output)
                        output.fd.sync()
                    }
                }
                if (!computeFileSha256(stagingFile).equals(actualHash, ignoreCase = true)) {
                    throw SecurityException("File content changed while being released")
                }
                check(stagingFile.renameTo(safeDestination)) { "Unable to atomically move file into verified media storage" }
            } finally {
                if (stagingFile.exists()) stagingFile.delete()
            }

            if (transferDao.markReleased(transferId, safeDestination.absolutePath) != 1) {
                safeDestination.delete()
                return@withContext Result.failure(IllegalStateException("Transfer state changed before release could be recorded"))
            }
            FileShredder.shred(tmpFile)
            Log.i(TAG, "Transfer #$transferId was explicitly released to verified media storage: ${safeDestination.name}")
            Result.success(safeDestination)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to release transfer #$transferId", e)
            Result.failure(e)
        }
    }

    override suspend fun shredTransferQuarantine(transferId: Long): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            cleanupTransfer(transferId)
            val transfer = transferDao.getTransferById(transferId)
            if (transfer != null) {
                if (!transfer.quarantinePath.isNullOrBlank()) {
                    val qFile = File(transfer.quarantinePath)
                    if (qFile.exists()) FileShredder.shred(qFile)
                }
                if (transfer.localUri.isNotBlank() && transfer.localUri.startsWith("/")) {
                    val localFile = File(transfer.localUri)
                    if (localFile.exists()) {
                        FileShredder.shred(localFile)
                    }
                }
            }
            val quarantineDir = incomingQuarantineDirectory()
            val tmpFile = File(quarantineDir, "quarantine_${transferId}.tmp")
            if (tmpFile.exists()) {
                FileShredder.shred(tmpFile)
            }
            transferDao.deleteTransfer(transferId)
            Log.i(TAG, "Shredded quarantined payload and deleted transfer #$transferId")
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Error shredding quarantine for transfer #$transferId", e)
            Result.failure(e)
        }
    }

    override suspend fun getVerifiedSafeFile(transferId: Long): File? = withContext(Dispatchers.IO) {
        val transfer = transferDao.getTransferById(transferId) ?: return@withContext null
        if (transfer.isIncoming &&
            (transfer.status != "COMPLETED" ||
                transfer.securityState != "RELEASED" ||
                !transfer.isExplicitlyAccepted)
        ) {
            Log.w(TAG, "Attempted to access unreleased transfer #$transferId")
            return@withContext null
        }
        val file = File(transfer.localUri)
        val verifiedRoot = File(context.filesDir, "verified_media").canonicalFile
        if (file.exists() && file.isFile && file.canonicalFile.startsWith(verifiedRoot)) file else null
    }

    private fun incomingQuarantineDirectory(): File =
        quarantineVaultManager.incomingVaultDir

    private fun computeFileSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buf = ByteArray(16384)
            var r: Int
            while (fis.read(buf).also { r = it } != -1) {
                digest.update(buf, 0, r)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun recoverInterruptedQuarantineScans() {
        scope.launch {
            val interrupted = transferDao.getTransfersBySecurityState("SCANNING")
            for (transfer in interrupted) {
                if (!transfer.isIncoming || transfer.status != "VERIFYING") continue
                val file = File(incomingQuarantineDirectory(), "quarantine_${transfer.transferId}.tmp")
                if (file.isFile && file.length() == transfer.fileSizeBytes) {
                    Log.i(TAG, "Resuming receiver scan for interrupted transfer #${transfer.transferId}")
                    finalizeIncomingFile(transfer.transferId, transfer, file)
                } else {
                    transferDao.updateScanResult(
                        transfer.transferId,
                        "RESTRICTED",
                        "INCONCLUSIVE",
                        "Incomplete quarantine file after interrupted scan"
                    )
                    transferDao.updateStatus(transfer.transferId, "SCAN_ERROR")
                }
            }
        }
    }

    private fun cleanupTransfer(transferId: Long) {
        chunkIntegrityVerifier.unregisterSession(transferId)
        val session = activeSessions.remove(transferId)
        if (session != null) {
            session.close()
        } else {
            val dc = activeDataChannels.remove(transferId)
            val pc = activePeerConnections.remove(transferId)
            WebRtcClient.safeDisposeSession(dc, pc)
        }
        activeDataChannels.remove(transferId)
        activePeerConnections.remove(transferId)
        activeFileDescriptors.remove(transferId)?.close()
        try {
            activeRandomAccessFiles.remove(transferId)?.close()
        } catch (_: Exception) {}
    }

    private fun getMyNxId(): String {
        return secureStorage.getActiveNxId() ?: "NX-ANONYMOUS"
    }

    companion object {
        private const val TAG = "P2PTransferRepo"
    }
}

private open class SimplePeerConnectionObserver : PeerConnection.Observer {
    override fun onSignalingChange(state: PeerConnection.SignalingState) {}
    override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {}
    override fun onIceConnectionReceivingChange(receiving: Boolean) {}
    override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {}
    override fun onIceCandidate(candidate: IceCandidate) {}
    override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}
    override fun onAddStream(stream: org.webrtc.MediaStream) {}
    override fun onRemoveStream(stream: org.webrtc.MediaStream) {}
    override fun onDataChannel(dataChannel: DataChannel) {}
    override fun onRenegotiationNeeded() {}
    override fun onAddTrack(receiver: org.webrtc.RtpReceiver, mediaStreams: Array<out org.webrtc.MediaStream>) {}
}
