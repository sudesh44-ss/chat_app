package com.nexa.app.core.transport

import com.nexa.app.core.proto.PacketType
import com.nexa.app.data.transport.MediaAttachmentKind

/**
 * Classifies a wire payload so text-only transports can hard-reject anything that is not text.
 */
enum class WirePayloadKind(val isTextOnly: Boolean) {
    /** Signed Double Ratchet chat envelope (text only). */
    TEXT_MESSAGE(true),

    /** Any file/media attachment (Image, Video, Voice Note, Audio, PDF, Document, Archive, other). */
    FILE_MEDIA(false)
}

/**
 * Thrown when file/media bytes are offered to a text-only transport (Carrier SMS or Nearby Mesh).
 * File/media traffic must exclusively use the Internet pipeline:
 * WebRTC P2P DataChannel -> AES-256-GCM encrypted Cloudflare R2 signed-URL fallback.
 */
class NonTextPayloadRejectedException(message: String) : SecurityException(message)

/**
 * Wire payload wrapper that carries its payload kind explicitly.
 *
 * Text-only transports (`SmsTransport`, `MeshTransport`, `NearbyMeshManager`) accept only
 * [WirePayloadKind.TEXT_MESSAGE] payloads, so a file/media payload can never be smuggled into
 * SMS or Bluetooth/Wi-Fi Mesh routing even when the user selected `SMS` or `Mesh` in the UI.
 */
class TransportWirePayload private constructor(
    val kind: WirePayloadKind,
    val wireBytes: ByteArray,
    val mediaKind: MediaAttachmentKind? = null
) {
    val isTextOnly: Boolean get() = kind.isTextOnly

    companion object {
        fun text(wireBytes: ByteArray): TransportWirePayload =
            TransportWirePayload(WirePayloadKind.TEXT_MESSAGE, wireBytes)

        fun file(wireBytes: ByteArray, mediaKind: MediaAttachmentKind): TransportWirePayload =
            TransportWirePayload(WirePayloadKind.FILE_MEDIA, wireBytes, mediaKind)
    }
}

/**
 * Single source of truth for the Internet-only hard lock on files & media.
 */
object TransportPayloadGuard {

    const val INTERNET_ONLY_MESSAGE: String =
        "Files and media are Internet-only (WebRTC P2P DataChannel or encrypted Cloudflare R2 fallback). SMS and Nearby Mesh are text-only transports."

    /** Rejects any non-text payload before it can reach a text-only transport. */
    fun requireTextOnly(transportName: String, payload: TransportWirePayload) {
        if (!payload.isTextOnly) {
            throw NonTextPayloadRejectedException(
                "$transportName is a text-only transport; ${payload.mediaKind ?: "file/media"} payloads are rejected. $INTERNET_ONLY_MESSAGE"
            )
        }
    }

    /** Rejects any file/media payload kind before it can reach a text-only transport. */
    fun requireTextOnly(transportName: String, payloadKind: WirePayloadKind) {
        if (!payloadKind.isTextOnly) {
            throw NonTextPayloadRejectedException(
                "$transportName is a text-only transport; $payloadKind payloads are rejected. $INTERNET_ONLY_MESSAGE"
            )
        }
    }

    /** Rejects non-chat packet types (callers must supply the decoded packet type when available). */
    fun requireTextPacket(transportName: String, packetType: PacketType) {
        if (packetType != PacketType.PACKET_MESSAGE) {
            throw NonTextPayloadRejectedException(
                "$transportName accepts only PACKET_MESSAGE (text) payloads; $packetType rejected. $INTERNET_ONLY_MESSAGE"
            )
        }
    }

    /** True when [payloadKind] may be routed over a text-only transport. */
    fun isTextOnlyAllowed(payloadKind: WirePayloadKind): Boolean = payloadKind.isTextOnly

    /** Classifies a file name into a media attachment kind for the Internet-only policy. */
    fun classifyMediaKind(fileName: String): MediaAttachmentKind = MediaAttachmentKind.fromFileName(fileName)
}
