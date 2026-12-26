package dev.vic41148.somn.core.health

import androidx.health.connect.client.HealthConnectClient
import org.junit.Assert.assertEquals
import org.junit.Test

class HealthConnectAvailabilityTest {

    @Test
    fun `SDK_AVAILABLE maps to AVAILABLE`() {
        assertEquals(
            HealthConnectAvailability.AVAILABLE,
            availabilityForSdkStatus(HealthConnectClient.SDK_AVAILABLE)
        )
    }

    @Test
    fun `provider update required maps to UPDATE_REQUIRED not NOT_INSTALLED`() {
        assertEquals(
            HealthConnectAvailability.UPDATE_REQUIRED,
            availabilityForSdkStatus(HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED)
        )
    }

    @Test
    fun `SDK_UNAVAILABLE maps to NOT_INSTALLED`() {
        assertEquals(
            HealthConnectAvailability.NOT_INSTALLED,
            availabilityForSdkStatus(HealthConnectClient.SDK_UNAVAILABLE)
        )
    }

    @Test
    fun `unknown status codes map to NOT_INSTALLED`() {
        assertEquals(
            HealthConnectAvailability.NOT_INSTALLED,
            availabilityForSdkStatus(0)
        )
        assertEquals(
            HealthConnectAvailability.NOT_INSTALLED,
            availabilityForSdkStatus(999)
        )
    }
}
