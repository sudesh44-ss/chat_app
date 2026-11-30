package com.nexa.app

import com.nexa.app.data.local.entity.CallDirection
import com.nexa.app.data.local.entity.CallHistoryEntity
import com.nexa.app.data.local.entity.CallHistoryStatus
import com.nexa.app.data.local.entity.CallLogEntity
import com.nexa.app.presentation.calling.CallFilter
import com.nexa.app.presentation.calling.CallUiItem
import com.nexa.app.presentation.dashboard.components.BottomNavDestination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallsAndTopBarRedesignUnitTests {

    @Test
    fun testBottomNavDestinationIncludesCalls() {
        val destinations = BottomNavDestination.values()
        assertEquals(4, destinations.size)
        assertTrue(destinations.contains(BottomNavDestination.HOME))
        assertTrue(destinations.contains(BottomNavDestination.CALLS))
        assertTrue(destinations.contains(BottomNavDestination.PROFILE))
        assertTrue(destinations.contains(BottomNavDestination.SETTINGS))
    }

    @Test
    fun testCallFilterEnumValues() {
        val filters = CallFilter.values()
        assertEquals(4, filters.size)
        assertTrue(filters.contains(CallFilter.ALL))
        assertTrue(filters.contains(CallFilter.MISSED))
        assertTrue(filters.contains(CallFilter.VOICE))
        assertTrue(filters.contains(CallFilter.VIDEO))
    }

    @Test
    fun testCallHistoryEntityDefaultsAndTypealias() {
        val entity = CallHistoryEntity(
            callId = "call_test_123",
            peerNxId = "nx_user_abc",
            isVideo = false,
            direction = CallDirection.INCOMING,
            status = CallHistoryStatus.MISSED,
            durationSeconds = 0
        )

        assertFalse(entity.isSeenByUser)
        assertEquals("call_test_123", entity.callId)
        assertEquals(CallHistoryStatus.MISSED, entity.status)

        // Typealias verification
        val aliased: CallLogEntity = entity
        assertEquals(aliased.callId, entity.callId)
    }

    @Test
    fun testCallFilterUiItemLogic() {
        val items = listOf(
            CallUiItem(
                callId = "1",
                peerNxId = "u1",
                displayName = "Alice",
                avatarUrl = null,
                deviceContactPhotoUri = null,
                isVideo = false,
                direction = CallDirection.INCOMING,
                status = CallHistoryStatus.COMPLETED,
                durationSeconds = 120,
                timestamp = 1000L,
                formattedTimestamp = "Today, 2:00 PM",
                durationText = "2 min 0 sec",
                isSeenByUser = true
            ),
            CallUiItem(
                callId = "2",
                peerNxId = "u2",
                displayName = "Bob",
                avatarUrl = null,
                deviceContactPhotoUri = null,
                isVideo = true,
                direction = CallDirection.OUTGOING,
                status = CallHistoryStatus.COMPLETED,
                durationSeconds = 300,
                timestamp = 2000L,
                formattedTimestamp = "Today, 2:30 PM",
                durationText = "5 min 0 sec",
                isSeenByUser = true
            ),
            CallUiItem(
                callId = "3",
                peerNxId = "u3",
                displayName = "Charlie",
                avatarUrl = null,
                deviceContactPhotoUri = null,
                isVideo = false,
                direction = CallDirection.INCOMING,
                status = CallHistoryStatus.MISSED,
                durationSeconds = 0,
                timestamp = 3000L,
                formattedTimestamp = "Today, 2:45 PM",
                durationText = "Missed",
                isSeenByUser = false
            )
        )

        val missed = items.filter { it.status == CallHistoryStatus.MISSED }
        assertEquals(1, missed.size)
        assertEquals("Charlie", missed.first().displayName)

        val voice = items.filter { !it.isVideo }
        assertEquals(2, voice.size)

        val video = items.filter { it.isVideo }
        assertEquals(1, video.size)
        assertEquals("Bob", video.first().displayName)
    }

    @Test
    fun testRequiredIconDrawablesExist() {
        val requiredIcons = listOf(
            R.drawable.ic_nexa_friend_requests,
            R.drawable.ic_nexa_phone_call,
            R.drawable.ic_nexa_phone_missed,
            R.drawable.ic_nexa_call_incoming,
            R.drawable.ic_nexa_call_outgoing,
            R.drawable.ic_nexa_video,
            R.drawable.ic_nexa_settings,
            R.drawable.ic_nexa_qr_code
        )

        for (icon in requiredIcons) {
            assertTrue("Drawable ID $icon must be valid", icon != 0)
        }
    }
}
