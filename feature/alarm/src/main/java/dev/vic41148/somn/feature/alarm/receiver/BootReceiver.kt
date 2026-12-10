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

@AndroidEntryPoint
class BootReceiver : BroadcastReceiver() {

    @Inject
    lateinit var alarmRepository: AlarmRepository

    @Inject
    lateinit var alarmScheduler: AlarmScheduler

    override fun onReceive(context: Context, intent: Intent) {
        // BOOT_COMPLETED: alarms were cleared with the reboot. TIME_SET / TIMEZONE_CHANGED /
        // DATE_CHANGED: one-shot AlarmManager triggers are absolute epoch millis, so a clock
        // or timezone change leaves them firing at the wrong local time (or cancelled) unless
        // recomputed. MY_PACKAGE_REPLACED: app update, same recomputation.
        val rescheduleActions = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_DATE_CHANGED
        )
        if (intent.action in rescheduleActions) {
            // onReceive() returning ends the receiver process-priority window. The OS can kill
            // a bare fire-and-forget coroutine here mid-reschedule right after boot, before it
            // re-arms any alarms. That silently loses every alarm across that reboot. goAsync() tells the OS to keep the process alive until finish() below.
            val pendingResult = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val alarms = alarmRepository.getEnabledAlarms()
                    alarms.forEach { alarm ->
                        alarmScheduler.schedule(alarm)
                    }
                } finally {
                    pendingResult.finish()
                }
            }
        }
    }
}
