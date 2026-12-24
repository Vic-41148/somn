package dev.vic41148.somn.core.data.repository

import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.SkinTemperatureRecord
import dev.vic41148.somn.core.domain.model.ExternalVitalsSnapshot
import dev.vic41148.somn.core.domain.model.HealthConnectStatus
import dev.vic41148.somn.core.domain.usecase.ActivityDeviation
import dev.vic41148.somn.core.health.HealthConnectManager
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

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

    /** HEALTH-03: re-checked live on every call, never trust a cached "was connected" flag. */
    suspend fun getStatus(): HealthConnectStatus {
        if (!healthConnectManager.isAvailable()) return HealthConnectStatus.UNAVAILABLE
        return if (healthConnectManager.hasAllPermissions()) {
            HealthConnectStatus.AUTHORIZED
        } else {
            HealthConnectStatus.NOT_AUTHORIZED
        }
    }

    /** Permission set the settings UI's launcher requests via [permissionsContract]. */
    val requiredPermissions: Set<String> get() = HealthConnectManager.ALL_PERMISSIONS

    /**
     * R6: prior-day movement for the readiness "Yesterday's activity" contributor.
     * Full prior calendar day in the device's zone, steps + exercise-session minutes.
     * Null (not zero) when Health Connect is not authorized, so readiness degrades to
     * sleep signals rather than scoring missing activity as a quiet day.
     */
    suspend fun readPriorDayActivity(nowMillis: Long = System.currentTimeMillis()): ActivityDeviation? {
        if (getStatus() != HealthConnectStatus.AUTHORIZED) return null
        val zone = ZoneId.systemDefault()
        // Instant.atZone().toLocalDate() rather than LocalDate.ofInstant(), the latter is API
        // 34 and core:data runs on minSdk 26 without core-library desugaring.
        val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val dayStart = today.minusDays(1).atStartOfDay(zone).toInstant()
        val dayEnd = today.atStartOfDay(zone).toInstant()
        if (dayEnd <= dayStart) return ActivityDeviation()
        val steps = healthConnectManager.readSteps(dayStart, dayEnd)
        val activeMinutes = healthConnectManager.readActiveMinutes(dayStart, dayEnd)
        return ActivityDeviation(
            priorDaySteps = steps.takeIf { it > 0 },
            priorDayActiveMinutes = activeMinutes.takeIf { it > 0 }
        )
    }

    /** Hosted from a Composable via `rememberLauncherForActivityResult` to drive the OS permission sheet. */
    fun permissionsContract() = healthConnectManager.requestPermissionsContract()

    /**
     * HEALTH-01: reads HR/HRV/SpO2/skin-temperature records any source wrote in [start, end)
     * and stores the night's aggregate. No-ops (rather than throwing) when not authorized,
     * a revoked grant should degrade silently, not break session completion.
     */
    suspend fun syncVitalsForSession(sessionId: Long, start: Instant, end: Instant) {
        if (getStatus() != HealthConnectStatus.AUTHORIZED) return

        val heartRateRecords = healthConnectManager.readRecords(HeartRateRecord::class, start, end)
        val hrvRecords = healthConnectManager.readRecords(HeartRateVariabilityRmssdRecord::class, start, end)
        val spo2Records = healthConnectManager.readRecords(OxygenSaturationRecord::class, start, end)
        val skinTempRecords = healthConnectManager.readRecords(SkinTemperatureRecord::class, start, end)

        val bpmSamples = heartRateRecords.flatMap { it.samples }.map { it.beatsPerMinute.toFloat() }
        val avgHr = bpmSamples.takeIf { it.isNotEmpty() }?.average()?.toFloat()
        val restingHr = bpmSamples.minOrNull()

        val hrvValues = hrvRecords.map { it.heartRateVariabilityMillis.toFloat() }
        val avgHrv = hrvValues.takeIf { it.isNotEmpty() }?.average()?.toFloat()

        val spo2Values = spo2Records.map { it.percentage.value.toFloat() }
        val avgSpo2 = spo2Values.takeIf { it.isNotEmpty() }?.average()?.toFloat()
        val minSpo2 = spo2Values.minOrNull()

        // Temperature's Kotlin property is `inCelsius`, its getter carries @JvmName("getCelsius"),
        // so `.getCelsius()` and `.celsius` both fail from Kotlin (the latter is the companion's
        // factory function, not a property). baseline is nullable, hence mapNotNull.
        val skinTempValues = skinTempRecords.mapNotNull { it.baseline?.inCelsius?.toFloat() }
        val avgSkinTemp = skinTempValues.takeIf { it.isNotEmpty() }?.average()?.toFloat()

        val sourceApp = heartRateRecords.firstOrNull()?.metadata?.dataOrigin?.packageName
            ?: hrvRecords.firstOrNull()?.metadata?.dataOrigin?.packageName
            ?: spo2Records.firstOrNull()?.metadata?.dataOrigin?.packageName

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

}
