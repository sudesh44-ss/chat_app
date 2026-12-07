package com.nexa.app

import com.nexa.app.core.device.DeviceFanoutPolicy
import com.nexa.app.core.hardware.TransferPowerPolicy
import com.nexa.app.core.mesh.MeshDutyCycle
import com.nexa.app.core.security.MessageRevokePolicy
import com.nexa.app.core.security.ReplayGuard
import com.nexa.app.core.security.ViewOncePolicy
import com.nexa.app.core.sms.SmsSendFailover
import com.nexa.app.core.sync.BootResumePlanner
import com.nexa.app.core.time.ClockOffsetEstimator
import com.nexa.app.core.transfer.ChunkChecksum
import com.nexa.app.core.transfer.VaultDedupIndex
import com.nexa.app.core.util.MessageOrderingPolicy
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong

/**
 * #23 – #36 extreme / multi-device / hardware / telecom edge cases.
 */
class AdvancedEdgeCaseHardeningTests {

    // ---------- #23 Clock skew ----------

    @Test
    fun clockSkew_serverAnchorOverridesWrongDeviceClock() {
        val wall = AtomicLong(1_000_000L)
        val mono = AtomicLong(50_000L)
        val estimator = ClockOffsetEstimator(wallClock = { wall.get() }, monotonicMs = { mono.get() })

        // Device is 2 hours behind the server.
        wall.set(1_000_000L)
        val serverNow = 1_000_000L + 2 * 60 * 60 * 1000L
        assertTrue(estimator.onServerTime(serverNow))
        assertEquals(2 * 60 * 60 * 1000L, estimator.offsetMs)

        // Device wall clock jumps backwards by an hour: server time must not follow it.
        wall.set(1_000_000L - 3_600_000L)
        mono.addAndGet(5_000L)
        assertEquals(serverNow + 5_000L, estimator.serverNowMs())
    }

    @Test
    fun clockSkew_absurdSamplesRejected() {
        val estimator = ClockOffsetEstimator(
            wallClock = { 1_000L },
            monotonicMs = { 0L },
            maxSaneOffsetMs = 60_000L
        )
        assertFalse("a 10-year offset is nonsense", estimator.onServerTime(10L * 365 * 24 * 3600 * 1000))
        assertFalse(estimator.onServerTime(0L))
        assertTrue(estimator.onServerTime(30_000L))
    }

    @Test
    fun clockSkew_deviceTimestampsConvertedToServerTime() {
        val estimator = ClockOffsetEstimator(wallClock = { 10_000L }, monotonicMs = { 0L })
        assertTrue(estimator.onServerTime(5_000L)) // server 5s behind the local clock
        assertEquals(-5_000L, estimator.offsetMs)
        assertEquals(-4_000L, estimator.deviceToServer(1_000L))
        // Unsynced estimator is a pass-through.
        assertEquals(1_234L, ClockOffsetEstimator(wallClock = { 0L }, monotonicMs = { 0L }).deviceToServer(1_234L))
    }

    // ---------- #24 Dual-SIM failover ----------

    @Test
    fun dualSim_failoverCandidateSelection() {
        assertEquals(
            2,
            SmsSendFailover.nextSubscription(
                availableSubscriptionIds = listOf(1, 2),
                preferredSubscriptionId = 1,
                systemDefaultSubscriptionId = 1,
                triedSubscriptionIds = setOf(1)
            )
        )
        assertNull(
            SmsSendFailover.nextSubscription(listOf(1), triedSubscriptionIds = setOf(1))
        )
        assertTrue(SmsSendFailover.hasFailoverCandidate(listOf(1, 2), setOf(1)))
        assertFalse(SmsSendFailover.hasFailoverCandidate(listOf(1), setOf(1)))
    }

    @Test
    fun dualSim_retryableFailureCodes() {
        assertTrue(SmsSendFailover.isRetryableOnAnotherSim(SmsSendFailover.ERROR_NO_SERVICE))
        assertTrue(SmsSendFailover.isRetryableOnAnotherSim(SmsSendFailover.ERROR_RADIO_OFF))
        assertTrue(SmsSendFailover.isRetryableOnAnotherSim(SmsSendFailover.ERROR_LIMIT_EXCEEDED))
        assertFalse("encoding bug must not be retried on the other SIM",
            SmsSendFailover.isRetryableOnAnotherSim(SmsSendFailover.ERROR_NULL_PDU))
    }

    // ---------- #25 Deterministic ordering ----------

    @Test
    fun ordering_identicalOnBothDevicesRegardlessOfInputOrder() {
        val a = MessageOrderingPolicy.OrderKey(serverSeq = 10, clientSeq = 2, timestampMs = 1000, packetId = "m1")
        val b = MessageOrderingPolicy.OrderKey(serverSeq = 11, clientSeq = 1, timestampMs = 900, packetId = "m2")
        val pending = MessageOrderingPolicy.OrderKey(serverSeq = 0, clientSeq = 99, timestampMs = 1100, packetId = "m3", isPending = true)

        val deviceOne = MessageOrderingPolicy.sort(listOf(a, b, pending)).map { it.packetId }
        val deviceTwo = MessageOrderingPolicy.sort(listOf(pending, b, a)).map { it.packetId }
        assertEquals(listOf("m1", "m2", "m3"), deviceOne)
        assertEquals(deviceOne, deviceTwo)
    }

    @Test
    fun ordering_sameMillisecondTieBrokenByPacketId() {
        val x = MessageOrderingPolicy.OrderKey(0, 0, 500, "a")
        val y = MessageOrderingPolicy.OrderKey(0, 0, 500, "b")
        assertTrue(MessageOrderingPolicy.compare(x, y) < 0)
        assertEquals(MessageOrderingPolicy.sort(listOf(y, x)).map { it.packetId }, listOf("a", "b"))
    }

    // ---------- #26 Boot resume ----------

    @Test
    fun bootResume_partialWithinTtlResumedOutgoingFirst() {
        val now = 100L * 24 * 60 * 60 * 1000
        val incoming = BootResumePlanner.ResumableTransfer("in1", true, 100, 1000, now - 1_000)
        val outgoing = BootResumePlanner.ResumableTransfer("out1", false, 500, 1000, now - 5_000)
        val done = BootResumePlanner.ResumableTransfer("done", false, 1000, 1000, now - 1_000)
        val empty = BootResumePlanner.ResumableTransfer("zero", false, 0, 1000, now - 1_000)

        val plan = BootResumePlanner.resumePlan(listOf(incoming, outgoing, done, empty), now)
        assertEquals(listOf("out1", "in1"), plan.map { it.transferId })
    }

    @Test
    fun bootResume_expiredPartsAreNotResumed() {
        val now = 30L * 24 * 60 * 60 * 1000
        val old = BootResumePlanner.ResumableTransfer("old", false, 10, 100, now - BootResumePlanner.BUFFER_TTL_MS - 1)
        assertTrue(BootResumePlanner.resumePlan(listOf(old), now).isEmpty())
        assertEquals(listOf("old"), BootResumePlanner.expiredTransfers(listOf(old), now).map { it.transferId })
    }

    // ---------- #27 Battery / thermal ----------

    @Test
    fun powerPolicy_gentleModeOnlyWhenBatteryLowAndUnpluggedOrSevereThermal() {
        val low = TransferPowerPolicy.Snapshot(batteryPercent = 10, isCharging = false, thermalStatus = 0)
        val lowCharging = low.copy(isCharging = true)
        val hot = TransferPowerPolicy.Snapshot(batteryPercent = 80, isCharging = false, thermalStatus = TransferPowerPolicy.THERMAL_SEVERE)

        assertTrue(TransferPowerPolicy.isBatterySaverActive(low))
        assertFalse(TransferPowerPolicy.isGentleMode(lowCharging))
        assertTrue(TransferPowerPolicy.isGentleMode(hot))
        assertEquals(TransferPowerPolicy.GENTLE_PILL_TEXT, TransferPowerPolicy.statusPill(low))
        assertNull(TransferPowerPolicy.statusPill(TransferPowerPolicy.Snapshot(90, true, 0)))
    }

    @Test
    fun powerPolicy_capsChunkAndThrottles() {
        val low = TransferPowerPolicy.Snapshot(8, false, 0)
        val normal = TransferPowerPolicy.Snapshot(90, true, 0)
        assertEquals(8 * 1024, TransferPowerPolicy.effectiveChunkSize(64 * 1024, low))
        assertEquals(64 * 1024, TransferPowerPolicy.effectiveChunkSize(64 * 1024, normal))
        assertTrue(TransferPowerPolicy.interChunkDelayMs(low) > 0)
        assertEquals(0L, TransferPowerPolicy.interChunkDelayMs(normal))
    }

    // ---------- #28/#29 Vault dedup ----------

    @Test
    fun vaultDedup_verifiedHashSkipsScanAndCopy() {
        val dir = Files.createTempDirectory("nexa_vault").toFile()
        val hash = "ab".repeat(32)
        val file = VaultDedupIndex.contentAddressedFile(dir, hash, "mp4")
        file.writeBytes(ByteArray(1024))

        val verified = VaultDedupIndex.lookup(dir, hash, "mp4", 1024L) { it == hash }
        assertEquals(VaultDedupIndex.VaultState.VERIFIED, verified.state)
        assertTrue(verified.skipScan && verified.skipCopy)

        val unverified = VaultDedupIndex.lookup(dir, hash, "mp4", 1024L) { false }
        assertFalse(unverified.skipScan)

        val wrongSize = VaultDedupIndex.lookup(dir, hash, "mp4", 999L) { true }
        assertEquals(VaultDedupIndex.VaultState.PARTIAL, wrongSize.state)
        assertFalse(wrongSize.skipCopy)
        dir.deleteRecursively()
    }

    @Test
    fun vaultDedup_pathIsTraversalSafe() {
        val dir = File("vault")
        val path = VaultDedupIndex.contentAddressedFile(dir, "../../etc/passwd", "sh")
        assertTrue(path.parentFile == dir)
        assertFalse(path.name.contains("/"))
        assertFalse(path.name.contains(".."))
    }

    // ---------- #36 Chunk checksums ----------

    @Test
    fun chunkChecksum_crcRoundTrip() {
        val payload = ByteArray(2048) { (it % 251).toByte() }
        val framed = ChunkChecksum.encodeChunkWithCrc(payload)
        assertEquals(payload.size + 4, framed.size)
        assertArrayEquals(payload, ChunkChecksum.decodeAndVerify(framed))
    }

    @Test
    fun chunkChecksum_bitFlipRejectedAndOnlyThatChunkReRequested() {
        val bytes = ByteArray(ChunkChecksum.DEFAULT_CHUNK_SIZE * 2 + 10) { it.toByte() }
        val chunks = ChunkChecksum.frame(bytes)
        assertEquals(3, chunks.size)

        val received = chunks.associate { it.index to it.bytes }.toMutableMap()
        received[1] = received.getValue(1).copyOf().also { it[0] = (it[0].toInt() xor 0x01).toByte() }

        val result = ChunkChecksum.verify(chunks.map { it.crc32 }, received)
        assertTrue(result is ChunkChecksum.VerifyResult.Corrupt)
        assertEquals(listOf(1), (result as ChunkChecksum.VerifyResult.Corrupt).indices)

        // Framed chunk with a flipped byte fails its own CRC.
        val framed = ChunkChecksum.encodeChunkWithCrc(chunks[1].bytes)
        framed[5] = (framed[5].toInt() xor 0x01).toByte()
        assertNull(ChunkChecksum.decodeAndVerify(framed))
    }

    // ---------- #30 Multi-device fan-out ----------

    @Test
    fun multiDevice_filesUploadOnceButCekWrappedForEveryDevice() {
        val devices = listOf(
            DeviceFanoutPolicy.LinkedDevice("phone", "aa".repeat(32)),
            DeviceFanoutPolicy.LinkedDevice("laptop", "bb".repeat(32)),
            DeviceFanoutPolicy.LinkedDevice("old-tablet", "cc".repeat(32), isRevoked = true)
        )
        val plan = DeviceFanoutPolicy.plan(devices, isFileTransfer = true)
        assertEquals(listOf("phone", "laptop"), plan.cekRecipients)
        assertEquals(1, DeviceFanoutPolicy.uploadsRequired(plan))
        assertEquals(1, plan.skippedRevoked)

        val text = DeviceFanoutPolicy.plan(devices, isFileTransfer = false)
        assertEquals(listOf("phone", "laptop"), text.textRecipients)
        assertEquals(0, DeviceFanoutPolicy.uploadsRequired(text))
    }

    // ---------- #31 Replay guard ----------

    @Test
    fun replayGuard_dropsDuplicatesWithinWindowAndIsolatesSenders() {
        var now = 1_000L
        val guard = ReplayGuard(clock = { now })
        assertTrue(guard.firstSeen("msg-1", "NX-A"))
        assertFalse("replay must be rejected", guard.firstSeen("msg-1", "NX-A"))
        assertTrue("different sender may reuse the id", guard.firstSeen("msg-1", "NX-B"))
        assertFalse(guard.firstSeen("", "NX-A"))
        assertTrue(guard.isTimestampAcceptable(now))
        assertFalse(guard.isTimestampAcceptable(now - 25L * 60 * 60 * 1000))
    }

    @Test
    fun replayGuard_windowExpiryAllowsLegitimateResend() {
        var now = 0L
        val guard = ReplayGuard(windowMs = 1_000L, clock = { now })
        assertTrue(guard.firstSeen("m", "NX-A"))
        now = 2_000L
        assertTrue("outside the 24h-style window the entry is purged", guard.firstSeen("m", "NX-A"))
    }

    // ---------- #32 Revoke ----------

    @Test
    fun revoke_purgesServerBufferAndWipesReceiverSide() {
        val decision = MessageRevokePolicy.decide(
            uploadCompleted = true,
            receiverAcknowledged = true,
            hasAttachment = true
        )
        assertTrue(decision.purgeServerCopy)
        assertTrue(decision.notifyReceiver)
        assertTrue(decision.wipeReceiverVault)
        assertEquals("This message was deleted", decision.tombstoneText)

        val incoming = MessageRevokePolicy.onIncomingRevoke(hasAttachment = true)
        assertTrue(incoming.wipeReceiverVault)
        assertEquals(MessageRevokePolicy.TOMBSTONE_TEXT, incoming.tombstoneText)
    }

    // ---------- #34 Mesh duty cycle ----------

    @Test
    fun meshDutyCycle_burstsAndInterleavesNeighbours() {
        assertTrue(MeshDutyCycle.isScanWindow(0))
        assertTrue(MeshDutyCycle.isScanWindow(MeshDutyCycle.SCAN_WINDOW_MS - 1))
        assertFalse(MeshDutyCycle.isScanWindow(MeshDutyCycle.SCAN_WINDOW_MS))
        assertEquals(
            MeshDutyCycle.CYCLE_MS - MeshDutyCycle.SCAN_WINDOW_MS,
            MeshDutyCycle.msUntilNextScan(MeshDutyCycle.SCAN_WINDOW_MS)
        )
        assertTrue(MeshDutyCycle.scanDutyFraction() <= 0.35)

        val phaseA = MeshDutyCycle.phaseOffsetFor("NX-AAAA")
        val phaseB = MeshDutyCycle.phaseOffsetFor("NX-BBBB")
        assertTrue("different devices must not share the same sleep phase", phaseA != phaseB)
    }

    // ---------- #35 View Once ----------

    @Test
    fun viewOnce_blocksScreenshotGalleryAndZeroFills() {
        assertTrue(ViewOncePolicy.requiresFlagSecure(isViewOnceMessage = true))
        assertFalse(ViewOncePolicy.requiresFlagSecure(isViewOnceMessage = false))
        assertFalse(ViewOncePolicy.canExportToGallery(true))
        assertTrue(ViewOncePolicy.canExportToGallery(false))
        assertFalse(ViewOncePolicy.canReopen(isAlreadyOpened = true, downloadedAtMs = 0, nowMs = 10, ttlMs = 100))

        val file = Files.createTempFile("nexa_view_once", ".jpg").toFile()
        file.writeBytes(ByteArray(4096) { 7 })
        assertTrue(ViewOncePolicy.zeroFillAndDelete(file))
        assertFalse(file.exists())
    }
}
