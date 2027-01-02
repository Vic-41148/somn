package dev.vic41148.somn.feature.alarm.service

import android.content.Context
import android.content.SharedPreferences
import android.os.UserManager
import dev.vic41148.somn.core.domain.model.Alarm
import dev.vic41148.somn.core.domain.model.CaptchaType
import dev.vic41148.somn.feature.alarm.receiver.AlarmReceiver
import org.json.JSONArray
import org.json.JSONObject

/**
 * Minimal schedule mirror in Device-Encrypted (DE) storage for Direct Boot (F-03).
 *
 * Holds only the fields required to re-arm and ring enabled alarms after an overnight
 * reboot before the user unlocks Credential-Encrypted (CE) storage. Never stores sleep
 * sessions, habits, health data, or recovery keys.
 */
object DirectBootAlarmStore {

    private const val PREFS_NAME = "somn_direct_boot_alarms"
    private const val KEY_PREFIX = "alarm_"

    fun isUserUnlocked(context: Context): Boolean {
        val um = context.getSystemService(UserManager::class.java) ?: return true
        return um.isUserUnlocked
    }

    private fun prefs(context: Context): SharedPreferences {
        val storageContext = context.applicationContext.createDeviceProtectedStorageContext()
        return storageContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private fun key(alarmId: Long): String = "$KEY_PREFIX$alarmId"

    fun save(context: Context, alarm: Alarm) {
        if (!alarm.isEnabled) {
            remove(context, alarm.id)
            return
        }
        val days = JSONArray().apply { alarm.repeatDays.forEach { put(it) } }
        val json = JSONObject().apply {
            put("id", alarm.id)
            put("hour", alarm.hour)
            put("minute", alarm.minute)
            put("label", alarm.label)
            put("repeatDays", days)
            put("wakeWindowMinutes", alarm.wakeWindowMinutes)
            put("vibrationEnabled", alarm.vibrationEnabled)
            put("gradualVolumeSeconds", alarm.gradualVolumeSeconds)
            put("captchaType", alarm.captchaType.name)
            put("soundUri", alarm.soundUri)
        }
        prefs(context).edit().putString(key(alarm.id), json.toString()).commit()
    }

    fun remove(context: Context, alarmId: Long) {
        if (alarmId == -1L) return
        prefs(context).edit().remove(key(alarmId)).commit()
    }

    fun clearAll(context: Context) {
        prefs(context).edit().clear().commit()
    }

    fun get(context: Context, alarmId: Long): Alarm? {
        val raw = prefs(context).getString(key(alarmId), null) ?: return null
        return parseAlarm(raw)
    }

    fun getAll(context: Context): List<Alarm> {
        return prefs(context).all.entries
            .filter { (k, v) -> k.startsWith(KEY_PREFIX) && v is String }
            .mapNotNull { (_, v) -> parseAlarm(v as String) }
    }

    /**
     * Re-arms all mirrored enabled alarms and active pending snoozes using only DE storage.
     * Safe to invoke from LOCKED_BOOT_COMPLETED before CE storage is unlocked.
     */
    fun rearmAll(context: Context, nowMillis: Long = System.currentTimeMillis()) {
        getAll(context).forEach { alarm ->
            AlarmReceiver.scheduleAlarm(
                context = context,
                alarmId = alarm.id,
                timeInMillis = alarm.nextTriggerMillis(nowMillis),
                label = alarm.label,
                vibration = alarm.vibrationEnabled,
                gradualSeconds = alarm.gradualVolumeSeconds,
                captchaType = alarm.captchaType.name,
                wakeWindowMinutes = alarm.wakeWindowMinutes,
                soundUri = alarm.soundUri
            )
        }
        AlarmReceiver.rearmPendingSnoozes(context, nowMillis)
    }

    private fun parseAlarm(raw: String): Alarm? = runCatching {
        val json = JSONObject(raw)
        val daysArr = json.optJSONArray("repeatDays")
        val repeatDays = buildSet {
            if (daysArr != null) {
                for (i in 0 until daysArr.length()) {
                    add(daysArr.getInt(i))
                }
            }
        }
        val captcha = runCatching {
            CaptchaType.valueOf(json.optString("captchaType", CaptchaType.NONE.name))
        }.getOrDefault(CaptchaType.NONE)
        Alarm(
            id = json.getLong("id"),
            hour = json.getInt("hour"),
            minute = json.getInt("minute"),
            label = json.optString("label", ""),
            isEnabled = true,
            repeatDays = repeatDays,
            wakeWindowMinutes = json.optInt("wakeWindowMinutes", 30),
            vibrationEnabled = json.optBoolean("vibrationEnabled", true),
            gradualVolumeSeconds = json.optInt("gradualVolumeSeconds", 60),
            captchaType = captcha,
            soundUri = json.optString("soundUri", "")
        )
    }.getOrNull()
}
