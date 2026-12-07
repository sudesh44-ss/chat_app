package com.nexa.app.data.remote.media

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException

/**
 * HTTP implementation of the resumable ephemeral upload contract:
 * init -> append chunks from the server-confirmed offset -> complete.
 */
class BackendChunkedUploadApi(
    private val baseUrl: String,
    private val sessionToken: String,
    private val client: OkHttpClient = OkHttpClient()
) : ChunkedUploadSessionApi {

    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private val binaryType = "application/octet-stream".toMediaType()

    override suspend fun init(
        nxId: String,
        sizeBytes: Long,
        cipherHash: String,
        uploadId: String?
    ): Result<ChunkedUploadSession> = runCatching {
        val payload = JSONObject().apply {
            put("nx_id", nxId)
            put("size_bytes", sizeBytes)
            put("cipher_hash", cipherHash)
            if (!uploadId.isNullOrBlank()) put("upload_id", uploadId)
        }
        val request = Request.Builder()
            .url("$baseUrl/api/v1/media/ephemeral-upload/init")
            .header("Authorization", "Bearer $sessionToken")
            .post(payload.toString().toRequestBody(jsonType))
            .build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IOException("Upload init failed: HTTP ${response.code} $body")
            val json = JSONObject(body)
            ChunkedUploadSession(
                uploadId = json.getString("upload_id"),
                uploadedBytes = json.optLong("uploaded_bytes", 0L),
                chunkSizeBytes = json.optInt("chunk_size_bytes", ResumableEphemeralUploader.DEFAULT_PART_BYTES)
            )
        }
    }

    override suspend fun putChunk(uploadId: String, offset: Long, chunk: ByteArray): Result<Long> = runCatching {
        val request = Request.Builder()
            .url("$baseUrl/api/v1/media/ephemeral-upload/chunk?upload_id=$uploadId&offset=$offset")
            .header("Authorization", "Bearer $sessionToken")
            .put(chunk.toRequestBody(binaryType))
            .build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IOException("Upload chunk failed: HTTP ${response.code} $body")
            JSONObject(body).optLong("uploaded_bytes", offset + chunk.size)
        }
    }

    override suspend fun complete(uploadId: String): Result<ChunkedUploadCompletion> = runCatching {
        val payload = JSONObject().apply { put("upload_id", uploadId) }
        val request = Request.Builder()
            .url("$baseUrl/api/v1/media/ephemeral-upload/complete")
            .header("Authorization", "Bearer $sessionToken")
            .post(payload.toString().toRequestBody(jsonType))
            .build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IOException("Upload complete failed: HTTP ${response.code} $body")
            val json = JSONObject(body)
            ChunkedUploadCompletion(
                uploadId = uploadId,
                objectKey = json.getString("object_key"),
                downloadUrl = json.getString("download_url")
            )
        }
    }
}
