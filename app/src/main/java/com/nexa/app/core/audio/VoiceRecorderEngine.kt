package com.nexa.app.core.audio

import android.content.Context
import android.media.MediaMetadataRetriever
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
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
import kotlin.math.max

data class VoiceRecordingResult(
    val audioFile: File,
    val durationMs: Long,
    val waveform: List<Float>
)

enum class RecordingStatus {
    IDLE,
    RECORDING,
    PAUSED,
    LOCKED
}

class VoiceRecorderEngine(private val context: Context) {

    companion object {
        private const val TAG = "VoiceRecorderEngine"
        private const val SAMPLE_INTERVAL_MS = 60L
        private const val LIVE_WAVEFORM_BAR_COUNT = 28
        private const val FINAL_WAVEFORM_BAR_COUNT = 32
        private const val MIN_RECORDING_DURATION_MS = 600L
    }

    private val scope = CoroutineScope(Dispatchers.Main + Job())
    private var mediaRecorder: MediaRecorder? = null
    private var currentOutputFile: File? = null

    private var samplingJob: Job? = null
    private var startTimeMillis: Long = 0L
    private var pausedDurationMillis: Long = 0L
    private var pauseStartTimeMillis: Long = 0L

    private val rawAmplitudes = mutableListOf<Float>()

    private val _status = MutableStateFlow(RecordingStatus.IDLE)
    val status: StateFlow<RecordingStatus> = _status.asStateFlow()

    private val _elapsedMillis = MutableStateFlow(0L)
    val elapsedMillis: StateFlow<Long> = _elapsedMillis.asStateFlow()

    private val _liveWaveform = MutableStateFlow<List<Float>>(List(LIVE_WAVEFORM_BAR_COUNT) { 0.1f })
    val liveWaveform: StateFlow<List<Float>> = _liveWaveform.asStateFlow()

    fun startRecording(customOutputFile: File? = null): Boolean {
        if (_status.value != RecordingStatus.IDLE) {
            cancelRecording()
        }

        return try {
            val voiceDir = File(context.filesDir, "voice_notes").apply {
                if (!exists()) mkdirs()
            }
            val targetFile = customOutputFile ?: File(voiceDir, "vn_${System.currentTimeMillis()}.m4a")
            currentOutputFile = targetFile

            val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }

            recorder.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioEncodingBitRate(128000)
                setAudioSamplingRate(44100)
                setOutputFile(targetFile.absolutePath)
                prepare()
                start()
            }

            mediaRecorder = recorder
            startTimeMillis = SystemClock.elapsedRealtime()
            pausedDurationMillis = 0L
            pauseStartTimeMillis = 0L
            rawAmplitudes.clear()

            _status.value = RecordingStatus.RECORDING
            _elapsedMillis.value = 0L
            _liveWaveform.value = List(LIVE_WAVEFORM_BAR_COUNT) { 0.1f }

            startSamplingLoop()
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start audio recording", e)
            cleanupRecorder()
            _status.value = RecordingStatus.IDLE
            false
        }
    }

    fun lockRecording() {
        if (_status.value == RecordingStatus.RECORDING) {
            _status.value = RecordingStatus.LOCKED
        }
    }

    fun pauseRecording(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val currentStatus = _status.value
        if (currentStatus != RecordingStatus.RECORDING && currentStatus != RecordingStatus.LOCKED) return false

        return try {
            mediaRecorder?.pause()
            pauseStartTimeMillis = SystemClock.elapsedRealtime()
            samplingJob?.cancel()
            _status.value = RecordingStatus.PAUSED
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pause recording", e)
            false
        }
    }

    fun resumeRecording(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        if (_status.value != RecordingStatus.PAUSED) return false

        return try {
            mediaRecorder?.resume()
            if (pauseStartTimeMillis > 0L) {
                pausedDurationMillis += SystemClock.elapsedRealtime() - pauseStartTimeMillis
                pauseStartTimeMillis = 0L
            }
            _status.value = RecordingStatus.LOCKED
            startSamplingLoop()
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to resume recording", e)
            false
        }
    }

    fun stopRecording(): VoiceRecordingResult? {
        val currentStatus = _status.value
        if (currentStatus == RecordingStatus.IDLE) return null

        samplingJob?.cancel()
        val file = currentOutputFile
        var duration = _elapsedMillis.value

        try {
            mediaRecorder?.apply {
                try {
                    stop()
                } catch (e: RuntimeException) {
                    Log.w(TAG, "MediaRecorder stop failed, short audio sample", e)
                }
                release()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping recorder", e)
        } finally {
            mediaRecorder = null
        }

        _status.value = RecordingStatus.IDLE

        if (file == null || !file.exists() || file.length() == 0L || duration < MIN_RECORDING_DURATION_MS) {
            Log.w(TAG, "Recording discarded: too short or empty file")
            file?.delete()
            currentOutputFile = null
            _elapsedMillis.value = 0L
            return null
        }

        // Try extracting accurate audio duration from file metadata
        try {
            val retriever = MediaMetadataRetriever()
            retriever.setDataSource(file.absolutePath)
            val durStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            val parsedDur = durStr?.toLongOrNull()
            if (parsedDur != null && parsedDur > 0L) {
                duration = parsedDur
            }
            retriever.release()
        } catch (ignored: Exception) {}

        val finalWaveform = buildFinalWaveform(rawAmplitudes, FINAL_WAVEFORM_BAR_COUNT)
        currentOutputFile = null
        _elapsedMillis.value = 0L

        return VoiceRecordingResult(
            audioFile = file,
            durationMs = duration,
            waveform = finalWaveform
        )
    }

    fun cancelRecording() {
        samplingJob?.cancel()
        cleanupRecorder()
        currentOutputFile?.let {
            if (it.exists()) it.delete()
        }
        currentOutputFile = null
        rawAmplitudes.clear()
        _status.value = RecordingStatus.IDLE
        _elapsedMillis.value = 0L
        _liveWaveform.value = List(LIVE_WAVEFORM_BAR_COUNT) { 0.1f }
    }

    private fun startSamplingLoop() {
        samplingJob?.cancel()
        samplingJob = scope.launch(Dispatchers.Default) {
            while (isActive) {
                val currentRealtime = SystemClock.elapsedRealtime()
                val activeElapsed = if (_status.value == RecordingStatus.PAUSED) {
                    _elapsedMillis.value
                } else {
                    max(0L, currentRealtime - startTimeMillis - pausedDurationMillis)
                }
                _elapsedMillis.value = activeElapsed

                val amp = try {
                    mediaRecorder?.maxAmplitude ?: 0
                } catch (e: Exception) {
                    0
                }

                // Normalize amplitude: clamp between 0.08 and 1.0f
                val normalized = (amp.toFloat() / 28000f).coerceIn(0.08f, 1.0f)
                rawAmplitudes.add(normalized)

                val recentWindow = rawAmplitudes.takeLast(LIVE_WAVEFORM_BAR_COUNT)
                val padded = if (recentWindow.size < LIVE_WAVEFORM_BAR_COUNT) {
                    List(LIVE_WAVEFORM_BAR_COUNT - recentWindow.size) { 0.1f } + recentWindow
                } else {
                    recentWindow
                }
                _liveWaveform.value = padded

                delay(SAMPLE_INTERVAL_MS)
            }
        }
    }

    private fun cleanupRecorder() {
        try {
            mediaRecorder?.apply {
                try {
                    stop()
                } catch (ignored: Exception) {}
                release()
            }
        } catch (ignored: Exception) {}
        mediaRecorder = null
    }

    private fun buildFinalWaveform(samples: List<Float>, targetBarCount: Int): List<Float> {
        if (samples.isEmpty()) {
            return generatePleasingDefaultWaveform(targetBarCount)
        }

        if (samples.size <= targetBarCount) {
            val result = samples.toMutableList()
            while (result.size < targetBarCount) {
                result.add(0.12f)
            }
            return result
        }

        val bars = mutableListOf<Float>()
        val bucketSize = samples.size.toDouble() / targetBarCount.toDouble()

        for (i in 0 until targetBarCount) {
            val startIdx = (i * bucketSize).toInt().coerceIn(0, samples.lastIndex)
            val endIdx = ((i + 1) * bucketSize).toInt().coerceIn(startIdx + 1, samples.size)
            val subList = samples.subList(startIdx, endIdx)
            val avg = if (subList.isNotEmpty()) subList.average().toFloat() else 0.15f
            val barVal = avg.coerceIn(0.1f, 1.0f)
            bars.add(barVal)
        }

        return bars
    }

    private fun generatePleasingDefaultWaveform(count: Int): List<Float> {
        return List(count) { idx ->
            val factor = kotlin.math.sin(idx.toDouble() / count * Math.PI).toFloat()
            (0.15f + factor * 0.75f).coerceIn(0.12f, 0.95f)
        }
    }
}
