package com.nexa.app.core.ordering

import android.util.Log
import com.nexa.app.data.local.dao.SequenceOrderingDao
import com.nexa.app.data.local.entity.ConversationSequenceEntity
import com.nexa.app.data.local.entity.ReorderBufferEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap

sealed interface OrderedIncomingItem {
    val conversationId: String
    val senderNxId: String
    val packetId: String
    val clientSeq: Long
    val prevMessageId: String?
    val timestamp: Long

    data class MessageItem(
        override val conversationId: String,
        override val senderNxId: String,
        override val packetId: String,
        val recipientNxId: String,
        val plainTextContent: String,
        val status: String,
        override val timestamp: Long,
        val transportType: String,
        val replyToMessageId: String? = null,
        val replyToSenderNxId: String? = null,
        val replyToSnippet: String? = null,
        val messageType: String = "TEXT",
        override val clientSeq: Long,
        override val prevMessageId: String? = null,
        val displaySummaryText: String = plainTextContent,
        val shouldNotifyAndAck: Boolean = true,
        val transportMediumName: String = "INTERNET_WS",
        val isForwarded: Boolean = false
    ) : OrderedIncomingItem

    data class TransferOfferItem(
        override val conversationId: String,
        override val senderNxId: String,
        val transferId: Long,
        val recipientNxId: String,
        val fileName: String,
        val fileSizeBytes: Long,
        val fileHash: String,
        val totalChunks: Int,
        val senderScanReported: String,
        val caption: String? = null,
        override val clientSeq: Long,
        override val prevMessageId: String? = null,
        override val timestamp: Long = System.currentTimeMillis(),
        val isForwarded: Boolean = false
    ) : OrderedIncomingItem {
        override val packetId: String get() = "transfer_$transferId"
    }

    fun toJsonString(): String {
        val json = JSONObject()
        when (this) {
            is MessageItem -> {
                json.put("kind", ReorderBufferEntity.TYPE_MESSAGE)
                json.put("conversationId", conversationId)
                json.put("senderNxId", senderNxId)
                json.put("packetId", packetId)
                json.put("recipientNxId", recipientNxId)
                json.put("plainTextContent", plainTextContent)
                json.put("status", status)
                json.put("timestamp", timestamp)
                json.put("transportType", transportType)
                replyToMessageId?.let { json.put("replyToMessageId", it) }
                replyToSenderNxId?.let { json.put("replyToSenderNxId", it) }
                replyToSnippet?.let { json.put("replyToSnippet", it) }
                json.put("messageType", messageType)
                json.put("clientSeq", clientSeq)
                prevMessageId?.let { json.put("prevMessageId", it) }
                json.put("displaySummaryText", displaySummaryText)
                json.put("shouldNotifyAndAck", shouldNotifyAndAck)
                json.put("transportMediumName", transportMediumName)
                json.put("isForwarded", isForwarded)
            }
            is TransferOfferItem -> {
                json.put("kind", ReorderBufferEntity.TYPE_TRANSFER)
                json.put("conversationId", conversationId)
                json.put("senderNxId", senderNxId)
                json.put("transferId", transferId)
                json.put("recipientNxId", recipientNxId)
                json.put("fileName", fileName)
                json.put("fileSizeBytes", fileSizeBytes)
                json.put("fileHash", fileHash)
                json.put("totalChunks", totalChunks)
                json.put("senderScanReported", senderScanReported)
                caption?.let { json.put("caption", it) }
                json.put("clientSeq", clientSeq)
                prevMessageId?.let { json.put("prevMessageId", it) }
                json.put("timestamp", timestamp)
                json.put("isForwarded", isForwarded)
            }
        }
        return json.toString()
    }

    companion object {
        fun fromJsonString(raw: String): OrderedIncomingItem? {
            return try {
                val json = JSONObject(raw)
                when (json.optString("kind")) {
                    ReorderBufferEntity.TYPE_MESSAGE -> MessageItem(
                        conversationId = json.getString("conversationId"),
                        senderNxId = json.getString("senderNxId"),
                        packetId = json.getString("packetId"),
                        recipientNxId = json.getString("recipientNxId"),
                        plainTextContent = json.getString("plainTextContent"),
                        status = json.getString("status"),
                        timestamp = json.getLong("timestamp"),
                        transportType = json.getString("transportType"),
                        replyToMessageId = json.optString("replyToMessageId").takeIf { it.isNotBlank() },
                        replyToSenderNxId = json.optString("replyToSenderNxId").takeIf { it.isNotBlank() },
                        replyToSnippet = json.optString("replyToSnippet").takeIf { it.isNotBlank() },
                        messageType = json.optString("messageType", "TEXT"),
                        clientSeq = json.getLong("clientSeq"),
                        prevMessageId = json.optString("prevMessageId").takeIf { it.isNotBlank() },
                        displaySummaryText = json.optString("displaySummaryText", json.getString("plainTextContent")),
                        shouldNotifyAndAck = json.optBoolean("shouldNotifyAndAck", true),
                        transportMediumName = json.optString("transportMediumName", "INTERNET_WS"),
                        isForwarded = json.optBoolean("isForwarded", false)
                    )
                    ReorderBufferEntity.TYPE_TRANSFER -> TransferOfferItem(
                        conversationId = json.getString("conversationId"),
                        senderNxId = json.getString("senderNxId"),
                        transferId = json.getLong("transferId"),
                        recipientNxId = json.getString("recipientNxId"),
                        fileName = json.getString("fileName"),
                        fileSizeBytes = json.getLong("fileSizeBytes"),
                        fileHash = json.optString("fileHash", ""),
                        totalChunks = json.optInt("totalChunks", 1),
                        senderScanReported = json.optString("senderScanReported", "UNKNOWN"),
                        caption = json.optString("caption").takeIf { it.isNotBlank() },
                        clientSeq = json.getLong("clientSeq"),
                        prevMessageId = json.optString("prevMessageId").takeIf { it.isNotBlank() },
                        timestamp = json.optLong("timestamp", System.currentTimeMillis()),
                        isForwarded = json.optBoolean("isForwarded", false)
                    )
                    else -> null
                }
            } catch (_: Exception) {
                null
            }
        }
    }
}

data class SequenceEnqueueOutcome(
    val committedItems: List<OrderedIncomingItem>,
    val heldInBuffer: Boolean,
    val expectedSeq: Long
)

/**
 * Receiver-side causal FIFO reorder buffer.
 *
 * Ensures that even if packet `seq = 2` ("Hii") overtakes packet `seq = 1` (20 MB video / slow relay),
 * `seq = 2` is held invisibly in `reorder_buffer` until `seq = 1` arrives and commits, then flushes
 * `[seq = 1, seq = 2]` in strict monotonic causal order.
 */
class IncomingSequenceReorderBuffer(
    private val sequenceOrderingDao: SequenceOrderingDao? = null,
    private val gapTimeoutMs: Long = DEFAULT_GAP_TIMEOUT_MS,
    private val onGapDetected: (suspend (conversationId: String, senderNxId: String, expectedSeq: Long, receivedSeq: Long) -> Unit)? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val streamLocks = ConcurrentHashMap<String, Mutex>()
    private val lastCommittedSeq = ConcurrentHashMap<String, Long>()
    private val inMemoryBuffers = ConcurrentHashMap<String, TreeMap<Long, OrderedIncomingItem>>()
    private val gapTimers = ConcurrentHashMap<String, Job>()

    private val commitHandlers = ConcurrentHashMap<String, suspend (OrderedIncomingItem) -> Unit>()

    fun registerDefaultCommitHandler(kindKey: String, handler: suspend (OrderedIncomingItem) -> Unit) {
        commitHandlers[kindKey] = handler
    }

    /**
     * Submits [item] for strict causal ordering.
     * - Unsequenced legacy items (`clientSeq <= 0`) commit immediately.
     * - `clientSeq == lastCommitted + 1`: commits immediately and drains consecutive buffered items.
     * - `clientSeq > lastCommitted + 1`: buffers in `reorder_buffer` + triggers gap recovery timer.
     * - `clientSeq <= lastCommitted`: commits late gap-bypassed items safely without regressing cursor.
     */
    suspend fun submit(
        item: OrderedIncomingItem,
        commitCallback: suspend (OrderedIncomingItem) -> Unit
    ): SequenceEnqueueOutcome {
        if (item.clientSeq <= 0L) {
            commitCallback(item)
            return SequenceEnqueueOutcome(listOf(item), heldInBuffer = false, expectedSeq = 0L)
        }

        val streamKey = streamKey(item.conversationId, item.senderNxId)
        val lock = streamLocks.computeIfAbsent(streamKey) { Mutex() }

        return lock.withLock {
            val committed = mutableListOf<OrderedIncomingItem>()
            var lastSeq = loadLastCommittedLocked(item.conversationId, item.senderNxId, streamKey)
            val expectedSeq = lastSeq + 1L

            when {
                item.clientSeq == expectedSeq -> {
                    commitAndAdvanceLocked(item, streamKey, commitCallback)
                    committed.add(item)
                    lastSeq = item.clientSeq

                    // Drain consecutive buffered entries (N+2, N+3, ...)
                    lastSeq = drainConsecutiveLocked(item.conversationId, item.senderNxId, streamKey, lastSeq, committed, commitCallback)
                    updateGapTimerLocked(item.conversationId, item.senderNxId, streamKey, lastSeq, commitCallback)
                    SequenceEnqueueOutcome(committed, heldInBuffer = false, expectedSeq = lastSeq + 1L)
                }

                item.clientSeq > expectedSeq -> {
                    // Out-of-order future sequence -> hold in reorder buffer, hide from UI
                    saveToBufferLocked(item, streamKey)
                    Log.i(
                        TAG,
                        "Buffered out-of-order item seq=${item.clientSeq} (expected=$expectedSeq) in ${item.conversationId} from ${item.senderNxId}"
                    )
                    scope.launch {
                        runCatching {
                            onGapDetected?.invoke(item.conversationId, item.senderNxId, expectedSeq, item.clientSeq)
                        }
                    }
                    scheduleGapTimerLocked(item.conversationId, item.senderNxId, streamKey, commitCallback)
                    SequenceEnqueueOutcome(emptyList(), heldInBuffer = true, expectedSeq = expectedSeq)
                }

                else -> {
                    // Belated arrival for an already skipped slot (caller's dedup already rejected exact duplicate packetId)
                    commitCallback(item)
                    committed.add(item)
                    SequenceEnqueueOutcome(committed, heldInBuffer = false, expectedSeq = lastSeq + 1L)
                }
            }
        }
    }

    /**
     * Forces flushing any held out-of-order items when a gap timeout elapses without the missing sequence arriving.
     */
    suspend fun flushAfterGapTimeout(
        conversationId: String,
        senderNxId: String,
        commitCallback: suspend (OrderedIncomingItem) -> Unit
    ): List<OrderedIncomingItem> {
        val streamKey = streamKey(conversationId, senderNxId)
        val lock = streamLocks.computeIfAbsent(streamKey) { Mutex() }
        return lock.withLock {
            val pending = loadAllBufferedSortedLocked(conversationId, senderNxId, streamKey)
            if (pending.isEmpty()) return@withLock emptyList()

            val committed = mutableListOf<OrderedIncomingItem>()
            var lastSeq = loadLastCommittedLocked(conversationId, senderNxId, streamKey)
            for (entry in pending) {
                removeFromBufferLocked(conversationId, senderNxId, entry.clientSeq, streamKey)
                commitCallback(entry)
                committed.add(entry)
                if (entry.clientSeq > lastSeq) {
                    lastSeq = entry.clientSeq
                    persistLastCommittedLocked(conversationId, senderNxId, streamKey, lastSeq, entry.packetId)
                }
            }
            gapTimers.remove(streamKey)?.cancel()
            Log.w(TAG, "Gap timeout flushed ${committed.size} held items for ($conversationId, $senderNxId) up to seq=$lastSeq")
            committed
        }
    }

    suspend fun getBufferedCount(conversationId: String, senderNxId: String): Int {
        val streamKey = streamKey(conversationId, senderNxId)
        val lock = streamLocks.computeIfAbsent(streamKey) { Mutex() }
        return lock.withLock {
            loadAllBufferedSortedLocked(conversationId, senderNxId, streamKey).size
        }
    }

    suspend fun getLastCommittedSequence(conversationId: String, senderNxId: String): Long {
        val streamKey = streamKey(conversationId, senderNxId)
        val lock = streamLocks.computeIfAbsent(streamKey) { Mutex() }
        return lock.withLock {
            loadLastCommittedLocked(conversationId, senderNxId, streamKey)
        }
    }

    private suspend fun drainConsecutiveLocked(
        conversationId: String,
        senderNxId: String,
        streamKey: String,
        startingLastSeq: Long,
        committedOut: MutableList<OrderedIncomingItem>,
        commitCallback: suspend (OrderedIncomingItem) -> Unit
    ): Long {
        var currentSeq = startingLastSeq
        while (true) {
            val nextExpected = currentSeq + 1L
            val buffered = takeBufferedEntryLocked(conversationId, senderNxId, nextExpected, streamKey) ?: break
            commitAndAdvanceLocked(buffered, streamKey, commitCallback)
            committedOut.add(buffered)
            currentSeq = nextExpected
        }
        return currentSeq
    }

    private suspend fun commitAndAdvanceLocked(
        item: OrderedIncomingItem,
        streamKey: String,
        commitCallback: suspend (OrderedIncomingItem) -> Unit
    ) {
        val handlerKey = when (item) {
            is OrderedIncomingItem.MessageItem -> ReorderBufferEntity.TYPE_MESSAGE
            is OrderedIncomingItem.TransferOfferItem -> ReorderBufferEntity.TYPE_TRANSFER
        }
        val handler = commitHandlers[handlerKey] ?: commitCallback
        handler(item)
        persistLastCommittedLocked(item.conversationId, item.senderNxId, streamKey, item.clientSeq, item.packetId)
    }

    private suspend fun loadLastCommittedLocked(conversationId: String, senderNxId: String, streamKey: String): Long {
        lastCommittedSeq[streamKey]?.let { return it }
        val persisted = sequenceOrderingDao?.getSequenceState(conversationId, senderNxId)?.lastSeq ?: 0L
        lastCommittedSeq[streamKey] = persisted
        return persisted
    }

    private suspend fun persistLastCommittedLocked(
        conversationId: String,
        senderNxId: String,
        streamKey: String,
        seq: Long,
        packetId: String
    ) {
        lastCommittedSeq[streamKey] = seq
        sequenceOrderingDao?.upsertSequenceState(
            ConversationSequenceEntity(
                conversationId = conversationId,
                peerNxId = senderNxId,
                lastSeq = seq,
                lastMessageId = packetId,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    private suspend fun saveToBufferLocked(item: OrderedIncomingItem, streamKey: String) {
        val map = inMemoryBuffers.computeIfAbsent(streamKey) { TreeMap() }
        map[item.clientSeq] = item
        val itemType = when (item) {
            is OrderedIncomingItem.MessageItem -> ReorderBufferEntity.TYPE_MESSAGE
            is OrderedIncomingItem.TransferOfferItem -> ReorderBufferEntity.TYPE_TRANSFER
        }
        sequenceOrderingDao?.upsertReorderEntry(
            ReorderBufferEntity(
                conversationId = item.conversationId,
                senderNxId = item.senderNxId,
                clientSeq = item.clientSeq,
                packetId = item.packetId,
                prevMessageId = item.prevMessageId,
                itemType = itemType,
                payloadJson = item.toJsonString(),
                receivedAt = System.currentTimeMillis()
            )
        )
    }

    private suspend fun takeBufferedEntryLocked(
        conversationId: String,
        senderNxId: String,
        seq: Long,
        streamKey: String
    ): OrderedIncomingItem? {
        val mem = inMemoryBuffers[streamKey]?.remove(seq)
        if (mem != null) {
            sequenceOrderingDao?.deleteReorderEntry(conversationId, senderNxId, seq)
            return mem
        }
        val dbEntries = sequenceOrderingDao?.getReorderEntries(conversationId, senderNxId).orEmpty()
        val match = dbEntries.firstOrNull { it.clientSeq == seq } ?: return null
        sequenceOrderingDao?.deleteReorderEntry(conversationId, senderNxId, seq)
        return OrderedIncomingItem.fromJsonString(match.payloadJson)
    }

    private suspend fun removeFromBufferLocked(
        conversationId: String,
        senderNxId: String,
        seq: Long,
        streamKey: String
    ) {
        inMemoryBuffers[streamKey]?.remove(seq)
        sequenceOrderingDao?.deleteReorderEntry(conversationId, senderNxId, seq)
    }

    private suspend fun loadAllBufferedSortedLocked(
        conversationId: String,
        senderNxId: String,
        streamKey: String
    ): List<OrderedIncomingItem> {
        val combined = TreeMap<Long, OrderedIncomingItem>()
        sequenceOrderingDao?.getReorderEntries(conversationId, senderNxId).orEmpty().forEach { row ->
            OrderedIncomingItem.fromJsonString(row.payloadJson)?.let { combined[it.clientSeq] = it }
        }
        inMemoryBuffers[streamKey]?.forEach { (seq, item) ->
            combined[seq] = item
        }
        return combined.values.toList()
    }

    private suspend fun updateGapTimerLocked(
        conversationId: String,
        senderNxId: String,
        streamKey: String,
        lastSeq: Long,
        commitCallback: suspend (OrderedIncomingItem) -> Unit
    ) {
        val remaining = loadAllBufferedSortedLocked(conversationId, senderNxId, streamKey)
        if (remaining.isEmpty()) {
            gapTimers.remove(streamKey)?.cancel()
        } else if (remaining.first().clientSeq > lastSeq + 1L) {
            scheduleGapTimerLocked(conversationId, senderNxId, streamKey, commitCallback)
        }
    }

    private fun scheduleGapTimerLocked(
        conversationId: String,
        senderNxId: String,
        streamKey: String,
        commitCallback: suspend (OrderedIncomingItem) -> Unit
    ) {
        if (gapTimeoutMs <= 0L) return
        gapTimers[streamKey]?.cancel()
        gapTimers[streamKey] = scope.launch {
            delay(gapTimeoutMs)
            flushAfterGapTimeout(conversationId, senderNxId) { item ->
                val handlerKey = when (item) {
                    is OrderedIncomingItem.MessageItem -> ReorderBufferEntity.TYPE_MESSAGE
                    is OrderedIncomingItem.TransferOfferItem -> ReorderBufferEntity.TYPE_TRANSFER
                }
                val handler = commitHandlers[handlerKey] ?: commitCallback
                handler(item)
            }
        }
    }

    private fun streamKey(conversationId: String, senderNxId: String): String = "$conversationId|$senderNxId"

    companion object {
        private const val TAG = "IncomingReorderBuffer"
        const val DEFAULT_GAP_TIMEOUT_MS = 10_000L
    }
}
