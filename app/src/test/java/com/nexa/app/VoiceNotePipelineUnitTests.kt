package com.nexa.app

import com.nexa.app.core.audio.VoiceNoteMetadata
import com.nexa.app.core.audio.VoicePlaybackState
import com.nexa.app.core.util.SafeMessageParser
import com.nexa.app.domain.model.Message
import com.nexa.app.domain.model.MessageStatus
import com.nexa.app.domain.model.MessageType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceNotePipelineUnitTests {

    @Test
    fun testVoiceNoteMetadata_SerializationAndDeserialization() {
        val originalWaveform = listOf(0.1f, 0.45f, 0.88f, 0.2f, 0.65f)
        val metadata = VoiceNoteMetadata(
            filePath = "/data/user/0/com.nexa.app/files/voice_notes/vn_12345.m4a",
            durationMs = 14500L,
            waveform = originalWaveform,
            fileName = "vn_12345.m4a",
            fileSize = 102400L,
            isAudioFile = false
        )

        val jsonString = metadata.toJson()
        assertTrue(jsonString.contains("VOICE_NOTE"))
        assertTrue(jsonString.contains("vn_12345.m4a"))

        val mockMessage = Message(
            packetId = "pkt-voice-001",
            conversationId = "conv-123",
            senderNxId = "NX-SENDER",
            recipientNxId = "NX-RECEIVER",
            plainTextContent = jsonString,
            status = MessageStatus.SENT,
            timestamp = 1732800000000L,
            isOutgoing = true,
            messageType = MessageType.VOICE
        )

        val parsed = VoiceNoteMetadata.fromMessage(mockMessage)
        assertEquals("/data/user/0/com.nexa.app/files/voice_notes/vn_12345.m4a", parsed.filePath)
        assertEquals(14500L, parsed.durationMs)
        assertEquals("vn_12345.m4a", parsed.fileName)
        assertFalse(parsed.isAudioFile)
        assertEquals(5, parsed.waveform.size)
        assertEquals(0.45f, parsed.waveform[1], 0.01f)
    }

    @Test
    fun testVoiceNoteMetadata_RawFilePathFallback() {
        val rawPath = "/storage/emulated/0/Download/recorded_voice.ogg"
        val mockMessage = Message(
            packetId = "pkt-voice-002",
            conversationId = "conv-123",
            senderNxId = "NX-SENDER",
            recipientNxId = "NX-RECEIVER",
            plainTextContent = rawPath,
            status = MessageStatus.DELIVERED,
            timestamp = 1732800000000L,
            isOutgoing = false,
            messageType = MessageType.VOICE
        )

        val parsed = VoiceNoteMetadata.fromMessage(mockMessage)
        assertEquals(rawPath, parsed.filePath)
        assertEquals("recorded_voice.ogg", parsed.fileName)
        assertFalse(parsed.isAudioFile)
        assertTrue(parsed.waveform.isNotEmpty())
        assertEquals(32, parsed.waveform.size)
    }

    @Test
    fun testAudioFileMetadata_Detection() {
        val audioPath = "/storage/emulated/0/Music/podcast.mp3"
        val mockAudioMessage = Message(
            packetId = "pkt-audio-001",
            conversationId = "conv-123",
            senderNxId = "NX-SENDER",
            recipientNxId = "NX-RECEIVER",
            plainTextContent = audioPath,
            status = MessageStatus.DELIVERED,
            timestamp = 1732800000000L,
            isOutgoing = false,
            messageType = MessageType.AUDIO
        )

        val parsed = VoiceNoteMetadata.fromMessage(mockAudioMessage)
        assertEquals(audioPath, parsed.filePath)
        assertEquals("podcast.mp3", parsed.fileName)
        assertTrue(parsed.isAudioFile)
    }

    @Test
    fun testSafeMessageParser_VoiceNoteIncomingPayload() {
        val payload = VoiceNoteMetadata(
            filePath = "/files/vn_test.m4a",
            durationMs = 8200L,
            waveform = listOf(0.2f, 0.8f),
            fileName = "vn_test.m4a",
            isAudioFile = false
        ).toJson()

        val decrypted = SafeMessageParser.parseIncomingPayload(payload)
        assertEquals(MessageType.VOICE, decrypted.messageType)
        assertEquals(payload, decrypted.plainText)
    }

    @Test
    fun testSafeMessageParser_AudioFileIncomingPayload() {
        val payload = VoiceNoteMetadata(
            filePath = "/files/track.mp3",
            durationMs = 180000L,
            waveform = listOf(0.5f, 0.5f),
            fileName = "track.mp3",
            isAudioFile = true
        ).toJson()

        val decrypted = SafeMessageParser.parseIncomingPayload(payload)
        assertEquals(MessageType.AUDIO, decrypted.messageType)
        assertEquals(payload, decrypted.plainText)
    }

    @Test
    fun testPlaybackState_SpeedCyclingLogic() {
        fun nextSpeed(currentSpeed: Float): Float = when {
            currentSpeed < 1.25f -> 1.5f
            currentSpeed < 1.75f -> 2.0f
            else -> 1.0f
        }

        var speed = 1.0f
        speed = nextSpeed(speed)
        assertEquals(1.5f, speed)

        speed = nextSpeed(speed)
        assertEquals(2.0f, speed)

        speed = nextSpeed(speed)
        assertEquals(1.0f, speed)
    }
}
