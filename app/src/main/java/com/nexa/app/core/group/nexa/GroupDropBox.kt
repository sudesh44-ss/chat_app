package com.nexa.app.core.group.nexa

/**
 * Offline "dead-drop" group box used by a static QR code on a notice board / event desk.
 * The QR carries a signed, expiring token that only grants read access to one topic
 * (`#Notices` by default) — no admin DM and no cloud account is involved.
 */
object GroupDropBox {

    private const val SEPARATOR = "."
    private const val MAX_TOPIC_LENGTH = 32

    fun issueToken(
        groupId: String,
        topicTag: String,
        expiresAtEpochMs: Long,
        secret: ByteArray
    ): String {
        require(groupId.isNotBlank()) { "groupId is required" }
        require(secret.isNotEmpty()) { "drop-box secret is required" }
        require(expiresAtEpochMs > 0L) { "expiry is required" }
        val topic = GroupTagVault.normalize(topicTag) ?: "notices"
        val mac = mac(groupId, topic, expiresAtEpochMs, secret)
        return "${expiresAtEpochMs.toString(36)}$SEPARATOR$topic$SEPARATOR$mac"
    }

    fun validateToken(
        token: String,
        groupId: String,
        nowEpochMs: Long,
        secret: ByteArray
    ): Boolean {
        if (token.isBlank() || secret.isEmpty()) return false
        val parts = token.split(SEPARATOR)
        if (parts.size != 3) return false
        val expiry = parts[0].toLongOrNull(36) ?: return false
        if (expiry <= nowEpochMs) return false
        val topic = parts[1]
        if (topic.isBlank() || topic.length > MAX_TOPIC_LENGTH) return false
        val expected = mac(groupId, topic, expiry, secret)
        return GroupNexaCrypto.constantTimeEquals(
            expected.toByteArray(Charsets.UTF_8),
            parts[2].lowercase().toByteArray(Charsets.UTF_8)
        )
    }

    /** Topic that a scanned drop-box token is allowed to pull. */
    fun topicOf(token: String): String? = token.split(SEPARATOR).takeIf { it.size == 3 }?.get(1)

    fun label(peersPulled: Int): String =
        "Offline Drop Box \u00B7 $peersPulled pulls"

    private fun mac(groupId: String, topic: String, expiresAtEpochMs: Long, secret: ByteArray): String =
        GroupNexaCrypto.toHex(
            GroupNexaCrypto.hmacSha256(secret, "$groupId|$topic|$expiresAtEpochMs".toByteArray(Charsets.UTF_8))
        )
}
