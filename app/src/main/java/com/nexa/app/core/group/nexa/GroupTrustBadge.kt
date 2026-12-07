package com.nexa.app.core.group.nexa

/**
 * Sender-side "3-pass sandbox + magic byte" attestation that travels inside the
 * encrypted <= 4 KB file metadata envelope. The receiver re-hashes the bytes it
 * actually downloaded before trusting the card, so a malicious peer cannot simply
 * forge the pill.
 */
data class SandboxScanProof(
    val sha256: String,
    val sizeBytes: Long,
    val magicDescription: String,
    val scannerPasses: List<String>,
    val verdict: String = VERDICT_CLEAN
) {
    companion object {
        const val VERDICT_CLEAN = "CLEAN"
        const val VERDICT_THREAT = "THREAT"
    }
}

enum class TrustBadgeState {
    /** Envelope valid and the downloaded bytes match the attested digest/size. */
    VERIFIED,

    /** Envelope valid but the file has not been downloaded yet. */
    PENDING,

    /** Envelope is malformed, truncated or over the 4 KB budget. */
    INVALID_PROOF,

    /** The sender's sandbox flagged the file. */
    THREAT_DETECTED,

    /** Bytes on disk do not match the attested SHA-256. */
    HASH_MISMATCH,

    /** Bytes on disk do not match the attested size. */
    SIZE_MISMATCH
}

/**
 * Encodes / decodes the compact metadata card and evaluates it against local bytes.
 *
 * Wire format (line oriented, UTF-8, <= 4096 bytes):
 * ```
 * nx-trust=1
 * sha256=<64 lowercase hex>
 * size=<bytes>
 * magic=<short description>
 * passes=sandbox|magic-byte|entropy
 * verdict=CLEAN
 * ```
 */
object GroupTrustBadge {

    const val MAX_ENVELOPE_BYTES = 4 * 1024

    private const val HEADER = "nx-trust=1"
    private const val REQUIRED_SCANNER_PASSES = 3
    private const val MAX_MAGIC_LENGTH = 64
    private const val MAX_PASS_NAME_LENGTH = 24

    fun encode(proof: SandboxScanProof): ByteArray {
        require(GroupNexaCrypto.isHexSha256(proof.sha256)) { "sha256 must be 64 lowercase hex chars" }
        require(proof.sizeBytes >= 0) { "size must be >= 0" }
        require(proof.magicDescription.isNotBlank() && proof.magicDescription.length <= MAX_MAGIC_LENGTH) {
            "magic description must be 1..$MAX_MAGIC_LENGTH chars"
        }
        validatePasses(proof.scannerPasses)
        val verdict = proof.verdict.uppercase()
        require(verdict == SandboxScanProof.VERDICT_CLEAN || verdict == SandboxScanProof.VERDICT_THREAT) {
            "unsupported verdict $verdict"
        }

        val body = buildString {
            append(HEADER).append('\n')
            append("sha256=").append(proof.sha256).append('\n')
            append("size=").append(proof.sizeBytes).append('\n')
            append("magic=").append(proof.magicDescription.trim()).append('\n')
            append("passes=").append(proof.scannerPasses.joinToString("|")).append('\n')
            append("verdict=").append(verdict).append('\n')
        }.toByteArray(Charsets.UTF_8)

        require(body.size <= MAX_ENVELOPE_BYTES) {
            "trust envelope ${body.size} bytes exceeds the $MAX_ENVELOPE_BYTES byte group metadata budget"
        }
        return body
    }

    fun decode(envelope: ByteArray): SandboxScanProof? {
        if (envelope.isEmpty() || envelope.size > MAX_ENVELOPE_BYTES) return null
        val lines = String(envelope, Charsets.UTF_8).lineSequence().filter { it.isNotBlank() }.toList()
        if (lines.size != 6 || lines.first() != HEADER) return null

        val values = HashMap<String, String>(4)
        for (line in lines.drop(1)) {
            val separator = line.indexOf('=')
            if (separator <= 0) return null
            val key = line.substring(0, separator)
            if (values.containsKey(key)) return null
            values[key] = line.substring(separator + 1)
        }

        val sha = values["sha256"]?.lowercase() ?: return null
        if (!GroupNexaCrypto.isHexSha256(sha)) return null
        val size = values["size"]?.toLongOrNull() ?: return null
        if (size < 0) return null
        val magic = values["magic"]?.trim() ?: return null
        if (magic.isEmpty() || magic.length > MAX_MAGIC_LENGTH) return null
        if (magic.any { it == '\u0000' || it == '\n' || it == '\r' }) return null
        val passes = values["passes"]?.split('|')?.filter { it.isNotBlank() } ?: return null
        if (!passesAreValid(passes)) return null
        val verdict = values["verdict"]?.uppercase()
        if (verdict != SandboxScanProof.VERDICT_CLEAN && verdict != SandboxScanProof.VERDICT_THREAT) return null

        return SandboxScanProof(sha, size, magic, passes, verdict)
    }

    /**
     * Receiver-side gate run before the download button is armed.
     *
     * @param actualSha256 digest of the bytes already cached locally, or null when
     *   the file has not been downloaded yet.
     */
    fun evaluate(
        proof: SandboxScanProof?,
        actualSha256: String? = null,
        actualSizeBytes: Long? = null
    ): TrustBadgeState {
        if (proof == null) return TrustBadgeState.INVALID_PROOF
        if (proof.verdict == SandboxScanProof.VERDICT_THREAT) return TrustBadgeState.THREAT_DETECTED
        if (actualSha256 == null || actualSizeBytes == null) {
            return TrustBadgeState.PENDING
        }
        if (actualSizeBytes != proof.sizeBytes) return TrustBadgeState.SIZE_MISMATCH
        val expected = proof.sha256.lowercase().toByteArray(Charsets.UTF_8)
        val observed = actualSha256.lowercase().toByteArray(Charsets.UTF_8)
        if (!GroupNexaCrypto.constantTimeEquals(expected, observed)) {
            return TrustBadgeState.HASH_MISMATCH
        }
        return TrustBadgeState.VERIFIED
    }

    /** UI pill rendered on every group file card. */
    fun pillText(state: TrustBadgeState): String = when (state) {
        TrustBadgeState.VERIFIED -> "\uD83D\uDEE1\uFE0F Sandbox Verified"
        TrustBadgeState.PENDING -> "\uD83D\uDEE1\uFE0F Scan Verified \u00B7 Download to confirm"
        TrustBadgeState.INVALID_PROOF -> "\u26A0\uFE0F Missing scan proof"
        TrustBadgeState.THREAT_DETECTED -> "\u26D4 Threat detected \u00B7 Blocked"
        TrustBadgeState.HASH_MISMATCH -> "\u26A0\uFE0F File changed after scan"
        TrustBadgeState.SIZE_MISMATCH -> "\u26A0\uFE0F Size mismatch"
    }

    fun isDownloadAllowed(state: TrustBadgeState): Boolean =
        state != TrustBadgeState.THREAT_DETECTED &&
            state != TrustBadgeState.HASH_MISMATCH &&
            state != TrustBadgeState.SIZE_MISMATCH

    private fun validatePasses(passes: List<String>) {
        require(passesAreValid(passes)) {
            "exactly $REQUIRED_SCANNER_PASSES distinct non-blank scanner passes are required"
        }
    }

    private fun passesAreValid(passes: List<String>): Boolean {
        if (passes.size != REQUIRED_SCANNER_PASSES) return false
        if (passes.distinct().size != REQUIRED_SCANNER_PASSES) return false
        return passes.all { it.isNotBlank() && it.length <= MAX_PASS_NAME_LENGTH && it.none(Char::isISOControl) }
    }
}
