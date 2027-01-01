package dev.vic41148.somn.core.data.repository

import android.util.Log
import dev.vic41148.somn.core.domain.model.HcSyncState
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.usecase.ExportableSleepStages
import dev.vic41148.somn.core.domain.usecase.exportableSleepStages
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The session-data surface [HealthConnectSync] needs. [saveRecordId] must be a column-only update. */
interface HealthConnectSyncStore {
    suspend fun sessionById(id: Long): SleepSession?

    /** Completed, unexported sessions ended at/after [endedAfterMillis], oldest first. */
    suspend fun pendingSessions(endedAfterMillis: Long): List<SleepSession>

    /** Every completed session ended at/after [endedAfterMillis], exported or not (vitals re-read). */
    suspend fun recentCompletedSessions(endedAfterMillis: Long): List<SleepSession>

    suspend fun epochs(sessionId: Long): List<SleepEpoch>

    /** Column-only write of the Health Connect record ID; must not overwrite any other field. */
    suspend fun saveRecordId(sessionId: Long, recordId: String)

    /** v16 (#114): full sync result write (column-only). */
    suspend fun saveSyncResult(
        sessionId: Long,
        recordId: String?,
        clientRecordId: String,
        version: Long,
        state: HcSyncState
    ) {
        if (recordId != null) saveRecordId(sessionId, recordId)
    }

    suspend fun saveSyncState(sessionId: Long, state: HcSyncState) {}

    suspend fun tombstones(): List<String> = emptyList()

    suspend fun clearTombstone(clientRecordId: String) {}
}

/** The preference surface [HealthConnectSync] needs (toggle + sync window). */
interface HealthConnectSyncPrefs {
    suspend fun enabled(): Boolean
    suspend fun syncSinceMillis(): Long?
    suspend fun setSyncSinceMillis(millis: Long)
}

private class SleepRepositorySyncStore(
    private val sleepRepository: SleepRepository,
) : HealthConnectSyncStore {
    override suspend fun sessionById(id: Long): SleepSession? = sleepRepository.getSession(id)
    override suspend fun pendingSessions(endedAfterMillis: Long): List<SleepSession> =
        sleepRepository.getUnsyncedCompletedSessions(endedAfterMillis)
    override suspend fun recentCompletedSessions(endedAfterMillis: Long): List<SleepSession> =
        sleepRepository.getCompletedSessionsEndedSince(endedAfterMillis)
    override suspend fun epochs(sessionId: Long): List<SleepEpoch> = sleepRepository.getEpochs(sessionId)
    override suspend fun saveRecordId(sessionId: Long, recordId: String) =
        sleepRepository.updateHealthConnectRecordId(sessionId, recordId)
    override suspend fun saveSyncResult(
        sessionId: Long,
        recordId: String?,
        clientRecordId: String,
        version: Long,
        state: HcSyncState
    ) = sleepRepository.updateHealthConnectSync(sessionId, recordId, clientRecordId, version, state)
    override suspend fun saveSyncState(sessionId: Long, state: HcSyncState) =
        sleepRepository.updateHealthConnectSyncState(sessionId, state)
    override suspend fun tombstones(): List<String> =
        sleepRepository.getHcTombstones().map { it.clientRecordId }
    override suspend fun clearTombstone(clientRecordId: String) =
        sleepRepository.deleteHcTombstone(clientRecordId)
}

private class PreferencesSyncAdapter(
    private val preferencesRepository: SomnPreferencesRepository,
) : HealthConnectSyncPrefs {
    override suspend fun enabled(): Boolean = preferencesRepository.healthConnectEnabled.first()
    override suspend fun syncSinceMillis(): Long? = preferencesRepository.healthConnectSyncSinceMillis.first()
    override suspend fun setSyncSinceMillis(millis: Long) = preferencesRepository.setHealthConnectSyncSinceMillis(millis)
}

/**
 * PR 2: the single Health Connect sync path. There is no separate queue — the database is
 * the queue. Every completion path (ViewModel stop and alarm-ended, stale-partial recovery,
 * notification stop in the service) calls [syncSession] once; [syncPending] runs on app
 * foreground and after stale-session recovery, retrying anything still unexported.
 *
 * Identity is stable: `clientRecordId = "somn-sleep-<startTimeMillis>"`. A retry after a
 * lost save finds our own record by that ID, adopts its Health Connect ID, and never
 * inserts a duplicate; a foreign-source overlap still blocks the export (HEALTH-04).
 */
@Singleton
class HealthConnectSync internal constructor(
    private val gateway: HealthConnectGateway,
    private val store: HealthConnectSyncStore,
    private val prefs: HealthConnectSyncPrefs,
    private val nowMillis: () -> Long,
) {
    @Inject
    constructor(
        gateway: HealthConnectGatewayImpl,
        sleepRepository: SleepRepository,
        preferencesRepository: SomnPreferencesRepository,
    ) : this(
        gateway,
        SleepRepositorySyncStore(sleepRepository),
        PreferencesSyncAdapter(preferencesRepository),
        { System.currentTimeMillis() },
    )

    private val mutex = Mutex()

    /** Syncs one just-completed session (vitals + export, each failure-isolated). Never throws except cancellation. */
    suspend fun syncSession(sessionId: Long) {
        mutex.withLock {
            try {
                if (!prefs.enabled()) {
                    Log.w(TAG, "Not syncing session $sessionId to Health Connect: sync toggle is off")
                    return@withLock
                }
                val session = store.sessionById(sessionId) ?: return@withLock
                syncOne(session, cutoffMillis(nowMillis(), initialize = false))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to sync session $sessionId to Health Connect", e)
            }
        }
    }

    /**
     * Foreground pass: export every pending session in the window, then re-read vitals for
     * the last 48 hours. A background stop that could not reach Health Connect is healed
     * here on the next foreground. Never throws except cancellation.
     */
    suspend fun syncPending() {
        mutex.withLock {
            try {
                if (!prefs.enabled()) return@withLock
                val now = nowMillis()
                // 4.2 (#114): reconcile pending deletion tombstones before upserts.
                if (gateway.isAuthorized()) {
                    for (clientRecordId in store.tombstones()) {
                        try {
                            gateway.deleteByClientRecordId(clientRecordId)
                            store.clearTombstone(clientRecordId)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed to reconcile tombstone $clientRecordId; will retry", e)
                        }
                    }
                }
                val cutoff = cutoffMillis(now, initialize = true)
                for (session in store.pendingSessions(cutoff)) {
                    try {
                        syncOne(session, cutoff)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to sync session ${session.id} to Health Connect", e)
                    }
                }
                val vitalsSince = now - VITALS_REREAD_WINDOW_MILLIS
                for (session in store.recentCompletedSessions(vitalsSince)) {
                    try {
                        gateway.syncVitals(session.id, session.startTimeMillis, session.endTimeMillis)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to re-read vitals for session ${session.id}", e)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Health Connect sync pass failed", e)
            }
        }
    }

    /**
     * Earliest exportable session end. With no stored syncSince, a foreground pass pins it
     * to now (first run — nothing older is pushed); the single-session path leaves it
     * unset so a just-finished night is never cut off by its own completion time. The
     * 14-day floor always applies.
     */
    private suspend fun cutoffMillis(now: Long, initialize: Boolean): Long {
        val since = prefs.syncSinceMillis()
            ?: if (initialize) {
                prefs.setSyncSinceMillis(now)
                now
            } else {
                null
            }
        return maxOf(since ?: 0L, now - FOURTEEN_DAYS_MILLIS)
    }

    private suspend fun syncOne(session: SleepSession, cutoffMillis: Long) {
        if (!session.isCompleted) return
        val needsUpsert = session.healthConnectRecordId == null ||
            session.hcSyncState == HcSyncState.PENDING ||
            session.hcSyncState == HcSyncState.FAILED
        if (!needsUpsert) return
        if (session.endTimeMillis < cutoffMillis) {
            Log.w(
                TAG,
                "Not exporting session ${session.id} to Health Connect: ended before the sync window " +
                    "(end ${session.endTimeMillis} < cutoff $cutoffMillis)",
            )
            return
        }

        try {
            gateway.syncVitals(session.id, session.startTimeMillis, session.endTimeMillis)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Vitals sync failed for session ${session.id}; exporting sleep anyway", e)
        }

        try {
            exportOne(session)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Export failed for session ${session.id}; a later pass will retry", e)
            runCatching { store.saveSyncState(session.id, HcSyncState.FAILED) }
        }
    }

    private suspend fun exportOne(session: SleepSession) {
        if (!gateway.isAuthorized()) {
            Log.w(TAG, "Not exporting session ${session.id} to Health Connect: Health Connect not authorized")
            return
        }
        val epochs = store.epochs(session.id)
        if (epochs.isEmpty()) {
            // Imports and manual entries have no epochs, so they are excluded here.
            Log.w(TAG, "Not exporting session ${session.id} to Health Connect: no epochs recorded")
            return
        }

        val start = session.startTimeMillis
        val end = session.endTimeMillis
        val clientRecordId = session.healthConnectClientRecordId ?: clientRecordIdFor(start)
        val isEditedUpsert = session.hcSyncState == HcSyncState.PENDING && session.healthConnectVersion > 0L

        // Query a day before the session and filter true overlaps in code; the other
        // source's records and our own previous insert are both in this window.
        val overlapping = gateway.readSleepWindows(start - DAY_MILLIS, end)
            .filter { it.startMillis < end && it.endMillis > start }

        val own = overlapping.firstOrNull { it.clientRecordId == clientRecordId }
        if (own != null && !isEditedUpsert) {
            Log.w(TAG, "Session ${session.id} already in Health Connect as ${own.recordId}; adopting it")
            store.saveSyncResult(
                session.id,
                own.recordId,
                clientRecordId,
                maxOf(1L, session.healthConnectVersion),
                HcSyncState.SYNCED
            )
            return
        }
        val foreign = overlapping.firstOrNull { it.clientRecordId != clientRecordId }
        if (foreign != null) {
            Log.w(
                TAG,
                "Not exporting session ${session.id} to Health Connect: overlapping record from ${foreign.packageName}",
            )
            store.saveSyncState(session.id, HcSyncState.SKIPPED_OVERLAP)
            return
        }

        // Clamp epochs into valid windows first: a lift inserts an awake epoch mid-window
        // or past the end, and Health Connect rejects the whole record for overlapping or
        // out-of-bounds stages. Short accidental sessions and forgotten-Wake-Up marathons
        // never export.
        val exportable = exportableSleepStages(session, epochs)
        if (exportable is ExportableSleepStages.Skipped) {
            Log.w(TAG, "Not exporting session ${session.id} to Health Connect: ${exportable.reason}")
            return
        }
        val stages = coalesceAdjacentStages(
            (exportable as ExportableSleepStages.Ready).stages.map { window ->
                PreparedStage(
                    startMillis = window.startMillis,
                    endMillis = window.endMillis,
                    stage = window.stage,
                )
            }
        )

        val zoneId = runCatching { ZoneId.of(session.timezoneId) }.getOrDefault(ZoneId.of("UTC"))
        val nextVersion = maxOf(1L, session.healthConnectVersion + 1L)
        val prepared = PreparedSleepRecord(
            startMillis = start,
            endMillis = end,
            startOffsetTotalSeconds = zoneId.rules.getOffset(Instant.ofEpochMilli(start)).totalSeconds,
            endOffsetTotalSeconds = zoneId.rules.getOffset(Instant.ofEpochMilli(end)).totalSeconds,
            stages = stages,
            clientRecordId = clientRecordId,
            clientRecordVersion = nextVersion,
            title = "Somn Sleep Session",
        )

        val recordId = gateway.insertSleepRecord(prepared)
        store.saveSyncResult(session.id, recordId, clientRecordId, nextVersion, HcSyncState.SYNCED)
    }

    internal fun coalesceAdjacentStages(stages: List<PreparedStage>): List<PreparedStage> {
        if (stages.size < 2) return stages
        val out = mutableListOf(stages.first())
        for (i in 1 until stages.size) {
            val prev = out.last()
            val cur = stages[i]
            if (cur.stage == prev.stage && cur.startMillis == prev.endMillis) {
                out[out.lastIndex] = prev.copy(endMillis = cur.endMillis)
            } else {
                out.add(cur)
            }
        }
        return out
    }

    companion object {
        private const val TAG = "HealthConnectSync"
        private const val DAY_MILLIS = 24L * 60 * 60 * 1000
        private const val FOURTEEN_DAYS_MILLIS = 14L * DAY_MILLIS
        private const val VITALS_REREAD_WINDOW_MILLIS = 48L * 60 * 60 * 1000

        /** Stable per-night identity: retries upsert onto the same Health Connect record. */
        fun clientRecordIdFor(startTimeMillis: Long): String = "somn-sleep-$startTimeMillis"

        @androidx.annotation.VisibleForTesting
        fun createForTesting(
            gateway: HealthConnectGateway,
            sleepRepository: SleepRepository,
            preferencesRepository: SomnPreferencesRepository,
            nowMillis: () -> Long = { System.currentTimeMillis() },
        ): HealthConnectSync = HealthConnectSync(
            gateway,
            SleepRepositorySyncStore(sleepRepository),
            PreferencesSyncAdapter(preferencesRepository),
            nowMillis,
        )
    }
}
