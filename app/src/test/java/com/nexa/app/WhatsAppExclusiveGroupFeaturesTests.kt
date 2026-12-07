package com.nexa.app

import com.nexa.app.core.group.MentionAutocomplete
import com.nexa.app.core.group.events.EventRsvp
import com.nexa.app.core.group.events.GroupEvent
import com.nexa.app.core.group.events.GroupEventRules
import com.nexa.app.core.group.events.GroupEventWithRsvps
import com.nexa.app.core.security.ViewOncePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WhatsApp-exclusive group features: event RSVP tallies, reminder scheduling rules, and the
 * view-once export/reopen guardrails. Pure logic only, so it runs without Android.
 */
class WhatsAppExclusiveGroupFeaturesTests {

    private val minute = 60_000L
    private val now = 1_700_000_000_000L

    private fun event(
        id: String = "evt_1",
        startsAt: Long = now + 60 * minute
    ) = GroupEvent(
        eventId = id,
        groupId = "grp_1",
        title = "Study circle",
        description = "Bring notes",
        startsAtEpochMs = startsAt,
        locationOrLink = "nexa.me/call/abc",
        createdByNxId = "NX-ALICE",
        createdByName = "Alice",
        createdAtMs = now
    )

    @Test
    fun rsvpTally_countsEachAnswerSeparately() {
        val item = GroupEventWithRsvps(
            event = event(),
            rsvps = mapOf(
                "NX-A" to EventRsvp.GOING,
                "NX-B" to EventRsvp.GOING,
                "NX-C" to EventRsvp.MAYBE,
                "NX-D" to EventRsvp.CANT_GO
            )
        )

        assertEquals(2, item.count(EventRsvp.GOING))
        assertEquals(1, item.count(EventRsvp.MAYBE))
        assertEquals(1, item.count(EventRsvp.CANT_GO))
        // Going + Maybe are the people who get a reminder.
        assertEquals(3, item.attendeeCount)
        assertEquals(EventRsvp.MAYBE, item.rsvpBy("NX-C"))
        assertNull(item.rsvpBy("NX-UNKNOWN"))
    }

    @Test
    fun rsvpWireNames_roundTrip() {
        EventRsvp.values().forEach { rsvp ->
            assertEquals(rsvp, EventRsvp.fromWire(rsvp.wireName))
            assertEquals(rsvp, EventRsvp.fromWire(rsvp.wireName.lowercase()))
        }
        assertNull(EventRsvp.fromWire(""))
        assertNull(EventRsvp.fromWire("SOMETHING_ELSE"))
    }

    @Test
    fun reminder_isScheduledExactlyThirtyMinutesBeforeStart() {
        val startsAt = now + 5 * 60 * minute
        assertEquals(
            startsAt - 30 * minute,
            GroupEventRules.reminderAtMs(startsAt)
        )
    }

    @Test
    fun reminder_onlyForGoingOrMaybeAndNotYetDue() {
        val startsAt = now + 60 * minute

        assertTrue(GroupEventRules.shouldScheduleReminder(EventRsvp.GOING, startsAt, now))
        assertTrue(GroupEventRules.shouldScheduleReminder(EventRsvp.MAYBE, startsAt, now))
        assertFalse(GroupEventRules.shouldScheduleReminder(EventRsvp.CANT_GO, startsAt, now))
        assertFalse(GroupEventRules.shouldScheduleReminder(null, startsAt, now))

        // Inside the 30-minute window: too late to schedule a lead reminder.
        assertFalse(
            GroupEventRules.shouldScheduleReminder(
                EventRsvp.GOING,
                now + 10 * minute,
                now
            )
        )
    }

    @Test
    fun reminder_isNotShownForCancelledRsvpOrStartedEvent() {
        val startsAt = now + 20 * minute

        assertTrue(GroupEventRules.shouldNotify(EventRsvp.GOING, startsAt, now))
        assertFalse(GroupEventRules.shouldNotify(EventRsvp.CANT_GO, startsAt, now))
        assertFalse(GroupEventRules.shouldNotify(null, startsAt, now))
        // Event already started.
        assertFalse(GroupEventRules.shouldNotify(EventRsvp.GOING, now - minute, now))
    }

    @Test
    fun sorting_putsUpcomingFirstThenPast() {
        val upcomingFar = GroupEventWithRsvps(event(id = "far", startsAt = now + 5 * 60 * minute))
        val upcomingNear = GroupEventWithRsvps(event(id = "near", startsAt = now + 30 * minute))
        val pastRecent = GroupEventWithRsvps(event(id = "past1", startsAt = now - 10 * minute))
        val pastOlder = GroupEventWithRsvps(event(id = "past2", startsAt = now - 120 * minute))

        val sorted = GroupEventRules.sortByStart(
            listOf(pastOlder, upcomingFar, pastRecent, upcomingNear),
            now
        )

        assertEquals(
            listOf("near", "far", "past1", "past2"),
            sorted.map { it.event.eventId }
        )
    }

    @Test
    fun mentionQuery_startsOnlyAfterWhitespaceOrAtStart() {
        val atStart = MentionAutocomplete.currentQuery("@ra")
        assertEquals(0, atStart?.startIndex)
        assertEquals("ra", atStart?.text)

        val afterWord = MentionAutocomplete.currentQuery("hi @rah")
        assertEquals(3, afterWord?.startIndex)
        assertEquals("rah", afterWord?.text)

        // Email addresses are not mentions.
        assertNull(MentionAutocomplete.currentQuery("user@domain.com"))
        // A completed mention (space after the token) closes the picker.
        assertNull(MentionAutocomplete.currentQuery("@rahul how are you"))
        assertNull(MentionAutocomplete.currentQuery("no mentions here"))
    }

    @Test
    fun mentionApply_insertsCompactHandleAndTrailingSpace() {
        val query = MentionAutocomplete.currentQuery("hi @ra")!!
        assertEquals("hi @RahulKumar ", MentionAutocomplete.apply("hi @ra", query, "Rahul Kumar"))

        val startQuery = MentionAutocomplete.currentQuery("@ri")!!
        assertEquals("@Riya ", MentionAutocomplete.apply("@ri", startQuery, "Riya"))

        assertEquals("@RahulKumar", MentionAutocomplete.handleFor("Rahul Kumar"))
    }

    @Test
    fun slowModeOptions_matchBackendIntervalsAndLabels() {
        val seconds = com.nexa.app.presentation.group.SLOW_MODE_OPTIONS.map { it.first }
        assertEquals(listOf(0L, 30L, 60L, 300L, 900L, 3600L), seconds)
        assertEquals(0L, com.nexa.app.presentation.group.SLOW_MODE_OPTIONS.first().first)
        assertEquals(
            listOf("off", "30s", "1 min", "5 min", "15 min", "1 h"),
            seconds.map { com.nexa.app.presentation.group.slowModeLabel(it) }
        )
    }

    @Test
    fun viewOnce_blocksGalleryExportAndKeepsFlagSecure() {
        assertFalse(ViewOncePolicy.canExportToGallery(isViewOnceMessage = true))
        assertTrue(ViewOncePolicy.canExportToGallery(isViewOnceMessage = false))
        assertTrue(ViewOncePolicy.requiresFlagSecure(isViewOnceMessage = true))
        assertTrue(ViewOncePolicy.requiresFlagSecure(false, sensitiveChat = true))
        assertFalse(ViewOncePolicy.requiresFlagSecure(false, sensitiveChat = false))
    }

    @Test
    fun viewOnce_onlyReopensWhileUnopenedAndInsideBuffer() {
        val downloadedAt = now
        val ttl = 20L * 24 * 60 * minute

        assertTrue(ViewOncePolicy.canReopen(false, downloadedAt, now + minute, ttl))
        assertFalse(ViewOncePolicy.canReopen(true, downloadedAt, now + minute, ttl))
        assertFalse(ViewOncePolicy.canReopen(false, downloadedAt, downloadedAt + ttl + 1, ttl))
    }
}
