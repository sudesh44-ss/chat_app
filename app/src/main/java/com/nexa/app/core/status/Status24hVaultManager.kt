package com.nexa.app.core.status

import android.content.Context
import com.nexa.app.core.util.FileShredder
import com.nexa.app.data.local.entity.ContactStatus
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

enum class StatusAudienceMode {
    ALL_CONTACTS,
    EXCEPT,
    ONLY_SHARE_WITH,
    GROUP
}

enum class StatusDeliverySource {
    LOCAL_VAULT,
    WEBRTC_P2P,
    R2_RANGE_24H
}

/**
 * Compact <= 4 KB E2EE status metadata card fanned out to viewers.
 * Zero heavy media is auto-downloaded until a viewer taps the status ring.
 */
data class StatusRingMetadata(
    val statusId: String,
    val authorNxId: String,
    val groupId: String? = null,
    val cekHex: String,
    val blurredPreviewBase64: String = "",
    val mediaObjectKey: String = "",
    val downloadUrl: String = "",
    val sha256Hex: String = "",
    val sizeBytes: Long = 0L,
    val createdAtEpochMs: Long,
    val expiresAtEpochMs: Long,
    val audienceMode: StatusAudienceMode = StatusAudienceMode.ALL_CONTACTS,
    val allowedNxIds: Set<String> = emptySet(),
    val excludedNxIds: Set<String> = emptySet()
) {
    fun toWireEnvelope(): ByteArray {
        val obj = JSONObject().apply {
            put("id", statusId)
            put("author", authorNxId)
            if (!groupId.isNullOrBlank()) put("group_id", groupId)
            put("cek", cekHex)
            put("preview", blurredPreviewBase64.take(1536))
            put("key", mediaObjectKey)
            put("url", downloadUrl)
            put("sha", sha256Hex)
            put("size", sizeBytes)
            put("cat", createdAtEpochMs)
            put("exp", expiresAtEpochMs)
            put("aud", audienceMode.name)
            if (allowedNxIds.isNotEmpty()) put("allow", JSONArray(allowedNxIds.toList()))
            if (excludedNxIds.isNotEmpty()) put("excl", JSONArray(excludedNxIds.toList()))
        }
        val bytes = obj.toString().toByteArray(Charsets.UTF_8)
        check(bytes.size <= MAX_METADATA_BYTES) {
            "Status metadata card (${bytes.size} B) exceeds $MAX_METADATA_BYTES B cap"
        }
        return bytes
    }

    companion object {
        const val MAX_METADATA_BYTES = 4096

        fun fromWireEnvelope(raw: ByteArray): StatusRingMetadata? = runCatching {
            if (raw.size > MAX_METADATA_BYTES) return null
            val obj = JSONObject(String(raw, Charsets.UTF_8))
            val allow = mutableSetOf<String>()
            obj.optJSONArray("allow")?.let { arr ->
                for (i in 0 until arr.length()) allow += arr.getString(i)
            }
            val excl = mutableSetOf<String>()
            obj.optJSONArray("excl")?.let { arr ->
                for (i in 0 until arr.length()) excl += arr.getString(i)
            }
            StatusRingMetadata(
                statusId = obj.getString("id"),
                authorNxId = obj.getString("author"),
                groupId = obj.optString("group_id").takeIf { it.isNotBlank() },
                cekHex = obj.getString("cek"),
                blurredPreviewBase64 = obj.optString("preview", ""),
                mediaObjectKey = obj.optString("key", ""),
                downloadUrl = obj.optString("url", ""),
                sha256Hex = obj.optString("sha", ""),
                sizeBytes = obj.optLong("size", 0L),
                createdAtEpochMs = obj.getLong("cat"),
                expiresAtEpochMs = obj.getLong("exp"),
                audienceMode = runCatching {
                    StatusAudienceMode.valueOf(obj.optString("aud", "ALL_CONTACTS"))
                }.getOrDefault(StatusAudienceMode.ALL_CONTACTS),
                allowedNxIds = allow,
                excludedNxIds = excl
            )
        }.getOrNull()
    }
}

data class StagedStatusBlob(
    val metadata: StatusRingMetadata,
    val encryptedFile: File,
    val ciphertextBytes: ByteArray
)

data class ResolvedStatusMedia(
    val plainBytes: ByteArray,
    val source: StatusDeliverySource
)

/**
 * Zero-Permanent-Cloud 24-Hour Status Vault (`filesDir/nexa_status_vault/`).
 * - Encrypts media once with AES-256-GCM (CEK), capped at 15 MB, expiring strictly after 24h.
 * - Prefers WebRTC P2P pull when author is online, falling back seamlessly to HTTP 206 byte-range
 *   streaming from the 24h ephemeral R2/relay prefix (`status_24h/`).
 */
class Status24hVaultManager(
    private val vaultRootDir: File,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()
) {
    constructor(context: Context) : this(File(context.filesDir, VAULT_DIR_NAME))

    init {
        if (!vaultRootDir.exists()) {
            vaultRootDir.mkdirs()
        }
    }

    private val indexFile: File
        get() = File(vaultRootDir, "status_24h_index.json")

    fun stageEncryptedStatus(
        authorNxId: String,
        plainMediaBytes: ByteArray,
        groupId: String? = null,
        blurredPreviewBase64: String = "",
        audienceMode: StatusAudienceMode = if (groupId.isNullOrBlank()) StatusAudienceMode.ALL_CONTACTS else StatusAudienceMode.GROUP,
        allowedNxIds: Set<String> = emptySet(),
        excludedNxIds: Set<String> = emptySet(),
        statusId: String = "st_${UUID.randomUUID().toString().replace("-", "").take(12)}",
        nowEpochMs: Long = System.currentTimeMillis()
    ): StagedStatusBlob {
        require(plainMediaBytes.isNotEmpty()) { "Status media cannot be empty" }
        require(plainMediaBytes.size <= MAX_STATUS_MEDIA_BYTES) {
            "Compressed status media (${plainMediaBytes.size} B) exceeds 15 MB limit"
        }
        val cek = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(cek, "AES"), GCMParameterSpec(128, iv))
        val encryptedBody = cipher.doFinal(plainMediaBytes)
        val combined = ByteArray(iv.size + encryptedBody.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(encryptedBody, 0, combined, iv.size, encryptedBody.size)

        val shaHex = sha256Hex(combined)
        val outFile = File(vaultRootDir, "$statusId.enc")
        outFile.writeBytes(combined)

        val expiresAt = nowEpochMs + STATUS_TTL_MS
        recordExpiry(statusId, outFile.absolutePath, expiresAt)

        val meta = StatusRingMetadata(
            statusId = statusId,
            authorNxId = authorNxId,
            groupId = groupId?.takeIf { it.isNotBlank() },
            cekHex = cek.joinToString("") { "%02x".format(it) },
            blurredPreviewBase64 = blurredPreviewBase64.take(1024),
            mediaObjectKey = "$R2_STATUS_PREFIX$authorNxId/$statusId.enc",
            sha256Hex = shaHex,
            sizeBytes = combined.size.toLong(),
            createdAtEpochMs = nowEpochMs,
            expiresAtEpochMs = expiresAt,
            audienceMode = audienceMode,
            allowedNxIds = allowedNxIds,
            excludedNxIds = excludedNxIds
        )
        return StagedStatusBlob(metadata = meta, encryptedFile = outFile, ciphertextBytes = combined)
    }

    /**
     * Fetches status media ONLY on viewer tap:
     * 1) local vault hit -> 2) WebRTC P2P pull if author online -> 3) HTTP 206 range fetch from `status_24h/`.
     */
    fun resolveOnTapMedia(
        meta: StatusRingMetadata,
        isAuthorOnline: Boolean = false,
        p2pPuller: ((StatusRingMetadata) -> ByteArray?)? = null,
        chunkSizeBytes: Int = 256 * 1024,
        nowEpochMs: Long = System.currentTimeMillis()
    ): ResolvedStatusMedia? {
        if (nowEpochMs >= meta.expiresAtEpochMs) {
            revokeAndShred(meta.statusId)
            return null
        }

        val cached = File(vaultRootDir, "${meta.statusId}.enc")
        if (cached.exists() && cached.length() > 12) {
            val cipherBytes = cached.readBytes()
            val plain = decryptAndVerify(cipherBytes, meta.cekHex, meta.sha256Hex)
            if (plain != null) {
                return ResolvedStatusMedia(plain, StatusDeliverySource.LOCAL_VAULT)
            }
        }

        if (isAuthorOnline && p2pPuller != null) {
            val p2pCipher = runCatching { p2pPuller(meta) }.getOrNull()
            if (p2pCipher != null && p2pCipher.isNotEmpty()) {
                val plain = decryptAndVerify(p2pCipher, meta.cekHex, meta.sha256Hex)
                if (plain != null) {
                    cacheCipherLocally(meta.statusId, p2pCipher, meta.expiresAtEpochMs)
                    return ResolvedStatusMedia(plain, StatusDeliverySource.WEBRTC_P2P)
                }
            }
        }

        if (meta.downloadUrl.isNotBlank()) {
            val rangedCipher = downloadWithHttp206Ranges(meta.downloadUrl, meta.sizeBytes, chunkSizeBytes)
            if (rangedCipher != null && rangedCipher.isNotEmpty()) {
                val plain = decryptAndVerify(rangedCipher, meta.cekHex, meta.sha256Hex)
                if (plain != null) {
                    cacheCipherLocally(meta.statusId, rangedCipher, meta.expiresAtEpochMs)
                    return ResolvedStatusMedia(plain, StatusDeliverySource.R2_RANGE_24H)
                }
            }
        }
        return null
    }

    fun revokeAndShred(statusId: String): Boolean {
        val file = File(vaultRootDir, "$statusId.enc")
        var deleted = false
        if (file.exists()) {
            deleted = runCatching { FileShredder.shred(file) }.getOrDefault(false)
            if (file.exists()) deleted = file.delete() || deleted
        }
        removeFromIndex(statusId)
        return deleted
    }

    fun purgeExpiredVaultFiles(nowEpochMs: Long = System.currentTimeMillis()): Int {
        val map = loadIndex().toMutableMap()
        var purged = 0
        val iter = map.entries.iterator()
        while (iter.hasNext()) {
            val (id, entry) = iter.next()
            val exp = entry.first
            val f = File(entry.second)
            if (nowEpochMs >= exp) {
                if (f.exists()) {
                    runCatching { FileShredder.shred(f) }
                    if (f.exists()) f.delete()
                }
                iter.remove()
                purged++
            }
        }
        saveIndex(map)
        // Orphan cleanup for files > 24h old
        vaultRootDir.listFiles()?.forEach { file ->
            if (file.name.endsWith(".enc")) {
                val id = file.name.removeSuffix(".enc")
                if (!map.containsKey(id) && (nowEpochMs - file.lastModified()) >= STATUS_TTL_MS) {
                    runCatching { FileShredder.shred(file) }
                    if (file.exists()) file.delete()
                    purged++
                }
            }
        }
        return purged
    }

    private fun downloadWithHttp206Ranges(url: String, knownSize: Long, chunkSizeBytes: Int): ByteArray? {
        return runCatching {
            val step = chunkSizeBytes.coerceAtLeast(16 * 1024)
            if (knownSize <= 0L) {
                val req = Request.Builder().url(url).get().build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching null
                    return@runCatching resp.body?.bytes()
                }
            }
            val out = ByteArrayOutputStream(knownSize.toInt())
            var offset = 0L
            while (offset < knownSize) {
                val end = minOf(knownSize - 1, offset + step - 1)
                val req = Request.Builder()
                    .url(url)
                    .header("Range", "bytes=$offset-$end")
                    .get()
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.code != 200 && resp.code != 206) return@runCatching null
                    val bytes = resp.body?.bytes() ?: return@runCatching null
                    if (bytes.isEmpty()) return@runCatching null
                    out.write(bytes)
                    if (resp.code == 200) {
                        return@runCatching out.toByteArray()
                    }
                    offset += bytes.size
                }
            }
            out.toByteArray()
        }.getOrNull()
    }

    private fun decryptAndVerify(cipherBytes: ByteArray, cekHex: String, expectedShaHex: String): ByteArray? {
        if (cipherBytes.size <= 12) return null
        if (expectedShaHex.isNotBlank() && !sha256Hex(cipherBytes).equals(expectedShaHex, ignoreCase = true)) {
            return null
        }
        val keyBytes = hexToBytes(cekHex) ?: return null
        return runCatching {
            val iv = cipherBytes.copyOfRange(0, 12)
            val body = cipherBytes.copyOfRange(12, cipherBytes.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, iv))
            cipher.doFinal(body)
        }.getOrNull()
    }

    private fun cacheCipherLocally(statusId: String, cipherBytes: ByteArray, expiresAtMs: Long) {
        val file = File(vaultRootDir, "$statusId.enc")
        file.writeBytes(cipherBytes)
        recordExpiry(statusId, file.absolutePath, expiresAtMs)
    }

    @Synchronized
    private fun recordExpiry(statusId: String, path: String, expiresAtMs: Long) {
        val map = loadIndex().toMutableMap()
        map[statusId] = expiresAtMs to path
        saveIndex(map)
    }

    @Synchronized
    private fun removeFromIndex(statusId: String) {
        val map = loadIndex().toMutableMap()
        if (map.remove(statusId) != null) saveIndex(map)
    }

    private fun loadIndex(): Map<String, Pair<Long, String>> {
        if (!indexFile.exists()) return emptyMap()
        return runCatching {
            val obj = JSONObject(indexFile.readText())
            buildMap {
                obj.keys().forEach { k ->
                    val entry = obj.getJSONObject(k)
                    put(k, entry.getLong("exp") to entry.getString("path"))
                }
            }
        }.getOrDefault(emptyMap())
    }

    private fun saveIndex(map: Map<String, Pair<Long, String>>) {
        val obj = JSONObject()
        map.forEach { (id, pair) ->
            obj.put(id, JSONObject().apply {
                put("exp", pair.first)
                put("path", pair.second)
            })
        }
        indexFile.writeText(obj.toString())
    }

    companion object {
        const val VAULT_DIR_NAME = "nexa_status_vault"
        const val R2_STATUS_PREFIX = "status_24h/"
        const val MAX_STATUS_MEDIA_BYTES = 15 * 1024 * 1024
        const val STATUS_TTL_MS = 24 * 60 * 60 * 1000L

        /**
         * Enforces Signal/WhatsApp strict personal status visibility:
         * only accepted connections (`MUTUAL_FRIEND` / `CONTACT_VERIFIED`) pass, never strangers,
         * pending requests, or blocked users.
         */
        fun isViewerEligible(
            viewerNxId: String,
            viewerContactStatus: ContactStatus?,
            audienceMode: StatusAudienceMode,
            allowedNxIds: Set<String> = emptySet(),
            excludedNxIds: Set<String> = emptySet(),
            isActiveGroupMember: Boolean = false
        ): Boolean {
            if (viewerNxId.isBlank()) return false
            if (audienceMode == StatusAudienceMode.GROUP) return isActiveGroupMember
            if (viewerContactStatus != ContactStatus.MUTUAL_FRIEND &&
                viewerContactStatus != ContactStatus.CONTACT_VERIFIED
            ) {
                return false
            }
            return when (audienceMode) {
                StatusAudienceMode.ALL_CONTACTS -> true
                StatusAudienceMode.EXCEPT -> viewerNxId !in excludedNxIds
                StatusAudienceMode.ONLY_SHARE_WITH -> viewerNxId in allowedNxIds
                StatusAudienceMode.GROUP -> isActiveGroupMember
            }
        }

        private fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        private fun hexToBytes(hex: String): ByteArray? {
            if (hex.length % 2 != 0) return null
            return runCatching {
                ByteArray(hex.length / 2) { idx ->
                    hex.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
                }
            }.getOrNull()
        }
    }
}
