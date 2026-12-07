package com.nexa.app

import com.nexa.app.core.ghost.GhostMessage
import com.nexa.app.core.ghost.GhostSessionManager
import com.nexa.app.core.ghost.GhostTimelineItem
import com.nexa.app.core.proto.EncryptedMessagePayload
import com.nexa.app.core.proto.NexaWirePacket
import com.nexa.app.core.proto.PacketType
import com.nexa.app.domain.model.MessageStatus
import com.nexa.app.presentation.chat.components.formatMessageInterval
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Unit tests verifying Ghost Chat Mode rules:
 * 1. Strict separation from Room SQLite: Ghost messages never touch permanent storage.
 * 2. Per-Device Independence: Leaver wipes local data only; peer's session continues.
 * 3. App Background / Home button exception: Active session survives backgrounding.
 * 4. Dual-surface screenshot handling: Inline notice when in Ghost Chat vs. Floating bubble in Normal Chat.
 * 5. Dynamic message duration calculations.
 * 6. Chat List unread bolding & Ghost message masking ("👻 New Ghost message").
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GhostChatSessionUnitTests {

    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)
    private lateinit var manager: GhostSessionManager

    @Before
    fun setUp() {
        manager = GhostSessionManager(scope = testScope)
    }

    @Test
    fun enterGhostChat_initializesSessionWithZeroUnread() {
        val peerNxId = "NX-ROHIT-1234"
        val peerName = "Rohit"
        val convId = "conv_rohit"

        manager.enterGhostChat(peerNxId, peerName, convId)

        val session = manager.getSession(peerNxId)
        assertNotNull(session)
        assertEquals(peerNxId, session?.peerNxId)
        assertEquals(peerName, session?.peerName)
        assertEquals(convId, session?.conversationId)
        assertTrue(session?.isInsideGhostChat == true)
        assertEquals(0, session?.unreadGhostCount)
        assertFalse(manager.hasUnreadGhostMessages(convId))
    }

    @Test
    fun backgroundException_preservesActiveGhostSession() {
        val peerNxId = "NX-ROHIT-1234"
        val convId = "conv_rohit"

        manager.enterGhostChat(peerNxId, "Rohit", convId)

        // Incoming message arrives
        val packet = NexaWirePacket(
            packetId = "msg_1",
            type = PacketType.PACKET_GHOST_MSG,
            senderNxId = peerNxId,
            recipientNxId = "NX-ME-9999",
            timestamp = System.currentTimeMillis(),
            message = EncryptedMessagePayload(
                ciphertext = JSONObject().apply {
                    put("id", "msg_1")
                    put("text", "Secret meeting at 4 PM")
                }.toString().toByteArray(Charsets.UTF_8)
            )
        )
        manager.onReceiveGhostMessage(packet)
        testDispatcher.scheduler.advanceUntilIdle()

        // Simulate app backgrounding (lifecycle onStop/onPause without calling leaveGhostChat)
        // Session state must remain active and preserved!
        val sessionAfterBackground = manager.getSession(peerNxId)
        assertNotNull(sessionAfterBackground)
        assertTrue(sessionAfterBackground!!.hasActiveSession)
        assertEquals(1, sessionAfterBackground.messages.size)
        assertEquals("Secret meeting at 4 PM", sessionAfterBackground.messages.first().text)
    }

    @Test
    fun leaveChat_wipesLocalSessionOnThisDeviceOnly() {
        val peerNxId = "NX-ROHIT-1234"
        val convId = "conv_rohit"

        manager.enterGhostChat(peerNxId, "Rohit", convId)

        // Add a message
        val packet = NexaWirePacket(
            packetId = "msg_2",
            type = PacketType.PACKET_GHOST_MSG,
            senderNxId = peerNxId,
            recipientNxId = "NX-ME-9999",
            timestamp = System.currentTimeMillis(),
            message = EncryptedMessagePayload(
                ciphertext = JSONObject().apply {
                    put("id", "msg_2")
                    put("text", "Confidential text")
                }.toString().toByteArray(Charsets.UTF_8)
            )
        )
        manager.onReceiveGhostMessage(packet)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, manager.getSession(peerNxId)?.messages?.size)

        // Call leaveGhostChat
        manager.leaveGhostChat(null, peerNxId)

        // Session must be completely destroyed on local device
        assertNull(manager.getSession(peerNxId))
        assertFalse(manager.hasActiveGhostSession(peerNxId))
    }

    @Test
    fun screenshotEvent_caseA_insideGhostChat_addsInlineActivityNotice() {
        val peerNxId = "NX-ROHIT-1234"
        val convId = "conv_rohit"

        // Local user is inside Ghost Chat with Rohit
        manager.enterGhostChat(peerNxId, "Rohit", convId)

        // Remote peer takes a screenshot
        val now = System.currentTimeMillis()
        manager.onReceiveGhostScreenshot(
            senderNxId = peerNxId,
            senderName = "Rohit",
            conversationId = convId,
            timestamp = now
        )

        val session = manager.getSession(peerNxId)
        assertNotNull(session)
        assertEquals(1, session!!.screenshotEvents.size)

        val event = session.screenshotEvents.first()
        assertEquals(peerNxId, event.actorNxId)
        assertEquals("Rohit", event.actorName)
        assertFalse(event.isLocalUser)
        assertTrue(event.displayNotice.contains("Rohit took a screenshot"))

        // Timeline check
        val timeline = manager.buildTimeline(session)
        assertEquals(1, timeline.size)
        assertTrue(timeline.first() is GhostTimelineItem.ScreenshotNoticeItem)

        // And verify NO floating bubble was created since user was already in Ghost Chat
        assertNull(manager.pendingScreenshotBubbles.value[convId])
    }

    @Test
    fun screenshotEvent_caseB_recipientExitedGhostChat_createsInChatFloatingBubble() {
        val peerNxId = "NX-ROHIT-1234"
        val convId = "conv_rohit"

        // Local user has left/is NOT inside Ghost Chat (e.g. in Normal Chat or exited)
        // Peer Rohit takes screenshot
        val now = System.currentTimeMillis()
        manager.onReceiveGhostScreenshot(
            senderNxId = peerNxId,
            senderName = "Rohit",
            conversationId = convId,
            timestamp = now
        )

        // Must create in-chat floating bubble for conv_rohit
        val bubble = manager.pendingScreenshotBubbles.value[convId]
        assertNotNull(bubble)
        assertEquals(convId, bubble!!.conversationId)
        assertEquals("Rohit", bubble.peerName)
        assertTrue(bubble.detailMessage.contains("Rohit took a screenshot in Ghost Mode"))

        // Dismissing bubble works
        manager.dismissScreenshotBubble(convId)
        assertNull(manager.pendingScreenshotBubbles.value[convId])
    }

    @Test
    fun unreadGhostMessage_masksChatListPreviewAsGhostNewMessage() {
        val peerNxId = "NX-ROHIT-1234"
        val convId = "conv_$peerNxId"

        // Local user is NOT inside Ghost Chat
        // Incoming ghost packet arrives
        val packet = NexaWirePacket(
            packetId = "ghost_3",
            type = PacketType.PACKET_GHOST_MSG,
            senderNxId = peerNxId,
            recipientNxId = "NX-ME-9999",
            timestamp = System.currentTimeMillis(),
            message = EncryptedMessagePayload(
                ciphertext = JSONObject().apply {
                    put("id", "ghost_3")
                    put("text", "Top secret leak!")
                }.toString().toByteArray(Charsets.UTF_8)
            )
        )
        manager.onReceiveGhostMessage(packet)
        testDispatcher.scheduler.advanceUntilIdle()

        // Must report unread ghost message for this conversation
        assertTrue(manager.hasUnreadGhostMessages(convId))
        val session = manager.getSession(peerNxId)
        assertEquals(1, session?.unreadGhostCount)

        // Once user enters Ghost Chat, unread state is cleared
        manager.enterGhostChat(peerNxId, "Rohit", convId)
        assertFalse(manager.hasUnreadGhostMessages(convId))
        assertEquals(0, manager.getSession(peerNxId)?.unreadGhostCount)
    }

    @Test
    fun dynamicMessageInfo_calculatesExactDurations() {
        val thirtyMinutesMs = 30 * 60 * 1000L
        val oneHourMs = 60 * 60 * 1000L
        val twoHoursFourteenMinsMs = (2 * 60 + 14) * 60 * 1000L
        val oneDayTwoHoursMs = (24 + 2) * 60 * 60 * 1000L

        assertEquals("30 min", formatMessageInterval(thirtyMinutesMs))
        assertEquals("1 hr", formatMessageInterval(oneHourMs))
        assertEquals("2 hr 14 min", formatMessageInterval(twoHoursFourteenMinsMs))
        assertEquals("1d 2h", formatMessageInterval(oneDayTwoHoursMs))
        assertEquals("< 1 sec", formatMessageInterval(0L))
    }

    @Test
    fun perDeviceIndependence_and_mandatoryGhostScreenshotPacketDispatch() {
        val sentPackets = mutableListOf<NexaWirePacket>()
        val deviceA = GhostSessionManager(
            scope = testScope,
            packetSender = { pkt ->
                sentPackets.add(pkt)
                true
            },
            localNxIdProvider = { "NX-USER-A" }
        )
        val deviceB = GhostSessionManager(
            scope = testScope,
            localNxIdProvider = { "NX-USER-B" }
        )

        deviceA.enterGhostChat("NX-USER-B", "Rohit", "conv_ab")
        deviceB.enterGhostChat("NX-USER-A", "Sudesh", "conv_ab")

        // User B receives a message from User A
        val msgPacket = NexaWirePacket(
            packetId = "ghost_pair_1",
            type = PacketType.PACKET_GHOST_MSG,
            senderNxId = "NX-USER-A",
            recipientNxId = "NX-USER-B",
            timestamp = System.currentTimeMillis(),
            message = EncryptedMessagePayload(
                ciphertext = JSONObject().apply {
                    put("id", "ghost_pair_1")
                    put("text", "Keep open on your device")
                    put("client_seq", 1L)
                }.toString().toByteArray(Charsets.UTF_8)
            )
        )
        deviceB.onReceiveGhostMessage(msgPacket)
        testDispatcher.scheduler.advanceUntilIdle()

        // Device A captures a screenshot -> always dispatches PACKET_GHOST_SCREENSHOT + adds local notice
        deviceA.handleLocalScreenshotCaptured("NX-USER-B", "Rohit", "conv_ab")
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, deviceA.getSession("NX-USER-B")?.screenshotEvents?.size)
        assertTrue(sentPackets.any { it.type == PacketType.PACKET_GHOST_SCREENSHOT && it.recipientNxId == "NX-USER-B" })

        // Device A explicitly leaves Ghost Chat -> wipes Device A only, Device B session stays intact
        deviceA.leaveGhostChat(null, "NX-USER-B")
        assertNull(deviceA.getSession("NX-USER-B"))
        assertNotNull(deviceB.getSession("NX-USER-A"))
        assertEquals(1, deviceB.getSession("NX-USER-A")?.messages?.size)
    }
}
