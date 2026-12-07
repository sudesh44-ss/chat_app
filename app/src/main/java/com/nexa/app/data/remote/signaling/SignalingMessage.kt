package com.nexa.app.data.remote.signaling

import org.json.JSONObject

sealed class SignalingMessage(val action: String) {

    abstract fun toJson(): JSONObject

    data class OfferTransfer(
        val transferId: Long,
        val fileName: String,
        val fileSizeBytes: Long,
        val fileHash: String,
        val senderNxId: String,
        val recipientNxId: String,
        val senderScanStatus: String? = null,
        val caption: String? = null,
        val clientSeq: Long = 0L,
        val prevMessageId: String? = null,
        val conversationId: String? = null,
        val isForwarded: Boolean = false
    ) : SignalingMessage(ACTION_OFFER) {
        override fun toJson(): JSONObject = JSONObject().apply {
            put("action", action)
            put("transfer_id", transferId)
            put("file_name", fileName)
            put("file_size_bytes", fileSizeBytes)
            put("file_hash", fileHash)
            put("sender_nx_id", senderNxId)
            put("recipient_nx_id", recipientNxId)
            senderScanStatus?.let { put("sender_scan_status", it) }
            caption?.let { put("caption", it) }
            if (clientSeq > 0L) put("client_seq", clientSeq)
            prevMessageId?.let { put("prev_message_id", it) }
            conversationId?.let { put("conversation_id", it) }
            if (isForwarded) put("is_forwarded", true)
        }
    }

    data class AcceptTransfer(
        val transferId: Long,
        val senderNxId: String,
        val recipientNxId: String
    ) : SignalingMessage(ACTION_ACCEPT) {
        override fun toJson(): JSONObject = JSONObject().apply {
            put("action", action)
            put("transfer_id", transferId)
            put("sender_nx_id", senderNxId)
            put("recipient_nx_id", recipientNxId)
        }
    }

    data class DeclineTransfer(
        val transferId: Long,
        val senderNxId: String,
        val recipientNxId: String
    ) : SignalingMessage(ACTION_DECLINE) {
        override fun toJson(): JSONObject = JSONObject().apply {
            put("action", action)
            put("transfer_id", transferId)
            put("sender_nx_id", senderNxId)
            put("recipient_nx_id", recipientNxId)
        }
    }

    data class SignalingSdp(
        val transferId: Long,
        val sdpType: String, // "offer" or "answer"
        val sdpDescription: String,
        val senderNxId: String,
        val recipientNxId: String
    ) : SignalingMessage(ACTION_SDP) {
        override fun toJson(): JSONObject = JSONObject().apply {
            put("action", action)
            put("transfer_id", transferId)
            put("sdp_type", sdpType)
            put("sdp_description", sdpDescription)
            put("sender_nx_id", senderNxId)
            put("recipient_nx_id", recipientNxId)
        }
    }

    data class SignalingIce(
        val transferId: Long,
        val sdpMid: String,
        val sdpMLineIndex: Int,
        val sdpCandidate: String,
        val senderNxId: String,
        val recipientNxId: String
    ) : SignalingMessage(ACTION_ICE) {
        override fun toJson(): JSONObject = JSONObject().apply {
            put("action", action)
            put("transfer_id", transferId)
            put("sdp_mid", sdpMid)
            put("sdp_mline_index", sdpMLineIndex)
            put("sdp_candidate", sdpCandidate)
            put("sender_nx_id", senderNxId)
            put("recipient_nx_id", recipientNxId)
        }
    }

    /**
     * Silent background P2P pull: the recipient lost the ephemeral CEK (app restarted) or the 30-day
     * buffer entry expired. This is a silent system control packet (no chat message, no manual
     * re-request): the sender's client transparently re-streams the file from its local vault over
     * WebRTC P2P, or publishes a fresh ephemeral entry when P2P is not reachable.
     */
    data class FileReRequest(
        val transferId: Long,
        val fileName: String,
        val senderNxId: String,
        val recipientNxId: String
    ) : SignalingMessage(ACTION_RE_REQUEST) {
        override fun toJson(): JSONObject = JSONObject().apply {
            put("action", action)
            put("transfer_id", transferId)
            put("file_name", fileName)
            put("sender_nx_id", senderNxId)
            put("recipient_nx_id", recipientNxId)
        }
    }

    data class ResumeFromChunk(
        val transferId: Long,
        val startChunkIndex: Int,
        val senderNxId: String,
        val recipientNxId: String
    ) : SignalingMessage(ACTION_RESUME) {
        override fun toJson(): JSONObject = JSONObject().apply {
            put("action", action)
            put("transfer_id", transferId)
            put("start_chunk_index", startChunkIndex)
            put("sender_nx_id", senderNxId)
            put("recipient_nx_id", recipientNxId)
        }
    }

    /**
     * Targeted repair: a CRC32 (or duplicate/bounds check) rejected specific frames. Only those
     * chunk indices are re-streamed, so a single bit-flip never restarts the whole file.
     */
    data class RequestChunks(
        val transferId: Long,
        val chunkIndices: List<Int>,
        val senderNxId: String,
        val recipientNxId: String
    ) : SignalingMessage(ACTION_REQUEST_CHUNKS) {
        override fun toJson(): JSONObject = JSONObject().apply {
            put("action", action)
            put("transfer_id", transferId)
            put(
                "chunk_indices",
                org.json.JSONArray().apply {
                    chunkIndices.distinct().sorted().take(MAX_REPAIR_CHUNKS).forEach { put(it) }
                }
            )
            put("sender_nx_id", senderNxId)
            put("recipient_nx_id", recipientNxId)
        }

        companion object {
            const val MAX_REPAIR_CHUNKS = 512
        }
    }

    companion object {
        const val ACTION_OFFER = "OFFER_TRANSFER"
        const val ACTION_ACCEPT = "ACCEPT_TRANSFER"
        const val ACTION_DECLINE = "DECLINE_TRANSFER"
        const val ACTION_SDP = "SIGNALING_SDP"
        const val ACTION_ICE = "SIGNALING_ICE"
        const val ACTION_RESUME = "RESUME_FROM_CHUNK"
        const val ACTION_REQUEST_CHUNKS = "REQUEST_CHUNKS"
        const val ACTION_RE_REQUEST = "SILENT_P2P_PULL"
        private const val LEGACY_ACTION_RE_REQUEST = "FILE_REREQUEST"

        fun fromJson(jsonStr: String): SignalingMessage? {
            return try {
                val json = JSONObject(jsonStr)
                when (json.optString("action")) {
                    ACTION_OFFER -> OfferTransfer(
                        transferId = json.getLong("transfer_id"),
                        fileName = json.getString("file_name"),
                        fileSizeBytes = json.getLong("file_size_bytes"),
                        fileHash = json.optString("file_hash", ""),
                        senderNxId = json.getString("sender_nx_id"),
                        recipientNxId = json.getString("recipient_nx_id"),
                        senderScanStatus = json.optString("sender_scan_status").takeIf { it.isNotBlank() },
                        caption = json.optString("caption").takeIf { it.isNotBlank() },
                        clientSeq = json.optLong("client_seq", 0L).coerceAtLeast(0L),
                        prevMessageId = json.optString("prev_message_id").takeIf { it.isNotBlank() },
                        conversationId = json.optString("conversation_id").takeIf { it.isNotBlank() },
                        isForwarded = json.optBoolean("is_forwarded", false)
                    )
                    ACTION_ACCEPT -> AcceptTransfer(
                        transferId = json.getLong("transfer_id"),
                        senderNxId = json.getString("sender_nx_id"),
                        recipientNxId = json.getString("recipient_nx_id")
                    )
                    ACTION_DECLINE -> DeclineTransfer(
                        transferId = json.getLong("transfer_id"),
                        senderNxId = json.getString("sender_nx_id"),
                        recipientNxId = json.getString("recipient_nx_id")
                    )
                    ACTION_SDP -> SignalingSdp(
                        transferId = json.getLong("transfer_id"),
                        sdpType = json.getString("sdp_type"),
                        sdpDescription = json.getString("sdp_description"),
                        senderNxId = json.getString("sender_nx_id"),
                        recipientNxId = json.getString("recipient_nx_id")
                    )
                    ACTION_ICE -> SignalingIce(
                        transferId = json.getLong("transfer_id"),
                        sdpMid = json.optString("sdp_mid", ""),
                        sdpMLineIndex = json.optInt("sdp_mline_index", 0),
                        sdpCandidate = json.getString("sdp_candidate"),
                        senderNxId = json.getString("sender_nx_id"),
                        recipientNxId = json.getString("recipient_nx_id")
                    )
                    ACTION_RESUME -> ResumeFromChunk(
                        transferId = json.getLong("transfer_id"),
                        startChunkIndex = json.getInt("start_chunk_index"),
                        senderNxId = json.getString("sender_nx_id"),
                        recipientNxId = json.getString("recipient_nx_id")
                    )
                    ACTION_REQUEST_CHUNKS -> {
                        val raw = json.optJSONArray("chunk_indices")
                        val indices = buildList {
                            if (raw != null) {
                                for (i in 0 until raw.length()) {
                                    if (raw.optInt(i, -1) >= 0) add(raw.getInt(i))
                                }
                            }
                        }
                        RequestChunks(
                            transferId = json.getLong("transfer_id"),
                            chunkIndices = indices,
                            senderNxId = json.getString("sender_nx_id"),
                            recipientNxId = json.getString("recipient_nx_id")
                        )
                    }
                    ACTION_RE_REQUEST, LEGACY_ACTION_RE_REQUEST -> FileReRequest(
                        transferId = json.getLong("transfer_id"),
                        fileName = json.optString("file_name", ""),
                        senderNxId = json.optString("sender_nx_id", ""),
                        recipientNxId = json.optString("recipient_nx_id", "")
                    )
                    else -> null
                }
            } catch (e: Exception) {
                null
            }
        }
    }
}
