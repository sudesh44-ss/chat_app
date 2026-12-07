package com.nexa.app

import com.nexa.app.core.group.nexa.ExpenseShare
import com.nexa.app.core.group.nexa.GroupChecklistStore
import com.nexa.app.core.group.nexa.GroupDataCapStore
import com.nexa.app.core.group.nexa.GroupExpenseLedger
import com.nexa.app.core.group.nexa.GroupMeshRoomRouter
import com.nexa.app.core.group.nexa.GroupNexaCrypto
import com.nexa.app.core.group.nexa.GroupPersonaPolicy
import com.nexa.app.core.group.nexa.GroupSosBeacon
import com.nexa.app.core.group.nexa.GroupSosBeaconCodec
import com.nexa.app.core.group.nexa.GroupTagVault
import com.nexa.app.core.group.nexa.GroupTrustBadge
import com.nexa.app.core.group.nexa.GroupVaultItem
import com.nexa.app.core.group.nexa.GroupVaultItemKind
import com.nexa.app.core.group.nexa.MeshGroupEnvelope
import com.nexa.app.core.group.nexa.PersonaValidation
import com.nexa.app.core.group.nexa.SandboxScanProof
import com.nexa.app.core.group.nexa.SosTransport
import com.nexa.app.core.group.nexa.SplitExpense
import com.nexa.app.core.group.nexa.TrustBadgeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers the first NEXA-exclusive batch: sandbox trust badge, offline mesh group room,
 * smart #tag vault, split expense, collaborative checklist, per-group persona and SOS.
 */
class NexaExclusiveGroupFeaturesTests {

    // ---------------------------------------------------------------- trust badge

    @Test
    fun sandboxVerifiedBadge_roundTripsWithin4Kb_andValidatesLocalBytes() {
        val file = "PK\u0003\u0004 fake apk body".toByteArray()
        val sha = GroupNexaCrypto.sha256Hex(file)
        val proof = SandboxScanProof(
            sha256 = sha,
            sizeBytes = file.size.toLong(),
            magicDescription = "ZIP archive (APK container)",
            scannerPasses = listOf("sandbox", "magic-byte", "entropy")
        )

        val envelope = GroupTrustBadge.encode(proof)
        assertTrue("metadata envelope must stay <= 4 KB", envelope.size <= GroupTrustBadge.MAX_ENVELOPE_BYTES)

        val decoded = GroupTrustBadge.decode(envelope)
        assertNotNull(decoded)
        assertEquals(proof, decoded)

        // Not downloaded yet: the card is visible but download-time proof is pending.
        assertEquals(TrustBadgeState.PENDING, GroupTrustBadge.evaluate(decoded))
        assertEquals(
            TrustBadgeState.VERIFIED,
            GroupTrustBadge.evaluate(decoded, sha, file.size.toLong())
        )
        assertEquals(
            TrustBadgeState.HASH_MISMATCH,
            GroupTrustBadge.evaluate(decoded, "0".repeat(64), file.size.toLong())
        )
        assertEquals(
            TrustBadgeState.SIZE_MISMATCH,
            GroupTrustBadge.evaluate(decoded, sha, file.size.toLong() + 1)
        )
        assertEquals(
            TrustBadgeState.THREAT_DETECTED,
            GroupTrustBadge.evaluate(decoded!!.copy(verdict = SandboxScanProof.VERDICT_THREAT))
        )
        assertTrue(GroupTrustBadge.pillText(TrustBadgeState.VERIFIED).contains("Sandbox Verified"))
        assertFalse(GroupTrustBadge.isDownloadAllowed(TrustBadgeState.THREAT_DETECTED))
    }

    @Test
    fun sandboxBadge_rejectsEnvelopeWithWrongPassCount_duplicatePasses_andOversize() {
        val base = SandboxScanProof(
            sha256 = GroupNexaCrypto.sha256Hex("x"),
            sizeBytes = 1,
            magicDescription = "PNG image",
            scannerPasses = listOf("sandbox", "magic-byte", "entropy")
        )
        val valid = String(GroupTrustBadge.encode(base), Charsets.UTF_8)

        assertNull(GroupTrustBadge.decode(valid.replace("passes=sandbox|magic-byte|entropy", "passes=a|a|b").toByteArray()))
        assertNull(GroupTrustBadge.decode(valid.replace("passes=sandbox|magic-byte|entropy", "passes=a|b").toByteArray()))
        assertNull(GroupTrustBadge.decode(ByteArray(GroupTrustBadge.MAX_ENVELOPE_BYTES + 1)))
        assertNull(GroupTrustBadge.decode(valid.replace("magic=PNG image", "magic=").toByteArray()))
        assertEquals(TrustBadgeState.INVALID_PROOF, GroupTrustBadge.evaluate(null))
    }

    // ---------------------------------------------------------------- offline mesh

    @Test
    fun offlineMeshRoom_forwardsAtMostThreeHops_andDropsDuplicates() {
        val original = MeshGroupEnvelope(
            packetId = "pkt-1",
            groupId = "grp-campus",
            originNxId = "NX-A",
            remainingHops = 3,
            ciphertext = byteArrayOf(1, 2, 3),
            createdAtEpochMs = 1_700_000_000_000L
        )

        val relay1 = GroupMeshRoomRouter(maxHops = 3)
        val hop1 = relay1.admit(original)
        assertTrue(hop1.accepted)
        assertEquals(2, hop1.forwardEnvelope!!.remainingHops)

        // Each physical relay runs its own router instance; dedupe state is per device.
        val relay2 = GroupMeshRoomRouter(maxHops = 3)
        val hop2 = relay2.admit(hop1.forwardEnvelope!!)
        assertEquals(1, hop2.forwardEnvelope!!.remainingHops)

        val relay3 = GroupMeshRoomRouter(maxHops = 3)
        val hop3 = relay3.admit(hop2.forwardEnvelope!!)
        assertEquals(0, hop3.forwardEnvelope!!.remainingHops)

        val relay4 = GroupMeshRoomRouter(maxHops = 3)
        val terminal = relay4.admit(hop3.forwardEnvelope!!)
        assertTrue(terminal.accepted)
        assertNull("hop budget exhausted, no more relays", terminal.forwardEnvelope)

        // A looped packet is accepted as already-seen but never re-forwarded.
        val duplicate = relay1.admit(original)
        assertTrue(duplicate.duplicate)
        assertNull(duplicate.forwardEnvelope)

        assertFalse(relay1.admit(original.copy(packetId = "pkt-2", remainingHops = 4)).accepted)
        assertFalse(relay1.admit(original.copy(groupId = "")).accepted)
    }

    @Test
    fun offlineMeshRoom_bannerCountsPeers_andGatewaySyncNeedsOneConnectedPeer() {
        val router = GroupMeshRoomRouter()
        assertEquals("Offline Mesh Room \u00B7 42 Peers", router.banner(42))
        assertEquals("Offline Mesh Room \u00B7 0 Peers", router.banner(-3))
        assertFalse(router.gatewaySyncAvailable(hasInternet = false, peersWithInternet = 0))
        assertTrue(router.gatewaySyncAvailable(hasInternet = false, peersWithInternet = 1))
        assertTrue(router.gatewaySyncAvailable(hasInternet = true, peersWithInternet = 0))
    }

    // ---------------------------------------------------------------- smart vault

    @Test
    fun hashtagVault_extractsUnicodeTags_andBuildsSmartFolders() {
        val tags = GroupTagVault.extractTags("Revision notes #Physics #physics #Code_101 #\u0928\u094B\u091F\u094D\u0938")
        assertEquals(setOf("physics", "code_101", "\u0928\u094B\u091F\u094D\u0938"), tags)

        val bills = GroupTagVault.autoIndex(
            GroupVaultItem("m1", "#Bills March invoice", GroupVaultItemKind.FILE, createdAtEpochMs = 10),
            extraText = "split with #Roommates"
        )
        val physics = GroupTagVault.autoIndex(
            GroupVaultItem("m2", "Formula sheet", GroupVaultItemKind.FILE, tags = setOf("Physics"), createdAtEpochMs = 20)
        )
        val link = GroupTagVault.autoIndex(
            GroupVaultItem("m3", "https://example.com #Physics", GroupVaultItemKind.LINK, createdAtEpochMs = 30)
        )

        val items = listOf(bills, physics, link)
        assertEquals(setOf("bills", "roommates"), bills.tags)

        val physicsItems = GroupTagVault.filterByTag(items, "#PHYSICS")
        assertEquals(listOf("m3", "m2"), physicsItems.map { it.itemId })

        val folders = GroupTagVault.folders(items)
        assertEquals("m3", folders.getValue("physics").first().itemId)
        assertTrue(folders.containsKey("bills"))

        assertEquals(listOf("physics" to 2, "bills" to 1), GroupTagVault.topTags(items, limit = 2))
        assertEquals(emptyList<GroupVaultItem>(), GroupTagVault.filterByTag(items, "#"))
    }

    // ---------------------------------------------------------------- split expense

    @Test
    fun splitExpense_splitsEvenlyWithDeterministicRemainder_andTracksPaidStatus() {
        val ledger = GroupExpenseLedger()
        ledger.addExpense(
            SplitExpense(
                expenseId = "exp-1",
                description = "Dinner",
                payerNxId = "NX-A",
                amountMinor = 120_000,
                participantNxIds = listOf("NX-D", "NX-B", "NX-C", "NX-A")
            )
        )

        val shares = ledger.shares(ledger.expense("exp-1")!!)
        assertEquals(120_000, shares.sumOf { it.shareMinor })
        assertTrue(shares.all { it.shareMinor == 30_000L })
        assertEquals(listOf("NX-A", "NX-B", "NX-C", "NX-D"), shares.map { it.nxId })

        assertEquals(90_000L, ledger.balances()["NX-A"])
        assertEquals(-30_000L, ledger.balances()["NX-B"])
        assertEquals(3, ledger.settlement().size)
        assertTrue(ledger.settlement().all { it.toNxId == "NX-A" && it.amountMinor == 30_000L })

        // B settles directly with the payer; only two transfers remain.
        assertTrue(ledger.markPaid("exp-1", "NX-B"))
        assertEquals(60_000L, ledger.balances()["NX-A"])
        assertNull(ledger.balances()["NX-B"])
        assertEquals(2, ledger.settlement().size)
        assertFalse(ledger.isFullyPaid("exp-1"))

        assertTrue(ledger.markPaid("exp-1", "NX-C"))
        assertTrue(ledger.markPaid("exp-1", "NX-D"))
        assertTrue(ledger.isFullyPaid("exp-1"))
        assertEquals(0, ledger.settlement().size)
    }

    @Test
    fun splitExpense_remainderGoesToSortedParticipants_andInvalidCardsAreRejected() {
        val ledger = GroupExpenseLedger()
        ledger.addExpense(SplitExpense("odd", "Snacks", "NX-A", 100, listOf("NX-C", "NX-A", "NX-B")))
        val shares: List<ExpenseShare> = ledger.shares(ledger.expense("odd")!!)
        assertEquals(listOf(34L, 33L, 33L), shares.map { it.shareMinor })

        val rejected = try {
            ledger.addExpense(SplitExpense("bad", "Zero", "NX-A", 0, listOf("NX-A")))
            false
        } catch (_: IllegalArgumentException) {
            true
        }
        assertTrue(rejected)
    }

    // ---------------------------------------------------------------- checklist

    @Test
    fun collaborativeChecklist_addClaimToggle_andConvergesAfterConcurrentEdits() {
        val store = GroupChecklistStore()
        store.create("chk-1", "Hackathon")
        val task = store.addTask("chk-1", "task-1", "  Book  the lab  ", "NX-A")!!
        assertEquals("Book the lab", task.text)

        assertTrue(store.claimTask("chk-1", "task-1", "NX-B"))
        assertEquals("NX-B", store.get("chk-1")!!.tasks.single().claimedByNxId)

        assertTrue(store.toggleTask("chk-1", "task-1", true, "NX-B"))
        assertEquals(1 to 1, store.progress("chk-1"))

        // Replica 1 saw the tick; replica 2 still has the older un-checked task. Merge is
        // order-independent and keeps the completed state.
        val local = store.get("chk-1")!!
        val stale = local.copy(tasks = local.tasks.map { it.copy(done = false, revision = 1, updatedByNxId = "NX-A") })
        val mergedA = GroupChecklistStore.merge(local, stale)
        val mergedB = GroupChecklistStore.merge(stale, local)
        assertTrue(mergedA.tasks.single().done)
        assertEquals(mergedA.tasks.single().done, mergedB.tasks.single().done)
        assertEquals(mergedA.tasks.single().revision, mergedB.tasks.single().revision)

        // Invalid input is ignored rather than crashing the composer.
        assertNull(store.addTask("chk-1", "task-2", "   ", "NX-A"))
        assertNull(store.addTask("chk-1", "task-1", "duplicate id", "NX-A"))
        assertNull(store.addTask("missing", "task-3", "text", "NX-A"))
    }

    // ---------------------------------------------------------------- persona

    @Test
    fun perGroupPersona_overridesNicknamePerGroup_withoutTouchingGlobalProfile() {
        val overrides = mutableMapOf<String, String>()
        val global = "Sudesh"

        assertEquals("Sudesh", GroupPersonaPolicy.resolve("grp-family", "NX-S", overrides, global))
        assertTrue(GroupPersonaPolicy.setOverride(overrides, "grp-dev", "NX-S", "  Sudesh \u00B7 Android Dev  "))
        assertEquals("Sudesh \u00B7 Android Dev", GroupPersonaPolicy.resolve("grp-dev", "NX-S", overrides, global))
        assertEquals("Sudesh", GroupPersonaPolicy.resolve("grp-family", "NX-S", overrides, global))
        assertEquals("Sudesh", GroupPersonaPolicy.resolve("grp-dev", "NX-OTHER", overrides, global))

        // Clearing falls back to the global profile.
        assertTrue(GroupPersonaPolicy.setOverride(overrides, "grp-dev", "NX-S", ""))
        assertEquals("Sudesh", GroupPersonaPolicy.resolve("grp-dev", "NX-S", overrides, global))
    }

    @Test
    fun perGroupPersona_rejectsPhoneNumbersAndControlCharacters() {
        assertTrue(GroupPersonaPolicy.validate("Sudesh") is PersonaValidation.Valid)
        assertTrue(GroupPersonaPolicy.validate("+91 98765 43210") is PersonaValidation.Invalid)
        assertTrue(GroupPersonaPolicy.validate("9876543210") is PersonaValidation.Invalid)
        assertTrue(GroupPersonaPolicy.validate("@mention") is PersonaValidation.Invalid)
        assertTrue(GroupPersonaPolicy.validate("bad\u0007name") is PersonaValidation.Invalid)
        assertEquals("A B", GroupPersonaPolicy.sanitize("A\u200B  B"))
    }

    // ---------------------------------------------------------------- SOS beacon

    @Test
    fun sosBeacon_roundTripsCompressedCoordinates_andChoosesTransport() {
        val beacon = GroupSosBeacon(
            groupId = "grp-trek",
            senderNxId = "NX-ASHA",
            latitude = 28.6139,
            longitude = 77.2090,
            batteryPercent = 4,
            createdAtEpochMs = 1_700_000_000_000L,
            note = "Need help near Gate 3"
        )
        val encoded = GroupSosBeaconCodec.encode(beacon)
        assertTrue(encoded.length < 512)

        val decoded = GroupSosBeaconCodec.decode(encoded)!!
        assertEquals(beacon.groupId, decoded.groupId)
        assertEquals(beacon.senderNxId, decoded.senderNxId)
        assertEquals(beacon.latitude, decoded.latitude, 0.0001)
        assertEquals(beacon.longitude, decoded.longitude, 0.0001)
        assertEquals(4, decoded.batteryPercent)
        assertEquals(beacon.note, decoded.note)

        assertTrue(GroupSosBeaconCodec.isLowBattery(4))
        assertFalse(GroupSosBeaconCodec.isLowBattery(5))
        assertEquals(SosTransport.INTERNET, GroupSosBeaconCodec.chooseTransport(true, 0))
        assertEquals(SosTransport.NEARBY_MESH, GroupSosBeaconCodec.chooseTransport(false, 12))
        assertEquals(SosTransport.QUEUED, GroupSosBeaconCodec.chooseTransport(false, 0))
        assertNull(GroupSosBeaconCodec.decode(encoded.dropLast(2)))
        assertNull(GroupSosBeaconCodec.decode("zz"))
    }

    @Test
    fun dataCapGuard_pausesExcessDownloads_untilUserOverrides() {
        val caps = GroupDataCapStore()
        val day = 20_000L
        assertEquals("Unlimited", caps.capLabel("g"))

        caps.setDailyCap("g", GroupDataCapStore.MB_25)
        assertEquals("25 MB", caps.capLabel("g"))
        assertTrue(caps.canDownload("g", 20L * 1024 * 1024, day).allowed)

        caps.recordUsage("g", 20L * 1024 * 1024, day)
        val blocked = caps.canDownload("g", 10L * 1024 * 1024, day)
        assertFalse(blocked.allowed)
        assertEquals(GroupDataCapStore.CAP_REACHED_MESSAGE, blocked.reason)

        assertTrue(caps.canDownload("g", 10L * 1024 * 1024, day, userOverride = true).allowed)
        assertTrue("new day resets the budget", caps.canDownload("g", 10L * 1024 * 1024, day + 1).allowed)
    }
}
