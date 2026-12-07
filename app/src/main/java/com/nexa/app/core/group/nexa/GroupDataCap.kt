package com.nexa.app.core.group.nexa

data class DownloadDecision(
    val allowed: Boolean,
    val remainingBytes: Long?,
    val reason: String? = null
)

private data class DataUsage(val epochDay: Long, val bytes: Long)

/**
 * Per-group daily mobile-data guard. Large incoming files are paused once the local
 * group budget is exhausted; the user can explicitly override for a single download.
 */
class GroupDataCapStore {

    companion object {
        const val MB_25 = 25L * 1024L * 1024L
        const val MB_100 = 100L * 1024L * 1024L
        const val CAP_REACHED_MESSAGE = "Daily group data cap reached \u00B7 Tap to override"
    }

    private val caps = HashMap<String, Long?>()
    private val usage = HashMap<String, DataUsage>()

    /** `null` means unlimited. */
    fun setDailyCap(groupId: String, capBytes: Long?) {
        require(groupId.isNotBlank()) { "groupId is required" }
        require(capBytes == null || capBytes >= 0L) { "cap must be >= 0" }
        caps[groupId] = capBytes
    }

    fun dailyCap(groupId: String): Long? = caps[groupId]

    fun capLabel(groupId: String): String = when (val cap = caps[groupId]) {
        null -> "Unlimited"
        MB_25 -> "25 MB"
        MB_100 -> "100 MB"
        else -> "${cap / (1024L * 1024L)} MB"
    }

    fun usedBytes(groupId: String, epochDay: Long): Long {
        val current = usage[groupId] ?: return 0L
        return if (current.epochDay == epochDay) current.bytes else 0L
    }

    fun remainingBytes(groupId: String, epochDay: Long): Long? {
        val cap = caps[groupId] ?: return null
        return (cap - usedBytes(groupId, epochDay)).coerceAtLeast(0L)
    }

    fun canDownload(
        groupId: String,
        bytes: Long,
        epochDay: Long,
        userOverride: Boolean = false
    ): DownloadDecision {
        if (bytes <= 0L) return DownloadDecision(true, remainingBytes(groupId, epochDay))
        val cap = caps[groupId] ?: return DownloadDecision(true, null)
        val remaining = (cap - usedBytes(groupId, epochDay)).coerceAtLeast(0L)
        if (userOverride) return DownloadDecision(true, remaining, "override")
        if (bytes <= remaining) return DownloadDecision(true, remaining)
        return DownloadDecision(false, remaining, CAP_REACHED_MESSAGE)
    }

    fun recordUsage(groupId: String, bytes: Long, epochDay: Long) {
        if (bytes <= 0L) return
        val current = usage[groupId]
        val base = if (current != null && current.epochDay == epochDay) current.bytes else 0L
        usage[groupId] = DataUsage(epochDay, base + bytes)
    }

    fun reset(groupId: String) {
        usage.remove(groupId)
        caps.remove(groupId)
    }
}
