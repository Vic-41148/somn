package dev.vic41148.somn.core.domain.repository

import dev.vic41148.somn.core.domain.model.Alarm

interface AlarmScheduler {
    fun schedule(alarm: Alarm)
    fun scheduleAfterFire(
        alarm: Alarm,
        firedAtMillis: Long = System.currentTimeMillis(),
        scheduledTriggerMillis: Long = -1L
    ) = schedule(alarm)
    fun cancel(alarmId: Long)
    fun cancelSnooze(alarmId: Long) = Unit
    fun cancelAllSnoozes() = Unit
    fun clearDirectBootMirror() = Unit
    fun rearmPendingSnoozes() = Unit
}
