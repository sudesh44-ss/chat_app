package com.nexa.app.core.qr

import com.nexa.app.core.crypto.Ed25519Signer
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Encodes and decodes self-contained `nx://add` URIs with Ed25519 digital signatures.
 *
 * Wire Scheme:
 * nx://add?v={version}&id={nx_id}&name={display_name}&ik={ed25519_pubkey}&pk={x25519_pubkey}&peer={ble_peer_id}&sig={ed25519_sig}&exp={epoch_sec}
 */
object QrPayloadCodec {

    const val SCHEME = "nx"
    const val HOST = "add"

    fun encode(payload: QrPeerPayload, privateSigningKey: ByteArray): String {
        val rawDataToSign = payload.toCanonicalString()
        val signature = Ed25519Signer.sign(rawDataToSign.toByteArray(Charsets.UTF_8), privateSigningKey)
        val signatureHex = signature.joinToString("") { "%02x".format(it) }

        val params = StringBuilder()
        params.append("v=").append(payload.version)
        params.append("&id=").append(URLEncoder.encode(payload.nxId.trim(), "UTF-8"))
        params.append("&name=").append(URLEncoder.encode(payload.displayName.trim(), "UTF-8"))
        params.append("&ik=").append(URLEncoder.encode(payload.identityPubKeyHex.trim().lowercase(), "UTF-8"))
        params.append("&pk=").append(URLEncoder.encode(payload.dhPubKeyHex.trim().lowercase(), "UTF-8"))
        params.append("&peer=").append(URLEncoder.encode(payload.blePeerId.trim(), "UTF-8"))
        params.append("&sig=").append(URLEncoder.encode(signatureHex, "UTF-8"))

        payload.expiresAtEpochSec?.let {
            params.append("&exp=").append(it)
        }

        return "$SCHEME://$HOST?$params"
    }

    fun decode(rawUriString: String): QrPeerPayload? {
        return try {
            val prefix = "$SCHEME://$HOST?"
            if (!rawUriString.startsWith(prefix)) return null

            val queryString = rawUriString.removePrefix(prefix)
            val params = queryString.split("&").mapNotNull { part ->
                val pair = part.split("=", limit = 2)
                if (pair.size == 2) {
                    val key = URLDecoder.decode(pair[0], "UTF-8")
                    val value = URLDecoder.decode(pair[1], "UTF-8")
                    key to value
                } else {
                    null
                }
            }.toMap()

            val id = params["id"]?.trim() ?: return null
            val name = params["name"]?.trim() ?: return null
            val ik = params["ik"]?.trim()?.lowercase()
            val pk = params["pk"]?.trim()?.lowercase()
            val peer = params["peer"]?.trim() ?: return null
            val sig = params["sig"]?.trim()?.lowercase() ?: return null
            val exp = params["exp"]?.toLongOrNull()
            val v = params["v"]?.toIntOrNull() ?: if (ik != null) 1 else 0

            val identityKey = ik ?: pk ?: return null
            val dhKey = pk ?: ik ?: return null

            QrPeerPayload(
                nxId = id,
                displayName = name,
                identityPubKeyHex = identityKey,
                dhPubKeyHex = dhKey,
                blePeerId = peer,
                expiresAtEpochSec = exp,
                signatureHex = sig,
                version = v
            )
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Extracts a normalized NX-ID from any supported NEXA QR format:
     * - `nx://add?...&id=NX-XXXX`
     * - `nexa://user?id=NX-XXXX`
     * - `nexa://user/NX-XXXX`
     * - Raw `NX-XXXX`
     */
    fun extractNxIdFromQrText(rawText: String): String? {
        val trimmed = rawText.trim()
        if (trimmed.isBlank()) return null

        decode(trimmed)?.let { return it.nxId.trim().uppercase() }

        val parsedUri = runCatching { java.net.URI(trimmed) }.getOrNull()
        if (parsedUri != null &&
            parsedUri.scheme.equals("nexa", ignoreCase = true) &&
            parsedUri.host.equals("user", ignoreCase = true)
        ) {
            val queryId = parsedUri.rawQuery
                ?.split("&")
                ?.firstNotNullOfOrNull { part ->
                    val kv = part.split("=", limit = 2)
                    if (kv.size == 2 && kv[0].equals("id", ignoreCase = true)) {
                        URLDecoder.decode(kv[1], "UTF-8").trim()
                    } else null
                }
            if (!queryId.isNullOrBlank()) return queryId.uppercase()
            val pathSegment = parsedUri.path?.trim('/')?.substringAfterLast('/')?.trim()
            if (!pathSegment.isNullOrBlank()) return pathSegment.uppercase()
        }

        val upper = trimmed.uppercase()
        if (Regex("^NX-[A-Z0-9]{4,32}$").matches(upper)) {
            return upper
        }
        return null
    }
}
