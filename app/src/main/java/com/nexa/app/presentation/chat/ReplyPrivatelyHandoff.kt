package com.nexa.app.presentation.chat

import com.nexa.app.domain.model.Message

/**
 * One-shot handoff for "Reply privately" inside a group: the group chat stores the tapped
 * message, then the destination 1-to-1 chat quotes it. Nothing is persisted here — if the
 * DM screen never opens, the pending message simply goes away with the process.
 */
object ReplyPrivatelyHandoff {

    private var conversationId: String? = null
    private var quoted: Message? = null

    fun set(targetConversationId: String, message: Message) {
        conversationId = targetConversationId
        quoted = message
    }

    fun consume(targetConversationId: String): Message? {
        if (conversationId != targetConversationId) return null
        val message = quoted
        conversationId = null
        quoted = null
        return message
    }
}
