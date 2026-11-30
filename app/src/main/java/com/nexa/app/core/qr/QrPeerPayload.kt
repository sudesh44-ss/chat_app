package com.nexa.app.core.qr

/**
 * Self-contained, cryptographically signed peer identity payload encapsulated inside NEXA QR codes.
 *
 * Encapsulates:
 * - [identityPubKeyHex]: 32-byte Ed25519 Identity Public Key (64 hex characters) used to verify signatures
 * - [dhPubKeyHex]: 32-byte X25519 Diffie-Hellman Public Key (64 hex characters) used to seed Double Ratchet
 */
data class QrPeerPayload(
    val nxId: String,
    val displayName: String,
    val identityPubKeyHex: String,
    val dhPubKeyHex: String,
    val blePeerId: String,
    val expiresAtEpochSec: Long? = null,
    val signatureHex: String? = null,
    val version: Int = 1
) {
    // Backward compatibility property for existing code accessing publicKeyHex (points to DH key)
    val publicKeyHex: String
        get() = dhPubKeyHex

    // Secondary constructor for backward compatibility with 6-parameter invocations
    constructor(
        nxId: String,
        displayName: String,
        publicKeyHex: String,
        blePeerId: String,
        expiresAtEpochSec: Long? = null,
        signatureHex: String? = null
    ) : this(
        nxId = nxId,
        displayName = displayName,
        identityPubKeyHex = publicKeyHex,
        dhPubKeyHex = publicKeyHex,
        blePeerId = blePeerId,
        expiresAtEpochSec = expiresAtEpochSec,
        signatureHex = signatureHex,
        version = 1
    )

    /**
     * Builds the deterministic canonical byte sequence for Ed25519 signature generation and verification.
     * Format: "v{version}|{type}|{nxId}|{displayName}|{identityPubKeyHex}|{dhPubKeyHex}|{blePeerId}|{expiresAtEpochSec}"
     * Never relies on unordered JSON serialization.
     */
    fun toCanonicalString(): String {
        val type = if (expiresAtEpochSec != null) "EPHEMERAL" else "PERMANENT"
        val exp = expiresAtEpochSec ?: 0L
        return "v$version|$type|${nxId.trim()}|${displayName.trim()}|${identityPubKeyHex.trim().lowercase()}|${dhPubKeyHex.trim().lowercase()}|${blePeerId.trim()}|$exp"
    }
}
