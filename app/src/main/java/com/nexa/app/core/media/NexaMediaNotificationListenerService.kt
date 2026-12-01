package com.nexa.app.core.media

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import com.nexa.app.NexaApplication

/**
 * Bound system NotificationListenerService enabling Android's [android.media.session.MediaSessionManager]
 * to observe active system-wide media playback (Spotify, YouTube Music, Apple Music, etc.)
 * and drive transport controls from NEXA's in-app Dynamic Island.
 */
class NexaMediaNotificationListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        notifyRepositoryRefresh()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        notifyRepositoryRefresh()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        notifyRepositoryRefresh()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        super.onNotificationRemoved(sbn)
        notifyRepositoryRefresh()
    }

    private fun notifyRepositoryRefresh() {
        try {
            val app = applicationContext as? NexaApplication ?: return
            app.dynamicIslandMediaRepository.refreshSystemMedia()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to refresh DynamicIslandMediaRepository", e)
        }
    }

    companion object {
        private const val TAG = "NexaMediaNotifListener"

        fun componentName(context: Context): ComponentName =
            ComponentName(context.applicationContext, NexaMediaNotificationListenerService::class.java)

        fun isNotificationAccessGranted(context: Context): Boolean {
            return try {
                val appContext = context.applicationContext
                if (NotificationManagerCompat.getEnabledListenerPackages(appContext).contains(appContext.packageName)) {
                    return true
                }
                val flat = componentName(appContext).flattenToString()
                val shortFlat = componentName(appContext).flattenToShortString()
                val enabledListeners = Settings.Secure.getString(
                    appContext.contentResolver,
                    "enabled_notification_listeners"
                ).orEmpty()
                enabledListeners.contains(flat) || enabledListeners.contains(shortFlat)
            } catch (e: Exception) {
                Log.w(TAG, "Failed checking notification listener access", e)
                false
            }
        }

        fun createNotificationListenerSettingsIntent(context: Context): Intent {
            return Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }
}
