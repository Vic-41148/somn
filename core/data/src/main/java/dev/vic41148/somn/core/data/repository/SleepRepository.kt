package dev.vic41148.somn.core.data.repository

import androidx.health.connect.client.records.SleepSessionRecord
import androidx.room.withTransaction
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.data.database.dao.SleepEpochDao
import dev.vic41148.somn.core.data.database.dao.SleepSessionDao
import dev.vic41148.somn.core.data.database.dao.AudioEventDao
import dev.vic41148.somn.core.data.database.dao.ExternalVitalsDao
import dev.vic41148.somn.core.data.database.entity.SleepEpochEntity
import dev.vic41148.somn.core.data.database.entity.SleepSessionEntity
import dev.vic41148.somn.core.data.database.entity.AudioEventEntity
import dev.vic41148.somn.core.data.database.entity.ExternalVitalsEntity
import dev.vic41148.somn.core.data.widget.WidgetRefresher
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.model.SessionRange
import dev.vic41148.somn.core.domain.model.SleepStage
import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.AudioEvent
import dev.vic41148.somn.core.domain.model.AudioEventType
import dev.vic41148.somn.core.domain.model.ExternalVitalsSnapshot
import dev.vic41148.somn.core.health.HealthConnectManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SleepRepository @Inject constructor(
    private val database: SleepDatabase,
    private val sessionDao: SleepSessionDao,
    private val epochDao: SleepEpochDao,
    private val audioEventDao: AudioEventDao,
    private val externalVitalsDao: ExternalVitalsDao
) {

    private var healthConnectManager: HealthConnectManager? = null

    @Inject
    internal fun injectHealthConnectManager(manager: HealthConnectManager) {
        healthConnectManager = manager
    }

    /**
     * Runs [block] in a single Room transaction: a mid-import crash rolls everything back
     * instead of leaving half an import behind.
     */
    suspend fun <R> inTransaction(block: suspend () -> R): R = database.withTransaction(block)

    /**
     * Full wipe of every table. Runs on IO: [clearAllTables] asserts not-main-thread
     * and wipe callers run on the main dispatcher — the old version deleted every
     * clip file first on the calling thread and then threw here, leaving all rows
     * in place (F-X1). Clip files and app-storage backup copies are swept by the
     * caller AFTER this succeeds, so a failure here leaves rows and files consistent
     * with each other. Preferences are cleared separately by the caller. The DB key
     * file stays; a fresh empty database under the same key is exactly a fresh install.
     */
    suspend fun deleteAllData() = withContext(Dispatchers.IO) {
        database.clearAllTables()
        WidgetRefresher.notifyAll()
    }

    /** Every alarm id currently stored, for cancelling before a wipe replaces the rows. */
    suspend fun allAlarmIds(): List<Long> = withContext(Dispatchers.IO) {
        database.alarmDao().observeAll().first().map { it.id }
    }

    /**
     * Cancels every stored alarm through [scheduler] (F-X5). Must run while the alarm
     * rows still exist — after a tables wipe the ids are unknowable and OS-held
     * PendingIntents would survive to ring for deleted data. Best-effort per alarm,
     * but the result is honest: false when any cancellation failed (P1-5), so the
     * caller can warn instead of reporting a clean wipe.
     */
    suspend fun cancelAllAlarms(
        scheduler: dev.vic41148.somn.core.domain.repository.AlarmScheduler
    ): Boolean {
        var allCancelled = true
        allAlarmIds().forEach { id ->
            runCatching { scheduler.cancel(id) }
                .onFailure { allCancelled = false }
        }
        runCatching { scheduler.cancelAllSnoozes() }
            .onFailure { allCancelled = false }
        runCatching { scheduler.clearDirectBootMirror() }
            .onFailure { allCancelled = false }
        return allCancelled
    }

    // --- Sessions ---

    suspend fun createSession(
        startTimeMillis: Long,
        timezoneId: String = java.time.ZoneId.systemDefault().id,
        sessionType: SessionType = SessionType.MAIN_SLEEP
    ): Long {
        return sessionDao.insert(
            SleepSessionEntity(
                startTimeMillis = startTimeMillis,
                timezoneId = timezoneId,
                sessionType = sessionType.name,
                healthConnectClientRecordId = java.util.UUID.randomUUID().toString(),
                hcSyncState = dev.vic41148.somn.core.domain.model.HcSyncState.PENDING.name
            )
        )
    }

    suspend fun completeSession(session: SleepSession) {
        sessionDao.update(session.toEntity())
        WidgetRefresher.notifyAll()
    }

    /** Bounds of every completed session, used to keep CSV import idempotent (issue #113). */
    suspend fun getCompletedSessionRanges(): List<SessionRange> =
        sessionDao.getCompletedSessionRanges()

    suspend fun updateSession(session: SleepSession) {
        sessionDao.update(session.toEntity())
        WidgetRefresher.notifyAll()
    }

    /**
     * Persists a manually edited session and drops any recorded epochs outside `[start, end)`
     * inside a single transaction (#144). Preserves/assigns a stable `healthConnectClientRecordId`,
     * increments `healthConnectVersion`, and marks `hcSyncState = PENDING` for durable upsert (#114).
     * When migrating a legacy pre-v16 record (no clientRecordId), clears and returns the legacy
     * Health Connect UID so it is deleted once before re-upserting under the new client identity (D18).
     */
    suspend fun updateEditedSession(session: SleepSession): String? {
        val previousRecordId = database.withTransaction {
            val existing = sessionDao.getById(session.id)
            val prevId = existing?.healthConnectRecordId ?: session.healthConnectRecordId
            val hadLegacyOnly = existing?.healthConnectClientRecordId == null && prevId != null
            val clientId = existing?.healthConnectClientRecordId
                ?: session.healthConnectClientRecordId
                ?: prevId?.let { HealthConnectSync.clientRecordIdFor(existing?.startTimeMillis ?: session.startTimeMillis) }
                ?: java.util.UUID.randomUUID().toString()
            val nextVersion = (existing?.healthConnectVersion ?: session.healthConnectVersion) + 1L
            val persisted = session.copy(
                healthConnectRecordId = if (hadLegacyOnly) null else (existing?.healthConnectRecordId ?: session.healthConnectRecordId),
                healthConnectClientRecordId = clientId,
                healthConnectVersion = nextVersion,
                hcSyncState = dev.vic41148.somn.core.domain.model.HcSyncState.PENDING
            )
            epochDao.deleteOutsideRange(persisted.id, persisted.startTimeMillis, persisted.endTimeMillis)
            sessionDao.update(persisted.toEntity())
            if (hadLegacyOnly) prevId else null
        }
        if (previousRecordId != null) {
            deleteHealthConnectRecord(previousRecordId)
        }
        WidgetRefresher.notifyAll()
        return previousRecordId
    }

    private suspend fun deleteHealthConnectRecord(recordId: String): Boolean {
        val manager = healthConnectManager ?: return false
        if (!runCatching { manager.hasWritePermission() }.getOrDefault(false)) return false
        return runCatching {
            manager.deleteRecord(SleepSessionRecord::class, recordId)
            true
        }.onFailure { e ->
            android.util.Log.w("SleepRepository", "Failed to delete Health Connect record $recordId", e)
        }.getOrDefault(false)
    }

    private suspend fun deleteHealthConnectByClientId(clientRecordId: String): Boolean {
        val manager = healthConnectManager ?: return false
        if (!runCatching { manager.hasWritePermission() }.getOrDefault(false)) return false
        return runCatching {
            manager.deleteRecordByClientId(SleepSessionRecord::class, clientRecordId)
            true
        }.onFailure { e ->
            android.util.Log.w("SleepRepository", "Failed to delete HC clientRecordId $clientRecordId", e)
        }.getOrDefault(false)
    }

    suspend fun insertManualSession(session: SleepSession) {
        // 0-epoch rows (manual and diary inserts) never sync to Health Connect:
        // leave hcSyncState null and stamp no client record ID, so deleting one
        // creates no tombstone for a record that was never uploaded.
        val prepared = session.copy(
            healthConnectClientRecordId = null,
            hcSyncState = null
        )
        sessionDao.insert(prepared.toEntity())
        WidgetRefresher.notifyAll()
    }

    suspend fun deleteSession(session: SleepSession) {
        val events = getAudioEvents(session.id)
        events.forEach { event ->
            event.clipPath?.let { path ->
                val file = java.io.File(path)
                if (file.exists()) {
                    file.delete()
                }
            }
        }
        var tombstoneClientId: String? = null
        var legacyRecordId: String? = null
        database.withTransaction {
            val existing = sessionDao.getById(session.id)
            legacyRecordId = existing?.healthConnectRecordId ?: session.healthConnectRecordId
            val clientId = existing?.healthConnectClientRecordId
                ?: session.healthConnectClientRecordId
                ?: legacyRecordId?.let {
                    HealthConnectSync.clientRecordIdFor(existing?.startTimeMillis ?: session.startTimeMillis)
                }
            if (clientId != null) {
                tombstoneClientId = clientId
                database.hcTombstoneDao().upsert(
                    dev.vic41148.somn.core.data.database.entity.HcTombstoneEntity(
                        clientRecordId = clientId,
                        version = (existing?.healthConnectVersion ?: session.healthConnectVersion) + 1L,
                        deletedAt = System.currentTimeMillis()
                    )
                )
            }
            // AudioEventEntity has no FK/cascade to sleep_sessions, remove explicitly in the same tx.
            audioEventDao.deleteBySession(session.id)
            sessionDao.delete(session.toEntity())
        }
        val legacyDeleted = legacyRecordId?.let { deleteHealthConnectRecord(it) } ?: true
        val clientDeleted = tombstoneClientId?.let { deleteHealthConnectByClientId(it) } ?: true
        if (tombstoneClientId != null && legacyDeleted && clientDeleted) {
            database.hcTombstoneDao().deleteByClientRecordId(tombstoneClientId!!)
        }
        WidgetRefresher.notifyAll()
    }

    suspend fun updateHealthConnectSync(
        sessionId: Long,
        recordId: String?,
        clientRecordId: String?,
        version: Long,
        syncState: dev.vic41148.somn.core.domain.model.HcSyncState
    ) {
        sessionDao.updateHealthConnectSync(sessionId, recordId, clientRecordId, version, syncState.name)
    }

    suspend fun updateHealthConnectSyncState(
        sessionId: Long,
        syncState: dev.vic41148.somn.core.domain.model.HcSyncState
    ) {
        sessionDao.updateHealthConnectSyncState(sessionId, syncState.name)
    }

    suspend fun getHcTombstones(): List<dev.vic41148.somn.core.data.database.entity.HcTombstoneEntity> =
        database.hcTombstoneDao().getAll()

    suspend fun deleteHcTombstone(clientRecordId: String) {
        database.hcTombstoneDao().deleteByClientRecordId(clientRecordId)
    }

    suspend fun getSession(id: Long): SleepSession? {
        return sessionDao.getById(id)?.toDomain()
    }

    /**
     * R2 per-category purge: deletes completed sessions older than the cutoff via
     * [deleteSession], so clip files, audio rows go explicitly and epochs/vitals/tags
     * follow their FK cascades, same path as single-session delete, no orphans.
     *
     * @return how many sessions were deleted.
     */
    suspend fun deleteSessionsOlderThan(cutoffMillis: Long): Int {
        val old = sessionDao.getSessionsOlderThan(cutoffMillis)
        old.forEach { deleteSession(it.toDomain()) }
        return old.size
    }

    /** Emits the session whenever its row changes, the review screen keys its data on this, never the shared lastSession flow. */
    fun observeSession(id: Long): Flow<SleepSession?> {
        return sessionDao.observeById(id).map { it?.toDomain() }
    }

    fun observeActiveSession(): Flow<SleepSession?> {
        return sessionDao.observeActiveSession().map { it?.toDomain() }
    }

    suspend fun getActiveSession(): SleepSession? {
        return sessionDao.getActiveSession()?.toDomain()
    }

    fun observeCompletedSessions(): Flow<List<SleepSession>> {
        return sessionDao.observeAllCompleted().map { list ->
            list.map { it.toDomain() }
        }
    }

    suspend fun getRecentSessions(limit: Int): List<SleepSession> {
        return sessionDao.getRecentSessions(limit).map { it.toDomain() }
    }

    /** Full archive query for data export (no 1,000-row cap, F-38). */
    suspend fun getAllCompletedSessions(): List<SleepSession> {
        return sessionDao.getAllCompletedSessions().map { it.toDomain() }
    }

    /** SESS-04: primary-night variant (MAIN_SLEEP/DIARY/SHIFT) for consistency/streak/circadian aggregates, excludes naps/commute. */
    suspend fun getRecentMainSleepSessions(limit: Int): List<SleepSession> {
        return sessionDao.getRecentMainSleepSessions(limit).map { it.toDomain() }
    }

    suspend fun getSessionsSince(fromMillis: Long): List<SleepSession> {
        return sessionDao.getSessionsSince(fromMillis).map { it.toDomain() }
    }

    /** SESS-04: primary-night variant (MAIN_SLEEP/DIARY/SHIFT) for consistency/streak/circadian aggregates, excludes naps/commute. */
    suspend fun getMainSleepSessionsSince(fromMillis: Long): List<SleepSession> {
        return sessionDao.getMainSleepSessionsSince(fromMillis).map { it.toDomain() }
    }

    /** SESS-04: primary-night variant (MAIN_SLEEP/DIARY/SHIFT) for consistency/streak/circadian aggregates, excludes naps/commute. */
    fun observeMainSleepSessions(): Flow<List<SleepSession>> {
        return sessionDao.observeMainSleepSessions().map { list -> list.map { it.toDomain() } }
    }

    suspend fun getAverageScoreSince(fromMillis: Long): Float {
        return sessionDao.getAverageScoreSince(fromMillis) ?: 0f
    }

    suspend fun getAverageDurationSince(fromMillis: Long): Float {
        return sessionDao.getAverageDurationSince(fromMillis) ?: 0f
    }

    /** HEALTH-04: count of completed sessions Health Connect sync has not successfully written yet (unsynced or silently dedup-skipped). */
    fun observeUnsyncedToHealthConnectCount(): Flow<Int> {
        return sessionDao.observeUnsyncedToHealthConnectCount()
    }

    /** PR 2: the sync queue itself — completed, unexported sessions ended at/after [endedAfterMillis], oldest first. */
    suspend fun getUnsyncedCompletedSessions(endedAfterMillis: Long): List<SleepSession> {
        return sessionDao.getUnsyncedCompletedSessions(endedAfterMillis).map { it.toDomain() }
    }

    /** PR 2: completed sessions ended at/after [endedAfterMillis], for the 48h vitals re-read. */
    suspend fun getCompletedSessionsEndedSince(endedAfterMillis: Long): List<SleepSession> {
        return sessionDao.getCompletedSessionsEndedSince(endedAfterMillis).map { it.toDomain() }
    }

    /** Column-only: writing a whole stale session row here would clobber notes/mood saved mid-sync. */
    suspend fun updateHealthConnectRecordId(sessionId: Long, recordId: String) {
        sessionDao.updateHealthConnectRecordId(sessionId, recordId)
    }

    suspend fun updateNotes(sessionId: Long, notes: String) {
        sessionDao.updateNotes(sessionId, notes)
    }

    suspend fun updateMood(sessionId: Long, mood: Int) {
        sessionDao.updateMood(sessionId, mood)
    }

    /**
     * Column-only mood + score write for diary nights, whose synthetic score is
     * derived from the subjective quality rating: both columns move together so
     * the stored score never disagrees with the rating the user just picked.
     */
    suspend fun updateMoodAndScore(sessionId: Long, mood: Int, score: Int) {
        sessionDao.updateMoodAndScore(sessionId, mood, score)
        // Diary mood edits recompute the stored score, which colors widget bars.
        WidgetRefresher.notifyAll()
    }

    // --- Epochs ---

    suspend fun insertEpoch(epoch: SleepEpoch) {
        epochDao.insert(epoch.toEntity())
    }

    suspend fun insertEpochs(epochs: List<SleepEpoch>) {
        epochDao.insertAll(epochs.map { it.toEntity() })
    }

    suspend fun updateEpochs(epochs: List<SleepEpoch>) {
        if (epochs.isEmpty()) return
        epochDao.updateAll(epochs.map { it.toEntity() })
    }

    fun observeEpochs(sessionId: Long): Flow<List<SleepEpoch>> {
        return epochDao.observeBySession(sessionId).map { list ->
            list.map { it.toDomain() }
        }
    }

    suspend fun getEpochs(sessionId: Long): List<SleepEpoch> {
        return epochDao.getBySession(sessionId).map { it.toDomain() }
    }

    suspend fun getLatestEpoch(sessionId: Long): SleepEpoch? {
        return epochDao.getLatestEpoch(sessionId)?.toDomain()
    }

    fun observeSessionIdsWithEpochs(): Flow<Set<Long>> {
        return epochDao.observeSessionIdsWithEpochs().map { it.toSet() }
    }

    suspend fun getSessionIdsWithEpochs(): Set<Long> {
        return epochDao.getSessionIdsWithEpochs().toSet()
    }

    suspend fun hasEpochs(sessionId: Long): Boolean {
        return epochDao.hasEpochs(sessionId)
    }

    // --- Audio Events ---

    suspend fun insertAudioEvent(event: AudioEvent) {
        audioEventDao.insert(event.toEntity())
    }

    fun observeAudioEvents(sessionId: Long): Flow<List<AudioEvent>> {
        return audioEventDao.observeBySession(sessionId).map { list ->
            list.map { it.toDomain() }
        }
    }

    suspend fun getAudioEvents(sessionId: Long): List<AudioEvent> {
        return audioEventDao.getBySession(sessionId).map { it.toDomain() }
    }

    fun getAudioEventsSynchronous(sessionId: Long): List<AudioEvent> {
        return audioEventDao.getBySessionSync(sessionId).map { it.toDomain() }
    }

    /**
     * Deletes every sleep-talk recording on disk and forgets their paths. The audio events stay
     * in the history, only the audio itself goes. Backs the "delete all recordings" control in
     * Settings, so a user who wants the recordings gone does not have to wait for retention to
     * catch up or delete whole sessions to get there.
     *
     * @return how many clip files were actually removed.
     */
    suspend fun deleteAllAudioClips(): Int {
        var deleted = 0
        audioEventDao.getEventsWithClips().forEach { entity ->
            entity.clipPath?.let { path ->
                if (java.io.File(path).delete()) deleted++
            }
            audioEventDao.clearClipPath(entity.id)
        }
        return deleted
    }

    // --- External Vitals (HEALTH-01) ---

    suspend fun upsertExternalVitals(vitals: ExternalVitalsSnapshot) {
        externalVitalsDao.upsert(vitals.toEntity())
    }

    suspend fun getExternalVitals(sessionId: Long): ExternalVitalsSnapshot? {
        return externalVitalsDao.getForSession(sessionId)?.toDomain()
    }

    // --- Mappers ---

    private fun SleepSessionEntity.toDomain() = SleepSession(
        id = id,
        startTimeMillis = startTimeMillis,
        endTimeMillis = endTimeMillis,
        sleepDurationMinutes = sleepDurationMinutes,
        timeInBedMinutes = timeInBedMinutes,
        sleepEfficiency = sleepEfficiency,
        sleepOnsetMinutes = sleepOnsetMinutes,
        wakeEvents = wakeEvents,
        deepSleepPercent = deepSleepPercent,
        lightSleepPercent = lightSleepPercent,
        remSleepPercent = remSleepPercent,
        sleepScore = sleepScore,
        moodRating = moodRating,
        notes = notes,
        isCompleted = isCompleted,
        timezoneId = timezoneId,
        isHomeSleep = isHomeSleep,
        alarmUsed = alarmUsed,
        avgBreathingRateBrpm = avgBreathingRateBrpm,
        coughEventCount = coughEventCount,
        isPartial = isPartial,
        sessionType = try { SessionType.valueOf(sessionType) } catch (e: Exception) { SessionType.MAIN_SLEEP },
        isOversleep = isOversleep,
        healthConnectRecordId = healthConnectRecordId,
        editedAtMillis = editedAtMillis,
        healthConnectClientRecordId = healthConnectClientRecordId,
        healthConnectVersion = healthConnectVersion,
        hcSyncState = dev.vic41148.somn.core.domain.model.HcSyncState.valueOfSafe(hcSyncState)
    )

    private fun SleepSession.toEntity() = SleepSessionEntity(
        id = id,
        startTimeMillis = startTimeMillis,
        endTimeMillis = endTimeMillis,
        sleepDurationMinutes = sleepDurationMinutes,
        timeInBedMinutes = timeInBedMinutes,
        sleepEfficiency = sleepEfficiency,
        sleepOnsetMinutes = sleepOnsetMinutes,
        wakeEvents = wakeEvents,
        deepSleepPercent = deepSleepPercent,
        lightSleepPercent = lightSleepPercent,
        remSleepPercent = remSleepPercent,
        sleepScore = sleepScore,
        moodRating = moodRating,
        notes = notes,
        isCompleted = isCompleted,
        timezoneId = timezoneId,
        isHomeSleep = isHomeSleep,
        alarmUsed = alarmUsed,
        avgBreathingRateBrpm = avgBreathingRateBrpm,
        coughEventCount = coughEventCount,
        isPartial = isPartial,
        sessionType = sessionType.name,
        isOversleep = isOversleep,
        healthConnectRecordId = healthConnectRecordId,
        editedAtMillis = editedAtMillis,
        healthConnectClientRecordId = healthConnectClientRecordId,
        healthConnectVersion = healthConnectVersion,
        hcSyncState = hcSyncState?.name
    )

    private fun SleepEpochEntity.toDomain() = SleepEpoch(
        id = id,
        sessionId = sessionId,
        timestampMillis = timestampMillis,
        stage = try { SleepStage.valueOf(stage) } catch (e: Exception) { SleepStage.UNKNOWN },
        movementMagnitude = movementMagnitude,
        movementVariability = movementVariability,
        vecRms = vecRms,
        deltaThetaMaxDeg = deltaThetaMaxDeg,
        audioMarginDb = audioMarginDb,
        featureVersion = featureVersion
    )

    private fun SleepEpoch.toEntity() = SleepEpochEntity(
        id = id,
        sessionId = sessionId,
        timestampMillis = timestampMillis,
        stage = stage.name,
        movementMagnitude = movementMagnitude,
        movementVariability = movementVariability,
        vecRms = vecRms,
        deltaThetaMaxDeg = deltaThetaMaxDeg,
        audioMarginDb = audioMarginDb,
        featureVersion = featureVersion
    )

    private fun AudioEventEntity.toDomain() = AudioEvent(
        id = id,
        sessionId = sessionId,
        timestampMillis = timestampMillis,
        durationSeconds = durationSeconds,
        type = try { AudioEventType.valueOf(type) } catch (e: Exception) { AudioEventType.ANOMALY },
        intensityDecibels = intensityDecibels,
        clipPath = clipPath,
        syncedToNas = syncedToNas,
        confidence = confidence,
        snoreProbability = snoreProbability,
        rawLabel = rawLabel,
        userLabel = userLabel,
        excludedFromStats = excludedFromStats
    )

    private fun AudioEvent.toEntity() = AudioEventEntity(
        id = id,
        sessionId = sessionId,
        timestampMillis = timestampMillis,
        durationSeconds = durationSeconds,
        type = type.name,
        intensityDecibels = intensityDecibels,
        clipPath = clipPath,
        syncedToNas = syncedToNas,
        confidence = confidence,
        snoreProbability = snoreProbability,
        rawLabel = rawLabel,
        userLabel = userLabel,
        excludedFromStats = excludedFromStats
    )

    private fun ExternalVitalsEntity.toDomain() = ExternalVitalsSnapshot(
        sessionId = sessionId,
        avgHeartRateBpm = avgHeartRateBpm,
        restingHeartRateBpm = restingHeartRateBpm,
        avgHeartRateVariabilityMs = avgHeartRateVariabilityMs,
        avgSpo2Percent = avgSpo2Percent,
        minSpo2Percent = minSpo2Percent,
        avgSkinTemperatureCelsius = avgSkinTemperatureCelsius,
        sourceApp = sourceApp
    )

    private fun ExternalVitalsSnapshot.toEntity() = ExternalVitalsEntity(
        sessionId = sessionId,
        avgHeartRateBpm = avgHeartRateBpm,
        restingHeartRateBpm = restingHeartRateBpm,
        avgHeartRateVariabilityMs = avgHeartRateVariabilityMs,
        avgSpo2Percent = avgSpo2Percent,
        minSpo2Percent = minSpo2Percent,
        avgSkinTemperatureCelsius = avgSkinTemperatureCelsius,
        sourceApp = sourceApp
    )
}
