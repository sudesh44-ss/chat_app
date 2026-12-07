package com.nexa.app.core.ordering

import android.util.Log
import com.nexa.app.data.local.dao.SequenceOrderingDao
import com.nexa.app.data.local.entity.ConversationSequenceEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class AllocatedSequence(
    val clientSeq: Long,
    val prevMessageId: String?
)

data class OutboxTransferProgress(
    val conversationId: String,
    val messageId: String,
    val stageName: String,
    val progressPercent: Int,
    val transferredBytes: Long,
    val totalBytes: Long
)

/**
 * Per-conversationId single-lane FIFO outbox dispatcher.
 *
 * Guarantees:
 * 1. Atomic monotonic sequence allocation (`clientSeq = lastSeq + 1`) + causal `prevMessageId` per `conversationId`.
 * 2. Strict FIFO serialization inside each `conversationId`: item `N+1` waits in PENDING until item `N`
 *    completes compression, encryption, upload/relay dispatch, or fails/times out safely.
 * 3. Complete cross-chat isolation: Chat A's heavy 20 MB upload never delays Chat B's messages.
 */
class ChatOutboxQueueManager(
    private val sequenceOrderingDao: SequenceOrderingDao? = null,
    private val defaultItemTimeoutMs: Long = DEFAULT_ITEM_TIMEOUT_MS
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val seqLocks = ConcurrentHashMap<String, Mutex>()
    private val inMemoryOutgoingState = ConcurrentHashMap<String, Pair<Long, String?>>()
    private val lanes = ConcurrentHashMap<String, OutboxLane>()
    private val serverAckWaiters = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    private val _outboxProgress = MutableStateFlow<Map<String, OutboxTransferProgress>>(emptyMap())
    val outboxProgress: StateFlow<Map<String, OutboxTransferProgress>> = _outboxProgress.asStateFlow()

    private class OutboxTask(
        val clientSeq: Long,
        val block: suspend () -> Any?,
        val completion: CompletableDeferred<Any?>
    )

    private inner class OutboxLane(val conversationId: String) {
        val channel = Channel<OutboxTask>(Channel.UNLIMITED)
        val pendingOrActiveCount = AtomicInteger(0)

        init {
            scope.launch {
                for (task in channel) {
                    try {
                        val result = withTimeout(defaultItemTimeoutMs) {
                            task.block()
                        }
                        task.completion.complete(result)
                    } catch (t: Throwable) {
                        Log.w(TAG, "FIFO outbox task seq=${task.clientSeq} failed in $conversationId: ${t.message}")
                        task.completion.completeExceptionally(t)
                    } finally {
                        pendingOrActiveCount.decrementAndGet()
                    }
                }
            }
        }
    }

    fun hasActiveWork(conversationId: String): Boolean {
        return (lanes[conversationId]?.pendingOrActiveCount?.get() ?: 0) > 0
    }

    fun reportProgress(
        conversationId: String,
        messageId: String,
        stageName: String,
        progressPercent: Int,
        transferredBytes: Long,
        totalBytes: Long
    ) {
        _outboxProgress.update { current ->
            current + (messageId to OutboxTransferProgress(
                conversationId = conversationId,
                messageId = messageId,
                stageName = stageName,
                progressPercent = progressPercent.coerceIn(0, 100),
                transferredBytes = transferredBytes.coerceAtLeast(0L),
                totalBytes = totalBytes.coerceAtLeast(0L)
            ))
        }
    }

    /**
     * Handle for a two-phase pre-reserved outbox slot (used when video/media compression
     * runs after Send is tapped, before the compressed artifact is ready to dispatch).
     *
     * Holding the single-lane FIFO task on `readySignal.await()` guarantees any message sent
     * afterwards (`clientSeq = N+1`) stays queued behind this item throughout compression and transfer.
     */
    class DeferredOutboxSlot internal constructor(
        val conversationId: String,
        val transferId: Long,
        val messageId: String,
        val allocatedSequence: AllocatedSequence,
        private val readySignal: CompletableDeferred<Result<suspend (AllocatedSequence) -> Any?>>,
        private val laneCompletion: CompletableDeferred<Any?>
    ) {
        suspend fun completeAndAwaitDispatch(dispatchBlock: suspend (AllocatedSequence) -> Any?): Any? {
            readySignal.complete(Result.success(dispatchBlock))
            return laneCompletion.await()
        }

        fun cancelOrFail(error: Throwable) {
            readySignal.complete(Result.failure(error))
        }
    }

    /**
     * Reserves `(clientSeq, prevMessageId)` and occupies a head slot on [conversationId]'s FIFO lane
     * immediately, before heavy pre-dispatch compression starts.
     */
    suspend fun reserveDeferredEnqueue(
        conversationId: String,
        transferId: Long,
        messageId: String,
        onReserved: suspend (AllocatedSequence) -> Unit = {}
    ): DeferredOutboxSlot {
        val seqMutex = seqLocks.computeIfAbsent(conversationId) { Mutex() }
        val readySignal = CompletableDeferred<Result<suspend (AllocatedSequence) -> Any?>>()
        val completion = CompletableDeferred<Any?>()
        val allocated = seqMutex.withLock {
            val allocatedSeq = allocateNextLocked(conversationId, messageId)
            onReserved(allocatedSeq)
            val lane = lanes.computeIfAbsent(conversationId) { OutboxLane(it) }
            lane.pendingOrActiveCount.incrementAndGet()
            lane.channel.trySend(
                OutboxTask(
                    clientSeq = allocatedSeq.clientSeq,
                    block = {
                        val readyResult = readySignal.await()
                        val dispatchBlock = readyResult.getOrElse { err -> throw err }
                        dispatchBlock(allocatedSeq)
                    },
                    completion = completion
                )
            )
            allocatedSeq
        }
        return DeferredOutboxSlot(
            conversationId = conversationId,
            transferId = transferId,
            messageId = messageId,
            allocatedSequence = allocated,
            readySignal = readySignal,
            laneCompletion = completion
        )
    }

    /**
     * Atomically reserves `(clientSeq, prevMessageId)` for [conversationId], runs [onReserved] while
     * holding the per-chat sequence lock (to insert the `PENDING` row cleanly), and enqueues [onDispatch]
     * into the single-lane FIFO actor in the exact `clientSeq` order before releasing the lock.
     */
    suspend fun <T> reserveAndEnqueue(
        conversationId: String,
        messageId: String,
        onReserved: suspend (AllocatedSequence) -> Unit,
        onDispatch: suspend (AllocatedSequence) -> T
    ): T {
        val seqMutex = seqLocks.computeIfAbsent(conversationId) { Mutex() }
        val completion = CompletableDeferred<Any?>()
        val allocated = seqMutex.withLock {
            val allocatedSeq = allocateNextLocked(conversationId, messageId)
            onReserved(allocatedSeq)
            val lane = lanes.computeIfAbsent(conversationId) { OutboxLane(it) }
            lane.pendingOrActiveCount.incrementAndGet()
            lane.channel.trySend(
                OutboxTask(
                    clientSeq = allocatedSeq.clientSeq,
                    block = { onDispatch(allocatedSeq) },
                    completion = completion
                )
            )
            allocatedSeq
        }
        @Suppress("UNCHECKED_CAST")
        return completion.await() as T
    }

    /**
     * Allocates the next monotonic `(clientSeq, prevMessageId)` for [conversationId] without queueing a task.
     */
    suspend fun allocateSequenceOnly(conversationId: String, messageId: String): AllocatedSequence {
        val seqMutex = seqLocks.computeIfAbsent(conversationId) { Mutex() }
        return seqMutex.withLock {
            allocateNextLocked(conversationId, messageId)
        }
    }

    /**
     * Enqueues a dispatch block sequentially on [conversationId]'s FIFO lane without assigning a new sequence.
     */
    suspend fun <T> enqueueOnly(conversationId: String, seqForLog: Long = 0L, onDispatch: suspend () -> T): T {
        val completion = CompletableDeferred<Any?>()
        val lane = lanes.computeIfAbsent(conversationId) { OutboxLane(it) }
        lane.pendingOrActiveCount.incrementAndGet()
        lane.channel.trySend(
            OutboxTask(
                clientSeq = seqForLog,
                block = { onDispatch() },
                completion = completion
            )
        )
        @Suppress("UNCHECKED_CAST")
        return completion.await() as T
    }

    /**
     * Registers a waiter for server ACK_SERVER_RECEIVED so FIFO item N+1 can stay PENDING
     * until item N receives server acknowledgement (or safe timeout).
     */
    fun registerServerAckWaiter(packetId: String): CompletableDeferred<Unit> {
        val deferred = CompletableDeferred<Unit>()
        serverAckWaiters[packetId] = deferred
        return deferred
    }

    fun notifyServerAck(packetId: String) {
        serverAckWaiters.remove(packetId)?.complete(Unit)
    }

    fun cancelServerAckWaiter(packetId: String) {
        serverAckWaiters.remove(packetId)?.cancel()
    }

    suspend fun awaitServerAck(packetId: String, deferred: CompletableDeferred<Unit>, timeoutMs: Long = ACK_WAIT_TIMEOUT_MS): Boolean {
        return try {
            kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
                deferred.await()
                true
            } ?: false
        } finally {
            serverAckWaiters.remove(packetId)
        }
    }

    private suspend fun allocateNextLocked(conversationId: String, messageId: String): AllocatedSequence {
        val dao = sequenceOrderingDao
        val cached = inMemoryOutgoingState[conversationId]
        val dbState = dao?.getSequenceState(conversationId, ConversationSequenceEntity.PEER_OUTGOING)
        val maxMsgSeq = dao?.getMaxMessageClientSeq(conversationId) ?: 0L
        val maxTransferSeq = dao?.getMaxTransferClientSeq(conversationId) ?: 0L

        val baseline = maxOf(
            dbState?.lastSeq ?: 0L,
            maxMsgSeq,
            maxTransferSeq,
            cached?.first ?: 0L
        )
        val nextSeq = baseline + 1L
        val prevId = cached?.second
            ?: dbState?.lastMessageId
            ?: dao?.getLatestOutgoingMessageId(conversationId)

        inMemoryOutgoingState[conversationId] = nextSeq to messageId
        dao?.upsertSequenceState(
            ConversationSequenceEntity(
                conversationId = conversationId,
                peerNxId = ConversationSequenceEntity.PEER_OUTGOING,
                lastSeq = nextSeq,
                lastMessageId = messageId,
                updatedAt = System.currentTimeMillis()
            )
        )
        return AllocatedSequence(clientSeq = nextSeq, prevMessageId = prevId)
    }

    companion object {
        private const val TAG = "ChatOutboxQueue"
        const val DEFAULT_ITEM_TIMEOUT_MS = 120_000L
        const val ACK_WAIT_TIMEOUT_MS = 5_000L
    }
}
