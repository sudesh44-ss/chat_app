package com.nexa.app.data.repository

import androidx.annotation.RawRes
import com.nexa.app.core.sound.NexaSoundCatalog
import com.nexa.app.core.sound.NexaSoundTone
import com.nexa.app.data.local.preferences.NotificationPreferences
import com.nexa.app.data.local.preferences.NotificationPrefs
import com.nexa.app.data.local.preferences.SoundCategory
import com.nexa.app.data.local.preferences.SoundConfig
import com.nexa.app.data.local.preferences.SoundMode
import com.nexa.app.data.local.preferences.SoundPreferences
import kotlinx.coroutines.flow.StateFlow

/**
 * Unified repository managing per-category sound selections (including bundled `R.raw` resource IDs)
 * and general notification / vibration cue preferences.
 */
class NotificationPreferencesRepository(
    val notificationPrefs: NotificationPrefs,
    val soundPreferences: SoundPreferences
) {
    val notificationPreferencesState: StateFlow<NotificationPreferences> = notificationPrefs.preferencesState
    val soundPreferencesState: StateFlow<Map<SoundCategory, SoundConfig>> = soundPreferences.preferencesState

    fun selectBuiltInSound(category: SoundCategory, tone: NexaSoundTone) {
        soundPreferences.updateConfig(
            SoundConfig(
                category = category,
                mode = SoundMode.DEFAULT,
                localUri = null,
                displayName = tone.displayName,
                updatedAt = System.currentTimeMillis(),
                rawResName = tone.rawResName,
                rawResId = tone.rawResId
            )
        )
    }

    fun selectSystemDefault(category: SoundCategory) {
        soundPreferences.updateConfig(
            SoundConfig(
                category = category,
                mode = SoundMode.DEFAULT,
                localUri = null,
                displayName = "System Default",
                updatedAt = System.currentTimeMillis(),
                rawResName = SoundPreferences.SYSTEM_DEFAULT_SENTINEL,
                rawResId = 0
            )
        )
    }

    fun selectSilent(category: SoundCategory) {
        val current = soundPreferences.getConfig(category)
        soundPreferences.updateConfig(
            current.copy(
                mode = SoundMode.SILENT,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    @RawRes
    fun getSelectedRawResId(category: SoundCategory): Int {
        val config = soundPreferences.getConfig(category)
        if (config.mode != SoundMode.DEFAULT) return 0
        return when {
            config.rawResId != 0 -> config.rawResId
            !config.rawResName.isNullOrBlank() -> NexaSoundCatalog.findByResName(config.rawResName)?.rawResId ?: 0
            else -> 0
        }
    }

    fun setGeneralNotificationTone(tone: NexaSoundTone?) {
        soundPreferences.setGeneralNotificationTone(tone?.rawResName, tone?.displayName)
    }

    fun getGeneralNotificationTone(): NexaSoundTone? {
        return NexaSoundCatalog.findByResName(soundPreferences.getGeneralNotificationToneResName())
    }

    fun setVibrationCueEnabled(enabled: Boolean) {
        soundPreferences.setVibrationCueEnabled(enabled)
    }

    fun isVibrationCueEnabled(): Boolean {
        return soundPreferences.isVibrationCueEnabled()
    }
}
