package com.nexa.app.core.security

import android.app.Activity
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log

/**
 * Universal Screenshot Detector supporting Android 14+ ScreenCaptureCallback
 * and legacy MediaStore ContentObserver fallback.
 * Strictly adheres to ZERO BLOCKING policy: screenshots are always permitted (no FLAG_SECURE).
 */
class ScreenshotDetector(
    private val activity: Activity,
    private val onScreenshotTaken: () -> Unit
) {
    private var isListening = false
    private var lastTriggerTimestamp = 0L

    // Android 14+ (API 34) official ScreenCaptureCallback
    private val screenCaptureCallback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        Activity.ScreenCaptureCallback {
            handleScreenshotEvent("ScreenCaptureCallback")
        }
    } else {
        null
    }

    // Legacy ContentObserver fallback for Android 13 and below
    private val contentObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            super.onChange(selfChange, uri)
            if (uri != null) {
                checkUriForScreenshot(uri)
            }
        }
    }

    fun startListening() {
        if (isListening) return
        isListening = true

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && screenCaptureCallback != null) {
                activity.registerScreenCaptureCallback(activity.mainExecutor, screenCaptureCallback)
                Log.d(TAG, "Registered Android 14+ ScreenCaptureCallback")
            } else {
                activity.contentResolver.registerContentObserver(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    true,
                    contentObserver
                )
                Log.d(TAG, "Registered legacy MediaStore ContentObserver for screenshot detection")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to register screenshot detector", e)
        }
    }

    fun stopListening() {
        if (!isListening) return
        isListening = false

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && screenCaptureCallback != null) {
                activity.unregisterScreenCaptureCallback(screenCaptureCallback)
            } else {
                activity.contentResolver.unregisterContentObserver(contentObserver)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to unregister screenshot detector", e)
        }
    }

    private fun handleScreenshotEvent(source: String) {
        val now = System.currentTimeMillis()
        if (now - lastTriggerTimestamp < 1500L) {
            return // Debounce rapid multiple triggers
        }
        lastTriggerTimestamp = now
        Log.d(TAG, "Screenshot detected via $source")
        onScreenshotTaken()
    }

    private fun checkUriForScreenshot(uri: Uri) {
        try {
            val cursor = activity.contentResolver.query(
                uri,
                arrayOf(MediaStore.Images.Media.DATA, MediaStore.Images.Media.DISPLAY_NAME),
                null,
                null,
                null
            )
            cursor?.use {
                if (it.moveToFirst()) {
                    val path = it.getString(it.getColumnIndexOrThrow(MediaStore.Images.Media.DATA)) ?: ""
                    val name = it.getString(it.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)) ?: ""
                    val lower = (path + name).lowercase()
                    if (lower.contains("screenshot") || lower.contains("screen_shot")) {
                        handleScreenshotEvent("ContentObserver ($name)")
                    }
                }
            }
        } catch (e: Exception) {
            // Permission or cursor exception fallback
            handleScreenshotEvent("ContentObserver fallback")
        }
    }

    companion object {
        private const val TAG = "ScreenshotDetector"
    }
}
