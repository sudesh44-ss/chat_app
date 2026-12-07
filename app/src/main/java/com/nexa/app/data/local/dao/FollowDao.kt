package com.nexa.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.nexa.app.data.local.entity.UserFollowEntity
import com.nexa.app.data.local.entity.UserFollowStatsEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface FollowDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFollow(edge: UserFollowEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFollows(edges: List<UserFollowEntity>): List<Long>

    @Query("DELETE FROM user_follows WHERE follower_nx_id = :followerNxId AND following_nx_id = :followingNxId")
    suspend fun deleteFollow(followerNxId: String, followingNxId: String): Int

    @Query("DELETE FROM user_follows WHERE following_nx_id = :targetNxId AND status = 'ACTIVE'")
    suspend fun clearActiveFollowersFor(targetNxId: String): Int

    @Query("DELETE FROM user_follows WHERE follower_nx_id = :userNxId AND status = 'ACTIVE'")
    suspend fun clearActiveFollowingFor(userNxId: String): Int

    @Query("SELECT * FROM user_follows WHERE follower_nx_id = :followerNxId AND following_nx_id = :followingNxId LIMIT 1")
    suspend fun getFollowEdge(followerNxId: String, followingNxId: String): UserFollowEntity?

    @Query("SELECT * FROM user_follows WHERE follower_nx_id = :followerNxId AND following_nx_id = :followingNxId LIMIT 1")
    fun observeFollowEdge(followerNxId: String, followingNxId: String): Flow<UserFollowEntity?>

    @Query("SELECT following_nx_id FROM user_follows WHERE follower_nx_id = :myNxId AND status = 'ACTIVE'")
    fun observeActiveFollowingIds(myNxId: String): Flow<List<String>>

    @Query("SELECT following_nx_id FROM user_follows WHERE follower_nx_id = :myNxId AND status = 'ACTIVE'")
    suspend fun getActiveFollowingIds(myNxId: String): List<String>

    @Query("SELECT follower_nx_id FROM user_follows WHERE following_nx_id = :myNxId AND status = 'ACTIVE'")
    fun observeActiveFollowerIds(myNxId: String): Flow<List<String>>

    @Query("SELECT * FROM user_follows WHERE following_nx_id = :targetNxId AND status = 'ACTIVE' ORDER BY created_at DESC")
    fun observeFollowersFor(targetNxId: String): Flow<List<UserFollowEntity>>

    @Query("SELECT * FROM user_follows WHERE follower_nx_id = :targetNxId AND status = 'ACTIVE' ORDER BY created_at DESC")
    fun observeFollowingFor(targetNxId: String): Flow<List<UserFollowEntity>>

    @Query("SELECT * FROM user_follows WHERE following_nx_id = :myNxId AND status = 'PENDING_APPROVAL' ORDER BY created_at DESC")
    fun observePendingFollowRequestsFor(myNxId: String): Flow<List<UserFollowEntity>>

    @Query("SELECT COUNT(*) FROM user_follows WHERE following_nx_id = :targetNxId AND status = 'ACTIVE'")
    fun observeFollowersCount(targetNxId: String): Flow<Int>

    @Query("SELECT COUNT(*) FROM user_follows WHERE follower_nx_id = :targetNxId AND status = 'ACTIVE'")
    fun observeFollowingCount(targetNxId: String): Flow<Int>

    @Query("SELECT COUNT(*) FROM user_follows WHERE following_nx_id = :targetNxId AND status = 'ACTIVE'")
    suspend fun getFollowersCount(targetNxId: String): Int

    @Query("SELECT COUNT(*) FROM user_follows WHERE follower_nx_id = :targetNxId AND status = 'ACTIVE'")
    suspend fun getFollowingCount(targetNxId: String): Int

    @Query(
        "SELECT EXISTS(SELECT 1 FROM user_follows WHERE follower_nx_id = :userA AND following_nx_id = :userB AND status = 'ACTIVE') " +
            "AND EXISTS(SELECT 1 FROM user_follows WHERE follower_nx_id = :userB AND following_nx_id = :userA AND status = 'ACTIVE')"
    )
    suspend fun isMutualFollow(userA: String, userB: String): Boolean

    @Query(
        "SELECT EXISTS(SELECT 1 FROM user_follows WHERE follower_nx_id = :userA AND following_nx_id = :userB AND status = 'ACTIVE') " +
            "AND EXISTS(SELECT 1 FROM user_follows WHERE follower_nx_id = :userB AND following_nx_id = :userA AND status = 'ACTIVE')"
    )
    fun observeIsMutualFollow(userA: String, userB: String): Flow<Boolean>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStats(stats: UserFollowStatsEntity): Long

    @Query("SELECT * FROM user_follow_stats WHERE nx_id = :nxId LIMIT 1")
    suspend fun getStats(nxId: String): UserFollowStatsEntity?

    @Query("SELECT * FROM user_follow_stats WHERE nx_id = :nxId LIMIT 1")
    fun observeStats(nxId: String): Flow<UserFollowStatsEntity?>
}
