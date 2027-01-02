package dev.vic41148.somn.feature.alarm.receiver

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import dev.vic41148.somn.core.data.diagnostics.CrashLogStore
import dev.vic41148.somn.core.ui.localization.withAppLocale
import dev.vic41148.somn.feature.alarm.service.AlarmService
import dev.vic41148.somn.feature.alarm.ui.AlarmActivity
import java.util.Calendar

/**
 * Receives alarm triggers from AlarmManager and starts the AlarmService.
 */
class AlarmReceiver : BroadcastReceiver() {

    companion object {
        const val EXTRA_ALARM_ID = "alarm_id"
        const val EXTRA_ALARM_LABEL = "alarm_label"
        const val EXTRA_VIBRATION = "vibration"
        const val EXTRA_GRADUAL_SECONDS = "gradual_seconds"
        const val EXTRA_CAPTCHA_TYPE = "captcha_type"
        const val EXTRA_WAKE_WINDOW_MINUTES = "wake_window_minutes"
        const val EXTRA_SOUND_URI = "sound_uri"
        const val EXTRA_IS_SNOOZE = "is_snooze"
        const val EXTRA_START_FROM_FALLBACK = "start_from_fallback"
        const val EXTRA_OPEN_ALARMS = "open_alarms"
        const val EXTRA_SCHEDULED_TRIGGER_MILLIS = "scheduled_trigger_millis"
        const val EXTRA_FIRED_BY_SMART_WAKE = "fired_by_smart_wake"
        private const val SHOW_INTENT_REQUEST_CODE = 0x30000001

        /**
         * Explicit Activity PendingIntent for [AlarmManager.AlarmClockInfo.getShowIntent].
         * Tapping the system Quick Settings / lock-screen next-alarm chip opens the Alarms
         * tab instead of firing [AlarmReceiver] (F-04).
         */
        internal fun buildShowAlarmPendingIntent(context: Context): PendingIntent {
            val launchIntent = (context.packageManager.getLaunchIntentForPackage(context.packageName)
                ?: Intent().setClassName(context.packageName, "dev.vic41148.somn.app.MainActivity"))
                .apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                    putExtra(EXTRA_OPEN_ALARMS, true)
                }
            return PendingIntent.getActivity(
                context,
                SHOW_INTENT_REQUEST_CODE,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        internal fun buildServiceIntent(context: Context, source: Intent): Intent =
            Intent(context, AlarmService::class.java).apply {
                putExtra(EXTRA_ALARM_ID, source.getLongExtra(EXTRA_ALARM_ID, -1))
                putExtra(EXTRA_ALARM_LABEL, source.getStringExtra(EXTRA_ALARM_LABEL))
                putExtra(EXTRA_VIBRATION, source.getBooleanExtra(EXTRA_VIBRATION, true))
                putExtra(EXTRA_GRADUAL_SECONDS, source.getIntExtra(EXTRA_GRADUAL_SECONDS, 60))
                putExtra(EXTRA_CAPTCHA_TYPE, source.getStringExtra(EXTRA_CAPTCHA_TYPE))
                putExtra(EXTRA_WAKE_WINDOW_MINUTES, source.getIntExtra(EXTRA_WAKE_WINDOW_MINUTES, NO_WAKE_WINDOW))
                putExtra(EXTRA_SOUND_URI, source.getStringExtra(EXTRA_SOUND_URI))
                putExtra(EXTRA_IS_SNOOZE, source.getBooleanExtra(EXTRA_IS_SNOOZE, false))
                putExtra(EXTRA_SCHEDULED_TRIGGER_MILLIS, source.getLongExtra(EXTRA_SCHEDULED_TRIGGER_MILLIS, -1L))
                putExtra(EXTRA_FIRED_BY_SMART_WAKE, source.getBooleanExtra(EXTRA_FIRED_BY_SMART_WAKE, false))
            }

        /** Distinct PendingIntent request code for snoozes so regular rescheduling never overwrites a pending snooze. */
        internal fun snoozeRequestCode(alarmId: Long): Int = alarmId.toInt() xor 0x40000000

        /** Sentinel returned when the intent carries no per-alarm wake window (legacy pending intents). */
        const val NO_WAKE_WINDOW = -1

        /**
         * CPU hold taken in [onReceive] so the process survives until [AlarmService] is
         * foreground. Released by the service after a successful foreground promotion;
         * the 30 s timeout is the safety net if the service never starts (#171).
         */
        @Volatile
        private var fireWakeLock: PowerManager.WakeLock? = null

        fun releaseFireWakeLock() {
            synchronized(this) {
                fireWakeLock?.let { if (it.isHeld) it.release() }
                fireWakeLock = null
            }
        }

        private fun acquireFireWakeLock(context: Context) {
            releaseFireWakeLock()
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            val wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "somn:alarm-fire")
            wakeLock.setReferenceCounted(false)
            wakeLock.acquire(30_000)
            synchronized(this) { fireWakeLock = wakeLock }
        }

        fun scheduleAlarm(
            context: Context,
            alarmId: Long,
            timeInMillis: Long,
            label: String,
            vibration: Boolean,
            gradualSeconds: Int,
            captchaType: String,
            wakeWindowMinutes: Int,
            soundUri: String = ""
        ) {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

            val intent = Intent(context, AlarmReceiver::class.java).apply {
                putExtra(EXTRA_ALARM_ID, alarmId)
                putExtra(EXTRA_ALARM_LABEL, label)
                putExtra(EXTRA_VIBRATION, vibration)
                putExtra(EXTRA_GRADUAL_SECONDS, gradualSeconds)
                putExtra(EXTRA_CAPTCHA_TYPE, captchaType)
                putExtra(EXTRA_WAKE_WINDOW_MINUTES, wakeWindowMinutes)
                putExtra(EXTRA_SOUND_URI, soundUri)
                putExtra(EXTRA_SCHEDULED_TRIGGER_MILLIS, timeInMillis)
            }

            val pendingIntent = PendingIntent.getBroadcast(
                context,
                alarmId.toInt(),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val showIntent = buildShowAlarmPendingIntent(context)
            alarmManager.setAlarmClock(
                AlarmManager.AlarmClockInfo(timeInMillis, showIntent),
                pendingIntent
            )
        }

        fun scheduleSnooze(
            context: Context,
            alarmId: Long,
            timeInMillis: Long,
            label: String,
            vibration: Boolean,
            gradualSeconds: Int,
            captchaType: String,
            wakeWindowMinutes: Int,
            soundUri: String = ""
        ) {
            dev.vic41148.somn.feature.alarm.service.PendingSnoozeStore.save(
                context,
                dev.vic41148.somn.feature.alarm.service.PendingSnoozeStore.PendingSnooze(
                    alarmId = alarmId,
                    triggerAtMillis = timeInMillis,
                    label = label,
                    vibration = vibration,
                    gradualSeconds = gradualSeconds,
                    captchaType = captchaType,
                    wakeWindowMinutes = wakeWindowMinutes,
                    soundUri = soundUri
                )
            )
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val intent = Intent(context, AlarmReceiver::class.java).apply {
                putExtra(EXTRA_ALARM_ID, alarmId)
                putExtra(EXTRA_ALARM_LABEL, label)
                putExtra(EXTRA_VIBRATION, vibration)
                putExtra(EXTRA_GRADUAL_SECONDS, gradualSeconds)
                putExtra(EXTRA_CAPTCHA_TYPE, captchaType)
                putExtra(EXTRA_WAKE_WINDOW_MINUTES, wakeWindowMinutes)
                putExtra(EXTRA_SOUND_URI, soundUri)
                putExtra(EXTRA_IS_SNOOZE, true)
            }
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                snoozeRequestCode(alarmId),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val showIntent = buildShowAlarmPendingIntent(context)
            alarmManager.setAlarmClock(
                AlarmManager.AlarmClockInfo(timeInMillis, showIntent),
                pendingIntent
            )
        }

        fun cancelSnooze(context: Context, alarmId: Long) {
            dev.vic41148.somn.feature.alarm.service.PendingSnoozeStore.remove(context, alarmId)
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val intent = Intent(context, AlarmReceiver::class.java)
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                snoozeRequestCode(alarmId),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            alarmManager.cancel(pendingIntent)
        }

        fun cancelAllPendingSnoozes(context: Context) {
            val ids = dev.vic41148.somn.feature.alarm.service.PendingSnoozeStore.getAllIds(context)
            ids.forEach { cancelSnooze(context, it) }
            dev.vic41148.somn.feature.alarm.service.PendingSnoozeStore.clearAll(context)
        }

        fun rearmPendingSnoozes(context: Context, nowMillis: Long = System.currentTimeMillis()) {
            dev.vic41148.somn.feature.alarm.service.PendingSnoozeStore.getActive(context, nowMillis)
                .forEach { snooze ->
                    scheduleSnooze(
                        context = context,
                        alarmId = snooze.alarmId,
                        timeInMillis = snooze.triggerAtMillis,
                        label = snooze.label,
                        vibration = snooze.vibration,
                        gradualSeconds = snooze.gradualSeconds,
                        captchaType = snooze.captchaType,
                        wakeWindowMinutes = snooze.wakeWindowMinutes,
                        soundUri = snooze.soundUri
                    )
                }
        }

        fun cancelAlarm(context: Context, alarmId: Long) {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val intent = Intent(context, AlarmReceiver::class.java)
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                alarmId.toInt(),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            alarmManager.cancel(pendingIntent)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        acquireFireWakeLock(context)
        val serviceIntent = buildServiceIntent(context, intent)
        try {
            context.startForegroundService(serviceIntent)
        } catch (e: Exception) {
            // Platform refused the background foreground-service start (e.g.
            // ForegroundServiceStartNotAllowedException on stricter OEM builds, #171).
            // The alarm must not vanish silently: persist the failure for reports and
            // post a fallback notification whose action starts the service on tap
            // (a user interaction, which is always allowed to start a service).
            android.util.Log.e("AlarmReceiver", "Failed to start alarm service", e)
            if (dev.vic41148.somn.feature.alarm.service.DirectBootAlarmStore.isUserUnlocked(context)) {
                runCatching { CrashLogStore.writeCrashLog(context, e) }
            }
            postFallbackNotification(context, intent, serviceIntent)
        }
    }

    private fun postFallbackNotification(context: Context, source: Intent, serviceIntent: Intent) {
        runCatching {
            val localizedContext = runCatching { context.withAppLocale() }.getOrDefault(context)
            val manager = context.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    AlarmService.CHANNEL_ID,
                    localizedContext.getString(dev.vic41148.somn.feature.alarm.R.string.alarm),
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = localizedContext
                        .getString(dev.vic41148.somn.feature.alarm.R.string.alarm_notifications)
                    setBypassDnd(true)
                    lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
                }
                manager.createNotificationChannel(channel)
            }
            val alarmId = source.getLongExtra(EXTRA_ALARM_ID, -1)
            val firePendingIntent = PendingIntent.getForegroundService(
                context,
                alarmId.toInt(),
                serviceIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val activityIntent = Intent(context, AlarmActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_START_FROM_FALLBACK, true)
                putExtra(EXTRA_ALARM_ID, alarmId)
                putExtra(EXTRA_ALARM_LABEL, source.getStringExtra(EXTRA_ALARM_LABEL))
                putExtra(EXTRA_VIBRATION, source.getBooleanExtra(EXTRA_VIBRATION, true))
                putExtra(EXTRA_GRADUAL_SECONDS, source.getIntExtra(EXTRA_GRADUAL_SECONDS, 60))
                putExtra(EXTRA_CAPTCHA_TYPE, source.getStringExtra(EXTRA_CAPTCHA_TYPE))
                putExtra(EXTRA_WAKE_WINDOW_MINUTES, source.getIntExtra(EXTRA_WAKE_WINDOW_MINUTES, NO_WAKE_WINDOW))
                putExtra(EXTRA_SOUND_URI, source.getStringExtra(EXTRA_SOUND_URI))
                putExtra(EXTRA_IS_SNOOZE, source.getBooleanExtra(EXTRA_IS_SNOOZE, false))
                putExtra(EXTRA_SCHEDULED_TRIGGER_MILLIS, source.getLongExtra(EXTRA_SCHEDULED_TRIGGER_MILLIS, -1L))
                putExtra(EXTRA_FIRED_BY_SMART_WAKE, source.getBooleanExtra(EXTRA_FIRED_BY_SMART_WAKE, false))
            }
            val fullScreenPendingIntent = PendingIntent.getActivity(
                context,
                alarmId.toInt(),
                activityIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val label = source.getStringExtra(EXTRA_ALARM_LABEL)?.takeIf { it.isNotBlank() }
                ?: localizedContext.getString(dev.vic41148.somn.feature.alarm.R.string.alarm)
            val notification = NotificationCompat.Builder(context, AlarmService.CHANNEL_ID)
                .setContentTitle(label)
                .setContentText(
                    localizedContext.getString(dev.vic41148.somn.feature.alarm.R.string.time_to_wake)
                )
                .setSmallIcon(dev.vic41148.somn.core.ui.R.drawable.ic_somn_notification)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setOngoing(true)
                .setFullScreenIntent(fullScreenPendingIntent, true)
                .setContentIntent(fullScreenPendingIntent)
                .addAction(
                    0,
                    localizedContext
                        .getString(dev.vic41148.somn.feature.alarm.R.string.alarm_start_failed_action),
                    firePendingIntent
                )
                .build()
            manager.notify(AlarmService.NOTIFICATION_ID, notification)
        }
    }
}
