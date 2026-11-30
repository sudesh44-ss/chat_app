package com.nexa.app.core.presence

/**
 * Predefined sender-controlled offline status modes.
 *
 * Strictly limited to 3 predefined options (no free-text custom input):
 * 1. [OFFLINE]: Displays "Offline" to peers.
 * 2. [LAST_SEEN_RECENTLY]: Displays "Last seen recently" to peers.
 * 3. [TAKING_A_BREAK]: Displays "[DisplayedPeerName] is taking a break — back soon".
 */
enum class OfflineStatusMode(val wireValue: Int, val label: String) {
    OFFLINE(0, "Show Offline"),
    LAST_SEEN_RECENTLY(1, "Show Last Seen Recently"),
    TAKING_A_BREAK(2, "Taking a Break");

    /**
     * Formats the displayed status string with the receiver's resolved peer contact name.
     */
    fun formatStatus(displayedPeerName: String): String = when (this) {
        OFFLINE -> "Offline"
        LAST_SEEN_RECENTLY -> "Last seen recently"
        TAKING_A_BREAK -> {
            val safeName = displayedPeerName.trim().ifEmpty { "User" }
            "$safeName is taking a break — back soon"
        }
    }

    companion object {
        fun fromWireValue(value: Int): OfflineStatusMode =
            entries.firstOrNull { it.wireValue == value } ?: OFFLINE

        fun fromName(name: String?): OfflineStatusMode {
            if (name == null) return OFFLINE
            if (name.equals("SHOW_OFFLINE", ignoreCase = true)) return OFFLINE
            return entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: OFFLINE
        }
    }
}
