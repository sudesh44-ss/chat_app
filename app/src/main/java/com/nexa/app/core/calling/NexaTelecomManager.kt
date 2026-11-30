package com.nexa.app.core.calling

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.util.Log

enum class AudioRoute {
    EARPIECE,
    SPEAKER,
    BLUETOOTH
}

/**
 * Manages native Telecom subsystem integration, Proximity Screen-Off Sensor,
 * and Bluetooth / Speaker / Earpiece audio routing.
 */
class NexaTelecomManager(private val context: Context) {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val telecomManager = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager

    private var proximityWakeLock: PowerManager.WakeLock? = null
    private var phoneAccountHandle: PhoneAccountHandle? = null

    init {
        initProximitySensor()
        registerPhoneAccount()
    }

    private fun initProximitySensor() {
        try {
            if (powerManager.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) {
                proximityWakeLock = powerManager.newWakeLock(
                    PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK,
                    "nexa:proximity_sensor_screen_off"
                ).apply {
                    setReferenceCounted(false)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Proximity wake lock not supported: ${e.message}")
        }
    }

    private fun registerPhoneAccount() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && telecomManager != null) {
            try {
                val component = ComponentName(context, NexaConnectionService::class.java)
                val handle = PhoneAccountHandle(component, "nexa_voip_account")
                phoneAccountHandle = handle

                val account = PhoneAccount.builder(handle, "NEXA")
                    .setCapabilities(PhoneAccount.CAPABILITY_SELF_MANAGED)
                    .setAddress(Uri.fromParts("nexa", "call", null))
                    .setShortDescription("NEXA E2EE Calling")
                    .build()

                telecomManager.registerPhoneAccount(account)
            } catch (e: Exception) {
                Log.w(TAG, "Failed registering self-managed PhoneAccount: ${e.message}")
            }
        }
    }

    /**
     * Enables proximity sensor so the screen turns off when held to the user's ear.
     */
    fun acquireProximitySensor() {
        try {
            if (proximityWakeLock != null && !proximityWakeLock!!.isHeld) {
                proximityWakeLock!!.acquire(2 * 60 * 60 * 1000L) // 2h safety timeout
                Log.d(TAG, "Proximity screen-off sensor acquired")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed acquiring proximity lock: ${e.message}")
        }
    }

    /**
     * Releases proximity sensor when on speakerphone, video call, or call ended.
     */
    fun releaseProximitySensor() {
        try {
            if (proximityWakeLock != null && proximityWakeLock!!.isHeld) {
                proximityWakeLock!!.release()
                Log.d(TAG, "Proximity screen-off sensor released")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed releasing proximity lock: ${e.message}")
        }
    }

    /**
     * Switches audio route seamlessly between EARPIECE, SPEAKER, and BLUETOOTH.
     */
    fun setAudioRoute(route: AudioRoute) {
        when (route) {
            AudioRoute.SPEAKER -> {
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                audioManager.isSpeakerphoneOn = true
                releaseProximitySensor()
            }
            AudioRoute.EARPIECE -> {
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                audioManager.isSpeakerphoneOn = false
                acquireProximitySensor()
            }
            AudioRoute.BLUETOOTH -> {
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                audioManager.isSpeakerphoneOn = false
                releaseProximitySensor()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val devices = audioManager.availableCommunicationDevices
                    val btDevice = devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }
                    if (btDevice != null) {
                        audioManager.setCommunicationDevice(btDevice)
                    }
                } else {
                    @Suppress("DEPRECATION")
                    audioManager.startBluetoothSco()
                    @Suppress("DEPRECATION")
                    audioManager.isBluetoothScoOn = true
                }
            }
        }
    }

    /**
     * Notifies Telecom subsystem when call begins.
     */
    @SuppressLint("MissingPermission")
    fun notifyCallStarted(peerNxId: String, isIncoming: Boolean, onGsmHoldChanged: (Boolean) -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && telecomManager != null && phoneAccountHandle != null) {
            try {
                val extras = Bundle().apply {
                    putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, phoneAccountHandle)
                }
                val uri = Uri.fromParts("nexa", peerNxId, null)
                if (isIncoming) {
                    telecomManager.addNewIncomingCall(phoneAccountHandle, extras)
                } else {
                    telecomManager.placeCall(uri, extras)
                }
                NexaConnectionService.activeConnection?.onHoldListener = onGsmHoldChanged
            } catch (e: Exception) {
                Log.w(TAG, "Telecom subsystem notification error: ${e.message}")
            }
        }
    }

    /**
     * Notifies Telecom subsystem when call ends.
     */
    fun notifyCallEnded() {
        releaseProximitySensor()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                NexaConnectionService.activeConnection?.onDisconnect()
            } catch (ignored: Exception) {}
        }
    }

    companion object {
        private const val TAG = "NexaTelecomManager"
    }
}
