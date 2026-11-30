package com.nexa.app

import com.nexa.app.data.local.entity.TransferEntity
import com.nexa.app.domain.model.Message
import com.nexa.app.domain.model.MessageStatus
import com.nexa.app.domain.model.MessageType
import com.nexa.app.domain.model.TransportType
import com.nexa.app.presentation.chat.ChatTimelineItem
import com.nexa.app.presentation.chat.components.ChatDateSeparatorFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/**
 * Unit tests for Dynamic, Timezone-Aware, Midnight-Live-Updating Date Separators:
 * 1. Resolves TODAY, YESTERDAY, and "EEEE, d MMMM yyyy" from immutable epoch millis.
 * 2. Simulates midnight rollover from 2026-09-12 to 2026-09-13:
 *    re-evaluates labels dynamically without mutating message createdAt.
 * 3. Verifies text messages and file transfers on the same LocalDate share a single date separator.
 * 4. Verifies next local midnight computation.
 */
class ChatDateSeparatorUnitTests {

    private val zoneId = ZoneId.of("UTC")
    private val locale = Locale.ENGLISH

    // 2026-09-12 10:00:00 UTC
    private val ts2026_09_12 = ZonedDateTime.of(2026, 9, 12, 10, 0, 0, 0, zoneId).toInstant().toEpochMilli()
    // 2026-09-11 15:30:00 UTC
    private val ts2026_09_11 = ZonedDateTime.of(2026, 9, 11, 15, 30, 0, 0, zoneId).toInstant().toEpochMilli()
    // 2026-09-10 08:15:00 UTC
    private val ts2026_09_10 = ZonedDateTime.of(2026, 9, 10, 8, 15, 0, 0, zoneId).toInstant().toEpochMilli()

    @Test
    fun testDynamicDateSeparatorLabelResolution() {
        val currentDate = LocalDate.of(2026, 9, 12)

        // 1. Same day -> "TODAY"
        val labelToday = ChatDateSeparatorFormatter.formatSeparator(
            timestamp = ts2026_09_12,
            currentDate = currentDate,
            zoneId = zoneId,
            locale = locale
        )
        assertEquals("TODAY", labelToday)

        // 2. Previous day -> "YESTERDAY"
        val labelYesterday = ChatDateSeparatorFormatter.formatSeparator(
            timestamp = ts2026_09_11,
            currentDate = currentDate,
            zoneId = zoneId,
            locale = locale
        )
        assertEquals("YESTERDAY", labelYesterday)

        // 3. Two days ago -> "Thursday, 10 September 2026"
        val labelOlder = ChatDateSeparatorFormatter.formatSeparator(
            timestamp = ts2026_09_10,
            currentDate = currentDate,
            zoneId = zoneId,
            locale = locale
        )
        assertEquals("Thursday, 10 September 2026", labelOlder)
    }

    @Test
    fun testLiveMidnightRolloverWithoutMutatingCreatedAt() {
        // Step 1: Initial state on 2026-09-12
        val dateBeforeMidnight = LocalDate.of(2026, 9, 12)

        val before12 = ChatDateSeparatorFormatter.formatSeparator(ts2026_09_12, dateBeforeMidnight, zoneId, locale)
        val before11 = ChatDateSeparatorFormatter.formatSeparator(ts2026_09_11, dateBeforeMidnight, zoneId, locale)
        val before10 = ChatDateSeparatorFormatter.formatSeparator(ts2026_09_10, dateBeforeMidnight, zoneId, locale)

        assertEquals("TODAY", before12)
        assertEquals("YESTERDAY", before11)
        assertEquals("Thursday, 10 September 2026", before10)

        // Step 2: Midnight crosses! Clock advances to 2026-09-13
        val dateAfterMidnight = LocalDate.of(2026, 9, 13)

        // Re-evaluate SAME immutable timestamps:
        val after12 = ChatDateSeparatorFormatter.formatSeparator(ts2026_09_12, dateAfterMidnight, zoneId, locale)
        val after11 = ChatDateSeparatorFormatter.formatSeparator(ts2026_09_11, dateAfterMidnight, zoneId, locale)
        val after10 = ChatDateSeparatorFormatter.formatSeparator(ts2026_09_10, dateAfterMidnight, zoneId, locale)

        // TODAY from yesterday has dynamically become YESTERDAY:
        assertEquals("YESTERDAY", after12)
        // YESTERDAY from yesterday has dynamically become "Friday, 11 September 2026":
        assertEquals("Friday, 11 September 2026", after11)
        // Two days ago remains "Thursday, 10 September 2026":
        assertEquals("Thursday, 10 September 2026", after10)

        // Exact epoch timestamps are completely unmodified:
        assertEquals(ZonedDateTime.of(2026, 9, 12, 10, 0, 0, 0, zoneId).toInstant().toEpochMilli(), ts2026_09_12)
        assertEquals(ZonedDateTime.of(2026, 9, 11, 15, 30, 0, 0, zoneId).toInstant().toEpochMilli(), ts2026_09_11)
        assertEquals(ZonedDateTime.of(2026, 9, 10, 8, 15, 0, 0, zoneId).toInstant().toEpochMilli(), ts2026_09_10)
    }

    @Test
    fun testTextMessagesAndFileTransfersShareSingleDateSeparator() {
        val ts12_text1 = ZonedDateTime.of(2026, 9, 12, 9, 0, 0, 0, zoneId).toInstant().toEpochMilli()
        val ts12_file1 = ZonedDateTime.of(2026, 9, 12, 11, 30, 0, 0, zoneId).toInstant().toEpochMilli()
        val ts12_text2 = ZonedDateTime.of(2026, 9, 12, 14, 0, 0, 0, zoneId).toInstant().toEpochMilli()

        val ts11_file2 = ZonedDateTime.of(2026, 9, 11, 16, 0, 0, 0, zoneId).toInstant().toEpochMilli()
        val ts11_text3 = ZonedDateTime.of(2026, 9, 11, 18, 0, 0, 0, zoneId).toInstant().toEpochMilli()

        val text1 = ChatTimelineItem.TextMessageItem(createFakeMessage("m1", ts12_text1))
        val file1 = ChatTimelineItem.MediaTransferItem(createFakeTransfer(101L, ts12_file1))
        val text2 = ChatTimelineItem.TextMessageItem(createFakeMessage("m2", ts12_text2))

        val file2 = ChatTimelineItem.MediaTransferItem(createFakeTransfer(102L, ts11_file2))
        val text3 = ChatTimelineItem.TextMessageItem(createFakeMessage("m3", ts11_text3))

        val timelineItems: List<ChatTimelineItem> = listOf(text3, file2, text1, file1, text2)

        // Count how many date separators are required:
        val separatorsInserted = mutableListOf<String>()
        val currentDate = LocalDate.of(2026, 9, 12)

        for (i in timelineItems.indices) {
            val item = timelineItems[i]
            val prev = timelineItems.getOrNull(i - 1)
            val isDifferentDay = prev == null || !ChatDateSeparatorFormatter.isSameCalendarDay(prev.timestamp, item.timestamp, zoneId)
            if (isDifferentDay) {
                val label = ChatDateSeparatorFormatter.formatSeparator(item.timestamp, currentDate, zoneId, locale)
                separatorsInserted.add(label)
            }
        }

        // Exactly 2 separators: one for 11 September ("YESTERDAY") and one for 12 September ("TODAY")
        assertEquals(2, separatorsInserted.size)
        assertEquals("YESTERDAY", separatorsInserted[0])
        assertEquals("TODAY", separatorsInserted[1])

        // Verify same-day checks
        assertTrue(ChatDateSeparatorFormatter.isSameCalendarDay(ts12_text1, ts12_file1, zoneId))
        assertTrue(ChatDateSeparatorFormatter.isSameCalendarDay(ts12_file1, ts12_text2, zoneId))
        assertFalse(ChatDateSeparatorFormatter.isSameCalendarDay(ts11_text3, ts12_text1, zoneId))
    }

    @Test
    fun testMillisUntilNextLocalMidnight() {
        val now = ZonedDateTime.of(2026, 9, 12, 23, 59, 50, 0, zoneId).toInstant().toEpochMilli()
        val remaining = ChatDateSeparatorFormatter.millisUntilNextLocalMidnight(zoneId, now)
        assertEquals(10_000L, remaining) // 10 seconds until midnight

        val midDay = ZonedDateTime.of(2026, 9, 12, 12, 0, 0, 0, zoneId).toInstant().toEpochMilli()
        val remainingMidDay = ChatDateSeparatorFormatter.millisUntilNextLocalMidnight(zoneId, midDay)
        assertEquals(12 * 60 * 60 * 1000L, remainingMidDay) // 12 hours until midnight
    }

    private fun createFakeMessage(id: String, timestamp: Long): Message {
        return Message(
            packetId = id,
            conversationId = "conv_1",
            senderNxId = "NX-ALICE",
            recipientNxId = "NX-BOB",
            plainTextContent = "Test message $id",
            timestamp = timestamp,
            status = MessageStatus.DELIVERED,
            messageType = MessageType.TEXT,
            transportType = TransportType.INTERNET,
            isOutgoing = true
        )
    }

    private fun createFakeTransfer(id: Long, timestamp: Long): TransferEntity {
        return TransferEntity(
            transferId = id,
            conversationId = "conv_1",
            fileName = "photo.jpg",
            fileSizeBytes = 1024L,
            localUri = "file:///tmp/photo.jpg",
            fileHash = "hash123",
            chunksCompleted = 10,
            totalChunks = 10,
            status = "COMPLETED",
            isIncoming = false,
            timestamp = timestamp
        )
    }
}
