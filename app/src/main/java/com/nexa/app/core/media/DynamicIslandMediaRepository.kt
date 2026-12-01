package com.nexa.app.core.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.nexa.app.core.audio.VoiceNotePlayerManager
import com.nexa.app.core.audio.VoicePlaybackState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class DynamicIslandSourceType {
    VOICE_NOTE,
    SYSTEM_MEDIA,
    IDLE
}

data class NexaVoiceMediaInfo(
    val mediaId: String,
    val isPlaying: Boolean,
    val currentPositionMs: Long,
    val totalDurationMs: Long,
    val speed: Float = 1.0f,
    val isCompleted: Boolean = false,
    val chatId: String? = null,
    val participantNxId: String? = null,
    val peerName: String? = null,
    val peerAvatarUrl: String? = null,
    val isGroup: Boolean = false,
    val isGhostChat: Boolean = false,
    val isAudioFile: Boolean = false,
    val trackTitle: String? = null
)

data class SystemMediaSessionInfo(
    val sessionTokenKey: String,
    val packageName: String,
    val appDisplayName: String,
    val title: String,
    val artist: String,
    val artwork: Bitmap? = null,
    val isPlaying: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val playbackSpeed: Float = 1.0f,
    val canSeek: Boolean = true,
    val canSkipNext: Boolean = true,
    val canSkipPrevious: Boolean = true
)

data class DynamicIslandMediaState(
    val sourceType: DynamicIslandSourceType = DynamicIslandSourceType.IDLE,
    val title: String = DynamicIslandMediaArbitrator.IDLE_TITLE,
    val subtitle: String = "",
    val sourceLabel: String = "",
    val isPlaying: Boolean = false,
    val currentPositionMs: Long = 0L,
    val totalDurationMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val artwork: Bitmap? = null,
    val avatarUrl: String? = null,
    val isGhostChat: Boolean = false,
    val isAudioFile: Boolean = false,
    val chatId: String? = null,
    val participantNxId: String? = null,
    val peerName: String? = null,
    val canOpenChat: Boolean = false,
    val canSeek: Boolean = false,
    val canSkipNext: Boolean = false,
    val canSkipPrevious: Boolean = false,
    val hasNotificationAccess: Boolean = false,
    val activeSystemPackage: String? = null
)

/**
 * Pure JVM-testable priority arbitrator for NEXA's Liquid-Glass Dynamic Island.
 *
 * Priority 1: In-app NEXA Voice Notes / Audio Messages (active or paused before completion).
 * Priority 2: System-wide MediaSession (Spotify, YouTube Music, Apple Music, etc.).
 * Priority 3: Idle fallback (or Notification Access CTA when permission is missing).
 */
object DynamicIslandMediaArbitrator {
    const val GHOST_TITLE = "Ghost Voice Note"
    const val GHOST_SUBTITLE = "Ephemeral Voice Note"
    const val IDLE_TITLE = "No media playing right now"

    fun arbitrate(
        voiceInfo: NexaVoiceMediaInfo?,
        systemSession: SystemMediaSessionInfo?,
        hasNotificationAccess: Boolean
    ): DynamicIslandMediaState {
        // Priority 1: Active or paused (non-completed) NEXA Voice Note / Audio Message
        val activeVoice = voiceInfo?.takeIf {
            it.mediaId.isNotBlank() &&
                !it.isCompleted &&
                (it.isPlaying || it.currentPositionMs > 0L || it.totalDurationMs > 0L)
        }
        if (activeVoice != null) {
            val ghost = activeVoice.isGhostChat ||
                activeVoice.chatId?.startsWith("ghost_", ignoreCase = true) == true
            val safePeerName = activeVoice.peerName?.takeIf { it.isNotBlank() } ?: "Contact"
            val title = when {
                ghost -> GHOST_TITLE
                activeVoice.isAudioFile -> activeVoice.trackTitle?.takeIf { it.isNotBlank() } ?: "Audio Message"
                else -> safePeerName
            }
            val subtitle = when {
                ghost -> GHOST_SUBTITLE
                activeVoice.isAudioFile -> "Audio Message · $safePeerName"
                else -> "Voice Note · $safePeerName"
            }
            val openable = !ghost && !activeVoice.chatId.isNullOrBlank()
            return DynamicIslandMediaState(
                sourceType = DynamicIslandSourceType.VOICE_NOTE,
                title = title,
                subtitle = subtitle,
                sourceLabel = if (ghost) GHOST_TITLE else "NEXA Voice Note",
                isPlaying = activeVoice.isPlaying,
                currentPositionMs = activeVoice.currentPositionMs.coerceAtLeast(0L),
                totalDurationMs = activeVoice.totalDurationMs.coerceAtLeast(0L),
                playbackSpeed = activeVoice.speed,
                artwork = null,
                avatarUrl = if (ghost) null else activeVoice.peerAvatarUrl,
                isGhostChat = ghost,
                isAudioFile = activeVoice.isAudioFile,
                chatId = if (ghost) null else activeVoice.chatId,
                participantNxId = if (ghost) null else activeVoice.participantNxId,
                peerName = if (ghost) null else activeVoice.peerName,
                canOpenChat = openable,
                canSeek = activeVoice.totalDurationMs > 0L,
                canSkipNext = false,
                canSkipPrevious = false,
                hasNotificationAccess = hasNotificationAccess,
                activeSystemPackage = null
            )
        }

        // Priority 2: System-wide active/paused MediaSession
        if (systemSession != null) {
            return DynamicIslandMediaState(
                sourceType = DynamicIslandSourceType.SYSTEM_MEDIA,
                title = systemSession.title.ifBlank { systemSession.appDisplayName },
                subtitle = systemSession.artist.ifBlank { systemSession.appDisplayName },
                sourceLabel = systemSession.appDisplayName,
                isPlaying = systemSession.isPlaying,
                currentPositionMs = systemSession.positionMs.coerceAtLeast(0L),
                totalDurationMs = systemSession.durationMs.coerceAtLeast(0L),
                playbackSpeed = systemSession.playbackSpeed,
                artwork = systemSession.artwork,
                avatarUrl = null,
                isGhostChat = false,
                isAudioFile = false,
                chatId = null,
                participantNxId = null,
                peerName = null,
                canOpenChat = false,
                canSeek = systemSession.canSeek && systemSession.durationMs > 0L,
                canSkipNext = systemSession.canSkipNext,
                canSkipPrevious = systemSession.canSkipPrevious,
                hasNotificationAccess = hasNotificationAccess,
                activeSystemPackage = systemSession.packageName
            )
        }

        // Priority 3: Idle
        return DynamicIslandMediaState(
            sourceType = DynamicIslandSourceType.IDLE,
            title = IDLE_TITLE,
            subtitle = if (hasNotificationAccess) {
                "Play Spotify, YouTube Music, or any NEXA voice note"
            } else {
                "Enable System Music Sync to control Spotify & YT Music"
            },
            sourceLabel = "Media Hub",
            isPlaying = false,
            currentPositionMs = 0L,
            totalDurationMs = 0L,
            playbackSpeed = 1.0f,
            hasNotificationAccess = hasNotificationAccess
        )
    }

    fun formatDuration(ms: Long): String {
        val safeSeconds = (ms.coerceAtLeast(0L) / 1000L)
        val hours = safeSeconds / 3600L
        val minutes = (safeSeconds % 3600L) / 60L
        val seconds = safeSeconds % 60L
        return if (hours > 0L) {
            "%d:%02d:%02d".format(hours, minutes, seconds)
        } else {
            "%d:%02d".format(minutes, seconds)
        }
    }
}

class DynamicIslandMediaRepository(
    context: Context,
    private val voiceNotePlayerManager: VoiceNotePlayerManager = VoiceNotePlayerManager.getInstance(context)
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mediaSessionManager =
        appContext.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager

    private val _systemSession = MutableStateFlow<SystemMediaSessionInfo?>(null)
    private val _hasNotificationAccess = MutableStateFlow(
        NexaMediaNotificationListenerService.isNotificationAccessGranted(appContext)
    )

    private var sessionsListenerRegistered = false
    private var trackedController: MediaController? = null
    private var systemProgressJob: Job? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    private val activeSessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        handleControllersUpdate(controllers.orEmpty())
    }

    private val controllerCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            trackedController?.let { publishControllerSnapshot(it) }
        }

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            trackedController?.let { publishControllerSnapshot(it) }
        }

        override fun onSessionDestroyed() {
            refreshSystemMedia()
        }
    }

    val mediaState: StateFlow<DynamicIslandMediaState> = combine(
        voiceNotePlayerManager.playbackState,
        _systemSession,
        _hasNotificationAccess
    ) { voicePlayback, systemInfo, hasAccess ->
        DynamicIslandMediaArbitrator.arbitrate(
            voiceInfo = voicePlayback.toVoiceMediaInfo(),
            systemSession = systemInfo,
            hasNotificationAccess = hasAccess
        )
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = DynamicIslandMediaArbitrator.arbitrate(
            voiceInfo = voiceNotePlayerManager.playbackState.value.toVoiceMediaInfo(),
            systemSession = null,
            hasNotificationAccess = _hasNotificationAccess.value
        )
    )

    init {
        refreshSystemMedia()
    }

    fun refreshSystemMedia() {
        val hasAccess = NexaMediaNotificationListenerService.isNotificationAccessGranted(appContext)
        _hasNotificationAccess.value = hasAccess

        if (!hasAccess) {
            clearTrackedController()
            _systemSession.value = null
            return
        }

        val manager = mediaSessionManager ?: return
        val component = NexaMediaNotificationListenerService.componentName(appContext)
        try {
            if (!sessionsListenerRegistered) {
                manager.addOnActiveSessionsChangedListener(activeSessionsListener, component, mainHandler)
                sessionsListenerRegistered = true
            }
            val controllers = manager.getActiveSessions(component)
            handleControllersUpdate(controllers)
        } catch (se: SecurityException) {
            Log.w(TAG, "Missing notification listener access for MediaSessionManager", se)
            _hasNotificationAccess.value = false
            sessionsListenerRegistered = false
            clearTrackedController()
            _systemSession.value = null
        } catch (e: Exception) {
            Log.w(TAG, "Unable to query active MediaSessions", e)
        }
    }

    fun togglePlayPause() {
        when (mediaState.value.sourceType) {
            DynamicIslandSourceType.VOICE_NOTE -> {
                val state = voiceNotePlayerManager.playbackState.value
                if (state.isPlaying) {
                    voiceNotePlayerManager.pause()
                } else {
                    voiceNotePlayerManager.resume()
                }
            }

            DynamicIslandSourceType.SYSTEM_MEDIA -> {
                val controller = trackedController ?: return
                val isPlaying = isControllerPlaying(controller.playbackState)
                try {
                    if (isPlaying) {
                        controller.transportControls.pause()
                    } else {
                        controller.transportControls.play()
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed toggling system media playback", e)
                }
            }

            DynamicIslandSourceType.IDLE -> Unit
        }
    }

    fun skipToNext() {
        if (mediaState.value.sourceType != DynamicIslandSourceType.SYSTEM_MEDIA) return
        try {
            trackedController?.transportControls?.skipToNext()
        } catch (e: Exception) {
            Log.w(TAG, "Failed skipToNext", e)
        }
    }

    fun skipToPrevious() {
        if (mediaState.value.sourceType != DynamicIslandSourceType.SYSTEM_MEDIA) return
        try {
            trackedController?.transportControls?.skipToPrevious()
        } catch (e: Exception) {
            Log.w(TAG, "Failed skipToPrevious", e)
        }
    }

    fun seekTo(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        when (mediaState.value.sourceType) {
            DynamicIslandSourceType.VOICE_NOTE -> {
                voiceNotePlayerManager.seekTo(clamped)
            }

            DynamicIslandSourceType.SYSTEM_MEDIA -> {
                val controller = trackedController ?: return
                try {
                    controller.transportControls.seekTo(clamped)
                    _systemSession.value = _systemSession.value?.copy(positionMs = clamped)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed system seekTo $clamped", e)
                }
            }

            DynamicIslandSourceType.IDLE -> Unit
        }
    }

    fun seekBackward5Seconds() {
        val current = mediaState.value.currentPositionMs
        seekTo((current - 5_000L).coerceAtLeast(0L))
    }

    fun cycleVoiceSpeed() {
        if (mediaState.value.sourceType == DynamicIslandSourceType.VOICE_NOTE) {
            voiceNotePlayerManager.cyclePlaybackSpeed()
        }
    }

    fun openSourceApp(context: Context) {
        val pkg = mediaState.value.activeSystemPackage ?: return
        try {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return
            launchIntent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launchIntent)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to launch media app $pkg", e)
        }
    }

    fun openNotificationAccessSettings(context: Context) {
        try {
            context.startActivity(
                NexaMediaNotificationListenerService.createNotificationListenerSettingsIntent(context)
            )
        } catch (e: Exception) {
            Log.w(TAG, "Unable to open notification listener settings", e)
        }
    }

    private fun handleControllersUpdate(controllers: List<MediaController>) {
        val externalControllers = controllers.filter { it.packageName != appContext.packageName }
        val chosen = externalControllers.firstOrNull { isControllerPlaying(it.playbackState) }
            ?: externalControllers.firstOrNull {
                val st = it.playbackState?.state
                (st == PlaybackState.STATE_PAUSED || st == PlaybackState.STATE_BUFFERING) &&
                    !extractTitle(it.metadata).isNullOrBlank()
            }

        if (chosen == null) {
            clearTrackedController()
            _systemSession.value = null
            return
        }

        if (trackedController?.sessionToken != chosen.sessionToken) {
            clearTrackedController()
            trackedController = chosen
            try {
                chosen.registerCallback(controllerCallback, mainHandler)
            } catch (e: Exception) {
                Log.w(TAG, "Failed registering MediaController callback", e)
            }
        }
        publishControllerSnapshot(chosen)
    }

    private fun publishControllerSnapshot(controller: MediaController) {
        val playbackState = controller.playbackState
        val stateCode = playbackState?.state ?: PlaybackState.STATE_NONE
        if (stateCode == PlaybackState.STATE_NONE ||
            stateCode == PlaybackState.STATE_STOPPED ||
            stateCode == PlaybackState.STATE_ERROR
        ) {
            _systemSession.value = null
            stopSystemProgressTicker()
            return
        }

        val metadata = controller.metadata
        val title = extractTitle(metadata)
        if (title.isNullOrBlank() && stateCode != PlaybackState.STATE_PLAYING) {
            _systemSession.value = null
            stopSystemProgressTicker()
            return
        }

        val artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_AUTHOR)
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
            ?: ""

        val artwork = metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)

        val durationMs = (metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L).coerceAtLeast(0L)
        val isPlaying = isControllerPlaying(playbackState)
        val actions = playbackState?.actions ?: 0L
        val currentPos = computeInterpolatedPosition(playbackState, durationMs)

        _systemSession.value = SystemMediaSessionInfo(
            sessionTokenKey = controller.sessionToken.toString(),
            packageName = controller.packageName,
            appDisplayName = resolveAppDisplayName(controller.packageName),
            title = title?.ifBlank { resolveAppDisplayName(controller.packageName) }
                ?: resolveAppDisplayName(controller.packageName),
            artist = artist,
            artwork = artwork,
            isPlaying = isPlaying,
            positionMs = currentPos,
            durationMs = durationMs,
            playbackSpeed = playbackState?.playbackSpeed ?: 1.0f,
            canSeek = (actions and PlaybackState.ACTION_SEEK_TO) != 0L || durationMs > 0L,
            canSkipNext = (actions and PlaybackState.ACTION_SKIP_TO_NEXT) != 0L || true,
            canSkipPrevious = (actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0L || true
        )

        if (isPlaying) {
            startSystemProgressTicker()
        } else {
            stopSystemProgressTicker()
        }
    }

    private fun startSystemProgressTicker() {
        if (systemProgressJob?.isActive == true) return
        systemProgressJob = scope.launch {
            while (isActive) {
                delay(500L)
                val controller = trackedController ?: break
                val pb = controller.playbackState ?: break
                if (!isControllerPlaying(pb)) break
                val dur = _systemSession.value?.durationMs ?: 0L
                val pos = computeInterpolatedPosition(pb, dur)
                _systemSession.value = _systemSession.value?.copy(positionMs = pos)
            }
        }
    }

    private fun stopSystemProgressTicker() {
        systemProgressJob?.cancel()
        systemProgressJob = null
    }

    private fun clearTrackedController() {
        stopSystemProgressTicker()
        try {
            trackedController?.unregisterCallback(controllerCallback)
        } catch (_: Exception) {}
        trackedController = null
    }

    private fun isControllerPlaying(state: PlaybackState?): Boolean {
        val code = state?.state ?: return false
        return code == PlaybackState.STATE_PLAYING || code == PlaybackState.STATE_BUFFERING
    }

    private fun computeInterpolatedPosition(state: PlaybackState?, durationMs: Long): Long {
        if (state == null) return 0L
        val basePos = state.position.coerceAtLeast(0L)
        if (!isControllerPlaying(state) || state.lastPositionUpdateTime <= 0L) {
            return if (durationMs > 0L) basePos.coerceIn(0L, durationMs) else basePos
        }
        val elapsedMs = (SystemClock.elapsedRealtime() - state.lastPositionUpdateTime).coerceAtLeast(0L)
        val speed = if (state.playbackSpeed > 0f) state.playbackSpeed else 1f
        val livePos = basePos + (elapsedMs * speed).toLong()
        return if (durationMs > 0L) livePos.coerceIn(0L, durationMs) else livePos
    }

    private fun extractTitle(metadata: MediaMetadata?): String? {
        return metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
    }

    private fun resolveAppDisplayName(packageName: String): String {
        return when (packageName) {
            "com.spotify.music" -> "Spotify"
            "com.google.android.apps.youtube.music" -> "YouTube Music"
            "com.google.android.youtube" -> "YouTube"
            "com.apple.android.music" -> "Apple Music"
            "com.amazon.mp3" -> "Amazon Music"
            "com.jio.media.jiobeats" -> "JioSaavn"
            "com.gaana" -> "Gaana"
            "com.bsbportal.music" -> "Wynk Music"
            "com.soundcloud.android" -> "SoundCloud"
            else -> try {
                val info = appContext.packageManager.getApplicationInfo(packageName, 0)
                appContext.packageManager.getApplicationLabel(info).toString()
            } catch (_: Exception) {
                packageName.substringAfterLast('.').replaceFirstChar { it.uppercase() }
            }
        }
    }

    private fun VoicePlaybackState.toVoiceMediaInfo(): NexaVoiceMediaInfo? {
        val mediaId = activeMediaId ?: return null
        return NexaVoiceMediaInfo(
            mediaId = mediaId,
            isPlaying = isPlaying,
            currentPositionMs = currentPositionMs,
            totalDurationMs = totalDurationMs,
            speed = speed,
            isCompleted = isCompleted,
            chatId = chatId,
            participantNxId = participantNxId,
            peerName = peerName,
            peerAvatarUrl = peerAvatarUrl,
            isGroup = isGroup,
            isGhostChat = isGhostChat,
            isAudioFile = isAudioFile,
            trackTitle = trackTitle
        )
    }

    companion object {
        private const val TAG = "DynamicIslandMediaRepo"
    }
}
