package com.nexa.app

import com.nexa.app.core.media.DynamicIslandMediaArbitrator
import com.nexa.app.core.media.DynamicIslandSourceType
import com.nexa.app.core.media.NexaVoiceMediaInfo
import com.nexa.app.core.media.SystemMediaSessionInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DynamicIslandMediaPriorityUnitTests {

    private fun sampleSpotifySession(isPlaying: Boolean = true): SystemMediaSessionInfo =
        SystemMediaSessionInfo(
            sessionTokenKey = "spotify-token-1",
            packageName = "com.spotify.music",
            appDisplayName = "Spotify",
            title = "Midnight City",
            artist = "M83",
            isPlaying = isPlaying,
            positionMs = 42_000L,
            durationMs = 244_000L,
            playbackSpeed = 1.0f,
            canSeek = true,
            canSkipNext = true,
            canSkipPrevious = true
        )

    @Test
    fun `active voice note takes Priority 1 over active Spotify session`() {
        val voice = NexaVoiceMediaInfo(
            mediaId = "pkt-voice-1",
            isPlaying = true,
            currentPositionMs = 5_200L,
            totalDurationMs = 18_000L,
            speed = 1.5f,
            isCompleted = false,
            chatId = "chat_rahul",
            participantNxId = "NX-RAHUL",
            peerName = "Rahul Verma",
            peerAvatarUrl = "https://cdn.nexa.app/avatars/rahul.png",
            isGhostChat = false
        )

        val result = DynamicIslandMediaArbitrator.arbitrate(
            voiceInfo = voice,
            systemSession = sampleSpotifySession(isPlaying = true),
            hasNotificationAccess = true
        )

        assertEquals(DynamicIslandSourceType.VOICE_NOTE, result.sourceType)
        assertTrue(result.isPlaying)
        assertEquals("Rahul Verma", result.title)
        assertEquals("Voice Note · Rahul Verma", result.subtitle)
        assertEquals("NEXA Voice Note", result.sourceLabel)
        assertEquals(1.5f, result.playbackSpeed)
        assertEquals("chat_rahul", result.chatId)
        assertTrue(result.canOpenChat)
        assertFalse(result.isGhostChat)
        assertFalse(result.canSkipNext)
    }

    @Test
    fun `paused non-completed voice note retains Priority 1`() {
        val voice = NexaVoiceMediaInfo(
            mediaId = "pkt-voice-2",
            isPlaying = false,
            currentPositionMs = 9_500L,
            totalDurationMs = 25_000L,
            speed = 2.0f,
            isCompleted = false,
            chatId = "chat_ananya",
            participantNxId = "NX-ANANYA",
            peerName = "Ananya"
        )

        val result = DynamicIslandMediaArbitrator.arbitrate(
            voiceInfo = voice,
            systemSession = sampleSpotifySession(isPlaying = true),
            hasNotificationAccess = true
        )

        assertEquals(DynamicIslandSourceType.VOICE_NOTE, result.sourceType)
        assertFalse(result.isPlaying)
        assertEquals(9_500L, result.currentPositionMs)
        assertEquals(2.0f, result.playbackSpeed)
        assertEquals("Ananya", result.title)
    }

    @Test
    fun `completed voice note falls back to Priority 2 System Media`() {
        val completedVoice = NexaVoiceMediaInfo(
            mediaId = "pkt-voice-3",
            isPlaying = false,
            currentPositionMs = 0L,
            totalDurationMs = 14_000L,
            speed = 1.0f,
            isCompleted = true,
            chatId = "chat_rahul",
            peerName = "Rahul Verma"
        )

        val result = DynamicIslandMediaArbitrator.arbitrate(
            voiceInfo = completedVoice,
            systemSession = sampleSpotifySession(isPlaying = true),
            hasNotificationAccess = true
        )

        assertEquals(DynamicIslandSourceType.SYSTEM_MEDIA, result.sourceType)
        assertEquals("Spotify", result.sourceLabel)
        assertEquals("Midnight City", result.title)
        assertEquals("M83", result.subtitle)
        assertTrue(result.canSkipNext)
        assertTrue(result.canSkipPrevious)
        assertTrue(result.canSeek)
    }

    @Test
    fun `ghost chat voice note masks peer identity, avatar, and chat link`() {
        val ghostVoice = NexaVoiceMediaInfo(
            mediaId = "pkt-ghost-1",
            isPlaying = true,
            currentPositionMs = 3_000L,
            totalDurationMs = 12_000L,
            chatId = "ghost_NX-SECRET",
            participantNxId = "NX-SECRET",
            peerName = "Secret Friend",
            peerAvatarUrl = "https://cdn.nexa.app/avatars/secret.png",
            isGhostChat = false // Verify ghost_ prefix detection also enforces masking
        )

        val result = DynamicIslandMediaArbitrator.arbitrate(
            voiceInfo = ghostVoice,
            systemSession = null,
            hasNotificationAccess = true
        )

        assertEquals(DynamicIslandSourceType.VOICE_NOTE, result.sourceType)
        assertTrue(result.isGhostChat)
        assertEquals(DynamicIslandMediaArbitrator.GHOST_TITLE, result.title)
        assertEquals(DynamicIslandMediaArbitrator.GHOST_SUBTITLE, result.subtitle)
        assertNull(result.avatarUrl)
        assertNull(result.chatId)
        assertNull(result.participantNxId)
        assertNull(result.peerName)
        assertFalse(result.canOpenChat)
    }

    @Test
    fun `audio file message shows track title and sender subtitle`() {
        val audioMessage = NexaVoiceMediaInfo(
            mediaId = "pkt-audio-1",
            isPlaying = true,
            currentPositionMs = 12_000L,
            totalDurationMs = 180_000L,
            chatId = "chat_studio",
            participantNxId = "NX-STUDIO",
            peerName = "Kabir",
            isAudioFile = true,
            trackTitle = "demo_mix_final.mp3"
        )

        val result = DynamicIslandMediaArbitrator.arbitrate(
            voiceInfo = audioMessage,
            systemSession = null,
            hasNotificationAccess = false
        )

        assertEquals(DynamicIslandSourceType.VOICE_NOTE, result.sourceType)
        assertEquals("demo_mix_final.mp3", result.title)
        assertEquals("Audio Message · Kabir", result.subtitle)
        assertTrue(result.isAudioFile)
        assertTrue(result.canOpenChat)
    }

    @Test
    fun `idle state with missing notification permission surfaces onboarding CTA cleanly`() {
        val result = DynamicIslandMediaArbitrator.arbitrate(
            voiceInfo = null,
            systemSession = null,
            hasNotificationAccess = false
        )

        assertEquals(DynamicIslandSourceType.IDLE, result.sourceType)
        assertEquals(DynamicIslandMediaArbitrator.IDLE_TITLE, result.title)
        assertFalse(result.isPlaying)
        assertFalse(result.hasNotificationAccess)
        assertTrue(result.subtitle.contains("System Music Sync"))
    }

    @Test
    fun `duration formatter handles mm_ss and hh_mm_ss`() {
        assertEquals("0:00", DynamicIslandMediaArbitrator.formatDuration(0L))
        assertEquals("0:14", DynamicIslandMediaArbitrator.formatDuration(14_200L))
        assertEquals("2:34", DynamicIslandMediaArbitrator.formatDuration(154_000L))
        assertEquals("1:02:05", DynamicIslandMediaArbitrator.formatDuration(3_725_000L))
    }
}
