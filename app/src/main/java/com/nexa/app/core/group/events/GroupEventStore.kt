package com.nexa.app.core.group.events

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Local, per-device persistence for group event cards and their RSVP tallies.
 *
 * Stored as JSON inside SharedPreferences so no Room schema migration is needed; the payload is
 * small (title + a handful of NX-ID -> RSVP pairs) and never leaves the device unencrypted.
 */
class GroupEventStore(private val prefs: SharedPreferences) {

    constructor(context: Context) : this(
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    )

    private val cache = ConcurrentHashMap<String, MutableStateFlow<List<GroupEventWithRsvps>>>()

    fun observe(groupId: String): StateFlow<List<GroupEventWithRsvps>> = flowFor(groupId).asStateFlow()

    fun events(groupId: String): List<GroupEventWithRsvps> =
        GroupEventRules.sortByStart(load(groupId), System.currentTimeMillis())

    fun createEvent(event: GroupEvent): GroupEventWithRsvps {
        val current = load(event.groupId).filterNot { it.event.eventId == event.eventId }
        persist(event.groupId, current + GroupEventWithRsvps(event))
        return GroupEventWithRsvps(event)
    }

    /** Passing `null` clears the answer (tap the same button twice). */
    fun setRsvp(groupId: String, eventId: String, userNxId: String, rsvp: EventRsvp?) {
        if (userNxId.isBlank()) return
        val updated = load(groupId).map { item ->
            if (item.event.eventId != eventId) {
                item
            } else {
                val next = item.rsvps.toMutableMap()
                if (rsvp == null) next.remove(userNxId) else next[userNxId] = rsvp
                item.copy(rsvps = next)
            }
        }
        persist(groupId, updated)
    }

    fun deleteEvent(groupId: String, eventId: String) {
        persist(groupId, load(groupId).filterNot { it.event.eventId == eventId })
    }

    fun newEventId(): String = "evt_" + UUID.randomUUID().toString().take(8)

    private fun flowFor(groupId: String): MutableStateFlow<List<GroupEventWithRsvps>> =
        cache.computeIfAbsent(groupId) {
            MutableStateFlow(GroupEventRules.sortByStart(load(groupId), System.currentTimeMillis()))
        }

    private fun load(groupId: String): List<GroupEventWithRsvps> {
        val raw = prefs.getString(KEY_PREFIX + groupId, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val obj = array.getJSONObject(index)
                val event = GroupEvent(
                    eventId = obj.getString("eventId"),
                    groupId = obj.optString("groupId", groupId),
                    title = obj.optString("title"),
                    description = obj.optString("description"),
                    startsAtEpochMs = obj.optLong("startsAtEpochMs"),
                    locationOrLink = obj.optString("locationOrLink"),
                    createdByNxId = obj.optString("createdByNxId"),
                    createdByName = obj.optString("createdByName"),
                    createdAtMs = obj.optLong("createdAtMs")
                )
                val rsvpJson = obj.optJSONObject("rsvps") ?: JSONObject()
                val rsvps = mutableMapOf<String, EventRsvp>()
                val keys = rsvpJson.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    EventRsvp.fromWire(rsvpJson.optString(key))?.let { rsvps[key] = it }
                }
                GroupEventWithRsvps(event, rsvps)
            }
        }.getOrDefault(emptyList())
    }

    private fun persist(groupId: String, items: List<GroupEventWithRsvps>) {
        val array = JSONArray()
        for (item in items) {
            val rsvps = JSONObject()
            item.rsvps.forEach { (nxId, rsvp) -> rsvps.put(nxId, rsvp.wireName) }
            array.put(
                JSONObject().apply {
                    put("eventId", item.event.eventId)
                    put("groupId", item.event.groupId)
                    put("title", item.event.title)
                    put("description", item.event.description)
                    put("startsAtEpochMs", item.event.startsAtEpochMs)
                    put("locationOrLink", item.event.locationOrLink)
                    put("createdByNxId", item.event.createdByNxId)
                    put("createdByName", item.event.createdByName)
                    put("createdAtMs", item.event.createdAtMs)
                    put("rsvps", rsvps)
                }
            )
        }
        prefs.edit().putString(KEY_PREFIX + groupId, array.toString()).apply()
        flowFor(groupId).value = GroupEventRules.sortByStart(items, System.currentTimeMillis())
    }

    companion object {
        private const val PREFS_NAME = "nexa_group_events"
        private const val KEY_PREFIX = "events_"
    }
}
