package com.nexa.app.core.ghost

import com.nexa.app.domain.model.MessageStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Ephemeral message model stored strictly in-memory during an active Ghost Chat session.
 * NEVER written to Room/SQLite database or persistent server disk.
 */
data class GhostMessage(
    val id: String = UUID.randomUUID().toString(),
    val senderNxId: String,
    val recipientNxId: String,
    val text: String? = null,
    val mediaUri: String? = null,
    val mediaType: String? = null, // "IMAGE", "VIDEO", "AUDIO", "DOCUMENT"
    val fileName: String? = null,
    val fileSizeBytes: Long = 0L,
    val timestamp: Long = System.currentTimeMillis(),
    val clientSeq: Long = 0L,
    val prevMessageId: String? = null,
    val isOutgoing: Boolean,
    val status: MessageStatus = MessageStatus.SENT,
    val isMediaDownloaded: Boolean = false, // Auto-download OFF by default in Ghost Chat
    val isMediaLoading: Boolean = false,
    val replyToId: String? = null,
    val replyToText: String? = null,
    val replyToSender: String? = null,
    val editedAt: Long? = null
) {
    val isMedia: Boolean
        get() = !mediaType.isNullOrBlank()
}

/**
 * Screenshot detection event in Ghost Chat.
 * Recorded and transmitted to peers with zero user toggle overrides.
 */
data class GhostScreenshotEvent(
    val id: String = UUID.randomUUID().toString(),
    val actorNxId: String,
    val actorName: String,
    val timestamp: Long = System.currentTimeMillis(),
    val isLocalUser: Boolean = false
) {
    val formattedTime: String
        get() {
            val sdf = SimpleDateFormat("h:mm a", Locale.getDefault())
            return sdf.format(Date(timestamp))
        }

    val displayNotice: String
        get() = if (isLocalUser) {
            "📸 You took a screenshot · $formattedTime"
        } else {
            "📸 $actorName took a screenshot · $formattedTime"
        }
}

/**
 * Sealed timeline item for rendering the unified Ghost Chat LazyColumn.
 */
sealed interface GhostTimelineItem {
    data class MessageItem(val message: GhostMessage) : GhostTimelineItem
    data class ScreenshotNoticeItem(val event: GhostScreenshotEvent) : GhostTimelineItem
    data class DateSeparatorItem(val dateText: String) : GhostTimelineItem
}

/**
 * In-chat floating privacy bubble displayed strictly inside that peer's Normal Chat screen
 * when a screenshot was taken while the recipient had exited Ghost Chat.
 */
data class GhostScreenshotBubble(
    val conversationId: String,
    val peerNxId: String,
    val peerName: String,
    val timestamp: Long,
    val isDismissed: Boolean = false
) {
    val formattedTime: String
        get() {
            val sdf = SimpleDateFormat("'Today', h:mm a", Locale.getDefault())
            return sdf.format(Date(timestamp))
        }

    val detailMessage: String
        get() = "$peerName took a screenshot in Ghost Mode · $formattedTime"
}

/**
 * In-memory state of an active per-peer Ghost session.
 */
data class GhostSessionState(
    val peerNxId: String,
    val peerName: String,
    val conversationId: String,
    val isInsideGhostChat: Boolean = false,
    val messages: List<GhostMessage> = emptyList(),
    val screenshotEvents: List<GhostScreenshotEvent> = emptyList(),
    val isPeerTyping: Boolean = false,
    val unreadGhostCount: Int = 0
) {
    val hasActiveSession: Boolean
        get() = messages.isNotEmpty() || screenshotEvents.isNotEmpty() || isInsideGhostChat
}
