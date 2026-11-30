package com.nexa.app.core.status

import com.nexa.app.domain.model.StatusItem
import com.nexa.app.domain.model.UserStatusGroup
import com.nexa.app.domain.repository.StatusRepository

/**
 * Single source of truth for 24-hour status availability and expiration lifecycle.
 * Ensures strict real-time consistency across the Status Feed, Chat List "View Status",
 * and View Contact / Peer Profile "See Status".
 */
object StatusAvailabilityResolver {

    const val STATUS_LIFESPAN_MS: Long = 24 * 60 * 60 * 1000L

    /**
     * Determines whether a status is active based on the strict 24-hour lifespan window:
     * createdAt <= now && expiresAt > now
     * If expiresAt is 0, defaults to createdAt + 24 hours.
     */
    fun isStatusActive(
        createdAt: Long,
        expiresAt: Long,
        now: Long = System.currentTimeMillis()
    ): Boolean {
        if (createdAt <= 0L) return false
        val effectiveExpiresAt = if (expiresAt > 0L) expiresAt else (createdAt + STATUS_LIFESPAN_MS)
        return createdAt <= now && effectiveExpiresAt > now
    }

    /**
     * Determines whether a [StatusItem] is active based on [now].
     */
    fun isStatusActive(status: StatusItem, now: Long = System.currentTimeMillis()): Boolean {
        return isStatusActive(status.createdAt, status.expiresAt, now)
    }

    /**
     * Filters a collection of [StatusItem] records, keeping only those active at [now].
     */
    fun filterActiveStatuses(
        statuses: List<StatusItem>,
        now: Long = System.currentTimeMillis()
    ): List<StatusItem> {
        return statuses.filter { isStatusActive(it, now) }
    }

    /**
     * Returns true if there is at least one active status in the given list.
     */
    fun hasActiveStatus(
        statuses: List<StatusItem>?,
        now: Long = System.currentTimeMillis()
    ): Boolean {
        if (statuses.isNullOrEmpty()) return false
        return statuses.any { isStatusActive(it, now) }
    }

    /**
     * Returns true if the [UserStatusGroup] has at least one active status at [now].
     */
    fun hasActiveStatus(
        group: UserStatusGroup?,
        now: Long = System.currentTimeMillis()
    ): Boolean {
        if (group == null) return false
        return hasActiveStatus(group.statuses, now)
    }

    /**
     * Queries the [statusRepository] for [userNxId] and checks if they have an active status at [now].
     */
    suspend fun hasActiveStatus(
        statusRepository: StatusRepository,
        userNxId: String,
        now: Long = System.currentTimeMillis()
    ): Boolean {
        val group = statusRepository.getStatusGroup(userNxId) ?: return false
        return hasActiveStatus(group, now)
    }
}
