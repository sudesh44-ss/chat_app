package com.nexa.app

import com.nexa.app.core.identity.AgeSyncOutcome
import com.nexa.app.core.identity.BirthdayAgeCalculator
import com.nexa.app.core.identity.BirthdayAgeSyncManager
import com.nexa.app.core.identity.DobValidationResult
import com.nexa.app.core.identity.InMemoryPendingAgeSyncStore
import com.nexa.app.data.local.dao.UserDao
import com.nexa.app.data.local.entity.UserEntity
import com.nexa.app.data.remote.dto.GoogleAuthResponse
import com.nexa.app.data.remote.dto.InitiateReverseVerifyResponseDto
import com.nexa.app.data.remote.dto.LoginVerifyResponseDto
import com.nexa.app.data.remote.dto.UserResolveDto
import com.nexa.app.data.remote.dto.VerificationStatusDto
import com.nexa.app.domain.model.UserProfile
import com.nexa.app.domain.repository.AuthRepository
import com.nexa.app.presentation.setup.ProfileSetupUiEvent
import com.nexa.app.presentation.setup.SetupViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDate

@OptIn(ExperimentalCoroutinesApi::class)
class BirthdayAgeAutoIncrementUnitTests {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class InMemoryBirthdayUserDao(initial: UserEntity? = null) : UserDao {
        private val profileFlow = MutableStateFlow(initial)
        var current: UserEntity?
            get() = profileFlow.value
            set(value) {
                profileFlow.value = value
            }

        override suspend fun saveUserProfile(user: UserEntity): Long {
            profileFlow.value = user
            return 1L
        }

        override fun getProfileByNxIdFlow(nxId: String): Flow<UserEntity?> =
            profileFlow.map { if (it?.nxId == nxId) it else null }

        override suspend fun getProfileByNxId(nxId: String): UserEntity? =
            profileFlow.value?.takeIf { it.nxId == nxId }

        override suspend fun getLocalProfile(): UserEntity? = profileFlow.value
        override fun getActiveUserFlow(): Flow<UserEntity?> = profileFlow
        override suspend fun getActiveNxId(): String? = profileFlow.value?.nxId
        override suspend fun countVerifiedUsers(): Int = if (profileFlow.value?.isVerified == true) 1 else 0
        override suspend fun updateFullName(nxId: String, fullName: String): Int = 1
        override suspend fun updatePhoneNumber(nxId: String, phoneNumber: String): Int = 1
        override suspend fun deleteDemoProfile(): Int = 0
        override suspend fun deleteProfileByNxId(nxId: String): Int = 1
        override suspend fun clearProfile(): Int {
            profileFlow.value = null
            return 1
        }
    }

    private class FakeBirthdayAuthRepository : AuthRepository {
        var pendingDob: String? = null
        var failSyncNextCall = false
        val syncedUpdates = mutableListOf<Triple<String, Int, Int>>()

        override fun setPendingOnboardingDob(dobIso: String?) {
            pendingDob = dobIso
        }

        override fun getPendingOnboardingDob(): String? = pendingDob

        override suspend fun syncAgeUpdate(
            nxId: String,
            age: Int,
            dateOfBirth: String?,
            updatedYear: Int
        ): Result<Unit> {
            if (failSyncNextCall) {
                return Result.failure(IllegalStateException("Device offline"))
            }
            syncedUpdates.add(Triple(nxId, age, updatedYear))
            return Result.success(Unit)
        }

        override suspend fun isLoggedIn(): Boolean = true
        override suspend fun getActiveNxId(): String? = "NX-BDAY01"
        override fun getActiveProfile(): Flow<UserProfile?> = flowOf(null)
        override suspend fun loginWithGoogle(idToken: String): Result<GoogleAuthResponse> = Result.failure(UnsupportedOperationException())
        override suspend fun requestAndVerifyLoginChallenge(nxId: String, deviceId: String): Result<LoginVerifyResponseDto> = Result.failure(UnsupportedOperationException())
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
        ): Result<InitiateReverseVerifyResponseDto> = Result.failure(UnsupportedOperationException())
        override suspend fun pollVerificationStatus(nonce: String): Result<VerificationStatusDto> = Result.failure(UnsupportedOperationException())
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
        ): Result<UserProfile> = Result.failure(UnsupportedOperationException())
        override suspend fun fetchRemoteProfile(): Result<UserProfile> = Result.failure(UnsupportedOperationException())
        override suspend fun updateRemoteProfile(name: String?, bio: String?, gender: String?, age: Int?, avatarUrl: String?): Result<Boolean> = Result.success(true)
        override suspend fun resolveUser(target: String): Result<UserResolveDto> = Result.failure(UnsupportedOperationException())
        override suspend fun sendVerificationOtp(phone: String, googleAuthToken: String?): Result<Boolean> = Result.success(true)
        override suspend fun verifyOtpAndRegister(phone: String, otp: String, name: String, age: Int?, gender: String?, bio: String?): Result<UserProfile> = Result.failure(UnsupportedOperationException())
        override suspend fun clearSession() {}
    }

    @Test
    fun onboardingDobValidationComputesExactAgeAndRejectsFutureOrUnderageDates() {
        val today = LocalDate.of(2026, 11, 29)

        // Future date rejected
        val futureDob = today.plusDays(3)
        assertEquals(DobValidationResult.FutureDate, BirthdayAgeCalculator.validateDateOfBirth(futureDob, today))

        // Under-13 rejected
        val youngDob = LocalDate.of(2016, 5, 10)
        val youngResult = BirthdayAgeCalculator.validateDateOfBirth(youngDob, today)
        assertTrue(youngResult is DobValidationResult.UnderMinimumAge)

        // SetupViewModel integration with valid DOB vs invalid DOB
        val repo = FakeBirthdayAuthRepository()
        val setupVm = SetupViewModel(repo)
        setupVm.onEvent(ProfileSetupUiEvent.OnNameChanged("Sudesh"))
        setupVm.onEvent(ProfileSetupUiEvent.OnPhoneChanged("+919876543210"))

        setupVm.onEvent(ProfileSetupUiEvent.OnDateOfBirthSelected(LocalDate.now().minusYears(10)))
        assertFalse(setupVm.uiState.value.isDateOfBirthValid)
        assertFalse(setupVm.uiState.value.isFormValid)
        assertNull(repo.pendingDob)

        val validDob = LocalDate.now().minusYears(22).minusDays(1)
        setupVm.onEvent(ProfileSetupUiEvent.OnDateOfBirthSelected(validDob))
        assertTrue(setupVm.uiState.value.isDateOfBirthValid)
        assertTrue(setupVm.uiState.value.isFormValid)
        assertEquals("22", setupVm.uiState.value.age)
        assertEquals(BirthdayAgeCalculator.formatDobIso(validDob), repo.pendingDob)
    }

    @Test
    fun birthdayRolloverIncrementsAgeOnceAndIsIdempotent() = runTest {
        val dobIso = "2002-11-30"
        val userDao = InMemoryBirthdayUserDao(
            UserEntity(
                nxId = "NX-BDAY01",
                fullName = "Aarav",
                phoneNumber = "+919876543210",
                age = 23,
                gender = "Male",
                bio = null,
                publicKeyHex = "pk",
                isVerified = true,
                dateOfBirth = dobIso,
                lastAgeUpdatedYear = 2025
            )
        )
        val authRepo = FakeBirthdayAuthRepository()
        val pendingStore = InMemoryPendingAgeSyncStore()

        var simulatedDate = LocalDate.of(2026, 11, 29) // 1 day before 24th birthday
        val manager = BirthdayAgeSyncManager(
            userDao = userDao,
            authRepository = authRepo,
            pendingSyncStore = pendingStore,
            todayProvider = { simulatedDate }
        )

        // Day before birthday -> stays 23
        val beforeOutcome = manager.verifyAndSyncAgeIfBirthday()
        advanceUntilIdle()
        assertTrue(beforeOutcome is AgeSyncOutcome.UpToDate)
        assertEquals(23, userDao.current?.age)
        assertTrue(authRepo.syncedUpdates.isEmpty())

        // Advance clock to birthday (30 Nov 2026) while initially offline
        simulatedDate = LocalDate.of(2026, 11, 30)
        authRepo.failSyncNextCall = true

        val birthdayOutcome = manager.verifyAndSyncAgeIfBirthday()
        advanceUntilIdle()
        assertTrue(birthdayOutcome is AgeSyncOutcome.Incremented)
        birthdayOutcome as AgeSyncOutcome.Incremented
        assertEquals(24, birthdayOutcome.newAge)
        assertEquals(2026, birthdayOutcome.updatedYear)
        assertFalse(birthdayOutcome.backendSynced)
        assertEquals(24, userDao.current?.age)
        assertEquals(2026, userDao.current?.lastAgeUpdatedYear)

        // Re-running on same day does NOT double increment, and retries queued backend sync when online
        authRepo.failSyncNextCall = false
        val rerunOutcome1 = manager.verifyAndSyncAgeIfBirthday()
        val rerunOutcome2 = manager.verifyAndSyncAgeIfBirthday()
        advanceUntilIdle()

        assertTrue(rerunOutcome1 is AgeSyncOutcome.UpToDate)
        assertTrue((rerunOutcome1 as AgeSyncOutcome.UpToDate).backendSynced)
        assertTrue(rerunOutcome2 is AgeSyncOutcome.UpToDate)
        assertEquals(24, userDao.current?.age)
        assertEquals(listOf(Triple("NX-BDAY01", 24, 2026)), authRepo.syncedUpdates)
        assertNull(pendingStore.getPendingSync())
    }

    @Test
    fun leapYearFeb29BirthdaysIncrementReliablyInNonLeapYears() = runTest {
        val leapDob = LocalDate.of(2000, 2, 29)

        // Safe anniversary helper must never throw DateTimeException in non-leap year 2025
        val anniversary2025 = BirthdayAgeCalculator.safeBirthdayInYear(leapDob, 2025)
        assertEquals(LocalDate.of(2025, 2, 28), anniversary2025)

        val userDao = InMemoryBirthdayUserDao(
            UserEntity(
                nxId = "NX-LEAP29",
                fullName = "Leap User",
                phoneNumber = "+919876543211",
                age = 24,
                gender = null,
                bio = null,
                publicKeyHex = "pk",
                isVerified = true,
                dateOfBirth = "2000-02-29",
                lastAgeUpdatedYear = 2024
            )
        )
        val authRepo = FakeBirthdayAuthRepository()
        var simulatedDate = LocalDate.of(2025, 2, 27)
        val manager = BirthdayAgeSyncManager(
            userDao = userDao,
            authRepository = authRepo,
            todayProvider = { simulatedDate }
        )

        manager.verifyAndSyncAgeIfBirthday()
        assertEquals(24, userDao.current?.age)

        // Once non-leap calendar rolls past Feb 29 (1 Mar 2025), age reliably becomes 25
        simulatedDate = LocalDate.of(2025, 3, 1)
        val outcome = manager.verifyAndSyncAgeIfBirthday()
        assertTrue(outcome is AgeSyncOutcome.Incremented)
        assertEquals(25, userDao.current?.age)
        assertEquals(2025, userDao.current?.lastAgeUpdatedYear)
    }
}
