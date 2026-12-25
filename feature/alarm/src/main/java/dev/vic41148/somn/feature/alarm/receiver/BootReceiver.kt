package dev.vic41148.somn.feature.alarm.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.vic41148.somn.core.data.repository.AlarmRepository
import dev.vic41148.somn.core.domain.repository.AlarmScheduler
import dagger.hilt.android.AndroidEntryPoint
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

    @Inject
    lateinit var alarmRepository: AlarmRepository

    @Inject
    lateinit var alarmScheduler: AlarmScheduler

    override fun onReceive(context: Context, intent: Intent) {
        // See AlarmReschedulePolicy: boot, clock/timezone/date changes, and app updates all
        // require recomputing absolute AlarmManager triggers.
        if (AlarmReschedulePolicy.shouldReschedule(intent.action)) {
            // onReceive() returning ends the receiver process-priority window. The OS can kill
            // a bare fire-and-forget coroutine here mid-reschedule right after boot, before it
            // re-arms any alarms. That silently loses every alarm across that reboot. goAsync() tells the OS to keep the process alive until finish() below.
            val pendingResult = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    rescheduleEnabledAlarms(alarmRepository, alarmScheduler)
                } finally {
                    pendingResult.finish()
                }
            }
        }
    }
}
