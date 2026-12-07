package com.nexa.app.core.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.net.Uri
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

data class VoicePlaybackState(
    val activeMediaId: String? = null,
    val isPlaying: Boolean = false,
    val currentPositionMs: Long = 0L,
    val totalDurationMs: Long = 0L,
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

/** One playable item in the conversation's voice-note queue. */
data class VoiceTrack(
    val mediaId: String,
    val pathOrUri: String,
    val fallbackDurationMs: Long = 0L,
    val chatId: String? = null,
    val participantNxId: String? = null,
    val peerName: String? = null,
    val peerAvatarUrl: String? = null,
    val isGroup: Boolean = false,
    val isGhostChat: Boolean = false,
    val isAudioFile: Boolean = false,
    val trackTitle: String? = null
)

class VoiceNotePlayerManager private constructor(private val context: Context) {

    companion object {
        private const val TAG = "VoiceNotePlayerManager"

        @Volatile
        private var instance: VoiceNotePlayerManager? = null

        fun getInstance(context: Context): VoiceNotePlayerManager {
            return instance ?: synchronized(this) {
                instance ?: VoiceNotePlayerManager(context.applicationContext).also { instance = it }
            }
        }
    }

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val scope = CoroutineScope(Dispatchers.Main + Job())

    private var mediaPlayer: MediaPlayer? = null
    private var progressJob: Job? = null
    private var audioFocusRequest: AudioFocusRequest? = null

    private val _playbackState = MutableStateFlow(VoicePlaybackState())
    val playbackState: StateFlow<VoicePlaybackState> = _playbackState.asStateFlow()

    // WhatsApp-style sequential play: finishing a voice note starts the next one in the chat.
    private var queue: List<VoiceTrack> = emptyList()
    private var queueIndex: Int = -1

    /** Chat screens publish the ordered voice notes so playback can continue past the first one. */
    fun prepareQueue(tracks: List<VoiceTrack>) {
        queue = tracks
        queueIndex = queue.indexOfFirst { it.mediaId == _playbackState.value.activeMediaId }
    }

    private fun playNextInQueue() {
        val nextIndex = queueIndex + 1
        if (nextIndex !in queue.indices) return
        val next = queue[nextIndex]
        if (next.pathOrUri.isBlank()) return
        val isRemote = next.pathOrUri.startsWith("content://") || next.pathOrUri.startsWith("android.resource://")
        if (!isRemote && !File(next.pathOrUri).exists()) return
        queueIndex = nextIndex
        startNewPlayback(
            mediaId = next.mediaId,
            pathOrUri = next.pathOrUri,
            fallbackDurationMs = next.fallbackDurationMs,
            chatId = next.chatId,
            participantNxId = next.participantNxId,
            peerName = next.peerName,
            peerAvatarUrl = next.peerAvatarUrl,
            isGroup = next.isGroup,
            isGhostChat = next.isGhostChat,
            isAudioFile = next.isAudioFile,
            trackTitle = next.trackTitle
        )
    }

    fun playOrPause(
        mediaId: String,
        pathOrUri: String,
        fallbackDurationMs: Long = 0L,
        chatId: String? = null,
        participantNxId: String? = null,
        peerName: String? = null,
        peerAvatarUrl: String? = null,
        isGroup: Boolean = false,
        isGhostChat: Boolean = false,
        isAudioFile: Boolean = false,
        trackTitle: String? = null
    ) {
        val current = _playbackState.value
        val maskedGhost = isGhostChat || chatId?.startsWith("ghost_", ignoreCase = true) == true

        if (current.activeMediaId == mediaId && mediaPlayer != null) {
            _playbackState.value = current.copy(
                chatId = if (maskedGhost) null else (chatId ?: current.chatId),
                participantNxId = if (maskedGhost) null else (participantNxId ?: current.participantNxId),
                peerName = if (maskedGhost) null else (peerName ?: current.peerName),
                peerAvatarUrl = if (maskedGhost) null else (peerAvatarUrl ?: current.peerAvatarUrl),
                isGroup = isGroup || current.isGroup,
                isGhostChat = maskedGhost || current.isGhostChat,
                isAudioFile = isAudioFile || current.isAudioFile,
                trackTitle = if (maskedGhost) null else (trackTitle ?: current.trackTitle)
            )
            if (current.isPlaying) {
                pause()
            } else {
                resume()
            }
            return
        }

        // Switching to a different voice note or starting fresh
        queueIndex = queue.indexOfFirst { it.mediaId == mediaId }
        startNewPlayback(
            mediaId = mediaId,
            pathOrUri = pathOrUri,
            fallbackDurationMs = fallbackDurationMs,
            chatId = chatId,
            participantNxId = participantNxId,
            peerName = peerName,
            peerAvatarUrl = peerAvatarUrl,
            isGroup = isGroup,
            isGhostChat = maskedGhost,
            isAudioFile = isAudioFile,
            trackTitle = trackTitle
        )
    }

    private fun startNewPlayback(
        mediaId: String,
        pathOrUri: String,
        fallbackDurationMs: Long,
        chatId: String?,
        participantNxId: String?,
        peerName: String?,
        peerAvatarUrl: String?,
        isGroup: Boolean,
        isGhostChat: Boolean,
        isAudioFile: Boolean,
        trackTitle: String?
    ) {
        stopInternal()

        try {
            val player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .build()
                )

                if (pathOrUri.startsWith("content://") || pathOrUri.startsWith("android.resource://")) {
                    setDataSource(context, Uri.parse(pathOrUri))
                } else {
                    val file = File(pathOrUri)
                    if (!file.exists()) {
                        Log.e(TAG, "Audio file does not exist: $pathOrUri")
                        return
                    }
                    setDataSource(file.absolutePath)
                }

                prepare()
            }

            mediaPlayer = player

            val detectedDuration = player.duration.toLong().let {
                if (it > 0L) it else fallbackDurationMs
            }

            val speed = _playbackState.value.speed
            applySpeed(player, speed)

            requestAudioFocus()
            player.start()

            _playbackState.value = VoicePlaybackState(
                activeMediaId = mediaId,
                isPlaying = true,
                currentPositionMs = player.currentPosition.toLong(),
                totalDurationMs = detectedDuration,
                speed = speed,
                isCompleted = false,
                chatId = if (isGhostChat) null else chatId,
                participantNxId = if (isGhostChat) null else participantNxId,
                peerName = if (isGhostChat) null else peerName,
                peerAvatarUrl = if (isGhostChat) null else peerAvatarUrl,
                isGroup = isGroup,
                isGhostChat = isGhostChat,
                isAudioFile = isAudioFile,
                trackTitle = if (isGhostChat) null else trackTitle
            )

            player.setOnCompletionListener {
                _playbackState.value = _playbackState.value.copy(
                    isPlaying = false,
                    currentPositionMs = 0L,
                    isCompleted = true
                )
                progressJob?.cancel()
                abandonAudioFocus()
                playNextInQueue()
            }

            startProgressPolling()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start playback for $pathOrUri", e)
            stopInternal()
        }
    }

    fun pause() {
        try {
            mediaPlayer?.let { player ->
                if (player.isPlaying) {
                    player.pause()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error pausing player", e)
        }
        progressJob?.cancel()
        _playbackState.value = _playbackState.value.copy(isPlaying = false)
        abandonAudioFocus()
    }

    fun resume() {
        try {
            mediaPlayer?.let { player ->
                requestAudioFocus()
                applySpeed(player, _playbackState.value.speed)
                player.start()
                _playbackState.value = _playbackState.value.copy(
                    isPlaying = true,
                    isCompleted = false
                )
                startProgressPolling()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error resuming player", e)
            stopInternal()
        }
    }

    fun seekTo(positionMs: Long) {
        val player = mediaPlayer ?: return
        val current = _playbackState.value
        val clamped = positionMs.coerceIn(0L, current.totalDurationMs)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                player.seekTo(clamped, MediaPlayer.SEEK_CLOSEST)
            } else {
                player.seekTo(clamped.toInt())
            }
            _playbackState.value = current.copy(
                currentPositionMs = clamped,
                isCompleted = false
            )
        } catch (e: Exception) {
            Log.w(TAG, "Error seeking player to $positionMs", e)
        }
    }

    fun cyclePlaybackSpeed() {
        val currentSpeed = _playbackState.value.speed
        val nextSpeed = when {
            currentSpeed < 1.25f -> 1.5f
            currentSpeed < 1.75f -> 2.0f
            else -> 1.0f
        }

        _playbackState.value = _playbackState.value.copy(speed = nextSpeed)
        mediaPlayer?.let { applySpeed(it, nextSpeed) }
    }

    private fun applySpeed(player: MediaPlayer, speed: Float) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val params = player.playbackParams ?: PlaybackParams()
                params.speed = speed
                player.playbackParams = params
            } catch (e: Exception) {
                Log.w(TAG, "Failed to set playback speed $speed", e)
            }
        }
    }

    private fun startProgressPolling() {
        progressJob?.cancel()
        progressJob = scope.launch(Dispatchers.Main) {
            while (isActive) {
                val player = mediaPlayer
                if (player != null && player.isPlaying) {
                    val currentPos = try { player.currentPosition.toLong() } catch (e: Exception) { 0L }
                    val dur = try { player.duration.toLong() } catch (e: Exception) { _playbackState.value.totalDurationMs }
                    val totalDur = if (dur > 0L) dur else _playbackState.value.totalDurationMs

                    _playbackState.value = _playbackState.value.copy(
                        currentPositionMs = currentPos,
                        totalDurationMs = totalDur,
                        isPlaying = true
                    )
                }
                delay(40L)
            }
        }
    }

    private fun requestAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .build()
                )
                .build()
            audioFocusRequest = req
            audioManager?.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            audioManager?.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        }
    }

    private fun abandonAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { audioManager?.abandonAudioFocusRequest(it) }
            audioFocusRequest = null
        } else {
            @Suppress("DEPRECATION")
            audioManager?.abandonAudioFocus(null)
        }
    }

    private fun stopInternal() {
        progressJob?.cancel()
        progressJob = null
        try {
            mediaPlayer?.apply {
                if (isPlaying) stop()
                reset()
                release()
            }
        } catch (ignored: Exception) {}
        mediaPlayer = null
        abandonAudioFocus()
    }

    fun release() {
        stopInternal()
        _playbackState.value = VoicePlaybackState()
    }
}
