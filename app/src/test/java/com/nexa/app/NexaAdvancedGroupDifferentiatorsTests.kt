package com.nexa.app

import com.nexa.app.core.group.nexa.CoViewingJoinResult
import com.nexa.app.core.group.nexa.CoViewingTransport
import com.nexa.app.core.group.nexa.CollapsedRow
import com.nexa.app.core.group.nexa.CollapsibleGroupMessage
import com.nexa.app.core.group.nexa.ConsensusProposal
import com.nexa.app.core.group.nexa.DigestSignal
import com.nexa.app.core.group.nexa.FocusDigestMessage
import com.nexa.app.core.group.nexa.GroupBurnAfterReadingTracker
import com.nexa.app.core.group.nexa.GroupConsensusSignOff
import com.nexa.app.core.group.nexa.GroupCoViewingController
import com.nexa.app.core.group.nexa.GroupDropBox
import com.nexa.app.core.group.nexa.GroupFocusDigestGenerator
import com.nexa.app.core.group.nexa.GroupNexaCrypto
import com.nexa.app.core.group.nexa.GroupNoiseCollapser
import com.nexa.app.core.group.nexa.GroupTimeLock
import com.nexa.app.core.group.nexa.RevealState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers the second NEXA-exclusive batch: cryptographic time-locked reveal,
 * burn-after-reading, on-device noise collapsing, focus digest, data cap, Ed25519
 * consensus sign-off and the offline QR drop box.
 */
class NexaAdvancedGroupDifferentiatorsTests {

    // ---------------------------------------------------------------- time lock

    @Test
    fun timeLockedReveal_staysSealedUntilUnlock_andRespectsServerClockOffset() {
        val now = 1_700_000_000_000L
        val unlockAt = now + 10L * 60L * 1000L

        assertEquals(RevealState.SEALED, GroupTimeLock.state(unlockAt, now))
        assertEquals(RevealState.SEALED, GroupTimeLock.state(unlockAt, now + 9L * 60L * 1000L))
        assertEquals(RevealState.UNLOCKED, GroupTimeLock.state(unlockAt, now + 10L * 60L * 1000L))
        assertEquals(RevealState.INVALID, GroupTimeLock.state(0L, now))

        // Device clock is 2 minutes behind; server offset correction unlocks on time.
        val slowDeviceNow = now + 8L * 60L * 1000L
        assertEquals(
            RevealState.UNLOCKED,
            GroupTimeLock.state(unlockAt, slowDeviceNow, clockOffsetMs = 2L * 60L * 1000L)
        )
        assertFalse(
            GroupTimeLock.canDecrypt(unlockAt, slowDeviceNow, 2L * 60L * 1000L, ceqKeyPresent = false)
        )
        assertTrue(GroupTimeLock.canDecrypt(unlockAt, slowDeviceNow, 2L * 60L * 1000L, ceqKeyPresent = true))

        assertTrue(GroupTimeLock.sealedLabel(unlockAt, now).contains("10m"))
        assertEquals(0L, GroupTimeLock.remainingMs(unlockAt, now + 11L * 60L * 1000L))
        assertTrue(GroupTimeLock.isValidLock(now + GroupTimeLock.MAX_LOCK_AHEAD_MS, now))
        assertFalse(GroupTimeLock.isValidLock(now + GroupTimeLock.MAX_LOCK_AHEAD_MS + 1, now))
    }

    // ---------------------------------------------------------------- burn after reading

    @Test
    fun burnAfterReading_wipesExactlyTenSecondsAfterFirstRead_andNeverExtends() {
        val tracker = GroupBurnAfterReadingTracker()
        val now = 1_700_000_000_000L

        assertNull(tracker.schedule("m1"))
        val first = tracker.markRead("m1", now)!!
        assertEquals(now + 10_000L, first.expiresAtEpochMs)

        val second = tracker.markRead("m1", now + 7_000L)!!
        assertEquals("re-read must not extend the countdown", first.expiresAtEpochMs, second.expiresAtEpochMs)

        assertFalse(tracker.isExpired("m1", now + 9_999L))
        assertTrue(tracker.isExpired("m1", now + 10_000L))
        assertEquals(3_000L, tracker.remainingMs("m1", now + 7_000L))
        assertEquals(listOf("m1"), tracker.dueForWipe(now + 10_000L))

        val buffer = byteArrayOf(9, 8, 7, 6)
        tracker.zeroFill(buffer)
        assertTrue(buffer.all { it == 0.toByte() })

        assertEquals(listOf("m1"), tracker.consumeDue(now + 10_000L))
        assertNull(tracker.schedule("m1"))
    }

    // ---------------------------------------------------------------- noise collapser

    @Test
    fun noiseCollapser_stacksConsecutiveDuplicates_andBreaksRuns() {
        val birthday = (1..4).map {
            CollapsibleGroupMessage("m$it", "NX-$it", text = "Happy Birthday!", timestampMs = it.toLong())
        }
        val different = CollapsibleGroupMessage("m5", "NX-5", text = "Let's meet at 6", timestampMs = 5)
        val pdf = (6..8).map {
            CollapsibleGroupMessage("f$it", "NX-$it", fileSha256 = "ABC123", timestampMs = it.toLong())
        }

        val rows = GroupNoiseCollapser.collapse(birthday + different + pdf)
        assertEquals(3, rows.size)

        val spam = rows[0] as CollapsedRow.Stack
        assertEquals(4, spam.count)
        assertEquals("+3 similar messages \u00B7 Tap to expand", GroupNoiseCollapser.stackLabel(spam.count))

        assertTrue(rows[1] is CollapsedRow.Single)
        val files = rows[2] as CollapsedRow.Stack
        assertEquals(3, files.count)
    }

    @Test
    fun noiseCollapser_groupsCaseWhitespaceInsensitiveText_butKeepsSmallRuns() {
        val messages = listOf(
            CollapsibleGroupMessage("a", "NX-1", text = "  Good   Morning "),
            CollapsibleGroupMessage("b", "NX-2", text = "good morning"),
            CollapsibleGroupMessage("c", "NX-3", text = "GOOD MORNING")
        )
        val rows = GroupNoiseCollapser.collapse(messages)
        assertEquals(1, rows.size)
        assertEquals(3, (rows.single() as CollapsedRow.Stack).count)

        val pair = GroupNoiseCollapser.collapse(messages.take(2))
        assertEquals(2, pair.size)
        assertTrue(pair.all { it is CollapsedRow.Single })
        assertNull(GroupNoiseCollapser.keyOf(CollapsibleGroupMessage("x", "NX", text = "hi", fileSha256 = "abc")))
    }

    // ---------------------------------------------------------------- focus digest

    @Test
    fun focusDigest_onlyOfferedForHighUnread_andSummarizesSignalsInFourLines() {
        assertFalse(GroupFocusDigestGenerator.shouldGenerate(25, muted = true))
        assertTrue(GroupFocusDigestGenerator.shouldGenerate(26, muted = false))

        val unread = buildList {
            repeat(3) { add(FocusDigestMessage("men$it", "NX-A", "@you check this", setOf(DigestSignal.MENTION))) }
            add(FocusDigestMessage("pin1", "NX-B", "Pinned rules", setOf(DigestSignal.PINNED)))
            repeat(2) { add(FocusDigestMessage("ev$it", "NX-B", "Exam at 9", setOf(DigestSignal.EVENT))) }
            add(FocusDigestMessage("poll1", "NX-C", "Where to eat?", setOf(DigestSignal.POLL)))
            add(FocusDigestMessage("chk1", "NX-C", "Bring tickets", setOf(DigestSignal.CHECKLIST)))
            add(FocusDigestMessage("tag1", "NX-D", "#Notes PDF", setOf(DigestSignal.TAGGED_FILE)))
            repeat(30) { add(FocusDigestMessage("plain$it", "NX-E", "hello", emptySet())) }
        }

        val digest = GroupFocusDigestGenerator.generate(unread, lineLimit = 4)!!
        assertEquals(4, digest.lines.size)
        assertEquals("@Mentions: 3", digest.lines[0])
        assertEquals("Pinned: 1", digest.lines[1])
        assertEquals("Events: 2", digest.lines[2])
        assertEquals("Polls: 1", digest.lines[3])
        assertTrue(digest.headline.contains("${unread.size} unread"))
        assertEquals(5, digest.highlightMessageIds.size)
        assertTrue(GroupFocusDigestGenerator.summarizeLine(digest).contains("@Mentions"))
        assertNull(GroupFocusDigestGenerator.generate(emptyList()))
    }

    // ---------------------------------------------------------------- consensus

    @Test
    fun ed25519Consensus_verifiesAllMemberSignatures_andDetectsTampering() {
        val proposal = ConsensusProposal(
            proposalId = "prop-1",
            groupId = "grp-society",
            body = "Approve \u20B912,000 for the water tank repair",
            requiredSignerNxIds = setOf("NX-A", "NX-B", "NX-C", "NX-D")
        )
        val keys = (1..4).associate { i ->
            "NX-${('A' + (i - 1))}" to ByteArray(32) { (it + i).toByte() }
        }
        val signatures = keys.map { (nxId, key) -> GroupConsensusSignOff.sign(proposal, nxId, key) }

        val result = GroupConsensusSignOff.verify(proposal, signatures)
        assertTrue(result.valid)
        assertEquals(4, result.signedCount)
        assertEquals(4, result.requiredCount)
        assertTrue(result.invalidSigners.isEmpty())
        assertTrue(result.label().contains("Signed by 4/4 members"))
        assertTrue(result.label().contains("SHA-256 Verified"))

        // Tampering with the body invalidates every signature.
        val tampered = proposal.copy(body = "Approve \u20B912,000,000 for the water tank repair")
        assertFalse(GroupConsensusSignOff.verify(tampered, signatures).valid)

        // A signature from a non-member is reported but not counted.
        val outsiderKey = ByteArray(32) { 99 }
        val outsider = GroupConsensusSignOff.sign(proposal, "NX-Z", outsiderKey)
        val withOutsider = GroupConsensusSignOff.verify(proposal, signatures + outsider)
        assertTrue(withOutsider.valid)
        assertEquals(4, withOutsider.signedCount)
        assertEquals(setOf("NX-Z"), withOutsider.unknownSigners)

        // Duplicated signer entries make the receipt ambiguous and therefore invalid.
        val duplicated = GroupConsensusSignOff.verify(proposal, signatures + signatures.first())
        assertFalse(duplicated.valid)
        assertEquals(setOf("NX-A"), duplicated.duplicateSigners)
    }

    // ---------------------------------------------------------------- offline drop box

    @Test
    fun coViewing_capsPeersAtFifteen_clampsPointer_andPrunesStaleDevices() {
        val controller = GroupCoViewingController()
        val sha = GroupNexaCrypto.sha256Hex("lecture-notes.pdf")
        assertTrue(
            controller.start(
                sessionId = "cov-1",
                groupId = "grp-study",
                hostNxId = "NX-HOST",
                documentSha256 = sha,
                transport = CoViewingTransport.WEBRTC_DATA_CHANNEL,
                nowEpochMs = 1_000L
            )
        )
        assertEquals(1, controller.peerCount())

        // Host + 14 guests = 15; the 16th device is rejected.
        for (i in 1..14) {
            assertTrue(controller.join("NX-G$i", 1_000L + i) is CoViewingJoinResult.Admitted)
        }
        assertEquals(15, controller.peerCount())
        val overflow = controller.join("NX-TOO-LATE", 2_000L)
        assertTrue(overflow is CoViewingJoinResult.Rejected)
        assertEquals("session_full", (overflow as CoViewingJoinResult.Rejected).reason)

        val pointer = controller.updatePointer(3, 1.7f, -0.4f, 2_100L)!!
        assertEquals(3, pointer.page)
        assertEquals(1.0f, pointer.xFraction, 0.0001f)
        assertEquals(0.0f, pointer.yFraction, 0.0001f)

        assertTrue(controller.heartbeat("NX-G1", 20_000L))
        val pruned = controller.pruneStale(nowEpochMs = 40_000L, timeoutMs = 30_000L)
        assertEquals(13, pruned.size)
        assertTrue("NX-HOST" !in pruned)
        assertTrue("NX-G1" !in pruned)
        assertEquals(2, controller.peerCount())

        assertTrue(controller.leave("NX-G1"))
        assertEquals("Co-Viewing \u00B7 1 peers \u00B7 \u20B90 relay", controller.banner())
        controller.stop()
        assertNull(controller.currentSession())

        assertEquals(CoViewingTransport.WEBRTC_DATA_CHANNEL, GroupCoViewingController.selectTransport(true, 0))
        assertEquals(CoViewingTransport.NEARBY_MESH, GroupCoViewingController.selectTransport(false, 3))
    }

    @Test
    fun offlineDropBox_tokenGrantsTopicRead_untilExpiry_andIsBoundToGroup() {
        val secret = "notice-board-secret".toByteArray()
        val now = 1_700_000_000_000L
        val token = GroupDropBox.issueToken("grp-campus", "#Notices", now + 60_000L, secret)

        assertTrue(GroupDropBox.validateToken(token, "grp-campus", now, secret))
        assertFalse(GroupDropBox.validateToken(token, "grp-campus", now + 60_000L, secret))
        assertFalse(GroupDropBox.validateToken(token, "grp-other", now, secret))
        assertEquals("notices", GroupDropBox.topicOf(token))
        assertTrue(GroupDropBox.label(12).contains("12 pulls"))

        val last = token.last()
        val tampered = token.dropLast(1) + if (last == '0') '1' else '0'
        assertFalse(GroupDropBox.validateToken(tampered, "grp-campus", now, secret))
        assertFalse(GroupDropBox.validateToken("not-a-token", "grp-campus", now, secret))
        assertNotNull(GroupNexaCrypto.sha256Hex("notice"))
    }
}
