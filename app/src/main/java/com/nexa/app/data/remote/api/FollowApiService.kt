package com.nexa.app.data.remote.api

import android.util.Log
import com.nexa.app.core.network.ServerEndpointConfig
import com.nexa.app.data.local.entity.FollowEdgeStatus
import com.nexa.app.data.local.preferences.FollowDiscoveryPolicy
import com.nexa.app.data.remote.dto.FollowActionResultDto
import com.nexa.app.data.remote.dto.FollowStatsDto
import com.nexa.app.data.remote.dto.FollowUserProfileDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

interface FollowApiService {
    suspend fun followUser(sessionToken: String, targetNxId: String): Result<FollowActionResultDto>
    suspend fun unfollowUser(sessionToken: String, targetNxId: String): Result<FollowStatsDto>
    suspend fun getFollowStats(sessionToken: String, targetNxId: String): Result<FollowStatsDto>
    suspend fun listFollowers(sessionToken: String, targetNxId: String, limit: Int = 50, offset: Int = 0): Result<List<FollowUserProfileDto>>
    suspend fun listFollowing(sessionToken: String, targetNxId: String, limit: Int = 50, offset: Int = 0): Result<List<FollowUserProfileDto>>
    suspend fun listIncomingRequests(sessionToken: String, limit: Int = 50, offset: Int = 0): Result<List<FollowUserProfileDto>>
    suspend fun acceptFollowRequest(sessionToken: String, followerNxId: String): Result<FollowStatsDto>
    suspend fun rejectFollowRequest(sessionToken: String, followerNxId: String): Result<Boolean>
    suspend fun getFollowPolicy(sessionToken: String): Result<FollowDiscoveryPolicy>
    suspend fun setFollowPolicy(sessionToken: String, policy: FollowDiscoveryPolicy): Result<FollowDiscoveryPolicy>
}

class FollowApiServiceImpl(
    private val baseUrl: String = ServerEndpointConfig.httpBaseUrl,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()
) : FollowApiService {

    companion object {
        private const val TAG = "FollowApiService"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val EMPTY_BODY = ByteArray(0).toRequestBody(null)
    }

    private fun enc(value: String): String = URLEncoder.encode(value.trim(), "UTF-8")

    private fun parseStats(json: JSONObject, fallbackNxId: String): FollowStatsDto = FollowStatsDto(
        nxId = json.optString("nx_id", fallbackNxId),
        followersCount = json.optInt("followers_count", 0),
        followingCount = json.optInt("following_count", 0),
        isFollowing = json.optBoolean("is_following", false),
        isFollowedBy = json.optBoolean("is_followed_by", false),
        isMutual = json.optBoolean("is_mutual", false),
        followStatus = json.optString("follow_status", FollowEdgeStatus.NONE),
        targetPolicy = json.optString("target_policy", FollowDiscoveryPolicy.EVERYONE.apiValue)
    )

    private fun parseUsers(arr: JSONArray?): List<FollowUserProfileDto> {
        if (arr == null) return emptyList()
        val list = ArrayList<FollowUserProfileDto>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val nxId = item.optString("nx_id")
            if (nxId.isBlank()) continue
            list.add(
                FollowUserProfileDto(
                    nxId = nxId,
                    displayName = item.optString("display_name", nxId).ifBlank { nxId },
                    avatarUrl = item.optString("avatar_url").takeIf { it.isNotBlank() },
                    status = item.optString("status", FollowEdgeStatus.ACTIVE),
                    isFollowedByMe = item.optBoolean("is_followed_by_me", false),
                    followsMe = item.optBoolean("follows_me", false),
                    isMutual = item.optBoolean("is_mutual", false),
                    createdAt = item.optLong("created_at", 0L)
                )
            )
        }
        return list
    }

    override suspend fun followUser(sessionToken: String, targetNxId: String): Result<FollowActionResultDto> = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url("$baseUrl/api/v1/users/${enc(targetNxId)}/follow")
                .addHeader("Authorization", "Bearer $sessionToken")
                .post(EMPTY_BODY)
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IOException("Follow failed (HTTP ${resp.code}): $body"))
                }
                val json = JSONObject(body)
                val statsJson = json.optJSONObject("stats") ?: JSONObject()
                val stats = parseStats(statsJson, targetNxId)
                Result.success(
                    FollowActionResultDto(
                        status = json.optString("status", stats.followStatus),
                        isMutual = json.optBoolean("is_mutual", stats.isMutual),
                        stats = stats
                    )
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "followUser failed", e)
            Result.failure(e)
        }
    }

    override suspend fun unfollowUser(sessionToken: String, targetNxId: String): Result<FollowStatsDto> = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url("$baseUrl/api/v1/users/${enc(targetNxId)}/follow")
                .addHeader("Authorization", "Bearer $sessionToken")
                .delete()
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IOException("Unfollow failed (HTTP ${resp.code}): $body"))
                }
                val json = JSONObject(body)
                val statsJson = json.optJSONObject("stats") ?: JSONObject()
                Result.success(parseStats(statsJson, targetNxId))
            }
        } catch (e: Exception) {
            Log.e(TAG, "unfollowUser failed", e)
            Result.failure(e)
        }
    }

    override suspend fun getFollowStats(sessionToken: String, targetNxId: String): Result<FollowStatsDto> = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url("$baseUrl/api/v1/users/${enc(targetNxId)}/follow-stats")
                .addHeader("Authorization", "Bearer $sessionToken")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IOException("Follow stats failed (HTTP ${resp.code}): $body"))
                }
                Result.success(parseStats(JSONObject(body), targetNxId))
            }
        } catch (e: Exception) {
            Log.e(TAG, "getFollowStats failed", e)
            Result.failure(e)
        }
    }

    override suspend fun listFollowers(
        sessionToken: String,
        targetNxId: String,
        limit: Int,
        offset: Int
    ): Result<List<FollowUserProfileDto>> = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url("$baseUrl/api/v1/users/${enc(targetNxId)}/followers?limit=$limit&offset=$offset")
                .addHeader("Authorization", "Bearer $sessionToken")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IOException("List followers failed (HTTP ${resp.code}): $body"))
                }
                Result.success(parseUsers(JSONObject(body).optJSONArray("users")))
            }
        } catch (e: Exception) {
            Log.e(TAG, "listFollowers failed", e)
            Result.failure(e)
        }
    }

    override suspend fun listFollowing(
        sessionToken: String,
        targetNxId: String,
        limit: Int,
        offset: Int
    ): Result<List<FollowUserProfileDto>> = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url("$baseUrl/api/v1/users/${enc(targetNxId)}/following?limit=$limit&offset=$offset")
                .addHeader("Authorization", "Bearer $sessionToken")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IOException("List following failed (HTTP ${resp.code}): $body"))
                }
                Result.success(parseUsers(JSONObject(body).optJSONArray("users")))
            }
        } catch (e: Exception) {
            Log.e(TAG, "listFollowing failed", e)
            Result.failure(e)
        }
    }

    override suspend fun listIncomingRequests(
        sessionToken: String,
        limit: Int,
        offset: Int
    ): Result<List<FollowUserProfileDto>> = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url("$baseUrl/api/v1/follows/requests/incoming?limit=$limit&offset=$offset")
                .addHeader("Authorization", "Bearer $sessionToken")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IOException("List follow requests failed (HTTP ${resp.code}): $body"))
                }
                Result.success(parseUsers(JSONObject(body).optJSONArray("requests")))
            }
        } catch (e: Exception) {
            Log.e(TAG, "listIncomingRequests failed", e)
            Result.failure(e)
        }
    }

    override suspend fun acceptFollowRequest(sessionToken: String, followerNxId: String): Result<FollowStatsDto> = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().put("follower_nx_id", followerNxId).toString()
            val req = Request.Builder()
                .url("$baseUrl/api/v1/follows/requests/accept")
                .addHeader("Authorization", "Bearer $sessionToken")
                .post(payload.toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IOException("Accept follow request failed (HTTP ${resp.code}): $body"))
                }
                val statsJson = JSONObject(body).optJSONObject("stats") ?: JSONObject()
                Result.success(parseStats(statsJson, followerNxId))
            }
        } catch (e: Exception) {
            Log.e(TAG, "acceptFollowRequest failed", e)
            Result.failure(e)
        }
    }

    override suspend fun rejectFollowRequest(sessionToken: String, followerNxId: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().put("follower_nx_id", followerNxId).toString()
            val req = Request.Builder()
                .url("$baseUrl/api/v1/follows/requests/reject")
                .addHeader("Authorization", "Bearer $sessionToken")
                .post(payload.toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IOException("Reject follow request failed (HTTP ${resp.code}): $body"))
                }
                Result.success(true)
            }
        } catch (e: Exception) {
            Log.e(TAG, "rejectFollowRequest failed", e)
            Result.failure(e)
        }
    }

    override suspend fun getFollowPolicy(sessionToken: String): Result<FollowDiscoveryPolicy> = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url("$baseUrl/api/v1/users/privacy/follow-policy")
                .addHeader("Authorization", "Bearer $sessionToken")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IOException("Get follow policy failed (HTTP ${resp.code}): $body"))
                }
                val raw = JSONObject(body).optString("follow_policy", FollowDiscoveryPolicy.EVERYONE.apiValue)
                Result.success(FollowDiscoveryPolicy.fromApi(raw))
            }
        } catch (e: Exception) {
            Log.e(TAG, "getFollowPolicy failed", e)
            Result.failure(e)
        }
    }

    override suspend fun setFollowPolicy(sessionToken: String, policy: FollowDiscoveryPolicy): Result<FollowDiscoveryPolicy> = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().put("follow_policy", policy.apiValue).toString()
            val req = Request.Builder()
                .url("$baseUrl/api/v1/users/privacy/follow-policy")
                .addHeader("Authorization", "Bearer $sessionToken")
                .post(payload.toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IOException("Set follow policy failed (HTTP ${resp.code}): $body"))
                }
                val raw = JSONObject(body).optString("follow_policy", policy.apiValue)
                Result.success(FollowDiscoveryPolicy.fromApi(raw))
            }
        } catch (e: Exception) {
            Log.e(TAG, "setFollowPolicy failed", e)
            Result.failure(e)
        }
    }
}
