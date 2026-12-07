package com.nexa.app.data.remote.api

import android.os.Build
import android.util.Log
import com.nexa.app.core.network.ServerEndpointConfig
import com.nexa.app.data.remote.dto.RegisterInitRequest
import com.nexa.app.data.remote.dto.RegisterInitResponse
import com.nexa.app.data.remote.dto.RegistrationSuccessResponse
import com.nexa.app.data.remote.dto.VerifyOtpRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.TimeUnit

interface AuthApiService {
    suspend fun requestOtp(request: RegisterInitRequest): Result<RegisterInitResponse>
    suspend fun verifyOtpAndRegister(request: VerifyOtpRequest): Result<RegistrationSuccessResponse>
    suspend fun verifyGoogleIdToken(idToken: String): Result<String>
    suspend fun googleAuth(idToken: String, deviceId: String? = null, publicKeyHex: String? = null): Result<com.nexa.app.data.remote.dto.GoogleAuthResponse>
    suspend fun requestLoginChallenge(request: com.nexa.app.data.remote.dto.LoginChallengeRequestDto): Result<com.nexa.app.data.remote.dto.LoginChallengeResponseDto>
    suspend fun verifyLoginChallenge(request: com.nexa.app.data.remote.dto.LoginVerifyRequestDto): Result<com.nexa.app.data.remote.dto.LoginVerifyResponseDto>
    suspend fun initiateReverseVerify(request: com.nexa.app.data.remote.dto.InitiateReverseVerifyRequestDto): Result<com.nexa.app.data.remote.dto.InitiateReverseVerifyResponseDto>
    suspend fun getVerificationStatus(nonce: String): Result<com.nexa.app.data.remote.dto.VerificationStatusDto>
    suspend fun resolveUser(target: String, sessionToken: String? = null): Result<com.nexa.app.data.remote.dto.UserResolveDto>
    suspend fun lookupUser(
        nxId: String? = null,
        phone: String? = null,
        sessionToken: String? = null
    ): Result<com.nexa.app.data.remote.dto.UserResolveDto> {
        val target = nxId?.trim()?.takeIf { it.isNotBlank() } ?: phone?.trim().orEmpty()
        return resolveUser(target, sessionToken)
    }
    suspend fun updateFcmToken(sessionToken: String, deviceId: String, fcmToken: String): Result<Boolean>
    suspend fun getDevices(sessionToken: String): Result<List<com.nexa.app.data.remote.dto.DeviceInfoDto>>
    suspend fun revokeDevice(sessionToken: String, deviceId: String): Result<Boolean>
    suspend fun requestPhoneChange(sessionToken: String, newPhone: String): Result<Boolean>
    suspend fun verifyPhoneChange(sessionToken: String, newPhone: String, otpCode: String): Result<Boolean>
    suspend fun requestAccountDeletion(sessionToken: String): Result<Boolean>
    suspend fun verifyAccountDeletion(sessionToken: String, otpCode: String): Result<Boolean>
    suspend fun lookupContacts(sessionToken: String, phoneNumbers: List<String>): Result<List<com.nexa.app.data.remote.dto.ContactMatchDto>>
    suspend fun fetchProfile(sessionToken: String): Result<com.nexa.app.data.remote.dto.RemoteUserProfileDto>
    suspend fun updateProfile(sessionToken: String, name: String? = null, bio: String? = null, gender: String? = null, age: Int? = null, avatarUrl: String? = null): Result<Boolean>
    suspend fun updateProfileAge(sessionToken: String, age: Int, dateOfBirth: String?, updatedYear: Int): Result<Boolean> =
        updateProfile(sessionToken = sessionToken, age = age)
    suspend fun verifyFirebase(request: com.nexa.app.data.remote.dto.FirebaseVerifyRequestDto): Result<com.nexa.app.data.remote.dto.PhoneVerifyResponseDto>
    suspend fun verifyTruecaller(request: com.nexa.app.data.remote.dto.TruecallerVerifyRequestDto): Result<com.nexa.app.data.remote.dto.PhoneVerifyResponseDto>
    suspend fun getTruecallerNonce(): Result<String>
}

/**
 * Production implementation of AuthApiService connecting to NEXA Go Backend.
 * Uses OkHttpClient to communicate with:
 * - POST /api/v1/auth/otp/request
 * - POST /api/v1/auth/otp/verify
 * - POST /api/v1/auth/google/verify
 * - POST /api/v1/auth/register
 * - POST /api/v1/devices/fcm-token
 * - POST /api/v1/devices/{device_id}/revoke
 */
class AuthApiServiceImpl(
    private val baseUrl: String = ServerEndpointConfig.httpBaseUrl,
    private val isTestMode: Boolean = false,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build(),
    private val appContext: android.content.Context? = null
) : AuthApiService {

    companion object {
        private const val TAG = "AuthApiService"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }

    private val secureRandom = SecureRandom()

    override suspend fun requestOtp(request: RegisterInitRequest): Result<RegisterInitResponse> = withContext(Dispatchers.IO) {
        if (isTestMode) {
            val challenge = UUID.randomUUID().toString()
            val expiresAt = System.currentTimeMillis() + (300 * 1000)
            return@withContext Result.success(
                RegisterInitResponse(
                    challenge = challenge,
                    otpSent = true,
                    expiresAt = expiresAt
                )
            )
        }

        try {
            val url = "$baseUrl/api/v1/auth/otp/request"
            val json = JSONObject().apply {
                put("phone_number", request.phoneNumber)
                if (!request.googleAuthToken.isNullOrBlank()) {
                    put("google_auth_token", request.googleAuthToken)
                }
            }

            val httpRequest = Request.Builder()
                .url(url)
                .post(json.toString().toRequestBody(JSON_MEDIA))
                .build()

            val response = client.newCall(httpRequest).execute()
            val responseBody = response.body?.string() ?: ""

            if (!response.isSuccessful) {
                val errorJson = try { JSONObject(responseBody) } catch (e: Exception) { null }
                val errorCode = errorJson?.optString("code", "") ?: ""
                val errorMsg = errorJson?.optString("error", "HTTP ${response.code}") ?: "HTTP ${response.code}: $responseBody"
                val finalMsg = when {
                    response.code == 503 || errorCode == "SMS_UNAVAILABLE" ->
                        "SMS service is temporarily unavailable. Please check backend SMS provider configuration."
                    response.code == 429 || errorCode == "RATE_LIMITED" ->
                        errorMsg
                    else -> errorMsg
                }
                return@withContext Result.failure(IOException(finalMsg))
            }

            val respJson = JSONObject(responseBody)
            val retryAfter = respJson.optInt("retry_after_seconds", 60)
            val expiresAt = System.currentTimeMillis() + (300 * 1000)

            Result.success(
                RegisterInitResponse(
                    challenge = "otp_req_${System.currentTimeMillis()}",
                    otpSent = respJson.optBoolean("success", true),
                    expiresAt = expiresAt
                )
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to dispatch OTP request to backend", e)
            Result.failure(e)
        }
    }

    override suspend fun verifyOtpAndRegister(request: VerifyOtpRequest): Result<RegistrationSuccessResponse> = withContext(Dispatchers.IO) {
        if (isTestMode) {
            val charset = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
            val randomChars = (1..8).map { charset[secureRandom.nextInt(charset.length)] }.joinToString("")
            val allocatedNxId = "NX-$randomChars"
            val sessionToken = "nexa_sess_" + UUID.randomUUID().toString().replace("-", "")

            return@withContext Result.success(
                RegistrationSuccessResponse(
                    nxId = allocatedNxId,
                    sessionAuthToken = sessionToken,
                    registeredTimestamp = System.currentTimeMillis(),
                    deviceId = "dev_test_mode"
                )
            )
        }

        try {
            // Step 1: Verify OTP code with backend to acquire AuthProofTicket
            val verifyUrl = "$baseUrl/api/v1/auth/otp/verify"
            val verifyJson = JSONObject().apply {
                put("phone_number", request.phoneNumber)
                put("otp_code", request.otpCode)
            }

            val verifyReq = Request.Builder()
                .url(verifyUrl)
                .post(verifyJson.toString().toRequestBody(JSON_MEDIA))
                .build()

            val verifyResp = client.newCall(verifyReq).execute()
            val verifyBody = verifyResp.body?.string() ?: ""

            if (!verifyResp.isSuccessful) {
                val errorMsg = try {
                    JSONObject(verifyBody).optString("error", "Invalid OTP verification")
                } catch (e: Exception) {
                    "HTTP ${verifyResp.code}: $verifyBody"
                }
                return@withContext Result.failure(SecurityException(errorMsg))
            }

            val verifyJsonResp = JSONObject(verifyBody)
            val authTicket = verifyJsonResp.optString("auth_proof_ticket").takeIf { it.isNotEmpty() }
                ?: verifyJsonResp.optString("auth_ticket")
            if (authTicket.isNullOrEmpty()) {
                return@withContext Result.failure(SecurityException("Missing auth_proof_ticket in server response"))
            }

            // Step 2: Register account & bind cryptographic public keys to server-allocated NX-ID
            val registerUrl = "$baseUrl/api/v1/auth/register"
            val deviceId = "dev_" + UUID.randomUUID().toString().replace("-", "").take(16)
            val deviceName = try {
                "${Build.MANUFACTURER} ${Build.MODEL}"
            } catch (e: Throwable) {
                "Android Device"
            }

            val hardwareKeyHex = try {
                com.nexa.app.core.keystore.NexaHardwareSecurity(appContext).getOrCreateDevicePublicKeyHex()
            } catch (_: Throwable) { null }

            val registerJson = JSONObject().apply {
                put("auth_proof_ticket", authTicket)
                put("auth_type", "PHONE_OTP")
                put("public_key_hex", request.publicKeyHex)
                if (!request.dhPublicKeyHex.isNullOrBlank()) {
                    put("dh_public_key_hex", request.dhPublicKeyHex)
                }
                if (!hardwareKeyHex.isNullOrBlank()) {
                    put("device_public_key_hex", hardwareKeyHex)
                }
                put("device_id", deviceId)
                put("device_name", deviceName)
                put("profile_name", request.profileName)
                put("protocol_version", 1)
            }

            val registerReq = Request.Builder()
                .url(registerUrl)
                .post(registerJson.toString().toRequestBody(JSON_MEDIA))
                .build()

            val registerResp = client.newCall(registerReq).execute()
            val registerBody = registerResp.body?.string() ?: ""

            if (!registerResp.isSuccessful) {
                val errorMsg = try {
                    JSONObject(registerBody).optString("error", "Registration rejected")
                } catch (e: Exception) {
                    "HTTP ${registerResp.code}: $registerBody"
                }
                return@withContext Result.failure(SecurityException(errorMsg))
            }

            val regJsonResp = JSONObject(registerBody)
            val allocatedNxId = regJsonResp.getString("nx_id")
            val sessionToken = regJsonResp.optString("session_auth_token").takeIf { it.isNotEmpty() }
                ?: regJsonResp.getString("session_token")
            val registeredTs = regJsonResp.optLong("registered_timestamp", System.currentTimeMillis())
            val serverDeviceId = regJsonResp.optString("device_id").takeIf { it.isNotEmpty() }

            Log.i(TAG, "Successfully registered identity with server: NX-ID=$allocatedNxId, device=$serverDeviceId")

            Result.success(
                RegistrationSuccessResponse(
                    nxId = allocatedNxId,
                    sessionAuthToken = sessionToken,
                    registeredTimestamp = registeredTs,
                    deviceId = serverDeviceId
                )
            )
        } catch (e: Exception) {
            Log.e(TAG, "OTP verification & registration failed", e)
            Result.failure(e)
        }
    }

    override suspend fun verifyGoogleIdToken(idToken: String): Result<String> = withContext(Dispatchers.IO) {
        if (isTestMode) {
            return@withContext Result.success("test_ticket_" + UUID.randomUUID())
        }

        try {
            val url = "$baseUrl/api/v1/auth/google/verify"
            val json = JSONObject().apply {
                put("google_id_token", idToken)
            }

            val req = Request.Builder()
                .url(url)
                .post(json.toString().toRequestBody(JSON_MEDIA))
                .build()

            val resp = client.newCall(req).execute()
            val body = resp.body?.string() ?: ""

            if (!resp.isSuccessful) {
                val errorMsg = try {
                    JSONObject(body).optString("error", "Google token verification failed")
                } catch (e: Exception) {
                    "HTTP ${resp.code}: $body"
                }
                return@withContext Result.failure(SecurityException(errorMsg))
            }

            val respJson = JSONObject(body)
            val authTicket = respJson.getString("auth_proof_ticket")
            Result.success(authTicket)
        } catch (e: Exception) {
            Log.e(TAG, "Google ID token verification failed", e)
            Result.failure(e)
        }
    }

    override suspend fun updateFcmToken(
        sessionToken: String,
        deviceId: String,
        fcmToken: String
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        if (isTestMode) return@withContext Result.success(true)

        try {
            val url = "$baseUrl/api/v1/devices/fcm-token"
            val json = JSONObject().apply {
                put("device_id", deviceId)
                put("fcm_token", fcmToken)
            }

            val req = Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer $sessionToken")
                .post(json.toString().toRequestBody(JSON_MEDIA))
                .build()

            val resp = client.newCall(req).execute()
            Result.success(resp.isSuccessful)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to update FCM device token on server: ${e.message}")
            Result.failure(e)
        }
    }

    override suspend fun getDevices(
        sessionToken: String
    ): Result<List<com.nexa.app.data.remote.dto.DeviceInfoDto>> = withContext(Dispatchers.IO) {
        if (isTestMode) {
            return@withContext Result.success(
                listOf(
                    com.nexa.app.data.remote.dto.DeviceInfoDto(
                        deviceId = "test_device",
                        deviceName = "Test Device",
                        isRevoked = false
                    )
                )
            )
        }

        try {
            val url = "$baseUrl/api/v1/devices"
            val req = Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer $sessionToken")
                .get()
                .build()

            val resp = client.newCall(req).execute()
            val body = resp.body?.string() ?: ""

            if (!resp.isSuccessful) {
                return@withContext Result.failure(IOException("Device list failed (HTTP ${resp.code}): $body"))
            }

            val root = JSONObject(body)
            val devices = mutableListOf<com.nexa.app.data.remote.dto.DeviceInfoDto>()

            fun parseInto(array: org.json.JSONArray?) {
                if (array == null) return
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    devices.add(
                        com.nexa.app.data.remote.dto.DeviceInfoDto(
                            deviceId = item.optString("device_id"),
                            deviceName = item.optString("device_name", "NEXA Device"),
                            nxId = item.optString("nx_id").takeIf { it.isNotEmpty() },
                            isRevoked = item.optBoolean("is_revoked", false),
                            revokedAt = item.optLong("revoked_at", 0L),
                            revokedReason = item.optString("revoked_reason").takeIf { it.isNotEmpty() },
                            createdAt = item.optLong("created_at", 0L),
                            lastActiveAt = item.optLong("last_active_at", 0L)
                        )
                    )
                }
            }

            parseInto(root.optJSONArray("devices"))
            // Revoked devices are returned separately for history. Keep them in
            // the same list; callers must branch on isRevoked.
            parseInto(root.optJSONArray("revoked_devices"))
            Result.success(devices)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to list devices: ${e.message}", e)
            Result.failure(e)
        }
    }

    override suspend fun revokeDevice(
        sessionToken: String,
        deviceId: String
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        if (isTestMode) return@withContext Result.success(true)

        try {
            val url = "$baseUrl/api/v1/devices/$deviceId/revoke"
            val req = Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer $sessionToken")
                .post("{}".toRequestBody(JSON_MEDIA))
                .build()

            val resp = client.newCall(req).execute()
            Result.success(resp.isSuccessful)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to revoke device $deviceId: ${e.message}")
            Result.failure(e)
        }
    }

    override suspend fun requestPhoneChange(
        sessionToken: String,
        newPhone: String
    ): Result<Boolean> = authenticatedBooleanPost(
        path = "/api/v1/auth/phone/change/request",
        sessionToken = sessionToken,
        body = JSONObject().put("new_phone", newPhone),
        logLabel = "request phone change"
    )

    override suspend fun verifyPhoneChange(
        sessionToken: String,
        newPhone: String,
        otpCode: String
    ): Result<Boolean> = authenticatedBooleanPost(
        path = "/api/v1/auth/phone/change/verify",
        sessionToken = sessionToken,
        body = JSONObject().apply {
            put("new_phone", newPhone)
            put("otp_code", otpCode)
        },
        logLabel = "verify phone change"
    )

    override suspend fun requestAccountDeletion(
        sessionToken: String
    ): Result<Boolean> = authenticatedBooleanPost(
        path = "/api/v1/auth/account/deletion/request",
        sessionToken = sessionToken,
        body = JSONObject(),
        logLabel = "request account deletion"
    )

    override suspend fun verifyAccountDeletion(
        sessionToken: String,
        otpCode: String
    ): Result<Boolean> = authenticatedBooleanPost(
        path = "/api/v1/auth/account/deletion/verify",
        sessionToken = sessionToken,
        body = JSONObject().put("otp_code", otpCode),
        logLabel = "verify account deletion"
    )

    /**
     * POSTs an authenticated JSON body and returns success only on a 2xx response.
     * Server errors are surfaced as failures; there is no local success fallback.
     */
    private suspend fun authenticatedBooleanPost(
        path: String,
        sessionToken: String,
        body: JSONObject,
        logLabel: String
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            if (sessionToken.isBlank()) {
                Result.failure(SecurityException("Not signed in: missing session token"))
            } else {
                val req = Request.Builder()
                    .url("$baseUrl$path")
                    .addHeader("Authorization", "Bearer $sessionToken")
                    .post(body.toString().toRequestBody(JSON_MEDIA))
                    .build()

                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        Result.success(true)
                    } else {
                        val payload = resp.body?.string().orEmpty()
                        val message = try {
                            JSONObject(payload).optString("error").takeIf { it.isNotBlank() }
                        } catch (_: Exception) {
                            null
                        } ?: "HTTP ${resp.code}"
                        Result.failure(SecurityException("Failed to $logLabel: $message"))
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to $logLabel: ${e.message}", e)
            Result.failure(e)
        }
    }

    override suspend fun lookupContacts(
        sessionToken: String,
        phoneNumbers: List<String>
    ): Result<List<com.nexa.app.data.remote.dto.ContactMatchDto>> = withContext(Dispatchers.IO) {
        if (phoneNumbers.isEmpty()) return@withContext Result.success(emptyList())

        if (isTestMode) {
            return@withContext Result.success(emptyList())
        }

        try {
            val url = "$baseUrl/api/v1/contacts/lookup"
            val jsonArray = org.json.JSONArray()
            phoneNumbers.forEach { jsonArray.put(it) }
            val reqJson = JSONObject().apply {
                put("phone_numbers", jsonArray)
            }

            val req = Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer $sessionToken")
                .post(reqJson.toString().toRequestBody(JSON_MEDIA))
                .build()

            val resp = client.newCall(req).execute()
            val body = resp.body?.string() ?: ""
            if (!resp.isSuccessful) {
                return@withContext Result.failure(IOException("Server error HTTP ${resp.code}: $body"))
            }

            val jsonResp = JSONObject(body)
            val matchesJson = jsonResp.optJSONArray("matches") ?: org.json.JSONArray()
            val matches = mutableListOf<com.nexa.app.data.remote.dto.ContactMatchDto>()
            for (i in 0 until matchesJson.length()) {
                val item = matchesJson.getJSONObject(i)
                matches.add(
                    com.nexa.app.data.remote.dto.ContactMatchDto(
                        phoneNumber = item.optString("phone_number"),
                        nxId = item.optString("nx_id"),
                        displayName = item.optString("display_name"),
                        publicKeyHex = item.optString("public_key_hex")
                    )
                )
            }
            Result.success(matches)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to perform contact lookup against backend: ${e.message}")
            Result.failure(e)
        }
    }

    override suspend fun googleAuth(
        idToken: String,
        deviceId: String?,
        publicKeyHex: String?
    ): Result<com.nexa.app.data.remote.dto.GoogleAuthResponse> = withContext(Dispatchers.IO) {
        try {
            val url = "$baseUrl/api/v1/auth/google"
            val json = JSONObject().apply {
                put("id_token", idToken)
                if (!deviceId.isNullOrBlank()) put("device_id", deviceId)
                if (!publicKeyHex.isNullOrBlank()) put("public_key_hex", publicKeyHex)
            }

            val req = Request.Builder()
                .url(url)
                .post(json.toString().toRequestBody(JSON_MEDIA))
                .build()

            val resp = client.newCall(req).execute()
            val body = resp.body?.string() ?: ""

            if (!resp.isSuccessful) {
                return@withContext Result.failure(IOException("Google authentication rejected (HTTP ${resp.code}): $body"))
            }

            val respJson = JSONObject(body)
            val userJson = respJson.optJSONObject("user")
            val status = respJson.optString("status", "NEW_USER")

            val responseDto = com.nexa.app.data.remote.dto.GoogleAuthResponse(
                status = status,
                googleUid = respJson.optString("google_uid").takeIf { it.isNotEmpty() },
                email = respJson.optString("email").takeIf { it.isNotEmpty() },
                fullName = respJson.optString("full_name").takeIf { it.isNotEmpty() }
                    ?: respJson.optString("fullName").takeIf { it.isNotEmpty() }
                    ?: respJson.optString("name").takeIf { it.isNotEmpty() }
                    ?: respJson.optString("prefill_name").takeIf { it.isNotEmpty() }
                    ?: userJson?.optString("full_name")
                    ?: userJson?.optString("name"),
                prefillName = respJson.optString("full_name").takeIf { it.isNotEmpty() }
                    ?: respJson.optString("fullName").takeIf { it.isNotEmpty() }
                    ?: respJson.optString("name").takeIf { it.isNotEmpty() }
                    ?: respJson.optString("prefill_name").takeIf { it.isNotEmpty() }
                    ?: userJson?.optString("full_name")
                    ?: userJson?.optString("name"),
                prefillAvatar = respJson.optString("avatar_url").takeIf { it.isNotEmpty() }
                    ?: respJson.optString("prefill_avatar").takeIf { it.isNotEmpty() }
                    ?: userJson?.optString("avatar_url"),
                sessionAuthToken = respJson.optString("session_auth_token").takeIf { it.isNotEmpty() }
                    ?: respJson.optString("session_token").takeIf { it.isNotEmpty() },
                nxId = respJson.optString("nxId").takeIf { it.isNotEmpty() }
                    ?: respJson.optString("nx_id").takeIf { it.isNotEmpty() }
                    ?: userJson?.optString("nx_id"),
                registeredPhoneMasked = respJson.optString("maskedPhone").takeIf { it.isNotEmpty() }
                    ?: respJson.optString("masked_phone").takeIf { it.isNotEmpty() }
                    ?: respJson.optString("registered_phone_masked").takeIf { it.isNotEmpty() },
                maskedPhone = respJson.optString("maskedPhone").takeIf { it.isNotEmpty() }
                    ?: respJson.optString("masked_phone").takeIf { it.isNotEmpty() }
                    ?: respJson.optString("registered_phone_masked").takeIf { it.isNotEmpty() },
                phoneNumber = respJson.optString("phone_number").takeIf { it.isNotEmpty() }
                    ?: userJson?.optString("phone"),
                inboundReceiverNumber = respJson.optString("inbound_receiver_number").takeIf { it.isNotEmpty() },
                challengeId = respJson.optString("challenge_id").takeIf { it.isNotEmpty() },
                challenge = respJson.optString("challenge").takeIf { it.isNotEmpty() },
                expiresInSeconds = respJson.optInt("expires_in_seconds").takeIf { it > 0 },
                deviceId = respJson.optString("device_id").takeIf { it.isNotEmpty() },
                isSameDevice = respJson.optBoolean("is_same_device", false),
                hasActiveDevice = respJson.optBoolean("has_active_device", false),
                activeDeviceName = respJson.optString("active_device_name").takeIf { it.isNotEmpty() },
                activeDeviceId = respJson.optString("active_device_id").takeIf { it.isNotEmpty() }
            )
            Result.success(responseDto)
        } catch (e: Exception) {
            Log.e(TAG, "Google auth call failed", e)
            Result.failure(e)
        }
    }

    override suspend fun requestLoginChallenge(
        request: com.nexa.app.data.remote.dto.LoginChallengeRequestDto
    ): Result<com.nexa.app.data.remote.dto.LoginChallengeResponseDto> = withContext(Dispatchers.IO) {
        if (isTestMode) {
            val chalNonce = UUID.randomUUID().toString().replace("-", "")
            return@withContext Result.success(
                com.nexa.app.data.remote.dto.LoginChallengeResponseDto(
                    status = "CHALLENGE_ISSUED",
                    challengeId = "chal_mock",
                    challenge = chalNonce,
                    nxId = request.nxId,
                    deviceId = request.deviceId,
                    expiresInSeconds = 60,
                    timestamp = System.currentTimeMillis()
                )
            )
        }

        try {
            val url = "$baseUrl/api/v1/auth/login-challenge"
            val json = JSONObject().apply {
                put("nx_id", request.nxId)
                put("device_id", request.deviceId)
            }

            val req = Request.Builder()
                .url(url)
                .post(json.toString().toRequestBody(JSON_MEDIA))
                .build()

            val resp = client.newCall(req).execute()
            val body = resp.body?.string() ?: ""

            if (!resp.isSuccessful) {
                val errorMsg = try { JSONObject(body).optString("error", "HTTP ${resp.code}") } catch (_: Exception) { body }
                return@withContext Result.failure(SecurityException("Login challenge failed: $errorMsg"))
            }

            val respJson = JSONObject(body)
            Result.success(
                com.nexa.app.data.remote.dto.LoginChallengeResponseDto(
                    status = respJson.optString("status", "CHALLENGE_ISSUED"),
                    challengeId = respJson.optString("challenge_id"),
                    challenge = respJson.getString("challenge"),
                    nxId = respJson.getString("nx_id"),
                    deviceId = respJson.getString("device_id"),
                    expiresInSeconds = respJson.optInt("expires_in_seconds", 60),
                    timestamp = respJson.optLong("timestamp", System.currentTimeMillis())
                )
            )
        } catch (e: Exception) {
            Log.e(TAG, "Request login challenge failed", e)
            Result.failure(e)
        }
    }

    override suspend fun verifyLoginChallenge(
        request: com.nexa.app.data.remote.dto.LoginVerifyRequestDto
    ): Result<com.nexa.app.data.remote.dto.LoginVerifyResponseDto> = withContext(Dispatchers.IO) {
        if (isTestMode) {
            val sessToken = "test_sess_" + UUID.randomUUID().toString().take(12)
            return@withContext Result.success(
                com.nexa.app.data.remote.dto.LoginVerifyResponseDto(
                    status = "LOGIN_SUCCESS",
                    sessionAuthToken = sessToken,
                    sessionToken = sessToken,
                    nxId = request.nxId,
                    deviceId = request.deviceId
                )
            )
        }

        try {
            val url = "$baseUrl/api/v1/auth/login-verify"
            val json = JSONObject().apply {
                if (!request.challengeId.isNullOrBlank()) {
                    put("challenge_id", request.challengeId)
                }
                put("challenge", request.challenge)
                put("nx_id", request.nxId)
                put("device_id", request.deviceId)
                put("signature", request.signature)
            }

            val req = Request.Builder()
                .url(url)
                .post(json.toString().toRequestBody(JSON_MEDIA))
                .build()

            val resp = client.newCall(req).execute()
            val body = resp.body?.string() ?: ""

            if (!resp.isSuccessful) {
                val errorMsg = try { JSONObject(body).optString("error", "HTTP ${resp.code}") } catch (_: Exception) { body }
                return@withContext Result.failure(SecurityException("Login verification rejected: $errorMsg"))
            }

            val respJson = JSONObject(body)
            val userJson = respJson.optJSONObject("user")
            val userDto = if (userJson != null) {
                com.nexa.app.data.remote.dto.UserProfileSummaryDto(
                    nxId = userJson.optString("nx_id"),
                    name = userJson.optString("name").takeIf { it.isNotEmpty() },
                    phone = userJson.optString("phone").takeIf { it.isNotEmpty() },
                    avatarUrl = userJson.optString("avatar_url").takeIf { it.isNotEmpty() }
                )
            } else null

            Result.success(
                com.nexa.app.data.remote.dto.LoginVerifyResponseDto(
                    status = respJson.optString("status", "LOGIN_SUCCESS"),
                    sessionAuthToken = respJson.optString("session_auth_token").takeIf { it.isNotEmpty() }
                        ?: respJson.getString("session_token"),
                    sessionToken = respJson.optString("session_token"),
                    nxId = respJson.getString("nx_id"),
                    deviceId = respJson.getString("device_id"),
                    user = userDto
                )
            )
        } catch (e: Exception) {
            Log.e(TAG, "Verify login challenge failed", e)
            Result.failure(e)
        }
    }

    override suspend fun initiateReverseVerify(
        request: com.nexa.app.data.remote.dto.InitiateReverseVerifyRequestDto
    ): Result<com.nexa.app.data.remote.dto.InitiateReverseVerifyResponseDto> = withContext(Dispatchers.IO) {
        try {
            val url = "$baseUrl/api/v1/auth/initiate-reverse-verify"
            val json = JSONObject().apply {
                put("google_uid", request.googleUid)
                if (!request.googleAuthToken.isNullOrBlank()) put("google_auth_token", request.googleAuthToken)
                if (!request.email.isNullOrBlank()) put("email", request.email)
                put("phone_number", request.phoneNumber)
                put("name", request.name)
                if (!request.avatarUrl.isNullOrBlank()) put("avatar_url", request.avatarUrl)
                if (!request.gender.isNullOrBlank()) put("gender", request.gender)
                if (request.age != null) put("age", request.age)
                if (!request.dateOfBirth.isNullOrBlank()) put("date_of_birth", request.dateOfBirth)
                if (!request.bio.isNullOrBlank()) put("bio", request.bio)
                put("public_key_hex", request.publicKeyHex)
                if (!request.dhPublicKeyHex.isNullOrBlank()) put("dh_public_key_hex", request.dhPublicKeyHex)
                if (!request.deviceId.isNullOrBlank()) put("device_id", request.deviceId)
                if (!request.deviceName.isNullOrBlank()) put("device_name", request.deviceName)
                put("is_reverify", request.isReverify)
            }

            val req = Request.Builder()
                .url(url)
                .post(json.toString().toRequestBody(JSON_MEDIA))
                .build()

            val resp = client.newCall(req).execute()
            val body = resp.body?.string() ?: ""

            if (!resp.isSuccessful) {
                val errorMsg = try { JSONObject(body).optString("error", "HTTP ${resp.code}") } catch (_: Exception) { body }
                return@withContext Result.failure(IOException("Reverse verification request failed: $errorMsg"))
            }

            val respJson = JSONObject(body)
            val inbound = respJson.optString("gatewayNumber").takeIf { it.isNotEmpty() }
                ?: respJson.optString("gateway_number").takeIf { it.isNotEmpty() }
                ?: respJson.optString("inbound_receiver_number").takeIf { it.isNotEmpty() }
                ?: respJson.optString("inbound_number").takeIf { it.isNotEmpty() }
                ?: ""
            val sessionId = respJson.optString("sessionId").takeIf { it.isNotEmpty() }
                ?: respJson.optString("session_id").takeIf { it.isNotEmpty() }
            val nonce = respJson.optString("nonce", "")

            val result = com.nexa.app.data.remote.dto.InitiateReverseVerifyResponseDto(
                status = respJson.optString("status", "PENDING"),
                nonce = nonce,
                inboundReceiverNumber = inbound,
                inboundNumber = inbound,
                gatewayNumber = inbound,
                smsPayload = respJson.optString("smsPayload").takeIf { it.isNotEmpty() }
                    ?: respJson.optString("sms_payload").takeIf { it.isNotEmpty() }
                    ?: if (sessionId != null) "NEXA-VERIFY:$nonce:$sessionId" else "NEXA-VERIFY:$nonce",
                expiresInSeconds = respJson.optInt("expiresInSeconds").takeIf { it > 0 }
                    ?: respJson.optInt("expires_in_seconds", 120),
                sessionId = sessionId,
                verificationMethod = respJson.optString("verification_method").takeIf { it.isNotEmpty() },
                nxId = respJson.optString("nx_id").takeIf { it.isNotEmpty() },
                sessionAuthToken = respJson.optString("session_auth_token").takeIf { it.isNotEmpty() }
                    ?: respJson.optString("session_token").takeIf { it.isNotEmpty() },
                sessionToken = respJson.optString("session_token").takeIf { it.isNotEmpty() }
                    ?: respJson.optString("session_auth_token").takeIf { it.isNotEmpty() },
                verifiedAt = respJson.optLong("verified_at").takeIf { it > 0 }
            )
            Result.success(result)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initiate reverse verification", e)
            Result.failure(e)
        }
    }

    override suspend fun getVerificationStatus(
        nonce: String
    ): Result<com.nexa.app.data.remote.dto.VerificationStatusDto> = withContext(Dispatchers.IO) {
        try {
            val url = "$baseUrl/api/v1/auth/verification-status?nonce=${java.net.URLEncoder.encode(nonce, "UTF-8")}"
            val req = Request.Builder()
                .url(url)
                .get()
                .build()

            val resp = client.newCall(req).execute()
            val body = resp.body?.string() ?: ""

            if (!resp.isSuccessful) {
                return@withContext Result.failure(IOException("Status query failed (HTTP ${resp.code})"))
            }

            val respJson = JSONObject(body)
            val userJson = respJson.optJSONObject("user")
            val status = respJson.optString("status", "PENDING")
            val isVerified = respJson.optBoolean("is_verified", status == "VERIFIED")

            val dto = com.nexa.app.data.remote.dto.VerificationStatusDto(
                status = status,
                isVerified = isVerified,
                expiresInSeconds = respJson.optInt("expires_in_seconds").takeIf { it > 0 },
                nxId = respJson.optString("nx_id").takeIf { it.isNotEmpty() } ?: userJson?.optString("nx_id"),
                sessionAuthToken = respJson.optString("session_auth_token").takeIf { it.isNotEmpty() }
                    ?: respJson.optString("session_token").takeIf { it.isNotEmpty() },
                name = respJson.optString("name").takeIf { it.isNotEmpty() }
                    ?: userJson?.optString("profile_name"),
                email = respJson.optString("email").takeIf { it.isNotEmpty() }
                    ?: userJson?.optString("email"),
                phone = respJson.optString("phone").takeIf { it.isNotEmpty() }
                    ?: userJson?.optString("phone_number"),
                avatarUrl = respJson.optString("avatar_url").takeIf { it.isNotEmpty() }
                    ?: userJson?.optString("avatar_url")
            )
            Result.success(dto)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun resolveUser(
        target: String,
        sessionToken: String?
    ): Result<com.nexa.app.data.remote.dto.UserResolveDto> = withContext(Dispatchers.IO) {
        try {
            val url = "$baseUrl/api/v1/users/resolve?target=${java.net.URLEncoder.encode(target, "UTF-8")}"
            val builder = Request.Builder().url(url).get()
            if (!sessionToken.isNullOrBlank()) {
                builder.addHeader("Authorization", "Bearer $sessionToken")
            }

            val resp = client.newCall(builder.build()).execute()
            val body = resp.body?.string() ?: ""

            if (!resp.isSuccessful) {
                return@withContext Result.failure(IOException("User not found or lookup failed (HTTP ${resp.code})"))
            }

            val respJson = JSONObject(body)
            val dto = com.nexa.app.data.remote.dto.UserResolveDto(
                nxId = respJson.getString("nx_id"),
                name = respJson.optString("display_name").ifBlank { respJson.optString("name", respJson.getString("nx_id")) },
                avatarUrl = respJson.optString("avatar_url").takeIf { it.isNotEmpty() },
                bio = respJson.optString("bio").takeIf { it.isNotEmpty() },
                isFriend = respJson.optBoolean("is_friend", false),
                isSelf = respJson.optBoolean("is_self", false),
                publicKeyHex = respJson.optString("public_key_hex").takeIf { it.isNotEmpty() },
                dhKeyHex = respJson.optString("dh_key_hex").takeIf { it.isNotEmpty() }
            )
            Result.success(dto)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun lookupUser(
        nxId: String?,
        phone: String?,
        sessionToken: String?
    ): Result<com.nexa.app.data.remote.dto.UserResolveDto> = withContext(Dispatchers.IO) {
        try {
            val params = mutableListOf<String>()
            val cleanNx = nxId?.trim()?.takeIf { it.isNotBlank() }
            val cleanPhone = phone?.trim()?.takeIf { it.isNotBlank() }
            if (cleanNx != null) {
                params.add("nx_id=${java.net.URLEncoder.encode(cleanNx, "UTF-8")}")
            }
            if (cleanPhone != null) {
                params.add("phone=${java.net.URLEncoder.encode(cleanPhone, "UTF-8")}")
            }
            if (params.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("Enter an NX-ID or phone number"))
            }

            val url = "$baseUrl/api/v1/users/lookup?${params.joinToString("&")}"
            val builder = Request.Builder().url(url).get()
            if (!sessionToken.isNullOrBlank()) {
                builder.addHeader("Authorization", "Bearer $sessionToken")
            }

            val resp = client.newCall(builder.build()).execute()
            val body = resp.body?.string() ?: ""

            if (resp.code == 404) {
                val hasConfirmedJson = runCatching { JSONObject(body).has("exists") }.getOrDefault(false)
                val marker = if (hasConfirmedJson) "USER_NOT_FOUND_CONFIRMED" else "USER_NOT_FOUND"
                return@withContext Result.failure(NoSuchElementException(marker))
            }
            if (!resp.isSuccessful) {
                return@withContext Result.failure(IOException("User lookup failed (HTTP ${resp.code})"))
            }

            val respJson = JSONObject(body)
            if (respJson.has("exists") && !respJson.optBoolean("exists", true)) {
                return@withContext Result.failure(NoSuchElementException("USER_NOT_FOUND_CONFIRMED"))
            }
            val resolvedNxId = respJson.getString("nx_id")
            val dto = com.nexa.app.data.remote.dto.UserResolveDto(
                nxId = resolvedNxId,
                name = respJson.optString("display_name").ifBlank { respJson.optString("name", resolvedNxId) },
                avatarUrl = respJson.optString("avatar_url").takeIf { it.isNotEmpty() },
                bio = respJson.optString("bio").takeIf { it.isNotEmpty() },
                isFriend = respJson.optBoolean("is_friend", false),
                isSelf = respJson.optBoolean("is_self", false),
                publicKeyHex = respJson.optString("public_key_hex").takeIf { it.isNotEmpty() },
                dhKeyHex = respJson.optString("dh_key_hex").takeIf { it.isNotEmpty() },
                phoneNumber = respJson.optString("phone_number").takeIf { it.isNotEmpty() },
                isPhoneSharedByPeer = respJson.optBoolean("is_phone_shared", false),
                photoVisibility = respJson.optString("photo_visibility", "EVERYONE").ifBlank { "EVERYONE" },
                aboutVisibility = respJson.optString("about_visibility", "EVERYONE").ifBlank { "EVERYONE" }
            )
            Result.success(dto)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun fetchProfile(
        sessionToken: String
    ): Result<com.nexa.app.data.remote.dto.RemoteUserProfileDto> = withContext(Dispatchers.IO) {
        if (isTestMode) {
            return@withContext Result.success(
                com.nexa.app.data.remote.dto.RemoteUserProfileDto(
                    nxId = "NX-TESTUSER",
                    profileName = "Demo User",
                    email = "demo@nexa.app"
                )
            )
        }

        try {
            val url = "$baseUrl/api/v1/profile"
            val req = Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer $sessionToken")
                .get()
                .build()

            val resp = client.newCall(req).execute()
            val body = resp.body?.string() ?: ""

            if (!resp.isSuccessful) {
                return@withContext Result.failure(IOException("Profile fetch failed (HTTP ${resp.code}): $body"))
            }

            val json = JSONObject(body)
            val dto = com.nexa.app.data.remote.dto.RemoteUserProfileDto(
                id = json.optString("id").takeIf { it.isNotEmpty() },
                nxId = json.getString("nx_id"),
                publicKeyHex = json.optString("public_key_hex").takeIf { it.isNotEmpty() },
                phoneNumber = json.optString("phone_number").takeIf { it.isNotEmpty() },
                phoneVerified = json.optBoolean("phone_verified", false),
                isDiscoverableByPhone = json.optBoolean("is_discoverable_by_phone", true),
                googleId = json.optString("google_id").takeIf { it.isNotEmpty() },
                email = json.optString("email").takeIf { it.isNotEmpty() },
                profileName = json.optString("profile_name").takeIf { it.isNotEmpty() },
                avatarUrl = json.optString("avatar_url").takeIf { it.isNotEmpty() },
                bio = json.optString("bio").takeIf { it.isNotEmpty() },
                gender = json.optString("gender").takeIf { it.isNotEmpty() },
                age = json.optInt("age").takeIf { it > 0 },
                dateOfBirth = json.optString("date_of_birth").takeIf { it.isNotEmpty() },
                lastAgeUpdatedYear = json.optInt("last_age_updated_year", 0),
                createdAt = json.optLong("created_at", 0L),
                updatedAt = json.optLong("updated_at", 0L)
            )
            Result.success(dto)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to fetch remote profile from backend: ${e.message}", e)
            Result.failure(e)
        }
    }

    override suspend fun updateProfile(
        sessionToken: String,
        name: String?,
        bio: String?,
        gender: String?,
        age: Int?,
        avatarUrl: String?
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        if (isTestMode) return@withContext Result.success(true)

        try {
            val url = "$baseUrl/api/v1/profile"
            val json = JSONObject().apply {
                if (!name.isNullOrBlank()) put("profile_name", name)
                if (!bio.isNullOrBlank()) put("bio", bio)
                if (!gender.isNullOrBlank()) put("gender", gender)
                if (age != null) put("age", age)
                if (!avatarUrl.isNullOrBlank()) put("avatar_url", avatarUrl)
            }

            val req = Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer $sessionToken")
                .put(json.toString().toRequestBody(JSON_MEDIA))
                .build()

            val resp = client.newCall(req).execute()
            val body = resp.body?.string() ?: ""

            if (!resp.isSuccessful) {
                return@withContext Result.failure(IOException("Profile update failed (HTTP ${resp.code}): $body"))
            }

            Result.success(true)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to update profile on backend: ${e.message}", e)
            Result.failure(e)
        }
    }

    override suspend fun updateProfileAge(
        sessionToken: String,
        age: Int,
        dateOfBirth: String?,
        updatedYear: Int
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        if (isTestMode) return@withContext Result.success(true)

        try {
            val url = "$baseUrl/api/v1/users/profile/age"
            val json = JSONObject().apply {
                put("age", age)
                if (!dateOfBirth.isNullOrBlank()) put("date_of_birth", dateOfBirth)
                put("last_age_updated_year", updatedYear)
            }

            val req = Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer $sessionToken")
                .patch(json.toString().toRequestBody(JSON_MEDIA))
                .build()

            val resp = client.newCall(req).execute()
            val body = resp.body?.string() ?: ""

            if (!resp.isSuccessful) {
                return@withContext Result.failure(IOException("Profile age sync failed (HTTP ${resp.code}): $body"))
            }

            Result.success(true)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to sync age to backend: ${e.message}", e)
            Result.failure(e)
        }
    }

    override suspend fun getTruecallerNonce(): Result<String> = withContext(Dispatchers.IO) {
        if (isTestMode) {
            return@withContext Result.success("NX-TC-mock-nonce")
        }
        try {
            val url = "$baseUrl/api/v1/auth/truecaller/nonce"
            val req = Request.Builder()
                .url(url)
                .get()
                .build()

            val resp = client.newCall(req).execute()
            val body = resp.body?.string() ?: ""

            if (!resp.isSuccessful) {
                return@withContext Result.failure(IOException("Failed to get Truecaller nonce (HTTP ${resp.code}): $body"))
            }

            val json = JSONObject(body)
            val nonce = json.getString("nonce")
            Result.success(nonce)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get Truecaller nonce: ${e.message}", e)
            Result.failure(e)
        }
    }

    override suspend fun verifyFirebase(
        request: com.nexa.app.data.remote.dto.FirebaseVerifyRequestDto
    ): Result<com.nexa.app.data.remote.dto.PhoneVerifyResponseDto> = withContext(Dispatchers.IO) {
        if (isTestMode) {
            return@withContext Result.success(
                com.nexa.app.data.remote.dto.PhoneVerifyResponseDto(
                    status = "VERIFIED",
                    nxId = "NX-TEST-FB",
                    sessionAuthToken = "test_fb_token",
                    sessionToken = "test_fb_token",
                    verificationMethod = "firebase_phone_otp",
                    name = request.name ?: "Firebase User",
                    phone = "+15550001",
                    email = request.email,
                    avatarUrl = request.avatarUrl,
                    isExistingUser = false
                )
            )
        }

        try {
            val url = "$baseUrl/api/v1/auth/firebase/verify"
            val json = JSONObject().apply {
                put("firebase_id_token", request.firebaseIdToken)
                request.googleAuthToken?.let { put("google_auth_token", it) }
                request.email?.let { put("email", it) }
                request.name?.let { put("name", it) }
                request.avatarUrl?.let { put("avatar_url", it) }
                request.gender?.let { put("gender", it) }
                request.age?.let { put("age", it) }
                request.dateOfBirth?.let { put("date_of_birth", it) }
                request.bio?.let { put("bio", it) }
                put("public_key_hex", request.publicKeyHex)
                request.dhPublicKeyHex?.let { put("dh_public_key_hex", it) }
                request.deviceId?.let { put("device_id", it) }
                request.deviceName?.let { put("device_name", it) }
                put("is_reverify", request.isReverify)
            }

            val req = Request.Builder()
                .url(url)
                .post(json.toString().toRequestBody(JSON_MEDIA))
                .build()

            val resp = client.newCall(req).execute()
            val body = resp.body?.string() ?: ""

            if (!resp.isSuccessful) {
                val errMsg = try {
                    JSONObject(body).optString("error", "Firebase verification failed")
                } catch (e: Exception) {
                    "HTTP ${resp.code}: $body"
                }
                return@withContext Result.failure(IOException("Firebase verification failed (HTTP ${resp.code}): $errMsg"))
            }

            val respJson = JSONObject(body)
            val dto = com.nexa.app.data.remote.dto.PhoneVerifyResponseDto(
                status = respJson.getString("status"),
                nxId = respJson.getString("nx_id"),
                sessionAuthToken = respJson.optString("session_auth_token").takeIf { it.isNotEmpty() },
                sessionToken = respJson.optString("session_token").takeIf { it.isNotEmpty() },
                verificationMethod = respJson.optString("verification_method").takeIf { it.isNotEmpty() },
                verifiedAt = respJson.optLong("verified_at", 0L),
                name = respJson.optString("name").takeIf { it.isNotEmpty() },
                phone = respJson.optString("phone").takeIf { it.isNotEmpty() },
                email = respJson.optString("email").takeIf { it.isNotEmpty() },
                avatarUrl = respJson.optString("avatar_url").takeIf { it.isNotEmpty() },
                isExistingUser = respJson.optBoolean("is_existing_user", false)
            )
            Result.success(dto)
        } catch (e: Exception) {
            Log.e(TAG, "Firebase verification failed: ${e.message}", e)
            Result.failure(e)
        }
    }

    override suspend fun verifyTruecaller(
        request: com.nexa.app.data.remote.dto.TruecallerVerifyRequestDto
    ): Result<com.nexa.app.data.remote.dto.PhoneVerifyResponseDto> = withContext(Dispatchers.IO) {
        if (isTestMode) {
            return@withContext Result.success(
                com.nexa.app.data.remote.dto.PhoneVerifyResponseDto(
                    status = "VERIFIED",
                    nxId = "NX-TEST-TC",
                    sessionAuthToken = "test_tc_token",
                    sessionToken = "test_tc_token",
                    verificationMethod = "truecaller",
                    name = request.name ?: "Truecaller User",
                    phone = "+15550002",
                    email = request.email,
                    avatarUrl = request.avatarUrl,
                    isExistingUser = false
                )
            )
        }

        try {
            val url = "$baseUrl/api/v1/auth/truecaller/verify"
            val json = JSONObject().apply {
                request.payload?.let { put("payload", it) }
                request.signature?.let { put("signature", it) }
                request.requestNonce?.let { put("request_nonce", it) }
                request.accessToken?.let { put("access_token", it) }
                request.authorizationCode?.let { put("authorization_code", it) }
                request.codeVerifier?.let { put("code_verifier", it) }
                request.googleAuthToken?.let { put("google_auth_token", it) }
                request.email?.let { put("email", it) }
                request.name?.let { put("name", it) }
                request.avatarUrl?.let { put("avatar_url", it) }
                request.gender?.let { put("gender", it) }
                request.age?.let { put("age", it) }
                request.dateOfBirth?.let { put("date_of_birth", it) }
                request.bio?.let { put("bio", it) }
                put("public_key_hex", request.publicKeyHex)
                request.dhPublicKeyHex?.let { put("dh_public_key_hex", it) }
                request.deviceId?.let { put("device_id", it) }
                request.deviceName?.let { put("device_name", it) }
                put("is_reverify", request.isReverify)
            }

            val req = Request.Builder()
                .url(url)
                .post(json.toString().toRequestBody(JSON_MEDIA))
                .build()

            val resp = client.newCall(req).execute()
            val body = resp.body?.string() ?: ""

            if (!resp.isSuccessful) {
                val errMsg = try {
                    JSONObject(body).optString("error", "Truecaller verification failed")
                } catch (e: Exception) {
                    "HTTP ${resp.code}: $body"
                }
                return@withContext Result.failure(IOException("Truecaller verification failed (HTTP ${resp.code}): $errMsg"))
            }

            val respJson = JSONObject(body)
            val dto = com.nexa.app.data.remote.dto.PhoneVerifyResponseDto(
                status = respJson.getString("status"),
                nxId = respJson.getString("nx_id"),
                sessionAuthToken = respJson.optString("session_auth_token").takeIf { it.isNotEmpty() },
                sessionToken = respJson.optString("session_token").takeIf { it.isNotEmpty() },
                verificationMethod = respJson.optString("verification_method").takeIf { it.isNotEmpty() },
                verifiedAt = respJson.optLong("verified_at", 0L),
                name = respJson.optString("name").takeIf { it.isNotEmpty() },
                phone = respJson.optString("phone").takeIf { it.isNotEmpty() },
                email = respJson.optString("email").takeIf { it.isNotEmpty() },
                avatarUrl = respJson.optString("avatar_url").takeIf { it.isNotEmpty() },
                isExistingUser = respJson.optBoolean("is_existing_user", false)
            )
            Result.success(dto)
        } catch (e: Exception) {
            Log.e(TAG, "Truecaller verification failed: ${e.message}", e)
            Result.failure(e)
        }
    }
}
