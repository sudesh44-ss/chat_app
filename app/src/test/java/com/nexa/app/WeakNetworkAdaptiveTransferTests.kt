package com.nexa.app

import com.nexa.app.core.transfer.AdaptiveTransferController
import com.nexa.app.core.transfer.FileTransferDispatcher
import com.nexa.app.core.transfer.LinkQuality
import com.nexa.app.core.transfer.TransferInterruptedException
import com.nexa.app.core.transfer.retryChunkSend
import com.nexa.app.data.remote.media.ChunkedUploadCompletion
import com.nexa.app.data.remote.media.ChunkedUploadSession
import com.nexa.app.data.remote.media.ChunkedUploadSessionApi
import com.nexa.app.data.remote.media.ResumableEphemeralUploader
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Weak / high-latency internet behaviour for NEXA file transfers:
 * adaptive chunk downshift, 60s stall timeout, per-chunk retry without progress reset,
 * sender-side upload resume from the confirmed byte, and a single-lane file stream dispatcher
 * so text messages never queue behind a large transfer.
 */
class WeakNetworkAdaptiveTransferTests {

    @Test
    fun adaptiveChunkSizing_downshiftsOnWeakAndHighLatencyLinks() {
        assertEquals(64 * 1024, AdaptiveTransferController.selectChunkSize(LinkQuality(900 * 1024, 80)))
        assertEquals(32 * 1024, AdaptiveTransferController.selectChunkSize(LinkQuality(120 * 1024, 400)))
        assertEquals(16 * 1024, AdaptiveTransferController.selectChunkSize(LinkQuality(30 * 1024, 900)))
        assertEquals(8 * 1024, AdaptiveTransferController.selectChunkSize(LinkQuality(9 * 1024, 1_200)))
        // Unknown quality must not downshift a healthy link.
        assertEquals(64 * 1024, AdaptiveTransferController.selectChunkSize(LinkQuality.UNKNOWN))
    }

    @Test
    fun weakLink_extendsStallTimeoutToSixtySecondsAndPicksSmallChunks() {
        var now = 1_000L
        val controller = AdaptiveTransferController(nowMillis = { now })

        val healthy = controller.resolveConfig()
        assertFalse(healthy.isWeakNetwork)
        assertEquals(10_000L, healthy.stallTimeoutMs)

        controller.recordProgress(0L, 1_000_000L) // baseline
        now += 1_000L
        val weakSample = controller.recordProgress(20_000L, 1_000_000L) // 20 KB/s on a 2G-ish link

        assertTrue(weakSample.isWeakNetwork)
        assertEquals(20_000L, weakSample.throughputBytesPerSec)
        assertEquals(2, weakSample.percent)
        assertEquals(49L, weakSample.etaSeconds)
        assertEquals(16 * 1024, controller.resolveConfig().chunkSizeBytes)
        assertEquals(60_000L, controller.resolveConfig().stallTimeoutMs)

        // Link recovers: 80 KB per second converges the EWMA above the weak threshold.
        var recovered = weakSample
        listOf(100_000L, 180_000L, 260_000L).forEach { transferred ->
            now += 1_000L
            recovered = controller.recordProgress(transferred, 1_000_000L)
        }
        assertTrue(recovered.throughputBytesPerSec > 50 * 1024L)
        assertFalse(recovered.isWeakNetwork)
        assertEquals(32 * 1024, controller.resolveConfig().chunkSizeBytes)
        assertEquals(26, recovered.percent)
    }

    @Test
    fun droppedChunkIsRetriedWithoutResettingProgress() = runTest {
        var attempts = 0
        val result = retryChunkSend(
            attemptSend = { attempt ->
                attempts++
                if (attempt < 2) throw IOException("packet loss")
                "sent"
            },
            transferredBytes = 45_000L
        )
        assertEquals("sent", result)
        assertEquals(3, attempts)

        var failedAttempts = 0
        val failure = runCatching {
            retryChunkSend(
                attemptSend = {
                    failedAttempts++
                    throw IOException("link dead")
                },
                transferredBytes = 46_080L
            )
        }.exceptionOrNull()

        assertTrue(failure is TransferInterruptedException)
        assertEquals(46_080L, (failure as TransferInterruptedException).resumeOffsetBytes)
        assertEquals(3, failedAttempts) // exactly 3 tries, then pause at the verified offset
    }

    @Test
    fun senderUpload_resumesFromConfirmedOffset_afterWeakLinkDrop() = runTest {
        val file = File.createTempFile("nexa_weak_upload", ".enc").apply {
            writeBytes(ByteArray(1024 * 1024) { (it % 97).toByte() })
            deleteOnExit()
        }
        val api = FakeUploadApi()
        api.failAtOrAfterBytes = 460_000L // drops around 45% of the ciphertext

        val uploader = ResumableEphemeralUploader(api, controller = AdaptiveTransferController(nowMillis = { 0L }))
        val firstAttempt = uploader.upload("NX-ALICE", file, "cipher-hash-1")

        assertTrue(firstAttempt.isFailure)
        val paused = firstAttempt.exceptionOrNull() as TransferInterruptedException
        assertTrue(paused.resumeOffsetBytes >= file.length() * 45 / 100)
        assertEquals(0, api.completions.get())
        assertTrue(api.uploadedBytes >= file.length() * 45 / 100)

        // Reconnect: same session id, resume strictly from the confirmed offset (no 0% restart).
        api.failAtOrAfterBytes = -1L
        val mark = api.offsets.size
        val resumed = uploader.upload(
            nxId = "NX-ALICE",
            cipherFile = file,
            cipherHash = "cipher-hash-1",
            resumeUploadId = api.lastUploadId
        )

        assertTrue("resume must succeed: ${resumed.exceptionOrNull()?.message}", resumed.isSuccess)
        assertEquals(paused.resumeOffsetBytes, api.offsets[mark])
        assertTrue(api.offsets.drop(mark).all { it > 0L })
        assertEquals("key-1", resumed.getOrThrow().objectKey)
        assertEquals(1, api.completions.get())
        assertEquals(1, api.sessions.get()) // one upload session, resumed, not duplicated
    }

    @Test
    fun fileStreamsUseSingleLaneSoTextMessagesAreNotHeadOfLineBlocked() = runBlocking {
        val active = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        (1..4).map {
            launch(FileTransferDispatcher.io) {
                val now = active.incrementAndGet()
                maxConcurrent.updateAndGet { current -> maxOf(current, now) }
                Thread.sleep(20)
                active.decrementAndGet()
            }
        }.joinAll()

        assertEquals(1, maxConcurrent.get())
        assertEquals(0, active.get())
    }

    private class FakeUploadApi : ChunkedUploadSessionApi {
        val sessions = AtomicInteger(0)
        val offsets = CopyOnWriteArrayList<Long>()
        val completions = AtomicInteger(0)

        @Volatile var failAtOrAfterBytes: Long = -1L
        @Volatile var uploadedBytes: Long = 0L
        @Volatile var lastUploadId: String = ""

        override suspend fun init(
            nxId: String,
            sizeBytes: Long,
            cipherHash: String,
            uploadId: String?
        ): Result<ChunkedUploadSession> {
            if (uploadId.isNullOrBlank()) {
                sessions.incrementAndGet()
                uploadedBytes = 0L
                lastUploadId = "sess-${sessions.get()}"
            } else {
                lastUploadId = uploadId
                uploadedBytes = uploadedBytes.coerceIn(0L, sizeBytes)
            }
            return Result.success(ChunkedUploadSession(lastUploadId, uploadedBytes, 512 * 1024))
        }

        override suspend fun putChunk(uploadId: String, offset: Long, chunk: ByteArray): Result<Long> {
            offsets.add(offset)
            val limit = failAtOrAfterBytes
            if (limit >= 0L && offset >= limit) {
                return Result.failure(IOException("weak link drop at offset $offset"))
            }
            uploadedBytes = offset + chunk.size
            return Result.success(uploadedBytes)
        }

        override suspend fun complete(uploadId: String): Result<ChunkedUploadCompletion> {
            completions.incrementAndGet()
            return Result.success(
                ChunkedUploadCompletion(uploadId, objectKey = "key-1", downloadUrl = "https://blob/key-1")
            )
        }
    }
}
