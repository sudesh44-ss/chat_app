package com.nexa.app

import com.nexa.app.core.ghost.GhostMessage
import com.nexa.app.domain.model.Message
import com.nexa.app.domain.model.MessageStatus
import com.nexa.app.domain.model.MessageType
import com.nexa.app.domain.model.TransportType
import com.nexa.app.presentation.chat.components.EDIT_WINDOW_MS
import com.nexa.app.presentation.chat.components.isEditable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests verifying the 15-minute outgoing text message editing window rules
 * across standard 1-to-1, group, and ephemeral ghost chats.
 */
class MessageEditWindowUnitTests {

    @Test
    fun testEditWindowConstantIsFifteenMinutes() {
        assertEquals(15 * 60 * 1000L, EDIT_WINDOW_MS)
        assertEquals(900_000L, EDIT_WINDOW_MS)
    }

    @Test
    fun testOutgoingTextMessageWithinFifteenMinutesIsEditable() {
        val now = 1_700_000_000_000L
        val sent5MinutesAgo = Message(
            packetId = "pkt-1",
            conversationId = "conv-1",
            senderNxId = "NX-ME",
            recipientNxId = "NX-PEER",
            plainTextContent = "Hello, meet at 5pm?",
            status = MessageStatus.DELIVERED,
            timestamp = now - (5 * 60 * 1000L),
            isOutgoing = true,
            messageType = MessageType.TEXT
        )

        assertTrue(sent5MinutesAgo.isEditable(now))
    }

    @Test
    fun testOutgoingTextMessageAtExactFifteenMinutesBoundaryIsEditable() {
        val now = 1_700_000_000_000L
        val sentExact15m = Message(
            packetId = "pkt-2",
            conversationId = "conv-1",
            senderNxId = "NX-ME",
            recipientNxId = "NX-PEER",
            plainTextContent = "Boundary test message",
            status = MessageStatus.SENT,
            timestamp = now - EDIT_WINDOW_MS,
            isOutgoing = true,
            messageType = MessageType.TEXT
        )

        assertTrue(sentExact15m.isEditable(now))
    }

    @Test
    fun testOutgoingTextMessageBeyondFifteenMinutesIsNotEditable() {
        val now = 1_700_000_000_000L
        val sent16MinutesAgo = Message(
            packetId = "pkt-3",
            conversationId = "conv-1",
            senderNxId = "NX-ME",
            recipientNxId = "NX-PEER",
            plainTextContent = "Old message sent 16 minutes ago",
            status = MessageStatus.READ,
            timestamp = now - (16 * 60 * 1000L),
            isOutgoing = true,
            messageType = MessageType.TEXT
        )

        assertFalse(sent16MinutesAgo.isEditable(now))

        val sent1HourAgo = sent16MinutesAgo.copy(timestamp = now - (60 * 60 * 1000L))
        assertFalse(sent1HourAgo.isEditable(now))
    }

    @Test
    fun testIncomingMessageFromPeerIsNotEditableEvenIfRecent() {
        val now = 1_700_000_000_000L
        val incomingMsg = Message(
            packetId = "pkt-4",
            conversationId = "conv-1",
            senderNxId = "NX-PEER",
            recipientNxId = "NX-ME",
            plainTextContent = "Friend's message 30 seconds ago",
            status = MessageStatus.DELIVERED,
            timestamp = now - 30_000L,
            isOutgoing = false,
            messageType = MessageType.TEXT
        )

        assertFalse(incomingMsg.isEditable(now))
    }

    @Test
    fun testDeletedMessageIsNotEditable() {
        val now = 1_700_000_000_000L
        val deletedMsg = Message(
            packetId = "pkt-5",
            conversationId = "conv-1",
            senderNxId = "NX-ME",
            recipientNxId = "NX-PEER",
            plainTextContent = "Deleted text",
            status = MessageStatus.SENT,
            timestamp = now - 60_000L,
            isOutgoing = true,
            isDeleted = true,
            messageType = MessageType.TEXT
        )

        assertFalse(deletedMsg.isEditable(now))
    }

    @Test
    fun testNonTextMessageIsNotEditable() {
        val now = 1_700_000_000_000L
        val imageMsg = Message(
            packetId = "pkt-6",
            conversationId = "conv-1",
            senderNxId = "NX-ME",
            recipientNxId = "NX-PEER",
            plainTextContent = "photo.jpg",
            status = MessageStatus.SENT,
            timestamp = now - 60_000L,
            isOutgoing = true,
            messageType = MessageType.IMAGE
        )

        assertFalse(imageMsg.isEditable(now))
    }

    @Test
    fun testCallLogAndSystemNoticeIsNotEditable() {
        val now = 1_700_000_000_000L
        val callLog = Message(
            packetId = "pkt-7",
            conversationId = "conv-1",
            senderNxId = "NX-ME",
            recipientNxId = "NX-PEER",
            plainTextContent = "📞 Voice call · 15 min 32 sec",
            status = MessageStatus.SENT,
            timestamp = now - 60_000L,
            isOutgoing = true,
            messageType = MessageType.TEXT
        )
        assertFalse(callLog.isEditable(now))

        val videoCallLog = callLog.copy(plainTextContent = "📹 Video call · 8 min 14 sec")
        assertFalse(videoCallLog.isEditable(now))

        val securityNotice = callLog.copy(plainTextContent = "🔒 Messages and calls are end-to-end encrypted")
        assertFalse(securityNotice.isEditable(now))
    }

    @Test
    fun testGhostMessageModelPreservesOriginalTimestampWhenEdited() {
        val originalTimestamp = 1_700_000_000_000L
        val editedTimestamp = originalTimestamp + (4 * 60 * 1000L) // 4 min later

        val ghostMsg = GhostMessage(
            id = "ghost-1",
            senderNxId = "NX-ME",
            recipientNxId = "NX-PEER",
            text = "Original ghost text",
            timestamp = originalTimestamp,
            isOutgoing = true,
            status = MessageStatus.SENT
        )

        val updatedGhostMsg = ghostMsg.copy(
            text = "Updated ghost text",
            editedAt = editedTimestamp
        )

        assertEquals("Updated ghost text", updatedGhostMsg.text)
        assertEquals(originalTimestamp, updatedGhostMsg.timestamp)
        assertEquals(editedTimestamp, updatedGhostMsg.editedAt)
        assertEquals(MessageStatus.SENT, updatedGhostMsg.status)
    }
}
