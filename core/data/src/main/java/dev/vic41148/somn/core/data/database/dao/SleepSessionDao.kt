package dev.vic41148.somn.core.data.database.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import dev.vic41148.somn.core.data.database.entity.SleepSessionEntity
import dev.vic41148.somn.core.domain.model.SessionRange
import kotlinx.coroutines.flow.Flow

@Dao
interface SleepSessionDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(session: SleepSessionEntity): Long

    @Update
    suspend fun update(session: SleepSessionEntity)

    @Delete
    suspend fun delete(session: SleepSessionEntity)

    @Query("SELECT * FROM sleep_sessions WHERE id = :id")
    suspend fun getById(id: Long): SleepSessionEntity?

    @Query("SELECT * FROM sleep_sessions WHERE id = :id")
    fun observeById(id: Long): Flow<SleepSessionEntity?>

    @Query("SELECT * FROM sleep_sessions WHERE isCompleted = 1 ORDER BY startTimeMillis DESC")
    fun observeAllCompleted(): Flow<List<SleepSessionEntity>>

    @Query("SELECT startTimeMillis, endTimeMillis FROM sleep_sessions WHERE isCompleted = 1")
    suspend fun getCompletedSessionRanges(): List<SessionRange>

    @Query("SELECT * FROM sleep_sessions WHERE isCompleted = 0 ORDER BY startTimeMillis DESC LIMIT 1")
    suspend fun getActiveSession(): SleepSessionEntity?

    @Query("SELECT * FROM sleep_sessions WHERE isCompleted = 0 ORDER BY startTimeMillis DESC LIMIT 1")
    fun observeActiveSession(): Flow<SleepSessionEntity?>

    @Query("SELECT * FROM sleep_sessions WHERE isCompleted = 1 ORDER BY startTimeMillis DESC LIMIT :limit")
    suspend fun getRecentSessions(limit: Int): List<SleepSessionEntity>

    @Query("SELECT * FROM sleep_sessions WHERE isCompleted = 1 ORDER BY startTimeMillis DESC")
    suspend fun getAllCompletedSessions(): List<SleepSessionEntity>

    @Query(
        "SELECT * FROM sleep_sessions WHERE isCompleted = 1 AND sleepDurationMinutes > 0 " +
            "AND sessionType IN ('MAIN_SLEEP', 'DIARY', 'SHIFT') " +
            "ORDER BY startTimeMillis DESC LIMIT :limit"
    )
    suspend fun getRecentMainSleepSessions(limit: Int): List<SleepSessionEntity>

    @Query("SELECT * FROM sleep_sessions WHERE isCompleted = 1 AND startTimeMillis >= :fromMillis ORDER BY startTimeMillis DESC")
    suspend fun getSessionsSince(fromMillis: Long): List<SleepSessionEntity>

    /** R2 per-category purge: completed sessions older than the cutoff, oldest first. */
    @Query("SELECT * FROM sleep_sessions WHERE isCompleted = 1 AND startTimeMillis < :cutoffMillis ORDER BY startTimeMillis ASC")
    suspend fun getSessionsOlderThan(cutoffMillis: Long): List<SleepSessionEntity>

    @Query(
        "SELECT * FROM sleep_sessions WHERE isCompleted = 1 AND sleepDurationMinutes > 0 " +
            "AND sessionType IN ('MAIN_SLEEP', 'DIARY', 'SHIFT') " +
            "AND startTimeMillis >= :fromMillis ORDER BY startTimeMillis DESC"
    )
    suspend fun getMainSleepSessionsSince(fromMillis: Long): List<SleepSessionEntity>

    @Query(
        "SELECT * FROM sleep_sessions WHERE isCompleted = 1 AND sleepDurationMinutes > 0 " +
            "AND sessionType IN ('MAIN_SLEEP', 'DIARY', 'SHIFT') " +
            "ORDER BY startTimeMillis DESC"
    )
    fun observeMainSleepSessions(): Flow<List<SleepSessionEntity>>

    @Query("SELECT AVG(sleepScore) FROM sleep_sessions WHERE isCompleted = 1 AND startTimeMillis >= :fromMillis")
    suspend fun getAverageScoreSince(fromMillis: Long): Float?

    @Query("SELECT AVG(sleepDurationMinutes) FROM sleep_sessions WHERE isCompleted = 1 AND startTimeMillis >= :fromMillis")
    suspend fun getAverageDurationSince(fromMillis: Long): Float?

    @Query("SELECT COUNT(*) FROM sleep_sessions WHERE isCompleted = 1")
    suspend fun getTotalCompletedCount(): Int

    /** HEALTH-04 / #114: completed tracked sessions pending Health Connect export (excludes SKIPPED_OVERLAP, <10 min, and 0-epoch entries). */
    @Query(
        "SELECT COUNT(*) FROM sleep_sessions WHERE isCompleted = 1 " +
            "AND (endTimeMillis - startTimeMillis) >= 600000 " +
            "AND (hcSyncState IN ('PENDING', 'FAILED') OR (healthConnectRecordId IS NULL AND hcSyncState IS NULL)) " +
            "AND EXISTS (SELECT 1 FROM sleep_epochs e WHERE e.sessionId = sleep_sessions.id)"
    )
    fun observeUnsyncedToHealthConnectCount(): Flow<Int>

    /** PR 2 / #114 sync queue: completed tracked sessions awaiting initial export or edited re-upsert (excludes 0-epoch entries). */
    @Query(
        "SELECT * FROM sleep_sessions WHERE isCompleted = 1 " +
            "AND endTimeMillis >= :endedAfterMillis " +
            "AND (hcSyncState IN ('PENDING', 'FAILED') OR (healthConnectRecordId IS NULL AND hcSyncState IS NULL)) " +
            "AND EXISTS (SELECT 1 FROM sleep_epochs e WHERE e.sessionId = sleep_sessions.id) " +
            "ORDER BY endTimeMillis ASC"
    )
    suspend fun getUnsyncedCompletedSessions(endedAfterMillis: Long): List<SleepSessionEntity>

    /** Vitals re-read window: every completed session ended at/after the cutoff, exported or not. */
    @Query("SELECT * FROM sleep_sessions WHERE isCompleted = 1 AND endTimeMillis >= :endedAfterMillis ORDER BY endTimeMillis DESC")
    suspend fun getCompletedSessionsEndedSince(endedAfterMillis: Long): List<SleepSessionEntity>

    /** Column-only on purpose: a full-row update from a stale copy would clobber notes/mood edited while sync was in flight. */
    @Query("UPDATE sleep_sessions SET healthConnectRecordId = :recordId WHERE id = :sessionId")
    suspend fun updateHealthConnectRecordId(sessionId: Long, recordId: String)

    /** v16 (#114): column-only sync-state + client-identity update. */
    @Query(
        "UPDATE sleep_sessions SET healthConnectRecordId = :recordId, " +
            "healthConnectClientRecordId = :clientRecordId, " +
            "healthConnectVersion = :version, hcSyncState = :syncState " +
            "WHERE id = :sessionId"
    )
    suspend fun updateHealthConnectSync(
        sessionId: Long,
        recordId: String?,
        clientRecordId: String?,
        version: Long,
        syncState: String
    )

    @Query("UPDATE sleep_sessions SET hcSyncState = :syncState WHERE id = :sessionId")
    suspend fun updateHealthConnectSyncState(sessionId: Long, syncState: String)

    @Query("UPDATE sleep_sessions SET notes = :notes WHERE id = :sessionId")
    suspend fun updateNotes(sessionId: Long, notes: String)

    @Query("UPDATE sleep_sessions SET moodRating = :mood WHERE id = :sessionId")
    suspend fun updateMood(sessionId: Long, mood: Int)

    @Query("UPDATE sleep_sessions SET moodRating = :mood, sleepScore = :score WHERE id = :sessionId")
    suspend fun updateMoodAndScore(sessionId: Long, mood: Int, score: Int)
}
