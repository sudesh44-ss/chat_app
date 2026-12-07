package com.nexa.app.core.notification

/**
 * Scenario 16 — group mute must silence ordinary chatter but never swallow a direct @mention.
 *
 * Pure and unit-testable so the rule cannot drift between the dispatcher and any future caller.
 */
object GroupNotificationPolicy {

    fun shouldNotify(
        groupsEnabled: Boolean,
        isMuted: Boolean,
        mentionsOnly: Boolean,
        isMention: Boolean
    ): Boolean {
        if (!groupsEnabled) return false
        // A muted group is fully silent except for a direct mention / reply (gentle alert).
        if (isMuted) return isMention
        if (mentionsOnly) return isMention
        return true
    }

    /** Muted-but-mentioned alerts are low priority so they never buzz like a normal message. */
    fun isGentle(isMuted: Boolean): Boolean = isMuted
}
