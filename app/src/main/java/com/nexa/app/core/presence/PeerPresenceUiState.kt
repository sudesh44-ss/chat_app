package com.nexa.app.core.presence

/**
 * Unified single source of truth for peer presence across 4 surfaces:
 * 1. Chat List (NexaConversationItem)
 * 2. Active Chat Header (NexaChatHeader)
 * 3. Quick Profile Popover (QuickContactAvatarPopover)
 * 4. Peer Profile Screen (ContactProfileHeader / ContactActiveStatus)
 */
data class PeerPresenceUiState(
    val isOnline: Boolean = false,
    val isTyping: Boolean = false,
    val statusText: String = "Offline",
    val isGreenDotVisible: Boolean = false,
    val isDotBlinking: Boolean = isGreenDotVisible && isTyping
) {
    // Backward compatibility property for existing call sites
    val showGreenDot: Boolean
        get() = isGreenDotVisible

    constructor(
        isOnline: Boolean = false,
        isTyping: Boolean = false,
        statusText: String = "Offline",
        showGreenDot: Boolean = false
    ) : this(
        isOnline = isOnline,
        isTyping = isTyping,
        statusText = statusText,
        isGreenDotVisible = showGreenDot,
        isDotBlinking = showGreenDot && isTyping
    )

    companion object {
        val OFFLINE = PeerPresenceUiState(
            isOnline = false,
            isTyping = false,
            statusText = "Offline",
            isGreenDotVisible = false,
            isDotBlinking = false
        )

        val ONLINE = PeerPresenceUiState(
            isOnline = true,
            isTyping = false,
            statusText = "Online",
            isGreenDotVisible = true,
            isDotBlinking = false
        )

        val TYPING_ONLINE = PeerPresenceUiState(
            isOnline = true,
            isTyping = true,
            statusText = "typing...",
            isGreenDotVisible = true,
            isDotBlinking = true
        )

        val TYPING_HIDDEN = PeerPresenceUiState(
            isOnline = false,
            isTyping = true,
            statusText = "typing...",
            isGreenDotVisible = false,
            isDotBlinking = false
        )

        val TYPING = TYPING_ONLINE
    }
}
