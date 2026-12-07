package com.nexa.app.data.transport

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.telephony.ServiceState
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.nexa.app.core.crypto.EncryptedEnvelope
import com.nexa.app.core.transport.TransportWirePayload
import com.nexa.app.data.local.preferences.TransportRouteMode
import com.nexa.app.domain.model.TransportType

enum class OutboundRoute { INTERNET, DATA_SMS, BLE_MESH }

/**
 * Every non-text attachment kind supported by NEXA. All of them are Internet-only for transport.
 */
enum class MediaAttachmentKind {
    IMAGE,
    VIDEO,
    VOICE_NOTE,
    AUDIO,
    PDF,
    DOCUMENT,
    ARCHIVE,
    ANY_FILE;

    companion object {
        private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif")
        private val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "mov", "avi", "webm", "3gp", "m4v", "ts")
        private val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac", "ogg", "opus", "wav", "flac", "amr")
        private val VOICE_EXTENSIONS = setOf("ogg", "opus", "m4a", "amr", "aac")
        private val PDF_EXTENSIONS = setOf("pdf")
        private val DOCUMENT_EXTENSIONS = setOf(
            "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "rtf", "csv", "odt", "ods", "odp", "md"
        )
        private val ARCHIVE_EXTENSIONS = setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "apk", "apks", "aab")

        /**
         * Best-effort classification by file extension; unknown types fall back to [ANY_FILE].
         * Used to label the Internet-only policy decision for every attachment.
         */
        fun fromFileName(fileName: String): MediaAttachmentKind {
            val ext = fileName.substringAfterLast('.', "").lowercase().trim()
            return when {
                ext.isEmpty() -> ANY_FILE
                ext in IMAGE_EXTENSIONS -> IMAGE
                ext in VIDEO_EXTENSIONS -> VIDEO
                ext in PDF_EXTENSIONS -> PDF
                ext in ARCHIVE_EXTENSIONS -> ARCHIVE
                ext in DOCUMENT_EXTENSIONS -> DOCUMENT
                ext in VOICE_EXTENSIONS -> VOICE_NOTE
                ext in AUDIO_EXTENSIONS -> AUDIO
                else -> ANY_FILE
            }
        }
    }
}

data class MediaRoutePolicyResult(
    val effectiveRoute: OutboundRoute,
    val overriddenFrom: OutboundRoute? = null,
    val reason: String
)

data class SmsCapabilityState(
    val hasSendPermission: Boolean = false,
    val isSimReady: Boolean = false,
    val hasCellularService: Boolean = false
) {
    fun isUsable(): Boolean = hasSendPermission && isSimReady && hasCellularService
}

data class TextTransportEnvironment(
    val isValidatedInternetAvailable: Boolean = false,
    val isRelayConnected: Boolean = false,
    val smsCapability: SmsCapabilityState = SmsCapabilityState(),
    val hasDestinationPhone: Boolean = false,
    val smsRecentCarrierFailure: Boolean = false
)

data class TextRouteDecision(
    val transport: TransportType,
    val routeMode: TransportRouteMode,
    val isManualLock: Boolean,
    val allowCrossTransportFallback: Boolean,
    val reason: String
)

/**
 * Universal Multi-Transport Router.
 * Implements "Encrypt Once, Route Anywhere" for text messages across WebSocket,
 * Carrier SMS, or Nearby DTN Mesh, while strictly confining all file/media
 * attachments (Image, Video <= 100 MB, Voice Notes, Audio, Documents) to INTERNET only.
 */
class TransportRouter(
    private val internetTransport: InternetTransport,
    private val smsTransport: SmsTransport,
    private val meshTransport: MeshTransport
) {
    /**
     * Strictly enforces Internet-only delivery (`WebRTC P2P DataChannel` or
     * `Encrypted Cloudflare R2 Fallback`) for all non-text media/file attachments,
     * overriding `DATA_SMS` and `BLE_MESH` even if selected for chat text.
     */
    fun enforceFileMediaInternetOnly(
        requestedRoute: OutboundRoute,
        mediaKind: MediaAttachmentKind = MediaAttachmentKind.DOCUMENT
    ): MediaRoutePolicyResult = Companion.enforceFileMediaInternetOnly(requestedRoute, mediaKind)

    companion object {
        fun resolveTextRoute(
            routeMode: TransportRouteMode,
            env: TextTransportEnvironment
        ): TextRouteDecision {
            return when (routeMode) {
                TransportRouteMode.INTERNET -> TextRouteDecision(
                    transport = TransportType.INTERNET,
                    routeMode = TransportRouteMode.INTERNET,
                    isManualLock = true,
                    allowCrossTransportFallback = false,
                    reason = "Manual lock: Internet only (no SMS or Mesh fallback)"
                )
                TransportRouteMode.SMS -> TextRouteDecision(
                    transport = TransportType.DATA_SMS,
                    routeMode = TransportRouteMode.SMS,
                    isManualLock = true,
                    allowCrossTransportFallback = false,
                    reason = "Manual lock: Carrier SMS only (no Internet or Mesh fallback)"
                )
                TransportRouteMode.MESH -> TextRouteDecision(
                    transport = TransportType.DTN_MESH,
                    routeMode = TransportRouteMode.MESH,
                    isManualLock = true,
                    allowCrossTransportFallback = false,
                    reason = "Manual lock: Nearby Mesh only (no Internet or SMS fallback)"
                )
                TransportRouteMode.AUTO -> {
                    when {
                        env.isRelayConnected || env.isValidatedInternetAvailable -> TextRouteDecision(
                            transport = TransportType.INTERNET,
                            routeMode = TransportRouteMode.AUTO,
                            isManualLock = false,
                            allowCrossTransportFallback = true,
                            reason = "Auto Priority 1: Validated Internet / WebSocket Relay"
                        )
                        env.smsCapability.isUsable() && env.hasDestinationPhone && !env.smsRecentCarrierFailure -> TextRouteDecision(
                            transport = TransportType.DATA_SMS,
                            routeMode = TransportRouteMode.AUTO,
                            isManualLock = false,
                            allowCrossTransportFallback = true,
                            reason = "Auto Priority 2: Active SIM & Cellular SMS Fallback"
                        )
                        else -> TextRouteDecision(
                            transport = TransportType.DTN_MESH,
                            routeMode = TransportRouteMode.AUTO,
                            isManualLock = false,
                            allowCrossTransportFallback = false,
                            reason = "Auto Priority 3: Offline Nearby Mesh Fallback"
                        )
                    }
                }
            }
        }

        @SuppressLint("MissingPermission")
        fun probeAndroidSmsCapability(context: Context): SmsCapabilityState {
            return try {
                val hasPerm = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.SEND_SMS
                ) == PackageManager.PERMISSION_GRANTED
                if (!hasPerm) {
                    return SmsCapabilityState(hasSendPermission = false, isSimReady = false, hasCellularService = false)
                }
                val airplaneModeOn = runCatching {
                    Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
                }.getOrDefault(false)
                if (airplaneModeOn) {
                    return SmsCapabilityState(hasSendPermission = true, isSimReady = false, hasCellularService = false)
                }
                val telephony = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
                    ?: return SmsCapabilityState(hasSendPermission = true, isSimReady = false, hasCellularService = false)
                val simReady = telephony.simState == TelephonyManager.SIM_STATE_READY
                val hasService = if (!simReady) {
                    false
                } else {
                    val stateInService = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        runCatching { telephony.serviceState?.state == ServiceState.STATE_IN_SERVICE }.getOrNull()
                    } else {
                        null
                    }
                    stateInService ?: (telephony.isSmsCapable && !telephony.networkOperator.isNullOrBlank())
                }
                SmsCapabilityState(
                    hasSendPermission = true,
                    isSimReady = simReady,
                    hasCellularService = hasService
                )
            } catch (_: Exception) {
                SmsCapabilityState()
            }
        }

        fun enforceFileMediaInternetOnly(
            requestedRoute: OutboundRoute,
            mediaKind: MediaAttachmentKind = MediaAttachmentKind.DOCUMENT
        ): MediaRoutePolicyResult {
            return if (requestedRoute == OutboundRoute.INTERNET) {
                MediaRoutePolicyResult(
                    effectiveRoute = OutboundRoute.INTERNET,
                    overriddenFrom = null,
                    reason = "$mediaKind routed over Internet (WebRTC P2P / R2 Encrypted Fallback)."
                )
            } else {
                MediaRoutePolicyResult(
                    effectiveRoute = OutboundRoute.INTERNET,
                    overriddenFrom = requestedRoute,
                    reason = "$mediaKind strictly prohibited on $requestedRoute; forced to INTERNET-only P2P/R2 pipeline."
                )
            }
        }
    }

    suspend fun routeEncryptedEnvelope(
        envelope: EncryptedEnvelope,
        recipientPhone: String?,
        blindTokenHex: String,
        targetRoute: OutboundRoute
    ): Boolean {
        val rawWireBytes = envelope.serialize()

        return when (targetRoute) {
            OutboundRoute.INTERNET -> {
                internetTransport.sendBinaryPacket(rawWireBytes)
            }

            OutboundRoute.DATA_SMS -> {
                requireNotNull(recipientPhone) { "Phone number required for SMS mode" }
                // Text-only: SmsTransport re-validates the payload kind and rejects any file/media bytes.
                smsTransport.sendDataSms(recipientPhone, TransportWirePayload.text(rawWireBytes))
            }

            OutboundRoute.BLE_MESH -> {
                // Text-only: MeshTransport re-validates the payload kind and rejects any file/media bytes.
                meshTransport.broadcastDtnEnvelope(blindTokenHex, TransportWirePayload.text(rawWireBytes))
            }
        }
    }
}
