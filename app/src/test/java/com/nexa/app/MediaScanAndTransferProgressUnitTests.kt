package com.nexa.app

import com.nexa.app.core.ordering.ChatOutboxQueueManager
import com.nexa.app.core.security.MediaScanVerdictStatus
import com.nexa.app.core.security.OnDeviceMediaSecurityScanner
import com.nexa.app.core.transfer.ChunkedMediaTransferEngine
import com.nexa.app.data.local.dao.SequenceOrderingDao
import com.nexa.app.data.local.entity.ConversationSequenceEntity
import com.nexa.app.data.local.entity.ReorderBufferEntity
import com.nexa.app.data.local.entity.TransferEntity
import com.nexa.app.domain.model.TransferStage
import com.nexa.app.domain.model.toMediaTransferUiState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.FileOutputStream
import java.util.concurrent.CopyOnWriteArrayList

class MediaScanAndTransferProgressUnitTests {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class InMemorySequenceDao : SequenceOrderingDao {
        private val seqStates = mutableMapOf<Pair<String, String>, ConversationSequenceEntity>()
        private val reorderRows = mutableMapOf<Triple<String, String, Long>, ReorderBufferEntity>()

        override suspend fun getSequenceState(conversationId: String, peerNxId: String): ConversationSequenceEntity? =
            seqStates[conversationId to peerNxId]

        override suspend fun upsertSequenceState(state: ConversationSequenceEntity): Long {
            seqStates[state.conversationId to state.peerNxId] = state
            return 1L
        }

        override suspend fun getMaxMessageClientSeq(conversationId: String): Long = 0L
        override suspend fun getMaxTransferClientSeq(conversationId: String): Long = 0L
        override suspend fun getLatestOutgoingMessageId(conversationId: String): String? = null

        override suspend fun upsertReorderEntry(entry: ReorderBufferEntity): Long {
            reorderRows[Triple(entry.conversationId, entry.senderNxId, entry.clientSeq)] = entry
            return 1L
        }

        override suspend fun getReorderEntries(conversationId: String, senderNxId: String): List<ReorderBufferEntity> =
            reorderRows.values.filter { it.conversationId == conversationId && it.senderNxId == senderNxId }.sortedBy { it.clientSeq }

        override suspend fun getStaleReorderEntries(cutoffTimestamp: Long): List<ReorderBufferEntity> =
            reorderRows.values.filter { it.receivedAt <= cutoffTimestamp }.sortedBy { it.clientSeq }

        override suspend fun deleteReorderEntry(conversationId: String, senderNxId: String, clientSeq: Long): Int =
            if (reorderRows.remove(Triple(conversationId, senderNxId, clientSeq)) != null) 1 else 0

        override suspend fun getBufferedCount(conversationId: String, senderNxId: String): Int =
            reorderRows.values.count { it.conversationId == conversationId && it.senderNxId == senderNxId }
    }

    @Test
    fun scanner_emitsSmoothMonotonicScanPercentagesFromZeroToHundred() = runBlocking {
        val sampleFile = tempFolder.newFile("clean_notes.txt")
        FileOutputStream(sampleFile).use { fos ->
            val chunk = "NEXA_SECURE_PAYLOAD_BLOCK_0123456789ABCDEF\n".toByteArray()
            repeat(3000) { fos.write(chunk) } // ~129 KB
        }

        val scanner = OnDeviceMediaSecurityScanner(context = null)
        val emittedPercents = mutableListOf<Int>()

        val report = scanner.scanFileWithProgress(
            file = sampleFile,
            declaredFileName = "clean_notes.txt"
        ) { pct ->
            emittedPercents.add(pct)
        }

        assertEquals(MediaScanVerdictStatus.CLEAN, report.status)
        assertTrue(report.isSafe)
        assertEquals(0, emittedPercents.first())
        assertEquals(100, emittedPercents.last())
        assertTrue("Expected >= 5 granular scan progress milestones, got $emittedPercents", emittedPercents.size >= 5)
        // Strictly monotonically increasing
        for (i in 1 until emittedPercents.size) {
            assertTrue(
                "Scan percentages must be strictly increasing: ${emittedPercents[i - 1]} -> ${emittedPercents[i]}",
                emittedPercents[i] > emittedPercents[i - 1]
            )
        }
        // Verify intermediate digest & check milestones appeared between 0 and 100
        assertTrue(emittedPercents.any { it in 10..50 })
        assertTrue(emittedPercents.any { it in 51..95 })
    }

    @Test
    fun chunkedTransferEngine_emitsGranularByteAndPercentProgressFromZeroToHundred() = runBlocking {
        val mediaFile = tempFolder.newFile("sample_video.mp4")
        val chunk64K = ByteArray(64 * 1024) { (it % 127).toByte() }
        FileOutputStream(mediaFile).use { fos ->
            repeat(4) { fos.write(chunk64K) } // Exact 256 KB
        }

        val engine = ChunkedMediaTransferEngine()
        val observedPercents = mutableListOf<Int>()
        val observedBytes = mutableListOf<Long>()

        engine.transferFileChunks(
            transferId = 7001L,
            file = mediaFile,
            fileName = "sample_video.mp4",
            isIncoming = false,
            chunkSizeBytes = 64 * 1024
        ) { _, _, transferredBytes, totalBytes, percent ->
            observedBytes.add(transferredBytes)
            observedPercents.add(percent)
            assertEquals(262_144L, totalBytes)
        }

        assertEquals(listOf(25, 50, 75, 100), observedPercents)
        assertEquals(listOf(65_536L, 131_072L, 196_608L, 262_144L), observedBytes)

        val snapshot = engine.liveProgress.value[7001L]
        assertEquals(TransferStage.TRANSFERRING, snapshot?.stage)
        assertEquals(100, snapshot?.progressPercent)
        assertEquals(262_144L, snapshot?.transferredBytes)
    }

    @Test
    fun transferEntity_toMediaTransferUiState_tracksAllDualPhaseLifecycleStages() {
        val base = TransferEntity(
            transferId = 8001L,
            conversationId = "conv_dual",
            fileName = "vacation_4k.mp4",
            fileSizeBytes = 10_000_000L,
            localUri = "content://media/1",
            fileHash = "a".repeat(64),
            chunksCompleted = 0,
            totalChunks = 100,
            status = "PREPARING",
            isIncoming = false
        )

        val queued = base.copy(transferStage = TransferStage.QUEUED_IN_FIFO.name).toMediaTransferUiState()
        assertEquals(TransferStage.QUEUED_IN_FIFO, queued.stage)
        assertEquals(0, queued.progressPercent)

        val scanning = base.copy(
            status = "VERIFYING",
            securityState = "SCANNING",
            transferStage = TransferStage.SANDBOX_SCANNING.name,
            scanProgressPercent = 64
        ).toMediaTransferUiState()
        assertEquals(TransferStage.SANDBOX_SCANNING, scanning.stage)
        assertEquals(64, scanning.progressPercent)

        val transferring = base.copy(
            status = "TRANSFERRING",
            securityState = "WAITING_FOR_RECEIVER",
            transferStage = TransferStage.TRANSFERRING.name,
            progressPercent = 42,
            scanProgressPercent = 100,
            transferredBytes = 4_200_000L
        ).toMediaTransferUiState(speedMBps = 3.5)
        assertEquals(TransferStage.TRANSFERRING, transferring.stage)
        assertEquals(42, transferring.progressPercent)
        assertEquals(4_200_000L, transferring.transferredBytes)
        assertEquals(3.5, transferring.speedMBps)

        val verified = base.copy(
            status = "COMPLETED",
            securityState = "RELEASED",
            transferStage = TransferStage.VERIFIED_COMPLETE.name,
            progressPercent = 100,
            scanProgressPercent = 100,
            transferredBytes = 10_000_000L
        ).toMediaTransferUiState()
        assertEquals(TransferStage.VERIFIED_COMPLETE, verified.stage)
        assertEquals(100, verified.progressPercent)
        assertEquals(10_000_000L, verified.transferredBytes)

        val blocked = base.copy(
            status = "REJECTED_SENDER",
            securityState = "SCAN_REJECTED",
            transferStage = TransferStage.BLOCKED_THREAT.name
        ).toMediaTransferUiState()
        assertEquals(TransferStage.BLOCKED_THREAT, blocked.stage)

        val failed = base.copy(
            status = "FAILED",
            transferStage = TransferStage.FAILED.name
        ).toMediaTransferUiState()
        assertEquals(TransferStage.FAILED, failed.stage)
    }

    @Test
    fun dualPhaseMediaTransfer_preservesStrictFifoClientSeqForSubsequentText() = runBlocking {
        val sampleFile = tempFolder.newFile("clip_document.txt")
        FileOutputStream(sampleFile).use { fos ->
            val chunk = "NEXA_VIDEO_FRAME_PAYLOAD_DATA\n".toByteArray()
            repeat(5000) { fos.write(chunk) } // ~150 KB -> 3 chunks of 64 KB
        }

        val outbox = ChatOutboxQueueManager(sequenceOrderingDao = InMemorySequenceDao())
        val scanner = OnDeviceMediaSecurityScanner(context = null)
        val transferEngine = ChunkedMediaTransferEngine()
        val lifecycleLog = CopyOnWriteArrayList<String>()

        val mediaScanStarted = CompletableDeferred<Unit>()
        val allowNetworkComplete = CompletableDeferred<Unit>()
        var textQueuedWhileMediaActive = false

        val mediaJob = async {
            outbox.reserveAndEnqueue(
                conversationId = "conv_progress_fifo",
                messageId = "transfer_1",
                onReserved = { seq ->
                    assertEquals(1L, seq.clientSeq)
                    assertFalse(outbox.hasActiveWork("conv_progress_fifo"))
                },
                onDispatch = { seq ->
                    // Phase 1: Sandbox Scan (0% -> 100%)
                    mediaScanStarted.complete(Unit)
                    val scanReport = scanner.scanFileWithProgress(sampleFile, "clip_document.txt") { pct ->
                        transferEngine.updateStageProgress(
                            transferId = 1L,
                            fileName = "clip_document.txt",
                            stage = TransferStage.SANDBOX_SCANNING,
                            transferredBytes = 0L,
                            totalBytes = sampleFile.length(),
                            isIncoming = false,
                            overridePercent = pct
                        )
                    }
                    assertTrue(scanReport.isSafe)
                    lifecycleLog.add("scan_100:seq=${seq.clientSeq}")

                    // Phase 2: Chunked Network Transfer (0% -> 100%)
                    transferEngine.transferFileChunks(
                        transferId = 1L,
                        file = sampleFile,
                        fileName = "clip_document.txt",
                        isIncoming = false
                    ) { _, _, _, _, pct ->
                        if (pct == 100) {
                            allowNetworkComplete.await()
                            lifecycleLog.add("transfer_100:seq=${seq.clientSeq}")
                        }
                    }
                    transferEngine.updateStageProgress(
                        transferId = 1L,
                        fileName = "clip_document.txt",
                        stage = TransferStage.VERIFIED_COMPLETE,
                        transferredBytes = sampleFile.length(),
                        totalBytes = sampleFile.length(),
                        isIncoming = false,
                        overridePercent = 100
                    )
                    "media_sent"
                }
            )
        }

        mediaScanStarted.await()

        val textJob = async {
            outbox.reserveAndEnqueue(
                conversationId = "conv_progress_fifo",
                messageId = "msg_hii",
                onReserved = { seq ->
                    assertEquals(2L, seq.clientSeq)
                    assertEquals("transfer_1", seq.prevMessageId)
                    textQueuedWhileMediaActive = outbox.hasActiveWork("conv_progress_fifo")
                },
                onDispatch = { seq ->
                    lifecycleLog.add("text_sent:seq=${seq.clientSeq}")
                    "hii_sent"
                }
            )
        }

        delay(80)
        // Text msg seq=2 must be queued behind earlier media seq=1 and MUST NOT dispatch yet
        assertTrue(textQueuedWhileMediaActive)
        assertFalse(lifecycleLog.any { it.startsWith("text_sent") })

        allowNetworkComplete.complete(Unit)
        assertEquals("media_sent", mediaJob.await())
        assertEquals("hii_sent", textJob.await())

        assertEquals(
            listOf("scan_100:seq=1", "transfer_100:seq=1", "text_sent:seq=2"),
            lifecycleLog.toList()
        )
        assertEquals(TransferStage.VERIFIED_COMPLETE, transferEngine.liveProgress.value[1L]?.stage)
        assertEquals(100, transferEngine.liveProgress.value[1L]?.progressPercent)
    }
}
