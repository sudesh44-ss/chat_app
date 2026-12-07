package com.nexa.app.core.transfer

/**
 * Scenario 32 — declared-size spoofing / stream flood guard.
 *
 * A malicious sender can advertise a 2 MB file and then stream 500 MB (zip-bomb style). Both the R2
 * HTTP download and the WebRTC chunk path feed every byte count through this guard, so one byte past
 * the declared length aborts the stream instead of filling the device.
 */
object StreamByteCapGuard {

    /** Absolute ceiling for a single attachment (matches the 100 MB transfer gate). */
    const val HARD_CAP_BYTES = 100L * 1024 * 1024

    data class Verdict(val allowed: Boolean, val reason: String? = null) {
        companion object {
            val OK = Verdict(true)
        }
    }

    fun validateDeclaredSize(declaredBytes: Long): Verdict = when {
        declaredBytes <= 0L -> Verdict(false, "DECLARED_SIZE_MISSING")
        declaredBytes > HARD_CAP_BYTES -> Verdict(false, "DECLARED_SIZE_OVER_CAP")
        else -> Verdict.OK
    }

    /** Guard for a single stream chunk: [receivedBefore] plus this chunk may not pass the declaration. */
    fun acceptChunk(declaredBytes: Long, receivedBefore: Long, chunkLength: Long): Verdict {
        if (chunkLength <= 0L) return Verdict.OK
        if (receivedBefore < 0L) return Verdict(false, "NEGATIVE_OFFSET")
        if (receivedBefore > declaredBytes) return Verdict(false, "ALREADY_OVER_DECLARED")
        val next = receivedBefore + chunkLength
        if (next > HARD_CAP_BYTES) return Verdict(false, "HARD_CAP_EXCEEDED")
        if (next > declaredBytes) return Verdict(false, "DECLARED_SIZE_EXCEEDED")
        return Verdict.OK
    }

    /** Final check before decrypt: the staged ciphertext must be exactly the declared length. */
    fun acceptCompletedFile(declaredBytes: Long, stagedBytes: Long): Verdict = when {
        declaredBytes <= 0L -> Verdict(false, "DECLARED_SIZE_MISSING")
        stagedBytes > declaredBytes -> Verdict(false, "DECLARED_SIZE_EXCEEDED")
        stagedBytes < declaredBytes -> Verdict(false, "STREAM_TRUNCATED")
        else -> Verdict.OK
    }
}
