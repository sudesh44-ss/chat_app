package com.nexa.app.data.worker

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.nexa.app.core.security.QuarantineVaultManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Periodic WorkManager worker that automatically purges failed, declined,
 * or abandoned quarantine artifacts older than 24 hours.
 */
class QuarantineCleanupWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        private const val TAG = "QuarantineCleanupWorker"
        const val WORK_NAME = "nexa_quarantine_cleanup_work"

        fun schedulePeriodicCleanup(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiresBatteryNotLow(true)
                .build()

            val request = PeriodicWorkRequestBuilder<QuarantineCleanupWorker>(24, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
            Log.i(TAG, "Scheduled 24-hour periodic quarantine cleanup work")
        }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val vaultManager = QuarantineVaultManager(applicationContext)
            val purgedCount = vaultManager.purgeExpired()
            Log.i(TAG, "QuarantineCleanupWorker finished. Purged: $purgedCount artifacts")
            Result.success()
        } catch (e: Exception) {
            Log.e(TAG, "Error running quarantine cleanup worker", e)
            Result.retry()
        }
    }
}
