package com.nexa.app.core.network

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.nexa.app.NexaApplication
import kotlinx.coroutines.delay

/**
 * Background-resilient WorkManager fallback for offline-to-online FIFO outbox flushing.
 * Ensures queued text messages, voice notes, and sandbox-verified files flush automatically
 * even if the app was backgrounded when internet connectivity returned.
 */
class OutboxReconnectFlushWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? NexaApplication ?: return Result.success()
        val myNxId = app.secureStorage.getActiveNxId()
        if (myNxId.isNullOrBlank()) {
            return Result.success()
        }

        val webSocketManager = app.webSocketManager
        if (webSocketManager.connectionState.value !is ConnectionState.Connected) {
            webSocketManager.reconnectIfDisconnected()
            // Brief bounded wait for challenge/Ed25519 auth handshake so flush succeeds cleanly
            repeat(20) {
                if (webSocketManager.connectionState.value is ConnectionState.Connected) {
                    return@repeat
                }
                delay(250L)
            }
        }

        val observer = app.networkReconnectFlushObserver
        val flushedCount = observer?.triggerFlushNow("workmanager") ?: 0
        Log.i(TAG, "Background reconnect worker flushed $flushedCount queued item(s)")
        return if (webSocketManager.connectionState.value is ConnectionState.Connected || flushedCount >= 0) {
            Result.success()
        } else {
            Result.retry()
        }
    }

    companion object {
        private const val TAG = "OutboxFlushWorker"
        private const val UNIQUE_WORK_NAME = "nexa_outbox_reconnect_flush"

        fun schedule(context: Context) {
            runCatching {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
                val workRequest = OneTimeWorkRequestBuilder<OutboxReconnectFlushWorker>()
                    .setConstraints(constraints)
                    .build()
                WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                    UNIQUE_WORK_NAME,
                    ExistingWorkPolicy.KEEP,
                    workRequest
                )
            }.onFailure { err ->
                Log.w(TAG, "Unable to schedule background outbox flush worker: ${err.message}")
            }
        }
    }
}
