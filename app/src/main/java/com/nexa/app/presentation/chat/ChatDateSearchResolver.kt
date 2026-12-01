package com.nexa.app.presentation.chat

import com.nexa.app.data.local.entity.TransferEntity
import com.nexa.app.domain.model.Message
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class TimelineDateEntry(
    val targetId: String,
    val timestamp: Long,
    val clientSeq: Long = 0L,
    val tieBreakerSeq: Long = 0L
)

sealed interface DateSearchResolution {
    data object EmptyChat : DateSearchResolution

    data class Matched(
        val targetId: String,
        val selectedDate: LocalDate,
        val matchedDate: LocalDate,
        val isExactMatch: Boolean
    ) : DateSearchResolution
}

/**
 * WhatsApp-style timezone-aware nearest-date jump resolver for unified chat timelines
 * (1-to-1 and group chats covering both text/voice messages and media/file transfers).
 */
object ChatDateSearchResolver {

    /**
     * Converts [date] to `[startOfDayMillis, endOfDayMillis)` in [zoneId].
     */
    fun dayWindowMillis(
        date: LocalDate,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Pair<Long, Long> {
        val start = date.atStartOfDay(zoneId).toInstant().toEpochMilli()
        val end = date.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
        return start to end
    }

    /**
     * Converts UTC epoch millis into its calendar [LocalDate] in [zoneId].
     */
    fun toLocalDate(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): LocalDate {
        return Instant.ofEpochMilli(epochMillis).atZone(zoneId).toLocalDate()
    }

    /**
     * Resolves which timeline item should be scrolled to when searching for [selectedDate]:
     * 1. Exact date match -> first sorted item whose local date equals [selectedDate].
     * 2. Nearest next date -> earliest local date strictly after [selectedDate], first sorted item on that date.
     * 3. Nearest previous date -> latest local date strictly before [selectedDate], first sorted item on that date.
     * 4. Empty chat -> [DateSearchResolution.EmptyChat].
     */
    fun resolveNearestDateEntry(
        selectedDate: LocalDate,
        entries: List<TimelineDateEntry>,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): DateSearchResolution {
        if (entries.isEmpty()) return DateSearchResolution.EmptyChat

        val sorted = entries.sortedWith(
            compareBy<TimelineDateEntry>(
                { if (it.clientSeq > 0L) 0 else 1 },
                { it.clientSeq },
                { it.timestamp },
                { it.tieBreakerSeq }
            )
        )

        val entriesWithDate = sorted.map { entry ->
            entry to toLocalDate(entry.timestamp, zoneId)
        }

        val (exactStart, exactEnd) = dayWindowMillis(selectedDate, zoneId)
        val exactMatch = entriesWithDate.firstOrNull { (entry, entryDate) ->
            entryDate == selectedDate && entry.timestamp in exactStart until exactEnd
        } ?: entriesWithDate.firstOrNull { (_, entryDate) -> entryDate == selectedDate }

        if (exactMatch != null) {
            return DateSearchResolution.Matched(
                targetId = exactMatch.first.targetId,
                selectedDate = selectedDate,
                matchedDate = exactMatch.second,
                isExactMatch = true
            )
        }

        val nextDate = entriesWithDate
            .asSequence()
            .map { it.second }
            .filter { it.isAfter(selectedDate) }
            .minOrNull()

        if (nextDate != null) {
            val firstNext = entriesWithDate.first { it.second == nextDate }
            return DateSearchResolution.Matched(
                targetId = firstNext.first.targetId,
                selectedDate = selectedDate,
                matchedDate = nextDate,
                isExactMatch = false
            )
        }

        val prevDate = entriesWithDate
            .asSequence()
            .map { it.second }
            .filter { it.isBefore(selectedDate) }
            .maxOrNull()

        if (prevDate != null) {
            val firstPrev = entriesWithDate.first { it.second == prevDate }
            return DateSearchResolution.Matched(
                targetId = firstPrev.first.targetId,
                selectedDate = selectedDate,
                matchedDate = prevDate,
                isExactMatch = false
            )
        }

        return DateSearchResolution.EmptyChat
    }

    fun resolveNearestDateTarget(
        selectedDate: LocalDate,
        messages: List<Message>,
        transfers: List<TransferEntity> = emptyList(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): DateSearchResolution {
        val entries = ArrayList<TimelineDateEntry>(messages.size + transfers.size)
        for (msg in messages) {
            entries.add(
                TimelineDateEntry(
                    targetId = msg.packetId,
                    timestamp = msg.timestamp,
                    clientSeq = msg.clientSeq,
                    tieBreakerSeq = msg.localSequence
                )
            )
        }
        for (tr in transfers) {
            entries.add(
                TimelineDateEntry(
                    targetId = "transfer_${tr.transferId}",
                    timestamp = tr.timestamp,
                    clientSeq = tr.clientSeq,
                    tieBreakerSeq = tr.transferId
                )
            )
        }
        return resolveNearestDateEntry(selectedDate, entries, zoneId)
    }

    fun resolveNearestDateTargetFromEpochMillis(
        epochMillis: Long,
        messages: List<Message>,
        transfers: List<TransferEntity> = emptyList(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): DateSearchResolution {
        val selectedDate = toLocalDate(epochMillis, zoneId)
        return resolveNearestDateTarget(selectedDate, messages, transfers, zoneId)
    }

    fun formatShortDate(date: LocalDate, locale: Locale = Locale.ENGLISH): String {
        return date.format(DateTimeFormatter.ofPattern("d MMM", locale))
    }

    fun formatJumpPillMessage(
        selectedDate: LocalDate,
        matchedDate: LocalDate,
        locale: Locale = Locale.ENGLISH
    ): String {
        return "No messages on ${formatShortDate(selectedDate, locale)} \u00b7 Jumped to ${formatShortDate(matchedDate, locale)}"
    }
}
