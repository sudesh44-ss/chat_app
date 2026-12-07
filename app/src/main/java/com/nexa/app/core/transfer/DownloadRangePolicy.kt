package com.nexa.app.core.transfer

/**
 * Decision for a byte-range resume response. A resume request must be answered with
 * `HTTP 206 Partial Content`; a `200 OK` means the server ignored `Range` and would overwrite the
 * staged `.part` file from 0%, so NEXA refuses to append instead of silently re-downloading.
 */
sealed class RangeVerification {
    data object NotAResumeRequest : RangeVerification()
    data object ValidPartial : RangeVerification()
    data class ServerIgnoredRange(val httpCode: Int) : RangeVerification()
}

object DownloadRangePolicy {

    fun verify(requestedOffset: Long, httpCode: Int, contentRange: String? = null): RangeVerification {
        if (requestedOffset <= 0L) return RangeVerification.NotAResumeRequest
        if (httpCode == 206) {
            // When present, Content-Range must actually start at the requested byte.
            val trimmed = contentRange?.trim()
            if (!trimmed.isNullOrEmpty() && !trimmed.startsWith("bytes ", ignoreCase = true)) {
                return RangeVerification.ServerIgnoredRange(httpCode)
            }
            return RangeVerification.ValidPartial
        }
        return RangeVerification.ServerIgnoredRange(httpCode)
    }

    /** True when a paused/stalled incoming transfer should be auto-recovered on a validated network. */
    fun shouldAutoRecover(status: String, securityState: String): Boolean {
        val pausedStatus = status == "PAUSED_DOWNLOAD" || status == "RECONNECTING_DOWNLOAD"
        return pausedStatus && securityState.startsWith("PARTIAL_DOWNLOAD")
    }

    /**
     * Honest UI state for a download that could not continue.
     * With no validated internet we never keep a fake "Downloading…" spinner.
     */
    fun pausedUiState(isValidatedOnline: Boolean): Pair<String, String> =
        if (isValidatedOnline) {
            "PAUSED_DOWNLOAD" to "PARTIAL_DOWNLOAD"
        } else {
            "PAUSED_DOWNLOAD" to "PARTIAL_DOWNLOAD_OFFLINE"
        }
}
