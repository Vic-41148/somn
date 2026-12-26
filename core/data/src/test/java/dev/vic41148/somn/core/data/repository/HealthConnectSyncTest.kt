package dev.vic41148.somn.core.data.repository

import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.model.SleepStage
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * PR 2 acceptance (unified plan section 3): one sync path behind a fake Health Connect.
 * The three finalize paths (ViewModel stop/alarm-ended, stale partial, notification stop)
 * all delegate to [HealthConnectSync.syncSession]; the ViewModel/Service wiring itself is
 * Android-side, so the one-record/no-duplicate healing semantics are proven here at the
 * sync entry point every path shares.
 */
class HealthConnectSyncTest {

    private val now = 1_800_000_000_000L
    private val hour = 3_600_000L

    // --- fakes ---

    private class FakeGateway : HealthConnectGateway {
        var authorized = true
        var vitalsFailure: Throwable? = null
        var insertFailure: Throwable? = null
        var deleteFailure: Throwable? = null
        var insertDelayMillis = 0L
        var insertCount = 0
        val inserted = mutableListOf<PreparedSleepRecord>()
        val deletedClientIds = mutableListOf<String>()
        val existing = mutableListOf<ExistingSleepWindow>()
        val vitalsCalls = mutableListOf<Long>()
        private var nextId = 1

        override suspend fun isAuthorized(): Boolean = authorized

        override suspend fun syncVitals(sessionId: Long, startMillis: Long, endMillis: Long) {
            vitalsCalls += sessionId
            vitalsFailure?.let { throw it }
        }

        override suspend fun readSleepWindows(startMillis: Long, endMillis: Long): List<ExistingSleepWindow> =
            existing.filter { it.endMillis > startMillis && it.startMillis < endMillis }

        override suspend fun insertSleepRecord(record: PreparedSleepRecord): String {
            insertCount++
            if (insertDelayMillis > 0) delay(insertDelayMillis)
            insertFailure?.let { throw it }
            inserted += record
            val id = "hc-${nextId++}"
            existing += ExistingSleepWindow(id, record.clientRecordId, record.startMillis, record.endMillis, "dev.vic41148.somn")
            return id
        }

        override suspend fun deleteByClientRecordId(clientRecordId: String) {
            deleteFailure?.let { throw it }
            deletedClientIds += clientRecordId
            existing.removeAll { it.clientRecordId == clientRecordId }
        }
    }

    private class FakeStore : HealthConnectSyncStore {
        val sessions = mutableMapOf<Long, SleepSession>()
        val epochsBySession = mutableMapOf<Long, List<SleepEpoch>>()
        val pendingTombstones = mutableListOf<String>()
        var saveFailure: Throwable? = null

        /** Runs inside saveRecordId, before the write: simulates a note edited mid-sync. */
        var beforeSaveRecordId: (() -> Unit)? = null

        override suspend fun sessionById(id: Long): SleepSession? = sessions[id]

        override suspend fun pendingSessions(endedAfterMillis: Long): List<SleepSession> =
            sessions.values
                .filter {
                    it.isCompleted && it.endTimeMillis >= endedAfterMillis && (
                        it.hcSyncState == dev.vic41148.somn.core.domain.model.HcSyncState.PENDING ||
                            it.hcSyncState == dev.vic41148.somn.core.domain.model.HcSyncState.FAILED ||
                            (it.healthConnectRecordId == null && it.hcSyncState == null)
                        )
                }
                .sortedBy { it.endTimeMillis }

        override suspend fun recentCompletedSessions(endedAfterMillis: Long): List<SleepSession> =
            sessions.values
                .filter { it.isCompleted && it.endTimeMillis >= endedAfterMillis }
                .sortedByDescending { it.endTimeMillis }

        override suspend fun epochs(sessionId: Long): List<SleepEpoch> = epochsBySession[sessionId].orEmpty()

        // Column-only semantics, like the real UPDATE ... SET healthConnectRecordId query:
        // only that field changes on the current stored row.
        override suspend fun saveRecordId(sessionId: Long, recordId: String) {
            beforeSaveRecordId?.invoke()
            saveFailure?.let { throw it }
            val current = sessions.getValue(sessionId)
            sessions[sessionId] = current.copy(healthConnectRecordId = recordId)
        }

        override suspend fun saveSyncResult(
            sessionId: Long,
            recordId: String?,
            clientRecordId: String,
            version: Long,
            state: dev.vic41148.somn.core.domain.model.HcSyncState
        ) {
            beforeSaveRecordId?.invoke()
            saveFailure?.let { throw it }
            val current = sessions.getValue(sessionId)
            sessions[sessionId] = current.copy(
                healthConnectRecordId = recordId,
                healthConnectClientRecordId = clientRecordId,
                healthConnectVersion = version,
                hcSyncState = state
            )
        }

        override suspend fun saveSyncState(
            sessionId: Long,
            state: dev.vic41148.somn.core.domain.model.HcSyncState
        ) {
            val current = sessions.getValue(sessionId)
            sessions[sessionId] = current.copy(hcSyncState = state)
        }

        override suspend fun tombstones(): List<String> = pendingTombstones.toList()

        override suspend fun clearTombstone(clientRecordId: String) {
            pendingTombstones.remove(clientRecordId)
        }
    }

    private class FakePrefs(
        var enabledValue: Boolean = true,
        var sinceMillis: Long? = null,
    ) : HealthConnectSyncPrefs {
        override suspend fun enabled(): Boolean = enabledValue
        override suspend fun syncSinceMillis(): Long? = sinceMillis
        override suspend fun setSyncSinceMillis(millis: Long) { sinceMillis = millis }
    }

    // --- helpers ---

    private fun session(id: Long, start: Long, end: Long, recordId: String? = null) = SleepSession(
        id = id,
        startTimeMillis = start,
        endTimeMillis = end,
        isCompleted = true,
        timezoneId = "UTC",
        healthConnectRecordId = recordId,
    )

    private fun epochsFor(sessionId: Long, start: Long, end: Long): List<SleepEpoch> {
        val out = mutableListOf<SleepEpoch>()
        var t = start
        while (t < end) {
            out += SleepEpoch(sessionId = sessionId, timestampMillis = t, stage = SleepStage.LIGHT, movementMagnitude = 0f)
            t += 30_000L
        }
        return out
    }

    private fun rig(
        gateway: FakeGateway = FakeGateway(),
        store: FakeStore = FakeStore(),
        prefs: FakePrefs = FakePrefs(sinceMillis = now - 30L * 24 * hour),
    ): HealthConnectSync = HealthConnectSync(gateway, store, prefs) { now }

    private fun seed(store: FakeStore, s: SleepSession, withEpochs: Boolean = true) {
        store.sessions[s.id] = s
        if (withEpochs) store.epochsBySession[s.id] = epochsFor(s.id, s.startTimeMillis, s.endTimeMillis)
    }

    // --- tests ---

    @Test
    fun `syncSession inserts one record with stable client id and saves it`() = runTest {
        val gateway = FakeGateway()
        val store = FakeStore()
        val s = session(1, now - hour, now)
        seed(store, s)

        rig(gateway, store).syncSession(1)

        assertThat(gateway.insertCount).isEqualTo(1)
        val inserted = gateway.inserted.single()
        assertThat(inserted.clientRecordId).isEqualTo("somn-sleep-${now - hour}")
        assertThat(inserted.clientRecordVersion).isEqualTo(1L)
        assertThat(inserted.startMillis).isEqualTo(now - hour)
        assertThat(inserted.endMillis).isEqualTo(now)
        assertThat(store.sessions[1]?.healthConnectRecordId).isEqualTo("hc-1")

        // Repeat syncs (every finalize path, foreground passes) never insert twice.
        rig(gateway, store).syncSession(1)
        assertThat(gateway.insertCount).isEqualTo(1)
    }

    @Test
    fun `failed insert succeeds on a later pass`() = runTest {
        val gateway = FakeGateway()
        val store = FakeStore()
        seed(store, session(1, now - hour, now))
        val sync = rig(gateway, store)

        gateway.insertFailure = RuntimeException("HC unavailable")
        sync.syncSession(1)
        assertThat(store.sessions[1]?.healthConnectRecordId).isNull()

        gateway.insertFailure = null
        sync.syncSession(1)
        assertThat(store.sessions[1]?.healthConnectRecordId).isEqualTo("hc-1")
    }

    @Test
    fun `insert succeeded but save failed - retry adopts the record without a second insert`() = runTest {
        val gateway = FakeGateway()
        val store = FakeStore()
        seed(store, session(1, now - hour, now))
        val sync = rig(gateway, store)

        store.saveFailure = RuntimeException("db locked")
        sync.syncSession(1)
        assertThat(gateway.insertCount).isEqualTo(1)
        assertThat(store.sessions[1]?.healthConnectRecordId).isNull()

        store.saveFailure = null
        sync.syncSession(1)
        // Upsert by clientRecordId: the retry found our own record and adopted its ID.
        assertThat(gateway.insertCount).isEqualTo(1)
        assertThat(store.sessions[1]?.healthConnectRecordId).isEqualTo("hc-1")
    }

    @Test
    fun `vitals failure does not block sleep export`() = runTest {
        val gateway = FakeGateway().apply { vitalsFailure = RuntimeException("vitals boom") }
        val store = FakeStore()
        seed(store, session(1, now - hour, now))

        rig(gateway, store).syncSession(1)

        assertThat(gateway.insertCount).isEqualTo(1)
        assertThat(store.sessions[1]?.healthConnectRecordId).isEqualTo("hc-1")
    }

    @Test
    fun `note written during sync survives the record id save`() = runTest {
        val gateway = FakeGateway()
        val store = FakeStore()
        seed(store, session(1, now - hour, now))
        store.beforeSaveRecordId = {
            val cur = store.sessions.getValue(1)
            store.sessions[1] = cur.copy(notes = "edited during sync")
        }

        rig(gateway, store).syncSession(1)

        val saved = store.sessions.getValue(1)
        assertThat(saved.healthConnectRecordId).isEqualTo("hc-1")
        assertThat(saved.notes).isEqualTo("edited during sync")
    }

    @Test
    fun `toggle off then on exports nothing from the gap`() = runTest {
        val gateway = FakeGateway()
        val store = FakeStore()
        val prefs = FakePrefs(enabledValue = false, sinceMillis = now - 30L * 24 * hour)
        // Night recorded while the toggle was off, then a night after re-enabling.
        seed(store, session(1, now - 3 * hour, now - 2 * hour))
        seed(store, session(2, now - hour, now))
        val sync = rig(gateway, store, prefs)

        sync.syncPending()
        assertThat(gateway.insertCount).isEqualTo(0)

        // Toggle on resets syncSince to now-ish (here: 90 min ago, between the two nights).
        prefs.enabledValue = true
        prefs.sinceMillis = now - 90 * 60_000L
        sync.syncPending()

        assertThat(gateway.insertCount).isEqualTo(1)
        assertThat(store.sessions[1]?.healthConnectRecordId).isNull()
        assertThat(store.sessions[2]?.healthConnectRecordId).isEqualTo("hc-1")
    }

    @Test
    fun `fourteen day floor caps even an old syncSince`() = runTest {
        val gateway = FakeGateway()
        val store = FakeStore()
        // 15 days ago (outside the floor) and 1 hour ago (inside), syncSince ancient.
        seed(store, session(1, now - 15 * 24 * hour - hour, now - 15 * 24 * hour))
        seed(store, session(2, now - hour, now))

        rig(gateway, store).syncPending()

        assertThat(gateway.insertCount).isEqualTo(1)
        assertThat(store.sessions[1]?.healthConnectRecordId).isNull()
        assertThat(store.sessions[2]?.healthConnectRecordId).isEqualTo("hc-1")
    }

    @Test
    fun `first pending pass initializes syncSince to now and pushes nothing older`() = runTest {
        val gateway = FakeGateway()
        val store = FakeStore()
        val prefs = FakePrefs(enabledValue = true, sinceMillis = null)
        seed(store, session(1, now - 2 * hour, now - hour))

        rig(gateway, store, prefs).syncPending()

        assertThat(prefs.sinceMillis).isEqualTo(now)
        assertThat(gateway.insertCount).isEqualTo(0)
    }

    @Test
    fun `foreign overlapping record skips export`() = runTest {
        val gateway = FakeGateway().apply {
            existing += ExistingSleepWindow("foreign-1", "fitbit-night-9", now - hour, now, "com.fitbit")
        }
        val store = FakeStore()
        seed(store, session(1, now - hour, now))

        rig(gateway, store).syncSession(1)

        assertThat(gateway.insertCount).isEqualTo(0)
        assertThat(store.sessions[1]?.healthConnectRecordId).isNull()
    }

    @Test
    fun `session without epochs is skipped (imports and manual entries)`() = runTest {
        val gateway = FakeGateway()
        val store = FakeStore()
        seed(store, session(1, now - hour, now), withEpochs = false)

        rig(gateway, store).syncSession(1)

        assertThat(gateway.insertCount).isEqualTo(0)
    }

    @Test
    fun `already exported session is never reinserted`() = runTest {
        val gateway = FakeGateway()
        val store = FakeStore()
        seed(store, session(1, now - hour, now, recordId = "hc-existing"))

        rig(gateway, store).syncPending()

        assertThat(gateway.insertCount).isEqualTo(0)
    }

    @Test
    fun `foreground pass re-reads vitals for the last 48 hours only`() = runTest {
        val gateway = FakeGateway()
        val store = FakeStore()
        seed(store, session(1, now - hour, now, recordId = "hc-1"))
        seed(store, session(2, now - 72 * hour - hour, now - 72 * hour, recordId = "hc-2"))

        rig(gateway, store).syncPending()

        assertThat(gateway.vitalsCalls).containsExactly(1L).inOrder()
    }

    @Test
    fun `concurrent syncs of the same session insert once`() = runTest {
        val gateway = FakeGateway().apply { insertDelayMillis = 50 }
        val store = FakeStore()
        seed(store, session(1, now - hour, now))
        val sync = rig(gateway, store)

        val a = async { sync.syncSession(1) }
        val b = async { sync.syncSession(1) }
        a.await()
        b.await()

        assertThat(gateway.insertCount).isEqualTo(1)
        assertThat(store.sessions[1]?.healthConnectRecordId).isEqualTo("hc-1")
    }

    @Test
    fun `edited session bumps clientRecordVersion and upserts in place without foreign overlap block`() = runTest {
        val gateway = FakeGateway()
        val store = FakeStore()
        val s = session(1, now - hour, now).copy(
            healthConnectClientRecordId = "stable-uuid-1",
            healthConnectVersion = 0L,
            hcSyncState = dev.vic41148.somn.core.domain.model.HcSyncState.PENDING
        )
        seed(store, s)
        val sync = rig(gateway, store)

        sync.syncPending()
        assertThat(store.sessions[1]?.healthConnectVersion).isEqualTo(1L)
        assertThat(store.sessions[1]?.hcSyncState).isEqualTo(dev.vic41148.somn.core.domain.model.HcSyncState.SYNCED)

        // Simulate #144 edit: mark PENDING with existing version and updated endTime.
        store.sessions[1] = store.sessions.getValue(1).copy(
            endTimeMillis = now + 300_000L,
            hcSyncState = dev.vic41148.somn.core.domain.model.HcSyncState.PENDING
        )
        sync.syncPending()

        assertThat(gateway.insertCount).isEqualTo(2)
        assertThat(gateway.inserted.last().clientRecordId).isEqualTo("stable-uuid-1")
        assertThat(gateway.inserted.last().clientRecordVersion).isEqualTo(2L)
        assertThat(store.sessions[1]?.hcSyncState).isEqualTo(dev.vic41148.somn.core.domain.model.HcSyncState.SYNCED)
    }

    @Test
    fun `tombstones reconcile before export and stay queued on failure`() = runTest {
        val gateway = FakeGateway()
        val store = FakeStore()
        store.pendingTombstones += "deleted-cid-1"
        val sync = rig(gateway, store)

        gateway.deleteFailure = RuntimeException("offline")
        sync.syncPending()
        assertThat(store.pendingTombstones).containsExactly("deleted-cid-1")

        gateway.deleteFailure = null
        sync.syncPending()
        assertThat(gateway.deletedClientIds).containsExactly("deleted-cid-1")
        assertThat(store.pendingTombstones).isEmpty()
    }

    @Test
    fun `foreign overlap marks session SKIPPED_OVERLAP instead of retrying forever`() = runTest {
        val gateway = FakeGateway()
        gateway.existing += ExistingSleepWindow(
            recordId = "gb-1",
            clientRecordId = null,
            startMillis = now - hour,
            endMillis = now,
            packageName = "nodomain.freeyourgadget.gadgetbridge"
        )
        val store = FakeStore()
        seed(store, session(1, now - hour, now))
        val sync = rig(gateway, store)

        sync.syncPending()
        assertThat(store.sessions[1]?.hcSyncState)
            .isEqualTo(dev.vic41148.somn.core.domain.model.HcSyncState.SKIPPED_OVERLAP)
        assertThat(gateway.insertCount).isEqualTo(0)

        // Second pass skips it without calling insert.
        sync.syncPending()
        assertThat(gateway.insertCount).isEqualTo(0)
    }

    @Test
    fun `adjacent identical stages are coalesced before export`() = runTest {
        val gateway = FakeGateway()
        val store = FakeStore()
        seed(store, session(1, now - hour, now))
        rig(gateway, store).syncSession(1)

        // Fake epochs are all LIGHT at 30s steps -> coalesced into a single window.
        assertThat(gateway.inserted.single().stages).hasSize(1)
    }
}
