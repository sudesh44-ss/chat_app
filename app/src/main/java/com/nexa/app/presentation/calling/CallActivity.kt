package com.nexa.app.presentation.calling

import android.app.KeyguardManager
import android.app.PictureInPictureParams
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.nexa.app.NexaApplication
import com.nexa.app.core.calling.CallState
import com.nexa.app.core.theme.NexaTheme

/**
 * Full-Screen E2EE Call Activity supporting lockscreen bypass, turn screen on,
 * PiP (Picture-in-Picture) minimizing, and high-priority call acceptance.
 */
class CallActivity : ComponentActivity() {

    private val isPipMode = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        configureLockScreenFlags()

        val app = application as NexaApplication
        val callManager = app.callManager

        val autoAccept = intent.getBooleanExtra("extra_auto_accept", false)
        if (autoAccept) {
            callManager.acceptCall()
        }

        setContent {
            NexaTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = Color(0xFF10141C)
                ) {
                    val currentSession by callManager.currentCall.collectAsState()

                    LaunchedEffect(currentSession?.callState) {
                        val state = currentSession?.callState
                        if (currentSession == null || state == CallState.ENDED || state == CallState.DECLINED || state == CallState.BUSY || state == CallState.FAILED) {
                            finish()
                        }
                    }

                    CallScreen(
                        callManager = callManager,
                        isPipMode = isPipMode.value,
                        onEnterPip = { enterPipIfSupported() },
                        onClose = { finish() }
                    )
                }
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        enterPipIfSupported()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        isPipMode.value = isInPictureInPictureMode
    }

    private fun enterPipIfSupported() {
        val app = application as NexaApplication
        val session = app.callManager.currentCall.value
        if (session != null && session.isVideoCall && session.callState == CallState.CONNECTED) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                try {
                    val params = PictureInPictureParams.Builder()
                        .setAspectRatio(Rational(9, 16))
                        .build()
                    enterPictureInPictureMode(params)
                } catch (ignored: Exception) {}
            }
        }
    }

    private fun configureLockScreenFlags() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            keyguardManager.requestDismissKeyguard(this, null)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                        WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD or
                        WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                        WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            )
        }
    }
}
