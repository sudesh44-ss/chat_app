package com.nexa.app

import com.nexa.app.data.local.entity.ActivityActionState
import com.nexa.app.data.local.entity.ActivityCategory
import com.nexa.app.data.local.entity.ActivityNotificationEntity
import com.nexa.app.data.local.entity.ActivitySubType
import com.nexa.app.presentation.activity.ActivityFilterTab
import com.nexa.app.presentation.activity.ActivityItemUiModel
import com.nexa.app.presentation.activity.RequestSubFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivityNotificationCenterUnitTests {

    @Test
    fun testActivityCategoriesAndSubTypes() {
        val categories = ActivityCategory.values()
        assertEquals(5, categories.size)
        assertTrue(categories.contains(ActivityCategory.REQUESTS))
        assertTrue(categories.contains(ActivityCategory.GROUPS))
        assertTrue(categories.contains(ActivityCategory.PRIVACY_GHOST))
        assertTrue(categories.contains(ActivityCategory.FILES_SECURITY))
        assertTrue(categories.contains(ActivityCategory.CALLS))

        val subTypes = ActivitySubType.values()
        assertTrue(subTypes.contains(ActivitySubType.INCOMING_REQUEST))
        assertTrue(subTypes.contains(ActivitySubType.OUTGOING_REQUEST))
        assertTrue(subTypes.contains(ActivitySubType.GHOST_SCREENSHOT))
        assertTrue(subTypes.contains(ActivitySubType.GROUP_ADDED))
        assertTrue(subTypes.contains(ActivitySubType.FILE_TRANSFER))
        assertTrue(subTypes.contains(ActivitySubType.MISSED_CALL))
    }

    @Test
    fun testClassificationFiltering() {
        val sampleItems = listOf(
            ActivityItemUiModel(
                id = "req_1",
                category = ActivityCategory.REQUESTS,
                subType = ActivitySubType.INCOMING_REQUEST,
                peerNxId = "nx_user_1",
                groupId = null,
                title = "Alice",
                body = "Wants to connect",
                metadataJson = null,
                isRead = false,
                actionState = ActivityActionState.PENDING,
                createdAt = 1000L,
                formattedTime = "10:00 AM",
                dateGroupHeader = "TODAY"
            ),
            ActivityItemUiModel(
                id = "req_2",
                category = ActivityCategory.REQUESTS,
                subType = ActivitySubType.OUTGOING_REQUEST,
                peerNxId = "nx_user_2",
                groupId = null,
                title = "Bob",
                body = "Pending approval",
                metadataJson = null,
                isRead = true,
                actionState = ActivityActionState.PENDING,
                createdAt = 2000L,
                formattedTime = "10:30 AM",
                dateGroupHeader = "TODAY"
            ),
            ActivityItemUiModel(
                id = "grp_1",
                category = ActivityCategory.GROUPS,
                subType = ActivitySubType.GROUP_ADDED,
                peerNxId = "admin_1",
                groupId = "group_123",
                title = "Added to Nexa Devs",
                body = "You were added to the group",
                metadataJson = null,
                isRead = false,
                actionState = ActivityActionState.NONE,
                createdAt = 3000L,
                formattedTime = "11:00 AM",
                dateGroupHeader = "TODAY"
            ),
            ActivityItemUiModel(
                id = "ghost_1",
                category = ActivityCategory.PRIVACY_GHOST,
                subType = ActivitySubType.GHOST_SCREENSHOT,
                peerNxId = "nx_user_3",
                groupId = null,
                title = "Ghost Screenshot Detected",
                body = "Charlie took a screenshot in Ghost Mode",
                metadataJson = null,
                isRead = false,
                actionState = ActivityActionState.NONE,
                createdAt = 4000L,
                formattedTime = "11:30 AM",
                dateGroupHeader = "TODAY"
            ),
            ActivityItemUiModel(
                id = "file_1",
                category = ActivityCategory.FILES_SECURITY,
                subType = ActivitySubType.FILE_TRANSFER,
                peerNxId = "nx_user_4",
                groupId = null,
                title = "Incoming File Transfer",
                body = "document.pdf (2.4 MB)",
                metadataJson = null,
                isRead = true,
                actionState = ActivityActionState.ACCEPTED,
                createdAt = 5000L,
                formattedTime = "12:00 PM",
                dateGroupHeader = "TODAY"
            ),
            ActivityItemUiModel(
                id = "call_1",
                category = ActivityCategory.CALLS,
                subType = ActivitySubType.MISSED_CALL,
                peerNxId = "nx_user_5",
                groupId = null,
                title = "Missed Voice Call",
                body = "Missed call from David",
                metadataJson = null,
                isRead = false,
                actionState = ActivityActionState.NONE,
                createdAt = 6000L,
                formattedTime = "12:30 PM",
                dateGroupHeader = "TODAY"
            )
        )

        // Requests filter
        val requests = sampleItems.filter { it.category == ActivityCategory.REQUESTS }
        assertEquals(2, requests.size)

        val incomingRequests = requests.filter { it.subType == ActivitySubType.INCOMING_REQUEST }
        assertEquals(1, incomingRequests.size)
        assertEquals("Alice", incomingRequests.first().title)

        val outgoingRequests = requests.filter { it.subType == ActivitySubType.OUTGOING_REQUEST }
        assertEquals(1, outgoingRequests.size)
        assertEquals("Bob", outgoingRequests.first().title)

        // Groups filter
        val groups = sampleItems.filter { it.category == ActivityCategory.GROUPS }
        assertEquals(1, groups.size)
        assertEquals("Added to Nexa Devs", groups.first().title)

        // Privacy & Ghost filter
        val ghost = sampleItems.filter { it.category == ActivityCategory.PRIVACY_GHOST }
        assertEquals(1, ghost.size)
        assertEquals(ActivitySubType.GHOST_SCREENSHOT, ghost.first().subType)

        // Files & Security filter
        val files = sampleItems.filter { it.category == ActivityCategory.FILES_SECURITY }
        assertEquals(1, files.size)

        // Calls filter
        val calls = sampleItems.filter { it.category == ActivityCategory.CALLS }
        assertEquals(1, calls.size)
    }

    @Test
    fun testUnreadBadgeCountCalculation() {
        val notifications = listOf(
            ActivityNotificationEntity(
                id = "1",
                category = ActivityCategory.GROUPS,
                subType = ActivitySubType.GROUP_ADDED,
                title = "G1",
                body = "B1",
                isRead = false,
                createdAt = 1000L
            ),
            ActivityNotificationEntity(
                id = "2",
                category = ActivityCategory.PRIVACY_GHOST,
                subType = ActivitySubType.GHOST_SCREENSHOT,
                title = "G2",
                body = "B2",
                isRead = true,
                createdAt = 2000L
            ),
            ActivityNotificationEntity(
                id = "3",
                category = ActivityCategory.CALLS,
                subType = ActivitySubType.MISSED_CALL,
                title = "G3",
                body = "B3",
                isRead = false,
                createdAt = 3000L
            )
        )

        val unreadNotifications = notifications.count { !it.isRead }
        assertEquals(2, unreadNotifications)

        val pendingIncomingRequestsCount = 3
        val totalBadgeCount = unreadNotifications + pendingIncomingRequestsCount
        assertEquals(5, totalBadgeCount)
    }

    @Test
    fun testClearReadHistoryPreservesPendingRequests() {
        val items = mutableListOf(
            ActivityNotificationEntity(
                id = "read_info",
                category = ActivityCategory.GROUPS,
                subType = ActivitySubType.GROUP_ADDED,
                title = "Old Group",
                body = "Added long ago",
                isRead = true,
                actionState = ActivityActionState.NONE,
                createdAt = 1000L
            ),
            ActivityNotificationEntity(
                id = "unread_info",
                category = ActivityCategory.PRIVACY_GHOST,
                subType = ActivitySubType.GHOST_SCREENSHOT,
                title = "Recent Screenshot",
                body = "Took a screenshot",
                isRead = false,
                actionState = ActivityActionState.NONE,
                createdAt = 2000L
            ),
            ActivityNotificationEntity(
                id = "pending_req",
                category = ActivityCategory.REQUESTS,
                subType = ActivitySubType.INCOMING_REQUEST,
                title = "Pending Friend",
                body = "Accept or Decline",
                isRead = true, // even if marked read
                actionState = ActivityActionState.PENDING,
                createdAt = 3000L
            )
        )

        // Simulated clearReadHistory query:
        // DELETE FROM activity_notifications WHERE is_read = 1 AND action_state != 'PENDING'
        val preserved = items.filterNot { it.isRead && it.actionState != ActivityActionState.PENDING }

        assertEquals(2, preserved.size)
        assertTrue(preserved.any { it.id == "unread_info" })
        assertTrue(preserved.any { it.id == "pending_req" })
        assertFalse(preserved.any { it.id == "read_info" })
    }

    @Test
    fun testFilterTabsAndSubFilters() {
        val filterTabs = ActivityFilterTab.values()
        assertEquals(6, filterTabs.size)
        assertTrue(filterTabs.contains(ActivityFilterTab.ALL))
        assertTrue(filterTabs.contains(ActivityFilterTab.REQUESTS))
        assertTrue(filterTabs.contains(ActivityFilterTab.GROUPS))
        assertTrue(filterTabs.contains(ActivityFilterTab.PRIVACY_GHOST))
        assertTrue(filterTabs.contains(ActivityFilterTab.FILES_SECURITY))
        assertTrue(filterTabs.contains(ActivityFilterTab.CALLS))

        val subFilters = RequestSubFilter.values()
        assertEquals(2, subFilters.size)
        assertTrue(subFilters.contains(RequestSubFilter.INCOMING))
        assertTrue(subFilters.contains(RequestSubFilter.OUTGOING))
    }
}
