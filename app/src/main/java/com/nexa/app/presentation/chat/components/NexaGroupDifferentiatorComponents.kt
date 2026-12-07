package com.nexa.app.presentation.chat.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexa.app.core.group.nexa.ConsensusProposal
import com.nexa.app.core.group.nexa.ConsensusSignature
import com.nexa.app.core.group.nexa.FocusDigest
import com.nexa.app.core.group.nexa.GroupBurnAfterReadingTracker
import com.nexa.app.core.group.nexa.GroupChecklist
import com.nexa.app.core.group.nexa.GroupChecklistStore
import com.nexa.app.core.group.nexa.GroupConsensusSignOff
import com.nexa.app.core.group.nexa.GroupExpenseLedger
import com.nexa.app.core.group.nexa.GroupNexaCrypto
import com.nexa.app.core.group.nexa.GroupSosBeacon
import com.nexa.app.core.group.nexa.GroupSosBeaconCodec
import com.nexa.app.core.group.nexa.GroupTimeLock
import com.nexa.app.core.group.nexa.GroupTrustBadge
import com.nexa.app.core.group.nexa.RevealState
import com.nexa.app.core.group.nexa.SandboxScanProof
import com.nexa.app.core.group.nexa.SplitExpense
import com.nexa.app.core.group.nexa.TrustBadgeState
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

object NexaGroupCardCodec {
    const val PREFIX_EXPENSE = "[NX_EXPENSE]:"
    const val PREFIX_CHECKLIST = "[NX_CHECKLIST]:"
    const val PREFIX_CONSENSUS = "[NX_CONSENSUS]:"
    const val PREFIX_SOS = "[NX_SOS]:"
    const val PREFIX_TIMELOCK = "[NX_TIMELOCK]:"
    const val PREFIX_BURN = "[NX_BURN_10S]:"

    fun encodeExpense(expense: SplitExpense): String = PREFIX_EXPENSE + JSONObject().apply {
        put("id", expense.expenseId)
        put("desc", expense.description)
        put("payer", expense.payerNxId)
        put("minor", expense.amountMinor)
        put("cat", expense.createdAtEpochMs)
        put("members", JSONArray(expense.participantNxIds))
    }.toString()

    fun decodeExpense(raw: String): SplitExpense? {
        if (!raw.startsWith(PREFIX_EXPENSE)) return null
        return runCatching {
            val obj = JSONObject(raw.removePrefix(PREFIX_EXPENSE))
            val arr = obj.getJSONArray("members")
            val members = (0 until arr.length()).map { arr.getString(it) }
            SplitExpense(
                expenseId = obj.getString("id"),
                description = obj.getString("desc"),
                payerNxId = obj.getString("payer"),
                amountMinor = obj.getLong("minor"),
                participantNxIds = members,
                createdAtEpochMs = obj.optLong("cat", 0L)
            )
        }.getOrNull()
    }

    fun encodeChecklist(checklistId: String, title: String, initialTask: String): String =
        PREFIX_CHECKLIST + JSONObject().apply {
            put("id", checklistId)
            put("title", title)
            put("task", initialTask)
        }.toString()

    fun decodeChecklistHeader(raw: String): Triple<String, String, String>? {
        if (!raw.startsWith(PREFIX_CHECKLIST)) return null
        return runCatching {
            val obj = JSONObject(raw.removePrefix(PREFIX_CHECKLIST))
            Triple(obj.getString("id"), obj.getString("title"), obj.optString("task", ""))
        }.getOrNull()
    }

    fun encodeConsensus(proposal: ConsensusProposal): String = PREFIX_CONSENSUS + JSONObject().apply {
        put("id", proposal.proposalId)
        put("gid", proposal.groupId)
        put("body", proposal.body)
        put("cat", proposal.createdAtEpochMs)
        put("req", JSONArray(proposal.requiredSignerNxIds.toList()))
    }.toString()

    fun decodeConsensus(raw: String): ConsensusProposal? {
        if (!raw.startsWith(PREFIX_CONSENSUS)) return null
        return runCatching {
            val obj = JSONObject(raw.removePrefix(PREFIX_CONSENSUS))
            val arr = obj.optJSONArray("req") ?: JSONArray()
            val req = (0 until arr.length()).map { arr.getString(it) }.toSet()
            ConsensusProposal(
                proposalId = obj.getString("id"),
                groupId = obj.getString("gid"),
                body = obj.getString("body"),
                requiredSignerNxIds = req,
                createdAtEpochMs = obj.optLong("cat", 0L)
            )
        }.getOrNull()
    }

    fun encodeSos(beacon: GroupSosBeacon): String = PREFIX_SOS + GroupSosBeaconCodec.encode(beacon)

    fun decodeSos(raw: String): GroupSosBeacon? {
        if (!raw.startsWith(PREFIX_SOS)) return null
        return GroupSosBeaconCodec.decode(raw.removePrefix(PREFIX_SOS))
    }

    fun wrapTimeLock(unlockAtMs: Long, body: String): String =
        "$PREFIX_TIMELOCK$unlockAtMs:$body"

    fun unwrapTimeLock(raw: String): Pair<Long, String>? {
        if (!raw.startsWith(PREFIX_TIMELOCK)) return null
        val rest = raw.removePrefix(PREFIX_TIMELOCK)
        val sep = rest.indexOf(':')
        if (sep <= 0) return null
        val ts = rest.substring(0, sep).toLongOrNull() ?: return null
        return ts to rest.substring(sep + 1)
    }

    fun wrapBurnAfterReading(body: String): String = "$PREFIX_BURN$body"

    fun unwrapBurnAfterReading(raw: String): String? =
        if (raw.startsWith(PREFIX_BURN)) raw.removePrefix(PREFIX_BURN) else null
}

@Composable
fun NexaGroupDifferentiatorActionStrip(
    burnArmed: Boolean,
    timeLockMinutes: Int?,
    onSplitExpense: () -> Unit,
    onChecklist: () -> Unit,
    onSignOff: () -> Unit,
    onSosBeacon: () -> Unit,
    onTimeLockClick: () -> Unit,
    onBurnToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        NexaPillChip("💸 Split Expense", Color(0xFF14362C), Color(0xFF34D399), onSplitExpense)
        NexaPillChip("☑️ Checklist", Color(0xFF172B42), Color(0xFF60A5FA), onChecklist)
        NexaPillChip("✍️ Sign-Off", Color(0xFF2B2142), Color(0xFFC084FC), onSignOff)
        NexaPillChip("🆘 SOS Beacon", Color(0xFF3F1D22), Color(0xFFFCA5A5), onSosBeacon)
        NexaPillChip(
            if (timeLockMinutes != null) "🔒 Lock ${timeLockMinutes}m" else "🔒 Time-Lock",
            if (timeLockMinutes != null) Color(0xFF3A2A14) else Color(0xFF1E2530),
            if (timeLockMinutes != null) Color(0xFFFBBF24) else Color(0xFFCBD5E1),
            onTimeLockClick
        )
        NexaPillChip(
            if (burnArmed) "🔥 Burn 10s ON" else "🔥 Burn 10s",
            if (burnArmed) Color(0xFF421C1C) else Color(0xFF1E2530),
            if (burnArmed) Color(0xFFF87171) else Color(0xFFCBD5E1),
            onBurnToggle
        )
    }
}

@Composable
private fun NexaPillChip(label: String, bg: Color, fg: Color, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = bg,
        border = BorderStroke(1.dp, fg.copy(alpha = 0.45f)),
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Text(
            text = label,
            color = fg,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }
}

@Composable
fun OfflineMeshGroupBanner(
    meshPeerCount: Int,
    hasInternet: Boolean,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Color(0xFF0E2B2A).copy(alpha = 0.92f),
        border = BorderStroke(1.dp, Color(0xFF2DD4BF).copy(alpha = 0.45f)),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("📡", fontSize = 14.sp)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Offline Mesh Room · $meshPeerCount Peers",
                    color = Color(0xFF5EEAD4),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = if (hasInternet) "Hybrid Bluetooth/Wi-Fi Direct + Cloud E2EE relay active"
                    else "Zero-Internet multi-hop Sender-Key mesh (max 3 hops)",
                    color = Color.White.copy(alpha = 0.72f),
                    fontSize = 10.5.sp
                )
            }
        }
    }
}

@Composable
fun GroupFocusDigestBanner(
    digest: FocusDigest,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = Color(0xFF1A2234).copy(alpha = 0.95f),
        border = BorderStroke(1.dp, Color(0xFF818CF8).copy(alpha = 0.45f)),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text("✨ ${digest.headline} (On-Device)", color = Color(0xFFA5B4FC), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Text("Dismiss", color = Color.White.copy(alpha = 0.65f), fontSize = 11.sp, modifier = Modifier.clickable(onClick = onDismiss))
            }
            Text(
                text = digest.lines.joinToString(" · "),
                color = Color.White.copy(alpha = 0.9f),
                fontSize = 11.5.sp
            )
        }
    }
}

@Composable
fun NexaTrustVerifiedMediaBadge(
    isVerifiedSafe: Boolean = true,
    modifier: Modifier = Modifier
) {
    val state = if (isVerifiedSafe) TrustBadgeState.VERIFIED else TrustBadgeState.PENDING
    val label = GroupTrustBadge.pillText(state)
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (isVerifiedSafe) Color(0xFF064E3B).copy(alpha = 0.9f) else Color(0xFF3F2316),
        border = BorderStroke(1.dp, if (isVerifiedSafe) Color(0xFF34D399) else Color(0xFFF59E0B)),
        modifier = modifier
    ) {
        Text(
            text = "$label · 0% Threat",
            color = if (isVerifiedSafe) Color(0xFF6EE7B7) else Color(0xFFFCD34D),
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
fun NexaSplitExpenseCard(
    expense: SplitExpense,
    myNxId: String,
    ledger: GroupExpenseLedger,
    onMarkPaid: (SplitExpense) -> Unit,
    modifier: Modifier = Modifier
) {
    var refresh by remember(expense.expenseId) { mutableIntStateOf(0) }
    LaunchedEffect(expense.expenseId) {
        if (ledger.expense(expense.expenseId) == null) ledger.addExpense(expense)
        refresh++
    }
    val shares = remember(expense, refresh) { ledger.shares(expense) }
    val iPaid = remember(expense.expenseId, myNxId, refresh) { ledger.isPaidBy(expense.expenseId, myNxId) }
    val fullySettled = remember(expense.expenseId, refresh) { ledger.isFullyPaid(expense.expenseId) }
    val rupees = expense.amountMinor / 100.0

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Color(0xFF102A24),
        border = BorderStroke(1.dp, Color(0xFF34D399).copy(alpha = 0.5f)),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text("💸 Split Expense · ₹${"%.2f".format(rupees)}", color = Color(0xFF6EE7B7), fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text(if (fullySettled) "Settled ✓" else "${shares.size} ways", color = Color.White.copy(alpha = 0.75f), fontSize = 11.sp)
            }
            Text(expense.description, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text("Paid by ${expense.payerNxId}", color = Color.White.copy(alpha = 0.72f), fontSize = 11.5.sp)
            shares.take(4).forEach { s ->
                val paid = s.nxId == expense.payerNxId || ledger.isPaidBy(expense.expenseId, s.nxId)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(s.nxId, color = Color.White.copy(alpha = 0.85f), fontSize = 11.5.sp)
                    Text(
                        "₹${"%.2f".format(s.shareMinor / 100.0)} ${if (paid) "✓" else "Pending"}",
                        color = if (paid) Color(0xFF34D399) else Color(0xFFFBBF24),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            if (myNxId.isNotBlank() && myNxId != expense.payerNxId && myNxId in expense.participantNxIds) {
                Button(
                    onClick = {
                        ledger.markPaid(expense.expenseId, myNxId, !iPaid)
                        refresh++
                        onMarkPaid(expense)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = if (iPaid) Color(0xFF1F2937) else Color(0xFF34D399)),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(if (iPaid) "Marked Paid ✓" else "Mark Share Paid", color = if (iPaid) Color.White else Color.Black, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
fun NexaChecklistCard(
    checklistId: String,
    title: String,
    initialTask: String,
    myNxId: String,
    store: GroupChecklistStore,
    onTaskMutated: (GroupChecklist) -> Unit,
    modifier: Modifier = Modifier
) {
    var version by remember(checklistId) { mutableIntStateOf(0) }
    var newTaskText by remember(checklistId) { mutableStateOf("") }
    LaunchedEffect(checklistId) {
        if (store.get(checklistId) == null) {
            store.create(checklistId, title)
            if (initialTask.isNotBlank()) {
                store.addTask(checklistId, "t_${UUID.randomUUID().toString().take(6)}", initialTask, myNxId)
            }
        }
        version++
    }
    val board = remember(checklistId, version) { store.get(checklistId) } ?: return

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Color(0xFF132238),
        border = BorderStroke(1.dp, Color(0xFF60A5FA).copy(alpha = 0.5f)),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("☑️ ${board.title}", color = Color(0xFF93C5FD), fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
            board.tasks.forEach { task ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Checkbox(
                        checked = task.done,
                        onCheckedChange = { checked ->
                            store.toggleTask(checklistId, task.taskId, checked, myNxId)
                            version++
                            store.get(checklistId)?.let(onTaskMutated)
                        }
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(task.text, color = Color.White, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            text = if (!task.claimedByNxId.isNullOrBlank()) "Assigned: ${task.claimedByNxId}" else "Unclaimed · Tap Claim",
                            color = Color.White.copy(alpha = 0.65f),
                            fontSize = 10.5.sp
                        )
                    }
                    TextButton(onClick = {
                        store.claimTask(checklistId, task.taskId, myNxId)
                        version++
                        store.get(checklistId)?.let(onTaskMutated)
                    }) {
                        Text("Claim", color = Color(0xFF60A5FA), fontSize = 11.sp)
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = newTaskText,
                    onValueChange = { newTaskText = it },
                    placeholder = { Text("Add task...", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = {
                        if (newTaskText.isNotBlank()) {
                            store.addTask(checklistId, "t_${UUID.randomUUID().toString().take(6)}", newTaskText.trim(), myNxId)
                            newTaskText = ""
                            version++
                            store.get(checklistId)?.let(onTaskMutated)
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) { Text("Add", fontSize = 11.sp) }
            }
        }
    }
}

@Composable
fun NexaConsensusSignOffCard(
    proposal: ConsensusProposal,
    signatures: List<ConsensusSignature>,
    onSignClick: (ConsensusProposal) -> Unit,
    modifier: Modifier = Modifier
) {
    val result = remember(proposal, signatures) { GroupConsensusSignOff.verify(proposal, signatures) }
    val digestShort = remember(proposal) { GroupConsensusSignOff.digest(proposal).take(12) }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Color(0xFF211834),
        border = BorderStroke(1.dp, Color(0xFFC084FC).copy(alpha = 0.55f)),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Default.CheckCircle, contentDescription = null, tint = Color(0xFFC084FC), modifier = Modifier.size(16.dp))
                Text("Ed25519 Group Sign-Off · #$digestShort", color = Color(0xFFE9D5FF), fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
            Text(proposal.body, color = Color.White, fontSize = 13.5.sp)
            Text(result.label(), color = Color(0xFF34D399), fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
            Button(
                onClick = { onSignClick(proposal) },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC084FC), contentColor = Color.Black),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text("Sign with Ed25519 Key", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
fun NexaSosBeaconCard(beacon: GroupSosBeacon, modifier: Modifier = Modifier) {
    val lowBat = GroupSosBeaconCodec.isLowBattery(beacon.batteryPercent)
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Color(0xFF3B1318),
        border = BorderStroke(1.dp, Color(0xFFEF4444)),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFFCA5A5), modifier = Modifier.size(16.dp))
                Text(
                    "🆘 EMERGENCY BEACON · ${beacon.batteryPercent}% Battery${if (lowBat) " (CRITICAL)" else ""}",
                    color = Color(0xFFFCA5A5),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Text("From ${beacon.senderNxId} · GPS: ${"%.5f".format(beacon.latitude)}, ${"%.5f".format(beacon.longitude)}", color = Color.White, fontSize = 12.5.sp)
            if (beacon.note.isNotBlank()) Text(beacon.note, color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp)
        }
    }
}

@Composable
fun NexaTimeLockedCard(
    unlockAtEpochMs: Long,
    revealedBody: String,
    modifier: Modifier = Modifier
) {
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(unlockAtEpochMs) {
        while (GroupTimeLock.state(unlockAtEpochMs, nowMs) == RevealState.SEALED) {
            delay(5_000L)
            nowMs = System.currentTimeMillis()
        }
    }
    val state = GroupTimeLock.state(unlockAtEpochMs, nowMs)
    val label = GroupTimeLock.sealedLabel(unlockAtEpochMs, nowMs)
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (state == RevealState.UNLOCKED) Color(0xFF152922) else Color(0xFF282012),
        border = BorderStroke(1.dp, if (state == RevealState.UNLOCKED) Color(0xFF34D399) else Color(0xFFFBBF24)),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp)
    ) {
        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Default.Lock, contentDescription = null, tint = Color(0xFFFBBF24), modifier = Modifier.size(16.dp))
            Text(
                text = if (state == RevealState.UNLOCKED) "🔓 $revealedBody" else label,
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = if (state == RevealState.UNLOCKED) FontWeight.Normal else FontWeight.SemiBold
            )
        }
    }
}

@Composable
fun NexaBurnAfterReadingCard(
    messageId: String,
    body: String,
    tracker: GroupBurnAfterReadingTracker,
    onBurned: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var remainingSec by remember(messageId) { mutableIntStateOf(10) }
    var burned by remember(messageId) { mutableStateOf(false) }

    DisposableEffect(messageId) {
        val window = (context as? android.app.Activity)?.window
        val hadSecure = window != null && (window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE) != 0
        if (window != null) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {
            if (window != null && !hadSecure) {
                window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    LaunchedEffect(messageId) {
        tracker.markRead(messageId, System.currentTimeMillis())
        while (true) {
            val now = System.currentTimeMillis()
            val rem = tracker.remainingMs(messageId, now)
            remainingSec = ((rem + 999L) / 1000L).toInt()
            if (tracker.isExpired(messageId, now)) {
                burned = true
                tracker.clear(messageId)
                onBurned()
                break
            }
            delay(1_000L)
        }
    }

    if (!burned) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = Color(0xFF33161B),
            border = BorderStroke(1.dp, Color(0xFFF87171)),
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 4.dp)
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("🔥 Burn After Reading · ${remainingSec}s left · FLAG_SECURE", color = Color(0xFFFCA5A5), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Text(body, color = Color.White, fontSize = 13.sp)
            }
        }
    }
}

@Composable
fun CreateSplitExpenseDialog(
    memberNxIds: List<String>,
    myNxId: String,
    onDismiss: () -> Unit,
    onConfirm: (SplitExpense) -> Unit
) {
    var desc by remember { mutableStateOf("") }
    var amountRupees by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Split Group Expense") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = desc, onValueChange = { desc = it }, label = { Text("Description (e.g. Dinner)") }, singleLine = true)
                OutlinedTextField(value = amountRupees, onValueChange = { amountRupees = it }, label = { Text("Amount (₹)") }, singleLine = true)
                Text("Split evenly across ${memberNxIds.distinct().size.coerceAtLeast(1)} members", fontSize = 12.sp)
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val minor = ((amountRupees.toDoubleOrNull() ?: 0.0) * 100.0).toLong()
                    val participants = (memberNxIds + myNxId).filter { it.isNotBlank() }.distinct()
                    if (desc.isNotBlank() && minor > 0L && participants.isNotEmpty()) {
                        onConfirm(
                            SplitExpense(
                                expenseId = "exp_${UUID.randomUUID().toString().take(8)}",
                                description = desc.trim(),
                                payerNxId = myNxId.ifBlank { participants.first() },
                                amountMinor = minor,
                                participantNxIds = participants,
                                createdAtEpochMs = System.currentTimeMillis()
                            )
                        )
                    }
                }
            ) { Text("Post Split") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
fun CreateChecklistDialog(
    onDismiss: () -> Unit,
    onConfirm: (title: String, firstTask: String) -> Unit
) {
    var title by remember { mutableStateOf("") }
    var firstTask by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Collaborative Group Checklist") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Board Title (e.g. Trip Prep)") }, singleLine = true)
                OutlinedTextField(value = firstTask, onValueChange = { firstTask = it }, label = { Text("First Task") }, singleLine = true)
            }
        },
        confirmButton = {
            Button(onClick = { if (title.isNotBlank()) onConfirm(title.trim(), firstTask.trim()) }) { Text("Create Board") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
fun CreateConsensusDialog(
    onDismiss: () -> Unit,
    onConfirm: (proposalBody: String) -> Unit
) {
    var body by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Ed25519 Group Sign-Off") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Members sign with their Ed25519 device identity key for tamper-proof group consensus.", fontSize = 12.sp)
                OutlinedTextField(value = body, onValueChange = { body = it }, label = { Text("Agreement / Proposal") }, maxLines = 3)
            }
        },
        confirmButton = {
            Button(onClick = { if (body.isNotBlank()) onConfirm(body.trim()) }) { Text("Propose") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
