package dev.vic41148.somn.feature.alarm.captcha.tasks

import android.content.Intent
import android.nfc.NfcAdapter
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Regression tests for F-10: NFC tag discovery intents delivered to MainActivity (while hosting
 * the in-app alarm_firing route) or AlarmActivity must unlock the active NFCCaptchaTask.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NfcAlarmDispatchTest {

    @After
    fun tearDown() {
        NfcAlarmDispatch.setActiveTask(null)
    }

    @Test
    fun tagDiscoveryActions_unlockActiveNfcTask() {
        val actions = listOf(
            NfcAdapter.ACTION_NDEF_DISCOVERED,
            NfcAdapter.ACTION_TAG_DISCOVERED,
            NfcAdapter.ACTION_TECH_DISCOVERED
        )
        for (action in actions) {
            val task = NFCCaptchaTask()
            NfcAlarmDispatch.setActiveTask(task)
            assertThat(task.isComplete()).isFalse()

            val handled = NfcAlarmDispatch.handleIntent(Intent(action))
            assertThat(handled).isTrue()
            assertThat(task.isComplete()).isTrue()
        }
    }

    @Test
    fun nonNfcIntent_doesNotUnlockTask() {
        val task = NFCCaptchaTask()
        NfcAlarmDispatch.setActiveTask(task)

        assertThat(NfcAlarmDispatch.handleIntent(Intent(Intent.ACTION_MAIN))).isFalse()
        assertThat(task.isComplete()).isFalse()
    }

    @Test
    fun clearedActiveTask_ignoresNfcIntentWithoutFallback() {
        val task = NFCCaptchaTask()
        NfcAlarmDispatch.setActiveTask(task)
        NfcAlarmDispatch.setActiveTask(null)

        assertThat(NfcAlarmDispatch.handleIntent(Intent(NfcAdapter.ACTION_TAG_DISCOVERED))).isFalse()
        assertThat(task.isComplete()).isFalse()
    }
}
