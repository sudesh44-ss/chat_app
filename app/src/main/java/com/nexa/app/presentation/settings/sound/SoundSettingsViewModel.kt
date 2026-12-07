package com.nexa.app.presentation.settings.sound

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import com.nexa.app.core.sound.AudioFileValidator
import com.nexa.app.core.sound.AudioValidationResult
import com.nexa.app.core.sound.NexaSoundCatalog
import com.nexa.app.core.sound.NexaSoundManager
import com.nexa.app.core.sound.NexaSoundTone
import com.nexa.app.data.local.preferences.SoundCategory
import com.nexa.app.data.local.preferences.SoundConfig
import com.nexa.app.data.local.preferences.SoundMode
import com.nexa.app.data.local.preferences.SoundPreferences
import com.nexa.app.data.repository.NotificationPreferencesRepository
import kotlinx.coroutines.flow.StateFlow

class SoundSettingsViewModel(
    private val soundPreferences: SoundPreferences,
    private val soundManager: NexaSoundManager,
    private val notificationPreferencesRepository: NotificationPreferencesRepository? = null
) : ViewModel() {

    /** Reflects all 12 category configs as they change. */
    val preferencesState: StateFlow<Map<SoundCategory, SoundConfig>> =
        soundPreferences.preferencesState

    val generalNotificationToneRes: StateFlow<String?> =
        soundPreferences.generalNotificationToneRes

    val vibrationCueEnabled: StateFlow<Boolean> =
        soundPreferences.vibrationCueEnabled

    /** The category whose preview is currently playing, or null. */
    val previewingCategory: StateFlow<SoundCategory?> =
        soundManager.previewingCategory

    /** Specific tone ID currently being previewed inside picker sheets or general rows. */
    val previewingToneId: StateFlow<String?> =
        soundManager.previewingToneId

    /** Starts (or restarts) preview for the given category. */
    fun previewSound(category: SoundCategory) {
        soundManager.previewSound(category)
    }

    /** Previews a specific bundled NEXA tone immediately. */
    fun previewTone(tone: NexaSoundTone) {
        soundManager.previewTone(tone)
    }

    /** Previews the OS System Default sound for [category]. */
    fun previewSystemDefault(category: SoundCategory) {
        soundManager.previewSystemDefault(category)
    }

    /** Stops any active preview. */
    fun stopPreview() {
        soundManager.stopPreview()
    }

    /** Selects a bundled NEXA tone from `res/raw/` and persists its `rawResId` + name. */
    fun selectBuiltInTone(category: SoundCategory, tone: NexaSoundTone) {
        if (notificationPreferencesRepository != null) {
            notificationPreferencesRepository.selectBuiltInSound(category, tone)
        } else {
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
    }

    /** Switches a category to OS System Default notification/ringtone sound. */
    fun selectSystemDefault(category: SoundCategory) {
        if (notificationPreferencesRepository != null) {
            notificationPreferencesRepository.selectSystemDefault(category)
        }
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

    /** Changes the mode for one category and persists the updated config. */
    fun setMode(category: SoundCategory, mode: SoundMode) {
        val current = soundPreferences.getConfig(category)
        val updated = current.copy(
            mode = mode,
            updatedAt = System.currentTimeMillis()
        )
        soundPreferences.updateConfig(updated)
    }

    /** Resets one category back to the NEXA curated default sound. */
    fun resetToDefault(category: SoundCategory) {
        val recommended = NexaSoundCatalog.recommendedDefaultTone(category)
        selectBuiltInTone(category, recommended)
    }

    fun selectGeneralNotificationTone(tone: NexaSoundTone?) {
        soundPreferences.setGeneralNotificationTone(tone?.rawResName, tone?.displayName)
    }

    fun setVibrationCueEnabled(enabled: Boolean) {
        soundPreferences.setVibrationCueEnabled(enabled)
    }

    /**
     * Validates the user-selected audio URI, caches it on-device, and—on success—
     * switches the category to LOCAL mode and stores the cached URI + display name.
     *
     * This runs synchronously on the caller's coroutine / thread; callers should wrap
     * it in a coroutine if they want it off the main thread.
     */
    fun processSelectedAudioUri(
        context: Context,
        uri: Uri,
        category: SoundCategory
    ): AudioValidationResult {
        val result = AudioFileValidator.validateAndCacheAudio(context, uri, category)
        if (result is AudioValidationResult.Success) {
            val updatedConfig = SoundConfig(
                category = category,
                mode = SoundMode.LOCAL,
                localUri = result.cachedUri,
                displayName = result.displayName,
                updatedAt = System.currentTimeMillis()
            )
            soundPreferences.updateConfig(updatedConfig)
        }
        return result
    }

    override fun onCleared() {
        super.onCleared()
        soundManager.stopPreview()
    }
}
