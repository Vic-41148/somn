package dev.vic41148.somn.feature.alarm.captcha.tasks

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.nfc.NfcAdapter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Coordinates NFC foreground dispatch and tag-intent delivery for whichever Activity is
 * currently hosting [NFCCaptchaTask] ([AlarmActivity] or [MainActivity]'s `alarm_firing`
 * route) so in-app alarm dismissal can never get stuck waiting for NFC tags (F-10).
 */
object NfcAlarmDispatch {

    private val _activeTask = MutableStateFlow<NFCCaptchaTask?>(null)
    val activeTask: StateFlow<NFCCaptchaTask?> = _activeTask.asStateFlow()

    fun setActiveTask(task: NFCCaptchaTask?) {
        _activeTask.value = task
    }

    internal fun isNfcTagAction(action: String?): Boolean {
        if (action == null) return false
        return action == NfcAdapter.ACTION_NDEF_DISCOVERED ||
            action == NfcAdapter.ACTION_TAG_DISCOVERED ||
            action == NfcAdapter.ACTION_TECH_DISCOVERED
    }

    fun isNfcTagIntent(intent: Intent?): Boolean = isNfcTagAction(intent?.action)

    internal fun handleAction(action: String?, fallbackTask: NFCCaptchaTask? = null): Boolean {
        if (!isNfcTagAction(action)) return false
        val target = _activeTask.value ?: fallbackTask ?: return false
        target.onTagDiscovered()
        return true
    }

    /**
     * Delivers an NFC discovery intent to the currently active [NFCCaptchaTask] (or
     * [fallbackTask] if provided). Returns true when an NFC intent was consumed.
     */
    fun handleIntent(intent: Intent?, fallbackTask: NFCCaptchaTask? = null): Boolean =
        handleAction(intent?.action, fallbackTask)

    fun enableForegroundDispatch(activity: Activity): Boolean {
        val adapter = NfcAdapter.getDefaultAdapter(activity) ?: return false
        if (!adapter.isEnabled) return false
        val intent = Intent(activity, activity.javaClass).apply {
            action = NfcAdapter.ACTION_NDEF_DISCOVERED
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            activity,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )
        return try {
            adapter.enableForegroundDispatch(activity, pendingIntent, null, null)
            true
        } catch (_: IllegalStateException) {
            false
        }
    }

    fun disableForegroundDispatch(activity: Activity) {
        runCatching { NfcAdapter.getDefaultAdapter(activity)?.disableForegroundDispatch(activity) }
    }

    internal tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
}
