package dev.vic41148.somn.feature.alarm

import android.os.Build
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.domain.model.Alarm
import dev.vic41148.somn.core.domain.model.CaptchaType
import dev.vic41148.somn.feature.alarm.ui.needsFullScreenIntentPrompt
import org.junit.Test

/**
 * 5.5: full-screen intent permission gating across Android API levels and
 * per-alarm field preservation for vibration, gradual volume, and captcha.
 */
class AlarmPolishTest {

    @Test
    fun fullScreenIntentPromptAppliesOnlyOnApi34PlusWhenDenied() {
        assertThat(needsFullScreenIntentPrompt(Build.VERSION_CODES.O, false)).isFalse()
        assertThat(needsFullScreenIntentPrompt(Build.VERSION_CODES.TIRAMISU, false)).isFalse()
        assertThat(needsFullScreenIntentPrompt(Build.VERSION_CODES.UPSIDE_DOWN_CAKE, true)).isFalse()
        assertThat(needsFullScreenIntentPrompt(Build.VERSION_CODES.UPSIDE_DOWN_CAKE, false)).isTrue()
        assertThat(needsFullScreenIntentPrompt(36, false)).isTrue()
        assertThat(needsFullScreenIntentPrompt(36, true)).isFalse()
    }

    @Test
    fun alarmRetainsPerAlarmVibrationVolumeAndCaptchaFields() {
        val alarm = Alarm(
            id = 42L,
            hour = 6,
            minute = 45,
            vibrationEnabled = false,
            gradualVolumeSeconds = 90,
            captchaType = CaptchaType.SHAKE
        )
        assertThat(alarm.vibrationEnabled).isFalse()
        assertThat(alarm.gradualVolumeSeconds).isEqualTo(90)
        assertThat(alarm.captchaType).isEqualTo(CaptchaType.SHAKE)
    }
}
