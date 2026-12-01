package com.nexa.app.data.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.nexa.app.NexaApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Daily background worker verifying the user's exact age against their immutable `date_of_birth`
 * and syncing any birthday `+1` increment (or pending offline age retry) to Room and the Go backend.
 */
class BirthdayAgeSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext as? NexaApplication ?: return@withContext Result.failure()
        return@withContext try {
            app.birthdayAgeSyncManager.verifyAndSyncAgeIfBirthday(forceRetryPending = true)
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        const val WORK_NAME = "nexa_daily_birthday_age_sync"

        fun scheduleDailySync(context: Context) {
            val request = PeriodicWorkRequestBuilder<BirthdayAgeSyncWorker>(24, TimeUnit.HOURS).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
