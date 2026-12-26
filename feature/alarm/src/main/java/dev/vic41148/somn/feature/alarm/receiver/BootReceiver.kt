package dev.vic41148.somn.feature.alarm.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.Lazy
import dagger.hilt.android.AndroidEntryPoint
import dev.vic41148.somn.core.data.repository.AlarmRepository
import dev.vic41148.somn.core.domain.repository.AlarmScheduler
import dev.vic41148.somn.feature.alarm.service.DirectBootAlarmStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Re-arms every enabled alarm through the scheduler. Extracted from [BootReceiver] so the
 * reschedule path (DB read -> AlarmManager) is testable on the JVM with a fake DAO and
 * ShadowAlarmManager, without standing up the Hilt-generated receiver.
 */
internal suspend fun rescheduleEnabledAlarms(
    alarmRepository: AlarmRepository,
    alarmScheduler: AlarmScheduler
) {
    alarmRepository.getEnabledAlarms().forEach { alarm ->
        alarmScheduler.schedule(alarm)
    }
    alarmScheduler.rearmPendingSnoozes()
}

@AndroidEntryPoint
class BootReceiver : BroadcastReceiver() {

    // Lazy so LOCKED_BOOT_COMPLETED never initializes Room/SQLCipher before CE unlock (F-03).
    @Inject
    lateinit var alarmRepository: Lazy<AlarmRepository>

    @Inject
    lateinit var alarmScheduler: Lazy<AlarmScheduler>

    override fun onReceive(context: Context, intent: Intent) {
        // See AlarmReschedulePolicy: locked boot, boot, clock/timezone/date changes, and app
        // updates all require recomputing absolute AlarmManager triggers.
        if (AlarmReschedulePolicy.shouldReschedule(intent.action)) {
            if (intent.action == Intent.ACTION_LOCKED_BOOT_COMPLETED ||
                !DirectBootAlarmStore.isUserUnlocked(context)
            ) {
                // Direct Boot path: only touch Device-Encrypted storage, never Room/DataStore.
                DirectBootAlarmStore.rearmAll(context)
                return
            }
            // onReceive() returning ends the receiver process-priority window. The OS can kill
            // a bare fire-and-forget coroutine here mid-reschedule right after boot, before it
            // re-arms any alarms. That silently loses every alarm across that reboot. goAsync() tells the OS to keep the process alive until finish() below.
            val pendingResult = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    rescheduleEnabledAlarms(alarmRepository.get(), alarmScheduler.get())
                    dev.vic41148.somn.core.data.widget.WidgetRefresher.notifyAll(context)
                } finally {
                    pendingResult.finish()
                }
            }
        }
    }
}
