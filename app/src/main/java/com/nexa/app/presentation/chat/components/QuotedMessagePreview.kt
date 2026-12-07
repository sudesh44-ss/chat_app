package com.nexa.app.presentation.chat.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.nexa.app.R
import com.nexa.app.core.audio.VoiceNoteMetadata
import com.nexa.app.data.local.entity.TransferEntity
import com.nexa.app.domain.model.Message
import com.nexa.app.domain.model.MessageStatus
import com.nexa.app.domain.model.MessageType
import com.nexa.app.domain.model.TransportType
import java.io.File
import java.text.DecimalFormat
import kotlin.math.log10
import kotlin.math.pow

enum class QuotedContentType {
    TEXT,
    IMAGE,
    VIDEO,
    AUDIO,
    DOCUMENT,
    DELETED_FALLBACK
}

enum class ReplyQuoteMediaType {
    TEXT,
    IMAGE,
    VIDEO,
    DOCUMENT,
    VOICE_NOTE,
    AUDIO;

    fun toQuotedContentType(): QuotedContentType = when (this) {
        TEXT -> QuotedContentType.TEXT
        IMAGE -> QuotedContentType.IMAGE
        VIDEO -> QuotedContentType.VIDEO
        DOCUMENT -> QuotedContentType.DOCUMENT
        VOICE_NOTE, AUDIO -> QuotedContentType.AUDIO
    }

    companion object {
        fun fromNameOrNull(raw: String?): ReplyQuoteMediaType? {
            if (raw.isNullOrBlank()) return null
            return entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
        }
    }
}

data class ReplyQuoteModel(
    val replyToMessageId: String,
    val senderNxId: String,
    val senderDisplayName: String,
    val previewSnippet: String,
    val mediaType: ReplyQuoteMediaType = ReplyQuoteMediaType.TEXT,
    val thumbnailUri: String? = null
)

data class QuotedMessageDisplayInfo(
    val senderName: String,
    val previewText: String,
    val contentType: QuotedContentType,
    val iconRes: Int? = null,
    val isDeletedOrUnavailable: Boolean = false,
    val thumbnailUri: String? = null,
    val mediaType: ReplyQuoteMediaType = ReplyQuoteMediaType.TEXT
)

object ReplyQuoteFormatter {

    fun formatFileSize(bytes: Long): String {
        if (bytes <= 0L) return ""
        val units = arrayOf("B", "KB", "MB", "GB")
        val digitGroups = (log10(bytes.toDouble()) / log10(1024.0)).toInt().coerceIn(0, 3)
        return DecimalFormat("#,##0.#").format(bytes / 1024.0.pow(digitGroups.toDouble())) + " " + units[digitGroups]
    }

    fun formatVoiceDuration(durationMs: Long): String {
        val totalSecs = (durationMs.coerceAtLeast(0L) / 1000L)
        val mins = totalSecs / 60L
        val secs = totalSecs % 60L
        return "%d:%02d".format(mins, secs)
    }

    fun detectTransferMediaType(fileName: String): ReplyQuoteMediaType {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "jpg", "jpeg", "png", "webp", "gif", "bmp", "heic" -> ReplyQuoteMediaType.IMAGE
            "mp4", "mkv", "mov", "webm", "3gp", "avi", "m4v" -> ReplyQuoteMediaType.VIDEO
            "mp3", "m4a", "wav", "ogg", "aac", "flac", "opus" -> ReplyQuoteMediaType.AUDIO
            else -> ReplyQuoteMediaType.DOCUMENT
        }
    }

    fun isSafeVerifiedTransfer(transfer: TransferEntity): Boolean {
        val blocked = transfer.securityState.equals("BLOCKED", ignoreCase = true) ||
            transfer.securityState.equals("QUARANTINED", ignoreCase = true) ||
            transfer.securityState.equals("PURGED", ignoreCase = true) ||
            transfer.securityState.equals("THREAT_DETECTED", ignoreCase = true) ||
            transfer.status.equals("FAILED", ignoreCase = true) ||
            transfer.status.equals("SCAN_FAILED", ignoreCase = true) ||
            transfer.status.equals("DECLINED", ignoreCase = true)
        if (blocked) return false
        return transfer.securityState.equals("SAFE", ignoreCase = true) ||
            transfer.securityState.equals("RELEASED", ignoreCase = true) ||
            transfer.status.equals("COMPLETED", ignoreCase = true) ||
            transfer.status.equals("SCAN_PASSED", ignoreCase = true)
    }

    fun resolveSafeTransferThumbnail(transfer: TransferEntity, checkLocalFile: Boolean = true): String? {
        val mediaType = detectTransferMediaType(transfer.fileName)
        if (mediaType != ReplyQuoteMediaType.IMAGE && mediaType != ReplyQuoteMediaType.VIDEO) return null
        if (!isSafeVerifiedTransfer(transfer)) return null
        val candidate = transfer.localUri.takeIf { it.isNotBlank() } ?: return null
        if (!checkLocalFile) return candidate
        if (candidate.startsWith("content://") || candidate.startsWith("file://")) return candidate
        return candidate.takeIf { File(it).exists() }
    }

    fun fromTransfer(
        transfer: TransferEntity,
        participantNxId: String,
        participantName: String,
        checkLocalFile: Boolean = true
    ): ReplyQuoteModel {
        val isOutgoing = !transfer.isIncoming
        val senderNxId = if (isOutgoing) "You" else participantNxId
        val senderDisplay = if (isOutgoing) "You" else participantName.ifBlank { participantNxId }
        val mediaType = detectTransferMediaType(transfer.fileName)
        val isBlockedOrPurged = !isSafeVerifiedTransfer(transfer) && (
            transfer.securityState.equals("BLOCKED", ignoreCase = true) ||
                transfer.securityState.equals("QUARANTINED", ignoreCase = true) ||
                transfer.securityState.equals("PURGED", ignoreCase = true) ||
                transfer.securityState.equals("THREAT_DETECTED", ignoreCase = true) ||
                transfer.status.equals("SCAN_FAILED", ignoreCase = true)
            )
        val formattedSize = formatFileSize(transfer.fileSizeBytes)

        val snippet = when (mediaType) {
            ReplyQuoteMediaType.IMAGE -> if (isBlockedOrPurged) {
                "🖼️ Photo · ${transfer.fileName} (Blocked / Purged)"
            } else {
                "🖼️ Photo · ${transfer.fileName}"
            }
            ReplyQuoteMediaType.VIDEO -> if (isBlockedOrPurged) {
                "🎬 Video · ${transfer.fileName} (Blocked / Purged)"
            } else {
                "🎬 Video · ${transfer.fileName}"
            }
            ReplyQuoteMediaType.AUDIO -> if (isBlockedOrPurged) {
                "🎵 ${transfer.fileName} (Blocked / Purged)"
            } else {
                "🎵 ${transfer.fileName}"
            }
            ReplyQuoteMediaType.DOCUMENT, ReplyQuoteMediaType.TEXT, ReplyQuoteMediaType.VOICE_NOTE -> {
                when {
                    isBlockedOrPurged -> "📄 ${transfer.fileName} · Blocked / Purged"
                    formattedSize.isNotBlank() -> "📄 ${transfer.fileName} · $formattedSize"
                    else -> "📄 ${transfer.fileName}"
                }
            }
        }

        val thumb = resolveSafeTransferThumbnail(transfer, checkLocalFile = checkLocalFile)

        return ReplyQuoteModel(
            replyToMessageId = "transfer_${transfer.transferId}",
            senderNxId = senderNxId,
            senderDisplayName = senderDisplay,
            previewSnippet = snippet,
            mediaType = mediaType,
            thumbnailUri = thumb
        )
    }

    fun transferToReplyingMessage(
        transfer: TransferEntity,
        participantNxId: String,
        participantName: String,
        checkLocalFile: Boolean = true
    ): Message {
        val quote = fromTransfer(transfer, participantNxId, participantName, checkLocalFile)
        val mappedMessageType = when (quote.mediaType) {
            ReplyQuoteMediaType.IMAGE -> MessageType.IMAGE
            ReplyQuoteMediaType.VIDEO -> MessageType.VIDEO
            ReplyQuoteMediaType.AUDIO -> MessageType.AUDIO
            else -> MessageType.FILE
        }
        return Message(
            packetId = quote.replyToMessageId,
            conversationId = transfer.conversationId,
            senderNxId = if (transfer.isIncoming) participantNxId else "You",
            recipientNxId = if (transfer.isIncoming) "You" else participantNxId,
            plainTextContent = quote.previewSnippet,
            status = MessageStatus.DELIVERED,
            timestamp = transfer.timestamp,
            isOutgoing = !transfer.isIncoming,
            transportType = TransportType.INTERNET,
            messageType = mappedMessageType,
            replyToSnippet = quote.previewSnippet
        )
    }

    fun fromMessage(message: Message, participantName: String): ReplyQuoteModel {
        val senderDisplay = if (message.isOutgoing) {
            "You"
        } else {
            participantName.ifBlank { message.senderNxId }
        }
        val mediaType = when (message.messageType) {
            MessageType.IMAGE, MessageType.GIF, MessageType.MEME -> ReplyQuoteMediaType.IMAGE
            MessageType.VIDEO -> ReplyQuoteMediaType.VIDEO
            MessageType.VOICE -> ReplyQuoteMediaType.VOICE_NOTE
            MessageType.AUDIO -> ReplyQuoteMediaType.AUDIO
            MessageType.DOCUMENT, MessageType.FILE -> ReplyQuoteMediaType.DOCUMENT
            else -> detectTypeFromSnippet(message.plainTextContent)
        }
        val meta = if (message.messageType == MessageType.VOICE || message.messageType == MessageType.AUDIO) {
            runCatching { VoiceNoteMetadata.fromMessage(message) }.getOrNull()
        } else {
            null
        }
        val snippet = when (message.messageType) {
            MessageType.VOICE -> {
                val dur = meta?.durationMs ?: 0L
                if (dur > 0L) "🎙️ Voice Note (${formatVoiceDuration(dur)})" else "🎙️ Voice Note"
            }
            MessageType.AUDIO -> {
                val audioName = meta?.fileName?.takeIf { it.isNotBlank() }
                    ?: message.plainTextContent.takeIf { it.isNotBlank() && !it.startsWith("{") }
                    ?: "Audio Message"
                if (audioName.startsWith("🎵")) audioName else "🎵 $audioName"
            }
            MessageType.IMAGE -> {
                val raw = message.plainTextContent.removePrefix("[Image]").trim()
                when {
                    raw.startsWith("🖼️") -> raw
                    raw.isNotBlank() && !raw.startsWith("/") && !raw.startsWith("content://") && !raw.startsWith("file://") ->
                        "🖼️ Photo · ${raw.substringAfterLast('/')}"
                    else -> "🖼️ Photo"
                }
            }
            MessageType.VIDEO -> {
                val raw = message.plainTextContent.removePrefix("[Video]").trim()
                when {
                    raw.startsWith("🎬") -> raw
                    raw.isNotBlank() && !raw.startsWith("/") && !raw.startsWith("content://") && !raw.startsWith("file://") ->
                        "🎬 Video · ${raw.substringAfterLast('/')}"
                    else -> "🎬 Video"
                }
            }
            MessageType.DOCUMENT, MessageType.FILE -> {
                val clean = message.plainTextContent.removePrefix("[Document]").removePrefix("[File]").trim()
                when {
                    clean.startsWith("📄") -> clean
                    clean.isNotBlank() -> "📄 $clean"
                    else -> "📄 Document"
                }
            }
            MessageType.GIF -> "🎬 GIF"
            MessageType.MEME -> "🖼️ Meme"
            else -> message.plainTextContent.ifBlank { message.replyToSnippet.orEmpty() }
        }
        val thumb = if ((mediaType == ReplyQuoteMediaType.IMAGE || mediaType == ReplyQuoteMediaType.VIDEO) &&
            (message.plainTextContent.startsWith("/") || message.plainTextContent.startsWith("content://") || message.plainTextContent.startsWith("file://"))
        ) {
            message.plainTextContent
        } else {
            null
        }
        return ReplyQuoteModel(
            replyToMessageId = message.packetId,
            senderNxId = message.senderNxId,
            senderDisplayName = senderDisplay,
            previewSnippet = snippet,
            mediaType = mediaType,
            thumbnailUri = thumb
        )
    }

    fun detectTypeFromSnippet(snippet: String): ReplyQuoteMediaType {
        val trimmed = snippet.trim()
        val lower = trimmed.lowercase()
        return when {
            trimmed.startsWith("🖼️") || lower.contains(".jpg") || lower.contains(".jpeg") ||
                lower.contains(".png") || lower.contains(".webp") || lower.startsWith("[image]") ||
                lower.startsWith("photo") -> ReplyQuoteMediaType.IMAGE

            trimmed.startsWith("🎬") || lower.contains(".mp4") || lower.contains(".mov") ||
                lower.contains(".mkv") || lower.contains(".webm") || lower.startsWith("[video]") -> ReplyQuoteMediaType.VIDEO

            trimmed.startsWith("🎙️") || lower.contains("voice note") || lower.startsWith("[voice]") -> ReplyQuoteMediaType.VOICE_NOTE

            trimmed.startsWith("🎵") || lower.contains(".mp3") || lower.contains(".m4a") ||
                lower.contains(".wav") || lower.startsWith("[audio]") -> ReplyQuoteMediaType.AUDIO

            trimmed.startsWith("📄") || trimmed.startsWith("📎") || lower.contains(".pdf") ||
                lower.contains(".doc") || lower.contains(".docx") || lower.contains(".apk") ||
                lower.contains(".zip") || lower.startsWith("[document]") || lower.startsWith("[file]") -> ReplyQuoteMediaType.DOCUMENT

            else -> ReplyQuoteMediaType.TEXT
        }
    }
}

object QuotedMessageHelper {

    fun resolveDisplayInfo(
        originalMessage: Message?,
        fallbackSenderName: String?,
        fallbackSnippet: String?,
        currentUserId: String? = null,
        originalTransfer: TransferEntity? = null,
        explicitMediaType: String? = null,
        explicitThumbnailUri: String? = null
    ): QuotedMessageDisplayInfo {
        if (originalTransfer != null) {
            val quote = ReplyQuoteFormatter.fromTransfer(
                transfer = originalTransfer,
                participantNxId = fallbackSenderName.orEmpty(),
                participantName = fallbackSenderName.orEmpty()
            )
            return QuotedMessageDisplayInfo(
                senderName = quote.senderDisplayName,
                previewText = quote.previewSnippet,
                contentType = quote.mediaType.toQuotedContentType(),
                iconRes = getIconForType(quote.mediaType.toQuotedContentType()),
                isDeletedOrUnavailable = false,
                thumbnailUri = quote.thumbnailUri,
                mediaType = quote.mediaType
            )
        }

        if (originalMessage == null) {
            val hasSnippet = !fallbackSnippet.isNullOrBlank()
            val sender = fallbackSenderName?.ifBlank { null } ?: "Unknown"
            val text = if (hasSnippet) fallbackSnippet!! else "Original message was deleted"
            val explicitType = ReplyQuoteMediaType.fromNameOrNull(explicitMediaType)
            val resolvedMediaType = explicitType ?: ReplyQuoteFormatter.detectTypeFromSnippet(text)
            val contentType = if (hasSnippet) resolvedMediaType.toQuotedContentType() else QuotedContentType.DELETED_FALLBACK
            return QuotedMessageDisplayInfo(
                senderName = sender,
                previewText = text,
                contentType = contentType,
                iconRes = getIconForType(contentType),
                isDeletedOrUnavailable = !hasSnippet,
                thumbnailUri = explicitThumbnailUri,
                mediaType = resolvedMediaType
            )
        }

        val isSenderSelf = (currentUserId != null && originalMessage.senderNxId == currentUserId) || originalMessage.isOutgoing
        val sender = if (isSenderSelf) {
            "You"
        } else {
            fallbackSenderName?.ifBlank { null } ?: originalMessage.senderNxId
        }

        val raw = originalMessage.plainTextContent.trim()
        val hasBracketMediaTag = originalMessage.messageType == MessageType.TEXT && (
            raw.startsWith("[Image]", ignoreCase = true) ||
                raw.startsWith("[Video]", ignoreCase = true) ||
                raw.startsWith("[Voice]", ignoreCase = true) ||
                raw.startsWith("[Audio]", ignoreCase = true) ||
                raw.startsWith("[Document]", ignoreCase = true) ||
                raw.startsWith("[File]", ignoreCase = true)
            )
        val formattedQuote = ReplyQuoteFormatter.fromMessage(originalMessage, sender)
        val resolvedType = ReplyQuoteMediaType.fromNameOrNull(explicitMediaType) ?: formattedQuote.mediaType
        val contentType = resolvedType.toQuotedContentType()
        val thumb = explicitThumbnailUri ?: formattedQuote.thumbnailUri
        val previewText = if (hasBracketMediaTag) {
            when (contentType) {
                QuotedContentType.IMAGE -> raw.removePrefix("[Image]").trim().ifEmpty { "Photo" }
                QuotedContentType.VIDEO -> raw.removePrefix("[Video]").trim().ifEmpty { "Video" }
                QuotedContentType.AUDIO -> "Voice note"
                QuotedContentType.DOCUMENT -> raw.removePrefix("[Document]").removePrefix("[File]").trim().ifEmpty { "Document" }
                else -> formattedQuote.previewSnippet
            }
        } else {
            formattedQuote.previewSnippet
        }

        return QuotedMessageDisplayInfo(
            senderName = sender,
            previewText = previewText,
            contentType = contentType,
            iconRes = getIconForType(contentType),
            isDeletedOrUnavailable = false,
            thumbnailUri = thumb,
            mediaType = resolvedType
        )
    }

    private fun getIconForType(type: QuotedContentType): Int? {
        return when (type) {
            QuotedContentType.IMAGE -> R.drawable.ic_nexa_image
            QuotedContentType.VIDEO -> R.drawable.ic_nexa_video_film
            QuotedContentType.AUDIO -> R.drawable.ic_nexa_audio_lines
            QuotedContentType.DOCUMENT -> R.drawable.ic_nexa_file
            QuotedContentType.DELETED_FALLBACK -> R.drawable.ic_nexa_delete
            QuotedContentType.TEXT -> null
        }
    }
}

/**
 * Quoted Message Preview block embedded inside message bubbles.
 * Visually distinguishes the quoted section with an accent vertical bar, subtle background,
 * and optional 36dp rounded thumbnail for verified images/videos.
 * Tapping triggers navigation to the original message or file/media card.
 */
@Composable
fun QuotedMessageBubbleCard(
    displayInfo: QuotedMessageDisplayInfo,
    accentColor: Color,
    onQuoteClick: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val isDark = isSystemInDarkTheme()
    val cardBg = if (isDark) Color(0x33000000) else Color(0x18000000)
    val senderColor = if (displayInfo.isDeletedOrUnavailable) {
        if (isDark) Color(0xFF9E9E9E) else Color(0xFF757575)
    } else {
        accentColor
    }
    val contentTextColor = if (displayInfo.isDeletedOrUnavailable) {
        if (isDark) Color(0xFF757575) else Color(0xFF9E9E9E)
    } else {
        if (isDark) Color(0xFFE0E0E0) else Color(0xFF333333)
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(cardBg)
            .border(0.75.dp, senderColor.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
            .then(
                if (onQuoteClick != null && !displayInfo.isDeletedOrUnavailable) {
                    Modifier.clickable(onClick = onQuoteClick)
                } else Modifier
            )
            .padding(end = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Vertical Accent Line
        Box(
            modifier = Modifier
                .width(3.5.dp)
                .height(44.dp)
                .background(senderColor, RoundedCornerShape(topStart = 10.dp, bottomStart = 10.dp))
        )

        Spacer(modifier = Modifier.width(8.dp))

        if (displayInfo.iconRes != null && displayInfo.thumbnailUri == null) {
            Icon(
                painter = painterResource(id = displayInfo.iconRes),
                contentDescription = null,
                tint = senderColor,
                modifier = Modifier
                    .size(18.dp)
                    .padding(end = 4.dp)
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 5.dp)
        ) {
            Text(
                text = displayInfo.senderName,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                color = senderColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Text(
                text = displayInfo.previewText,
                fontSize = 12.sp,
                fontStyle = if (displayInfo.isDeletedOrUnavailable) FontStyle.Italic else FontStyle.Normal,
                color = contentTextColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (!displayInfo.thumbnailUri.isNullOrBlank() && !displayInfo.isDeletedOrUnavailable) {
            Spacer(modifier = Modifier.width(6.dp))
            AsyncImage(
                model = displayInfo.thumbnailUri,
                contentDescription = displayInfo.previewText,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .border(0.75.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(7.dp))
            )
        }
    }
}
