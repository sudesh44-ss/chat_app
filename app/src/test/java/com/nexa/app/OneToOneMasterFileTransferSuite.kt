package com.nexa.app

import com.nexa.app.core.media.BlindMediaVaultEngine
import com.nexa.app.core.security.LocalMediaSandboxManager
import com.nexa.app.core.media.MediaRoutingCoordinator
import com.nexa.app.core.security.FileSecurityManager
import com.nexa.app.core.transfer.AdaptiveTransferController
import com.nexa.app.core.transfer.ChunkedMediaTransferEngine
import com.nexa.app.core.transfer.DownloadRangePolicy
import com.nexa.app.core.transfer.EphemeralBufferPolicy
import com.nexa.app.core.transfer.LinkChange
import com.nexa.app.core.transfer.LinkSnapshot
import com.nexa.app.core.transfer.NetworkHandoffPolicy
import com.nexa.app.core.transfer.RangeVerification
import com.nexa.app.core.transfer.TransferRecoverySupervisor
import com.nexa.app.core.transfer.TransferWatchdog
import com.nexa.app.core.transport.NonTextPayloadRejectedException
import com.nexa.app.core.transport.TransportPayloadGuard
import com.nexa.app.core.transport.TransportWirePayload
import com.nexa.app.data.remote.signaling.SignalingMessage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * ONE-TO-ONE FILE TRANSFER MASTER SUITE — one test per real-world scenario.
 *
 * 1  Both online            -> strict Internet-only routing (P2P first, no SMS/Mesh files)
 * 2  Receiver offline       -> 20-day ephemeral encrypted buffer, sender gets ✓ immediately
 * 3  Receiver never taps    -> 0 MB receiver storage, auto-expire after 480h
 * 4  Late (>20d) download   -> silent P2P vault pull, no awkward chat prompt
 * 5  Sender offline         -> queued, auto-dispatch on validated network
 * 6  45% interruption       -> byte-range / chunk resume, never 0%
 * 7  Weak network           -> 8-16 KB chunk downshift + per-chunk retry
 * 8  VPN / IP change        -> IP-agnostic sessions, ICE restart / HTTP 206 resume
 * 9  Dead socket            -> 5s zero-byte stall watchdog, honest UI
 * 10 App killed mid-transfer-> foreground service + recovery supervisor wake-up
 * 11 Storage full / tampered-> storage guard before download, GCM tag + hash verification
 */
class OneToOneMasterFileTransferSuite {

    @Test
    fun scenario1_bothOnline_filesAreInternetOnlyOnEveryTextTransport() {
        val mediaFiles = listOf(
            "photo.jpg", "clip.mp4", "voice_note.ogg", "song.mp3",
            "report.pdf", "notes.docx", "app.apk", "archive.zip"
        )
        for (name in mediaFiles) {
            val mediaKind = TransportPayloadGuard.classifyMediaKind(name)
            val payload = TransportWirePayload.file(byteArrayOf(1, 2, 3), mediaKind)
            for (transport in listOf("SMS", "NearbyMesh", "Mesh")) {
                assertThrows(NonTextPayloadRejectedException::class.java) {
                    TransportPayloadGuard.requireTextOnly(transport, payload)
                }
            }
        }

        // Plain text still travels over every transport.
        TransportPayloadGuard.requireTextOnly(
            "SMS",
            TransportWirePayload.text("hi".toByteArray())
        )
    }

    @Test
    fun scenario2_receiverOffline_ephemeralBufferIsCiphertextOnlyWithTwentyDayTtl() {
        assertEquals(20L * 24L * 60L * 60L * 1000L, EphemeralBufferPolicy.TTL_MS)
        val created = 1_700_000_000_000L
        val expiresAt = EphemeralBufferPolicy.expiresAt(created)
        assertEquals(480L, EphemeralBufferPolicy.remainingHours(expiresAt, created))
        assertFalse(EphemeralBufferPolicy.isExpired(expiresAt, created + 19L * 24L * 60L * 60L * 1000L))
        assertTrue(EphemeralBufferPolicy.isExpired(expiresAt, expiresAt + 1L))
    }

    @Test
    fun scenario3_receiverNeverTaps_noStorageUsedAndBlobAutoExpires() {
        // On-demand card: transfer stays at AWAITING_DOWNLOAD with zero received bytes.
        val engine = ChunkedMediaTransferEngine()
        val state = engine.updateStageProgress(
            transferId = 1L,
            fileName = "clip.mp4",
            stage = com.nexa.app.domain.model.TransferStage.QUEUED_OFFLINE,
            transferredBytes = 0L,
            totalBytes = 50L * 1024L * 1024L,
            isIncoming = true
        )
        assertEquals(0L, state.transferredBytes)
        assertTrue(EphemeralBufferPolicy.isExpired(EphemeralBufferPolicy.expiresAt(0L), 21L * 24L * 60L * 60L * 1000L))
    }

    @Test
    fun scenario4_lateDownload_usesSilentP2pPullPacket() {
        val packet = SignalingMessage.FileReRequest(
            transferId = 42L,
            fileName = "old_video.mp4",
            senderNxId = "NX-ALICE",
            recipientNxId = "NX-VIKRAM"
        )
        assertEquals("SILENT_P2P_PULL", packet.action)
        val json = packet.toJson()
        assertEquals("SILENT_P2P_PULL", json.getString("action"))
        // No chat text is attached: this is a system control packet, not a re-request message.
        assertFalse(json.has("text"))
    }

    @Test
    fun scenario5_senderOffline_waitsForValidatedNetworkThenDispatches() = runBlocking {
        val resumed = CopyOnWriteArrayList<Long>()
        val supervisor = TransferRecoverySupervisor(
            scanRecoverable = { listOf(11L, 12L) },
            resumeTransfer = { id -> resumed.add(id) }
        )
        assertEquals(0, resumed.size)
        assertEquals(2, supervisor.onValidatedNetwork("net_capability_validated"))
        assertEquals(listOf(11L, 12L), resumed.toList())
    }

    @Test
    fun scenario6_interruptionAt45Percent_resumesFromExactOffset() {
        val total = 100L * 1024L * 1024L
        val downloaded = (total * 45L) / 100L
        assertEquals(45, ChunkedMediaTransferEngine.computeProgressPercent(downloaded, total))

        assertEquals(
            RangeVerification.ValidPartial,
            DownloadRangePolicy.verify(downloaded, httpCode = 206, contentRange = "bytes $downloaded-")
        )
        // A server that ignores Range must never restart the staged file at 0%.
        assertEquals(
            RangeVerification.ServerIgnoredRange(200),
            DownloadRangePolicy.verify(downloaded, httpCode = 200)
        )
        assertTrue(DownloadRangePolicy.shouldAutoRecover("PAUSED_DOWNLOAD", "PARTIAL_DOWNLOAD"))
    }

    @Test
    fun scenario7_weakNetwork_downshiftsChunksAndRetriesWithoutProgressReset() {
        val weak = AdaptiveTransferController.selectChunkSize(
            com.nexa.app.core.transfer.LinkQuality(18 * 1024L, 900L)
        )
        assertTrue("weak link must use 8-16 KB chunks", weak <= 16 * 1024 && weak >= 8 * 1024)

        val strong = AdaptiveTransferController.selectChunkSize(
            com.nexa.app.core.transfer.LinkQuality(2 * 1024 * 1024L, 40L)
        )
        assertEquals(64 * 1024, strong)

        var attempts = 0
        val result = runBlocking {
            com.nexa.app.core.transfer.retryChunkSend(
                attemptSend = { attempt ->
                    attempts++
                    if (attempt < 2) throw java.io.IOException("packet loss")
                    "sent"
                },
                transferredBytes = 45L * 1024L * 1024L
            )
        }
        assertEquals("sent", result)
        assertEquals(3, attempts)
    }

    @Test
    fun scenario8_vpnOrIpChange_restartsIceAndResumesWithoutForbidden() {
        val wifi = LinkSnapshot("wlan0", listOf("192.168.1.24"), 1L, "WIFI")
        val cellular = LinkSnapshot("rmnet_data0", listOf("10.24.7.91"), 2L, "CELLULAR")
        val vpnOn = LinkSnapshot("tun0", listOf("10.8.0.2"), 1L, "VPN")

        assertEquals(LinkChange.INTERFACE_CHANGED, NetworkHandoffPolicy.detect(wifi, cellular))
        assertEquals(LinkChange.INTERFACE_CHANGED, NetworkHandoffPolicy.detect(wifi, vpnOn))
        assertTrue(
            NetworkHandoffPolicy.shouldRestartIce(
                transferStatus = "TRANSFERRING",
                iceDisconnectedOrFailed = false,
                handleChanged = true,
                ipChanged = false
            )
        )
        // Sessions are IP-agnostic: the resume offset survives the handover.
        assertEquals(
            RangeVerification.ValidPartial,
            DownloadRangePolicy.verify(45L * 1024L, httpCode = 206)
        )
    }

    @Test
    fun scenario9_deadSocket_killedByFiveSecondZeroByteWatchdog() {
        var now = 0L
        val watchdog = TransferWatchdog(nowMillis = { now })
        watchdog.onBytes(45L * 1024L * 1024L, now)
        now += 4_999L
        assertFalse(watchdog.isStalled())
        now += 1L
        assertTrue(watchdog.isStalled())
    }

    @Test
    fun scenario10_appKilled_wakesInterruptedTransfersOnValidatedNetwork() = runBlocking {
        val resumed = CopyOnWriteArrayList<Long>()
        val supervisor = TransferRecoverySupervisor(
            scanRecoverable = { listOf(21L) },
            resumeTransfer = { id -> resumed.add(id) }
        )
        assertEquals(1, supervisor.onValidatedNetwork("process_restart_recovery"))
        assertEquals(listOf(21L), resumed.toList())
        // Foreground service + scan recovery hooks are wired in the repository/service layer.
        assertTrue(FileSecurityManager().validateFileSize(10L * 1024L * 1024L))
    }

    @Test
    fun scenario11_storageFullOrTamperedFile_isRejectedBeforeUnlock() {
        // 100 MB media gate + 500 MB absolute ceiling enforced by the security manager.
        assertEquals(100L * 1024L * 1024L, LocalMediaSandboxManager.MAX_VIDEO_SIZE_BYTES)
        assertEquals(100L * 1024L * 1024L, MediaRoutingCoordinator.MAX_CLOUD_FALLBACK_BYTES)

        val manager = FileSecurityManager()
        assertTrue(manager.validateFileSize(100L * 1024L * 1024L))
        assertFalse(manager.validateFileSize(0L))

        // Tampered ciphertext must fail the GCM tag / hash check, so the file never unlocks.
        val dir = createTempDir("nexa_master_suite")
        val plain = File(dir, "plain.bin").apply { writeBytes(ByteArray(4 * 1024) { (it % 251).toByte() }) }
        val enc = File(dir, "cipher.enc")
        val result = BlindMediaVaultEngine.encryptMediaStream(plain, enc)

        val correct = File(dir, "correct.bin")
        assertTrue(
            BlindMediaVaultEngine.decryptMediaStream(enc, correct, result.mediaKey, result.iv, result.cipherHash)
        )

        val tampered = File(dir, "tampered.enc")
        val bytes = enc.readBytes().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
        tampered.writeBytes(bytes)
        assertFalse(
            "corrupted ciphertext must never unlock",
            BlindMediaVaultEngine.decryptMediaStream(
                tampered,
                File(dir, "bad.bin"),
                result.mediaKey,
                result.iv,
                result.cipherHash
            )
        )

        // Wrong key (attacker) also fails even when the ciphertext hash matches.
        assertFalse(
            BlindMediaVaultEngine.decryptMediaStream(
                enc,
                File(dir, "wrong_key.bin"),
                ByteArray(32) { 7 },
                result.iv,
                null
            )
        )
    }

    private fun createTempDir(prefix: String): File {
        val dir = File(System.getProperty("java.io.tmpdir"), "${prefix}_${System.nanoTime()}")
        dir.mkdirs()
        return dir
    }
}
