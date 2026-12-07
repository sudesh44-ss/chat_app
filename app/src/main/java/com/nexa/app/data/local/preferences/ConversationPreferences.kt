package com.nexa.app.data.local.preferences

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Persists scoped conversation preferences:
 * - Scoped Mute (Indefinite or timed duration)
 * - Per-chat Wallpaper customization
 * - Custom notification ringtone/sound
 * - Vibration toggle
 *
 * Scoped strictly to the conversationId without polluting global preferences.
 */
class ConversationPreferences(
    private val prefs: SharedPreferences
) {
    constructor(context: Context) : this(
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    )

    fun isMuted(conversationId: String): Boolean {
        val until = prefs.getLong("mute_until_$conversationId", 0L)
        return when {
            until == -1L -> true // Indefinite mute
            until > 0L -> System.currentTimeMillis() < until
            else -> false
        }
    }

    fun setMuted(conversationId: String, muted: Boolean, untilMillis: Long = -1L) {
        val value = if (muted) untilMillis else 0L
        prefs.edit().putLong("mute_until_$conversationId", value).apply()
    }

    fun getMuteUntil(conversationId: String): Long {
        return prefs.getLong("mute_until_$conversationId", 0L)
    }

    private val _wallpaperRevision = MutableStateFlow(0)
    val wallpaperRevision: StateFlow<Int> = _wallpaperRevision.asStateFlow()

    fun getWallpaper(conversationId: String): String? {
        return prefs.getString("wallpaper_$conversationId", null)
    }

    fun getGlobalWallpaper(): String? {
        return prefs.getString("wallpaper_$GLOBAL_WALLPAPER_ID", null)
    }

    fun getEffectiveWallpaper(conversationId: String): String? {
        return getWallpaper(conversationId) ?: getGlobalWallpaper()
    }

    fun setWallpaper(conversationId: String, wallpaperUriOrKey: String?) {
        if (wallpaperUriOrKey == null) {
            prefs.edit().remove("wallpaper_$conversationId").apply()
        } else {
            prefs.edit().putString("wallpaper_$conversationId", wallpaperUriOrKey).apply()
        }
        _wallpaperRevision.value = _wallpaperRevision.value + 1
    }

    fun setGlobalWallpaper(wallpaperUriOrKey: String?) {
        setWallpaper(GLOBAL_WALLPAPER_ID, wallpaperUriOrKey)
    }

    fun getCustomTone(conversationId: String): String? {
        return prefs.getString("tone_$conversationId", null)
    }

    fun setCustomTone(conversationId: String, toneUriOrName: String?) {
        if (toneUriOrName == null) {
            prefs.edit().remove("tone_$conversationId").apply()
        } else {
            prefs.edit().putString("tone_$conversationId", toneUriOrName).apply()
        }
    }

    fun isVibrationEnabled(conversationId: String): Boolean {
        return prefs.getBoolean("vib_$conversationId", true)
    }

    fun setVibrationEnabled(conversationId: String, enabled: Boolean) {
        prefs.edit().putBoolean("vib_$conversationId", enabled).apply()
    }

    private val _mediaVisibilityRevision = MutableStateFlow(0)

    /**
     * Bumped on every per-chat media visibility change so an open chat can re-render its
     * previews without being recreated.
     */
    val mediaVisibilityRevision: StateFlow<Int> = _mediaVisibilityRevision.asStateFlow()

    /**
     * Per-chat media preview visibility. Defaults to visible; a group can hide media previews
     * on this device only (the setting is never synced, so it cannot leak who hides what).
     */
    fun isMediaVisible(conversationId: String): Boolean {
        return prefs.getBoolean("media_visible_$conversationId", true)
    }

    fun setMediaVisible(conversationId: String, visible: Boolean) {
        prefs.edit().putBoolean("media_visible_$conversationId", visible).apply()
        _mediaVisibilityRevision.value = _mediaVisibilityRevision.value + 1
    }

    private val _chatLockRevision = MutableStateFlow(0)

    /** Bumped whenever any chat is locked or unlocked. */
    val chatLockRevision: StateFlow<Int> = _chatLockRevision.asStateFlow()

    /**
     * Chat Lock: the conversation is gated behind the device biometric prompt and its message
     * previews are suppressed. Local only — the other side never learns a chat is locked.
     */
    fun isChatLocked(conversationId: String): Boolean {
        return prefs.getBoolean("chat_locked_$conversationId", false)
    }

    fun setChatLocked(conversationId: String, locked: Boolean) {
        prefs.edit().putBoolean("chat_locked_$conversationId", locked).apply()
        _chatLockRevision.value = _chatLockRevision.value + 1
    }

    fun lockedConversationIds(): Set<String> {
        return prefs.all.entries
            .filter { it.key.startsWith("chat_locked_") && it.value == true }
            .map { it.key.removePrefix("chat_locked_") }
            .toSet()
    }

    companion object {
        private const val PREFS_NAME = "nexa_conversation_preferences"
        const val GLOBAL_WALLPAPER_ID = "global"
    }
}
