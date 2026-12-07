package com.nexa.app.data.repository

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import com.nexa.app.core.dtn.BlindTokenGenerator
import com.nexa.app.core.media.BlindMediaVaultEngine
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
import com.nexa.app.core.transfer.AdaptiveTransferController
import com.nexa.app.core.transfer.DownloadRangePolicy
import com.nexa.app.core.transfer.NetworkHandoffPolicy
import com.nexa.app.core.transfer.StreamByteCapGuard
import com.nexa.app.core.transfer.TransferWatchdog
import com.nexa.app.core.transfer.VaultDedupIndex
import com.nexa.app.data.remote.media.HttpStatusException
import com.nexa.app.core.network.NetworkTypeState
import com.nexa.app.core.ordering.ChatOutboxQueueManager
import com.nexa.app.core.ordering.IncomingSequenceReorderBuffer
import com.nexa.app.core.ordering.OrderedIncomingItem
import com.nexa.app.core.presence.DefaultPresenceRepository
import com.nexa.app.core.presence.PresenceRepository
import com.nexa.app.core.security.LocalMediaSandboxManager
import com.nexa.app.core.transfer.ChunkedMediaTransferEngine
import com.nexa.app.data.local.entity.ReorderBufferEntity
import com.nexa.app.data.remote.dtn.MeshState
import com.nexa.app.data.transport.MediaAttachmentKind
import com.nexa.app.data.transport.OutboundRoute
import com.nexa.app.data.transport.TransportRouter
import com.nexa.app.domain.model.TransferStage
import com.nexa.app.domain.repository.DtnRepository

class P2PTransferRepositoryImpl(
    private val context: Context,
    private val transferDao: FileTransferDao,
    private val signalingClient: SignalingClient,
    private val webRtcClient: WebRtcClient?,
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
    val chunkedTransferEngine: ChunkedMediaTransferEngine = ChunkedMediaTransferEngine(),
    val localMediaSandboxManager: LocalMediaSandboxManager = LocalMediaSandboxManager(context),
    private val presenceRepository: PresenceRepository? = DefaultPresenceRepository.getInstance(),
    private val dtnRepository: DtnRepository? = null,
    private val isRecipientOnlineOverride: ((String) -> Boolean)? = null,
    private val isTransportConnectedOverride: (() -> Boolean)? = null,
    private val signalingSender: ((SignalingMessage) -> Boolean)? = null,
    /**
     * Ephemeral 30-day self-destruct buffer (see [com.nexa.app.core.transfer.EphemeralBufferPolicy]).
     * Ciphertext only, deleted the moment the recipient's verified download completes, and hard-expired
     * after 30 days if never downloaded. Direct WebRTC P2P always wins when both peers are online.
     */
    private val allowCloudStorageUploads: Boolean = com.nexa.app.core.transfer.EphemeralBufferPolicy.ENABLED
) : P2PTransferRepository {

    /** In-memory CEK/URL for an undownloaded ephemeral offer (never persisted, never on our disk). */
    private data class EphemeralOffer(
        val objectKey: String,
        val downloadUrl: String,
        val cipherHash: String,
        val mediaKey: ByteArray,
        val iv: ByteArray,
        val expiresAt: Long
    )

    private val pendingEphemeralOffers = ConcurrentHashMap<Long, EphemeralOffer>()

    /** Wakes PAUSED / RECONNECTING downloads the moment a validated network appears (VPN toggle). */
    private val transferRecoverySupervisor = com.nexa.app.core.transfer.TransferRecoverySupervisor(
        // DB-backed on purpose: the in-memory offer map is empty after a process restart, which
        // would leave a 45%-downloaded transfer stuck forever.
        scanRecoverable = {
            transferDao.getAutoRecoverableDownloads()
                .filter {
                    com.nexa.app.core.transfer.DownloadRangePolicy.shouldAutoRecover(
                        it.status,
                        it.securityState
                    )
                }
                .map { it.transferId }
        },
        resumeTransfer = { id ->
            val pendingTransfer = transferDao.getTransferById(id)
            if (pendingTransfer != null) downloadEphemeralTransfer(pendingTransfer)
        }
    )

    var deliveryAckSender: (suspend (transferId: Long, peerNxId: String) -> Boolean)? = null
    var onOfflineTransferQueued: (() -> Unit)? = null
    var r2RelayPacketSender: (suspend (recipientNxId: String, payloadJson: String) -> Boolean)? = null
    var sessionTokenProvider: (() -> String?)? = { secureStorage.getSessionToken() }

    /**
     * Group R2 bookkeeping (wired by [com.nexa.app.NexaApplication]).
     *
     * A group attachment is encrypted and uploaded **once**; the backend must still learn about the
     * object so it can enforce the 20-day TTL and delete the blob as soon as every active member has
     * pulled it. Without this hook the object outlives its retention window.
     */
    var groupMediaRegistrar:
        (suspend (groupId: String, objectId: String, sha256: String, mediaCategory: String?, sentAt: Long) -> Unit)? = null

    /** Receiver side of the group ref-count: decrements `remainingDownloads`, deleting at zero. */
    var groupMediaDownloadConfirmer: (suspend (groupId: String, objectId: String) -> Unit)? = null

    /**
     * Resolves every active group member that can still serve the attachment (sender + members that
     * already downloaded). Called when the R2 buffer expired and the sender may be offline.
     */
    var groupMediaSeederLookup: (suspend (groupId: String, transferId: String) -> List<String>)? = null

    /** Scenario 35: blocked peers must never be selected as a P2P seeder for a group pull. */
    var isPeerBlocked: (suspend (String) -> Boolean)? = null

    private fun isGroupConversation(conversationId: String): Boolean =
        conversationId.startsWith("GRP-", ignoreCase = true) ||
            conversationId.startsWith("grp_", ignoreCase = true) ||
            conversationId.contains("group", ignoreCase = true)

    private fun dispatchSignalingMessage(msg: SignalingMessage): Boolean {
        return signalingSender?.invoke(msg) ?: signalingClient.sendMessage(msg)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var networkDebounceJob: Job? = null

    private val _incomingOffers = MutableSharedFlow<SignalingMessage.OfferTransfer>(extraBufferCapacity = 16)

    // Active WebRTC PeerConnections, DataChannels, Sessions and file handles indexed by transferId
    private val activePeerConnections = ConcurrentHashMap<Long, PeerConnection>()
    private val activeDataChannels = ConcurrentHashMap<Long, DataChannel>()
    private val activeSessions = ConcurrentHashMap<Long, WebRtcSession>()
    private val activeFileDescriptors = ConcurrentHashMap<Long, ParcelFileDescriptor>()
    private val activeRandomAccessFiles = ConcurrentHashMap<Long, RandomAccessFile>()
    private val lastGeneratedTransferId = java.util.concurrent.atomic.AtomicLong(0L)
    private val deferredOutboxSlots = ConcurrentHashMap<Long, ChatOutboxQueueManager.DeferredOutboxSlot>()

    private fun nextTransferId(): Long {
        while (true) {
            val prev = lastGeneratedTransferId.get()
            val candidate = maxOf(System.currentTimeMillis(), prev + 1L)
            if (lastGeneratedTransferId.compareAndSet(prev, candidate)) {
                return candidate
            }
        }
    }

    private suspend fun persistReservedTransferRow(
        transferId: Long,
        conversationId: String,
        fileName: String,
        fileSizeBytes: Long,
        fileUri: Uri?,
        allocated: com.nexa.app.core.ordering.AllocatedSequence,
        caption: String?,
        isForwarded: Boolean
    ) {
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
            localUri = fileUri?.toString() ?: "",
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
    }

    init {
        incomingReorderBuffer?.registerDefaultCommitHandler(ReorderBufferEntity.TYPE_TRANSFER) { item ->
            if (item is OrderedIncomingItem.TransferOfferItem) {
                commitIncomingTransferOffer(item)
            }
        }
        observeSignalingMessages()
        observeNetworkChanges()
        observePresenceForOfflineFlush()
        observeNearbyMeshForOfflineFlush()
        recoverInterruptedQuarantineScans()
        recoverInterruptedDownloads()
    }

    /**
     * Scenario 26 — after a restart/battery death, resume downloads that were interrupted part-way
     * instead of leaving the card stuck. If the per-file CEK is gone (it is never persisted),
     * `downloadEphemeralTransfer` safely falls back to a silent P2P re-pull from the sender.
     */
    private fun recoverInterruptedDownloads() {
        scope.launch {
            val recoverable = runCatching { transferDao.getAutoRecoverableDownloads() }
                .getOrDefault(emptyList())
            for (transfer in recoverable) {
                if (!com.nexa.app.core.transfer.DownloadRangePolicy.shouldAutoRecover(
                        transfer.status,
                        transfer.securityState
                    )
                ) {
                    continue
                }
                Log.i(TAG, "Resuming interrupted download #${transfer.transferId} after restart")
                runCatching { downloadEphemeralTransfer(transfer) }
                    .onFailure { Log.w(TAG, "Interrupted download #${transfer.transferId} could not resume: ${it.message}") }
            }
        }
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

    override suspend fun prepareDeferredTransferSlot(
        conversationId: String,
        fileUri: Uri,
        fileName: String,
        estimatedSizeBytes: Long
    ): Result<Long?> = withContext(Dispatchers.IO) {
        try {
            val transferId = nextTransferId()
            val messageId = "transfer_$transferId"
            val slot = outboxQueueManager.reserveDeferredEnqueue(
                conversationId = conversationId,
                transferId = transferId,
                messageId = messageId,
                onReserved = { allocated ->
                    persistReservedTransferRow(
                        transferId = transferId,
                        conversationId = conversationId,
                        fileName = fileName,
                        fileSizeBytes = estimatedSizeBytes,
                        fileUri = fileUri,
                        allocated = allocated,
                        caption = null,
                        isForwarded = false
                    )
                }
            )
            deferredOutboxSlots[transferId] = slot
            Result.success(transferId)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to reserve deferred FIFO slot", e)
            Result.failure(e)
        }
    }

    override suspend fun cancelDeferredTransferSlot(transferId: Long) {
        withContext(Dispatchers.IO) {
            val slot = deferredOutboxSlots.remove(transferId)
            slot?.cancelOrFail(kotlinx.coroutines.CancellationException("Transfer cancelled before dispatch"))
            runCatching { transferDao.deleteTransfer(transferId) }
        }
    }

    override suspend fun initiateTransfer(
        conversationId: String,
        recipientNxId: String,
        fileUri: Uri,
        fileName: String,
        fileSizeBytes: Long,
        caption: String?,
        isOriginalQuality: Boolean,
        isForwarded: Boolean,
        reservedTransferId: Long?
    ): Result<Long> = initiateTransferInternal(
        conversationId = conversationId,
        recipientNxId = recipientNxId,
        fileUri = fileUri,
        sourceFile = null,
        fileName = fileName,
        fileSizeBytes = fileSizeBytes,
        caption = caption,
        isOriginalQuality = isOriginalQuality,
        isForwarded = isForwarded,
        reservedTransferId = reservedTransferId
    )

    suspend fun initiateTransferFromFile(
        conversationId: String,
        recipientNxId: String,
        sourceFile: File,
        fileName: String = sourceFile.name,
        caption: String? = null,
        isOriginalQuality: Boolean = false,
        isForwarded: Boolean = false
    ): Result<Long> = initiateTransferInternal(
        conversationId = conversationId,
        recipientNxId = recipientNxId,
        fileUri = null,
        sourceFile = sourceFile,
        fileName = fileName,
        fileSizeBytes = sourceFile.length(),
        caption = caption,
        isOriginalQuality = isOriginalQuality,
        isForwarded = isForwarded,
        reservedTransferId = null
    )

    private suspend fun initiateTransferInternal(
        conversationId: String,
        recipientNxId: String,
        fileUri: Uri?,
        sourceFile: File?,
        fileName: String,
        fileSizeBytes: Long,
        caption: String?,
        isOriginalQuality: Boolean,
        isForwarded: Boolean,
        reservedTransferId: Long?
    ): Result<Long> = withContext(Dispatchers.IO) {
        try {
            val myNxId = getMyNxId()
            val existingSlot = if (reservedTransferId != null) {
                deferredOutboxSlots.remove(reservedTransferId)
            } else {
                null
            }
            val transferId = existingSlot?.transferId ?: nextTransferId()
            val messageId = "transfer_$transferId"

            val dispatchBlock: suspend (com.nexa.app.core.ordering.AllocatedSequence) -> Result<Long> = dispatch@{ allocated ->
                    // 1. Storage Headroom Validation
                    transferDao.updateScanProgress(transferId, TransferStage.SANDBOX_SCANNING.name, 0)
                    if (!quarantineVaultManager.hasSufficientStorage(fileSizeBytes)) {
                        transferDao.updateStageAndSecurity(
                            transferId = transferId,
                            stage = TransferStage.FAILED.name,
                            progressPercent = 0,
                            transferredBytes = 0L,
                            status = "FAILED",
                            securityState = "FAILED"
                        )
                        return@dispatch Result.failure(
                            IllegalStateException("Insufficient storage space to secure file in sandbox")
                        )
                    }

                    // 2. STAGE 1: Isolated Copy into NEXA private directory (filesDir/nexa_media_vault/outgoing/)
                    // Original gallery/storage file is never modified, locked, or deleted.
                    val copyResult = when {
                        sourceFile != null -> localMediaSandboxManager.copyFileToOutgoingSandbox(
                            sourceFile = sourceFile,
                            declaredFileName = fileName
                        )
                        fileUri != null -> localMediaSandboxManager.copyUriToOutgoingSandbox(
                            uri = fileUri,
                            declaredFileName = fileName
                        )
                        else -> Result.failure(IllegalArgumentException("No file URI or physical file provided"))
                    }
                    val isolatedCopy = copyResult.getOrElse { error ->
                        transferDao.updateStageAndSecurity(
                            transferId = transferId,
                            stage = TransferStage.FAILED.name,
                            progressPercent = 0,
                            transferredBytes = 0L,
                            status = "FAILED",
                            securityState = "FAILED"
                        )
                        return@dispatch Result.failure(error)
                    }

                    // 3. STAGE 2: Content-addressable dedup. Forwarding (or re-sharing) a file whose
                    // SHA-256 is already in nexa_media_vault/verified/ skips the 3-pass scan, EXIF
                    // scrub, compression and the second vault copy entirely.
                    transferDao.markScanning(transferId)
                    transferDao.updateScanProgress(transferId, TransferStage.SANDBOX_SCANNING.name, 2)
                    val dedupExtension = isolatedCopy.sanitizedFileName.substringAfterLast('.', "bin")
                    val dedup = VaultDedupIndex.lookup(
                        vaultDir = localMediaSandboxManager.verifiedDir,
                        sha256Hex = isolatedCopy.sha256Hex,
                        extension = dedupExtension,
                        expectedSizeBytes = isolatedCopy.sizeBytes
                    ) { true }

                    val verifiedLocalFile: File
                    if (dedup.skipScan && dedup.file != null) {
                        localMediaSandboxManager.purgeSandboxCopy(isolatedCopy.sandboxFile)
                        verifiedLocalFile = dedup.file
                        transferDao.updateScanProgress(transferId, TransferStage.SANDBOX_SCANNING.name, 100)
                        chunkedTransferEngine.updateStageProgress(
                            transferId = transferId,
                            fileName = isolatedCopy.sanitizedFileName,
                            stage = TransferStage.SANDBOX_SCANNING,
                            transferredBytes = isolatedCopy.sizeBytes,
                            totalBytes = isolatedCopy.sizeBytes,
                            isIncoming = false,
                            overridePercent = 100
                        )
                        Log.i(TAG, "Vault dedup hit for transfer #$transferId (sha=${isolatedCopy.sha256Hex.take(12)}…): scan/copy skipped")
                    } else {
                        // 3b. STAGE 2: Multi-pass Deep Security & Steganography Scan on isolated NEXA copy (0% -> 100%)
                        val scanReport = mediaSecurityScanner.scanFileWithProgress(
                            file = isolatedCopy.sandboxFile,
                            declaredFileName = isolatedCopy.originalFileName
                        ) { scanPct ->
                            transferDao.updateScanProgress(
                                transferId = transferId,
                                stage = TransferStage.SANDBOX_SCANNING.name,
                                scanProgressPercent = scanPct
                            )
                            chunkedTransferEngine.updateStageProgress(
                                transferId = transferId,
                                fileName = isolatedCopy.sanitizedFileName,
                                stage = TransferStage.SANDBOX_SCANNING,
                                transferredBytes = 0L,
                                totalBytes = isolatedCopy.sizeBytes,
                                isIncoming = false,
                                overridePercent = scanPct
                            )
                        }

                        if (scanReport.isRejected) {
                            Log.w(TAG, "Sandbox security rejected file '$fileName': ${scanReport.reason} (threat=${scanReport.threatCategory})")
                            localMediaSandboxManager.purgeSandboxCopy(isolatedCopy.sandboxFile)
                            val entity = TransferEntity(
                                transferId = transferId,
                                conversationId = conversationId,
                                fileName = isolatedCopy.sanitizedFileName,
                                fileSizeBytes = isolatedCopy.sizeBytes,
                                localUri = "",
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
                                threatDetails = scanReport.reason ?: "Blocked by Sandbox Security",
                                caption = caption,
                                transferStage = TransferStage.BLOCKED_THREAT.name,
                                progressPercent = 100,
                                scanProgressPercent = 100,
                                transferredBytes = 0L,
                                isForwarded = isForwarded
                            )
                            transferDao.insertTransfer(entity)
                            chunkedTransferEngine.updateStageProgress(
                                transferId = transferId,
                                fileName = isolatedCopy.sanitizedFileName,
                                stage = TransferStage.BLOCKED_THREAT,
                                transferredBytes = 0L,
                                totalBytes = isolatedCopy.sizeBytes,
                                isIncoming = false,
                                overridePercent = 100
                            )
                            return@dispatch Result.failure(
                                SecurityException("Blocked by Sandbox Security: ${scanReport.reason}")
                            )
                        }

                        // 4. Metadata scrubbing (EXIF/GPS) & type-aware optimization on NEXA's isolated copy ONLY
                        val ext = isolatedCopy.sanitizedFileName.substringAfterLast('.', "").lowercase()
                        localMediaSandboxManager.scrubImageMetadataInPlace(isolatedCopy.sandboxFile, ext)

                        var workingSandboxFile = isolatedCopy.sandboxFile
                        if (!isOriginalQuality) {
                            val compResult = mediaCompressor.processMedia(
                                workingSandboxFile,
                                isolatedCopy.sanitizedFileName,
                                mode = com.nexa.app.core.media.MediaCompressionMode.SMART_DEFAULT
                            )
                            if (compResult.isSuccess) {
                                val comp = compResult.getOrThrow()
                                if (comp.isCompressed && comp.compressedSizeBytes < workingSandboxFile.length()) {
                                    val replaced = localMediaSandboxManager.copyFileToOutgoingSandbox(
                                        sourceFile = comp.processedFile,
                                        declaredFileName = isolatedCopy.sanitizedFileName,
                                        mimeType = isolatedCopy.mimeType
                                    )
                                    if (replaced.isSuccess) {
                                        localMediaSandboxManager.purgeSandboxCopy(workingSandboxFile)
                                        workingSandboxFile = replaced.getOrThrow().sandboxFile
                                    }
                                    if (comp.processedFile.exists()) comp.processedFile.delete()
                                }
                            }
                        }

                        // Promote verified copy into content-addressed NEXA verified storage
                        // (nexa_media_vault/verified/<sha256>.<ext>) so a later forward is a 0 ms hit.
                        verifiedLocalFile = localMediaSandboxManager.promoteToVerifiedLocalCopy(
                            outgoingSandboxFile = workingSandboxFile,
                            sanitizedFileName = isolatedCopy.sanitizedFileName
                        ).getOrElse { error ->
                            localMediaSandboxManager.purgeSandboxCopy(workingSandboxFile)
                            transferDao.updateStageAndSecurity(
                                transferId = transferId,
                                stage = TransferStage.FAILED.name,
                                progressPercent = 0,
                                transferredBytes = 0L,
                                status = "FAILED",
                                securityState = "FAILED"
                            )
                            return@dispatch Result.failure(error)
                        }
                    }

                    // Lock encrypted bundle at rest via AndroidKeyStore AES-256-GCM (Keystore generates IV)
                    val stagedArtifact = quarantineVaultManager.stageOutgoingFromFile(
                        file = verifiedLocalFile,
                        transferId = transferId,
                        declaredFileName = isolatedCopy.sanitizedFileName,
                        mimeType = isolatedCopy.mimeType
                    ).getOrElse { error ->
                        transferDao.updateStageAndSecurity(
                            transferId = transferId,
                            stage = TransferStage.FAILED.name,
                            progressPercent = 0,
                            transferredBytes = 0L,
                            status = "FAILED",
                            securityState = "FAILED"
                        )
                        return@dispatch Result.failure(error)
                    }

                    val effectiveFileSizeBytes = stagedArtifact.rawSizeBytes
                    val effectiveFileHash = stagedArtifact.rawSha256Hex
                    val totalChunks = ((effectiveFileSizeBytes + FileChunk.DEFAULT_CHUNK_SIZE - 1) / FileChunk.DEFAULT_CHUNK_SIZE).toInt().coerceAtLeast(1)

                    // 5. STAGE 3: Post-Scan Internet-Only Routing (WebRTC P2P Direct -> 4.5s ICE Circuit Breaker -> R2 Encrypted Fallback)
                    // HARD LOCK: every file/media attachment is Internet-only. Even if the chat route selector is
                    // set to SMS or Mesh (text-only transports), this pipeline has no SMS/Mesh branch at all.
                    val mediaKind = MediaAttachmentKind.fromFileName(stagedArtifact.originalFileName)
                    val mediaPolicy = TransportRouter.enforceFileMediaInternetOnly(OutboundRoute.INTERNET, mediaKind)
                    check(mediaPolicy.effectiveRoute == OutboundRoute.INTERNET) {
                        "Hard lock violation: $mediaKind attachment must never leave the Internet pipeline"
                    }
                    Log.d(TAG, "Internet-only media policy for transfer #$transferId: ${mediaPolicy.reason}")

                    val hasInternet = hasInternetTransportNow()
                    val isPeerOnline = isRecipientOnlineOverride?.invoke(recipientNxId)
                        ?: (presenceRepository?.getPeerPresence(recipientNxId)?.isOnline == true)
                    val isGroup = isGroupTarget(conversationId, recipientNxId)
                    val isOnlineP2PReady = hasInternet && !isGroup && isPeerOnline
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

                    val dispatchedOverSignaling = if (isOnlineP2PReady) {
                        dispatchSignalingMessage(offer)
                    } else {
                        false
                    }

                    if (dispatchedOverSignaling) {
                        val entity = TransferEntity(
                            transferId = transferId,
                            conversationId = conversationId,
                            fileName = stagedArtifact.originalFileName,
                            fileSizeBytes = effectiveFileSizeBytes,
                            localUri = verifiedLocalFile.absolutePath,
                            fileHash = effectiveFileHash,
                            chunksCompleted = 0,
                            totalChunks = totalChunks,
                            status = "SENT",
                            isIncoming = false,
                            timestamp = transferId,
                            clientSeq = allocated.clientSeq,
                            prevMessageId = allocated.prevMessageId,
                            securityState = "WAITING_FOR_RECEIVER",
                            scanResult = "SAFE",
                            quarantinePath = stagedArtifact.encryptedFile.absolutePath,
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
                        scheduleOfferCircuitBreakerFallback(transferId)
                        runCatching { P2PTransferService.start(context, transferId, stagedArtifact.originalFileName) }
                        runCatching {
                            com.nexa.app.NexaApplication.instance.soundManager.playEventSound(
                                com.nexa.app.data.local.preferences.SoundCategory.TRANSFER_STARTED,
                                eventKey = "transfer_started_$transferId"
                            )
                        }
                        Log.i(TAG, "Initiated online E2EE file transfer #$transferId (seq=${allocated.clientSeq}) for ${stagedArtifact.originalFileName}")
                    } else if (!allowCloudStorageUploads) {
                        // ZERO-CLOUD POLICY: recipient offline / group fan-out never uploads to R2 or S3.
                        // The verified, encrypted file stays staged in the sender's vault at "Waiting for recipient".
                        val entity = TransferEntity(
                            transferId = transferId,
                            conversationId = conversationId,
                            fileName = stagedArtifact.originalFileName,
                            fileSizeBytes = effectiveFileSizeBytes,
                            localUri = verifiedLocalFile.absolutePath,
                            fileHash = effectiveFileHash,
                            chunksCompleted = 0,
                            totalChunks = totalChunks,
                            status = "QUEUED_OFFLINE",
                            isIncoming = false,
                            timestamp = transferId,
                            clientSeq = allocated.clientSeq,
                            prevMessageId = allocated.prevMessageId,
                            securityState = "VERIFIED_OFFLINE_QUEUED",
                            scanResult = "SAFE",
                            quarantinePath = stagedArtifact.encryptedFile.absolutePath,
                            senderScanReported = "SAFE",
                            isExplicitlyAccepted = true,
                            caption = caption,
                            transferStage = TransferStage.QUEUED_OFFLINE.name,
                            progressPercent = 100,
                            scanProgressPercent = 100,
                            transferredBytes = effectiveFileSizeBytes,
                            isForwarded = isForwarded
                        )
                        transferDao.insertTransfer(entity)
                        chunkedTransferEngine.updateStageProgress(
                            transferId = transferId,
                            fileName = stagedArtifact.originalFileName,
                            stage = TransferStage.QUEUED_OFFLINE,
                            transferredBytes = effectiveFileSizeBytes,
                            totalBytes = effectiveFileSizeBytes,
                            isIncoming = false,
                            overridePercent = 100
                        )
                        onOfflineTransferQueued?.invoke()
                        Log.i(TAG, "Zero-cloud: recipient/group not P2P-ready; transfer #$transferId staged locally at QUEUED_OFFLINE (waiting for recipient)")
                    } else if (hasInternet && (isGroup || !isPeerOnline) && r2FallbackService != null && r2RelayPacketSender != null) {
                        val entity = TransferEntity(
                            transferId = transferId,
                            conversationId = conversationId,
                            fileName = stagedArtifact.originalFileName,
                            fileSizeBytes = effectiveFileSizeBytes,
                            localUri = verifiedLocalFile.absolutePath,
                            fileHash = effectiveFileHash,
                            chunksCompleted = 0,
                            totalChunks = totalChunks,
                            status = "TRANSFERRING",
                            isIncoming = false,
                            timestamp = transferId,
                            clientSeq = allocated.clientSeq,
                            prevMessageId = allocated.prevMessageId,
                            securityState = "WAITING_FOR_RECEIVER",
                            scanResult = "SAFE",
                            quarantinePath = stagedArtifact.encryptedFile.absolutePath,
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
                        val r2Result = executeR2EncryptedFallback(
                            transferId = transferId,
                            sourceFile = verifiedLocalFile,
                            recipientNxId = recipientNxId,
                            conversationId = conversationId,
                            fileName = stagedArtifact.originalFileName,
                            fileHash = effectiveFileHash,
                            clientSeq = allocated.clientSeq,
                            prevMessageId = allocated.prevMessageId,
                            caption = caption
                        )
                        if (r2Result.isFailure) {
                            transferDao.updateStageAndSecurity(
                                transferId = transferId,
                                stage = TransferStage.QUEUED_OFFLINE.name,
                                progressPercent = 100,
                                transferredBytes = effectiveFileSizeBytes,
                                status = "QUEUED_OFFLINE",
                                securityState = "VERIFIED_OFFLINE_QUEUED"
                            )
                            onOfflineTransferQueued?.invoke()
                            Log.w(TAG, "Immediate R2 fallback failed for transfer #$transferId; queued offline for retry")
                        }
                    } else {
                        // Internet offline (or R2 fallback unconfigured): Persist cleanly in offline Internet-only FIFO queue
                        val entity = TransferEntity(
                            transferId = transferId,
                            conversationId = conversationId,
                            fileName = stagedArtifact.originalFileName,
                            fileSizeBytes = effectiveFileSizeBytes,
                            localUri = verifiedLocalFile.absolutePath,
                            fileHash = effectiveFileHash,
                            chunksCompleted = 0,
                            totalChunks = totalChunks,
                            status = "QUEUED_OFFLINE",
                            isIncoming = false,
                            timestamp = transferId,
                            clientSeq = allocated.clientSeq,
                            prevMessageId = allocated.prevMessageId,
                            securityState = "VERIFIED_OFFLINE_QUEUED",
                            scanResult = "SAFE",
                            quarantinePath = stagedArtifact.encryptedFile.absolutePath,
                            senderScanReported = "SAFE",
                            isExplicitlyAccepted = true,
                            caption = caption,
                            transferStage = TransferStage.QUEUED_OFFLINE.name,
                            progressPercent = 100,
                            scanProgressPercent = 100,
                            transferredBytes = effectiveFileSizeBytes,
                            isForwarded = isForwarded
                        )
                        transferDao.insertTransfer(entity)
                        chunkedTransferEngine.updateStageProgress(
                            transferId = transferId,
                            fileName = stagedArtifact.originalFileName,
                            stage = TransferStage.QUEUED_OFFLINE,
                            transferredBytes = effectiveFileSizeBytes,
                            totalBytes = effectiveFileSizeBytes,
                            isIncoming = false,
                            overridePercent = 100
                        )
                        onOfflineTransferQueued?.invoke()
                        Log.i(TAG, "Internet/Peer unavailable: verified & queued transfer #$transferId (seq=${allocated.clientSeq}) locally without error")
                    }

                    Result.success(transferId)
                }

            if (existingSlot != null) {
                @Suppress("UNCHECKED_CAST")
                existingSlot.completeAndAwaitDispatch(dispatchBlock) as Result<Long>
            } else {
                outboxQueueManager.reserveAndEnqueue(
                    conversationId = conversationId,
                    messageId = messageId,
                    onReserved = { allocated ->
                        persistReservedTransferRow(
                            transferId = transferId,
                            conversationId = conversationId,
                            fileName = fileName,
                            fileSizeBytes = fileSizeBytes,
                            fileUri = fileUri,
                            allocated = allocated,
                            caption = caption,
                            isForwarded = isForwarded
                        )
                    },
                    onDispatch = dispatchBlock
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error initiating P2P transfer", e)
            Result.failure(e)
        }
    }

    override suspend fun acceptTransfer(transferId: Long): Result<Unit> = withContext(Dispatchers.IO) {
        val transfer = transferDao.getTransferById(transferId)
            ?: return@withContext Result.failure(IllegalArgumentException("Transfer not found"))

        // Zero-wait async delivery: an ephemeral-buffer file card is downloaded only when the
        // recipient explicitly taps Download, so 0 MB of device storage is used before that.
        if (transfer.isIncoming &&
            (transfer.securityState == "AWAITING_DOWNLOAD" || transfer.securityState == "PARTIAL_DOWNLOAD")
        ) {
            return@withContext downloadEphemeralTransfer(transfer)
        }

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
                        is SignalingMessage.RequestChunks -> handleChunkRepairRequest(msg)
                        is SignalingMessage.FileReRequest -> handleFileReRequest(msg)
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
        val dataChannelOpened = java.util.concurrent.atomic.AtomicBoolean(false)
        val dataChannel = webRtcClient?.createDataChannel(pc, WebRtcClient.DATA_CHANNEL_LABEL)
        if (dataChannel != null) {
            activeDataChannels[transferId] = dataChannel
            activeSessions[transferId]?.dataChannel = dataChannel
            dataChannel.registerObserver(object : DataChannel.Observer {
                override fun onBufferedAmountChange(previousAmount: Long) {}
                override fun onStateChange() {
                    if (dataChannel.state() == DataChannel.State.OPEN &&
                        dataChannelOpened.compareAndSet(false, true)
                    ) {
                        // Resume from the last verified chunk so an interruption at 45% continues at 45%.
                        Log.i(TAG, "DataChannel is OPEN on Sender! Commencing stream from chunk #${transfer.chunksCompleted}...")
                        startSenderStreaming(transferId, transfer, dataChannel, transfer.chunksCompleted)
                    }
                }

                override fun onMessage(buffer: DataChannel.Buffer) {}
            })
        }

        // 2b. 4.5-Second ICE/DataChannel Circuit Breaker.
        // ZERO-CLOUD POLICY: on stall the verified artifact simply stays staged on the sender at
        // "Waiting for recipient" and is re-offered over P2P on the next presence/network event.
        // No cloud bucket upload is ever performed.
        if (!allowCloudStorageUploads) {
            scope.launch {
                kotlinx.coroutines.delay(com.nexa.app.core.media.MediaRoutingCoordinator.ICE_GATHERING_TIMEOUT_MS)
                val latest = transferDao.getTransferById(transferId)
                if (!dataChannelOpened.get() &&
                    latest != null &&
                    latest.status in setOf("CONNECTING", "PENDING", "SENT")
                ) {
                    Log.w(TAG, "WebRTC P2P DataChannel did not open within 4.5s for transfer #$transferId; keeping it staged on the sender (waiting for recipient).")
                    cleanupTransfer(transferId)
                    markTransferWaitingForRecipient(transferId)
                }
            }
        } else if (r2FallbackService != null && r2RelayPacketSender != null) {
            scope.launch {
                kotlinx.coroutines.delay(com.nexa.app.core.media.MediaRoutingCoordinator.ICE_GATHERING_TIMEOUT_MS)
                val latest = transferDao.getTransferById(transferId)
                if (!dataChannelOpened.get() &&
                    latest != null &&
                    latest.status in setOf("CONNECTING", "PENDING", "SENT")
                ) {
                    val localCopy = resolveVerifiedTransferFile(latest)
                    val peerNxId = extractPeerNxId(latest.conversationId, getMyNxId())
                    if (localCopy != null && peerNxId.isNotBlank()) {
                        Log.w(TAG, "WebRTC P2P DataChannel timed out at 4.5s for transfer #$transferId; tripping circuit breaker to R2 Encrypted Fallback.")
                        cleanupTransfer(transferId)
                        executeR2EncryptedFallback(
                            transferId = transferId,
                            sourceFile = localCopy,
                            recipientNxId = peerNxId,
                            conversationId = latest.conversationId,
                            fileName = latest.fileName,
                            fileHash = latest.fileHash,
                            clientSeq = latest.clientSeq,
                            prevMessageId = latest.prevMessageId,
                            caption = latest.caption
                        )
                    }
                }
            }
        }

        // 3. Generate SDP Offer
        val offerResult = webRtcClient?.createOffer(pc)
        offerResult?.onSuccess { sdpOffer ->
            webRtcClient?.setLocalDescription(pc, sdpOffer)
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
        webRtcClient?.setRemoteDescription(pc, sdp)

        // If we are Receiver and received an Offer, generate Answer
        if (sdpType == SessionDescription.Type.OFFER) {
            val answerResult = webRtcClient?.createAnswer(pc)
            answerResult?.onSuccess { sdpAnswer ->
                webRtcClient?.setLocalDescription(pc, sdpAnswer)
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

    /**
     * Targeted CRC32 repair: re-stream only the frames the receiver rejected, instead of the whole
     * file. Runs on its own decrypted temp file so it never races the primary stream.
     */
    private suspend fun handleChunkRepairRequest(msg: SignalingMessage.RequestChunks) {
        val transfer = transferDao.getTransferById(msg.transferId) ?: return
        val channel = activeDataChannels[msg.transferId] ?: return
        if (msg.chunkIndices.isEmpty()) return
        scope.launch {
            val repairFile = File(context.cacheDir, "stream_sender_repair_${msg.transferId}.tmp")
            try {
                val decrypted = quarantineVaultManager.decryptOutgoingTo(msg.transferId, repairFile)
                if (decrypted.isFailure) {
                    Log.w(TAG, "Chunk repair #${msg.transferId} could not decrypt staged artifact")
                    return@launch
                }
                val bridge = FileDataChannelBridge(channel)
                bridge.streamChunks(repairFile, msg.transferId, msg.chunkIndices) { repairedIndex ->
                    Log.d(TAG, "Re-streamed repaired chunk #$repairedIndex for transfer #${msg.transferId}")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Chunk repair stream failed for #${msg.transferId}: ${e.message}")
            } finally {
                if (repairFile.exists()) repairFile.delete()
            }
        }
    }

    private fun requestChunkRepair(transferId: Long, chunkIndices: List<Int>, conversationId: String) {
        if (chunkIndices.isEmpty()) return
        val myNxId = getMyNxId()
        val peerNxId = extractPeerNxId(conversationId, myNxId)
        if (peerNxId.isBlank()) return
        scope.launch {
            signalingClient.sendMessage(
                SignalingMessage.RequestChunks(
                    transferId = transferId,
                    chunkIndices = chunkIndices,
                    senderNxId = myNxId,
                    recipientNxId = peerNxId
                )
            )
            Log.i(TAG, "Requested CRC32 repair for ${chunkIndices.size} chunk(s) of transfer #$transferId")
        }
    }

    private fun setupSenderPeerConnection(transferId: Long, transfer: TransferEntity): PeerConnection? {
        val pc = webRtcClient?.buildPeerConnection(object : SimplePeerConnectionObserver() {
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

            flushQueuedOfflineTransfers()

            Log.i(TAG, "Network interface transition detected: ${event.networkState} (handle=${event.networkHandle})")

            if (event.isOnline) {
                val recovered = transferRecoverySupervisor.onValidatedNetwork(event.linkChange.name.lowercase())
                if (recovered > 0) {
                    Log.i(TAG, "Validated network restored: auto-resumed $recovered paused download(s)")
                }
            }

            for ((transferId, session) in activeSessions) {
                val pc = activePeerConnections[transferId] ?: continue
                if (session.isClosed.get()) continue

                val transfer = transferDao.getTransferById(transferId) ?: continue
                val status = transfer.status
                if (status != "CONNECTING" && status != "TRANSFERRING") {
                    continue
                }

                val iceState = pc.iceConnectionState()
                val handleChanged = session.activeNetworkHandle != 0L && session.activeNetworkHandle != event.networkHandle
                // IP change on the same handle (tower switch / VPN toggle) must also restart ICE.
                val needsRestart = NetworkHandoffPolicy.shouldRestartIce(
                    transferStatus = status,
                    iceDisconnectedOrFailed = iceState == PeerConnection.IceConnectionState.DISCONNECTED ||
                        iceState == PeerConnection.IceConnectionState.FAILED,
                    handleChanged = handleChanged,
                    ipChanged = event.isIpChanged
                )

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
            val offerResult = webRtcClient?.restartIce(pc)
            offerResult?.onSuccess { sdpOffer ->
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
            }?.onFailure { e ->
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

        val pc = webRtcClient?.buildPeerConnection(object : SimplePeerConnectionObserver() {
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
                                    is ChunkVerificationResult.CorruptChunk -> {
                                        // Bit-flip on the network: keep the transfer alive and ask the
                                        // sender for only this frame. It was not marked as received,
                                        // so the retransmission is accepted normally.
                                        Log.w(TAG, "Transfer #$transferId CRC32 mismatch on chunk(s) ${verifyResult.indices}; requesting repair")
                                        requestChunkRepair(transferId, verifyResult.indices, transfer.conversationId)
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
                runCatching {
                    com.nexa.app.NexaApplication.instance.soundManager.playEventSound(
                        com.nexa.app.data.local.preferences.SoundCategory.TRANSFER_COMPLETED,
                        eventKey = "transfer_completed_$transferId"
                    )
                }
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
                runCatching {
                    com.nexa.app.NexaApplication.instance.soundManager.playEventSound(
                        com.nexa.app.data.local.preferences.SoundCategory.TRANSFER_FAILED,
                        eventKey = "transfer_failed_$transferId"
                    )
                }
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
                runCatching {
                    com.nexa.app.NexaApplication.instance.soundManager.playEventSound(
                        com.nexa.app.data.local.preferences.SoundCategory.TRANSFER_COMPLETED,
                        eventKey = "transfer_completed_rx_$transferId"
                    )
                }
                val peerNxId = extractPeerNxId(transfer.conversationId, getMyNxId())
                if (peerNxId.isNotBlank()) {
                    runCatching { deliveryAckSender?.invoke(transferId, peerNxId) }
                }
                Log.i(TAG, "Incoming file #$transferId passed the receiver 2nd scan; awaiting user acceptance.")
            } else {
                transferDao.updateTransferStage(transferId, TransferStage.BLOCKED_THREAT.name)
                runCatching {
                    com.nexa.app.NexaApplication.instance.soundManager.playEventSound(
                        com.nexa.app.data.local.preferences.SoundCategory.TRANSFER_FAILED,
                        eventKey = "transfer_blocked_rx_$transferId"
                    )
                }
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

    private fun resolveVerifiedTransferFile(transfer: TransferEntity): File? {
        if (transfer.localUri.isBlank()) return null
        val file = File(transfer.localUri)
        val legacyVerifiedRoot = File(context.filesDir, "verified_media").canonicalFile
        val vaultVerifiedRoot = localMediaSandboxManager.verifiedDir.canonicalFile
        val outgoingVaultRoot = quarantineVaultManager.outgoingVaultDir.canonicalFile
        val canonical = file.canonicalFile
        val isAllowedRoot = canonical.startsWith(legacyVerifiedRoot) ||
            canonical.startsWith(vaultVerifiedRoot) ||
            canonical.startsWith(outgoingVaultRoot)
        return if (file.exists() && file.isFile && isAllowedRoot) file else null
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
        val legacyVerifiedRoot = File(context.filesDir, "verified_media").canonicalFile
        val vaultVerifiedRoot = localMediaSandboxManager.verifiedDir.canonicalFile
        val isAllowedRoot = file.canonicalFile.startsWith(legacyVerifiedRoot) ||
            file.canonicalFile.startsWith(vaultVerifiedRoot)
        if (file.exists() && file.isFile && isAllowedRoot) file else null
    }

    private fun hasInternetTransportNow(): Boolean {
        return isTransportConnectedOverride?.invoke()
            ?: (signalingClient.isConnected() && (networkMonitor?.isOnline?.value ?: true))
    }

    private fun isGroupTarget(conversationId: String, recipientNxId: String): Boolean {
        return conversationId.startsWith("GRP-", ignoreCase = true) ||
            conversationId.startsWith("grp_", ignoreCase = true) ||
            conversationId.contains("group", ignoreCase = true) ||
            recipientNxId.startsWith("GRP-", ignoreCase = true)
    }

    /**
     * ZERO-CLOUD: keeps the verified artifact staged on the sender and flips the bubble back to
     * "\uD83D\uDD52 Waiting for recipient to come online" so the next presence/network event re-offers it P2P.
     * Nothing is ever uploaded to a cloud bucket.
     */
    private suspend fun markTransferWaitingForRecipient(transferId: Long) {
        val latest = transferDao.getTransferById(transferId) ?: return
        transferDao.updateStageAndSecurity(
            transferId = transferId,
            stage = TransferStage.QUEUED_OFFLINE.name,
            progressPercent = 100,
            transferredBytes = latest.fileSizeBytes,
            status = "QUEUED_OFFLINE",
            securityState = "VERIFIED_OFFLINE_QUEUED"
        )
        chunkedTransferEngine.updateStageProgress(
            transferId = transferId,
            fileName = latest.fileName,
            stage = TransferStage.QUEUED_OFFLINE,
            transferredBytes = latest.fileSizeBytes,
            totalBytes = latest.fileSizeBytes,
            isIncoming = false,
            overridePercent = 100
        )
        onOfflineTransferQueued?.invoke()
        Log.i(TAG, "Transfer #$transferId remains staged on sender at QUEUED_OFFLINE; no cloud upload performed.")
    }

    private fun scheduleOfferCircuitBreakerFallback(transferId: Long) {
        if (!allowCloudStorageUploads) {
            scope.launch {
                delay(com.nexa.app.core.media.MediaRoutingCoordinator.ICE_GATHERING_TIMEOUT_MS)
                val latest = transferDao.getTransferById(transferId) ?: return@launch
                if (activeSessions[transferId] == null &&
                    activeDataChannels[transferId] == null &&
                    latest.status == "SENT"
                ) {
                    Log.w(TAG, "OfferTransfer #$transferId received no P2P acceptance within 4.5s; keeping file staged on sender for the next P2P attempt.")
                    cleanupTransfer(transferId)
                    markTransferWaitingForRecipient(transferId)
                }
            }
            return
        }
        if (r2FallbackService == null || r2RelayPacketSender == null) return
        scope.launch {
            delay(com.nexa.app.core.media.MediaRoutingCoordinator.ICE_GATHERING_TIMEOUT_MS)
            val latest = transferDao.getTransferById(transferId) ?: return@launch
            if (activeSessions[transferId] == null &&
                activeDataChannels[transferId] == null &&
                latest.status == "SENT"
            ) {
                val localCopy = resolveVerifiedTransferFile(latest) ?: return@launch
                val peerNxId = extractPeerNxId(latest.conversationId, getMyNxId())
                if (peerNxId.isNotBlank() && hasInternetTransportNow()) {
                    Log.w(TAG, "OfferTransfer #$transferId received no P2P acceptance within 4.5s; tripping to R2 Encrypted Fallback.")
                    executeR2EncryptedFallback(
                        transferId = transferId,
                        sourceFile = localCopy,
                        recipientNxId = peerNxId,
                        conversationId = latest.conversationId,
                        fileName = latest.fileName,
                        fileHash = latest.fileHash,
                        clientSeq = latest.clientSeq,
                        prevMessageId = latest.prevMessageId,
                        caption = latest.caption
                    )
                }
            }
        }
    }

    private fun canDispatchToRecipientNow(recipientNxId: String): Boolean {
        val isTransportConnected = hasInternetTransportNow()
        val isPeerOnline = isRecipientOnlineOverride?.invoke(recipientNxId)
            ?: (presenceRepository?.getPeerPresence(recipientNxId)?.isOnline == true)
        return isTransportConnected && isPeerOnline
    }

    private fun observePresenceForOfflineFlush() {
        val repo = presenceRepository ?: return
        scope.launch {
            repo.observeAllPresence().collect { presenceMap ->
                if (presenceMap.values.any { it.isOnline }) {
                    flushQueuedOfflineTransfers()
                }
            }
        }
    }

    private fun observeNearbyMeshForOfflineFlush() {
        val mesh = dtnRepository ?: return
        scope.launch {
            mesh.meshState.collect { state ->
                if (state is MeshState.Connected) {
                    flushQueuedOfflineTransfers()
                }
            }
        }
    }

    /**
     * Automatically flushes locally verified offline-queued transfers in causal clientSeq order
     * strictly over Internet (never over Nearby Mesh or SMS).
     */
    suspend fun flushQueuedOfflineTransfers(): Int = withContext(Dispatchers.IO) {
        val queued = runCatching { transferDao.getQueuedOfflineTransfers() }.getOrDefault(emptyList())
        if (queued.isEmpty()) return@withContext 0
        val myNxId = getMyNxId()
        var flushed = 0
        for (transfer in queued) {
            val peerNxId = extractPeerNxId(transfer.conversationId, myNxId)
            val hasInternetTransport = hasInternetTransportNow()
            if (!hasInternetTransport) continue
            val isGroup = isGroupTarget(transfer.conversationId, peerNxId)

            if (!isGroup && canDispatchToRecipientNow(peerNxId)) {
                val offer = SignalingMessage.OfferTransfer(
                    transferId = transfer.transferId,
                    fileName = transfer.fileName,
                    fileSizeBytes = transfer.fileSizeBytes,
                    fileHash = transfer.fileHash,
                    senderNxId = myNxId,
                    recipientNxId = peerNxId,
                    senderScanStatus = "PASSED",
                    caption = transfer.caption,
                    clientSeq = transfer.clientSeq,
                    prevMessageId = transfer.prevMessageId,
                    conversationId = transfer.conversationId,
                    isForwarded = transfer.isForwarded
                )

                val sent = dispatchSignalingMessage(offer)
                if (sent) {
                    transferDao.updateStageAndSecurity(
                        transferId = transfer.transferId,
                        stage = TransferStage.TRANSFERRING.name,
                        progressPercent = 0,
                        transferredBytes = 0L,
                        status = "SENT",
                        securityState = "WAITING_FOR_RECEIVER"
                    )
                    chunkedTransferEngine.updateStageProgress(
                        transferId = transfer.transferId,
                        fileName = transfer.fileName,
                        stage = TransferStage.TRANSFERRING,
                        transferredBytes = 0L,
                        totalBytes = transfer.fileSizeBytes,
                        isIncoming = false,
                        overridePercent = 0
                    )
                    scheduleOfferCircuitBreakerFallback(transfer.transferId)
                    runCatching { P2PTransferService.start(context, transfer.transferId, transfer.fileName) }
                    flushed++
                    Log.i(TAG, "Auto-flushed offline queued transfer #${transfer.transferId} (seq=${transfer.clientSeq}) to $peerNxId")
                }
            } else if (allowCloudStorageUploads && r2FallbackService != null && r2RelayPacketSender != null) {
                val localCopy = resolveVerifiedTransferFile(transfer) ?: continue
                val fallbackRes = executeR2EncryptedFallback(
                    transferId = transfer.transferId,
                    sourceFile = localCopy,
                    recipientNxId = peerNxId,
                    conversationId = transfer.conversationId,
                    fileName = transfer.fileName,
                    fileHash = transfer.fileHash,
                    clientSeq = transfer.clientSeq,
                    prevMessageId = transfer.prevMessageId,
                    caption = transfer.caption
                )
                if (fallbackRes.isSuccess) {
                    flushed++
                }
            }
        }
        flushed
    }

    /**
     * Boot / package-replaced recovery. Uses the pure [com.nexa.app.core.sync.BootResumePlanner]
     * ordering (outgoing first, oldest first), resumes only partial ephemeral downloads that have a
     * real `.part` file, marks 20-day-expired partials as EXPIRED, and finally flushes queued
     * outgoing transfers.
     */
    override suspend fun resumeInterruptedTransfersAfterBoot(): Int = withContext(Dispatchers.IO) {
        val rows = runCatching { transferDao.getInterruptedTransfers() }.getOrDefault(emptyList())
        if (rows.isEmpty()) return@withContext 0
        val now = System.currentTimeMillis()
        val mapped = rows.mapNotNull { row ->
            com.nexa.app.core.sync.BootResumePlanner.fromTransfer(
                transferId = row.transferId.toString(),
                isIncoming = row.isIncoming,
                status = row.status,
                transferredBytes = row.transferredBytes,
                chunksCompleted = row.chunksCompleted,
                totalBytes = row.fileSizeBytes,
                createdAtMs = row.timestamp
            )?.let { row to it }
        }

        for (expired in com.nexa.app.core.sync.BootResumePlanner.expiredTransfers(mapped.map { it.second }, now)) {
            val id = expired.transferId.toLongOrNull() ?: continue
            File(incomingQuarantineDirectory(), "quarantine_${id}.enc.part").takeIf { it.exists() }?.let {
                FileShredder.shred(it)
            }
            transferDao.updateStageAndSecurity(
                transferId = id,
                stage = TransferStage.FAILED.name,
                progressPercent = 0,
                transferredBytes = 0L,
                status = "EXPIRED",
                securityState = "EXPIRED_BUFFER"
            )
            Log.i(TAG, "Boot resume: partial transfer #$id exceeded the 20-day buffer and was expired")
        }

        var resumed = 0
        val plan = com.nexa.app.core.sync.BootResumePlanner.resumePlan(mapped.map { it.second }, now)
        for (item in plan) {
            val id = item.transferId.toLongOrNull() ?: continue
            val row = rows.firstOrNull { it.transferId == id } ?: continue
            if (!row.isIncoming) continue
            // Only on-demand ephemeral downloads have a restart-safe Range resume path. A live P2P
            // session cannot be recreated after reboot without the sender, so those stay paused.
            if (!row.securityState.startsWith("PARTIAL_DOWNLOAD")) continue
            val result = runCatching { downloadEphemeralTransfer(row) }.getOrNull()
            if (result?.isSuccess == true) resumed++
        }

        // Zero-progress downloads waiting for the sender's vault may not be "partial" yet, but a
        // reboot is exactly when the silent P2P pull should be re-armed.
        if (hasInternetTransportNow()) {
            for (row in rows) {
                if (!row.isIncoming) continue
                if (!row.status.startsWith("WAITING_FOR_SENDER")) continue
                if (plan.any { it.transferId == row.transferId.toString() }) continue
                val result = runCatching { downloadEphemeralTransfer(row) }.getOrNull()
                if (result?.isSuccess == true) resumed++
            }
        }

        if (mapped.any { !it.first.isIncoming } && hasInternetTransportNow()) {
            runCatching { flushQueuedOfflineTransfers() }
        }
        Log.i(TAG, "Boot resume plan: interrupted=${rows.size} planned=${plan.size} resumed=$resumed")
        resumed
    }

    /**
     * Executes AES-256-GCM encrypted Cloudflare R2 upload with per-file random CEK and dispatches
     * the signed download reference inside a Double Ratchet E2EE control message (zero plaintext on server).
     */
    suspend fun executeR2EncryptedFallback(
        transferId: Long,
        sourceFile: File,
        recipientNxId: String,
        conversationId: String,
        fileName: String,
        fileHash: String,
        clientSeq: Long,
        prevMessageId: String?,
        caption: String?
    ): Result<com.nexa.app.data.remote.media.R2FallbackUploadResult> = withContext(Dispatchers.IO) {
        if (!allowCloudStorageUploads) {
            return@withContext Result.failure(
                IllegalStateException(
                    "Cloud storage uploads are disabled by the zero-cloud transfer policy; " +
                        "files transfer only device-to-device over an E2EE WebRTC DataChannel."
                )
            )
        }
        val service = r2FallbackService
            ?: return@withContext Result.failure(IllegalStateException("R2 fallback service not configured"))
        val relaySender = r2RelayPacketSender
            ?: return@withContext Result.failure(IllegalStateException("R2 relay packet sender not configured"))

        val sessionToken = sessionTokenProvider?.invoke().orEmpty()
        val myNxId = getMyNxId()

        val uploadRes = service.executeFallbackUpload(
            sessionToken = sessionToken,
            nxId = myNxId,
            sourceFile = sourceFile,
            onProgress = { sentBytes, totalBytes ->
                val pct = ChunkedMediaTransferEngine.computeProgressPercent(sentBytes, totalBytes)
                chunkedTransferEngine.updateStageProgress(
                    transferId = transferId,
                    fileName = fileName,
                    stage = TransferStage.TRANSFERRING,
                    transferredBytes = sentBytes,
                    totalBytes = totalBytes,
                    isIncoming = false,
                    overridePercent = pct
                )
            }
        )
        val uploaded = uploadRes.getOrElse { return@withContext Result.failure(it) }

        val b64Encoder = java.util.Base64.getEncoder()
        val payloadJson = org.json.JSONObject().apply {
            put("type", "R2_MEDIA_FALLBACK")
            put("transferId", transferId)
            put("conversationId", conversationId)
            put("fileName", fileName)
            put("fileSizeBytes", sourceFile.length())
            put("fileHash", fileHash)
            put("objectKey", uploaded.objectKey)
            put("downloadUrl", uploaded.uploadUrl)
            put("cipherHash", uploaded.cipherHash)
            put("mediaKeyBase64", b64Encoder.encodeToString(uploaded.mediaKey))
            put("ivBase64", b64Encoder.encodeToString(uploaded.iv))
            put("expiresAt", com.nexa.app.core.transfer.EphemeralBufferPolicy.expiresAt())
            put("clientSeq", clientSeq)
            if (!prevMessageId.isNullOrBlank()) put("prevMessageId", prevMessageId)
            if (!caption.isNullOrBlank()) put("caption", caption)
        }.toString()

        val relayed = relaySender.invoke(recipientNxId, payloadJson)
        if (!relayed) {
            return@withContext Result.failure(IllegalStateException("Failed to relay E2EE R2 metadata packet"))
        }

        // Group attachments are uploaded once and referenced by a tiny metadata card. Register the
        // object so the backend owns the 20-day TTL and per-member download ref-count; the object is
        // deleted after the last active member pulls it (or on expiry), never earlier.
        if (isGroupConversation(conversationId) || isGroupTarget(conversationId, recipientNxId)) {
            runCatching {
                groupMediaRegistrar?.invoke(
                    conversationId,
                    uploaded.objectKey,
                    fileHash,
                    com.nexa.app.core.group.GroupMediaCategory.fromMimeType(null, fileName).wireName,
                    System.currentTimeMillis()
                )
            }.onFailure {
                Log.w(TAG, "Group media registration failed for transfer #$transferId: ${it.message}")
            }
        }

        transferDao.updateStageAndSecurity(
            transferId = transferId,
            stage = TransferStage.VERIFIED_COMPLETE.name,
            progressPercent = 100,
            transferredBytes = sourceFile.length(),
            status = "SENT",
            securityState = "SAFE"
        )
        chunkedTransferEngine.updateStageProgress(
            transferId = transferId,
            fileName = fileName,
            stage = TransferStage.VERIFIED_COMPLETE,
            transferredBytes = sourceFile.length(),
            totalBytes = sourceFile.length(),
            isIncoming = false,
            overridePercent = 100
        )
        Log.i(TAG, "R2 encrypted fallback completed & relayed via E2EE for transfer #$transferId (key=${uploaded.objectKey})")
        Result.success(uploaded)
    }

    /**
     * Metadata-only delivery of an ephemeral (`R2_MEDIA_FALLBACK`) file reference.
     *
     * Stores ONLY the E2EE file card (name, size, SHA-256, 30-day expiry) and keeps the CEK/URL in RAM.
     * The ciphertext is downloaded when, and only when, the recipient taps Download
     * (see [downloadEphemeralTransfer]) - so 0 MB of device storage is used before that.
     */
    suspend fun handleIncomingR2FallbackPayload(
        payloadJson: String,
        senderNxId: String
    ): Result<Long> = withContext(Dispatchers.IO) {
        val json = org.json.JSONObject(payloadJson)
        val transferId = json.getLong("transferId")
        if (transferDao.getTransferById(transferId) != null) {
            return@withContext Result.success(transferId)
        }

        val myNxId = getMyNxId()
        val conversationId = json.optString("conversationId").takeIf { it.isNotBlank() }
            ?: deriveConversationId(myNxId, senderNxId)
        val fileName = mediaSecurityScanner.sanitizeFileName(json.getString("fileName"))
        val fileSizeBytes = json.getLong("fileSizeBytes")
        val fileHash = json.getString("fileHash")
        val objectKey = json.getString("objectKey")
        val downloadUrl = json.getString("downloadUrl")
        val cipherHash = json.getString("cipherHash")
        val b64Decoder = java.util.Base64.getDecoder()
        val mediaKey = b64Decoder.decode(json.getString("mediaKeyBase64"))
        val iv = b64Decoder.decode(json.getString("ivBase64"))
        val clientSeq = json.optLong("clientSeq", 0L)
        val prevMessageId = json.optString("prevMessageId").takeIf { it.isNotBlank() }
        val caption = json.optString("caption").takeIf { it.isNotBlank() }

        if (fileSizeBytes !in 1..OnDeviceMediaSecurityScanner.MAX_FILE_SIZE_BYTES) {
            return@withContext Result.failure(SecurityException("R2 fallback payload size out of bounds"))
        }

        val totalChunks = ((fileSizeBytes + FileChunk.DEFAULT_CHUNK_SIZE - 1) / FileChunk.DEFAULT_CHUNK_SIZE).toInt().coerceAtLeast(1)
        val expiresAt = json.optLong("expiresAt", 0L)
            .takeIf { it > 0L }
            ?: com.nexa.app.core.transfer.EphemeralBufferPolicy.expiresAt()
        val entity = TransferEntity(
            transferId = transferId,
            conversationId = conversationId,
            fileName = fileName,
            fileSizeBytes = fileSizeBytes,
            localUri = "",
            fileHash = fileHash,
            chunksCompleted = 0,
            totalChunks = totalChunks,
            status = "OFFERED",
            isIncoming = true,
            timestamp = System.currentTimeMillis(),
            clientSeq = clientSeq,
            prevMessageId = prevMessageId,
            securityState = "AWAITING_DOWNLOAD",
            scanResult = "SCANNING",
            senderScanReported = "PASSED",
            isExplicitlyAccepted = false,
            caption = caption,
            expiryTimestamp = expiresAt,
            transferStage = TransferStage.SANDBOX_SCANNING.name,
            progressPercent = 0,
            scanProgressPercent = 0,
            transferredBytes = 0L
        )
        transferDao.insertTransfer(entity)
        pendingEphemeralOffers[transferId] = EphemeralOffer(
            objectKey = objectKey,
            downloadUrl = downloadUrl,
            cipherHash = cipherHash,
            mediaKey = mediaKey,
            iv = iv,
            expiresAt = expiresAt
        )
        Log.i(TAG, "Received metadata-only ephemeral offer #$transferId ($fileName, $fileSizeBytes bytes); 0 bytes downloaded until the recipient taps Download.")
        Result.success(transferId)
    }

    /**
     * Downloads, decrypts, SHA-256 verifies and sandbox-scans (`0% -> 100%`) an ephemeral-buffer file
     * only after the recipient explicitly taps Download, then destroys the cloud copy immediately.
     */
    suspend fun downloadEphemeralTransfer(transfer: TransferEntity): Result<Unit> = withContext(Dispatchers.IO) {
        val transferId = transfer.transferId
        val offer = pendingEphemeralOffers[transferId]
        if (offer == null) {
            // The per-file CEK is intentionally never persisted; ask the sender to re-publish.
            Log.w(TAG, "Ephemeral offer #$transferId has no in-memory key (app restarted); silent P2P pull.")
            transferDao.updateStageAndSecurity(
                transferId = transferId,
                stage = TransferStage.QUEUED_IN_FIFO.name,
                progressPercent = 0,
                transferredBytes = 0L,
                status = "WAITING_FOR_SENDER",
                securityState = "WAITING_FOR_SENDER_SYNC"
            )
            requestFileAgain(transfer)
            return@withContext Result.failure(
                IllegalStateException("Waiting for sender's device to come online to sync...")
            )
        }
        if (com.nexa.app.core.transfer.EphemeralBufferPolicy.isExpired(offer.expiresAt)) {
            pendingEphemeralOffers.remove(transferId)
            // No awkward "ask the sender to resend": the card waits and the file is silently pulled
            // from the sender's local vault over WebRTC P2P as soon as their device is online.
            transferDao.updateStageAndSecurity(
                transferId = transferId,
                stage = TransferStage.QUEUED_IN_FIFO.name,
                progressPercent = 0,
                transferredBytes = 0L,
                status = "WAITING_FOR_SENDER",
                securityState = "WAITING_FOR_SENDER_SYNC"
            )
            requestFileAgain(transfer)
            return@withContext Result.failure(
                IllegalStateException("Waiting for sender's device to come online to sync...")
            )
        }

        val service = r2FallbackService
            ?: return@withContext Result.failure(IllegalStateException("Ephemeral buffer service not configured"))

        val quarantineDir = incomingQuarantineDirectory().apply {
            check(exists() || mkdirs()) { "Unable to create quarantine dir" }
        }
        // Partially downloaded ciphertext stays on disk so an interruption at 45% resumes at 45%.
        val partCipherFile = File(quarantineDir, "quarantine_${transferId}.enc.part")
        val resumeFrom = if (partCipherFile.exists()) partCipherFile.length() else 0L
        val expectedCipherBytes = transfer.fileSizeBytes + GCM_TAG_BYTES
        val startPct = ChunkedMediaTransferEngine.computeProgressPercent(resumeFrom, expectedCipherBytes)

        // STORAGE GUARD: never start (or continue) a download the device cannot hold.
        // The on-demand path returns before acceptTransfer's own guard, so re-check it here.
        if (!quarantineVaultManager.hasSufficientStorage(transfer.fileSizeBytes - resumeFrom)) {
            transferDao.updateStageAndSecurity(
                transferId = transferId,
                stage = TransferStage.TRANSFERRING.name,
                progressPercent = startPct,
                transferredBytes = resumeFrom,
                status = "INSUFFICIENT_STORAGE",
                securityState = "PARTIAL_DOWNLOAD_STORAGE"
            )
            Log.w(TAG, "Download #$transferId blocked: insufficient storage for ${transfer.fileSizeBytes - resumeFrom} bytes")
            return@withContext Result.failure(
                IllegalStateException("Not enough storage space on device to receive this file")
            )
        }

        transferDao.updateStageAndSecurity(
            transferId = transferId,
            stage = TransferStage.TRANSFERRING.name,
            progressPercent = startPct,
            transferredBytes = resumeFrom,
            status = "TRANSFERRING",
            securityState = "TRANSFERRING"
        )
        if (resumeFrom > 0L) {
            Log.i(TAG, "Resuming interrupted download #$transferId from byte $resumeFrom ($startPct%)")
        }

        // An IP change kills the old socket; re-issue the same Range request from the staged byte
        // instead of surfacing a failure to the user.
        var activeDownloadUrl = offer.downloadUrl
        var dlResult: Result<File> = Result.failure(IllegalStateException("Download not started"))
        // Scenario 31: the previous run may have staged the full ciphertext and died before the
        // decrypt/rename step. Promote it instead of re-downloading a single byte.
        if (resumeFrom > 0L && resumeFrom == expectedCipherBytes && partCipherFile.isFile) {
            Log.i(TAG, "Interrupted download #$transferId is already 100% staged; skipping re-download")
            dlResult = Result.success(partCipherFile)
        }
        for (attempt in 1..NETWORK_CHANGE_AUTO_RESUME_ATTEMPTS) {
            if (dlResult.isSuccess) break
            val attemptResumeFrom = if (partCipherFile.exists()) partCipherFile.length() else 0L
            if (attempt > 1) {
                val reconnectPct = ChunkedMediaTransferEngine.computeProgressPercent(attemptResumeFrom, expectedCipherBytes)
                transferDao.updateStageAndSecurity(
                    transferId = transferId,
                    stage = TransferStage.TRANSFERRING.name,
                    progressPercent = reconnectPct,
                    transferredBytes = attemptResumeFrom,
                    status = "RECONNECTING_DOWNLOAD",
                    securityState = "PARTIAL_DOWNLOAD"
                )
                chunkedTransferEngine.updateStageProgress(
                    transferId = transferId,
                    fileName = transfer.fileName,
                    stage = TransferStage.TRANSFERRING,
                    transferredBytes = attemptResumeFrom,
                    totalBytes = expectedCipherBytes,
                    isIncoming = true,
                    overridePercent = reconnectPct
                )
                Log.i(TAG, "Re-issuing download #$transferId on the new network from byte $attemptResumeFrom (attempt $attempt)")
                delay(AdaptiveTransferController.backoffFor(attempt - 2))
            }
            dlResult = service.downloadCiphertextResumable(
                downloadUrl = activeDownloadUrl,
                destinationCipherFile = partCipherFile,
                rangeStart = attemptResumeFrom,
                stallTimeoutMs = TransferWatchdog.DEFAULT_STALL_THRESHOLD_MS,
                onProgress = { receivedCipherBytes, total ->
                    val pct = ChunkedMediaTransferEngine.computeProgressPercent(
                        receivedCipherBytes,
                        total.coerceAtLeast(expectedCipherBytes)
                    )
                    chunkedTransferEngine.updateStageProgress(
                        transferId = transferId,
                        fileName = transfer.fileName,
                        stage = TransferStage.TRANSFERRING,
                        transferredBytes = receivedCipherBytes,
                        totalBytes = expectedCipherBytes,
                        isIncoming = true,
                        overridePercent = pct
                    )
                }
            )
            if (dlResult.isSuccess) break
            val error = dlResult.exceptionOrNull()
            if (error is HttpStatusException && (error.code == 401 || error.code == 403)) {
                // Signed URL window expired (or a handover invalidated it): refresh, keep the offset.
                val token = sessionTokenProvider?.invoke().orEmpty()
                val refreshed = if (token.isNotBlank()) {
                    service.refreshDownloadUrl(token, offer.objectKey)
                } else {
                    Result.failure(error)
                }
                refreshed.onSuccess {
                    activeDownloadUrl = it
                    Log.i(TAG, "Signed URL rejected (${error.code}) for #$transferId; refreshed URL, keeping byte offset")
                }
                continue
            }
            if (error !is java.io.IOException) break
        }
        dlResult.getOrElse { err ->
            // Keep the staged ciphertext: the next tap resumes from exactly this byte offset.
            val preservedBytes = if (partCipherFile.exists()) partCipherFile.length() else resumeFrom
            val pausedPct = ChunkedMediaTransferEngine.computeProgressPercent(preservedBytes, expectedCipherBytes)
            val validatedOnline = networkMonitor?.isValidatedOnline?.value ?: true
            val (pausedStatus, pausedSecurityState) = DownloadRangePolicy.pausedUiState(validatedOnline)
            transferDao.updateStageAndSecurity(
                transferId = transferId,
                stage = TransferStage.TRANSFERRING.name,
                progressPercent = pausedPct,
                transferredBytes = preservedBytes,
                status = pausedStatus,
                securityState = pausedSecurityState
            )
            Log.w(
                TAG,
                "Download #$transferId paused at $preservedBytes bytes ($pausedPct%); staged for resume. Reason: ${err.message}"
            )
            return@withContext Result.failure(err)
        }

        // Scenario 32: declared-size spoofing / stream flood. Reject anything that is not exactly the
        // advertised ciphertext length BEFORE decrypting, so an oversized stream cannot fill storage.
        val stagedBytes = if (partCipherFile.exists()) partCipherFile.length() else 0L
        val capVerdict = StreamByteCapGuard.acceptCompletedFile(expectedCipherBytes, stagedBytes)
        if (!capVerdict.allowed) {
            partCipherFile.delete()
            transferDao.updateStageAndSecurity(
                transferId = transferId,
                stage = TransferStage.FAILED.name,
                progressPercent = 0,
                transferredBytes = 0L,
                status = "FAILED",
                securityState = "FAILED"
            )
            Log.w(TAG, "Download #$transferId rejected (${capVerdict.reason}): staged $stagedBytes of $expectedCipherBytes bytes")
            return@withContext Result.failure(
                SecurityException("Declared size mismatch (${capVerdict.reason}): refusing to decrypt")
            )
        }

        // Whole ciphertext arrived: verify tag + ciphertext hash, then decrypt locally.
        val tmpFile = File(quarantineDir, "quarantine_${transferId}.tmp")
        val decrypted = BlindMediaVaultEngine.decryptMediaStream(
            encryptedSourceFile = partCipherFile,
            destinationPlainFile = tmpFile,
            mediaKey = offer.mediaKey,
            iv = offer.iv,
            expectedCipherHash = offer.cipherHash
        )
        if (!decrypted) {
            partCipherFile.delete()
            transferDao.updateStageAndSecurity(transferId, TransferStage.FAILED.name, 0, 0L, "FAILED", "FAILED")
            return@withContext Result.failure(SecurityException("Ciphertext hash or GCM tag verification failed"))
        }
        partCipherFile.delete()

        // Receiver-side SHA-256 + 3-pass sandbox scan (0% -> 100%) + delivery ACK
        val latest = transferDao.getTransferById(transferId) ?: transfer
        finalizeIncomingFile(transferId, latest, tmpFile)

        // Self-destruct: destroy the ephemeral cloud copy only after 100% verified local staging.
        val sessionToken = sessionTokenProvider?.invoke().orEmpty()
        if (sessionToken.isNotBlank()) {
            runCatching { service.sendPurgeAck(sessionToken, offer.objectKey, getMyNxId()) }
        }
        if (isGroupConversation(transfer.conversationId)) {
            // One member finished: decrement the group ref-count. The backend deletes the object once
            // the last active member has downloaded it (or the 20-day TTL elapses).
            runCatching { groupMediaDownloadConfirmer?.invoke(transfer.conversationId, offer.objectKey) }
                .onFailure { Log.w(TAG, "Group media download confirm failed for #$transferId: ${it.message}") }
        }
        pendingEphemeralOffers.remove(transferId)
        Log.i(TAG, "Downloaded & verified ephemeral file #$transferId; cloud copy purged immediately.")
        Result.success(Unit)
    }

    /** Asks the sender to re-publish an expired / lost ephemeral file (20-day window passed). */
    private fun requestFileAgain(transfer: TransferEntity) {
        val myNxId = getMyNxId()
        if (isGroupConversation(transfer.conversationId)) {
            // Admin/sender may be offline (or gone from the group): ask the backend who still has it.
            scope.launch { requestFileFromGroupSeeders(transfer, myNxId) }
            return
        }
        val peerNxId = extractPeerNxId(transfer.conversationId, myNxId)
        if (peerNxId.isBlank() || peerNxId == myNxId) return
        dispatchFileReRequest(transfer, myNxId, peerNxId)
    }

    /**
     * Scenario 3 — after the 20-day buffer is gone, pull from ANY online member that already
     * downloaded the file (original sender included). Nothing here needs the admin/sender online.
     */
    private suspend fun requestFileFromGroupSeeders(transfer: TransferEntity, myNxId: String) {
        val lookup = groupMediaSeederLookup
        val fromServer = if (lookup == null) {
            emptyList()
        } else {
            runCatching { lookup.invoke(transfer.conversationId, transfer.transferId.toString()) }
                .getOrDefault(emptyList())
        }
        var targets = fromServer
            .filter { it.isNotBlank() && it != myNxId }
            .filterNot { candidate -> isPeerBlockedNow(candidate) }
            .distinct()
        if (targets.isEmpty() && fromServer.any { it.isNotBlank() && it != myNxId }) {
            Log.i(TAG, "Group pull #${transfer.transferId}: all known seeders are blocked; staying quiet")
            return
        }
        if (targets.isEmpty()) {
            val sender = extractPeerNxId(transfer.conversationId, myNxId)
            if (sender.isNotBlank() && sender != myNxId) targets = listOf(sender)
        }
        if (targets.isEmpty()) {
            Log.i(TAG, "Group pull for #${transfer.transferId}: no seeder known yet (waiting for a peer)")
            return
        }
        for (target in targets) dispatchFileReRequest(transfer, myNxId, target)
        Log.i(TAG, "Group silent pull for #${transfer.transferId} requested from ${targets.size} seeder(s)")
    }

    private suspend fun isPeerBlockedNow(nxId: String): Boolean {
        val check = isPeerBlocked ?: return false
        return runCatching { check.invoke(nxId) }.getOrDefault(false)
    }

    private fun dispatchFileReRequest(transfer: TransferEntity, myNxId: String, targetNxId: String) {
        val sent = dispatchSignalingMessage(
            SignalingMessage.FileReRequest(
                transferId = transfer.transferId,
                fileName = transfer.fileName,
                senderNxId = targetNxId,
                recipientNxId = myNxId
            )
        )
        Log.i(TAG, "Sent silent SILENT_P2P_PULL for transfer #${transfer.transferId} to $targetNxId (sent=$sent)")
    }

    /** Sender side of `SILENT_P2P_PULL`: re-stream from the local vault over P2P when reachable, else publish a fresh ephemeral entry. */
    private suspend fun handleFileReRequest(msg: SignalingMessage.FileReRequest) {
        val transfer = transferDao.getTransferById(msg.transferId) ?: return
        // 1-to-1: only the original sender re-streams. Group: any member that already verified and
        // stored the file can seed it, so a late download never needs the sender/admin online.
        if (transfer.isIncoming && !isGroupConversation(transfer.conversationId)) return
        val localCopy = resolveVerifiedTransferFile(transfer) ?: return
        val requester = msg.recipientNxId.ifBlank { extractPeerNxId(transfer.conversationId, getMyNxId()) }
        if (requester.isBlank()) return
        Log.i(TAG, "Silent P2P pull: re-streaming transfer #${msg.transferId} (${transfer.fileName}) to $requester")
        if (canDispatchToRecipientNow(requester)) {
            val offer = SignalingMessage.OfferTransfer(
                transferId = transfer.transferId,
                fileName = transfer.fileName,
                fileSizeBytes = transfer.fileSizeBytes,
                fileHash = transfer.fileHash,
                senderNxId = getMyNxId(),
                recipientNxId = requester,
                senderScanStatus = "PASSED",
                caption = transfer.caption,
                clientSeq = transfer.clientSeq,
                prevMessageId = transfer.prevMessageId,
                conversationId = transfer.conversationId,
                isForwarded = transfer.isForwarded
            )
            if (dispatchSignalingMessage(offer)) {
                transferDao.updateStageAndSecurity(
                    transferId = transfer.transferId,
                    stage = TransferStage.TRANSFERRING.name,
                    progressPercent = 0,
                    transferredBytes = 0L,
                    status = "SENT",
                    securityState = "WAITING_FOR_RECEIVER"
                )
                scheduleOfferCircuitBreakerFallback(transfer.transferId)
                runCatching { P2PTransferService.start(context, transfer.transferId, transfer.fileName) }
                return
            }
        }
        executeR2EncryptedFallback(
            transferId = transfer.transferId,
            sourceFile = localCopy,
            recipientNxId = requester,
            conversationId = transfer.conversationId,
            fileName = transfer.fileName,
            fileHash = transfer.fileHash,
            clientSeq = transfer.clientSeq,
            prevMessageId = transfer.prevMessageId,
            caption = transfer.caption
        )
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

        /** AES-GCM appends a 16-byte authentication tag to the ciphertext. */
        private const val GCM_TAG_BYTES = 16L

        /** Immediate Range re-issues after an IP/interface handover kills the old socket. */
        private const val NETWORK_CHANGE_AUTO_RESUME_ATTEMPTS = 3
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
