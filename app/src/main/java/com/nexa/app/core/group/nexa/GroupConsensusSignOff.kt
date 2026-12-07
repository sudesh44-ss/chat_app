package com.nexa.app.core.group.nexa

import com.nexa.app.core.crypto.Ed25519Signer

data class ConsensusProposal(
    val proposalId: String,
    val groupId: String,
    val body: String,
    val requiredSignerNxIds: Set<String>,
    val createdAtEpochMs: Long = 0L
)

data class ConsensusSignature(
    val nxId: String,
    val publicKey: ByteArray,
    val signature: ByteArray
)

data class ConsensusResult(
    val valid: Boolean,
    val signedCount: Int,
    val requiredCount: Int,
    val invalidSigners: Set<String>,
    val unknownSigners: Set<String>,
    val duplicateSigners: Set<String>
) {
    fun label(): String = "Signed by $signedCount/$requiredCount members \u00B7 ${if (valid) "SHA-256 Verified" else "Unverified"}"
}

/**
 * Ed25519 group sign-off / consensus receipt. Each member signs the canonical proposal
 * digest with the device identity key; any tampering of the proposal invalidates every
 * signature. Signatures from non-members are reported but never counted.
 */
object GroupConsensusSignOff {

    const val PACKET_GROUP_CONSENSUS_SIGN = "PACKET_GROUP_CONSENSUS_SIGN"

    fun canonical(proposal: ConsensusProposal): ByteArray {
        val body = proposal.body
        return "v1|${proposal.groupId}|${proposal.proposalId}|${body.length}|$body"
            .toByteArray(Charsets.UTF_8)
    }

    fun digest(proposal: ConsensusProposal): String =
        GroupNexaCrypto.sha256Hex(canonical(proposal))

    fun sign(proposal: ConsensusProposal, signerNxId: String, privateKeySeed: ByteArray): ConsensusSignature {
        require(signerNxId.isNotBlank()) { "signer is required" }
        val publicKey = Ed25519Signer.derivePublicKey(privateKeySeed)
        val signature = Ed25519Signer.sign(canonical(proposal), privateKeySeed)
        return ConsensusSignature(signerNxId, publicKey, signature)
    }

    fun verify(proposal: ConsensusProposal, signatures: List<ConsensusSignature>): ConsensusResult {
        val required = proposal.requiredSignerNxIds.filter { it.isNotBlank() }.toSet()
        val canonical = canonical(proposal)
        val bySigner = LinkedHashMap<String, ConsensusSignature>()
        val duplicates = LinkedHashSet<String>()
        val unknown = LinkedHashSet<String>()
        val invalid = LinkedHashSet<String>()

        for (signature in signatures) {
            if (signature.nxId.isBlank()) continue
            if (signature.nxId !in required) {
                unknown += signature.nxId
                continue
            }
            if (bySigner.containsKey(signature.nxId)) {
                duplicates += signature.nxId
                continue
            }
            bySigner[signature.nxId] = signature
        }

        var signed = 0
        for (nxId in required) {
            val entry = bySigner[nxId] ?: continue
            val ok = Ed25519Signer.verify(canonical, entry.signature, entry.publicKey)
            if (ok) signed++ else invalid += nxId
        }

        val valid = required.isNotEmpty() &&
            signed == required.size &&
            invalid.isEmpty() &&
            duplicates.isEmpty()

        return ConsensusResult(
            valid = valid,
            signedCount = signed,
            requiredCount = required.size,
            invalidSigners = invalid,
            unknownSigners = unknown,
            duplicateSigners = duplicates
        )
    }
}
