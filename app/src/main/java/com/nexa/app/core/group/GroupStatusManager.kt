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
    val cekHex: String? = null,
    val downloadUrl: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val expiresAt: Long = createdAt + (24 * 3600 * 1000L) // 24-hour automatic expiry
) {
    val isExpired: Boolean
        get() = System.currentTimeMillis() > expiresAt
}

/**
 * Manages 24-Hour Group Status updates (Admin-Only OR Everyone when permitted by Admin)
 * encrypted for group members with automatic 24h expiry & instant revoke.
 */
class GroupStatusManager {

    private val announcements = ConcurrentHashMap<String, MutableList<GroupStatusAnnouncement>>()
    private val groupPermissions = ConcurrentHashMap<String, Boolean>() // groupId -> allowEveryonePost

    fun setEveryoneCanPostGroupStatus(groupId: String, allowEveryone: Boolean) {
        groupPermissions[groupId] = allowEveryone
    }

    fun canEveryonePostGroupStatus(groupId: String): Boolean = groupPermissions[groupId] == true

    /**
     * Publishes a 24-hour group status update. Enforces admin-only rule unless admin enabled Everyone.
     */
    fun postGroupStatus(
        groupId: String,
        groupName: String,
        senderNxId: String,
        senderName: String,
        senderRole: String,
        text: String?,
        mediaUri: String? = null,
        statusType: String = "TEXT",
        allowMembersOverride: Boolean? = null,
        cekHex: String? = null,
        downloadUrl: String? = null
    ): Result<GroupStatusAnnouncement> {
        val everyoneAllowed = allowMembersOverride ?: (groupPermissions[groupId] == true)
        if (!everyoneAllowed && senderRole != GroupConfig.ROLE_ADMIN) {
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
            cekHex = cekHex,
            downloadUrl = downloadUrl,
            createdAt = now,
            expiresAt = now + (24 * 3600 * 1000L)
        )

        announcements.computeIfAbsent(groupId) { mutableListOf() }.add(announcement)
        return Result.success(announcement)
    }

    fun revokeGroupStatus(groupId: String, statusId: String, actorNxId: String, isAdmin: Boolean): Boolean {
        val list = announcements[groupId] ?: return false
        val target = list.firstOrNull { it.id == statusId } ?: return false
        if (!isAdmin && target.senderNxId != actorNxId) return false
        return list.removeAll { it.id == statusId }
    }

    fun purgeExpired(nowMs: Long = System.currentTimeMillis()): Int {
        var removed = 0
        for ((_, list) in announcements) {
            val before = list.size
            list.removeAll { it.expiresAt <= nowMs }
            removed += (before - list.size)
        }
        return removed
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
