package com.nexa.app.core.audio

import com.nexa.app.domain.model.Message
import com.nexa.app.domain.model.MessageType
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class VoiceNoteMetadata(
    val filePath: String,
    val durationMs: Long,
    val waveform: List<Float>,
    val fileName: String? = null,
    val fileSize: Long = 0L,
    val isAudioFile: Boolean = false
) {
    fun toJson(): String {
        return JSONObject().apply {
            put("type", if (isAudioFile) "AUDIO_FILE" else "VOICE_NOTE")
            put("filePath", filePath)
            put("durationMs", durationMs)
            put("waveform", JSONArray(waveform))
            fileName?.let { put("fileName", it) }
            put("fileSize", fileSize)
            put("isAudioFile", isAudioFile)
        }.toString()
    }

    companion object {
        private const val DEFAULT_BAR_COUNT = 32

        fun fromMessage(message: Message, fallbackAttachmentPath: String? = null): VoiceNoteMetadata {
            val content = message.plainTextContent.trim()
            val isAudioType = message.messageType == MessageType.AUDIO

            // 1. Try JSON parsing
            if (content.startsWith("{") && content.endsWith("}")) {
                try {
                    val json = JSONObject(content)
                    val path = json.optString("filePath").ifBlank { json.optString("path") }
                    val resolvedPath = path.ifBlank { fallbackAttachmentPath.orEmpty() }
                    val duration = json.optLong("durationMs", 0L)
                    val isAudio = json.optBoolean("isAudioFile", isAudioType)
                    val name = json.optString("fileName").takeIf { it.isNotBlank() }
                    val size = json.optLong("fileSize", 0L)

                    val jsonWaveform = mutableListOf<Float>()
                    val waveArray = json.optJSONArray("waveform")
                    if (waveArray != null) {
                        for (i in 0 until waveArray.length()) {
                            jsonWaveform.add(waveArray.optDouble(i, 0.15).toFloat())
                        }
                    }

                    val finalWaveform = if (jsonWaveform.isNotEmpty()) {
                        jsonWaveform
                    } else {
                        generateDefaultWaveform(DEFAULT_BAR_COUNT, resolvedPath.hashCode())
                    }

                    return VoiceNoteMetadata(
                        filePath = resolvedPath,
                        durationMs = duration,
                        waveform = finalWaveform,
                        fileName = name ?: File(resolvedPath).name.takeIf { resolvedPath.isNotBlank() },
                        fileSize = size,
                        isAudioFile = isAudio
                    )
                } catch (ignored: Exception) {}
            }

            // 2. Direct path or URI
            val candidatePath = if (content.startsWith("/") || content.startsWith("file://") || content.startsWith("content://")) {
                content
            } else {
                fallbackAttachmentPath.orEmpty()
            }

            val defaultName = if (candidatePath.isNotBlank()) File(candidatePath).name else if (isAudioType) "Audio File" else "Voice Note"
            return VoiceNoteMetadata(
                filePath = candidatePath,
                durationMs = 0L,
                waveform = generateDefaultWaveform(DEFAULT_BAR_COUNT, message.packetId.hashCode()),
                fileName = defaultName,
                fileSize = if (candidatePath.isNotBlank()) File(candidatePath).length() else 0L,
                isAudioFile = isAudioType
            )
        }

        fun generateDefaultWaveform(count: Int, seed: Int = 42): List<Float> {
            val random = java.util.Random(seed.toLong())
            return List(count) { idx ->
                val base = kotlin.math.sin(idx.toDouble() / count * Math.PI).toFloat()
                val jitter = (random.nextFloat() * 0.4f) - 0.2f
                (0.18f + base * 0.65f + jitter).coerceIn(0.12f, 0.95f)
            }
        }
    }
}
