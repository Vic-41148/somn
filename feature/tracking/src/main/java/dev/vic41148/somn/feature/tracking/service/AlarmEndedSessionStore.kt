package dev.vic41148.somn.feature.tracking.service

import android.content.Context

/** A session the tracking service ended itself because an alarm rang. */
data class AlarmEndedSession(
    val sessionId: Long,
    val startedBySmartWake: Boolean,
    val endedAtMillis: Long,
    val avgBrpm: Float?
)

/**
 * Remembers on disk which session an alarm ended, and when. Based on DevonHope/somn.
 *
 * The tracking service finalizes alarm-ended sessions itself, but the process can be
 * killed between the alarm ending the session and that finalization completing (or
 * before the app is next opened). The in-memory handoff would be lost and the night
 * would be recovered as an interrupted partial session. This marker lets the
 * ViewModel's incomplete-session recovery score it as a normal night ending at the
 * alarm instead.
 */
object AlarmEndedSessionStore {

    private const val PREFS = "somn_alarm_ended_session"
    private const val KEY_SESSION_ID = "session_id"
    private const val KEY_ENDED_AT = "ended_at"
    private const val KEY_SMART_WAKE = "started_by_smart_wake"

    fun save(context: Context, ended: AlarmEndedSession) {
        prefs(context).edit()
            .putLong(KEY_SESSION_ID, ended.sessionId)
            .putLong(KEY_ENDED_AT, ended.endedAtMillis)
            .putBoolean(KEY_SMART_WAKE, ended.startedBySmartWake)
            .commit() // Synchronous: the process may be killed right after the alarm rings.
    }

    /** The saved marker for [sessionId], or null if that session was not ended by an alarm. */
    fun get(context: Context, sessionId: Long): AlarmEndedSession? {
        val p = prefs(context)
        if (p.getLong(KEY_SESSION_ID, -1L) != sessionId) return null
        return AlarmEndedSession(
            sessionId = sessionId,
            startedBySmartWake = p.getBoolean(KEY_SMART_WAKE, false),
            endedAtMillis = p.getLong(KEY_ENDED_AT, System.currentTimeMillis()),
            avgBrpm = null
        )
    }

    fun clear(context: Context, sessionId: Long) {
        val p = prefs(context)
        if (p.getLong(KEY_SESSION_ID, -1L) == sessionId) p.edit().clear().apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
