package dev.vic41148.somn.core.data.repository

import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import dev.vic41148.somn.core.domain.model.SleepStage
import dev.vic41148.somn.core.health.HealthConnectManager
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/** One sleep record already in Health Connect (any source), reduced to what sync needs. */
data class ExistingSleepWindow(
    val recordId: String,
    val clientRecordId: String?,
    val startMillis: Long,
    val endMillis: Long,
    val packageName: String?,
)

/** One stage window prepared for insert, in domain terms (the adapter maps to SDK types). */
data class PreparedStage(
    val startMillis: Long,
    val endMillis: Long,
    val stage: SleepStage,
)

/** A Somn night ready to insert, carrying the stable client identity that makes retries idempotent. */
data class PreparedSleepRecord(
    val startMillis: Long,
    val endMillis: Long,
    val startOffsetTotalSeconds: Int,
    val endOffsetTotalSeconds: Int,
    val stages: List<PreparedStage>,
    val clientRecordId: String,
    val clientRecordVersion: Long,
    val title: String,
)

/**
 * The Health Connect surface [HealthConnectSync] needs, behind an interface so sync logic
 * can be tested against a fake. The real adapter stays a thin SDK mapping over
 * [HealthConnectManager] (core:health stays a pure adapter; all sync policy lives in
 * [HealthConnectSync]).
 */
interface HealthConnectGateway {
    suspend fun isAuthorized(): Boolean

    /** Reads external vitals for the window and stores the night's aggregate. No-op when not authorized. */
    suspend fun syncVitals(sessionId: Long, startMillis: Long, endMillis: Long)

    /** Sleep records overlapping the query window, every source included. */
    suspend fun readSleepWindows(startMillis: Long, endMillis: Long): List<ExistingSleepWindow>

    /**
     * Inserts (upserts by clientRecordId) one record and returns its Health Connect ID.
     * @throws IllegalStateException when the insert returns no ID.
     */
    suspend fun insertSleepRecord(record: PreparedSleepRecord): String

    /** Deletes a sleep record by its stable clientRecordId (tombstone reconciliation, #114). */
    suspend fun deleteByClientRecordId(clientRecordId: String) {}
}

@Singleton
class HealthConnectGatewayImpl @Inject constructor(
    private val healthConnectManager: HealthConnectManager,
    private val healthConnectRepository: HealthConnectRepository,
) : HealthConnectGateway {

    override suspend fun isAuthorized(): Boolean =
        healthConnectRepository.hasWriteSleepPermission()

    override suspend fun syncVitals(sessionId: Long, startMillis: Long, endMillis: Long) {
        healthConnectRepository.syncVitalsForSession(
            sessionId = sessionId,
            start = Instant.ofEpochMilli(startMillis),
            end = Instant.ofEpochMilli(endMillis),
        )
    }

    override suspend fun readSleepWindows(startMillis: Long, endMillis: Long): List<ExistingSleepWindow> {
        if (!healthConnectRepository.hasReadSleepPermission()) return emptyList()
        val records = healthConnectManager.readRecords(
            SleepSessionRecord::class,
            Instant.ofEpochMilli(startMillis),
            Instant.ofEpochMilli(endMillis),
        )
        return records.map { record ->
            ExistingSleepWindow(
                recordId = record.metadata.id,
                clientRecordId = record.metadata.clientRecordId,
                startMillis = record.startTime.toEpochMilli(),
                endMillis = record.endTime.toEpochMilli(),
                packageName = record.metadata.dataOrigin.packageName,
            )
        }
    }

    override suspend fun insertSleepRecord(record: PreparedSleepRecord): String {
        val sleepRecord = SleepSessionRecord(
            startTime = Instant.ofEpochMilli(record.startMillis),
            startZoneOffset = java.time.ZoneOffset.ofTotalSeconds(record.startOffsetTotalSeconds),
            endTime = Instant.ofEpochMilli(record.endMillis),
            endZoneOffset = java.time.ZoneOffset.ofTotalSeconds(record.endOffsetTotalSeconds),
            title = record.title,
            stages = record.stages.map { window ->
                SleepSessionRecord.Stage(
                    startTime = Instant.ofEpochMilli(window.startMillis),
                    endTime = Instant.ofEpochMilli(window.endMillis),
                    stage = window.stage.toHealthConnectStageType(),
                )
            },
            metadata = Metadata.autoRecorded(
                device = Device(type = Device.TYPE_PHONE),
                clientRecordId = record.clientRecordId,
                clientRecordVersion = record.clientRecordVersion,
            ),
        )
        return healthConnectManager.insertRecords(listOf(sleepRecord)).firstOrNull()
            ?: throw IllegalStateException("Health Connect insert returned no record ID")
    }

    override suspend fun deleteByClientRecordId(clientRecordId: String) {
        healthConnectManager.deleteRecordByClientId(SleepSessionRecord::class, clientRecordId)
    }

    private fun SleepStage.toHealthConnectStageType(): Int = when (this) {
        SleepStage.AWAKE -> SleepSessionRecord.STAGE_TYPE_AWAKE
        SleepStage.LIGHT -> SleepSessionRecord.STAGE_TYPE_LIGHT
        SleepStage.DEEP -> SleepSessionRecord.STAGE_TYPE_DEEP
        SleepStage.REM -> SleepSessionRecord.STAGE_TYPE_REM
        SleepStage.UNKNOWN -> SleepSessionRecord.STAGE_TYPE_UNKNOWN
    }
}
