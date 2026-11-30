package com.nexa.app.core.calling

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import com.nexa.app.R
import com.nexa.app.core.notification.NexaNotificationChannelManager
import com.nexa.app.core.notification.NotificationActionReceiver
import com.nexa.app.presentation.calling.CallActivity

/**
 * Manages full-screen locked alerts, heads-up notifications, and ongoing call status bars
 * using AndroidX NotificationCompat.CallStyle.
 */
class CallNotificationManager(private val context: Context) {

    private val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    companion object {
        const val CALL_NOTIFICATION_ID = 2001
        const val ACTION_ANSWER_CALL = "com.nexa.app.ACTION_ANSWER_CALL"
        const val EXTRA_CALL_ID = "extra_call_id"
        const val EXTRA_PEER_NX_ID = "extra_peer_nx_id"
        const val EXTRA_IS_VIDEO = "extra_is_video"
    }

    /**
     * Builds and displays an incoming call alert (Full-Screen Intent when screen off/locked,
     * or High-Priority Heads-Up when unlocked in background).
     */
    fun showIncomingCallNotification(
        callId: String,
        peerNxId: String,
        peerDisplayName: String,
        isVideo: Boolean
    ): Notification {
        val fullScreenIntent = Intent(context, CallActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_CALL_ID, callId)
            putExtra(EXTRA_PEER_NX_ID, peerNxId)
            putExtra(EXTRA_IS_VIDEO, isVideo)
        }
        val fullScreenPendingIntent = PendingIntent.getActivity(
            context,
            callId.hashCode(),
            fullScreenIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // Decline Action PendingIntent
        val declineIntent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_DECLINE_CALL
            putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, CALL_NOTIFICATION_ID)
            putExtra(EXTRA_CALL_ID, callId)
        }
        val declinePendingIntent = PendingIntent.getBroadcast(
            context,
            callId.hashCode() + 1,
            declineIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // Answer Action PendingIntent
        val answerIntent = Intent(context, CallActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_CALL_ID, callId)
            putExtra(EXTRA_PEER_NX_ID, peerNxId)
            putExtra(EXTRA_IS_VIDEO, isVideo)
            putExtra("extra_auto_accept", true)
        }
        val answerPendingIntent = PendingIntent.getActivity(
            context,
            callId.hashCode() + 2,
            answerIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val callerPerson = Person.Builder()
            .setName(peerDisplayName)
            .setKey(peerNxId)
            .setImportant(true)
            .build()

        val callStyle = NotificationCompat.CallStyle.forIncomingCall(
            callerPerson,
            declinePendingIntent,
            answerPendingIntent
        ).setIsVideo(isVideo)

        val builder = NotificationCompat.Builder(context, NexaNotificationChannelManager.CHANNEL_CALLS_INCOMING)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(if (isVideo) "Incoming Video Call" else "Incoming Voice Call")
            .setContentText(peerDisplayName)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setFullScreenIntent(fullScreenPendingIntent, true)
            .setStyle(callStyle)

        val notification = builder.build()
        try {
            notificationManager.notify(CALL_NOTIFICATION_ID, notification)
        } catch (e: SecurityException) {
            // POST_NOTIFICATIONS runtime permission not yet granted
        }
        return notification
    }

    /**
     * Builds and updates the Ongoing Call notification attached to CallForegroundService.
     */
    fun buildOngoingCallNotification(
        callId: String,
        peerNxId: String,
        peerDisplayName: String,
        isVideo: Boolean,
        durationFormatted: String
    ): Notification {
        val returnIntent = Intent(context, CallActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_CALL_ID, callId)
            putExtra(EXTRA_PEER_NX_ID, peerNxId)
            putExtra(EXTRA_IS_VIDEO, isVideo)
        }
        val returnPendingIntent = PendingIntent.getActivity(
            context,
            callId.hashCode(),
            returnIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val hangUpIntent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_DECLINE_CALL
            putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, CALL_NOTIFICATION_ID)
            putExtra(EXTRA_CALL_ID, callId)
        }
        val hangUpPendingIntent = PendingIntent.getBroadcast(
            context,
            callId.hashCode() + 3,
            hangUpIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val peerPerson = Person.Builder()
            .setName(peerDisplayName)
            .setKey(peerNxId)
            .build()

        val callStyle = NotificationCompat.CallStyle.forOngoingCall(
            peerPerson,
            hangUpPendingIntent
        ).setIsVideo(isVideo)

        val builder = NotificationCompat.Builder(context, NexaNotificationChannelManager.CHANNEL_CALLS_INCOMING)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Active Call: $peerDisplayName")
            .setContentText(durationFormatted)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setContentIntent(returnPendingIntent)
            .setStyle(callStyle)

        return builder.build()
    }

    /**
     * Dismisses the active call notification.
     */
    fun cancelCallNotification() {
        try {
            notificationManager.cancel(CALL_NOTIFICATION_ID)
        } catch (ignored: Exception) {}
    }
}
