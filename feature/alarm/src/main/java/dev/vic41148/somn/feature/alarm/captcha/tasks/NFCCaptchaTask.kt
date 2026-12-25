package dev.vic41148.somn.feature.alarm.captcha.tasks

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.nfc.NfcAdapter
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Nfc
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import dev.vic41148.somn.feature.alarm.R
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.vic41148.somn.feature.alarm.captcha.CaptchaTask
import dev.vic41148.somn.feature.alarm.captcha.CaptchaTaskRegistry
import dev.vic41148.somn.feature.alarm.captcha.tasks.NfcAlarmDispatch.findActivity
import kotlinx.coroutines.delay

class NFCCaptchaTask : CaptchaTask {
    override val id: String = "nfc"
    override val displayName: String = "NFC Tag Tap"
    
    private var isSolved by mutableStateOf(false)

    override fun isComplete(): Boolean = isSolved

    override fun reset() {
        isSolved = false
    }

    /**
     * Should be called by the Activity when an NFC tag is discovered.
     */
    fun onTagDiscovered() {
        isSolved = true
    }

    @Composable
    override fun TaskUI(onComplete: () -> Unit) {
        // A tap can never be delivered with the NFC radio off, so if that happens
        // (including while the alarm is already ringing) this captcha becomes
        // unsolvable and Dismiss would stay locked. Fall back to math instead,
        // latched for this episode so the prompt never flips back mid-solve.
        // resolveTask already checks this at resolve time; this covers the radio
        // going off afterwards, on both firing surfaces (shared AlarmScreen).
        val context = LocalContext.current
        val lifecycleOwner = LocalLifecycleOwner.current
        val adapter = remember { NfcAdapter.getDefaultAdapter(context) }
        var fellBackToMath by remember {
            mutableStateOf(CaptchaTaskRegistry.nfcLatchToMathRequired(adapter?.isEnabled == true))
        }
        val fallbackMath = remember { MathCaptchaTask() }

        DisposableEffect(adapter) {
            if (adapter == null) {
                onDispose { }
            } else {
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(receivedContext: Context?, intent: Intent?) {
                        // Re-check the adapter directly instead of trusting the
                        // broadcast extras: the sender is the NFC app, and on
                        // device the NOT_EXPORTED receiver alone never switched
                        // the prompt (Test: NFC off mid-ring stayed locked).
                        if (CaptchaTaskRegistry.nfcLatchToMathRequired(adapter.isEnabled)) {
                            fellBackToMath = true
                        }
                    }
                }
                ContextCompat.registerReceiver(
                    context,
                    receiver,
                    IntentFilter(NfcAdapter.ACTION_ADAPTER_STATE_CHANGED),
                    ContextCompat.RECEIVER_EXPORTED
                )
                onDispose {
                    runCatching { context.unregisterReceiver(receiver) }
                }
            }
        }

        // Belt and braces alongside the receiver: re-check on resume in case the
        // radio was switched off (and the state broadcast missed) while the user
        // was away from the ringing screen.
        DisposableEffect(lifecycleOwner, adapter) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME &&
                    CaptchaTaskRegistry.nfcLatchToMathRequired(adapter?.isEnabled == true)
                ) {
                    fellBackToMath = true
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }

        // Poll the radio while ringing: the broadcast receiver above proved
        // unreliable on device (prompt stayed locked with NFC off), so do not
        // depend on a broadcast arriving. Latch to math as soon as the radio
        // is observed off; never un-latch within this episode.
        LaunchedEffect(adapter) {
            while (!fellBackToMath) {
                if (adapter == null ||
                    CaptchaTaskRegistry.nfcLatchToMathRequired(adapter.isEnabled)
                ) {
                    fellBackToMath = true
                    break
                }
                delay(CaptchaTaskRegistry.NFC_STATE_POLL_MS)
            }
        }

        if (fellBackToMath) {
            fallbackMath.TaskUI(onComplete = onComplete)
            return
        }

        // Register this task as the active NFC target and manage foreground dispatch on the
        // host Activity (works for both AlarmActivity and MainActivity's alarm_firing route, F-10).
        DisposableEffect(lifecycleOwner, context) {
            NfcAlarmDispatch.setActiveTask(this@NFCCaptchaTask)
            val hostActivity = context.findActivity()
            var dispatchActive = false
            fun enableIfResumed() {
                if (hostActivity != null && !dispatchActive &&
                    lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                ) {
                    dispatchActive = NfcAlarmDispatch.enableForegroundDispatch(hostActivity)
                }
            }
            enableIfResumed()
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> enableIfResumed()
                    Lifecycle.Event.ON_PAUSE -> {
                        if (hostActivity != null && dispatchActive) {
                            NfcAlarmDispatch.disableForegroundDispatch(hostActivity)
                            dispatchActive = false
                        }
                    }
                    else -> Unit
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(observer)
                if (hostActivity != null && dispatchActive) {
                    NfcAlarmDispatch.disableForegroundDispatch(hostActivity)
                }
                if (NfcAlarmDispatch.activeTask.value === this@NFCCaptchaTask) {
                    NfcAlarmDispatch.setActiveTask(null)
                }
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = Icons.Default.Nfc,
                contentDescription = null,
                modifier = Modifier.size(100.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(32.dp))
            Text(
                text = stringResource(R.string.nfc_dismiss),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = stringResource(R.string.nfc_instruction),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (isSolved) {
                LaunchedEffect(Unit) {
                    onComplete()
                }
            }
        }
    }
}
