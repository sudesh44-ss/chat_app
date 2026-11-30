package com.nexa.app.domain.repository

import com.nexa.app.data.local.entity.ActivityActionState
import com.nexa.app.data.local.entity.ActivityCategory
import com.nexa.app.data.local.entity.ActivityNotificationEntity
import com.nexa.app.data.local.entity.ActivitySubType
import kotlinx.coroutines.flow.Flow

interface ActivityNotificationRepository {
    fun getAllNotifications(): Flow<List<ActivityNotificationEntity>>
    fun getNotificationsByCategory(category: ActivityCategory): Flow<List<ActivityNotificationEntity>>
    fun getUnreadCount(): Flow<Int>
    fun getUnreadCountByCategory(category: ActivityCategory): Flow<Int>
    suspend fun postNotification(notification: ActivityNotificationEntity): Long
    suspend fun markAsRead(id: String)
    suspend fun markAllAsRead()
    suspend fun updateActionState(id: String, state: ActivityActionState)
    suspend fun clearReadHistory(): Int
    suspend fun deleteNotification(id: String)

    suspend fun recordGhostScreenshotAlert(peerNxId: String, peerName: String, isGhost: Boolean): ActivityNotificationEntity
    suspend fun recordGroupAlert(groupId: String, groupTitle: String, adminName: String, alertText: String, subType: ActivitySubType): ActivityNotificationEntity
    suspend fun recordFileSecurityAlert(fileName: String, peerNxId: String?, peerName: String?, alertText: String, isThreat: Boolean): ActivityNotificationEntity
    suspend fun recordMissedCallAlert(peerNxId: String, peerName: String?, isVideo: Boolean, timestamp: Long): ActivityNotificationEntity
}
