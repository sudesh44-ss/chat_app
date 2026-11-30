package com.nexa.app.data.repository

import com.nexa.app.data.local.dao.ActivityNotificationDao
import com.nexa.app.data.local.entity.ActivityActionState
import com.nexa.app.data.local.entity.ActivityCategory
import com.nexa.app.data.local.entity.ActivityNotificationEntity
import com.nexa.app.data.local.entity.ActivitySubType
import com.nexa.app.domain.repository.ActivityNotificationRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.util.UUID

class ActivityNotificationRepositoryImpl(
    private val dao: ActivityNotificationDao,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : ActivityNotificationRepository {

    override fun getAllNotifications(): Flow<List<ActivityNotificationEntity>> {
        return dao.getAllNotifications()
    }

    override fun getNotificationsByCategory(category: ActivityCategory): Flow<List<ActivityNotificationEntity>> {
        return dao.getNotificationsByCategory(category)
    }

    override fun getUnreadCount(): Flow<Int> {
        return dao.getUnreadCount()
    }

    override fun getUnreadCountByCategory(category: ActivityCategory): Flow<Int> {
        return dao.getUnreadCountByCategory(category)
    }

    override suspend fun postNotification(notification: ActivityNotificationEntity): Long = withContext(ioDispatcher) {
        dao.insertNotification(notification)
    }

    override suspend fun markAsRead(id: String) = withContext(ioDispatcher) {
        dao.markAsRead(id)
        Unit
    }

    override suspend fun markAllAsRead() = withContext(ioDispatcher) {
        dao.markAllAsRead()
        Unit
    }

    override suspend fun updateActionState(id: String, state: ActivityActionState) = withContext(ioDispatcher) {
        dao.updateActionState(id, state)
        Unit
    }

    override suspend fun clearReadHistory(): Int = withContext(ioDispatcher) {
        dao.clearReadHistory()
    }

    override suspend fun deleteNotification(id: String) = withContext(ioDispatcher) {
        dao.deleteNotification(id)
        Unit
    }

    override suspend fun recordGhostScreenshotAlert(
        peerNxId: String,
        peerName: String,
        isGhost: Boolean
    ): ActivityNotificationEntity = withContext(ioDispatcher) {
        val title = if (isGhost) "📸 Ghost Screenshot Detected" else "📸 Screenshot Detected"
        val body = if (isGhost) {
            "$peerName took a screenshot in Ghost Mode"
        } else {
            "$peerName took a screenshot in chat"
        }

        val entity = ActivityNotificationEntity(
            id = "ghost_ss_${UUID.randomUUID()}",
            category = ActivityCategory.PRIVACY_GHOST,
            subType = if (isGhost) ActivitySubType.GHOST_SCREENSHOT else ActivitySubType.NORMAL_SCREENSHOT,
            peerNxId = peerNxId,
            title = title,
            body = body,
            metadataJson = """{"is_ghost":$isGhost,"peer_name":"$peerName"}""",
            isRead = false,
            actionState = ActivityActionState.NONE,
            createdAt = System.currentTimeMillis()
        )
        dao.insertNotification(entity)
        entity
    }

    override suspend fun recordGroupAlert(
        groupId: String,
        groupTitle: String,
        adminName: String,
        alertText: String,
        subType: ActivitySubType
    ): ActivityNotificationEntity = withContext(ioDispatcher) {
        val title = when (subType) {
            ActivitySubType.GROUP_INVITE -> "Group Invite: $groupTitle"
            ActivitySubType.GROUP_ADDED -> "Added to $groupTitle"
            ActivitySubType.ADMIN_UPDATE -> "Admin Update: $groupTitle"
            else -> "Group Activity: $groupTitle"
        }

        val entity = ActivityNotificationEntity(
            id = "group_${UUID.randomUUID()}",
            category = ActivityCategory.GROUPS,
            subType = subType,
            groupId = groupId,
            title = title,
            body = alertText,
            metadataJson = """{"group_title":"$groupTitle","admin_name":"$adminName"}""",
            isRead = false,
            actionState = ActivityActionState.NONE,
            createdAt = System.currentTimeMillis()
        )
        dao.insertNotification(entity)
        entity
    }

    override suspend fun recordFileSecurityAlert(
        fileName: String,
        peerNxId: String?,
        peerName: String?,
        alertText: String,
        isThreat: Boolean
    ): ActivityNotificationEntity = withContext(ioDispatcher) {
        val title = if (isThreat) "🛡️ Zero-Trust Security Alert" else "📁 Incoming File Transfer"
        val entity = ActivityNotificationEntity(
            id = "file_sec_${UUID.randomUUID()}",
            category = ActivityCategory.FILES_SECURITY,
            subType = if (isThreat) ActivitySubType.SECURITY_WARNING else ActivitySubType.FILE_TRANSFER,
            peerNxId = peerNxId,
            title = title,
            body = alertText,
            metadataJson = """{"file_name":"$fileName","is_threat":$isThreat}""",
            isRead = false,
            actionState = if (isThreat) ActivityActionState.NONE else ActivityActionState.PENDING,
            createdAt = System.currentTimeMillis()
        )
        dao.insertNotification(entity)
        entity
    }

    override suspend fun recordMissedCallAlert(
        peerNxId: String,
        peerName: String?,
        isVideo: Boolean,
        timestamp: Long
    ): ActivityNotificationEntity = withContext(ioDispatcher) {
        val name = peerName ?: peerNxId.take(8)
        val title = if (isVideo) "📹 Missed Video Call" else "📞 Missed Voice Call"
        val body = "Missed call from $name"

        val entity = ActivityNotificationEntity(
            id = "call_missed_${UUID.randomUUID()}",
            category = ActivityCategory.CALLS,
            subType = ActivitySubType.MISSED_CALL,
            peerNxId = peerNxId,
            title = title,
            body = body,
            metadataJson = """{"is_video":$isVideo,"peer_name":"$name"}""",
            isRead = false,
            actionState = ActivityActionState.NONE,
            createdAt = timestamp
        )
        dao.insertNotification(entity)
        entity
    }
}
