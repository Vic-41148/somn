package dev.vic41148.somn.feature.alarm.captcha.tasks

import android.content.Intent
import android.nfc.NfcAdapter
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Test

/**
 * Regression tests for F-10: NFC tag discovery intents delivered to MainActivity (while hosting
 * the in-app alarm_firing route) or AlarmActivity must unlock the active NFCCaptchaTask.
 */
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

            val handled = NfcAlarmDispatch.handleAction(action)
            assertThat(handled).isTrue()
            assertThat(task.isComplete()).isTrue()
        }
    }

    @Test
    fun nonNfcAction_doesNotUnlockTask() {
        val task = NFCCaptchaTask()
        NfcAlarmDispatch.setActiveTask(task)

        assertThat(NfcAlarmDispatch.handleAction(Intent.ACTION_MAIN)).isFalse()
        assertThat(NfcAlarmDispatch.handleAction(null)).isFalse()
        assertThat(task.isComplete()).isFalse()
    }

    @Test
    fun clearedActiveTask_ignoresNfcActionWithoutFallbackAndUsesFallbackWhenProvided() {
        val task = NFCCaptchaTask()
        NfcAlarmDispatch.setActiveTask(task)
        NfcAlarmDispatch.setActiveTask(null)

        assertThat(NfcAlarmDispatch.handleAction(NfcAdapter.ACTION_TAG_DISCOVERED)).isFalse()
        assertThat(task.isComplete()).isFalse()

        val fallback = NFCCaptchaTask()
        assertThat(NfcAlarmDispatch.handleAction(NfcAdapter.ACTION_TAG_DISCOVERED, fallback)).isTrue()
        assertThat(fallback.isComplete()).isTrue()
    }
}
