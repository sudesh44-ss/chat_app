package com.nexa.app.core.group.events

/** The three answers WhatsApp offers on a group event card. */
enum class EventRsvp(val wireName: String, val label: String) {
    GOING("GOING", "Going"),
    MAYBE("MAYBE", "Maybe"),
    CANT_GO("CANT_GO", "Can't go");

    companion object {
        fun fromWire(value: String?): EventRsvp? {
            if (value.isNullOrBlank()) return null
            return values().firstOrNull { it.wireName.equals(value, ignoreCase = true) }
        }
    }
}

/**
 * A group event card. It is E2EE metadata like any other group message: title, description,
 * start instant and an optional location/link. RSVPs are stored per NX-ID so the tally never
 * needs phone numbers.
 */
data class GroupEvent(
    val eventId: String,
    val groupId: String,
    val title: String,
    val description: String,
    val startsAtEpochMs: Long,
    val locationOrLink: String,
    val createdByNxId: String,
    val createdByName: String,
    val createdAtMs: Long
)

data class GroupEventWithRsvps(
    val event: GroupEvent,
    val rsvps: Map<String, EventRsvp> = emptyMap()
) {
    fun count(rsvp: EventRsvp): Int = rsvps.values.count { it == rsvp }

    fun rsvpBy(nxId: String): EventRsvp? = rsvps[nxId]

    /** Going + Maybe — the people a reminder is useful for. */
    val attendeeCount: Int
        get() = count(EventRsvp.GOING) + count(EventRsvp.MAYBE)
}

/** Pure, Android-free rules so the RSVP/reminder behaviour is unit-testable. */
object GroupEventRules {

    const val REMINDER_LEAD_MS = 30 * 60 * 1000L

    fun reminderAtMs(startsAtEpochMs: Long, leadMs: Long = REMINDER_LEAD_MS): Long =
        startsAtEpochMs - leadMs

    fun isUpcoming(startsAtEpochMs: Long, nowMs: Long): Boolean = startsAtEpochMs > nowMs

    /** Only members who tapped Going or Maybe asked to be reminded. */
    fun shouldScheduleReminder(rsvp: EventRsvp?, startsAtEpochMs: Long, nowMs: Long): Boolean {
        val wantsReminder = rsvp == EventRsvp.GOING || rsvp == EventRsvp.MAYBE
        return wantsReminder && reminderAtMs(startsAtEpochMs) > nowMs
    }

    /** A reminder only fires if the member still answers Going/Maybe and the event is ahead. */
    fun shouldNotify(rsvp: EventRsvp?, startsAtEpochMs: Long, nowMs: Long): Boolean {
        val wantsReminder = rsvp == EventRsvp.GOING || rsvp == EventRsvp.MAYBE
        return wantsReminder && startsAtEpochMs > nowMs
    }

    /** Upcoming events first (nearest first), then past ones (most recent first). */
    fun sortByStart(events: List<GroupEventWithRsvps>, nowMs: Long): List<GroupEventWithRsvps> {
        val (upcoming, past) = events.partition { isUpcoming(it.event.startsAtEpochMs, nowMs) }
        return upcoming.sortedBy { it.event.startsAtEpochMs } +
            past.sortedByDescending { it.event.startsAtEpochMs }
    }
}
