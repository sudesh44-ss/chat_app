package com.nexa.app.core.transfer

/**
 * Single source of truth for the maximum size of one shared attachment.
 *
 * The reference architecture caps **every** 1-to-1 and group attachment at 100 MB. Before this
 * constant existed the sandbox scanner allowed 500 MB while the group policy allowed 100 MB, so a
 * large document could slip through the 1-to-1 path (or be rejected only on the receiver side).
 * All intake, sandbox, scan and fallback ceilings must reference this value.
 */
object TransferLimits {
    const val MAX_FILE_BYTES: Long = 100L * 1024L * 1024L // 100 MB
    const val MAX_FILE_LABEL: String = "100 MB"
}
