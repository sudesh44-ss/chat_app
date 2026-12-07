package com.nexa.app.core.sync

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.nexa.app.NexaApplication
import com.nexa.app.core.network.ConnectionState
import com.nexa.app.core.network.OutboxReconnectFlushWorker
import com.nexa.app.core.network.ServerEndpointConfig
import com.nexa.app.core.network.WebSocketManager
import com.nexa.app.core.presence.DefaultPresenceRepository
import com.nexa.app.core.presence.OfflineStatusMode
import com.nexa.app.core.proto.NexaWirePacket
import com.nexa.app.core.security.SecureStorage
import com.nexa.app.core.transport.NexaUniversalTransportIngest
import com.nexa.app.core.transport.TransportMedium
import com.nexa.app.domain.repository.ChatRepository
import kotlinx.coroutines.launch
import com.nexa.app.domain.repository.ContactRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString.Companion.decodeBase64
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class ClaimedMailboxPacket(
    val id: String,
    val payloadBytes: ByteArray,
    val enqueuedAt: Long = 0L
)

data class PeerPresenceSnapshot(
    val nxId: String,
    val isOnline: Boolean,
    val status: String,
    val offlineMode: OfflineStatusMode = OfflineStatusMode.OFFLINE,
    val allowed: Boolean = true,
    val timestamp: Long = System.currentTimeMillis()
)

data class BackgroundSyncReport(
    val pulledCount: Int = 0,
    val ingestedCount: Int = 0,
    val flushedOutboxCount: Int = 0,
    val triggeredWebSocketReconnect: Boolean = false
)

interface PendingMailboxClient {
    suspend fun fetchPendingPackets(sessionToken: String): Result<List<ClaimedMailboxPacket>>
    suspend fun ackPendingPackets(sessionToken: String, packetIds: List<String>): Result<Int>
    suspend fun fetchPeerPresence(sessionToken: String, peerNxId: String): Result<PeerPresenceSnapshot>
}

class OkHttpPendingMailboxClient(
    private val baseUrlProvider: () -> String = { ServerEndpointConfig.httpBaseUrl },
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()
) : PendingMailboxClient {

    override suspend fun fetchPendingPackets(sessionToken: String): Result<List<ClaimedMailboxPacket>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = "${baseUrlProvider().trimEnd('/')}/api/v1/messages/pending"
                val req = Request.Builder()
                    .url(url)
                    .addHeader("Authorization", "Bearer $sessionToken")
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("Pending mailbox fetch failed (${resp.code})")
                    }
                    val root = JSONObject(body)
                    val arr = root.optJSONArray("packets") ?: JSONArray()
                    val out = ArrayList<ClaimedMailboxPacket>(arr.length())
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val b64 = obj.optString("payload_b64")
                        val decoded = b64.decodeBase64()?.toByteArray() ?: continue
                        out.add(
                            ClaimedMailboxPacket(
                                id = obj.optString("id"),
                                payloadBytes = decoded,
                                enqueuedAt = obj.optLong("enqueued_at", 0L)
                            )
                        )
                    }
                    out
                }
            }
        }

    override suspend fun ackPendingPackets(sessionToken: String, packetIds: List<String>): Result<Int> =
        withContext(Dispatchers.IO) {
            if (packetIds.isEmpty()) return@withContext Result.success(0)
            runCatching {
                val url = "${baseUrlProvider().trimEnd('/')}/api/v1/messages/pending/ack"
                val payload = JSONObject().put("packet_ids", JSONArray(packetIds)).toString()
                val req = Request.Builder()
                    .url(url)
                    .addHeader("Authorization", "Bearer $sessionToken")
                    .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("Pending mailbox ack failed (${resp.code})")
                    }
                    val root = JSONObject(resp.body?.string().orEmpty())
                    root.optInt("acknowledged", packetIds.size)
                }
            }
        }

    override suspend fun fetchPeerPresence(sessionToken: String, peerNxId: String): Result<PeerPresenceSnapshot> =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = "${baseUrlProvider().trimEnd('/')}/api/v1/presence/status?nx_id=$peerNxId"
                val req = Request.Builder()
                    .url(url)
                    .addHeader("Authorization", "Bearer $sessionToken")
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("Presence status fetch failed (${resp.code})")
                    }
                    val obj = JSONObject(body)
                    PeerPresenceSnapshot(
                        nxId = obj.optString("nx_id", peerNxId),
                        isOnline = obj.optBoolean("is_online", false),
                        status = obj.optString("status", "OFFLINE"),
                        offlineMode = OfflineStatusMode.fromWireValue(obj.optInt("offline_mode", 0)),
                        allowed = obj.optBoolean("allowed", true),
                        timestamp = obj.optLong("timestamp", System.currentTimeMillis())
                    )
                }
            }
        }
}

/**
 * Keeps NEXA synchronized across app backgrounding, Recent-Apps removal (`onTaskRemoved`),
 * network handoffs (`NET_CAPABILITY_VALIDATED`), and foreground resumes.
 */
class NexaBackgroundSyncManager(
    private val secureStorage: SecureStorage,
    private val webSocketManager: WebSocketManager,
    private val chatRepository: ChatRepository,
    private val universalTransportIngest: NexaUniversalTransportIngest,
    private val contactRepository: ContactRepository? = null,
    private val mailboxClient: PendingMailboxClient = OkHttpPendingMailboxClient(),
    private val extraSyncHook: (suspend () -> Unit)? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val syncMutex = Mutex()
    private val asyncScope = CoroutineScope(SupervisorJob() + ioDispatcher)

    fun onAppForegrounded() {
        asyncScope.launch {
            syncNow(reason = "app_foregrounded", forceReconnect = true)
        }
    }

    fun onValidatedNetworkAvailable(reason: String = "connectivity_validated") {
        asyncScope.launch {
            syncNow(reason = reason, forceReconnect = true)
        }
    }

    suspend fun syncNow(
        reason: String,
        forceReconnect: Boolean = false
    ): BackgroundSyncReport = withContext(ioDispatcher) {
        syncMutex.withLock {
            val activeNxId = secureStorage.getActiveNxId()?.takeIf { it.isNotBlank() }
                ?: return@withLock BackgroundSyncReport()
            val deviceId = secureStorage.getOrCreateDeviceId()

            var reconnected = false
            if (webSocketManager.connectionState.value !is ConnectionState.Connected) {
                webSocketManager.connect(activeNxId, deviceId)
                webSocketManager.reconnectIfDisconnected(forceIfStale = forceReconnect)
                reconnected = true
            } else if (forceReconnect) {
                webSocketManager.reconnectIfDisconnected(forceIfStale = true)
                reconnected = true
            }

            if (webSocketManager.connectionState.value is ConnectionState.Connected) {
                runCatching { chatRepository.startConnection() }
            }

            val (pulled, ingested) = pullPendingMailboxInternal()
            val flushed = runCatching { chatRepository.drainOutboxQueue() }.getOrDefault(0)
            runCatching { contactRepository?.syncPendingRequests() }
            runCatching { extraSyncHook?.invoke() }

            Log.d(
                TAG,
                "Sync [$reason] complete: pulled=$pulled ingested=$ingested flushedOutbox=$flushed wsReconnect=$reconnected"
            )
            BackgroundSyncReport(
                pulledCount = pulled,
                ingestedCount = ingested,
                flushedOutboxCount = flushed,
                triggeredWebSocketReconnect = reconnected
            )
        }
    }

    suspend fun pullPendingMailboxMessages(): Pair<Int, Int> = withContext(ioDispatcher) {
        syncMutex.withLock { pullPendingMailboxInternal() }
    }

    suspend fun refreshPeerPresence(peerNxId: String): PeerPresenceSnapshot? = withContext(ioDispatcher) {
        if (peerNxId.isBlank()) return@withContext null
        val token = secureStorage.getSessionToken()?.takeIf { it.isNotBlank() } ?: return@withContext null
        val snapshot = mailboxClient.fetchPeerPresence(token, peerNxId).getOrNull() ?: return@withContext null
        val repo = DefaultPresenceRepository.getInstance()
        val isHidden = snapshot.status.equals("HIDDEN", ignoreCase = true) || !snapshot.allowed
        repo.updatePeerPresence(
            peerNxId = peerNxId,
            isOnline = snapshot.isOnline && !isHidden,
            offlineMode = snapshot.offlineMode,
            showOnlineStatus = !isHidden,
            timestamp = snapshot.timestamp
        )
        snapshot
    }

    private suspend fun pullPendingMailboxInternal(): Pair<Int, Int> {
        val token = secureStorage.getSessionToken()?.takeIf { it.isNotBlank() } ?: return 0 to 0
        val packets = mailboxClient.fetchPendingPackets(token).getOrNull().orEmpty()
        if (packets.isEmpty()) return 0 to 0

        val ackIds = ArrayList<String>(packets.size)
        var ingestedCount = 0
        for (item in packets) {
            val decoded = runCatching { NexaWirePacket.decode(item.payloadBytes) }.getOrNull() ?: continue
            val ok = runCatching {
                universalTransportIngest.ingestWirePacket(decoded, TransportMedium.INTERNET_WS)
            }.getOrDefault(false)
            if (ok) {
                ingestedCount++
                if (item.id.isNotBlank()) ackIds.add(item.id)
            }
        }
        if (ackIds.isNotEmpty()) {
            runCatching { mailboxClient.ackPendingPackets(token, ackIds) }
        }
        return packets.size to ingestedCount
    }

    companion object {
        private const val TAG = "NexaBgSyncManager"
    }
}

class NexaMailboxSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? NexaApplication ?: return Result.success()
        val activeNxId = app.secureStorage.getActiveNxId()
        if (activeNxId.isNullOrBlank()) return Result.success()

        // Ensure WebSocket also briefly connects for real-time packets & presence sync
        app.webSocketManager.connect(activeNxId, app.secureStorage.getDeviceId())
        val report = app.backgroundSyncManager.syncNow("workmanager_mailbox_sync", forceReconnect = true)

        if (app.webSocketManager.connectionState.value !is ConnectionState.Connected) {
            repeat(8) {
                if (app.webSocketManager.connectionState.value is ConnectionState.Connected) return@repeat
                delay(250L)
            }
            if (app.webSocketManager.connectionState.value is ConnectionState.Connected) {
                app.chatRepository.drainOutboxQueue()
            }
        }

        Log.i(TAG, "Mailbox worker completed: $report")
        return Result.success()
    }

    companion object {
        private const val TAG = "NexaMailboxWorker"
        private const val EXPEDITED_WORK_NAME = "nexa_mailbox_expedited_sync"
        private const val PERIODIC_WORK_NAME = "nexa_mailbox_periodic_sync"

        fun scheduleExpeditedSync(context: Context, initialDelaySeconds: Long = 0L) {
            runCatching {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
                val builder = OneTimeWorkRequestBuilder<NexaMailboxSyncWorker>()
                    .setConstraints(constraints)
                if (initialDelaySeconds > 0L) {
                    builder.setInitialDelay(initialDelaySeconds, TimeUnit.SECONDS)
                } else {
                    builder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                }
                WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                    if (initialDelaySeconds > 0L) "${EXPEDITED_WORK_NAME}_delayed" else EXPEDITED_WORK_NAME,
                    ExistingWorkPolicy.REPLACE,
                    builder.build()
                )
            }.onFailure { err ->
                Log.w(TAG, "Unable to schedule expedited mailbox sync: ${err.message}")
            }
        }

        fun schedulePeriodicSync(context: Context) {
            runCatching {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
                val req = PeriodicWorkRequestBuilder<NexaMailboxSyncWorker>(15, TimeUnit.MINUTES)
                    .setConstraints(constraints)
                    .build()
                WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                    PERIODIC_WORK_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    req
                )
            }.onFailure { err ->
                Log.w(TAG, "Unable to schedule periodic mailbox sync: ${err.message}")
            }
        }
    }
}

/**
 * Lightweight sticky sync service with [onTaskRemoved] WorkManager rescheduling so clearing
 * NEXA from Recent Apps still triggers background mailbox synchronization and notifications.
 */
class NexaSyncService : Service() {

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = applicationContext as? NexaApplication
        val nxId = app?.secureStorage?.getActiveNxId()
        if (!nxId.isNullOrBlank()) {
            app.webSocketManager.connect(nxId, app.secureStorage.getDeviceId())
            NexaMailboxSyncWorker.schedulePeriodicSync(applicationContext)
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        NexaMailboxSyncWorker.scheduleExpeditedSync(applicationContext)
        NexaMailboxSyncWorker.scheduleExpeditedSync(applicationContext, initialDelaySeconds = 4L)
        OutboxReconnectFlushWorker.schedule(applicationContext)
        NexaMailboxSyncWorker.schedulePeriodicSync(applicationContext)
        Log.i(TAG, "onTaskRemoved: rescheduled background mailbox sync & outbox flush")
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "NexaSyncService"
    }
}

class NexaBootSyncReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            NexaMailboxSyncWorker.scheduleExpeditedSync(context)
            NexaMailboxSyncWorker.schedulePeriodicSync(context)

            // Resume transfers that died with the old process. Runs off the main thread so the
            // broadcast receiver returns immediately.
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                runCatching {
                    (context.applicationContext as? NexaApplication)
                        ?.p2pTransferRepository
                        ?.resumeInterruptedTransfersAfterBoot()
                }.onFailure { Log.w("NexaBootSyncReceiver", "Transfer boot resume failed: ${it.message}") }
            }
        }
    }
}
