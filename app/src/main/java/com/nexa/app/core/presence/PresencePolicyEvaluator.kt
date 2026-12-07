package com.nexa.app.core.presence

import com.nexa.app.data.local.preferences.OnlinePrivacyMode

/**
 * Presence policy evaluation engine for NEXA.
 *
 * Governs:
 * 1. Granular online status audience rules (Everyone / My contacts / Nobody / Only selected people).
 * 2. Decoupled "typing..." override (always shown during typing, independent of online privacy).
 * 3. Avatar green dot (🟢) strictly controlled by 2-condition gate:
 *    actualOnline == true AND peer's online privacy allows viewer.
 * 4. Breathing/blinking pulse animation state for green dot during typing.
 * 5. Receiver-saved contact name interpolation for TAKING_A_BREAK offline status.
 */
object PresencePolicyEvaluator {

    /**
     * Resolves receiver-saved contact name with 4-tier fallback:
     * 1. Receiver-saved local device contact name (e.g. "My Buddhu Friend ❤️")
     * 2. User-assigned NEXA custom nickname
     * 3. Peer's original registered profile display name
     * 4. Peer's NEXA ID fallback
     */
    fun resolveEffectivePeerName(
        receiverSavedContactName: String?,
        customNickname: String?,
        registeredDisplayName: String?,
        peerNxId: String
    ): String {
        return receiverSavedContactName?.trim()?.takeIf { it.isNotEmpty() }
            ?: customNickname?.trim()?.takeIf { it.isNotEmpty() }
            ?: registeredDisplayName?.trim()?.takeIf { it.isNotEmpty() }
            ?: peerNxId.trim().ifEmpty { "User" }
    }

    /**
     * Formats offline status with receiver-saved contact name interpolation.
     */
    fun interpolateOfflineStatus(
        mode: OfflineStatusMode,
        receiverSavedContactName: String?,
        customNickname: String?,
        registeredDisplayName: String?,
        peerNxId: String
    ): String {
        val effectiveName = resolveEffectivePeerName(
            receiverSavedContactName = receiverSavedContactName,
            customNickname = customNickname,
            registeredDisplayName = registeredDisplayName,
            peerNxId = peerNxId
        )
        return mode.formatStatus(effectiveName)
    }

    /**
     * Evaluates whether a viewer is permitted to see the user's online state.
     * Enforces Zero Server Knowledge: evaluated locally on client before dispatching pulses.
     *
     * Rules:
     * - showOnlineStatus must be true.
     * - EVERYONE: all viewers permitted.
     * - MY_CONTACTS: permitted only if viewer is saved in local contacts.
     * - NOBODY: no viewer permitted (always false).
     * - SELECTED_PEOPLE: permitted only if viewerNxId is in selectedAllowedNxIds.
     */
    fun canViewerSeeOnlineStatus(
        showOnlineStatus: Boolean,
        mode: OnlinePrivacyMode,
        viewerNxId: String,
        isViewerInContacts: Boolean,
        selectedAllowedNxIds: Set<String>
    ): Boolean {
        if (!showOnlineStatus) return false
        return when (mode) {
            OnlinePrivacyMode.EVERYONE -> true
            OnlinePrivacyMode.MY_CONTACTS -> isViewerInContacts
            OnlinePrivacyMode.NOBODY -> false
            OnlinePrivacyMode.SELECTED_PEOPLE -> selectedAllowedNxIds.contains(viewerNxId)
        }
    }

    fun formatLastSeen(lastSeenEpochMs: Long, nowMs: Long = System.currentTimeMillis()): String {
        if (lastSeenEpochMs <= 0L) return "Offline"
        val calNow = java.util.Calendar.getInstance().apply { timeInMillis = nowMs }
        val calSeen = java.util.Calendar.getInstance().apply { timeInMillis = lastSeenEpochMs }
        val timeFmt = java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault())
            .format(java.util.Date(lastSeenEpochMs))
        val sameYear = calNow.get(java.util.Calendar.YEAR) == calSeen.get(java.util.Calendar.YEAR)
        val dayDiff = calNow.get(java.util.Calendar.DAY_OF_YEAR) - calSeen.get(java.util.Calendar.DAY_OF_YEAR)
        return when {
            sameYear && dayDiff == 0 -> "Last seen today at $timeFmt"
            sameYear && dayDiff == 1 -> "Last seen yesterday at $timeFmt"
            else -> {
                val dateFmt = java.text.SimpleDateFormat("MMM d", java.util.Locale.getDefault())
                    .format(java.util.Date(lastSeenEpochMs))
                "Last seen $dateFmt at $timeFmt"
            }
        }
    }

    /**
     * Resolves unified [PeerPresenceUiState] for Chat List, Chat Header, and Profile Screen.
     *
     * Critical Rules:
     * - "typing..." subtitle is ALWAYS displayed whenever isPeerTyping == true,
     *   regardless of canViewOnline / privacy rules.
     * - Green Dot (isGreenDotVisible) is strictly gated by effectiveOnline (isPeerOnline && canViewOnline).
     *   If effectiveOnline is true and isPeerTyping is true, isDotBlinking is true.
     *   If canViewOnline is false, isGreenDotVisible is false even while typing.
     */
    fun resolvePresenceDisplay(
        isPeerOnline: Boolean,
        isPeerTyping: Boolean,
        canViewOnline: Boolean = true,
        offlineMode: OfflineStatusMode = OfflineStatusMode.OFFLINE,
        peerDisplayName: String,
        isNearbyMesh: Boolean = false,
        isEncryptedSms: Boolean = false,
        lastSeenTimestamp: Long = 0L,
        canViewLastSeen: Boolean = canViewOnline
    ): PeerPresenceUiState {
        val hasConnectivity = isPeerOnline || isPeerTyping
        val effectiveOnline = hasConnectivity && canViewOnline

        // 1. WhatsApp-Style "typing..." Override
        // Decoupled from online privacy: "typing..." is always displayed when typing!
        // But green dot visibility strictly follows effectiveOnline!
        if (isPeerTyping) {
            return PeerPresenceUiState(
                isOnline = effectiveOnline,
                isTyping = true,
                statusText = "typing...",
                isGreenDotVisible = effectiveOnline,
                isDotBlinking = effectiveOnline
            )
        }

        // 2. Transport Overrides (Nearby Mesh / Encrypted SMS)
        if (isNearbyMesh) {
            return PeerPresenceUiState(
                isOnline = effectiveOnline,
                isTyping = false,
                statusText = "Nearby Mesh",
                isGreenDotVisible = effectiveOnline,
                isDotBlinking = false
            )
        }
        if (isEncryptedSms) {
            return PeerPresenceUiState(
                isOnline = effectiveOnline,
                isTyping = false,
                statusText = "Encrypted SMS",
                isGreenDotVisible = effectiveOnline,
                isDotBlinking = false
            )
        }

        // 3. Online State
        if (effectiveOnline) {
            return PeerPresenceUiState(
                isOnline = true,
                isTyping = false,
                statusText = "Online",
                isGreenDotVisible = true,
                isDotBlinking = false
            )
        }

        // 4. Offline Display Resolution
        val offlineText = when {
            canViewLastSeen && lastSeenTimestamp > 0L && offlineMode != OfflineStatusMode.TAKING_A_BREAK ->
                formatLastSeen(lastSeenTimestamp)
            canViewOnline -> offlineMode.formatStatus(peerDisplayName)
            else -> "Offline"
        }

        return PeerPresenceUiState(
            isOnline = false,
            isTyping = false,
            statusText = offlineText,
            isGreenDotVisible = false,
            isDotBlinking = false
        )
    }

    /**
     * Comprehensive end-to-end evaluation taking raw connectivity + privacy policy.
     */
    fun evaluatePeerPresence(
        actualOnline: Boolean,
        isTyping: Boolean,
        showOnlineStatus: Boolean,
        onlinePrivacyMode: OnlinePrivacyMode,
        viewerNxId: String,
        isViewerInContacts: Boolean,
        selectedAllowedNxIds: Set<String>,
        offlineMode: OfflineStatusMode = OfflineStatusMode.OFFLINE,
        peerDisplayName: String,
        isNearbyMesh: Boolean = false,
        isEncryptedSms: Boolean = false,
        lastSeenTimestamp: Long = 0L,
        viewerReciprocityAllows: Boolean = true
    ): PeerPresenceUiState {
        val canView = viewerReciprocityAllows && canViewerSeeOnlineStatus(
            showOnlineStatus = showOnlineStatus,
            mode = onlinePrivacyMode,
            viewerNxId = viewerNxId,
            isViewerInContacts = isViewerInContacts,
            selectedAllowedNxIds = selectedAllowedNxIds
        )
        return resolvePresenceDisplay(
            isPeerOnline = actualOnline,
            isPeerTyping = isTyping,
            canViewOnline = canView,
            offlineMode = offlineMode,
            peerDisplayName = peerDisplayName,
            isNearbyMesh = isNearbyMesh,
            isEncryptedSms = isEncryptedSms,
            lastSeenTimestamp = lastSeenTimestamp,
            canViewLastSeen = canView
        )
    }
}
