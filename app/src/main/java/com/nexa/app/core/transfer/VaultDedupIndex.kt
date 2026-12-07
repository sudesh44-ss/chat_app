package com.nexa.app.core.transfer

import java.io.File

/**
 * #29 — Content-addressable vault dedup (`sha256` keyed).
 *
 * Forwarding the same 80 MB video to a second recipient must not re-scan and re-copy it. If the
 * SHA-256 already exists in the verified vault, both the sandbox scan and the vault copy are
 * skipped (0 ms) and the existing verified file is streamed to the new recipient.
 */
object VaultDedupIndex {

    enum class VaultState { ABSENT, PARTIAL, VERIFIED }

    data class Lookup(
        val state: VaultState,
        val file: File?,
        val skipScan: Boolean,
        val skipCopy: Boolean
    )

    /** `nexa_media_vault/verified/<sha256>.<ext>` — deterministic, so dedup needs no DB row. */
    fun contentAddressedFile(vaultDir: File, sha256Hex: String, extension: String = "bin"): File {
        val safeHash = sha256Hex.lowercase().filter { it in "0123456789abcdef" }.take(64)
        val safeExt = extension.lowercase().filter { it.isLetterOrDigit() }.take(8).ifBlank { "bin" }
        return File(vaultDir, if (safeHash.isEmpty()) "invalid.$safeExt" else "$safeHash.$safeExt")
    }

    fun lookup(
        vaultDir: File,
        sha256Hex: String,
        extension: String,
        expectedSizeBytes: Long,
        isScanPassed: (String) -> Boolean
    ): Lookup {
        val file = contentAddressedFile(vaultDir, sha256Hex, extension)
        if (!file.isFile || file.length() <= 0L) {
            return Lookup(VaultState.ABSENT, null, skipScan = false, skipCopy = false)
        }
        if (expectedSizeBytes > 0L && file.length() != expectedSizeBytes) {
            return Lookup(VaultState.PARTIAL, file, skipScan = false, skipCopy = false)
        }
        val verified = isScanPassed(sha256Hex)
        return Lookup(
            state = if (verified) VaultState.VERIFIED else VaultState.PARTIAL,
            file = file,
            skipScan = verified,
            skipCopy = verified
        )
    }

    /** Canonical dedup key for a scan result cache. */
    fun dedupKey(sha256Hex: String): String = sha256Hex.trim().lowercase()
}
