package com.nexa.app.data.worker

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.nexa.app.NexaApplication
import com.nexa.app.R
import com.nexa.app.core.group.events.EventRsvp
import com.nexa.app.core.group.events.GroupEvent
import com.nexa.app.core.group.events.GroupEventRules
import java.util.concurrent.TimeUnit

/**
 * Fires 30 minutes before a group event for members who answered Going or Maybe.
 * Re-checks the stored RSVP at execution time, so changing the answer cancels the reminder.
 */
class GroupEventReminderWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val groupId = inputData.getString(KEY_GROUP_ID) ?: return Result.failure()
        val eventId = inputData.getString(KEY_EVENT_ID) ?: return Result.failure()
        val app = applicationContext as? NexaApplication ?: return Result.retry()

        val eventWithRsvps = runCatching {
            app.groupEventStore.events(groupId).firstOrNull { it.event.eventId == eventId }
        }.getOrNull() ?: return Result.success()

        val myNxId = runCatching { app.secureStorage.getActiveNxId() }.getOrNull().orEmpty()
        val rsvp = eventWithRsvps.rsvpBy(myNxId) ?: return Result.success()
        if (!GroupEventRules.shouldNotify(rsvp, eventWithRsvps.event.startsAtEpochMs, System.currentTimeMillis())) {
            return Result.success()
        }

        runCatching { showNotification(eventWithRsvps.event) }
            .onFailure { Log.w(TAG, "Unable to show group event reminder", it) }
        return Result.success()
    }

    private fun showNotification(event: GroupEvent) {
        val context = applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Group events",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply { description = "Reminders for group events you joined" }
            )
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_nexa_clock_fading)
            .setContentTitle("Starting in 30 min: ${event.title}")
            .setContentText(event.locationOrLink.ifBlank { event.description }.take(120))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()

        NotificationManagerCompat.from(context).notify(event.eventId.hashCode(), notification)
    }

    companion object {
        private const val TAG = "GroupEventReminder"
        const val CHANNEL_ID = "nexa_group_events"
        const val KEY_GROUP_ID = "group_id"
        const val KEY_EVENT_ID = "event_id"

        fun workName(eventId: String): String = "group_event_reminder_$eventId"

        /** Cancels any older reminder and enqueues one only for Going/Maybe answers. */
        fun schedule(context: Context, event: GroupEvent, rsvp: EventRsvp?) {
            val workManager = WorkManager.getInstance(context)
            val name = workName(event.eventId)
            workManager.cancelUniqueWork(name)

            val now = System.currentTimeMillis()
            if (!GroupEventRules.shouldScheduleReminder(rsvp, event.startsAtEpochMs, now)) return

            val delayMs = (GroupEventRules.reminderAtMs(event.startsAtEpochMs) - now).coerceAtLeast(0L)
            val request = OneTimeWorkRequestBuilder<GroupEventReminderWorker>()
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .setInputData(
                    workDataOf(
                        KEY_GROUP_ID to event.groupId,
                        KEY_EVENT_ID to event.eventId
                    )
                )
                .build()
            workManager.enqueueUniqueWork(name, ExistingWorkPolicy.REPLACE, request)
        }
    }
}
