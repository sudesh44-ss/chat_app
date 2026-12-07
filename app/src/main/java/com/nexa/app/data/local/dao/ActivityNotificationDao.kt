package com.nexa.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.nexa.app.data.local.entity.ActivityActionState
import com.nexa.app.data.local.entity.ActivityCategory
import com.nexa.app.data.local.entity.ActivityNotificationEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ActivityNotificationDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertNotification(notification: ActivityNotificationEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertNotifications(notifications: List<ActivityNotificationEntity>): List<Long>

    @Query("SELECT * FROM activity_notifications ORDER BY created_at DESC")
    fun getAllNotifications(): Flow<List<ActivityNotificationEntity>>

    @Query("SELECT * FROM activity_notifications WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ActivityNotificationEntity?

    @Query("SELECT * FROM activity_notifications WHERE category = :category ORDER BY created_at DESC")
    fun getNotificationsByCategory(category: ActivityCategory): Flow<List<ActivityNotificationEntity>>

    @Query("SELECT COUNT(*) FROM activity_notifications WHERE is_read = 0")
    fun getUnreadCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM activity_notifications WHERE category = :category AND is_read = 0")
    fun getUnreadCountByCategory(category: ActivityCategory): Flow<Int>

    @Query("UPDATE activity_notifications SET is_read = 1 WHERE id = :id")
    suspend fun markAsRead(id: String): Int

    @Query("UPDATE activity_notifications SET is_read = 1 WHERE is_read = 0")
    suspend fun markAllAsRead(): Int

    @Query("UPDATE activity_notifications SET action_state = :state, is_read = 1 WHERE id = :id")
    suspend fun updateActionState(id: String, state: ActivityActionState): Int

    @Query("DELETE FROM activity_notifications WHERE id = :id")
    suspend fun deleteNotification(id: String): Int

    @Query("SELECT * FROM activity_notifications WHERE group_id = :groupId ORDER BY created_at DESC LIMIT 5")
    suspend fun getNotificationsForGroup(groupId: String): List<ActivityNotificationEntity>

    @Query("DELETE FROM activity_notifications WHERE is_read = 1 AND action_state != 'PENDING'")
    suspend fun clearReadHistory(): Int

    @Query("DELETE FROM activity_notifications")
    suspend fun clearAll(): Int
}
