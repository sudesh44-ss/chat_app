package com.nexa.app.core.group

import com.nexa.app.domain.model.StatusItem
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class GroupStatusAnnouncement(
    val id: String = UUID.randomUUID().toString(),
    val groupId: String,
    val groupName: String,
    val senderNxId: String,
    val senderName: String,
    val text: String?,
    val mediaUri: String? = null,
    val statusType: String = "TEXT",
    val createdAt: Long = System.currentTimeMillis(),
    val expiresAt: Long = createdAt + (24 * 3600 * 1000L) // 24-hour automatic expiry
) {
    val isExpired: Boolean
        get() = System.currentTimeMillis() > expiresAt
}

/**
 * Manages Admin-Only Group Status Announcements with automatic 24-hour expiry.
 * Strictly checks that sender is an ADMIN before publishing group status updates.
 */
class GroupStatusManager {

    private val announcements = ConcurrentHashMap<String, MutableList<GroupStatusAnnouncement>>()

    /**
     * Publishes a group announcement. Only group Admins are allowed to post.
     */
    fun postGroupStatus(
        groupId: String,
        groupName: String,
        senderNxId: String,
        senderName: String,
        senderRole: String,
        text: String?,
        mediaUri: String? = null,
        statusType: String = "TEXT"
    ): Result<GroupStatusAnnouncement> {
        if (senderRole != GroupConfig.ROLE_ADMIN) {
            return Result.failure(IllegalAccessException("Only group admins can post group status announcements."))
        }

        val now = System.currentTimeMillis()
        val announcement = GroupStatusAnnouncement(
            id = UUID.randomUUID().toString(),
            groupId = groupId,
            groupName = groupName,
            senderNxId = senderNxId,
            senderName = senderName,
            text = text,
            mediaUri = mediaUri,
            statusType = statusType,
            createdAt = now,
            expiresAt = now + (24 * 3600 * 1000L)
        )

        announcements.computeIfAbsent(groupId) { mutableListOf() }.add(announcement)
        return Result.success(announcement)
    }

    /**
     * Returns active, unexpired group announcements for a given group.
     */
    fun getActiveGroupAnnouncements(groupId: String): List<GroupStatusAnnouncement> {
        val list = announcements[groupId] ?: return emptyList()
        val now = System.currentTimeMillis()
        // Prune expired
        list.removeAll { it.expiresAt <= now }
        return list.toList()
    }

    /**
     * Returns all active group announcements across groups user is a member of.
     */
    fun getAllActiveAnnouncements(userGroupIds: Set<String>): List<GroupStatusAnnouncement> {
        val now = System.currentTimeMillis()
        val result = mutableListOf<GroupStatusAnnouncement>()
        for (gid in userGroupIds) {
            val list = announcements[gid] ?: continue
            list.removeAll { it.expiresAt <= now }
            result.addAll(list)
        }
        return result.sortedByDescending { it.createdAt }
    }

    companion object {
        @Volatile
        private var instance: GroupStatusManager? = null

        fun getInstance(): GroupStatusManager {
            return instance ?: synchronized(this) {
                instance ?: GroupStatusManager().also { instance = it }
            }
        }
    }
}
