package com.nexa.app.data.remote.media

import com.nexa.app.core.transfer.AdaptiveTransferController
import com.nexa.app.core.transfer.TransferInterruptedException
import kotlinx.coroutines.delay
import java.io.File
import java.io.RandomAccessFile

/**
 * Session returned by the Go backend for a resumable (chunked) ephemeral upload.
 *
 * [uploadedBytes] is the server-side truth: after a drop at 45% the sender re-inits with its
 * [ChunkedUploadSession.uploadId] and continues from exactly that offset instead of re-sending bytes.
 */
data class ChunkedUploadSession(
    val uploadId: String,
    val uploadedBytes: Long,
    val chunkSizeBytes: Int
)

/** Result of a fully assembled chunked upload (server-side object + signed download URL). */
data class ChunkedUploadCompletion(
    val uploadId: String,
    val objectKey: String,
    val downloadUrl: String
)

/**
 * Backend contract for resumable ephemeral uploads (implemented over HTTP by
 * [BackendChunkedUploadApi], faked in unit tests).
 */
interface ChunkedUploadSessionApi {
    suspend fun init(nxId: String, sizeBytes: Long, cipherHash: String, uploadId: String?): Result<ChunkedUploadSession>

    /** Appends [chunk] at [offset]; returns the new server-side uploaded byte count. */
    suspend fun putChunk(uploadId: String, offset: Long, chunk: ByteArray): Result<Long>

    suspend fun complete(uploadId: String): Result<ChunkedUploadCompletion>
}

/**
 * Sender-side resumable upload: encrypted ciphertext is streamed in adaptive parts, each part is
 * retried on its own (1s -> 2s -> 4s) and the session resumes from the last server-confirmed byte.
 */
class ResumableEphemeralUploader(
    private val api: ChunkedUploadSessionApi,
    private val defaultChunkSizeBytes: Int = DEFAULT_PART_BYTES,
    private val controller: AdaptiveTransferController = AdaptiveTransferController(),
    private val maxChunkRetries: Int = AdaptiveTransferController.MAX_CHUNK_RETRIES
) {
    companion object {
        const val DEFAULT_PART_BYTES = 512 * 1024
    }

    suspend fun upload(
        nxId: String,
        cipherFile: File,
        cipherHash: String,
        resumeUploadId: String? = null,
        onProgress: ((uploadedBytes: Long, totalBytes: Long) -> Unit)? = null,
        onSessionStarted: ((uploadId: String) -> Unit)? = null
    ): Result<ChunkedUploadCompletion> {
        val totalBytes = cipherFile.length()
        val session = api.init(nxId, totalBytes, cipherHash, resumeUploadId).getOrElse { err ->
            return Result.failure(err)
        }

        onSessionStarted?.invoke(session.uploadId)
        var uploaded = session.uploadedBytes.coerceIn(0L, totalBytes)
        onProgress?.invoke(uploaded, totalBytes)

        RandomAccessFile(cipherFile, "r").use { source ->
            source.seek(uploaded)
            while (uploaded < totalBytes) {
                val remaining = (totalBytes - uploaded).coerceAtLeast(0L)
                val serverPart = if (session.chunkSizeBytes > 0) session.chunkSizeBytes else defaultChunkSizeBytes
                val chunkSize = minOf(
                    controller.resolveConfig().chunkSizeBytes.toLong(),
                    serverPart.toLong(),
                    remaining
                ).toInt().coerceAtLeast(1)
                val buffer = ByteArray(chunkSize)
                val read = source.read(buffer)
                if (read <= 0) break
                val slice = if (read == buffer.size) buffer else buffer.copyOf(read)
                val offset = uploaded

                var lastError: Throwable? = null
                var confirmed: Long? = null
                for (attempt in 0 until maxChunkRetries) {
                    val result = api.putChunk(session.uploadId, offset, slice)
                    if (result.isSuccess) {
                        confirmed = result.getOrThrow()
                        break
                    }
                    lastError = result.exceptionOrNull()
                    if (attempt == maxChunkRetries - 1) break
                    delay(AdaptiveTransferController.backoffFor(attempt))
                }
                val newOffset = confirmed
                if (newOffset == null) {
                    return Result.failure(
                        TransferInterruptedException(
                            resumeOffsetBytes = uploaded,
                            message = "Upload chunk at $uploaded failed after $maxChunkRetries attempts: ${lastError?.message}"
                        )
                    )
                }
                uploaded = newOffset.coerceAtLeast(uploaded + slice.size).coerceAtMost(totalBytes)
                source.seek(uploaded)
                onProgress?.invoke(uploaded, totalBytes)
            }
        }

        return api.complete(session.uploadId)
    }
}
