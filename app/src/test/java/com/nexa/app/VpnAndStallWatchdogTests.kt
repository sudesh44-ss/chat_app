package com.nexa.app

import com.nexa.app.core.transfer.DownloadRangePolicy
import com.nexa.app.core.transfer.RangeVerification
import com.nexa.app.core.transfer.TransferRecoverySupervisor
import com.nexa.app.core.transfer.TransferWatchdog
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * VPN toggle / IP change hardening:
 * no fake-hope spinner on a dead socket (5-second zero-byte watchdog), strict HTTP 206 append,
 * honest offline pause state, and auto-wake of paused transfers on validated network.
 */
class VpnAndStallWatchdogTests {

    @Test
    fun watchdog_flagsZeroByteStallAfterFiveSeconds_andProgressResetsIt() {
        var now = 1_000L
        val watchdog = TransferWatchdog(nowMillis = { now })
        watchdog.onBytes(0L, now)

        now += 4_000L
        assertFalse("4s of no bytes is slow, not dead", watchdog.isStalled())

        now += 1_000L
        assertTrue("5s with zero bytes must abort the half-open socket", watchdog.isStalled())

        // A single progress update proves the socket is alive again.
        now += 500L
        watchdog.onBytes(1_024L, now)
        now += 4_000L
        assertFalse(watchdog.isStalled())
    }

    @Test
    fun watchdog_killsImmediatelyOnNetworkHandover_andStopsWhenFinished() {
        var now = 5_000L
        val watchdog = TransferWatchdog(nowMillis = { now })
        watchdog.onBytes(45_000L, now)

        watchdog.onNetworkHandover()
        assertTrue("VPN toggle must not wait for the 5s rule", watchdog.isStalled())
        assertTrue(watchdog.consumeHandover())
        assertFalse(watchdog.consumeHandover())

        watchdog.onFinished()
        assertFalse(watchdog.isStalled())
    }

    @Test
    fun resumedDownload_requiresHttp206_andRejects200ThatWouldRestartAtZero() {
        assertEquals(
            RangeVerification.NotAResumeRequest,
            DownloadRangePolicy.verify(requestedOffset = 0L, httpCode = 200)
        )
        assertEquals(
            RangeVerification.ValidPartial,
            DownloadRangePolicy.verify(
                requestedOffset = 45_000L,
                httpCode = 206,
                contentRange = "bytes 45000-99999/100000"
            )
        )
        assertEquals(
            RangeVerification.ServerIgnoredRange(200),
            DownloadRangePolicy.verify(requestedOffset = 45_000L, httpCode = 200)
        )
        assertEquals(
            RangeVerification.ServerIgnoredRange(206),
            DownloadRangePolicy.verify(
                requestedOffset = 45_000L,
                httpCode = 206,
                contentRange = "items 0-10/100"
            )
        )
    }

    @Test
    fun offlinePauseState_isHonestInsteadOfFakeDownloading() {
        val offline = DownloadRangePolicy.pausedUiState(isValidatedOnline = false)
        assertEquals("PAUSED_DOWNLOAD", offline.first)
        assertEquals("PARTIAL_DOWNLOAD_OFFLINE", offline.second)

        val online = DownloadRangePolicy.pausedUiState(isValidatedOnline = true)
        assertEquals("PARTIAL_DOWNLOAD", online.second)
    }

    @Test
    fun recoverySupervisor_wakesPausedTransfersInOrderOnValidatedNetwork() = runBlocking {
        val resumed = CopyOnWriteArrayList<Long>()
        val recoverable = listOf(9L, 3L, 7L)
        val supervisor = TransferRecoverySupervisor(
            scanRecoverable = { recoverable },
            resumeTransfer = { id -> resumed.add(id) }
        )

        assertEquals(3, supervisor.onValidatedNetwork("vpn_off"))
        assertEquals(listOf(3L, 7L, 9L), resumed.toList())
    }

    @Test
    fun recoverySupervisor_skipsFailuresAndReportsOnlyWokenTransfers() = runBlocking {
        val resumed = CopyOnWriteArrayList<Long>()
        val supervisor = TransferRecoverySupervisor(
            scanRecoverable = { listOf(1L, 2L) },
            resumeTransfer = { id ->
                if (id == 1L) throw IllegalStateException("blob expired")
                resumed.add(id)
            }
        )

        assertEquals(1, supervisor.onValidatedNetwork())
        assertEquals(listOf(2L), resumed.toList())
    }

    @Test
    fun autoRecoverPolicy_matchesOnlyPartiallyDownloadedPausedTransfers() {
        assertTrue(DownloadRangePolicy.shouldAutoRecover("PAUSED_DOWNLOAD", "PARTIAL_DOWNLOAD"))
        assertTrue(DownloadRangePolicy.shouldAutoRecover("RECONNECTING_DOWNLOAD", "PARTIAL_DOWNLOAD_OFFLINE"))
        assertFalse(DownloadRangePolicy.shouldAutoRecover("PAUSED_DOWNLOAD", "AWAITING_DOWNLOAD"))
        assertFalse(DownloadRangePolicy.shouldAutoRecover("COMPLETED", "PARTIAL_DOWNLOAD"))
    }
}
