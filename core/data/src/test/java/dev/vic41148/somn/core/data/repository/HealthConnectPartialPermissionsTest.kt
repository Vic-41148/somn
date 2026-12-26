package dev.vic41148.somn.core.data.repository

import android.content.Context
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SkinTemperatureRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Percentage
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.domain.model.HealthConnectStatus
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.health.HealthConnectManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import kotlin.reflect.KClass

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HealthConnectPartialPermissionsTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, SleepDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private class FakeHealthConnectManager(
        context: Context,
        var granted: Set<String>
    ) : HealthConnectManager(context) {
        val readTypesRequested = mutableListOf<KClass<out Record>>()
        val deletedRecords = mutableListOf<Pair<KClass<out Record>, String>>()

        override fun isAvailable(): Boolean = true

        override fun availability() = dev.vic41148.somn.core.health.HealthConnectAvailability.AVAILABLE

        override suspend fun getGrantedPermissions(): Set<String> = granted

        override suspend fun readSteps(start: Instant, end: Instant): Int {
            readTypesRequested += StepsRecord::class
            return 4500
        }

        override suspend fun readActiveMinutes(start: Instant, end: Instant): Int {
            readTypesRequested += ExerciseSessionRecord::class
            return 42
        }

        @Suppress("UNCHECKED_CAST")
        override suspend fun <T : Record> readRecords(recordType: KClass<T>, start: Instant, end: Instant): List<T> {
            readTypesRequested += recordType
            return when (recordType) {
                OxygenSaturationRecord::class -> listOf(
                    OxygenSaturationRecord(
                        time = start.plusSeconds(60),
                        zoneOffset = ZoneOffset.UTC,
                        percentage = Percentage(97.0),
                        metadata = Metadata.autoRecorded(
                            device = androidx.health.connect.client.records.metadata.Device(
                                type = androidx.health.connect.client.records.metadata.Device.TYPE_PHONE
                            ),
                            clientRecordId = "spo2-1"
                        )
                    )
                ) as List<T>
                else -> emptyList()
            }
        }

        override suspend fun deleteRecord(recordType: KClass<out Record>, recordId: String) {
            deletedRecords += recordType to recordId
        }
    }

    @Test
    fun partialPermissions_allowSleepWriteStepsOnlyActivityAndPermittedVitals() = runBlocking {
        val fakeManager = FakeHealthConnectManager(
            context,
            granted = setOf(
                HealthPermission.getWritePermission(SleepSessionRecord::class),
                HealthPermission.getReadPermission(StepsRecord::class),
                HealthPermission.getReadPermission(OxygenSaturationRecord::class)
            )
        )
        val sleepRepo = SleepRepository(
            database = database,
            sessionDao = database.sleepSessionDao(),
            epochDao = database.sleepEpochDao(),
            audioEventDao = database.audioEventDao(),
            externalVitalsDao = database.externalVitalsDao()
        ).apply {
            injectHealthConnectManager(fakeManager)
        }
        val hcRepo = HealthConnectRepository(fakeManager, sleepRepo)
        val gateway = HealthConnectGatewayImpl(fakeManager, hcRepo)

        // Overall status still reports missing permissions for the UI prompt, while write sync is authorized.
        assertThat(hcRepo.getStatus()).isEqualTo(HealthConnectStatus.NOT_AUTHORIZED)
        assertThat(gateway.isAuthorized()).isTrue()
        // Sleep read is not granted, so overlap query safely returns empty without throwing/reading.
        assertThat(gateway.readSleepWindows(0L, 10_000L)).isEmpty()
        assertThat(fakeManager.readTypesRequested).doesNotContain(SleepSessionRecord::class)

        // Steps granted, exercise denied -> reads steps only, returns non-null partial activity.
        val activity = hcRepo.readPriorDayActivity(1_700_000_000_000L)
        assertThat(activity?.priorDaySteps).isEqualTo(4500)
        assertThat(activity?.priorDayActiveMinutes).isNull()
        assertThat(fakeManager.readTypesRequested).contains(StepsRecord::class)
        assertThat(fakeManager.readTypesRequested).doesNotContain(ExerciseSessionRecord::class)

        // Only SpO2 granted -> reads only SpO2 and skips HR/HRV/SkinTemp.
        val sessionId = sleepRepo.createSession(1_700_000_000_000L)
        val start = Instant.ofEpochMilli(1_700_000_000_000L)
        hcRepo.syncVitalsForSession(sessionId, start, start.plusSeconds(3600))
        val vitals = sleepRepo.getExternalVitals(sessionId)
        assertThat(vitals?.avgSpo2Percent).isEqualTo(97f)
        assertThat(fakeManager.readTypesRequested).contains(OxygenSaturationRecord::class)
        assertThat(fakeManager.readTypesRequested).doesNotContain(HeartRateRecord::class)
        assertThat(fakeManager.readTypesRequested).doesNotContain(HeartRateVariabilityRmssdRecord::class)
        assertThat(fakeManager.readTypesRequested).doesNotContain(SkinTemperatureRecord::class)

        // Deleting a synced session propagates deleteRecord to Health Connect.
        val session = sleepRepo.getSession(sessionId)!!.copy(healthConnectRecordId = "hc-rec-99")
        sleepRepo.updateSession(session)
        sleepRepo.deleteSession(session)
        assertThat(fakeManager.deletedRecords).containsExactly(SleepSessionRecord::class to "hc-rec-99")
        assertThat(sleepRepo.getSession(sessionId)).isNull()
    }

    @Test
    fun sleepOnlyGrantAuthorizesSleepSyncAndLeavesVitalsEmpty() = runBlocking {
        // 3.4 (#114 PR A): granting only the required sleep permissions is a fully
        // connected state - sleep sync works, and every optional read degrades to
        // "no data" instead of failing or blocking the status.
        val fakeManager = FakeHealthConnectManager(
            context,
            granted = HealthConnectManager.REQUIRED_PERMISSIONS
        )
        val sleepRepo = SleepRepository(
            database = database,
            sessionDao = database.sleepSessionDao(),
            epochDao = database.sleepEpochDao(),
            audioEventDao = database.audioEventDao(),
            externalVitalsDao = database.externalVitalsDao()
        ).apply {
            injectHealthConnectManager(fakeManager)
        }
        val hcRepo = HealthConnectRepository(fakeManager, sleepRepo)

        assertThat(hcRepo.requiredPermissions)
            .isEqualTo(HealthConnectManager.REQUIRED_PERMISSIONS)
        assertThat(hcRepo.optionalVitalsPermissions)
            .isEqualTo(HealthConnectManager.OPTIONAL_VITALS_PERMISSIONS)
        assertThat(hcRepo.hasOptionalVitalsPermissions()).isFalse()
        assertThat(hcRepo.getStatus()).isEqualTo(HealthConnectStatus.AUTHORIZED)
        assertThat(hcRepo.hasWriteSleepPermission()).isTrue()
        assertThat(hcRepo.hasReadSleepPermission()).isTrue()

        // No vitals grant: sync stores nothing, activity reads nothing.
        val sessionId = sleepRepo.createSession(1_700_000_000_000L)
        val start = Instant.ofEpochMilli(1_700_000_000_000L)
        hcRepo.syncVitalsForSession(sessionId, start, start.plusSeconds(3600))
        assertThat(sleepRepo.getExternalVitals(sessionId)).isNull()
        assertThat(fakeManager.readTypesRequested).doesNotContain(HeartRateRecord::class)
        assertThat(fakeManager.readTypesRequested).doesNotContain(StepsRecord::class)
        assertThat(hcRepo.readPriorDayActivity(1_700_000_000_000L)).isNull()
        Unit
    }

    @Test
    fun bothSettingsFlavorsRefreshHealthConnectStatusOnResume() {
        var dir: File? = File(System.getProperty("user.dir"))
        while (dir != null && !File(dir, "feature/settings/src/standalone").exists()) {
            dir = dir.parentFile
        }
        val root = dir!!
        for (flavor in listOf("standalone", "store")) {
            val screen = File(
                root,
                "feature/settings/src/$flavor/java/dev/vic41148/somn/feature/settings/ui/SettingsScreen.kt"
            ).readText()
            assertThat(screen).contains("Lifecycle.Event.ON_RESUME")
            assertThat(screen).contains("viewModel.refreshHealthConnectStatus()")
        }
    }
}
