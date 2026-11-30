package com.nexa.app.core.calling

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import com.nexa.app.NexaApplication

/**
 * Foreground Service maintaining audio/video WebRTC session across background and lockscreen states.
 * Declared with foregroundServiceType="microphone|camera|phoneCall".
 */
class CallForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = applicationContext as? NexaApplication
        val session = app?.callManager?.currentCall?.value

        if (session == null || session.callState == CallState.ENDED || session.callState == CallState.IDLE) {
            stopSelf()
            return START_NOT_STICKY
        }

        val notificationManager = CallNotificationManager(this)
        val minutes = session.durationSeconds / 60
        val seconds = session.durationSeconds % 60
        val durationFormatted = String.format("%02d:%02d", minutes, seconds)

        val notification = if (session.callState == CallState.INCOMING_RINGING) {
            notificationManager.showIncomingCallNotification(
                callId = session.callId,
                peerNxId = session.peerNxId,
                peerDisplayName = session.peerDisplayName,
                isVideo = session.isVideoCall
            )
        } else {
            notificationManager.buildOngoingCallNotification(
                callId = session.callId,
                peerNxId = session.peerNxId,
                peerDisplayName = session.peerDisplayName,
                isVideo = session.isVideoCall,
                durationFormatted = durationFormatted
            )
        }

        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL
            if (session.isVideoCall) {
                type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            }
            type
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (session.isVideoCall) {
                type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            }
            type
        } else {
            0
        }

        ServiceCompat.startForeground(
            this,
            CallNotificationManager.CALL_NOTIFICATION_ID,
            notification,
            serviceType
        )

        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        val notificationManager = CallNotificationManager(this)
        notificationManager.cancelCallNotification()
    }

    companion object {
        fun start(context: Context) {
            val intent = Intent(context, CallForegroundService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, CallForegroundService::class.java)
            context.stopService(intent)
        }
    }
}
