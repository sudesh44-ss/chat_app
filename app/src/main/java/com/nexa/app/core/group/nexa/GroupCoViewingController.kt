package com.nexa.app.core.group.nexa

enum class CoViewingTransport { WEBRTC_DATA_CHANNEL, NEARBY_MESH }

data class CoViewingPointer(
    val page: Int,
    val xFraction: Float,
    val yFraction: Float,
    val updatedAtEpochMs: Long
)

data class CoViewingParticipant(
    val nxId: String,
    val joinedAtEpochMs: Long,
    val lastSeenAtEpochMs: Long,
    val isHost: Boolean = false
)

data class GroupCoViewingSession(
    val sessionId: String,
    val groupId: String,
    val hostNxId: String,
    val documentSha256: String,
    val transport: CoViewingTransport
)

sealed class CoViewingJoinResult {
    data class Admitted(val participant: CoViewingParticipant) : CoViewingJoinResult()
    data class Rejected(val reason: String) : CoViewingJoinResult()
}

/**
 * Peer-to-peer document / screen co-viewing (PDF, slides, code review) over a WebRTC
 * DataChannel or the offline mesh relay. No media or pointer events pass through a
 * cloud server, so the group pays zero relay bandwidth.
 */
class GroupCoViewingController(private val maxPeers: Int = DEFAULT_MAX_PEERS) {

    companion object {
        const val DEFAULT_MAX_PEERS = 15
        const val POINTER_TIMEOUT_MS = 30_000L

        fun selectTransport(hasInternet: Boolean, meshPeerCount: Int): CoViewingTransport = when {
            hasInternet -> CoViewingTransport.WEBRTC_DATA_CHANNEL
            meshPeerCount > 0 -> CoViewingTransport.NEARBY_MESH
            else -> CoViewingTransport.WEBRTC_DATA_CHANNEL
        }
    }

    private var session: GroupCoViewingSession? = null
    private val participants = LinkedHashMap<String, CoViewingParticipant>()
    private var pointer: CoViewingPointer? = null

    fun currentSession(): GroupCoViewingSession? = session

    fun start(
        sessionId: String,
        groupId: String,
        hostNxId: String,
        documentSha256: String,
        transport: CoViewingTransport,
        nowEpochMs: Long
    ): Boolean {
        if (sessionId.isBlank() || groupId.isBlank() || hostNxId.isBlank()) return false
        if (!GroupNexaCrypto.isHexSha256(documentSha256.lowercase())) return false
        session = GroupCoViewingSession(sessionId, groupId, hostNxId, documentSha256.lowercase(), transport)
        participants.clear()
        pointer = null
        participants[hostNxId] = CoViewingParticipant(hostNxId, nowEpochMs, nowEpochMs, isHost = true)
        return true
    }

    fun join(nxId: String, nowEpochMs: Long): CoViewingJoinResult {
        val active = session ?: return CoViewingJoinResult.Rejected("no_active_session")
        if (nxId.isBlank()) return CoViewingJoinResult.Rejected("invalid_peer")
        participants[nxId]?.let { existing ->
            participants[nxId] = existing.copy(lastSeenAtEpochMs = nowEpochMs)
            return CoViewingJoinResult.Admitted(participants.getValue(nxId))
        }
        if (participants.size >= maxPeers) return CoViewingJoinResult.Rejected("session_full")
        val participant = CoViewingParticipant(nxId, nowEpochMs, nowEpochMs, nxId == active.hostNxId)
        participants[nxId] = participant
        return CoViewingJoinResult.Admitted(participant)
    }

    fun leave(nxId: String): Boolean {
        val removed = participants.remove(nxId) != null
        if (participants.isEmpty()) {
            session = null
            pointer = null
        }
        return removed
    }

    fun heartbeat(nxId: String, nowEpochMs: Long): Boolean {
        val participant = participants[nxId] ?: return false
        participants[nxId] = participant.copy(lastSeenAtEpochMs = nowEpochMs)
        return true
    }

    fun pruneStale(nowEpochMs: Long, timeoutMs: Long = POINTER_TIMEOUT_MS): List<String> {
        val stale = participants.values
            .filter { !it.isHost && nowEpochMs - it.lastSeenAtEpochMs > timeoutMs }
            .map { it.nxId }
        stale.forEach { participants.remove(it) }
        return stale
    }

    fun peerCount(): Int = participants.size

    fun participants(): List<CoViewingParticipant> = participants.values.toList()

    /** Pointer coordinates are clamped so a malicious peer cannot pan off-document. */
    fun updatePointer(page: Int, xFraction: Float, yFraction: Float, nowEpochMs: Long): CoViewingPointer? {
        if (session == null) return null
        val updated = CoViewingPointer(
            page = page.coerceAtLeast(0),
            xFraction = xFraction.coerceIn(0f, 1f),
            yFraction = yFraction.coerceIn(0f, 1f),
            updatedAtEpochMs = nowEpochMs
        )
        pointer = updated
        return updated
    }

    fun pointer(): CoViewingPointer? = pointer

    fun banner(): String = "Co-Viewing \u00B7 ${peerCount()} peers \u00B7 \u20B90 relay"

    fun stop() {
        session = null
        participants.clear()
        pointer = null
    }
}
