package com.nexa.app.core.group.nexa

import java.util.Locale

data class CollapsibleGroupMessage(
    val messageId: String,
    val senderNxId: String,
    val text: String? = null,
    val fileSha256: String? = null,
    val timestampMs: Long = 0L
)

sealed class CollapsedRow {
    data class Single(val message: CollapsibleGroupMessage) : CollapsedRow()
    data class Stack(val messages: List<CollapsibleGroupMessage>) : CollapsedRow() {
        val count: Int get() = messages.size
        val first: CollapsibleGroupMessage get() = messages.first()
    }
}

/**
 * 100% on-device duplicate/noise collapser. Consecutive identical texts (case and
 * whitespace insensitive) or consecutive forwards of the same SHA-256 file become one
 * expandable pill, e.g. `+34 similar messages · Tap to expand`.
 */
object GroupNoiseCollapser {

    const val MIN_STACK_SIZE = 3

    fun collapse(messages: List<CollapsibleGroupMessage>, minStackSize: Int = MIN_STACK_SIZE): List<CollapsedRow> {
        if (messages.isEmpty()) return emptyList()
        val threshold = minStackSize.coerceAtLeast(2)
        val rows = mutableListOf<CollapsedRow>()
        var runKey: String? = null
        var run = mutableListOf<CollapsibleGroupMessage>()

        fun flush() {
            if (run.isEmpty()) return
            if (run.size >= threshold) rows += CollapsedRow.Stack(run.toList())
            else run.forEach { rows += CollapsedRow.Single(it) }
            run = mutableListOf()
            runKey = null
        }

        for (message in messages) {
            val key = keyOf(message)
            if (key == null) {
                flush()
                rows += CollapsedRow.Single(message)
                continue
            }
            if (key != runKey) {
                flush()
                runKey = key
            }
            run.add(message)
        }
        flush()
        return rows
    }

    fun stackLabel(count: Int): String {
        val extra = count - 1
        return "+$extra similar messages \u00B7 Tap to expand"
    }

    fun keyOf(message: CollapsibleGroupMessage): String? {
        val normalizedText = message.text?.let { normalizeText(it) }?.takeIf { it.isNotEmpty() }
        val fileHash = message.fileSha256?.takeIf { it.isNotBlank() }?.lowercase(Locale.ROOT)
        return when {
            normalizedText != null && fileHash == null -> "text:$normalizedText"
            fileHash != null && normalizedText == null -> "file:$fileHash"
            else -> null
        }
    }

    fun normalizeText(text: String): String =
        text.trim().replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)
}
