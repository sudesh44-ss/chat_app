package com.nexa.app.core.group.nexa

enum class DigestSignal { MENTION, PINNED, EVENT, POLL, CHECKLIST, TAGGED_FILE }

data class FocusDigestMessage(
    val messageId: String,
    val senderNxId: String,
    val preview: String,
    val signals: Set<DigestSignal>
)

data class FocusDigest(
    val headline: String,
    val lines: List<String>,
    val highlightMessageIds: List<String>,
    val unreadCount: Int
)

/**
 * Fully on-device "Focus Digest" for muted / high-volume groups. Nothing leaves the
 * phone: the card is built from the already-decrypted local timeline only.
 */
object GroupFocusDigestGenerator {

    const val HIGH_UNREAD_THRESHOLD = 25
    private val PRIORITY = listOf(
        DigestSignal.MENTION,
        DigestSignal.PINNED,
        DigestSignal.EVENT,
        DigestSignal.POLL,
        DigestSignal.CHECKLIST,
        DigestSignal.TAGGED_FILE
    )

    fun shouldGenerate(unreadCount: Int, muted: Boolean): Boolean {
        if (unreadCount <= HIGH_UNREAD_THRESHOLD) return false
        // Always offer the digest when a muted group has piled up.
        return muted || unreadCount > HIGH_UNREAD_THRESHOLD
    }

    fun generate(unread: List<FocusDigestMessage>, lineLimit: Int = 4): FocusDigest? {
        if (unread.isEmpty()) return null
        val counts = LinkedHashMap<DigestSignal, Int>()
        for (signal in PRIORITY) {
            val count = unread.count { signal in it.signals }
            if (count > 0) counts[signal] = count
        }

        val lines = counts.entries.take(lineLimit.coerceAtLeast(1)).map { (signal, count) ->
            when (signal) {
                DigestSignal.MENTION -> "@Mentions: $count"
                DigestSignal.PINNED -> "Pinned: $count"
                DigestSignal.EVENT -> "Events: $count"
                DigestSignal.POLL -> "Polls: $count"
                DigestSignal.CHECKLIST -> "Checklists: $count"
                DigestSignal.TAGGED_FILE -> "#Tagged files: $count"
            }
        }.ifEmpty { listOf("${unread.size} new messages") }

        val highlights = mutableListOf<String>()
        for (signal in PRIORITY) {
            unread.filter { signal in it.signals }.forEach { message ->
                if (message.messageId !in highlights && highlights.size < 5) {
                    highlights += message.messageId
                }
            }
            if (highlights.size >= 5) break
        }

        return FocusDigest(
            headline = "Focus Digest \u00B7 ${unread.size} unread",
            lines = lines,
            highlightMessageIds = highlights,
            unreadCount = unread.size
        )
    }

    fun summarizeLine(digest: FocusDigest): String =
        digest.headline + " \u2014 " + digest.lines.joinToString(" \u00B7 ")
}
