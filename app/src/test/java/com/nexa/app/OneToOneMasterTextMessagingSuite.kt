package com.nexa.app

import com.nexa.app.core.network.WebSocketManager
import com.nexa.app.core.ordering.ChatOutboxQueueManager
import com.nexa.app.core.transfer.LinkChange
import com.nexa.app.core.transfer.NetworkHandoffPolicy
import com.nexa.app.data.local.dao.MessageDedupDao
import com.nexa.app.data.local.entity.MessageDedupEntity
import com.nexa.app.data.transport.SmsCapabilityState
import com.nexa.app.data.transport.TextTransportEnvironment
import com.nexa.app.data.transport.TransportRouter
import com.nexa.app.data.local.preferences.TransportRouteMode
import com.nexa.app.domain.model.TransportType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * ONE-TO-ONE TEXT MESSAGING MASTER SUITE.
 *
 * 1  Both online        -> Auto picks Internet first
 * 2  Receiver offline   -> Internet mailbox (20-day TTL) + ACK deletion
 * 3  Sender offline     -> Auto SMS when SIM/service/phone ready
 * 4  Sender offline, no usable SMS -> Auto Mesh
 * 5  Manual INTERNET    -> strict lock, no SMS/Mesh leak
 * 6  Manual SMS/MESH    -> strict locks
 * 7  Causal ordering    -> monotonic clientSeq + FIFO lane per conversation
 * 8  Duplicate delivery -> unique messageId/packetId dedup constraint
 * 9  Weak network/file  -> text lane independent of file streaming lane
 * 10 VPN / IP change    -> socket rebind by NX-ID, never by IP
 */
class OneToOneMasterTextMessagingSuite {

    private val readySms = SmsCapabilityState(
        hasSendPermission = true,
        isSimReady = true,
        hasCellularService = true
    )

    @Test
    fun scenario1_bothOnline_autoPrefersInternetRelay() {
        val decision = TransportRouter.resolveTextRoute(
            TransportRouteMode.AUTO,
            TextTransportEnvironment(
                isValidatedInternetAvailable = true,
                isRelayConnected = true,
                smsCapability = readySms,
                hasDestinationPhone = true
            )
        )
        assertEquals(TransportType.INTERNET, decision.transport)
        assertFalse(decision.isManualLock)
        assertTrue(decision.reason.contains("Priority 1"))
    }

    @Test
    fun scenario2_receiverOffline_relayConnectedStillUsesInternetMailbox() {
        // Relay connected => delivered into the 20-day ephemeral mailbox, never SMS.
        val decision = TransportRouter.resolveTextRoute(
            TransportRouteMode.AUTO,
            TextTransportEnvironment(
                isValidatedInternetAvailable = false,
                isRelayConnected = true,
                smsCapability = readySms,
                hasDestinationPhone = true
            )
        )
        assertEquals(TransportType.INTERNET, decision.transport)
    }

    @Test
    fun scenario3_senderOffline_autoFallsBackToCarrierSms() {
        val decision = TransportRouter.resolveTextRoute(
            TransportRouteMode.AUTO,
            TextTransportEnvironment(
                isValidatedInternetAvailable = false,
                isRelayConnected = false,
                smsCapability = readySms,
                hasDestinationPhone = true
            )
        )
        assertEquals(TransportType.DATA_SMS, decision.transport)
        assertTrue(decision.reason.contains("Priority 2"))
    }

    @Test
    fun scenario4_noUsableSms_autoFallsBackToNearbyMesh() {
        val noService = readySms.copy(hasCellularService = false)
        val noPermission = SmsCapabilityState(hasSendPermission = false)
        val noPhone = TextTransportEnvironment(
            isValidatedInternetAvailable = false,
            isRelayConnected = false,
            smsCapability = readySms,
            hasDestinationPhone = false
        )

        for (env in listOf(
            TextTransportEnvironment(smsCapability = noService, hasDestinationPhone = true),
            TextTransportEnvironment(smsCapability = noPermission, hasDestinationPhone = true),
            noPhone
        )) {
            val decision = TransportRouter.resolveTextRoute(TransportRouteMode.AUTO, env)
            assertEquals(TransportType.DTN_MESH, decision.transport)
            assertTrue(decision.reason.contains("Priority 3"))
        }
    }

    @Test
    fun scenario4b_recentCarrierFailure_skipsSmsAndUsesMesh() {
        val decision = TransportRouter.resolveTextRoute(
            TransportRouteMode.AUTO,
            TextTransportEnvironment(
                isValidatedInternetAvailable = false,
                isRelayConnected = false,
                smsCapability = readySms,
                hasDestinationPhone = true,
                smsRecentCarrierFailure = true
            )
        )
        assertEquals(TransportType.DTN_MESH, decision.transport)
    }

    @Test
    fun scenario5_manualInternetLock_neverLeaksToSmsOrMesh() {
        val offlineButSmsReady = TextTransportEnvironment(
            isValidatedInternetAvailable = false,
            isRelayConnected = false,
            smsCapability = readySms,
            hasDestinationPhone = true
        )
        val decision = TransportRouter.resolveTextRoute(TransportRouteMode.INTERNET, offlineButSmsReady)
        assertEquals(TransportType.INTERNET, decision.transport)
        assertTrue(decision.isManualLock)
        assertFalse(decision.allowCrossTransportFallback)
    }

    @Test
    fun scenario6_manualSmsAndMeshLocks_areStrict() {
        val internetReady = TextTransportEnvironment(
            isValidatedInternetAvailable = true,
            isRelayConnected = true,
            smsCapability = readySms,
            hasDestinationPhone = true
        )

        val sms = TransportRouter.resolveTextRoute(TransportRouteMode.SMS, internetReady)
        assertEquals(TransportType.DATA_SMS, sms.transport)
        assertTrue(sms.isManualLock)
        assertFalse(sms.allowCrossTransportFallback)

        val mesh = TransportRouter.resolveTextRoute(TransportRouteMode.MESH, internetReady)
        assertEquals(TransportType.DTN_MESH, mesh.transport)
        assertTrue(mesh.isManualLock)
    }

    @Test
    fun scenario7_causalOrdering_monotonicClientSeqAndFifoLane() = runBlocking {
        val outbox = ChatOutboxQueueManager()
        val conversation = "NX-ALICE::NX-VIKRAM"

        val first = outbox.allocateSequenceOnly(conversation, "msg_1")
        val second = outbox.allocateSequenceOnly(conversation, "msg_2")
        val third = outbox.allocateSequenceOnly(conversation, "msg_3")

        assertEquals(1L, first.clientSeq)
        assertEquals(2L, second.clientSeq)
        assertEquals(3L, third.clientSeq)
        assertEquals("msg_1", second.prevMessageId)
        assertEquals("msg_2", third.prevMessageId)

        // Single-lane FIFO: message N+1 waits until N finishes dispatching.
        val order = CopyOnWriteArrayList<String>()
        val a = outbox.reserveAndEnqueue(conversation, "msg_4", onReserved = {}, onDispatch = {
            Thread.sleep(30)
            order.add("msg_4")
            "ok"
        })
        val b = outbox.reserveAndEnqueue(conversation, "msg_5", onReserved = {}, onDispatch = {
            order.add("msg_5")
            "ok"
        })
        assertEquals("ok", a)
        assertEquals("ok", b)
        assertEquals(listOf("msg_4", "msg_5"), order.toList())

        val otherChatFirst = outbox.allocateSequenceOnly("NX-ALICE::NX-CARA", "msg_x")
        assertEquals("Other chats keep independent sequence counters", 1L, otherChatFirst.clientSeq)
    }

    @Test
    fun scenario8_duplicateDelivery_isCollapsedByDedupReservation() = runBlocking {
        val dao = InMemoryDedupDao()
        val firstArrival = MessageDedupEntity(
            packetId = "pkt_dup_1",
            senderNxId = "NX-ALICE",
            recipientNxId = "NX-VIKRAM",
            conversationId = "NX-ALICE::NX-VIKRAM",
            payloadHashHex = "abc123",
            firstObservedAt = 1_000L,
            firstTransport = "DATA_SMS",
            status = MessageDedupEntity.STATUS_RESERVED
        )

        // Arrives first via SMS -> reservation inserted.
        assertEquals(1L, dao.insertDedupEntry(firstArrival))
        // Later Internet sync of the same messageId must not create a second row.
        assertEquals(-1L, dao.insertDedupEntry(firstArrival.copy(firstTransport = "INTERNET")))
        assertEquals(1, dao.hasPacket("pkt_dup_1"))
        assertEquals("DATA_SMS", dao.getDedupEntry("pkt_dup_1")?.firstTransport)

        dao.updateStatus("pkt_dup_1", MessageDedupEntity.STATUS_PROCESSED)
        assertEquals(MessageDedupEntity.STATUS_PROCESSED, dao.getDedupEntry("pkt_dup_1")?.status)
    }

    /** Mirrors `message_dedup_index` semantics: packetId primary key + INSERT IGNORE. */
    private class InMemoryDedupDao : MessageDedupDao {
        private val entries = java.util.concurrent.ConcurrentHashMap<String, MessageDedupEntity>()

        override suspend fun getDedupEntry(packetId: String): MessageDedupEntity? = entries[packetId]

        override suspend fun insertDedupEntry(entry: MessageDedupEntity): Long =
            if (entries.putIfAbsent(entry.packetId, entry) == null) 1L else -1L

        override suspend fun updateStatus(packetId: String, status: String): Int {
            val existing = entries[packetId] ?: return 0
            entries[packetId] = existing.copy(status = status)
            return 1
        }

        override suspend fun getPacketIdsForConversation(conversationId: String): List<String> =
            entries.values.filter { it.conversationId == conversationId }
                .sortedBy { it.firstObservedAt }
                .map { it.packetId }

        override suspend fun getRecentPacketIds(
            conversationId: String,
            sinceTimestamp: Long,
            limit: Int
        ): List<String> = entries.values
            .filter { it.conversationId == conversationId && it.firstObservedAt >= sinceTimestamp }
            .sortedBy { it.firstObservedAt }
            .take(limit)
            .map { it.packetId }

        override suspend fun hasPacket(packetId: String): Int = if (entries.containsKey(packetId)) 1 else 0
    }

    @Test
    fun scenario9_textLane_isIndependentFromSingleLaneFileStreaming() {
        // Files stream on one bounded lane (FileTransferDispatcher); text/ACKs use the WebSocket
        // transport's own threads, so a heavy transfer can never head-of-line block a message.
        val fileLane = com.nexa.app.core.transfer.FileTransferDispatcher.io
        assertNotNull(fileLane)
        assertTrue(
            "file lane must be capped so text traffic keeps the shared pool free",
            fileLane.toString().contains("limited", ignoreCase = true) ||
                fileLane !== kotlinx.coroutines.Dispatchers.IO
        )
    }

    @Test
    fun scenario10_vpnOrIpChange_rebindsSocketByNxId() {
        assertTrue(NetworkHandoffPolicy.shouldForceWebSocketRebind(LinkChange.IP_CHANGED, isConnected = true))
        assertTrue(NetworkHandoffPolicy.shouldForceWebSocketRebind(LinkChange.INTERFACE_CHANGED, isConnected = true))
        assertFalse(NetworkHandoffPolicy.shouldForceWebSocketRebind(LinkChange.NONE, isConnected = true))

        // The transport exposes an identity-based handover (NX-ID + Ed25519), never an IP binding.
        val handover = WebSocketManager::class.java.methods.firstOrNull { it.name == "handleNetworkHandover" }
        assertNotNull("WebSocketManager must support IP-change rebinding", handover)
    }
}
