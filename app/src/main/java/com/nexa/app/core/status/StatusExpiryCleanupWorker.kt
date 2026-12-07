package com.nexa.app.core.status

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.nexa.app.NexaApplication
import com.nexa.app.core.group.GroupStatusManager
import java.util.concurrent.TimeUnit

/**
 * Periodic WorkManager sweeper enforcing the strict 24-hour Status Zero-Permanent-Storage rule:
 * purges expired vault blobs from `filesDir/nexa_status_vault/`, GroupStatusManager memory, and SQLCipher.
 */
class StatusExpiryCleanupWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val now = System.currentTimeMillis()
        val vaultPurged = runCatching { Status24hVaultManager(applicationContext).purgeExpiredVaultFiles(now) }.getOrDefault(0)
        val groupPurged = runCatching { GroupStatusManager.getInstance().purgeExpired(now) }.getOrDefault(0)
        val dbPurged = runCatching {
            val app = applicationContext as? NexaApplication
            app?.statusRepository?.purgeExpiredStatuses() ?: 0
        }.getOrDefault(0)
        Log.i(TAG, "24h Status cleanup purged vault=$vaultPurged group=$groupPurged db=$dbPurged")
        return Result.success()
    }

    companion object {
        private const val TAG = "Status24hPurgeWorker"
        private const val UNIQUE_WORK_NAME = "nexa_status_24h_purge"

        fun schedule(context: Context) {
            runCatching {
                val request = PeriodicWorkRequestBuilder<StatusExpiryCleanupWorker>(6, TimeUnit.HOURS).build()
                WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                    UNIQUE_WORK_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    request
                )
            }
        }
    }
}
