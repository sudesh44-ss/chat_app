package com.nexa.app

import com.nexa.app.core.notification.GroupNotificationPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Scenario 16 — a muted group stays silent for chatter but a direct mention still reaches the user. */
class GroupAdvancedEdgeCasesTests {

    @Test
    fun mutedGroup_silencesChatterButNotMentions() {
        assertFalse(
            GroupNotificationPolicy.shouldNotify(
                groupsEnabled = true, isMuted = true, mentionsOnly = false, isMention = false
            )
        )
        assertTrue(
            "a direct @mention must override the group mute",
            GroupNotificationPolicy.shouldNotify(
                groupsEnabled = true, isMuted = true, mentionsOnly = false, isMention = true
            )
        )
    }

    @Test
    fun unmutedGroup_respectsMentionsOnlySetting() {
        assertTrue(
            GroupNotificationPolicy.shouldNotify(
                groupsEnabled = true, isMuted = false, mentionsOnly = false, isMention = false
            )
        )
        assertFalse(
            GroupNotificationPolicy.shouldNotify(
                groupsEnabled = true, isMuted = false, mentionsOnly = true, isMention = false
            )
        )
        assertTrue(
            GroupNotificationPolicy.shouldNotify(
                groupsEnabled = true, isMuted = false, mentionsOnly = true, isMention = true
            )
        )
    }

    @Test
    fun disabledGroupNotifications_neverNotify() {
        assertFalse(
            GroupNotificationPolicy.shouldNotify(
                groupsEnabled = false, isMuted = false, mentionsOnly = false, isMention = true
            )
        )
    }

    @Test
    fun mutedMentionIsMarkedGentle() {
        assertTrue(GroupNotificationPolicy.isGentle(isMuted = true))
        assertFalse(GroupNotificationPolicy.isGentle(isMuted = false))
    }
}
