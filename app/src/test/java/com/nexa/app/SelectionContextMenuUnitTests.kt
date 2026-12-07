package com.nexa.app

import com.nexa.app.domain.model.ChatConversation
import com.nexa.app.presentation.dashboard.components.SelectionMenuActionType
import com.nexa.app.presentation.dashboard.components.buildSelectionMenuItems
import com.nexa.app.presentation.dashboard.components.isGroupConversation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectionContextMenuUnitTests {

    private fun sampleChat(
        id: String = "conv_rahul",
        nxId: String = "NX-RAHUL",
        name: String = "Rahul Verma",
        isPinned: Boolean = false,
        isMuted: Boolean = false,
        unreadCount: Int = 0
    ) = ChatConversation(
        conversationId = id,
        participantNxId = nxId,
        participantName = name,
        chatType = "DIRECT",
        isPinned = isPinned,
        isMuted = isMuted,
        unreadCount = unreadCount
    )

    private fun sampleGroup(
        id: String = "group_dev",
        nxId: String = "GRP-DEV-1",
        name: String = "NEXA Core",
        isGroupFlag: Boolean = true,
        isPinned: Boolean = false,
        isMuted: Boolean = false,
        unreadCount: Int = 0
    ) = ChatConversation(
        conversationId = id,
        participantNxId = nxId,
        participantName = name,
        chatType = if (isGroupFlag) "GROUP" else "DIRECT",
        isPinned = isPinned,
        isMuted = isMuted,
        unreadCount = unreadCount
    )

    @Test
    fun `single 1-to-1 chat selection surfaces contact actions and hides group actions`() {
        val chat = sampleChat(unreadCount = 2)
        val items = buildSelectionMenuItems(
            selectedConversations = listOf(chat),
            allDisplayedCount = 4,
            isSingleContactBlocked = false
        )

        val types = items.map { it.type }
        assertTrue(types.contains(SelectionMenuActionType.VIEW_CONTACT))
        assertTrue(types.contains(SelectionMenuActionType.PIN_OR_UNPIN))
        assertTrue(types.contains(SelectionMenuActionType.SELECT_ALL_OR_DESELECT))
        assertTrue(types.contains(SelectionMenuActionType.BLOCK_OR_UNBLOCK))
        assertTrue(types.contains(SelectionMenuActionType.MUTE_OR_UNMUTE))
        assertTrue(types.contains(SelectionMenuActionType.VIEW_STATUS))
        assertTrue(types.contains(SelectionMenuActionType.MARK_READ_OR_UNREAD))
        assertTrue(types.contains(SelectionMenuActionType.CLEAR_CHAT))
        assertTrue(types.contains(SelectionMenuActionType.ARCHIVE_OR_UNARCHIVE))
        assertTrue(types.contains(SelectionMenuActionType.DELETE))

        assertFalse(types.contains(SelectionMenuActionType.VIEW_GROUP_INFO))
        assertFalse(types.contains(SelectionMenuActionType.VIEW_GROUP_STATUS))
        assertFalse(types.contains(SelectionMenuActionType.EXIT_GROUP))

        assertEquals("Mark as Read", items.first { it.type == SelectionMenuActionType.MARK_READ_OR_UNREAD }.label)
        assertEquals("Block", items.first { it.type == SelectionMenuActionType.BLOCK_OR_UNBLOCK }.label)
    }

    @Test
    fun `single group selection surfaces View Group Info, View Group Status, and Exit Group`() {
        val group = sampleGroup(isGroupFlag = false, isPinned = true, isMuted = true)
        assertTrue(isGroupConversation(group))

        val items = buildSelectionMenuItems(
            selectedConversations = listOf(group),
            allDisplayedCount = 3,
            isSingleContactBlocked = false
        )

        val types = items.map { it.type }
        assertTrue(types.contains(SelectionMenuActionType.VIEW_GROUP_INFO))
        assertTrue(types.contains(SelectionMenuActionType.VIEW_GROUP_STATUS))
        assertTrue(types.contains(SelectionMenuActionType.EXIT_GROUP))
        assertTrue(types.contains(SelectionMenuActionType.PIN_OR_UNPIN))
        assertTrue(types.contains(SelectionMenuActionType.SELECT_ALL_OR_DESELECT))
        assertTrue(types.contains(SelectionMenuActionType.MUTE_OR_UNMUTE))
        assertTrue(types.contains(SelectionMenuActionType.MARK_READ_OR_UNREAD))
        assertTrue(types.contains(SelectionMenuActionType.CLEAR_CHAT))
        assertTrue(types.contains(SelectionMenuActionType.ARCHIVE_OR_UNARCHIVE))
        assertTrue(types.contains(SelectionMenuActionType.DELETE))

        assertFalse(types.contains(SelectionMenuActionType.VIEW_CONTACT))
        assertFalse(types.contains(SelectionMenuActionType.BLOCK_OR_UNBLOCK))
        assertFalse(types.contains(SelectionMenuActionType.VIEW_STATUS))

        assertEquals("Unpin", items.first { it.type == SelectionMenuActionType.PIN_OR_UNPIN }.label)
        assertEquals("Unmute", items.first { it.type == SelectionMenuActionType.MUTE_OR_UNMUTE }.label)
    }

    @Test
    fun `multi select hides single entity options and surfaces only bulk actions`() {
        val c1 = sampleChat(id = "c1", nxId = "NX-1", isPinned = true, unreadCount = 1)
        val c2 = sampleChat(id = "c2", nxId = "NX-2", isPinned = false, unreadCount = 0)
        val items = buildSelectionMenuItems(
            selectedConversations = listOf(c1, c2),
            allDisplayedCount = 2
        )

        val types = items.map { it.type }
        assertEquals(
            listOf(
                SelectionMenuActionType.PIN_OR_UNPIN,
                SelectionMenuActionType.SELECT_ALL_OR_DESELECT,
                SelectionMenuActionType.MUTE_OR_UNMUTE,
                SelectionMenuActionType.MARK_READ_OR_UNREAD,
                SelectionMenuActionType.CLEAR_CHAT,
                SelectionMenuActionType.ARCHIVE_OR_UNARCHIVE,
                SelectionMenuActionType.DELETE
            ),
            types
        )

        assertFalse(types.contains(SelectionMenuActionType.VIEW_CONTACT))
        assertFalse(types.contains(SelectionMenuActionType.VIEW_GROUP_INFO))
        assertFalse(types.contains(SelectionMenuActionType.VIEW_STATUS))
        assertFalse(types.contains(SelectionMenuActionType.VIEW_GROUP_STATUS))
        assertFalse(types.contains(SelectionMenuActionType.BLOCK_OR_UNBLOCK))
        assertFalse(types.contains(SelectionMenuActionType.EXIT_GROUP))

        assertEquals("Deselect All", items.first { it.type == SelectionMenuActionType.SELECT_ALL_OR_DESELECT }.label)
        assertEquals("Pin Selected", items.first { it.type == SelectionMenuActionType.PIN_OR_UNPIN }.label)
        assertEquals("Clear Selected Chats", items.first { it.type == SelectionMenuActionType.CLEAR_CHAT }.label)
        assertEquals("Delete Selected", items.first { it.type == SelectionMenuActionType.DELETE }.label)
    }
}
