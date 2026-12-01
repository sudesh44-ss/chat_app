package com.nexa.app.core.identity

import com.nexa.app.core.security.SecureStorage
import com.nexa.app.data.local.dao.UserDao
import com.nexa.app.domain.model.UserProfile
import com.nexa.app.domain.repository.AuthRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.Month
import java.time.Period
import java.time.Year
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

sealed interface DobValidationResult {
    data class Valid(val exactAgeYears: Int) : DobValidationResult
    data object FutureDate : DobValidationResult
    data class UnderMinimumAge(val computedAge: Int, val minimumAge: Int) : DobValidationResult
    data object InvalidFormat : DobValidationResult
}

data class PendingAgeSyncPayload(
    val nxId: String,
    val age: Int,
    val dateOfBirth: String,
    val updatedYear: Int
)

interface PendingAgeSyncStore {
    fun getPendingSync(): PendingAgeSyncPayload?
    fun savePendingSync(payload: PendingAgeSyncPayload?)
}

class SecurePrefsPendingAgeSyncStore(
    private val secureStorage: SecureStorage
) : PendingAgeSyncStore {
    override fun getPendingSync(): PendingAgeSyncPayload? {
        val raw = runCatching { secureStorage.getPendingAgeSyncJson() }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: return null
        return try {
            val json = JSONObject(raw)
            val nxId = json.optString("nxId", "")
            val age = json.optInt("age", -1)
            val dob = json.optString("dateOfBirth", "")
            val year = json.optInt("updatedYear", 0)
            if (nxId.isBlank() || age < BirthdayAgeCalculator.MIN_ELIGIBLE_AGE || dob.isBlank() || year <= 0) {
                null
            } else {
                PendingAgeSyncPayload(nxId = nxId, age = age, dateOfBirth = dob, updatedYear = year)
            }
        } catch (_: Exception) {
            null
        }
    }

    override fun savePendingSync(payload: PendingAgeSyncPayload?) {
        val json = payload?.let {
            JSONObject().apply {
                put("nxId", it.nxId)
                put("age", it.age)
                put("dateOfBirth", it.dateOfBirth)
                put("updatedYear", it.updatedYear)
            }.toString()
        }
        runCatching { secureStorage.savePendingAgeSyncJson(json) }
    }
}

class InMemoryPendingAgeSyncStore : PendingAgeSyncStore {
    private var payload: PendingAgeSyncPayload? = null
    override fun getPendingSync(): PendingAgeSyncPayload? = payload
    override fun savePendingSync(payload: PendingAgeSyncPayload?) {
        this.payload = payload
    }
}

/**
 * Timezone-aware ISO-8601 Date of Birth (`YYYY-MM-DD`) validator and exact age calculator.
 * Safely handles `29 February` leap-year birthdays in non-leap years without throwing [java.time.DateTimeException].
 */
object BirthdayAgeCalculator {
    const val MIN_ELIGIBLE_AGE = 13

    private val isoFormatter: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE

    fun parseDobIso(dobIso: String?): LocalDate? {
        val clean = dobIso?.trim().orEmpty()
        if (clean.isEmpty()) return null
        return runCatching { LocalDate.parse(clean, isoFormatter) }.getOrNull()
    }

    fun formatDobIso(date: LocalDate): String = date.format(isoFormatter)

    fun formatDobDisplay(date: LocalDate, locale: Locale = Locale.ENGLISH): String {
        return date.format(DateTimeFormatter.ofPattern("dd MMMM yyyy", locale))
    }

    fun utcMillisToLocalDate(millis: Long): LocalDate {
        return Instant.ofEpochMilli(millis).atZone(ZoneId.of("UTC")).toLocalDate()
    }

    fun localDateToUtcMillis(date: LocalDate): Long {
        return date.atStartOfDay(ZoneId.of("UTC")).toInstant().toEpochMilli()
    }

    /**
     * Resolves the calendar anniversary date in [year], mapping 29 Feb to 28 Feb in non-leap years
     * so birthday checks never throw [java.time.DateTimeException].
     */
    fun safeBirthdayInYear(dob: LocalDate, year: Int): LocalDate {
        return if (dob.month == Month.FEBRUARY && dob.dayOfMonth == 29 && !Year.isLeap(year.toLong())) {
            LocalDate.of(year, Month.FEBRUARY, 28)
        } else {
            LocalDate.of(year, dob.month, dob.dayOfMonth)
        }
    }

    fun calculateExactAge(
        dob: LocalDate,
        asOfDate: LocalDate = LocalDate.now(ZoneId.systemDefault())
    ): Int {
        if (dob.isAfter(asOfDate)) return -1
        return Period.between(dob, asOfDate).years
    }

    fun calculateExactAgeFromIso(
        dobIso: String?,
        zoneId: ZoneId = ZoneId.systemDefault(),
        asOfDate: LocalDate = LocalDate.now(zoneId)
    ): Int? {
        val dob = parseDobIso(dobIso) ?: return null
        val years = calculateExactAge(dob, asOfDate)
        return years.takeIf { it >= 0 }
    }

    fun validateDateOfBirth(
        dob: LocalDate,
        asOfDate: LocalDate = LocalDate.now(ZoneId.systemDefault()),
        minimumAge: Int = MIN_ELIGIBLE_AGE
    ): DobValidationResult {
        if (dob.isAfter(asOfDate)) {
            return DobValidationResult.FutureDate
        }
        val exactAge = Period.between(dob, asOfDate).years
        return if (exactAge < minimumAge) {
            DobValidationResult.UnderMinimumAge(exactAge, minimumAge)
        } else {
            DobValidationResult.Valid(exactAge)
        }
    }

    fun isBirthdayToday(
        dob: LocalDate,
        today: LocalDate = LocalDate.now(ZoneId.systemDefault())
    ): Boolean {
        val anniversaryThisYear = safeBirthdayInYear(dob, today.year)
        return today == anniversaryThisYear
    }
}

sealed interface AgeSyncOutcome {
    data object NoActiveProfileOrDob : AgeSyncOutcome
    data class UpToDate(val currentAge: Int, val backendSynced: Boolean) : AgeSyncOutcome
    data class Incremented(
        val nxId: String,
        val previousAge: Int?,
        val newAge: Int,
        val updatedYear: Int,
        val backendSynced: Boolean
    ) : AgeSyncOutcome
}

/**
 * Automatically verifies the signed-in user's exact age against their stored ISO-8601 `date_of_birth`.
 * Whenever a birthday has arrived (or elapsed while offline), increments stored age atomically in Room,
 * updates `last_age_updated_year`, and syncs to the Go backend (with persistent offline retry).
 */
class BirthdayAgeSyncManager(
    private val userDao: UserDao,
    private val authRepository: AuthRepository,
    private val pendingSyncStore: PendingAgeSyncStore? = null,
    private val todayProvider: () -> LocalDate = { LocalDate.now(ZoneId.systemDefault()) }
) {

    suspend fun verifyAndSyncAgeIfBirthday(forceRetryPending: Boolean = true): AgeSyncOutcome =
        withContext(Dispatchers.IO) {
            val activeUser = userDao.getLocalProfile()
                ?: return@withContext AgeSyncOutcome.NoActiveProfileOrDob
            if (activeUser.nxId == "NX-DEV-USER") {
                return@withContext AgeSyncOutcome.NoActiveProfileOrDob
            }

            val dobIso = activeUser.dateOfBirth?.takeIf { it.isNotBlank() }
                ?: return@withContext AgeSyncOutcome.NoActiveProfileOrDob
            val dob = BirthdayAgeCalculator.parseDobIso(dobIso)
                ?: return@withContext AgeSyncOutcome.NoActiveProfileOrDob

            val today = todayProvider()
            val exactAge = BirthdayAgeCalculator.calculateExactAge(dob, today)
            if (exactAge < BirthdayAgeCalculator.MIN_ELIGIBLE_AGE) {
                return@withContext AgeSyncOutcome.NoActiveProfileOrDob
            }

            val currentYear = today.year
            val storedAge = activeUser.age ?: -1

            // Idempotent increment guard: only increment when exactAge strictly exceeds storedAge
            if (exactAge > storedAge) {
                userDao.updateUserAge(activeUser.nxId, exactAge, currentYear)

                val payload = PendingAgeSyncPayload(
                    nxId = activeUser.nxId,
                    age = exactAge,
                    dateOfBirth = dobIso,
                    updatedYear = currentYear
                )
                pendingSyncStore?.savePendingSync(payload)

                val remoteSuccess = runCatching {
                    authRepository.syncAgeUpdate(
                        nxId = activeUser.nxId,
                        age = exactAge,
                        dateOfBirth = dobIso,
                        updatedYear = currentYear
                    ).isSuccess
                }.getOrDefault(false)

                if (remoteSuccess) {
                    pendingSyncStore?.savePendingSync(null)
                }

                return@withContext AgeSyncOutcome.Incremented(
                    nxId = activeUser.nxId,
                    previousAge = activeUser.age,
                    newAge = exactAge,
                    updatedYear = currentYear,
                    backendSynced = remoteSuccess
                )
            }

            // Already up to date locally; flush any queued offline backend age sync if present
            var pendingFlushed = true
            if (forceRetryPending) {
                val pending = pendingSyncStore?.getPendingSync()
                if (pending != null && pending.nxId == activeUser.nxId) {
                    val synced = runCatching {
                        authRepository.syncAgeUpdate(
                            nxId = pending.nxId,
                            age = pending.age,
                            dateOfBirth = pending.dateOfBirth,
                            updatedYear = pending.updatedYear
                        ).isSuccess
                    }.getOrDefault(false)
                    if (synced) {
                        pendingSyncStore.savePendingSync(null)
                    } else {
                        pendingFlushed = false
                    }
                }
            }

            AgeSyncOutcome.UpToDate(
                currentAge = storedAge,
                backendSynced = pendingFlushed
            )
        }
}
