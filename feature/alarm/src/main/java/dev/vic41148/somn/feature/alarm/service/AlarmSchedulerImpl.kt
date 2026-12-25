package dev.vic41148.somn.feature.alarm.service

import android.content.Context
import dev.vic41148.somn.core.domain.model.Alarm
import dev.vic41148.somn.core.domain.repository.AlarmScheduler
import dev.vic41148.somn.feature.alarm.receiver.AlarmReceiver
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

class AlarmSchedulerImpl @Inject constructor(
    @ApplicationContext private val context: Context
) : AlarmScheduler {

    override fun schedule(alarm: Alarm) {
        if (!alarm.isEnabled) {
            cancel(alarm.id)
            return
        }

        AlarmReceiver.scheduleAlarm(
            context = context,
            alarmId = alarm.id,
            timeInMillis = alarm.nextTriggerMillis(),
            label = alarm.label,
            vibration = alarm.vibrationEnabled,
            gradualSeconds = alarm.gradualVolumeSeconds,
            captchaType = alarm.captchaType.name,
            wakeWindowMinutes = alarm.wakeWindowMinutes
        )
    }

    override fun cancel(alarmId: Long) {
        AlarmReceiver.cancelAlarm(context, alarmId)
        AlarmReceiver.cancelSnooze(context, alarmId)
    }

    override fun cancelSnooze(alarmId: Long) {
        AlarmReceiver.cancelSnooze(context, alarmId)
    }

    override fun cancelAllSnoozes() {
        AlarmReceiver.cancelAllPendingSnoozes(context)
    }

    override fun rearmPendingSnoozes() {
        AlarmReceiver.rearmPendingSnoozes(context)
    }
}
