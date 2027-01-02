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

        DirectBootAlarmStore.save(context, alarm)
        AlarmReceiver.scheduleAlarm(
            context = context,
            alarmId = alarm.id,
            timeInMillis = alarm.nextTriggerMillis(),
            label = alarm.label,
            vibration = alarm.vibrationEnabled,
            gradualSeconds = alarm.gradualVolumeSeconds,
            captchaType = alarm.captchaType.name,
            wakeWindowMinutes = alarm.wakeWindowMinutes,
            soundUri = alarm.soundUri
        )
    }

    override fun scheduleAfterFire(
        alarm: Alarm,
        firedAtMillis: Long,
        scheduledTriggerMillis: Long
    ) {
        if (!alarm.isEnabled) {
            cancel(alarm.id)
            return
        }

        DirectBootAlarmStore.save(context, alarm)
        AlarmReceiver.scheduleAlarm(
            context = context,
            alarmId = alarm.id,
            timeInMillis = alarm.nextTriggerAfterFire(firedAtMillis, scheduledTriggerMillis),
            label = alarm.label,
            vibration = alarm.vibrationEnabled,
            gradualSeconds = alarm.gradualVolumeSeconds,
            captchaType = alarm.captchaType.name,
            wakeWindowMinutes = alarm.wakeWindowMinutes,
            soundUri = alarm.soundUri
        )
    }

    override fun cancel(alarmId: Long) {
        DirectBootAlarmStore.remove(context, alarmId)
        AlarmReceiver.cancelAlarm(context, alarmId)
        AlarmReceiver.cancelSnooze(context, alarmId)
    }

    override fun cancelSnooze(alarmId: Long) {
        AlarmReceiver.cancelSnooze(context, alarmId)
    }

    override fun cancelAllSnoozes() {
        AlarmReceiver.cancelAllPendingSnoozes(context)
    }

    override fun clearDirectBootMirror() {
        DirectBootAlarmStore.clearAll(context)
    }

    override fun rearmPendingSnoozes() {
        AlarmReceiver.rearmPendingSnoozes(context)
    }
}
