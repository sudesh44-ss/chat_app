package com.nexa.app

import com.nexa.app.core.group.GroupConfig
import com.nexa.app.core.group.GroupStatusManager
import com.nexa.app.core.group.nexa.ConsensusProposal
import com.nexa.app.core.group.nexa.GroupSosBeacon
import com.nexa.app.core.group.nexa.SplitExpense
import com.nexa.app.core.proto.NexaWirePacket
import com.nexa.app.core.proto.PacketType
import com.nexa.app.core.status.Status24hVaultManager
import com.nexa.app.core.status.StatusAudienceMode
import com.nexa.app.core.status.StatusDeliverySource
import com.nexa.app.core.status.StatusRingMetadata
import com.nexa.app.data.local.entity.ContactStatus
import com.nexa.app.presentation.chat.components.NexaGroupCardCodec
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PersonalAndGroupStatusTests {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun status24hVault_encryptsUnder15Mb_buildsSub4KbRingMetadata_andAutoPurges() {
        val vaultDir = tempFolder.newFolder("nexa_status_vault")
        val manager = Status24hVaultManager(vaultDir)
        val rawPayload = "Private NEXA 24h status video bytes".toByteArray()

        val staged = manager.stageEncryptedStatus(
            authorNxId = "NX-SUDESH",
            plainMediaBytes = rawPayload,
            audienceMode = StatusAudienceMode.ALL_CONTACTS,
            nowEpochMs = 1_000_000L
        )
        assertTrue(staged.encryptedFile.exists())
        assertTrue(staged.metadata.mediaObjectKey.startsWith("status_24h/NX-SUDESH/"))

        val wireBytes = staged.metadata.toWireEnvelope()
        assertTrue("Ring card must stay <= 4 KB", wireBytes.size <= StatusRingMetadata.MAX_METADATA_BYTES)
        val decoded = StatusRingMetadata.fromWireEnvelope(wireBytes)
        assertNotNull(decoded)
        assertEquals(staged.metadata.statusId, decoded!!.statusId)
        assertEquals(staged.metadata.cekHex, decoded.cekHex)

        // Revoke shreds encrypted file immediately
        assertTrue(manager.revokeAndShred(staged.metadata.statusId))
        assertFalse(staged.encryptedFile.exists())

        // Auto-purge after 24h TTL removes expired status files
        val oldStaged = manager.stageEncryptedStatus(
            authorNxId = "NX-SUDESH",
            plainMediaBytes = rawPayload,
            nowEpochMs = 10_000L
        )
        val purged = manager.purgeExpiredVaultFiles(nowEpochMs = 10_000L + Status24hVaultManager.STATUS_TTL_MS + 1L)
        assertEquals(1, purged)
        assertFalse(oldStaged.encryptedFile.exists())
    }

    @Test
    fun status24hDelivery_prefersP2pWhenAuthorOnline_andFallsBackToHttp206Range() {
        val authorVault = Status24hVaultManager(tempFolder.newFolder("author_vault"))
        val plain = ByteArray(48 * 1024) { (it % 251).toByte() }
        val staged = authorVault.stageEncryptedStatus("NX-ALICE", plain)
        val cipher = staged.ciphertextBytes

        val rangeRequests = mutableListOf<String>()
        val rangeClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val rangeHeader = req.header("Range").orEmpty()
                rangeRequests += rangeHeader
                val bounds = rangeHeader.removePrefix("bytes=").split("-")
                val start = bounds[0].toInt()
                val end = bounds[1].toInt().coerceAtMost(cipher.lastIndex)
                val slice = cipher.copyOfRange(start, end + 1)
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(206)
                    .message("Partial Content")
                    .body(slice.toResponseBody("application/octet-stream".toMediaType()))
                    .build()
            })
            .build()

        val viewerVault = Status24hVaultManager(tempFolder.newFolder("viewer_vault"), rangeClient)
        val remoteMeta = staged.metadata.copy(downloadUrl = "https://relay.nexa.local/status_24h/item.enc")

        // When author is offline -> HTTP 206 partial range stream decrypts cleanly
        val r2Resolved = viewerVault.resolveOnTapMedia(
            meta = remoteMeta,
            isAuthorOnline = false,
            chunkSizeBytes = 16 * 1024
        )
        assertNotNull(r2Resolved)
        assertEquals(StatusDeliverySource.R2_RANGE_24H, r2Resolved!!.source)
        assertArrayEquals(plain, r2Resolved.plainBytes)
        assertTrue("Expected multi-chunk HTTP 206 Range requests", rangeRequests.size >= 2)

        // Fresh viewer with online author -> WebRTC P2P pull used directly (0 cloud egress)
        val p2pViewer = Status24hVaultManager(tempFolder.newFolder("p2p_viewer"), rangeClient)
        val p2pResolved = p2pViewer.resolveOnTapMedia(
            meta = remoteMeta,
            isAuthorOnline = true,
            p2pPuller = { cipher }
        )
        assertNotNull(p2pResolved)
        assertEquals(StatusDeliverySource.WEBRTC_P2P, p2pResolved!!.source)
        assertArrayEquals(plain, p2pResolved.plainBytes)
    }

    @Test
    fun personalAudienceFilters_andGroupStatusPermissionsAndRevoke_workStrictly() {
        assertTrue(Status24hVaultManager.isViewerEligible("NX-BOB", ContactStatus.MUTUAL_FRIEND, StatusAudienceMode.ALL_CONTACTS))
        assertFalse(Status24hVaultManager.isViewerEligible("NX-STRANGER", null, StatusAudienceMode.ALL_CONTACTS))
        assertFalse(Status24hVaultManager.isViewerEligible("NX-PENDING", ContactStatus.REQUEST_SENT, StatusAudienceMode.ALL_CONTACTS))
        assertFalse(Status24hVaultManager.isViewerEligible("NX-BLOCKED", ContactStatus.BLOCKED, StatusAudienceMode.ALL_CONTACTS))
        assertFalse(Status24hVaultManager.isViewerEligible("NX-CHARLIE", ContactStatus.MUTUAL_FRIEND, StatusAudienceMode.EXCEPT, excludedNxIds = setOf("NX-CHARLIE")))
        assertTrue(Status24hVaultManager.isViewerEligible("NX-BOB", ContactStatus.CONTACT_VERIFIED, StatusAudienceMode.ONLY_SHARE_WITH, allowedNxIds = setOf("NX-BOB")))

        val gsm = GroupStatusManager()
        gsm.setEveryoneCanPostGroupStatus("GRP-1", false)
        assertTrue(gsm.postGroupStatus("GRP-1", "Team", "NX-MEM", "Member", GroupConfig.ROLE_MEMBER, "hi").isFailure)

        gsm.setEveryoneCanPostGroupStatus("GRP-1", true)
        val okRes = gsm.postGroupStatus("GRP-1", "Team", "NX-MEM", "Member", GroupConfig.ROLE_MEMBER, "24h notice")
        assertTrue(okRes.isSuccess)
        val item = okRes.getOrThrow()
        assertFalse("Unrelated peer cannot revoke member status", gsm.revokeGroupStatus("GRP-1", item.id, "NX-OTHER", isAdmin = false))
        assertTrue("Author can revoke own status", gsm.revokeGroupStatus("GRP-1", item.id, "NX-MEM", isAdmin = false))
    }

    @Test
    fun packetTypes27To31_andNexaGroupCardCodecs_roundtripCleanly() {
        for ((idx, pt) in listOf(
            27 to PacketType.PACKET_GROUP_EXPENSE_SETTLE,
            28 to PacketType.PACKET_GROUP_TASK_TOGGLE,
            29 to PacketType.PACKET_GROUP_CONSENSUS_SIGN,
            30 to PacketType.PACKET_STATUS_VIEWED_ACK,
            31 to PacketType.PACKET_STATUS_REVOKE
        )) {
            assertEquals(pt, PacketType.fromValue(idx))
            val pkt = NexaWirePacket(packetId = "p_$idx", type = pt, senderNxId = "NX-A", recipientNxId = "GRP-1", groupId = "GRP-1")
            assertEquals(pt, pkt.type)
        }

        val exp = SplitExpense("exp_1", "Hostel Pizza", "NX-ALICE", 120000L, listOf("NX-ALICE", "NX-BOB"))
        val decExp = NexaGroupCardCodec.decodeExpense(NexaGroupCardCodec.encodeExpense(exp))
        assertEquals(exp.expenseId, decExp?.expenseId)
        assertEquals(120000L, decExp?.amountMinor)

        val prop = ConsensusProposal("prop_1", "GRP-1", "Approve Hackathon budget", setOf("NX-ALICE", "NX-BOB"))
        val decProp = NexaGroupCardCodec.decodeConsensus(NexaGroupCardCodec.encodeConsensus(prop))
        assertEquals(prop.body, decProp?.body)

        val sos = GroupSosBeacon("GRP-1", "NX-SUDESH", 28.6139, 77.2090, 4, 1_700_000_000_000L, "Help")
        val decSos = NexaGroupCardCodec.decodeSos(NexaGroupCardCodec.encodeSos(sos))
        assertEquals(4, decSos?.batteryPercent)

        val tl = NexaGroupCardCodec.unwrapTimeLock(NexaGroupCardCodec.wrapTimeLock(999999L, "Exam Paper"))
        assertEquals(999999L to "Exam Paper", tl)
        assertEquals("Secret note", NexaGroupCardCodec.unwrapBurnAfterReading(NexaGroupCardCodec.wrapBurnAfterReading("Secret note")))
        assertNull(NexaGroupCardCodec.unwrapBurnAfterReading("Plain chat"))
    }
}
