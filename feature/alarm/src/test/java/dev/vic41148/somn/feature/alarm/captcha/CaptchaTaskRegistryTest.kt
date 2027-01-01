package dev.vic41148.somn.feature.alarm.captcha

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Covers [CaptchaTaskRegistry.resolveTask], the shared per-alarm-vs-global precedence used by
 * both [dev.vic41148.somn.feature.alarm.ui.AlarmActivity] and the in-app firing screen.
 */
class CaptchaTaskRegistryTest {

    private data class ResolveCase(
        val perAlarm: String,
        val global: String,
        val qrValue: String? = null,
        val nfcAvailable: Boolean = true,
        val qrCameraAvailable: Boolean = true,
        val expectedId: String
    )

    @Test
    fun resolveTask_perAlarmAndGlobalPrecedence() {
        val cases = listOf(
            ResolveCase(perAlarm = "MATH", global = "shake", expectedId = "math"),
            ResolveCase(perAlarm = "SHAKE", global = "math", expectedId = "shake"),
            ResolveCase(perAlarm = "QR_SCAN", global = "math", qrValue = "https://example.com/wake", expectedId = "qrcode"),
            ResolveCase(perAlarm = "QR_SCAN", global = "math", qrValue = null, expectedId = "math"),
            ResolveCase(perAlarm = "NONE", global = "shake", expectedId = "shake"),
            ResolveCase(perAlarm = "TOTALLY_UNKNOWN", global = "shake", expectedId = "shake"),
            ResolveCase(perAlarm = "NONE", global = "sequence", expectedId = "sequence"),
            ResolveCase(perAlarm = "NONE", global = "nfc", expectedId = "nfc"),
            ResolveCase(perAlarm = "NFC", global = "math", expectedId = "nfc")
        )
        for (case in cases) {
            val task = CaptchaTaskRegistry.resolveTask(
                perAlarmType = case.perAlarm,
                globalTaskId = case.global,
                qrCodeValue = case.qrValue,
                nfcAvailable = case.nfcAvailable,
                qrCameraAvailable = case.qrCameraAvailable
            )
            assertThat(task?.id).isEqualTo(case.expectedId)
        }
    }

    @Test
    fun resolveTask_nfcAndQrHardwareAndPermissionFallbacks() {
        val cases = listOf(
            ResolveCase(perAlarm = "NFC", global = "shake", nfcAvailable = false, expectedId = "shake"),
            ResolveCase(perAlarm = "NFC", global = "nfc", nfcAvailable = false, expectedId = "math"),
            ResolveCase(perAlarm = "NONE", global = "nfc", nfcAvailable = false, expectedId = "math"),
            ResolveCase(
                perAlarm = "QR_SCAN",
                global = "shake",
                qrValue = "https://example.com/wake",
                qrCameraAvailable = false,
                expectedId = "math"
            ),
            ResolveCase(
                perAlarm = "NONE",
                global = "qrcode",
                qrValue = "https://example.com/wake",
                qrCameraAvailable = false,
                expectedId = "math"
            ),
            ResolveCase(
                perAlarm = "QR_SCAN",
                global = "math",
                qrValue = "https://example.com/wake",
                qrCameraAvailable = true,
                expectedId = "qrcode"
            ),
            ResolveCase(
                perAlarm = "NFC",
                global = "qrcode",
                qrValue = "https://example.com/wake",
                nfcAvailable = false,
                qrCameraAvailable = false,
                expectedId = "math"
            ),
            ResolveCase(
                perAlarm = "NFC",
                global = "qrcode",
                qrValue = null,
                nfcAvailable = false,
                expectedId = "math"
            )
        )
        for (case in cases) {
            val task = CaptchaTaskRegistry.resolveTask(
                perAlarmType = case.perAlarm,
                globalTaskId = case.global,
                qrCodeValue = case.qrValue,
                nfcAvailable = case.nfcAvailable,
                qrCameraAvailable = case.qrCameraAvailable
            )
            assertThat(task?.id).isEqualTo(case.expectedId)
        }
    }

    @Test
    fun resolveTask_resetsStateBetweenCalls() {
        val first = CaptchaTaskRegistry.resolveTask("MATH", "math", null)
        val second = CaptchaTaskRegistry.resolveTask("MATH", "math", null)
        assertThat(first).isSameInstanceAs(second)
        assertThat(first?.isComplete()).isFalse()
    }

    @Test
    fun hardwareUsabilityAndNfcLatchPredicates() {
        assertThat(CaptchaTaskRegistry.nfcUsable(hasNfcFeature = true, nfcEnabled = false)).isFalse()
        assertThat(CaptchaTaskRegistry.nfcUsable(hasNfcFeature = true, nfcEnabled = true)).isTrue()
        assertThat(CaptchaTaskRegistry.nfcUsable(hasNfcFeature = false, nfcEnabled = true)).isFalse()

        assertThat(CaptchaTaskRegistry.qrUsable(qrCodeValue = null, cameraPermissionGranted = true)).isFalse()
        assertThat(
            CaptchaTaskRegistry.qrUsable(qrCodeValue = "https://example.com/wake", cameraPermissionGranted = false)
        ).isFalse()
        assertThat(
            CaptchaTaskRegistry.qrUsable(qrCodeValue = "https://example.com/wake", cameraPermissionGranted = true)
        ).isTrue()

        assertThat(CaptchaTaskRegistry.nfcLatchToMathRequired(nfcEnabled = false)).isTrue()
        assertThat(CaptchaTaskRegistry.nfcLatchToMathRequired(nfcEnabled = true)).isFalse()
    }
}
