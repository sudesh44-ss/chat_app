package com.nexa.app.data.repository

import android.os.Build
import android.util.Log
import com.nexa.app.core.security.CryptoKeystoreManager
import com.nexa.app.core.security.SecureStorage
import com.nexa.app.data.local.dao.UserDao
import com.nexa.app.data.local.entity.UserEntity
import com.nexa.app.data.local.entity.toDomain
import com.nexa.app.data.remote.api.AuthApiService
import com.nexa.app.data.remote.dto.GoogleAuthResponse
import com.nexa.app.data.remote.dto.InitiateReverseVerifyRequestDto
import com.nexa.app.data.remote.dto.InitiateReverseVerifyResponseDto
import com.nexa.app.data.remote.dto.RegisterInitRequest
import com.nexa.app.data.remote.dto.UserResolveDto
import com.nexa.app.data.remote.dto.VerificationStatusDto
import com.nexa.app.data.remote.dto.VerifyOtpRequest
import com.nexa.app.domain.model.AccountStatus
import com.nexa.app.domain.model.UserProfile
import com.nexa.app.domain.repository.AuthRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

class AuthRepositoryImpl(
    private val apiService: AuthApiService,
    private val userDao: UserDao,
    private val keystoreManager: CryptoKeystoreManager,
    private val secureStorage: SecureStorage,
    private val appContext: android.content.Context? = null
) : AuthRepository {

    private val _accountStatus = MutableStateFlow(
        try {
            AccountStatus.valueOf(secureStorage.getAccountStatus())
        } catch (e: Exception) {
            AccountStatus.ACTIVE
        }
    )

    override fun getAccountStatus(): Flow<AccountStatus> = _accountStatus.asStateFlow()

    /**
     * Probes the real Keystore security level after the identity key exists and
     * persists it. Swallows failures: an unprobed key must not block sign-in,
     * and the UI treats a missing value as UNKNOWN rather than claiming TEE.
     */
    private fun recordHardwareSecurityLevel(security: com.nexa.app.core.keystore.NexaHardwareSecurity) {
        try {
            secureStorage.saveHardwareSecurityLevel(security.getHardwareSecurityLevel().name)
        } catch (_: Exception) {
            // Level stays unrecorded; UI shows UNKNOWN.
        }
    }

    override fun setPendingOnboardingDob(dobIso: String?) {
        runCatching { secureStorage.savePendingOnboardingDob(dobIso) }
    }

    override fun getPendingOnboardingDob(): String? {
        return runCatching { secureStorage.getPendingOnboardingDob() }.getOrNull()
    }

    override suspend fun syncAgeUpdate(
        nxId: String,
        age: Int,
        dateOfBirth: String?,
        updatedYear: Int
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val token = secureStorage.getAuthToken()
                ?: return@withContext Result.failure(IllegalStateException("No active authentication token"))
            apiService.updateProfileAge(
                sessionToken = token,
                age = age,
                dateOfBirth = dateOfBirth,
                updatedYear = updatedYear
            ).getOrThrow()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun updateDisplayName(name: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val nxId = getActiveNxId() ?: return@withContext Result.failure(IllegalStateException("No active account"))
            userDao.updateFullName(nxId, name)
            // Best-effort remote sync
            val token = secureStorage.getAuthToken()
            if (!token.isNullOrBlank()) {
                apiService.updateProfile(sessionToken = token, name = name)
            }
            Result.success(true)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Requests a server-side OTP for a phone-number change. The backend binds the
     * OTP to the authenticated account; no client-side success is assumed.
     */
    override suspend fun requestChangePhoneOtp(newPhone: String): Result<Boolean> = withContext(Dispatchers.IO) {
        val token = secureStorage.getAuthToken()
            ?: return@withContext Result.failure(IllegalStateException("Not signed in"))
        apiService.requestPhoneChange(token, newPhone)
    }

    /**
     * Verifies the phone-change OTP with the backend. The local profile is only
     * updated after the server confirms ownership and uniqueness.
     */
    override suspend fun verifyChangePhoneOtp(newPhone: String, otp: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val nxId = getActiveNxId() ?: return@withContext Result.failure(IllegalStateException("No active account"))
            val token = secureStorage.getAuthToken()
                ?: return@withContext Result.failure(IllegalStateException("Not signed in"))

            val verified = apiService.verifyPhoneChange(token, newPhone, otp).getOrThrow()
            if (!verified) {
                return@withContext Result.failure(SecurityException("Phone change was rejected by the server"))
            }

            userDao.updatePhoneNumber(nxId, newPhone)
            Result.success(true)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun deactivateAccount(): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            secureStorage.saveAccountStatus(AccountStatus.DEACTIVATED.name)
            _accountStatus.value = AccountStatus.DEACTIVATED
            Result.success(true)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun reactivateAccount(): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            secureStorage.saveAccountStatus(AccountStatus.ACTIVE.name)
            _accountStatus.value = AccountStatus.ACTIVE
            Result.success(true)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun requestDeletionOtp(): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val token = secureStorage.getAuthToken()
                ?: return@withContext Result.failure(IllegalStateException("Not signed in"))

            val sent = apiService.requestAccountDeletion(token).getOrThrow()
            if (!sent) {
                return@withContext Result.failure(SecurityException("Deletion verification could not be started"))
            }
            _accountStatus.value = AccountStatus.DELETION_REQUESTED
            Result.success(true)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun verifyDeletionOtp(otp: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val token = secureStorage.getAuthToken()
                ?: return@withContext Result.failure(IllegalStateException("Not signed in"))

            val verified = apiService.verifyAccountDeletion(token, otp).getOrThrow()
            if (!verified) {
                return@withContext Result.failure(SecurityException("Deletion verification was rejected by the server"))
            }
            _accountStatus.value = AccountStatus.IDENTITY_VERIFIED
            Result.success(true)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun confirmPermanentDeletion(): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            _accountStatus.value = AccountStatus.DELETION_PROCESSING
            val token = secureStorage.getAuthToken()
            val deviceId = secureStorage.getDeviceId()
            if (token != null && deviceId != null) {
                try {
                    apiService.revokeDevice(token, deviceId)
                } catch (e: Exception) {
                    // Best-effort remote revocation
                }
            }
            clearSession()
            secureStorage.saveAccountStatus(AccountStatus.DELETED.name)
            _accountStatus.value = AccountStatus.DELETED
            Result.success(true)
        } catch (e: Exception) {
            _accountStatus.value = AccountStatus.DELETION_FAILED
            Result.failure(e)
        }
    }

    override suspend fun cancelDeletionRequest(): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            secureStorage.saveAccountStatus(AccountStatus.ACTIVE.name)
            _accountStatus.value = AccountStatus.ACTIVE
            Result.success(true)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun isLoggedIn(): Boolean = withContext(Dispatchers.IO) {
        try {
            val token = secureStorage.getAuthToken()
            if (token.isNullOrBlank()) return@withContext false
            val activeNxId = secureStorage.getActiveNxId()
            val localProfile = if (!activeNxId.isNullOrBlank()) {
                userDao.getProfileByNxId(activeNxId)
            } else {
                userDao.getLocalProfile()
            }
            val hasToken = !token.isNullOrBlank()
            val isVerified = localProfile != null && localProfile.isVerified && localProfile.nxId != "NX-DEV-USER"
            hasToken && isVerified
        } catch (e: Exception) {
            Log.e("AuthRepositoryImpl", "Failed to check session state", e)
            false
        }
    }

    override suspend fun validateSession(): Boolean = withContext(Dispatchers.IO) {
        try {
            val token = secureStorage.getAuthToken()
            if (token.isNullOrBlank()) {
                Log.d("AuthRepositoryImpl", "Session validation failed: token is missing")
                return@withContext false
            }

            if (!userDao.hasActiveSession()) {
                Log.d("AuthRepositoryImpl", "Session validation failed: no active local session")
                return@withContext false
            }

            val activeNxId = secureStorage.getActiveNxId()
            val localProfile = if (!activeNxId.isNullOrBlank()) {
                userDao.getProfileByNxId(activeNxId)
            } else {
                userDao.getLocalProfile()
            }
            if (localProfile == null || !localProfile.isVerified || localProfile.nxId == "NX-DEV-USER") {
                Log.d("AuthRepositoryImpl", "Session validation failed: profile is null, unverified, or demo placeholder")
                return@withContext false
            }

            val currentStatus = try {
                AccountStatus.valueOf(secureStorage.getAccountStatus())
            } catch (e: Exception) {
                AccountStatus.ACTIVE
            }
            if (currentStatus == AccountStatus.DEACTIVATED || currentStatus == AccountStatus.DELETED) {
                Log.d("AuthRepositoryImpl", "Session validation failed: account status is $currentStatus")
                return@withContext false
            }

            // Verify remote session with backend
            val profileResult = apiService.fetchProfile(token)
            if (profileResult.isSuccess) {
                val remoteDto = profileResult.getOrNull()
                if (remoteDto != null) {
                    if (!remoteDto.phoneVerified) {
                        Log.w("AuthRepositoryImpl", "Remote session indicates phone is unverified")
                        return@withContext false
                    }
                    secureStorage.saveActiveNxId(remoteDto.nxId)
                    if (!remoteDto.avatarUrl.isNullOrBlank()) {
                        secureStorage.saveAvatarUrl(remoteDto.avatarUrl)
                    }
                    userDao.deleteDemoProfile()
                    userDao.updateFullName(remoteDto.nxId, remoteDto.profileName ?: localProfile.fullName)
                }
                true
            } else {
                val err = profileResult.exceptionOrNull()
                val errMsg = err?.message ?: ""
                // Check if session was explicitly revoked, expired, or rejected (HTTP 401 or 403)
                if (errMsg.contains("401") || errMsg.contains("403") || errMsg.contains("Unauthorized") || errMsg.contains("Forbidden")) {
                    Log.w("AuthRepositoryImpl", "Session is expired or revoked by server ($errMsg). Clearing credentials.")
                    clearSession()
                    return@withContext false
                }
                // Network error / offline mode: trust existing valid local profile
                Log.i("AuthRepositoryImpl", "Remote profile unreachable (offline mode), trusting verified local session: $errMsg")
                true
            }
        } catch (e: Exception) {
            Log.e("AuthRepositoryImpl", "Error during session validation", e)
            false
        }
    }

    override suspend fun getActiveNxId(): String? = withContext(Dispatchers.IO) {
        secureStorage.getActiveNxId() ?: userDao.getActiveNxId()
    }

    override fun getActiveProfile(): Flow<UserProfile?> {
        val activeNxId = secureStorage.getActiveNxId()
        val flow = if (!activeNxId.isNullOrBlank() && activeNxId != "NX-DEV-USER") {
            userDao.getProfileByNxIdFlow(activeNxId)
        } else {
            userDao.getActiveUserFlow()
        }
        return flow
            .map { entity ->
                val currentNxId = secureStorage.getActiveNxId()
                if (entity?.nxId == "NX-DEV-USER" && !currentNxId.isNullOrBlank() && currentNxId != "NX-DEV-USER") {
                    null
                } else {
                    entity?.toDomain(secureStorage.getAvatarUrl())
                }
            }
            .catch { e ->
                Log.e("AuthRepositoryImpl", "Error reading active user profile flow", e)
                emit(null)
            }
            .flowOn(Dispatchers.IO)
    }

    override suspend fun loginWithGoogle(idToken: String): Result<GoogleAuthResponse> = withContext(Dispatchers.IO) {
        try {
            val deviceId = secureStorage.getOrCreateDeviceId()
            val keys = keystoreManager.getOrCreateIdentityKeyPair(secureStorage)

            val response = apiService.googleAuth(
                idToken = idToken,
                deviceId = deviceId,
                publicKeyHex = keys.publicKeyHex
            ).getOrThrow()

            var finalResponse = response
            // If the server requires hardware challenge proof of possession
            if (response.status == "REQUIRE_DEVICE_CHALLENGE" && !response.challenge.isNullOrBlank()) {
                val challengeHex = response.challenge
                val challengeId = response.challengeId ?: challengeHex
                val challengeBytes = challengeHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

                val hardwareSecurity = com.nexa.app.core.keystore.NexaHardwareSecurity(appContext)
                recordHardwareSecurityLevel(hardwareSecurity)
                val signatureBytes = hardwareSecurity.signChallenge(challengeBytes)
                val signatureHex = signatureBytes.joinToString("") { "%02x".format(it) }

                val verifyResult = apiService.verifyLoginChallenge(
                    com.nexa.app.data.remote.dto.LoginVerifyRequestDto(
                        challengeId = challengeId,
                        challenge = challengeHex,
                        nxId = response.nxId ?: "",
                        deviceId = deviceId,
                        signature = signatureHex
                    )
                ).getOrThrow()

                finalResponse = response.copy(
                    status = "LOGIN_SUCCESS",
                    sessionAuthToken = verifyResult.sessionAuthToken,
                    nxId = verifyResult.nxId,
                    prefillName = verifyResult.user?.name ?: response.prefillName,
                    phoneNumber = verifyResult.user?.phone ?: response.phoneNumber,
                    prefillAvatar = verifyResult.user?.avatarUrl ?: response.prefillAvatar
                )
            }

            if (finalResponse.status == "LOGIN_SUCCESS" && !finalResponse.sessionAuthToken.isNullOrBlank() && !finalResponse.nxId.isNullOrBlank()) {
                // Instantly logged in on same physical device with verified hardware Keystore signature
                secureStorage.saveAuthToken(finalResponse.sessionAuthToken)
                secureStorage.saveActiveNxId(finalResponse.nxId)
                if (!finalResponse.prefillAvatar.isNullOrBlank()) {
                    secureStorage.saveAvatarUrl(finalResponse.prefillAvatar)
                }

                val userEntity = UserEntity(
                    nxId = finalResponse.nxId,
                    fullName = finalResponse.fullName ?: finalResponse.prefillName ?: "NEXA User",
                    phoneNumber = finalResponse.phoneNumber ?: "",
                    email = finalResponse.email,
                    avatarUrl = finalResponse.prefillAvatar,
                    age = null,
                    gender = null,
                    bio = null,
                    publicKeyHex = keys.publicKeyHex,
                    isVerified = true,
                    createdAt = System.currentTimeMillis()
                )
                userDao.deleteDemoProfile()
                userDao.saveUserProfile(userEntity)
            } else if ((finalResponse.status == "EXISTING_USER" || finalResponse.status == "REQUIRE_SIM_VERIFICATION") && !finalResponse.nxId.isNullOrBlank()) {
                // Immediately pre-hydrate existing user profile in encrypted SQLCipher/Room database for Account Recovery
                secureStorage.saveActiveNxId(finalResponse.nxId)
                if (!finalResponse.prefillAvatar.isNullOrBlank()) {
                    secureStorage.saveAvatarUrl(finalResponse.prefillAvatar)
                }

                val userEntity = UserEntity(
                    nxId = finalResponse.nxId,
                    fullName = finalResponse.fullName ?: finalResponse.prefillName ?: "NEXA User",
                    phoneNumber = finalResponse.phoneNumber ?: "",
                    email = finalResponse.email,
                    avatarUrl = finalResponse.prefillAvatar,
                    age = null,
                    gender = null,
                    bio = null,
                    publicKeyHex = keys.publicKeyHex,
                    isVerified = false,
                    createdAt = System.currentTimeMillis()
                )
                userDao.deleteDemoProfile()
                userDao.saveUserProfile(userEntity)
            }

            Result.success(finalResponse)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun requestAndVerifyLoginChallenge(
        nxId: String,
        deviceId: String
    ): Result<com.nexa.app.data.remote.dto.LoginVerifyResponseDto> = withContext(Dispatchers.IO) {
        try {
            val challengeResp = apiService.requestLoginChallenge(
                com.nexa.app.data.remote.dto.LoginChallengeRequestDto(
                    nxId = nxId,
                    deviceId = deviceId
                )
            ).getOrThrow()

            val challengeBytes = challengeResp.challenge.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            val hardwareSecurity = com.nexa.app.core.keystore.NexaHardwareSecurity(appContext)
            recordHardwareSecurityLevel(hardwareSecurity)
            val signatureBytes = hardwareSecurity.signChallenge(challengeBytes)
            val signatureHex = signatureBytes.joinToString("") { "%02x".format(it) }

            val verifyResp = apiService.verifyLoginChallenge(
                com.nexa.app.data.remote.dto.LoginVerifyRequestDto(
                    challengeId = challengeResp.challengeId,
                    challenge = challengeResp.challenge,
                    nxId = nxId,
                    deviceId = deviceId,
                    signature = signatureHex
                )
            ).getOrThrow()

            secureStorage.saveAuthToken(verifyResp.sessionAuthToken)
            secureStorage.saveActiveNxId(verifyResp.nxId)

            val keys = keystoreManager.getOrCreateIdentityKeyPair(secureStorage)
            val userEntity = UserEntity(
                nxId = verifyResp.nxId,
                fullName = verifyResp.user?.name ?: "NEXA User",
                phoneNumber = verifyResp.user?.phone ?: "",
                age = null,
                gender = null,
                bio = null,
                publicKeyHex = keys.publicKeyHex,
                isVerified = true,
                createdAt = System.currentTimeMillis()
            )
            userDao.saveUserProfile(userEntity)

            Result.success(verifyResp)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun initiateReverseVerify(
        phone: String,
        name: String,
        avatarUrl: String?,
        gender: String?,
        age: Int?,
        bio: String?,
        googleUid: String,
        googleAuthToken: String?,
        isReverify: Boolean,
        email: String?
    ): Result<InitiateReverseVerifyResponseDto> = withContext(Dispatchers.IO) {
        try {
            val keys = keystoreManager.getOrCreateIdentityKeyPair(secureStorage)
            val deviceId = secureStorage.getOrCreateDeviceId()
            val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim()

            val pendingDob = getPendingOnboardingDob()
            val resolvedAge = pendingDob?.let {
                com.nexa.app.core.identity.BirthdayAgeCalculator.calculateExactAgeFromIso(it)
            } ?: age

            val req = InitiateReverseVerifyRequestDto(
                googleUid = googleUid,
                googleAuthToken = googleAuthToken,
                email = email,
                phoneNumber = phone,
                name = name,
                avatarUrl = avatarUrl,
                gender = gender,
                age = resolvedAge,
                dateOfBirth = pendingDob,
                bio = bio,
                publicKeyHex = keys.publicKeyHex,
                deviceId = deviceId,
                deviceName = deviceName,
                isReverify = isReverify
            )

            apiService.initiateReverseVerify(req)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun pollVerificationStatus(nonce: String): Result<VerificationStatusDto> = withContext(Dispatchers.IO) {
        apiService.getVerificationStatus(nonce)
    }

    override suspend fun saveVerifiedSession(
        nxId: String,
        sessionToken: String,
        name: String,
        phone: String,
        avatarUrl: String?,
        age: Int?,
        gender: String?,
        bio: String?,
        email: String?
    ): Result<UserProfile> = withContext(Dispatchers.IO) {
        try {
            val keys = keystoreManager.getOrCreateIdentityKeyPair(secureStorage)

            secureStorage.saveAuthToken(sessionToken)
            secureStorage.saveActiveNxId(nxId)
            if (!avatarUrl.isNullOrBlank()) {
                secureStorage.saveAvatarUrl(avatarUrl)
            }

            val existingLocal = runCatching { userDao.getProfileByNxId(nxId) ?: userDao.getLocalProfile() }.getOrNull()
            val resolvedDob = getPendingOnboardingDob() ?: existingLocal?.dateOfBirth
            val today = java.time.LocalDate.now(java.time.ZoneId.systemDefault())
            val resolvedAge = resolvedDob?.let {
                com.nexa.app.core.identity.BirthdayAgeCalculator.calculateExactAgeFromIso(it, asOfDate = today)
            } ?: age ?: existingLocal?.age
            val resolvedYear = if (resolvedAge != null && resolvedAge > 0) {
                today.year
            } else {
                existingLocal?.lastAgeUpdatedYear ?: 0
            }

            val userEntity = UserEntity(
                nxId = nxId,
                fullName = name,
                phoneNumber = phone,
                email = email,
                avatarUrl = avatarUrl,
                age = resolvedAge,
                gender = gender,
                bio = bio,
                publicKeyHex = keys.publicKeyHex,
                isVerified = true,
                createdAt = System.currentTimeMillis(),
                dateOfBirth = resolvedDob,
                lastAgeUpdatedYear = resolvedYear
            )
            userDao.deleteDemoProfile()
            userDao.saveUserProfile(userEntity)
            setPendingOnboardingDob(null)

            Result.success(userEntity.toDomain(avatarUrl))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun getTruecallerNonce(): Result<String> = withContext(Dispatchers.IO) {
        apiService.getTruecallerNonce()
    }

    override suspend fun verifyWithFirebase(
        idToken: String,
        googleAuthToken: String?,
        email: String?,
        name: String?,
        avatarUrl: String?,
        gender: String?,
        age: Int?,
        bio: String?,
        isReverify: Boolean
    ): Result<UserProfile> = withContext(Dispatchers.IO) {
        try {
            val keys = keystoreManager.getOrCreateIdentityKeyPair(secureStorage)
            val dhKeys = keystoreManager.getOrCreateDhIdentityKeyPair(secureStorage)
            val deviceId = secureStorage.getOrCreateDeviceId()
            val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim()

            val pendingDob = getPendingOnboardingDob()
            val resolvedAge = pendingDob?.let {
                com.nexa.app.core.identity.BirthdayAgeCalculator.calculateExactAgeFromIso(it)
            } ?: age

            val req = com.nexa.app.data.remote.dto.FirebaseVerifyRequestDto(
                firebaseIdToken = idToken,
                googleAuthToken = googleAuthToken,
                email = email,
                name = name,
                avatarUrl = avatarUrl,
                gender = gender,
                age = resolvedAge,
                dateOfBirth = pendingDob,
                bio = bio,
                publicKeyHex = keys.publicKeyHex,
                dhPublicKeyHex = dhKeys.publicKeyHex,
                deviceId = deviceId,
                deviceName = deviceName,
                isReverify = isReverify
            )

            val resp = apiService.verifyFirebase(req).getOrThrow()
            val sessionToken = resp.sessionAuthToken ?: resp.sessionToken
                ?: return@withContext Result.failure(IllegalStateException("No session token returned"))

            saveVerifiedSession(
                nxId = resp.nxId,
                sessionToken = sessionToken,
                name = resp.name ?: name ?: "NEXA User",
                phone = resp.phone ?: "",
                avatarUrl = resp.avatarUrl ?: avatarUrl,
                age = age,
                gender = gender,
                bio = bio,
                email = resp.email ?: email
            )
        } catch (e: Exception) {
            Log.e("AuthRepositoryImpl", "Firebase verification failed: ${e.message}", e)
            Result.failure(e)
        }
    }

    override suspend fun verifyWithTruecaller(
        payload: String?,
        signature: String?,
        requestNonce: String?,
        accessToken: String?,
        authorizationCode: String?,
        codeVerifier: String?,
        googleAuthToken: String?,
        email: String?,
        name: String?,
        avatarUrl: String?,
        gender: String?,
        age: Int?,
        bio: String?,
        isReverify: Boolean
    ): Result<UserProfile> = withContext(Dispatchers.IO) {
        try {
            val keys = keystoreManager.getOrCreateIdentityKeyPair(secureStorage)
            val dhKeys = keystoreManager.getOrCreateDhIdentityKeyPair(secureStorage)
            val deviceId = secureStorage.getOrCreateDeviceId()
            val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim()

            val pendingDob = getPendingOnboardingDob()
            val resolvedAge = pendingDob?.let {
                com.nexa.app.core.identity.BirthdayAgeCalculator.calculateExactAgeFromIso(it)
            } ?: age

            val req = com.nexa.app.data.remote.dto.TruecallerVerifyRequestDto(
                payload = payload,
                signature = signature,
                requestNonce = requestNonce,
                accessToken = accessToken,
                authorizationCode = authorizationCode,
                codeVerifier = codeVerifier,
                googleAuthToken = googleAuthToken,
                email = email,
                name = name,
                avatarUrl = avatarUrl,
                gender = gender,
                age = resolvedAge,
                dateOfBirth = pendingDob,
                bio = bio,
                publicKeyHex = keys.publicKeyHex,
                dhPublicKeyHex = dhKeys.publicKeyHex,
                deviceId = deviceId,
                deviceName = deviceName,
                isReverify = isReverify
            )

            val resp = apiService.verifyTruecaller(req).getOrThrow()
            val sessionToken = resp.sessionAuthToken ?: resp.sessionToken
                ?: return@withContext Result.failure(IllegalStateException("No session token returned"))

            saveVerifiedSession(
                nxId = resp.nxId,
                sessionToken = sessionToken,
                name = resp.name ?: name ?: "NEXA User",
                phone = resp.phone ?: "",
                avatarUrl = resp.avatarUrl ?: avatarUrl,
                age = age,
                gender = gender,
                bio = bio,
                email = resp.email ?: email
            )
        } catch (e: Exception) {
            Log.e("AuthRepositoryImpl", "Truecaller verification failed: ${e.message}", e)
            Result.failure(e)
        }
    }

    override suspend fun fetchRemoteProfile(): Result<UserProfile> = withContext(Dispatchers.IO) {
        try {
            val token = secureStorage.getAuthToken()
                ?: return@withContext Result.failure(IllegalStateException("No active authentication token"))
            val remoteDto = apiService.fetchProfile(token).getOrThrow()

            secureStorage.saveActiveNxId(remoteDto.nxId)
            if (!remoteDto.avatarUrl.isNullOrBlank()) {
                secureStorage.saveAvatarUrl(remoteDto.avatarUrl)
            }

            val keys = keystoreManager.getOrCreateIdentityKeyPair(secureStorage)
            val existingLocal = runCatching { userDao.getProfileByNxId(remoteDto.nxId) ?: userDao.getLocalProfile() }.getOrNull()
            val resolvedDob = remoteDto.dateOfBirth ?: existingLocal?.dateOfBirth
            val today = java.time.LocalDate.now(java.time.ZoneId.systemDefault())
            val dobComputedAge = resolvedDob?.let {
                com.nexa.app.core.identity.BirthdayAgeCalculator.calculateExactAgeFromIso(it, asOfDate = today)
            }
            val resolvedAge = maxOf(
                dobComputedAge ?: 0,
                remoteDto.age ?: 0,
                existingLocal?.age ?: 0
            ).takeIf { it > 0 }
            val resolvedYear = maxOf(
                remoteDto.lastAgeUpdatedYear,
                existingLocal?.lastAgeUpdatedYear ?: 0,
                if (dobComputedAge != null) today.year else 0
            )
            val userEntity = UserEntity(
                nxId = remoteDto.nxId,
                fullName = remoteDto.profileName ?: "NEXA User",
                phoneNumber = remoteDto.phoneNumber ?: "",
                email = remoteDto.email,
                avatarUrl = remoteDto.avatarUrl,
                age = resolvedAge,
                gender = remoteDto.gender,
                bio = remoteDto.bio,
                publicKeyHex = remoteDto.publicKeyHex ?: keys.publicKeyHex,
                isVerified = remoteDto.phoneVerified,
                createdAt = if (remoteDto.createdAt > 0) remoteDto.createdAt else System.currentTimeMillis(),
                dateOfBirth = resolvedDob,
                lastAgeUpdatedYear = resolvedYear
            )
            userDao.deleteDemoProfile()
            userDao.saveUserProfile(userEntity)
            Result.success(userEntity.toDomain(remoteDto.avatarUrl))
        } catch (e: Exception) {
            Log.w("AuthRepositoryImpl", "Failed to sync remote profile: ${e.message}")
            val local = userDao.getLocalProfile()
            if (local != null) {
                Result.success(local.toDomain(secureStorage.getAvatarUrl()))
            } else {
                Result.failure(e)
            }
        }
    }

    override suspend fun updateRemoteProfile(
        name: String?,
        bio: String?,
        gender: String?,
        age: Int?,
        avatarUrl: String?
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val token = secureStorage.getAuthToken()
                ?: return@withContext Result.failure(IllegalStateException("No active authentication token"))

            // 1. Update on remote backend
            apiService.updateProfile(
                sessionToken = token,
                name = name,
                bio = bio,
                gender = gender,
                age = age,
                avatarUrl = avatarUrl
            ).getOrThrow()

            // 2. Update local DB
            val local = userDao.getLocalProfile()
            if (local != null) {
                val updated = local.copy(
                    fullName = name ?: local.fullName,
                    bio = bio ?: local.bio,
                    gender = gender ?: local.gender,
                    age = age ?: local.age,
                    avatarUrl = avatarUrl ?: local.avatarUrl
                )
                userDao.saveUserProfile(updated)
            }
            if (!avatarUrl.isNullOrBlank()) {
                secureStorage.saveAvatarUrl(avatarUrl)
            }
            Result.success(true)
        } catch (e: Exception) {
            Log.e("AuthRepositoryImpl", "Failed to update profile: ${e.message}", e)
            Result.failure(e)
        }
    }

    override suspend fun resolveUser(target: String): Result<UserResolveDto> = withContext(Dispatchers.IO) {
        apiService.resolveUser(target, secureStorage.getAuthToken())
    }

    override suspend fun sendVerificationOtp(
        phone: String,
        googleAuthToken: String?
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val response = apiService.requestOtp(
                RegisterInitRequest(
                    googleAuthToken = googleAuthToken,
                    phoneNumber = phone
                )
            ).getOrThrow()
            Result.success(response.otpSent)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun verifyOtpAndRegister(
        phone: String,
        otp: String,
        name: String,
        age: Int?,
        gender: String?,
        bio: String?
    ): Result<UserProfile> = withContext(Dispatchers.IO) {
        try {
            val identityKeys = keystoreManager.getOrCreateIdentityKeyPair(secureStorage)
            val dhKeys = keystoreManager.getOrCreateDhIdentityKeyPair(secureStorage)
            val pendingDob = getPendingOnboardingDob()
            val today = java.time.LocalDate.now(java.time.ZoneId.systemDefault())
            val resolvedAge = pendingDob?.let {
                com.nexa.app.core.identity.BirthdayAgeCalculator.calculateExactAgeFromIso(it, asOfDate = today)
            } ?: age

            val response = apiService.verifyOtpAndRegister(
                VerifyOtpRequest(
                    phoneNumber = phone,
                    otpCode = otp,
                    publicKeyHex = identityKeys.publicKeyHex,
                    profileName = name,
                    age = resolvedAge,
                    dateOfBirth = pendingDob,
                    gender = gender,
                    bio = bio,
                    dhPublicKeyHex = dhKeys.publicKeyHex
                )
            ).getOrThrow()

            // The server is authoritative for device identity. Persist its device id
            // before other state so same-device login detection works next time.
            response.deviceId?.let { secureStorage.saveDeviceId(it) }

            val userEntity = UserEntity(
                nxId = response.nxId,
                fullName = name,
                phoneNumber = phone,
                age = resolvedAge,
                gender = gender,
                bio = bio,
                publicKeyHex = identityKeys.publicKeyHex,
                isVerified = true,
                createdAt = response.registeredTimestamp,
                dateOfBirth = pendingDob,
                lastAgeUpdatedYear = if (resolvedAge != null && resolvedAge > 0) today.year else 0
            )
            userDao.deleteDemoProfile()
            userDao.saveUserProfile(userEntity)
            setPendingOnboardingDob(null)

            secureStorage.saveAuthToken(response.sessionAuthToken)
            secureStorage.saveActiveNxId(response.nxId)

            Result.success(userEntity.toDomain())
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun getDevices(): Result<List<com.nexa.app.data.remote.dto.DeviceInfoDto>> =
        withContext(Dispatchers.IO) {
            val token = secureStorage.getAuthToken()
                ?: return@withContext Result.failure(IllegalStateException("Not signed in"))
            apiService.getDevices(token)
        }

    override suspend fun revokeDevice(deviceId: String): Result<Boolean> = withContext(Dispatchers.IO) {
        val token = secureStorage.getAuthToken()
            ?: return@withContext Result.failure(IllegalStateException("Not signed in"))
        apiService.revokeDevice(token, deviceId)
    }

    override suspend fun clearSession() = withContext(Dispatchers.IO) {
        userDao.clearProfile()
        runCatching {
            secureStorage.savePendingOnboardingDob(null)
            secureStorage.savePendingAgeSyncJson(null)
        }
        // Credentials only: the DB passphrase, device id and identity keys must survive
        // logout so local encrypted chat history remains readable.
        secureStorage.clearSessionCredentials()
    }
}
