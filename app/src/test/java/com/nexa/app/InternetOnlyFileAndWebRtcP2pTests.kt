package com.nexa.app

import com.nexa.app.core.transport.NonTextPayloadRejectedException
import com.nexa.app.core.transport.TransportPayloadGuard
import com.nexa.app.core.transport.TransportWirePayload
import com.nexa.app.core.transport.WirePayloadKind
import com.nexa.app.core.proto.PacketType
import com.nexa.app.data.transport.MediaAttachmentKind
import com.nexa.app.data.transport.OutboundRoute
import com.nexa.app.data.transport.TransportRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.charset.StandardCharsets

/**
 * Hard-lock verification that EVERY file/media attachment is Internet-only.
 *
 * Files (Image, Video <= 100 MB, Voice Note, Audio, PDF, Document, Archive, APK/ZIP, anything else)
 * must never traverse the text-only transports (`SmsTransport` / `NearbyMeshManager`), even when the
 * chat route selector is set to `SMS` or `Mesh`.
 */
class InternetOnlyFileAndWebRtcP2pTests {

    private val textOnlyTransports = listOf("Carrier Data SMS", "Nearby Mesh")

    // =========================================================================
    // 1. Compile-time tagging: only text payloads pass the guard
    // =========================================================================

    @Test
    fun textEnvelope_passesTextOnlyGuardOnEveryTextTransport() {
        val envelopeBytes = "{\"type\":\"MESSAGE\"}".toByteArray(StandardCharsets.UTF_8)
        val payload = TransportWirePayload.text(envelopeBytes)

        assertEquals(WirePayloadKind.TEXT_MESSAGE, payload.kind)
        assertTrue(payload.isTextOnly)
        assertTrue(payload.wireBytes.contentEquals(envelopeBytes))
        assertNull(payload.mediaKind)

        forTransport(textOnlyTransports) { transport ->
            TransportPayloadGuard.requireTextOnly(transport, payload)
        }
    }

    @Test
    fun everyMediaKind_isRejectedBySmsAndMeshEntryGuards() {
        val fileBytes = ByteArray(4096) { (it % 251).toByte() }

        for (kind in MediaAttachmentKind.entries) {
            val payload = TransportWirePayload.file(fileBytes, kind)
            assertEquals(WirePayloadKind.FILE_MEDIA, payload.kind)
            assertFalse(payload.isTextOnly)
            assertEquals(kind, payload.mediaKind)

            for (transport in textOnlyTransports) {
                try {
                    TransportPayloadGuard.requireTextOnly(transport, payload)
                    fail("$kind payload must be rejected by $transport")
                } catch (expected: NonTextPayloadRejectedException) {
                    assertTrue(
                        "Rejection message must state the Internet-only rule",
                        expected.message.orEmpty().contains("Internet-only")
                    )
                    assertTrue(expected.message.orEmpty().contains(transport))
                }
            }
        }
    }

    @Test
    fun nonTextPacketTypes_areRejectedBeforeReachingSmsOrMesh() {
        for (transport in textOnlyTransports) {
            // Chat text is the only accepted wire packet type on these transports.
            TransportPayloadGuard.requireTextPacket(transport, PacketType.PACKET_MESSAGE)

            val rejected = listOf(
                PacketType.PACKET_SIGNALING,
                PacketType.PACKET_TYPING,
                PacketType.PACKET_PRESENCE,
                PacketType.PACKET_UNKNOWN
            )
            for (type in rejected) {
                try {
                    TransportPayloadGuard.requireTextPacket(transport, type)
                    fail("$type must be rejected by $transport")
                } catch (expected: NonTextPayloadRejectedException) {
                    assertTrue(expected.message.orEmpty().contains(transport))
                }
            }
        }
    }

    // =========================================================================
    // 2. Routing policy: SMS / Mesh selections are overridden to INTERNET
    // =========================================================================

    @Test
    fun everyMediaKind_forcesInternetRegardlessOfSelectedRoute() {
        for (kind in MediaAttachmentKind.entries) {
            val fromSms = TransportRouter.enforceFileMediaInternetOnly(OutboundRoute.DATA_SMS, kind)
            assertEquals(OutboundRoute.INTERNET, fromSms.effectiveRoute)
            assertEquals(OutboundRoute.DATA_SMS, fromSms.overriddenFrom)

            val fromMesh = TransportRouter.enforceFileMediaInternetOnly(OutboundRoute.BLE_MESH, kind)
            assertEquals(OutboundRoute.INTERNET, fromMesh.effectiveRoute)
            assertEquals(OutboundRoute.BLE_MESH, fromMesh.overriddenFrom)

            val fromInternet = TransportRouter.enforceFileMediaInternetOnly(OutboundRoute.INTERNET, kind)
            assertEquals(OutboundRoute.INTERNET, fromInternet.effectiveRoute)
            assertNull(fromInternet.overriddenFrom)
        }
    }

    @Test
    fun attachmentClassifier_coversAllRequestedFileFamilies() {
        assertEquals(MediaAttachmentKind.IMAGE, MediaAttachmentKind.fromFileName("holiday.JPG"))
        assertEquals(MediaAttachmentKind.VIDEO, MediaAttachmentKind.fromFileName("clip_100mb.mp4"))
        assertEquals(MediaAttachmentKind.VOICE_NOTE, MediaAttachmentKind.fromFileName("voice_2026.ogg"))
        assertEquals(MediaAttachmentKind.AUDIO, MediaAttachmentKind.fromFileName("song.mp3"))
        assertEquals(MediaAttachmentKind.PDF, MediaAttachmentKind.fromFileName("report.pdf"))
        assertEquals(MediaAttachmentKind.DOCUMENT, MediaAttachmentKind.fromFileName("notes.docx"))
        assertEquals(MediaAttachmentKind.DOCUMENT, MediaAttachmentKind.fromFileName("sheet.xlsx"))
        assertEquals(MediaAttachmentKind.ARCHIVE, MediaAttachmentKind.fromFileName("backup.zip"))
        assertEquals(MediaAttachmentKind.ARCHIVE, MediaAttachmentKind.fromFileName("nexa.apk"))
        assertEquals(MediaAttachmentKind.ANY_FILE, MediaAttachmentKind.fromFileName("payload.bin"))
        assertEquals(MediaAttachmentKind.ANY_FILE, MediaAttachmentKind.fromFileName("no_extension"))

        // Every classification is still capped by the Internet-only policy.
        val sampleNames = listOf(
            "holiday.JPG", "clip_100mb.mp4", "voice_2026.ogg", "song.mp3",
            "report.pdf", "notes.docx", "backup.zip", "nexa.apk", "payload.bin"
        )
        for (name in sampleNames) {
            val kind = TransportPayloadGuard.classifyMediaKind(name)
            assertEquals(
                OutboundRoute.INTERNET,
                TransportRouter.enforceFileMediaInternetOnly(OutboundRoute.BLE_MESH, kind).effectiveRoute
            )
            assertEquals(
                OutboundRoute.INTERNET,
                TransportRouter.enforceFileMediaInternetOnly(OutboundRoute.DATA_SMS, kind).effectiveRoute
            )
        }
    }

    private inline fun forTransport(transports: List<String>, block: (String) -> Unit) {
        transports.forEach(block)
    }
}
