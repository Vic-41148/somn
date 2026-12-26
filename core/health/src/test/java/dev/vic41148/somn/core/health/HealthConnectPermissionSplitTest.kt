package dev.vic41148.somn.core.health

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 3.4 (#114 PR A): sleep sync must not demand wearable vitals. The required set
 * is sleep read+write only; heart rate, HRV, SpO2, skin temperature, steps and
 * exercise are a separate optional grant the user can refuse without losing
 * sleep sync. The split must still partition the full manifest set exactly.
 */
class HealthConnectPermissionSplitTest {

    @Test
    fun requiredPermissionsAreSleepReadAndWriteOnly() {
        assertEquals(
            setOf(
                "android.permission.health.READ_SLEEP",
                "android.permission.health.WRITE_SLEEP"
            ),
            HealthConnectManager.REQUIRED_PERMISSIONS
        )
    }

    @Test
    fun optionalVitalsPermissionsAreTheSixNonSleepReads() {
        assertEquals(
            setOf(
                "android.permission.health.READ_HEART_RATE",
                "android.permission.health.READ_HEART_RATE_VARIABILITY",
                "android.permission.health.READ_OXYGEN_SATURATION",
                "android.permission.health.READ_SKIN_TEMPERATURE",
                "android.permission.health.READ_STEPS",
                "android.permission.health.READ_EXERCISE"
            ),
            HealthConnectManager.OPTIONAL_VITALS_PERMISSIONS
        )
    }

    @Test
    fun requiredAndOptionalPartitionAllPermissions() {
        val required = HealthConnectManager.REQUIRED_PERMISSIONS
        val optional = HealthConnectManager.OPTIONAL_VITALS_PERMISSIONS

        assertTrue(
            "required and optional must be disjoint: ${required intersect optional}",
            (required intersect optional).isEmpty()
        )
        assertEquals(HealthConnectManager.ALL_PERMISSIONS, required + optional)
    }

    @Test
    fun readPermissionsAreRequiredReadsPlusOptionalVitals() {
        assertEquals(
            HealthConnectManager.READ_PERMISSIONS,
            HealthConnectManager.OPTIONAL_VITALS_PERMISSIONS +
                "android.permission.health.READ_SLEEP"
        )
    }
}
