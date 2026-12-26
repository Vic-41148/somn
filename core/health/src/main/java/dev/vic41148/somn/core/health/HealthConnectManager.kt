package dev.vic41148.somn.core.health

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SkinTemperatureRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.reflect.KClass

/**
 * Thin wrapper over the Health Connect SDK, permission set, client lifecycle, raw record
 * read/insert. Deliberately platform-typed (returns HC `Record` subtypes), mapping to Somn's
 * own domain models happens one layer up in `core:data`'s `HealthConnectRepository`, per the
 * "core:health is a pure adapter" architecture decision, no Room/domain knowledge here.
 */
@Singleton
open class HealthConnectManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    companion object {
        /** HEALTH-01: external vitals a paired wearable wrote. HEALTH-04: existing sleep records, to detect dupes. */
        val READ_PERMISSIONS: Set<String> = setOf(
            HealthPermission.getReadPermission(HeartRateRecord::class),
            HealthPermission.getReadPermission(HeartRateVariabilityRmssdRecord::class),
            HealthPermission.getReadPermission(OxygenSaturationRecord::class),
            HealthPermission.getReadPermission(SkinTemperatureRecord::class),
            HealthPermission.getReadPermission(SleepSessionRecord::class),
            HealthPermission.getReadPermission(StepsRecord::class),
            HealthPermission.getReadPermission(ExerciseSessionRecord::class)
        )

        /** HEALTH-02: write completed Somn sessions to Health Connect. */
        val WRITE_PERMISSIONS: Set<String> = setOf(
            HealthPermission.getWritePermission(SleepSessionRecord::class)
        )

        /**
         * 3.4 (#114 PR A): sleep sync needs only sleep read+write. Requesting the
         * whole bundle up front made granting wearable vitals the price of syncing
         * sleep, so the sets split here and each group is asked for separately.
         */
        val REQUIRED_PERMISSIONS: Set<String> = setOf(
            HealthPermission.getReadPermission(SleepSessionRecord::class),
            HealthPermission.getWritePermission(SleepSessionRecord::class)
        )

        /** Optional extras - wearable vitals and activity - never required for sleep sync. */
        val OPTIONAL_VITALS_PERMISSIONS: Set<String> = setOf(
            HealthPermission.getReadPermission(HeartRateRecord::class),
            HealthPermission.getReadPermission(HeartRateVariabilityRmssdRecord::class),
            HealthPermission.getReadPermission(OxygenSaturationRecord::class),
            HealthPermission.getReadPermission(SkinTemperatureRecord::class),
            HealthPermission.getReadPermission(StepsRecord::class),
            HealthPermission.getReadPermission(ExerciseSessionRecord::class)
        )

        val ALL_PERMISSIONS: Set<String> = READ_PERMISSIONS + WRITE_PERMISSIONS
    }

    /** True when the Health Connect provider (platform-builtin on 14+, or the standalone app pre-14) is installed and current. */
    open fun isAvailable(): Boolean = availability() == HealthConnectAvailability.AVAILABLE

    /** Provider state from the SDK status code, kept distinct so "update required" never reads as "not installed". */
    open fun availability(): HealthConnectAvailability =
        availabilityForSdkStatus(HealthConnectClient.getSdkStatus(context))

    private fun clientOrNull(): HealthConnectClient? =
        if (isAvailable()) HealthConnectClient.getOrCreate(context) else null

    /**
     * HEALTH-03: re-checks the actual OS-granted permission set on every call rather than caching
     * a stale "was granted once" flag, the user can revoke Health Connect access at any time from
     * system settings, entirely outside Somn's control.
     */
    open suspend fun getGrantedPermissions(): Set<String> {
        val client = clientOrNull() ?: return emptySet()
        return runCatching { client.permissionController.getGrantedPermissions() }.getOrDefault(emptySet())
    }

    open suspend fun hasReadPermission(recordType: KClass<out Record>): Boolean =
        HealthPermission.getReadPermission(recordType) in getGrantedPermissions()

    open suspend fun hasAllPermissions(): Boolean =
        getGrantedPermissions().containsAll(ALL_PERMISSIONS)

    /** 3.4: sleep read+write granted - sleep sync is fully authorized without vitals. */
    open suspend fun hasRequiredPermissions(): Boolean =
        getGrantedPermissions().containsAll(REQUIRED_PERMISSIONS)

    /** 3.4: every optional vitals/activity read granted. */
    open suspend fun hasOptionalVitalsPermissions(): Boolean =
        getGrantedPermissions().containsAll(OPTIONAL_VITALS_PERMISSIONS)

    open suspend fun hasWritePermission(): Boolean =
        getGrantedPermissions().containsAll(WRITE_PERMISSIONS)

    /** [ActivityResultContract] for the Health Connect permission request flow, hosted from a Composable/Activity. */
    fun requestPermissionsContract() = PermissionController.createRequestPermissionResultContract()

    open suspend fun <T : Record> readRecords(recordType: KClass<T>, start: Instant, end: Instant): List<T> {
        val client = clientOrNull() ?: return emptyList()
        return collectAllPages { token ->
            val response = client.readRecords(
                ReadRecordsRequest(
                    recordType = recordType,
                    timeRangeFilter = TimeRangeFilter.between(start, end),
                    pageToken = token
                )
            )
            response.records to response.pageToken
        }
    }

    /**
     * R6: total steps any source recorded in [start, end), Health Connect stores steps as
     * per-interval records, so the day's total is the sum of each interval's count.
     */
    open suspend fun readSteps(start: Instant, end: Instant): Int =
        readRecords(StepsRecord::class, start, end).sumOf { it.count.toInt() }

    /**
     * R6: active minutes in [start, end) from exercise sessions that started in the window.
     * ExerciseSessionRecords carry explicit start/end times, so summing their durations avoids
     * the alpha-status aggregate-metric API entirely, only sessions begun inside the window
     * count, so a session straddling midnight cannot double-count into two days.
     */
    open suspend fun readActiveMinutes(start: Instant, end: Instant): Int =
        readRecords(ExerciseSessionRecord::class, start, end)
            .filter { it.startTime >= start && it.startTime < end }
            .sumOf { java.time.Duration.between(it.startTime, it.endTime).toMinutes().coerceAtLeast(0L).toInt() }

    /** Returns the Health Connect-assigned record IDs of the inserted records, in the same order. */
    suspend fun insertRecords(records: List<Record>): List<String> {
        val client = clientOrNull() ?: return emptyList()
        return client.insertRecords(records).recordIdsList
    }

    open suspend fun deleteRecord(recordType: KClass<out Record>, recordId: String) {
        val client = clientOrNull() ?: return
        client.deleteRecords(recordType = recordType, recordIdsList = listOf(recordId), clientRecordIdsList = emptyList())
    }

    /** 4.2 (#114): deletes a Health Connect record by its stable clientRecordId. */
    open suspend fun deleteRecordByClientId(recordType: KClass<out Record>, clientRecordId: String) {
        val client = clientOrNull() ?: return
        client.deleteRecords(
            recordType = recordType,
            recordIdsList = emptyList(),
            clientRecordIdsList = listOf(clientRecordId)
        )
    }

    /** 4.2 (#114): aggregates average and minimum heart rate over [start, end). */
    open suspend fun aggregateHeartRate(start: Instant, end: Instant): Pair<Float?, Float?> {
        val client = clientOrNull() ?: return null to null
        val result = runCatching {
            client.aggregate(
                AggregateRequest(
                    metrics = setOf(HeartRateRecord.BPM_AVG, HeartRateRecord.BPM_MIN),
                    timeRangeFilter = TimeRangeFilter.between(start, end)
                )
            )
        }.getOrNull() ?: return null to null
        return result[HeartRateRecord.BPM_AVG]?.toFloat() to result[HeartRateRecord.BPM_MIN]?.toFloat()
    }
}

/** Provider states the SDK status codes collapse to. Unknown codes read as not installed. */
enum class HealthConnectAvailability {
    AVAILABLE,
    UPDATE_REQUIRED,
    NOT_INSTALLED
}

internal fun availabilityForSdkStatus(status: Int): HealthConnectAvailability = when (status) {
    HealthConnectClient.SDK_AVAILABLE -> HealthConnectAvailability.AVAILABLE
    HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED ->
        HealthConnectAvailability.UPDATE_REQUIRED
    else -> HealthConnectAvailability.NOT_INSTALLED
}

/**
 * Exhaustively follows [pageToken] across Health Connect record pages (F-44), stopping if
 * the provider returns null, empty, or an already-seen token.
 */
internal suspend fun <T : Any> collectAllPages(
    fetchPage: suspend (pageToken: String?) -> Pair<List<T>, String?>
): List<T> {
    val all = mutableListOf<T>()
    var token: String? = null
    val seenTokens = mutableSetOf<String>()
    do {
        val (records, nextToken) = fetchPage(token)
        all += records
        token = nextToken?.takeIf { it.isNotEmpty() && seenTokens.add(it) }
    } while (token != null)
    return all
}
