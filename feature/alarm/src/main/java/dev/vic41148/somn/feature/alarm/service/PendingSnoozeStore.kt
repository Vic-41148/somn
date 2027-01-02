package dev.vic41148.somn.feature.alarm.service

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

/**
 * Persists pending snoozes in device-protected storage so snoozed alarms survive
 * cold starts, process kills, app updates, and reboots — without colliding with the
 * regular alarm schedule or requiring Credential-Encrypted storage at boot.
 */
object PendingSnoozeStore {

    private const val PREFS_NAME = "somn_pending_snoozes"

    data class PendingSnooze(
        val alarmId: Long,
        val triggerAtMillis: Long,
        val label: String,
        val vibration: Boolean,
        val gradualSeconds: Int,
        val captchaType: String,
        val wakeWindowMinutes: Int,
        val soundUri: String = ""
    )

    private fun prefs(context: Context): SharedPreferences {
        val storageContext = context.applicationContext.createDeviceProtectedStorageContext()
        return storageContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private fun key(alarmId: Long): String = "snooze_$alarmId"

    fun save(context: Context, snooze: PendingSnooze) {
        val json = JSONObject().apply {
            put("alarmId", snooze.alarmId)
            put("triggerAtMillis", snooze.triggerAtMillis)
            put("label", snooze.label)
            put("vibration", snooze.vibration)
            put("gradualSeconds", snooze.gradualSeconds)
            put("captchaType", snooze.captchaType)
            put("wakeWindowMinutes", snooze.wakeWindowMinutes)
            put("soundUri", snooze.soundUri)
        }
        prefs(context).edit().putString(key(snooze.alarmId), json.toString()).commit()
    }

    fun remove(context: Context, alarmId: Long) {
        if (alarmId == -1L) return
        prefs(context).edit().remove(key(alarmId)).commit()
    }

    fun clearAll(context: Context) {
        prefs(context).edit().clear().commit()
    }

    fun getAllIds(context: Context): Set<Long> {
        return prefs(context).all.keys
            .mapNotNull { it.removePrefix("snooze_").toLongOrNull() }
            .toSet()
    }

    fun getActive(context: Context, nowMillis: Long = System.currentTimeMillis()): List<PendingSnooze> {
        val sp = prefs(context)
        val expiredKeys = mutableListOf<String>()
        val active = mutableListOf<PendingSnooze>()
        for ((k, raw) in sp.all) {
            if (!k.startsWith("snooze_") || raw !is String) continue
            val parsed = runCatching {
                val json = JSONObject(raw)
                PendingSnooze(
                    alarmId = json.getLong("alarmId"),
                    triggerAtMillis = json.getLong("triggerAtMillis"),
                    label = json.optString("label", ""),
                    vibration = json.optBoolean("vibration", true),
                    gradualSeconds = json.optInt("gradualSeconds", 60),
                    captchaType = json.optString("captchaType", "NONE"),
                    wakeWindowMinutes = json.optInt("wakeWindowMinutes", -1),
                    soundUri = json.optString("soundUri", "")
                )
            }.getOrNull()
            if (parsed == null || parsed.triggerAtMillis <= nowMillis) {
                expiredKeys += k
            } else {
                active += parsed
            }
        }
        if (expiredKeys.isNotEmpty()) {
            sp.edit().apply { expiredKeys.forEach { remove(it) } }.commit()
        }
        return active
    }
}
