package dev.dogetime.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface WatchLogDao {
    @Query("SELECT * FROM watch_log ORDER BY finishedAt DESC")
    fun observeAll(): Flow<List<WatchLogEntity>>
}

@Dao
interface ActivityDayDao {
    /** Adds [day] unless it's already there; -1 when it was. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(day: ActivityDayEntity): Long

    @Query("SELECT day FROM activity_days ORDER BY day")
    fun observeDays(): Flow<List<String>>

    @Query("SELECT day FROM activity_days WHERE pending = 1 ORDER BY day")
    suspend fun pending(): List<String>

    @Query("SELECT EXISTS(SELECT 1 FROM activity_days WHERE pending = 1)")
    suspend fun hasPending(): Boolean

    @Query("UPDATE activity_days SET pending = 0 WHERE day IN (:days)")
    suspend fun markSent(days: List<String>)

    /** Another account signed in: it gets every day this device has. */
    @Query("UPDATE activity_days SET pending = 1")
    suspend fun markAllPending()
}
