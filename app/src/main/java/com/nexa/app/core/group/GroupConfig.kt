package com.nexa.app.core.group

/**
 * Central configuration constants for NEXA Group Messaging Architecture.
 * Ensures the member ceiling and role constants are defined centrally without hardcoding.
 */
object GroupConfig {
    /**
     * Configurable member ceiling for NEXA groups.
     * Never hardcoded in SQL queries or UI layouts to allow effortless scaling.
     */
    const val MAX_GROUP_MEMBERS = 256

    const val ROLE_ADMIN = "ADMIN"
    const val ROLE_MEMBER = "MEMBER"

    const val PERMISSION_EVERYONE = "EVERYONE"
    const val PERMISSION_ADMINS_ONLY = "ADMINS_ONLY"

    /** Admin-controlled pre-join history visibility for members who join later. */
    const val HISTORY_TEXT_ONLY = "TEXT_ONLY"
    const val HISTORY_HIDDEN = "HIDDEN"

    const val CHAT_TYPE_DIRECT = "DIRECT"
    const val CHAT_TYPE_GROUP = "GROUP"

    const val STATE_ACTIVE = "ACTIVE"
    const val STATE_LEFT = "LEFT"
    const val STATE_REMOVED = "REMOVED"
}
