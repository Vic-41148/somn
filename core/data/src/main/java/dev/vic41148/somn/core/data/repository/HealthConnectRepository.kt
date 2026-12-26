package dev.vic41148.somn.core.data.repository

import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SkinTemperatureRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import dev.vic41148.somn.core.domain.model.ExternalVitalsSnapshot
import dev.vic41148.somn.core.domain.model.HealthConnectStatus
import dev.vic41148.somn.core.domain.usecase.ActivityDeviation
import dev.vic41148.somn.core.health.HealthConnectAvailability
import dev.vic41148.somn.core.health.HealthConnectManager
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.reflect.KClass

/**
 * Maps between Health Connect's platform record types and Somn's own domain models.
 * `core:health`'s [HealthConnectManager] stays a pure SDK adapter, all Somn-specific
 * aggregation logic (HEALTH-01) lives here, one layer up, per the
 * "core:health is a pure adapter" architecture decision. Write-side sync policy
 * (HEALTH-02/04) lives in [HealthConnectSync], reached through [HealthConnectGatewayImpl].
 */
@Singleton
class HealthConnectRepository @Inject constructor(
    private val healthConnectManager: HealthConnectManager,
    private val sleepRepository: SleepRepository
) {

    /**
     * HEALTH-03: re-checked live on every call, never trust a cached "was connected" flag.
     * 3.4: AUTHORIZED means the required sleep permissions are granted; refusing the
     * optional vitals grant no longer reads as disconnected.
     */
    suspend fun getStatus(): HealthConnectStatus =
        when (healthConnectManager.availability()) {
            HealthConnectAvailability.AVAILABLE ->
                if (healthConnectManager.hasRequiredPermissions()) {
                    HealthConnectStatus.AUTHORIZED
                } else {
                    HealthConnectStatus.NOT_AUTHORIZED
                }
            HealthConnectAvailability.UPDATE_REQUIRED -> HealthConnectStatus.UPDATE_REQUIRED
            HealthConnectAvailability.NOT_INSTALLED -> HealthConnectStatus.UNAVAILABLE
        }

    suspend fun hasWriteSleepPermission(): Boolean =
        healthConnectManager.isAvailable() && healthConnectManager.hasWritePermission()

    suspend fun hasReadSleepPermission(): Boolean =
        healthConnectManager.isAvailable() && healthConnectManager.hasReadPermission(SleepSessionRecord::class)

    suspend fun hasRequiredPermissions(): Boolean =
        healthConnectManager.isAvailable() && healthConnectManager.hasRequiredPermissions()

    suspend fun hasOptionalVitalsPermissions(): Boolean =
        healthConnectManager.isAvailable() && healthConnectManager.hasOptionalVitalsPermissions()

    /** Permission set the settings UI requests first: sleep only (3.4). */
    val requiredPermissions: Set<String> get() = HealthConnectManager.REQUIRED_PERMISSIONS

    /** Optional vitals/activity set requested only when the user opts in (3.4). */
    val optionalVitalsPermissions: Set<String>
        get() = HealthConnectManager.OPTIONAL_VITALS_PERMISSIONS

    /**
     * R6: prior-day movement for the readiness "Yesterday's activity" contributor.
     * Each type (steps, exercise) checks its own read permission so partial grants degrade
     * cleanly instead of dropping everything (F-44).
     */
    suspend fun readPriorDayActivity(nowMillis: Long = System.currentTimeMillis()): ActivityDeviation? {
        if (!healthConnectManager.isAvailable()) return null
        val granted = healthConnectManager.getGrantedPermissions()
        val canReadSteps = HealthPermission.getReadPermission(StepsRecord::class) in granted
        val canReadExercise = HealthPermission.getReadPermission(ExerciseSessionRecord::class) in granted
        if (!canReadSteps && !canReadExercise) return null

        val zone = ZoneId.systemDefault()
        // Instant.atZone().toLocalDate() rather than LocalDate.ofInstant(), the latter is API
        // 34 and core:data runs on minSdk 26 without core-library desugaring.
        val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val dayStart = today.minusDays(1).atStartOfDay(zone).toInstant()
        val dayEnd = today.atStartOfDay(zone).toInstant()
        if (dayEnd <= dayStart) return ActivityDeviation()
        val steps = if (canReadSteps) {
            runCatching { healthConnectManager.readSteps(dayStart, dayEnd) }.getOrDefault(0)
        } else 0
        val activeMinutes = if (canReadExercise) {
            runCatching { healthConnectManager.readActiveMinutes(dayStart, dayEnd) }.getOrDefault(0)
        } else 0
        return ActivityDeviation(
            priorDaySteps = steps.takeIf { it > 0 },
            priorDayActiveMinutes = activeMinutes.takeIf { it > 0 }
        )
    }

    /** Hosted from a Composable via `rememberLauncherForActivityResult` to drive the OS permission sheet. */
    fun permissionsContract() = healthConnectManager.requestPermissionsContract()

    private suspend fun <T : Record> readIfPermitted(
        recordType: KClass<T>,
        granted: Set<String>,
        start: Instant,
        end: Instant
    ): List<T> {
        if (HealthPermission.getReadPermission(recordType) !in granted) return emptyList()
        return runCatching { healthConnectManager.readRecords(recordType, start, end) }
            .getOrDefault(emptyList())
    }

    /**
     * HEALTH-01: reads HR/HRV/SpO2/skin-temperature records each gated by its own read
     * permission (F-44), so granting a subset of vitals still syncs what is permitted.
     */
    suspend fun syncVitalsForSession(sessionId: Long, start: Instant, end: Instant) {
        if (!healthConnectManager.isAvailable()) return
        val granted = healthConnectManager.getGrantedPermissions()
        if (granted.isEmpty()) return

        val heartRateRecords = readIfPermitted(HeartRateRecord::class, granted, start, end)
        val hrvRecords = readIfPermitted(HeartRateVariabilityRmssdRecord::class, granted, start, end)
        val spo2Records = readIfPermitted(OxygenSaturationRecord::class, granted, start, end)
        val skinTempRecords = readIfPermitted(SkinTemperatureRecord::class, granted, start, end)

        val canReadHr = HealthPermission.getReadPermission(HeartRateRecord::class) in granted
        val (aggAvgHr, aggMinHr) = if (canReadHr) {
            healthConnectManager.aggregateHeartRate(start, end)
        } else null to null
        val bpmSamples = heartRateRecords.flatMap { it.samples }.map { it.beatsPerMinute.toFloat() }
        val avgHr = aggAvgHr ?: bpmSamples.takeIf { it.isNotEmpty() }?.average()?.toFloat()
        val restingHr = aggMinHr ?: bpmSamples.minOrNull()

        val hrvValues = hrvRecords.map { it.heartRateVariabilityMillis.toFloat() }
        val avgHrv = hrvValues.takeIf { it.isNotEmpty() }?.average()?.toFloat()

        val spo2Values = spo2Records.map { it.percentage.value.toFloat() }
        val avgSpo2 = spo2Values.takeIf { it.isNotEmpty() }?.average()?.toFloat()
        val minSpo2 = spo2Values.minOrNull()

        // Skin temperature combines baseline plus recorded deltas when both exist.
        val skinTempValues = skinTempRecords.mapNotNull { record ->
            val base = record.baseline?.inCelsius ?: return@mapNotNull null
            if (record.deltas.isEmpty()) {
                base.toFloat()
            } else {
                (base + record.deltas.map { it.delta.inCelsius }.average()).toFloat()
            }
        }
        val avgSkinTemp = skinTempValues.takeIf { it.isNotEmpty() }?.average()?.toFloat()

        val sourceApp = heartRateRecords.firstOrNull()?.metadata?.dataOrigin?.packageName
            ?: hrvRecords.firstOrNull()?.metadata?.dataOrigin?.packageName
            ?: spo2Records.firstOrNull()?.metadata?.dataOrigin?.packageName
            ?: skinTempRecords.firstOrNull()?.metadata?.dataOrigin?.packageName

        val snapshot = ExternalVitalsSnapshot(
            sessionId = sessionId,
            avgHeartRateBpm = avgHr,
            restingHeartRateBpm = restingHr,
            avgHeartRateVariabilityMs = avgHrv,
            avgSpo2Percent = avgSpo2,
            minSpo2Percent = minSpo2,
            avgSkinTemperatureCelsius = avgSkinTemp,
            sourceApp = sourceApp
        )

        if (snapshot.hasAnyData) {
            sleepRepository.upsertExternalVitals(snapshot)
        }
    }

    /**
     * 4.7 (F09): reads raw timestamped HR and HRV samples for retrospective
     * epoch-level confidence fusion. Returns empty when unavailable or unpermitted.
     */
    suspend fun readTimestampedVitalsForSession(
        start: Instant,
        end: Instant
    ): List<dev.vic41148.somn.core.domain.usecase.TimestampedVitalSample> {
        if (!healthConnectManager.isAvailable()) return emptyList()
        val granted = healthConnectManager.getGrantedPermissions()
        if (granted.isEmpty()) return emptyList()

        val hrRecords = readIfPermitted(HeartRateRecord::class, granted, start, end)
        val hrvRecords = readIfPermitted(HeartRateVariabilityRmssdRecord::class, granted, start, end)
        val samples = mutableListOf<dev.vic41148.somn.core.domain.usecase.TimestampedVitalSample>()
        for (record in hrRecords) {
            for (sample in record.samples) {
                samples.add(
                    dev.vic41148.somn.core.domain.usecase.TimestampedVitalSample(
                        timestampMillis = sample.time.toEpochMilli(),
                        heartRateBpm = sample.beatsPerMinute.toFloat()
                    )
                )
            }
        }
        for (record in hrvRecords) {
            samples.add(
                dev.vic41148.somn.core.domain.usecase.TimestampedVitalSample(
                    timestampMillis = record.time.toEpochMilli(),
                    hrvRmssdMs = record.heartRateVariabilityMillis.toFloat()
                )
            )
        }
        return samples
    }

}
