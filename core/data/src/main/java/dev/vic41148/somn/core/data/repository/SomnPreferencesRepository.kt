package dev.vic41148.somn.core.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.vic41148.somn.core.data.backup.BackupStatus
import dev.vic41148.somn.core.data.widget.WidgetRefresher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "somn_prefs")

@Singleton
open class SomnPreferencesRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val encryptionUtils: dev.vic41148.somn.core.data.backup.EncryptionUtils
) {
    companion object {
        /** Sleep-talk clips are pruned after a week unless the user opts out. */
        const val DEFAULT_CLIP_RETENTION_DAYS = 7

        /** Sentinel for [clipRetentionDays] meaning "never prune". */
        const val CLIP_RETENTION_KEEP_FOREVER = 0
    }

    init {
        WidgetRefresher.init(context)
    }

    /**
     * Keystore envelope for sensitive string prefs (NAS endpoint parts, QR value, backup
     * URI, menopause answers). New writes are always sealed, reads accept pre-encryption
     * plaintext so v0.1.2 installs keep working until [migrateSensitivePrefsToEncrypted] runs.
     */
    private fun seal(plain: String): String =
        android.util.Base64.encodeToString(
            encryptionUtils.encryptBytes(plain.toByteArray(Charsets.UTF_8)),
            android.util.Base64.NO_WRAP
        )

    private fun unseal(stored: String?): String? {
        if (stored == null) return null
        return try {
            encryptionUtils.decryptBytes(
                android.util.Base64.decode(stored, android.util.Base64.NO_WRAP)
            ).toString(Charsets.UTF_8)
        } catch (_: Exception) {
            stored
        }
    }

    /**
     * One-time upgrade: re-writes any still-plaintext sensitive values sealed. Only values
     * that fail to decrypt get sealed, so re-runs are no-ops.
     */
    suspend fun migrateSensitivePrefsToEncrypted() {
        context.dataStore.edit { prefs ->
            listOf(
                PreferencesKeys.QR_CODE_VALUE,
                PreferencesKeys.BACKUP_URI,
                PreferencesKeys.NAS_HOST,
                PreferencesKeys.NAS_PATH,
                PreferencesKeys.NAS_USERNAME,
                PreferencesKeys.MENO_ANSWERS_CSV
            ).forEach { key ->
                val raw = prefs[key] ?: return@forEach
                val alreadySealed = try {
                    encryptionUtils.decryptBytes(
                        android.util.Base64.decode(raw, android.util.Base64.NO_WRAP)
                    )
                    true
                } catch (_: Exception) {
                    false
                }
                if (!alreadySealed) prefs[key] = seal(raw)
            }
        }
    }

    private object PreferencesKeys {
        val SELECTED_CAPTCHA_TASK_ID = stringPreferencesKey("selected_captcha_task_id")
        val QR_CODE_VALUE = stringPreferencesKey("qr_code_value")
        val MAX_SNOOZE_COUNT = intPreferencesKey("max_snooze_count")
        val BACKUP_URI = stringPreferencesKey("backup_uri")
        val TRACKING_MODE = stringPreferencesKey("tracking_mode")
        // NAS config
        val NAS_ENABLED = booleanPreferencesKey("nas_enabled")
        val NAS_HOST = stringPreferencesKey("nas_host")
        val NAS_PATH = stringPreferencesKey("nas_path")
        val NAS_USERNAME = stringPreferencesKey("nas_username")
        val NAS_PROTOCOL = stringPreferencesKey("nas_protocol")
        val NAS_PORT = intPreferencesKey("nas_port")
        /** Explicit TLS choice for the NAS connection, never inferred from [NAS_PORT]. */
        val NAS_USE_HTTPS = booleanPreferencesKey("nas_use_https")
        /** AES-256-GCM ciphertext (IV + tag included), Base64-encoded, never the raw password. */
        val NAS_PASSWORD_ENCRYPTED = stringPreferencesKey("nas_password_encrypted")
        val OVERSLEEP_THRESHOLD_MINUTES = intPreferencesKey("oversleep_threshold_minutes")
        val WAKE_VERIFICATION_ENABLED = booleanPreferencesKey("wake_verification_enabled")
        val WAKE_VERIFICATION_WINDOW_SECONDS = intPreferencesKey("wake_verification_window_seconds")
        /** 3.10: minimum movement magnitude (0.00..0.20 m/s^2) to trigger smart early wake. */
        val SMART_WAKE_MIN_MAGNITUDE = floatPreferencesKey("smart_wake_min_magnitude")
        /** 3.10: master switch for smart early wake; per-alarm windows still apply when on. */
        val SMART_WAKE_ENABLED = booleanPreferencesKey("smart_wake_enabled")
        /** Material You dynamic color on Android 12+, on by default so the theme stays as it was. */
        val USE_DYNAMIC_COLOR = booleanPreferencesKey("use_dynamic_color")
        /** Pinned color scheme override. Absent = SYSTEM, follows the OS dark mode. */
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val TIME_FORMAT_PREFERENCE = stringPreferencesKey("time_format_preference")
        /** R1: Morning Ready verdict + Today outlook cards on Home, on by default. */
        val SHOW_READINESS_CARD = booleanPreferencesKey("show_readiness_card")
        /** Toggleable Home cards (#210), all enabled by default. */
        val SHOW_HOME_THIS_WEEK = booleanPreferencesKey("show_home_this_week")
        val SHOW_HOME_WEEKLY_RHYTHM = booleanPreferencesKey("show_home_weekly_rhythm")
        val SHOW_HOME_SLEEP_DEBT = booleanPreferencesKey("show_home_sleep_debt")
        val SHOW_HOME_WIND_DOWN = booleanPreferencesKey("show_home_wind_down")
        val SHOW_HOME_SMART_ALARM = booleanPreferencesKey("show_home_smart_alarm")
        val SHOW_HOME_DIARY = booleanPreferencesKey("show_home_diary")
        /** R2 Rest Mode start timestamp. Absent = off, sick nights on/after this leave baselines. */
        val REST_MODE_SINCE = longPreferencesKey("rest_mode_since")
        /** Spec §6.6: hides every streak, score ring and badge, raw stage/duration data stays. */
        val SHOW_STREAKS_SCORES = booleanPreferencesKey("show_streaks_scores")
        /** Spec §6.2: "yyyy-MM" bucket the grace spend below belongs to, absent = fresh pool. */
        val GRACE_MONTH = stringPreferencesKey("grace_month")
        /** Forgiven gap dates inside [GRACE_MONTH] as ISO CSV. Dates, never a count:
         * a spent count fed back into its own computation oscillates the streak. */
        val GRACE_DATES = stringPreferencesKey("grace_dates")
        /** Spec §6.6: adaptive wind-down nudge, off by default, never a fixed hour. */
        val WIND_DOWN_REMINDER = booleanPreferencesKey("wind_down_reminder")
        val MENO_ANSWERS_CSV = stringPreferencesKey("meno_answers_csv")        /**
         * Which hemisphere seasonal analysis uses. Absent (or unmappable) = AUTO, the
         * UTC-offset heuristic in SeasonalAnalysisUseCase stays in charge.
         */
        val HEMISPHERE_OVERRIDE = stringPreferencesKey("hemisphere_override")
        val HEALTH_CONNECT_ENABLED = booleanPreferencesKey("health_connect_enabled")
        val HEALTH_CONNECT_SYNC_SINCE_MILLIS = longPreferencesKey("health_connect_sync_since_millis")
        val YAMNET_CLASSIFICATION_ENABLED = booleanPreferencesKey("yamnet_classification_enabled")
        /**
         * The user's backup recovery passphrase, Keystore-encrypted at rest so unattended sync can
         * use it. Keystore protects it *on* the device, the passphrase itself is what makes backups
         * readable *off* the device, which is why the user is also shown it once to store elsewhere.
         */
        val BACKUP_PASSPHRASE_ENCRYPTED = stringPreferencesKey("backup_passphrase_encrypted")
        /** Random per-install ID stamped into backup file names; not a secret, just identity. */
        val BACKUP_INSTALL_ID = stringPreferencesKey("backup_install_id")
        val SNORE_NUDGE_ENABLED = booleanPreferencesKey("snore_nudge_enabled")
        /**
         * Days to keep sleep-talk recordings on disk. [CLIP_RETENTION_KEEP_FOREVER] disables
         * pruning entirely, an explicit opt-in, because the default has to be one that forgets.
         */
        val CLIP_RETENTION_DAYS = intPreferencesKey("clip_retention_days")
        val HAPTICS_ENABLED = booleanPreferencesKey("haptics_enabled")
        val DOCK_BUBBLE_ON_PRESS = booleanPreferencesKey("dock_bubble_on_press")
        val HAPTICS_INTENSITY = stringPreferencesKey("haptics_intensity")
        // ── In-app self-updater ───────────────────────────────────────
        val UPDATE_AUTO_CHECK = booleanPreferencesKey("update_auto_check")
        val UPDATE_CHECK_INTERVAL_DAYS = intPreferencesKey("update_check_interval_days")
        val UPDATE_LAST_CHECKED_MS = longPreferencesKey("update_last_checked_ms")
        val UPDATE_SKIPPED_VERSION = stringPreferencesKey("update_skipped_version")
        val UPDATE_STAGED_RELEASE = stringPreferencesKey("update_staged_release")
        val UPDATE_RESTORE_PROMPT_SHOWN = booleanPreferencesKey("update_restore_prompt_shown")
        val BYSTANDER_NOTICE_SHOWN = booleanPreferencesKey("bystander_notice_shown")
        val APP_LOCK_ENABLED = booleanPreferencesKey("app_lock_enabled")
        /** Opt-in screenshots on Session Detail, off by default so sleep-talk clips stay private. */
        val ALLOW_SLEEP_DETAIL_SCREENSHOTS = booleanPreferencesKey("allow_sleep_detail_screenshots")
        /** 1.12: last automatic-backup story, written only by BackupRepository's choke point. */
        val LAST_BACKUP_SUCCESS_MILLIS = longPreferencesKey("last_backup_success_millis")
        val LAST_BACKUP_ERROR = stringPreferencesKey("last_backup_error")
        val CONSECUTIVE_BACKUP_FAILURES = intPreferencesKey("consecutive_backup_failures")
        val LAST_BACKUP_FAILURE_ALERT_MILLIS = longPreferencesKey("last_backup_failure_alert_millis")
        /** 3.7: free-running schedule - consistency measured against the fitted drift line. */
        val FREE_RUNNING_SCHEDULE = booleanPreferencesKey("free_running_schedule")
        /** 4.8: open diary entry start (epoch millis), absent when no diary block is open. */
        val DIARY_START_MILLIS = longPreferencesKey("diary_start_millis")
        /** 4.8: diary entry stop (epoch millis), set when Stop is tapped; absent until then. */
        val DIARY_PENDING_STOP_MILLIS = longPreferencesKey("diary_pending_stop_millis")
        /** 4.12 D10: the only two caffeine-profile inputs (half-life 3.5h / 7.9h). */
        val CAFFEINE_SMOKER = booleanPreferencesKey("caffeine_smoker")
        val HORMONAL_CONTRACEPTION = booleanPreferencesKey("hormonal_contraception")
        /** 3.1: phone placement preset scaling accelerometer thresholds for damped beds. */
        val PHONE_PLACEMENT = stringPreferencesKey("phone_placement")
        /** 3.5 (#41): user mic sensitivity offset in dB (-12..+12, UI slider -6..+6). */
        val MIC_SENSITIVITY_OFFSET_DB = floatPreferencesKey("mic_sensitivity_offset_db")
        /** Master opt-in for any WAV clip saving (default off; all event types metadata only). */
        val SAVE_AUDIO_CLIPS = booleanPreferencesKey("save_audio_clips")
        /** 4.3 (S5): opt-in WAV clip saving for TALK/ANOMALY events (default off; metadata only). */
        val RECORD_TALK_ANOMALY_CLIPS = booleanPreferencesKey("record_talk_anomaly_clips")
        /** 4.14 (#211 Phase 2): optional 1-5 subjective alertness check-ins (`ts:rating;...`). */
        val ALERTNESS_CHECKINS = stringPreferencesKey("alertness_checkins")
    }

    val trackingMode: Flow<dev.vic41148.somn.core.domain.model.TrackingMode> = context.dataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }.map { preferences ->
            // F-30: Sonar UI is disabled until hardware calibration, so a stored
            // SONAR preference (older builds) must never take effect silently.
            if (!dev.vic41148.somn.core.domain.model.SONAR_FEATURE_ENABLED) {
                dev.vic41148.somn.core.domain.model.TrackingMode.ACCELEROMETER
            } else {
                try {
                    dev.vic41148.somn.core.domain.model.TrackingMode.valueOf(
                        preferences[PreferencesKeys.TRACKING_MODE] ?: "ACCELEROMETER"
                    )
                } catch (e: Exception) {
                    dev.vic41148.somn.core.domain.model.TrackingMode.ACCELEROMETER
                }
            }
        }

    val backupUri: Flow<String?> = context.dataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }.map { preferences ->
            unseal(preferences[PreferencesKeys.BACKUP_URI])
        }

    val selectedCaptchaTaskId: Flow<String> = context.dataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }.map { preferences ->
            preferences[PreferencesKeys.SELECTED_CAPTCHA_TASK_ID] ?: "math"
        }

    val qrCodeValue: Flow<String?> = context.dataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }.map { preferences ->
            unseal(preferences[PreferencesKeys.QR_CODE_VALUE])
        }

    val maxSnoozeCount: Flow<Int> = context.dataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }.map { preferences ->
            preferences[PreferencesKeys.MAX_SNOOZE_COUNT] ?: 3
        }

    suspend fun updateTrackingMode(mode: dev.vic41148.somn.core.domain.model.TrackingMode) {
        // F-30: while the Sonar feature is disabled, writes coerce to accelerometer
        // so no caller can re-enable it behind the hidden Settings picker.
        val effective = if (dev.vic41148.somn.core.domain.model.SONAR_FEATURE_ENABLED) {
            mode
        } else {
            dev.vic41148.somn.core.domain.model.TrackingMode.ACCELEROMETER
        }
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.TRACKING_MODE] = effective.name
        }
    }

    /** Full wipe support: drops every preference, onboarding-completed included. */
    suspend fun clearAll() {
        context.dataStore.edit { it.clear() }
        WidgetRefresher.notifyAll(context)
    }

    suspend fun updateBackupUri(uri: String?) {
        context.dataStore.edit { preferences ->
            if (uri == null) {
                preferences.remove(PreferencesKeys.BACKUP_URI)
            } else {
                preferences[PreferencesKeys.BACKUP_URI] = seal(uri)
            }
        }
    }

    suspend fun updateSelectedCaptchaTask(taskId: String) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.SELECTED_CAPTCHA_TASK_ID] = taskId
        }
    }

    suspend fun updateQrCodeValue(value: String?) {
        context.dataStore.edit { preferences ->
            if (value == null) {
                preferences.remove(PreferencesKeys.QR_CODE_VALUE)
            } else {
                preferences[PreferencesKeys.QR_CODE_VALUE] = seal(value)
            }
        }
    }

    suspend fun updateMaxSnoozeCount(count: Int) {
        context.dataStore.edit { preferences ->
            preferences[PreferencesKeys.MAX_SNOOZE_COUNT] = count
        }
    }

    /** SESS-03: minutes beyond the user's target sleep duration before a session is flagged oversleep. */
    val oversleepThresholdMinutes: Flow<Int> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.OVERSLEEP_THRESHOLD_MINUTES] ?: 60 }

    suspend fun updateOversleepThresholdMinutes(minutes: Int) {
        context.dataStore.edit { it[PreferencesKeys.OVERSLEEP_THRESHOLD_MINUTES] = minutes }
    }

    /** WAKE-01: whether to require a post-dismiss wake confirmation before fully silencing the alarm. */
    val wakeVerificationEnabled: Flow<Boolean> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.WAKE_VERIFICATION_ENABLED] ?: true }

    suspend fun updateWakeVerificationEnabled(enabled: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.WAKE_VERIFICATION_ENABLED] = enabled }
    }

    /** Dock bubble pops on touch and glides while dragging, instead of waiting for a press-and-hold. On by default; hold-only (#149) remains the opt-out. */
    val dockBubbleOnPress: Flow<Boolean> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.DOCK_BUBBLE_ON_PRESS] ?: true }

    suspend fun updateDockBubbleOnPress(enabled: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.DOCK_BUBBLE_ON_PRESS] = enabled }
    }

    /** WAKE-01: seconds the user has to confirm they're awake before WAKE-02's re-ring fires. */
    val wakeVerificationWindowSeconds: Flow<Int> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.WAKE_VERIFICATION_WINDOW_SECONDS] ?: 15 }

    suspend fun updateWakeVerificationWindowSeconds(seconds: Int) {
        context.dataStore.edit { it[PreferencesKeys.WAKE_VERIFICATION_WINDOW_SECONDS] = seconds }
    }


    /** THEME-01: whether Material You should tint the app from the wallpaper on Android 12+. */
    val useDynamicColor: Flow<Boolean> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.USE_DYNAMIC_COLOR] ?: true }

    suspend fun updateUseDynamicColor(enabled: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.USE_DYNAMIC_COLOR] = enabled }
    }

    /** Pinned theme mode. Unknown stored values fall back to SYSTEM, never crash. */
    val themeMode: Flow<dev.vic41148.somn.core.domain.model.ThemeMode> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map {
            try {
                dev.vic41148.somn.core.domain.model.ThemeMode.valueOf(
                    it[PreferencesKeys.THEME_MODE] ?: "SYSTEM"
                )
            } catch (e: IllegalArgumentException) {
                dev.vic41148.somn.core.domain.model.ThemeMode.SYSTEM
            }
        }

    suspend fun updateThemeMode(mode: dev.vic41148.somn.core.domain.model.ThemeMode) {
        context.dataStore.edit { it[PreferencesKeys.THEME_MODE] = mode.name }
    }

    /** Clock format preference. Unknown stored values fall back to SYSTEM, never crash. */
    val timeFormatPreference: Flow<dev.vic41148.somn.core.domain.model.TimeFormatPreference> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map {
            try {
                dev.vic41148.somn.core.domain.model.TimeFormatPreference.valueOf(
                    it[PreferencesKeys.TIME_FORMAT_PREFERENCE] ?: "SYSTEM"
                )
            } catch (e: IllegalArgumentException) {
                dev.vic41148.somn.core.domain.model.TimeFormatPreference.SYSTEM
            }
        }

    suspend fun updateTimeFormatPreference(pref: dev.vic41148.somn.core.domain.model.TimeFormatPreference) {
        context.dataStore.edit { it[PreferencesKeys.TIME_FORMAT_PREFERENCE] = pref.name }
        WidgetRefresher.notifyAll(context)
    }

    private fun observeBoolPreference(
        key: Preferences.Key<Boolean>,
        default: Boolean = true
    ): Flow<Boolean> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[key] ?: default }

    /** R1: whether the Morning Ready verdict + Today outlook cards show on Home. */
    val showReadinessCard: Flow<Boolean> = observeBoolPreference(PreferencesKeys.SHOW_READINESS_CARD)

    suspend fun updateShowReadinessCard(enabled: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.SHOW_READINESS_CARD] = enabled }
    }

    /** Home "This Week" rings card visibility, on by default. */
    val showHomeThisWeek: Flow<Boolean> =
        observeBoolPreference(PreferencesKeys.SHOW_HOME_THIS_WEEK)

    suspend fun updateShowHomeThisWeek(enabled: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.SHOW_HOME_THIS_WEEK] = enabled }
    }

    /** Home Weekly Rhythm card visibility, on by default (#210). */
    val showHomeWeeklyRhythm: Flow<Boolean> =
        observeBoolPreference(PreferencesKeys.SHOW_HOME_WEEKLY_RHYTHM)

    suspend fun updateShowHomeWeeklyRhythm(enabled: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.SHOW_HOME_WEEKLY_RHYTHM] = enabled }
    }

    /** Home Sleep Debt summary card visibility, on by default (#210). */
    val showHomeSleepDebt: Flow<Boolean> =
        observeBoolPreference(PreferencesKeys.SHOW_HOME_SLEEP_DEBT)

    suspend fun updateShowHomeSleepDebt(enabled: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.SHOW_HOME_SLEEP_DEBT] = enabled }
    }

    /** Home Wind-down card visibility, on by default (#210). */
    val showHomeWindDown: Flow<Boolean> =
        observeBoolPreference(PreferencesKeys.SHOW_HOME_WIND_DOWN)

    suspend fun updateShowHomeWindDown(enabled: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.SHOW_HOME_WIND_DOWN] = enabled }
    }

    /** Home Smart Alarm card visibility, on by default (#210). */
    val showHomeSmartAlarm: Flow<Boolean> =
        observeBoolPreference(PreferencesKeys.SHOW_HOME_SMART_ALARM)

    suspend fun updateShowHomeSmartAlarm(enabled: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.SHOW_HOME_SMART_ALARM] = enabled }
    }

    /** Home Diary Mode card visibility, on by default (#210). */
    val showHomeDiary: Flow<Boolean> =
        observeBoolPreference(PreferencesKeys.SHOW_HOME_DIARY)

    suspend fun updateShowHomeDiary(enabled: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.SHOW_HOME_DIARY] = enabled }
    }

    /** 3.10: minimum movement magnitude (0.00..0.20 m/s^2) required to wake early. */
    val smartWakeMinMagnitude: Flow<Float> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { (it[PreferencesKeys.SMART_WAKE_MIN_MAGNITUDE] ?: 0f).coerceIn(0f, 0.20f) }

    suspend fun updateSmartWakeMinMagnitude(magnitude: Float) {
        val clamped = magnitude.coerceIn(0f, 0.20f)
        context.dataStore.edit { it[PreferencesKeys.SMART_WAKE_MIN_MAGNITUDE] = clamped }
    }

    /** 3.10: master switch for smart early wake, on by default. */
    val smartWakeEnabled: Flow<Boolean> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.SMART_WAKE_ENABLED] ?: true }

    suspend fun updateSmartWakeEnabled(enabled: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.SMART_WAKE_ENABLED] = enabled }
    }

    /** 3.1: phone placement preset for adaptive overnight staging. */
    val phonePlacement: Flow<dev.vic41148.somn.core.domain.model.PhonePlacement> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map {
            dev.vic41148.somn.core.domain.model.PhonePlacement.valueOfSafe(
                it[PreferencesKeys.PHONE_PLACEMENT]
            )
        }

    suspend fun updatePhonePlacement(placement: dev.vic41148.somn.core.domain.model.PhonePlacement) {
        context.dataStore.edit { it[PreferencesKeys.PHONE_PLACEMENT] = placement.name }
    }

    /** 3.5 (#41): mic sensitivity offset in dB (-12..+12, default 0). */
    val micSensitivityOffsetDb: Flow<Float> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { (it[PreferencesKeys.MIC_SENSITIVITY_OFFSET_DB] ?: 0f).coerceIn(-12f, 12f) }

    suspend fun updateMicSensitivityOffsetDb(offsetDb: Float) {
        val clamped = offsetDb.coerceIn(-12f, 12f)
        context.dataStore.edit { it[PreferencesKeys.MIC_SENSITIVITY_OFFSET_DB] = clamped }
    }

    /** Master opt-in for saving WAV clips of any event type (default false: metadata only). */
    val saveAudioClips: Flow<Boolean> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.SAVE_AUDIO_CLIPS] ?: false }

    suspend fun updateSaveAudioClips(enabled: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.SAVE_AUDIO_CLIPS] = enabled }
    }

    /** 4.3 (S5): save WAV clips for TALK/ANOMALY events (default false: metadata only). */
    val recordTalkAnomalyClips: Flow<Boolean> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.RECORD_TALK_ANOMALY_CLIPS] ?: false }

    suspend fun updateRecordTalkAnomalyClips(enabled: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.RECORD_TALK_ANOMALY_CLIPS] = enabled }
    }

    /** R2: Rest Mode boundary, null when off. Set = now, clear = remove the key. */
    val restModeSince: Flow<Long?> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.REST_MODE_SINCE] }

    suspend fun setRestModeSince(sinceMillis: Long?) {
        context.dataStore.edit {
            if (sinceMillis == null) it.remove(PreferencesKeys.REST_MODE_SINCE)
            else it[PreferencesKeys.REST_MODE_SINCE] = sinceMillis
        }
        WidgetRefresher.notifyAll(context)
    }

    /** Spec §6.6 gamification kill-switch, on by default so existing users see no change. */
    val showStreaksScores: Flow<Boolean> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.SHOW_STREAKS_SCORES] ?: true }

    suspend fun updateShowStreaksScores(enabled: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.SHOW_STREAKS_SCORES] = enabled }
        WidgetRefresher.notifyAll(context)
    }

    /** Spec §6.2 grace pool ledger. [recordGraceDates] is the only writer, it no-ops
     * when nothing changed so the summary recompute loop settles after one union. */
    val graceMonth: Flow<String?> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.GRACE_MONTH] }

    val graceDatesCsv: Flow<String?> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.GRACE_DATES] }

    suspend fun recordGraceDates(monthKey: String, datesCsv: String) {
        context.dataStore.edit {
            if (it[PreferencesKeys.GRACE_MONTH] != monthKey || it[PreferencesKeys.GRACE_DATES] != datesCsv) {
                it[PreferencesKeys.GRACE_MONTH] = monthKey
                it[PreferencesKeys.GRACE_DATES] = datesCsv
            }
        }
    }

    /** Wind-down nudge toggle, off by default: a new notification needs opting into. */
    val windDownReminder: Flow<Boolean> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.WIND_DOWN_REMINDER] ?: false }

    suspend fun updateWindDownReminder(enabled: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.WIND_DOWN_REMINDER] = enabled }
    }

    /**
     * R5 menopause check-in answers as "2,0,3,..." (question order = MENOPAUSE_QUESTIONS).
     * Null until first completed, prefs, not Room, questionnaire data stays a setting.
     */
    val menoAnswers: Flow<List<Int>?> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { prefs ->
            unseal(prefs[PreferencesKeys.MENO_ANSWERS_CSV])?.split(",")?.mapNotNull { it.toIntOrNull() }
        }

    suspend fun saveMenoAnswers(answers: List<Int>) {
        context.dataStore.edit { it[PreferencesKeys.MENO_ANSWERS_CSV] = seal(answers.joinToString(",")) }
    }

    /**
     * Hemisphere pin for seasonal analysis, [HemisphereOverride.AUTO] keeps the UTC-offset
     * heuristic, NORTHERN/SOUTHERN force the season mapping.
     */
    val hemisphereOverride: Flow<dev.vic41148.somn.core.domain.model.HemisphereOverride> =
        context.dataStore.data
            .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
            .map { prefs ->
                val raw = prefs[PreferencesKeys.HEMISPHERE_OVERRIDE]
                try {
                    dev.vic41148.somn.core.domain.model.HemisphereOverride.valueOf(raw ?: "AUTO")
                } catch (e: Exception) {
                    dev.vic41148.somn.core.domain.model.HemisphereOverride.AUTO
                }
            }

    suspend fun updateHemisphereOverride(
        override: dev.vic41148.somn.core.domain.model.HemisphereOverride
    ) {
        context.dataStore.edit { it[PreferencesKeys.HEMISPHERE_OVERRIDE] = override.name }
    }

    /** HEALTH-01/02: user opt-in, off by default, syncing external health data is not implied by installing the app. */
    val healthConnectEnabled: Flow<Boolean> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.HEALTH_CONNECT_ENABLED] ?: false }

    suspend fun updateHealthConnectEnabled(enabled: Boolean) {
        context.dataStore.edit {
            it[PreferencesKeys.HEALTH_CONNECT_ENABLED] = enabled
            // PR 2: turning sync on starts a fresh window — nights recorded while it was
            // off (and anything older) are never pushed to Health Connect.
            if (enabled) {
                it[PreferencesKeys.HEALTH_CONNECT_SYNC_SINCE_MILLIS] = System.currentTimeMillis()
            }
        }
    }

    /**
     * PR 2: earliest session end (epoch millis) Health Connect sync may export. Null until
     * first set — by [updateHealthConnectEnabled] on toggle-on, or by the first foreground
     * sync pass on upgraded installs that already had the toggle on.
     */
    val healthConnectSyncSinceMillis: Flow<Long?> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.HEALTH_CONNECT_SYNC_SINCE_MILLIS] }

    suspend fun setHealthConnectSyncSinceMillis(millis: Long) {
        context.dataStore.edit { it[PreferencesKeys.HEALTH_CONNECT_SYNC_SINCE_MILLIS] = millis }
    }

    /**
     * Task 14 (AUDIO-01), off by default. Gates YAMNet-based classification as an alternative
     * to the ZCR heuristic in [dev.vic41148.somn.core.audio.AudioEventClassifier] so it can be
     * A/B'd rather than silently replacing the existing (already-shipped) heuristic. Not
     * validated for accuracy (AUDIO-02) or battery impact (AUDIO-03), those are separate,
     * still-open follow-ups.
     */
    val yamnetClassificationEnabled: Flow<Boolean> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.YAMNET_CLASSIFICATION_ENABLED] ?: false }

    suspend fun updateYamnetClassificationEnabled(enabled: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.YAMNET_CLASSIFICATION_ENABLED] = enabled }
    }

    /** Whether SleepTrackingService vibrates the phone as a gentle nudge on detected snoring. On by default (existing behavior), but with no way to turn it off before this. */
    val snoreNudgeEnabled: Flow<Boolean> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.SNORE_NUDGE_ENABLED] ?: true }

    suspend fun updateSnoreNudgeEnabled(enabled: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.SNORE_NUDGE_ENABLED] = enabled }
    }

    /**
     * How long sleep-talk WAV clips survive on disk, in days. Recordings of someone talking in
     * their sleep are about the most sensitive thing this app holds, so the default forgets them
     * after a week rather than keeping them until the user thinks to look.
     */
    val clipRetentionDays: Flow<Int> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.CLIP_RETENTION_DAYS] ?: DEFAULT_CLIP_RETENTION_DAYS }

    suspend fun updateClipRetentionDays(days: Int) {
        context.dataStore.edit { it[PreferencesKeys.CLIP_RETENTION_DAYS] = days }
    }

    val hapticsEnabled: Flow<Boolean> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.HAPTICS_ENABLED] ?: true }

    suspend fun updateHapticsEnabled(enabled: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.HAPTICS_ENABLED] = enabled }
    }

    val hapticsIntensity: Flow<dev.vic41148.somn.core.domain.haptic.HapticsIntensity> =
        context.dataStore.data
            .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
            .map { prefs ->
                try {
                    dev.vic41148.somn.core.domain.haptic.HapticsIntensity.valueOf(
                        prefs[PreferencesKeys.HAPTICS_INTENSITY] ?: "STANDARD"
                    )
                } catch (e: Exception) {
                    dev.vic41148.somn.core.domain.haptic.HapticsIntensity.STANDARD
                }
            }

    suspend fun updateHapticsIntensity(intensity: dev.vic41148.somn.core.domain.haptic.HapticsIntensity) {
        context.dataStore.edit { it[PreferencesKeys.HAPTICS_INTENSITY] = intensity.name }
    }

    // ── NAS Preferences ──────────────────────────────────────────────

    val nasEnabled: Flow<Boolean> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.NAS_ENABLED] ?: false }

    val nasHost: Flow<String> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { unseal(it[PreferencesKeys.NAS_HOST]) ?: "" }

    val nasPath: Flow<String> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { unseal(it[PreferencesKeys.NAS_PATH]) ?: "/somn" }

    val nasUsername: Flow<String> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { unseal(it[PreferencesKeys.NAS_USERNAME]) ?: "" }

    val nasProtocol: Flow<String> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.NAS_PROTOCOL] ?: "WEBDAV" }

    val nasPort: Flow<Int> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.NAS_PORT] ?: 443 }

    /** Defaults to true: an unconfigured NAS connection must not start out unencrypted. */
    val nasUseHttps: Flow<Boolean> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.NAS_USE_HTTPS] ?: true }

    suspend fun updateNasUseHttps(useHttps: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.NAS_USE_HTTPS] = useHttps }
    }

    suspend fun updateNasEnabled(enabled: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.NAS_ENABLED] = enabled }
    }

    suspend fun updateNasHost(host: String) {
        context.dataStore.edit { it[PreferencesKeys.NAS_HOST] = seal(host) }
    }

    suspend fun updateNasPath(path: String) {
        context.dataStore.edit { it[PreferencesKeys.NAS_PATH] = seal(path) }
    }

    suspend fun updateNasUsername(username: String) {
        context.dataStore.edit { it[PreferencesKeys.NAS_USERNAME] = seal(username) }
    }

    suspend fun updateNasProtocol(protocol: String) {
        context.dataStore.edit { it[PreferencesKeys.NAS_PROTOCOL] = protocol }
    }

    suspend fun updateNasPort(port: Int) {
        context.dataStore.edit { it[PreferencesKeys.NAS_PORT] = port }
    }

    /** Encrypts [password] via [EncryptionUtils] (Android Keystore-backed AES-256-GCM) before persisting. */
    suspend fun updateNasPassword(password: String) {
        val encrypted = encryptionUtils.encryptBytes(password.toByteArray(Charsets.UTF_8))
        context.dataStore.edit {
            it[PreferencesKeys.NAS_PASSWORD_ENCRYPTED] = android.util.Base64.encodeToString(
                encrypted, android.util.Base64.NO_WRAP
            )
        }
    }

    /** Decrypts the stored NAS password, or null if none has been set. */
    suspend fun getNasPassword(): String? {
        val encoded = context.dataStore.data.map { it[PreferencesKeys.NAS_PASSWORD_ENCRYPTED] }
            .catch { if (it is IOException) emit(null) else throw it }
            .first()
            ?: return null
        val encrypted = android.util.Base64.decode(encoded, android.util.Base64.NO_WRAP)
        return String(encryptionUtils.decryptBytes(encrypted), Charsets.UTF_8)
    }

    // ---- Backup recovery passphrase ----

    /** True once a recovery passphrase exists, without one, backups cannot be encrypted portably. */
    val backupPassphraseSet: Flow<Boolean> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { !it[PreferencesKeys.BACKUP_PASSPHRASE_ENCRYPTED].isNullOrBlank() }

    /** Encrypts [passphrase] via [EncryptionUtils] (Keystore-backed) before persisting. */
    open suspend fun updateBackupPassphrase(passphrase: String) {
        val encrypted = encryptionUtils.encryptBytes(passphrase.toByteArray(Charsets.UTF_8))
        context.dataStore.edit {
            it[PreferencesKeys.BACKUP_PASSPHRASE_ENCRYPTED] = android.util.Base64.encodeToString(
                encrypted, android.util.Base64.NO_WRAP
            )
        }
    }

    /**
     * Stable ID for this install, generated once and persisted. Backup file names carry
     * it so a fresh install never overwrites or prunes another install's backups in a
     * shared folder. Cleared by [clearAll], so a wiped app counts as a new install.
     */
    suspend fun getOrCreateBackupInstallId(): String {
        context.dataStore.edit { prefs ->
            if (prefs[PreferencesKeys.BACKUP_INSTALL_ID] == null) {
                prefs[PreferencesKeys.BACKUP_INSTALL_ID] =
                    java.util.UUID.randomUUID().toString().replace("-", "")
            }
        }
        return context.dataStore.data.first()[PreferencesKeys.BACKUP_INSTALL_ID]
            ?: error("Backup install ID was not persisted")
    }

    /** Decrypts the stored recovery passphrase, or null if the user has not set one yet. */
    suspend fun getBackupPassphrase(): String? {
        val encoded = context.dataStore.data.map { it[PreferencesKeys.BACKUP_PASSPHRASE_ENCRYPTED] }
            .catch { if (it is IOException) emit(null) else throw it }
            .first()
            ?: return null
        val encrypted = android.util.Base64.decode(encoded, android.util.Base64.NO_WRAP)
        return String(encryptionUtils.decryptBytes(encrypted), Charsets.UTF_8)
    }

    // ---- In-app self-updater preferences ----

    val updateAutoCheck: Flow<Boolean> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.UPDATE_AUTO_CHECK] ?: true }

    suspend fun updateUpdateAutoCheck(enabled: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.UPDATE_AUTO_CHECK] = enabled }
    }

    val updateCheckIntervalDays: Flow<Int> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.UPDATE_CHECK_INTERVAL_DAYS] ?: 1 }

    suspend fun updateUpdateCheckIntervalDays(days: Int) {
        context.dataStore.edit { it[PreferencesKeys.UPDATE_CHECK_INTERVAL_DAYS] = days }
    }

    val updateLastCheckedMs: Flow<Long> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.UPDATE_LAST_CHECKED_MS] ?: -1L }

    suspend fun updateUpdateLastCheckedMs(ms: Long) {
        context.dataStore.edit { it[PreferencesKeys.UPDATE_LAST_CHECKED_MS] = ms }
    }

    val updateSkippedVersion: Flow<String> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.UPDATE_SKIPPED_VERSION] ?: "" }

    suspend fun updateUpdateSkippedVersion(tag: String) {
        context.dataStore.edit { it[PreferencesKeys.UPDATE_SKIPPED_VERSION] = tag }
    }

    val updateStagedRelease: Flow<dev.vic41148.somn.core.domain.model.StagedRelease> =
        context.dataStore.data
            .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
            .map { prefs ->
                prefs[PreferencesKeys.UPDATE_STAGED_RELEASE]?.let(::parseStagedRelease)
                    ?: dev.vic41148.somn.core.domain.model.StagedRelease("", "", "", null, null, 0L)
            }

    suspend fun updateUpdateStagedRelease(release: dev.vic41148.somn.core.domain.model.StagedRelease?) {
        context.dataStore.edit { prefs ->
            if (release == null) {
                prefs.remove(PreferencesKeys.UPDATE_STAGED_RELEASE)
            } else {
                prefs[PreferencesKeys.UPDATE_STAGED_RELEASE] = encodeStagedRelease(release)
            }
        }
    }

    val updateRestorePromptShown: Flow<Boolean> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.UPDATE_RESTORE_PROMPT_SHOWN] ?: false }

    suspend fun updateUpdateRestorePromptShown(shown: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.UPDATE_RESTORE_PROMPT_SHOWN] = shown }
    }

    /** One-time partner/bystander audio notice, shown when continuous-mic tracking is chosen. */
    val bystanderNoticeShown: Flow<Boolean> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.BYSTANDER_NOTICE_SHOWN] ?: false }

    suspend fun updateBystanderNoticeShown(shown: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.BYSTANDER_NOTICE_SHOWN] = shown }
    }

    /**
     * Opt-in app lock. Gates the UI at cold start only, background tracking, alarms, and
     * workers keep running, because an overnight sleep tracker that stops tracking while
     * locked would be broken by design. At-rest data stays SQLCipher-encrypted regardless.
     */
    val appLockEnabled: Flow<Boolean> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.APP_LOCK_ENABLED] ?: false }

    suspend fun updateAppLockEnabled(enabled: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.APP_LOCK_ENABLED] = enabled }
    }

    /**
     * Opt-in screenshots and screen recording on Session Detail, off by default.
     * The backup screen ignores this preference and stays secured either way, because
     * it shows the recovery key.
     */
    val allowSleepDetailScreenshots: Flow<Boolean> =
        observeBoolPreference(PreferencesKeys.ALLOW_SLEEP_DETAIL_SCREENSHOTS, default = false)

    suspend fun updateAllowSleepDetailScreenshots(enabled: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.ALLOW_SLEEP_DETAIL_SCREENSHOTS] = enabled }
    }

    // ---- Last automatic-backup status (1.12) ----

    val lastBackupSuccessMillis: Flow<Long?> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.LAST_BACKUP_SUCCESS_MILLIS] }

    val lastBackupError: Flow<String?> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.LAST_BACKUP_ERROR] }

    val consecutiveBackupFailures: Flow<Int> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.CONSECUTIVE_BACKUP_FAILURES] ?: 0 }

    /** 3.7: user declares a free-running (drifting, alarm-free) schedule. */
    val freeRunningSchedule: Flow<Boolean> = observeBoolPreference(
        PreferencesKeys.FREE_RUNNING_SCHEDULE, default = false
    )

    /** 4.14: optional subjective alertness check-ins (newest last, capped at 60). */
    val alertnessCheckIns: Flow<List<dev.vic41148.somn.core.domain.usecase.AlertnessCheckIn>> =
        context.dataStore.data
            .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
            .map { dev.vic41148.somn.core.domain.usecase.AlertnessCheckInCodec.decode(it[PreferencesKeys.ALERTNESS_CHECKINS]) }

    suspend fun logAlertnessCheckIn(rating: Int, timestampMillis: Long = System.currentTimeMillis()) {
        context.dataStore.edit { prefs ->
            val current = dev.vic41148.somn.core.domain.usecase.AlertnessCheckInCodec.decode(prefs[PreferencesKeys.ALERTNESS_CHECKINS])
            val updated = current + dev.vic41148.somn.core.domain.usecase.AlertnessCheckIn(
                timestampMillis = timestampMillis,
                rating = rating.coerceIn(1, 5)
            )
            prefs[PreferencesKeys.ALERTNESS_CHECKINS] =
                dev.vic41148.somn.core.domain.usecase.AlertnessCheckInCodec.encode(updated)
        }
    }

    suspend fun updateFreeRunningSchedule(enabled: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.FREE_RUNNING_SCHEDULE] = enabled }
    }

    /** 4.8: open diary block start, null when idle. Survives process death by design. */
    val diaryStartMillis: Flow<Long?> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.DIARY_START_MILLIS] }

    suspend fun setDiaryStartMillis(millis: Long?) {
        context.dataStore.edit { prefs ->
            if (millis == null) prefs.remove(PreferencesKeys.DIARY_START_MILLIS)
            else prefs[PreferencesKeys.DIARY_START_MILLIS] = millis
        }
    }

    /**
     * 4.8: diary stop tapped on the morning form. Persisted alongside the start so
     * process death between Stop and Save restores the form with the original stop
     * time instead of forcing a re-stop at a later wall-clock time.
     */
    val diaryPendingStopMillis: Flow<Long?> = context.dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { it[PreferencesKeys.DIARY_PENDING_STOP_MILLIS] }

    suspend fun setDiaryPendingStopMillis(millis: Long?) {
        context.dataStore.edit { prefs ->
            if (millis == null) prefs.remove(PreferencesKeys.DIARY_PENDING_STOP_MILLIS)
            else prefs[PreferencesKeys.DIARY_PENDING_STOP_MILLIS] = millis
        }
    }

    /** Clears start + pending stop atomically (save success and discard). */
    suspend fun clearDiaryBlock() {
        context.dataStore.edit { prefs ->
            prefs.remove(PreferencesKeys.DIARY_START_MILLIS)
            prefs.remove(PreferencesKeys.DIARY_PENDING_STOP_MILLIS)
        }
    }

    /** 4.12 D10: smoker flag for the caffeine half-life model. */
    val caffeineSmoker: Flow<Boolean> = observeBoolPreference(
        PreferencesKeys.CAFFEINE_SMOKER, default = false
    )

    suspend fun updateCaffeineSmoker(enabled: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.CAFFEINE_SMOKER] = enabled }
    }

    /** 4.12 D10: hormonal contraception flag for the caffeine half-life model. */
    val hormonalContraception: Flow<Boolean> = observeBoolPreference(
        PreferencesKeys.HORMONAL_CONTRACEPTION, default = false
    )

    suspend fun updateHormonalContraception(enabled: Boolean) {
        context.dataStore.edit { it[PreferencesKeys.HORMONAL_CONTRACEPTION] = enabled }
    }

    /** One-shot read for BackupRepository's status transition; never throws on IO error. */
    suspend fun getBackupStatus(): BackupStatus {
        val prefs = context.dataStore.data
            .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
            .first()
        return BackupStatus(
            lastSuccessMillis = prefs[PreferencesKeys.LAST_BACKUP_SUCCESS_MILLIS],
            lastError = prefs[PreferencesKeys.LAST_BACKUP_ERROR],
            consecutiveFailures = prefs[PreferencesKeys.CONSECUTIVE_BACKUP_FAILURES] ?: 0,
            lastFailureAlertMillis = prefs[PreferencesKeys.LAST_BACKUP_FAILURE_ALERT_MILLIS]
        )
    }

    /** Writes the whole status in one edit so readers never see a torn state. */
    suspend fun recordBackupStatus(status: BackupStatus) {
        context.dataStore.edit { prefs ->
            if (status.lastSuccessMillis == null) {
                prefs.remove(PreferencesKeys.LAST_BACKUP_SUCCESS_MILLIS)
            } else {
                prefs[PreferencesKeys.LAST_BACKUP_SUCCESS_MILLIS] = status.lastSuccessMillis
            }
            if (status.lastError == null) {
                prefs.remove(PreferencesKeys.LAST_BACKUP_ERROR)
            } else {
                prefs[PreferencesKeys.LAST_BACKUP_ERROR] = status.lastError
            }
            prefs[PreferencesKeys.CONSECUTIVE_BACKUP_FAILURES] = status.consecutiveFailures
            if (status.lastFailureAlertMillis == null) {
                prefs.remove(PreferencesKeys.LAST_BACKUP_FAILURE_ALERT_MILLIS)
            } else {
                prefs[PreferencesKeys.LAST_BACKUP_FAILURE_ALERT_MILLIS] =
                    status.lastFailureAlertMillis
            }
        }
    }

    private fun encodeStagedRelease(r: dev.vic41148.somn.core.domain.model.StagedRelease): String {
        val json = org.json.JSONObject()
        json.put("tag", r.tag)
        json.put("versionName", r.versionName)
        json.put("notes", r.notes)
        r.apkUrl?.let { json.put("apkUrl", it) }
        r.sha256?.let { json.put("sha256", it) }
        json.put("atMs", r.atMs)
        return json.toString()
    }

    private fun parseStagedRelease(raw: String): dev.vic41148.somn.core.domain.model.StagedRelease {
        return try {
            val json = org.json.JSONObject(raw)
            dev.vic41148.somn.core.domain.model.StagedRelease(
                tag = json.optString("tag", ""),
                versionName = json.optString("versionName", ""),
                notes = json.optString("notes", ""),
                apkUrl = if (json.isNull("apkUrl")) null else json.optString("apkUrl", "").ifBlank { null },
                sha256 = if (json.isNull("sha256")) null else json.optString("sha256", "").ifBlank { null },
                atMs = json.optLong("atMs", 0L)
            )
        } catch (e: Exception) {
            dev.vic41148.somn.core.domain.model.StagedRelease("", "", "", null, null, 0L)
        }
    }
}
