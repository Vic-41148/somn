package dev.vic41148.somn.feature.alarm.service

import dev.vic41148.somn.core.ui.localization.withAppLocale
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import dagger.hilt.android.AndroidEntryPoint
import dev.vic41148.somn.core.data.diagnostics.CrashLogStore
import dev.vic41148.somn.core.data.repository.UserProfileRepository
import dev.vic41148.somn.core.domain.model.AlarmEventType
import dev.vic41148.somn.feature.alarm.receiver.AlarmReceiver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Service that manages alarm playback with gradual volume increase.
 * Uses Hilt for injection.
 */
@AndroidEntryPoint
class AlarmService : Service() {

    // Lazy injection keeps CE-backed Room/DataStore/WorkManager untouched during Direct Boot (F-03).
    @javax.inject.Inject
    lateinit var userProfileRepository: dagger.Lazy<UserProfileRepository>

    @javax.inject.Inject
    lateinit var preferencesRepository: dagger.Lazy<dev.vic41148.somn.core.data.repository.SomnPreferencesRepository>

    @javax.inject.Inject
    lateinit var backupRepository: dagger.Lazy<dev.vic41148.somn.core.data.repository.BackupRepository>

    @javax.inject.Inject
    lateinit var alarmRepository: dagger.Lazy<dev.vic41148.somn.core.data.repository.AlarmRepository>

    @javax.inject.Inject
    lateinit var alarmScheduler: dagger.Lazy<dev.vic41148.somn.core.domain.repository.AlarmScheduler>

    @javax.inject.Inject
    lateinit var alarmEventRepository: dagger.Lazy<dev.vic41148.somn.core.data.repository.AlarmEventRepository>

    private var mediaPlayer: MediaPlayer? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var vibrator: Vibrator? = null
    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    /**
     * History writes handed off at dismiss live here, never cancelled: onDestroy
     * cancels [serviceScope], which would drop a record launched just before
     * stopSelf(). Jobs are single DB writes; this scope is GC'd with the service
     * instance once they finish.
     */
    private val eventRecordScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var startAlarmJob: Job? = null
    private var volumeJob: Job? = null
    private var wakeConfirmJob: Job? = null
    private var maxSnoozeCount = 3
    private var wakeConfirmAttempts = 0
    private var lastVibrationEnabled = true
    private var lastGradualSeconds = 60
    private var lastSoundUri: String = ""
    private var currentAlarmId: Long = -1L

    /**
     * Per-alarm smart wake window (minutes) for the current firing episode, when the firing
     * intent carried one. Drives the WAKE-01 confirmation window for this alarm (override in
     * minutes), null falls back to the global `wakeVerificationWindowSeconds` preference.
     */
    private var currentWakeWindowMinutes: Int? = null

    /** Snapshot of the firing alarm for history rows; set when the fire path loads it. */
    @Volatile
    private var currentAlarmSnapshot: dev.vic41148.somn.core.domain.model.Alarm? = null

    /**
     * S1: incremented every time a new alarm episode starts on this instance.
     * Async dismiss paths capture the episode when they start and re-check it after
     * every suspension, so a stale dismiss can never stop a newer alarm that took
     * over the same service instance while the dismiss was reading preferences.
     */
    private var alarmEpisode = 0

    internal val currentEpisodeForTest: Int get() = alarmEpisode
    internal val isSoundPlayingForTest: Boolean get() = mediaPlayer != null
    internal var onStartAlarmSettledForTest: (() -> Unit)? = null

    /** WAKE-01/02: lifecycle of one alarm-firing episode, including the post-dismiss wake check. */
    enum class AlarmPhase { FIRING, AWAITING_WAKE_CONFIRMATION, DISMISSED }

    companion object {
        const val CHANNEL_ID = "alarm_channel"
        const val NOTIFICATION_ID = 2001
        internal const val ACTION_WAKE_CONFIRM_EXPIRED = "dev.vic41148.somn.action.WAKE_CONFIRM_EXPIRED"
        internal const val EXTRA_WAKE_CONFIRM_EPISODE = "wake_confirm_episode"
        private const val WAKE_CONFIRM_REQUEST_CODE = 0x30000002

        /** Fail-open cap, after this many missed wake confirmations, dismiss outright rather than ring forever. */
        internal const val MAX_WAKE_CONFIRM_ATTEMPTS = 3

        private val _isAlarmFiring = MutableStateFlow(false)
        val isAlarmFiring: StateFlow<Boolean> = _isAlarmFiring.asStateFlow()

        private val _currentAlarmLabel = MutableStateFlow("")
        val currentAlarmLabel: StateFlow<String> = _currentAlarmLabel.asStateFlow()

        private val _currentCaptchaType = MutableStateFlow("NONE")
        val currentCaptchaType: StateFlow<String> = _currentCaptchaType.asStateFlow()

        private val _canSnooze = MutableStateFlow(true)
        val canSnooze: StateFlow<Boolean> = _canSnooze.asStateFlow()

        private val _phase = MutableStateFlow(AlarmPhase.FIRING)
        val phase: StateFlow<AlarmPhase> = _phase.asStateFlow()

        private val _wakeConfirmDeadlineMillis = MutableStateFlow<Long?>(null)
        val wakeConfirmDeadlineMillis: StateFlow<Long?> = _wakeConfirmDeadlineMillis.asStateFlow()

        private var snoozeCount = 0

        /** Hard-dismiss, bypassing wake verification entirely. The code keeps it for callers that need an immediate stop. */
        fun dismiss(context: Context) {
            val intent = Intent(context, AlarmService::class.java).apply {
                action = "DISMISS"
            }
            context.startService(intent)
        }

        /** WAKE-01: normal dismiss path, stops the ring and, if wake verification is enabled, starts the confirmation window instead of stopping the service outright. */
        fun requestDismiss(context: Context) {
            val intent = Intent(context, AlarmService::class.java).apply {
                action = "REQUEST_DISMISS"
            }
            context.startService(intent)
        }

        /** User confirmed they're awake within the window, completes the dismiss. */
        fun confirmAwake(context: Context) {
            val intent = Intent(context, AlarmService::class.java).apply {
                action = "CONFIRM_AWAKE"
            }
            context.startService(intent)
        }

        fun snooze(context: Context, durationMinutes: Int = 9) {
            val intent = Intent(context, AlarmService::class.java).apply {
                action = "SNOOZE"
                putExtra("snooze_minutes", durationMinutes)
            }
            context.startService(intent)
        }

        internal fun resetStaticStateForTest() {
            _isAlarmFiring.value = false
            _currentAlarmLabel.value = ""
            _currentCaptchaType.value = "NONE"
            _canSnooze.value = true
            _phase.value = AlarmPhase.FIRING
            _wakeConfirmDeadlineMillis.value = null
            snoozeCount = 0
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        if (DirectBootAlarmStore.isUserUnlocked(this)) {
            serviceScope.launch {
                preferencesRepository.get().maxSnoozeCount.collect {
                    maxSnoozeCount = it
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            "DISMISS" -> {
                val episode = alarmEpisode
                serviceScope.launch {
                    if (episode == alarmEpisode) performFullDismiss()
                }
            }
            "REQUEST_DISMISS" -> {
                // Capture the episode NOW, at intent time (S1): by the time the
                // launched coroutine runs, a newer alarm may already have started.
                val episode = alarmEpisode
                serviceScope.launch { handleRequestDismiss(episode) }
            }
            "CONFIRM_AWAKE" -> {
                handleConfirmAwake()
            }
            ACTION_WAKE_CONFIRM_EXPIRED -> {
                val targetEpisode = intent.getIntExtra(EXTRA_WAKE_CONFIRM_EPISODE, -1)
                if (targetEpisode == alarmEpisode &&
                    _phase.value == AlarmPhase.AWAITING_WAKE_CONFIRMATION
                ) {
                    handleWakeConfirmExpired(targetEpisode)
                }
            }
            "SNOOZE" -> {
                val episode = alarmEpisode
                if (!_canSnooze.value) {
                    // Snooze budget already exhausted (stale or double tap after the
                    // cap): dismiss instead of snoozing past maxSnoozeCount.
                    serviceScope.launch {
                        if (episode == alarmEpisode) performFullDismiss()
                    }
                } else {
                    snoozeCount++
                    if (snoozeCount >= maxSnoozeCount) {
                        _canSnooze.value = false
                    }
                    val fallbackMinutes = intent.getIntExtra("snooze_minutes", 9)
                    val alarmIdForSnooze = currentAlarmId
                    stopAlarm()
                    // Ends the firing episode: AlarmActivity's phase watcher finishes it, and the nav
                    // graph pops the in-app firing screen. (Previously phase stayed FIRING. Any UI
                    // that observed the phase, e.g. the alarm_firing route, would sit on a "ringing"
                    // screen forever after a snooze.)
                    _phase.value = AlarmPhase.DISMISSED
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    // Re-arm a one-shot snooze trigger before stopping the service, guarding
                    // stopSelf() by episode so a newer alarm starting mid-IO is never killed (F-06).
                    // The snooze duration and history snapshot are resolved inside this
                    // coroutine from the reloaded alarm: the fire path nulls the snapshot
                    // and loads it async, so reading either before the reload loses a
                    // fast tap (and DirectBoot fires, which never set a snapshot) to the
                    // 9-minute intent fallback and drops the SNOOZED history row.
                    if (alarmIdForSnooze != -1L) {
                        serviceScope.launch {
                            val alarm = withContext(Dispatchers.IO) {
                                if (DirectBootAlarmStore.isUserUnlocked(this@AlarmService)) {
                                    alarmRepository.get().getAlarm(alarmIdForSnooze)
                                } else {
                                    DirectBootAlarmStore.get(this@AlarmService, alarmIdForSnooze)
                                }
                            }
                            val snoozeAlarm = alarm ?: currentAlarmSnapshot
                            if (snoozeAlarm != null) {
                                currentAlarmSnapshot = snoozeAlarm
                                val snoozeMinutes = snoozeAlarm.snoozeDurationMinutes
                                withContext(Dispatchers.IO) {
                                    recordEvent(
                                        AlarmEventType.SNOOZED,
                                        "Snoozed for $snoozeMinutes min",
                                        snapshot = snoozeAlarm
                                    )
                                }
                                if (alarm != null) {
                                    AlarmReceiver.scheduleSnooze(
                                        context = this@AlarmService,
                                        alarmId = alarm.id,
                                        timeInMillis = System.currentTimeMillis() + snoozeMinutes * 60_000L,
                                        label = alarm.label,
                                        vibration = alarm.vibrationEnabled,
                                        gradualSeconds = alarm.gradualVolumeSeconds,
                                        captchaType = alarm.captchaType.name,
                                        wakeWindowMinutes = alarm.wakeWindowMinutes,
                                        soundUri = alarm.soundUri
                                    )
                                }
                            }
                            if (episode == alarmEpisode) stopSelf()
                        }
                    } else {
                        val snoozeMinutes = currentAlarmSnapshot?.snoozeDurationMinutes
                            ?: fallbackMinutes
                        serviceScope.launch(Dispatchers.IO) {
                            recordEvent(AlarmEventType.SNOOZED, "Snoozed for $snoozeMinutes min")
                        }
                        if (episode == alarmEpisode) stopSelf()
                    }
                }
            }
            else -> {
                val notificationManager = getSystemService(NotificationManager::class.java)
                if (android.os.Build.VERSION.SDK_INT >= 34) {
                    if (!notificationManager.canUseFullScreenIntent()) {
                        android.util.Log.w("AlarmService", "Full-screen intent permission revoked by system!")
                        // Optionally show a different high-priority notification or prompt user if possible
                    }
                }
                
                // A failed foreground promotion must never take the whole app down with it, stop
                // cleanly so the system does not kill the process for a service that started but
                // never went foreground (e.g. ForegroundServiceDidNotStartInTimeException on a
                // cold start, or ForegroundServiceStartNotAllowedException in a non-exempt edge
                // case). The alarm is missed rather than crashing, same pattern as
                // SleepTrackingService.
                try {
                    startAlarmForeground()
                } catch (e: Exception) {
                    android.util.Log.e("AlarmService", "Failed to start foreground alarm", e)
                    if (DirectBootAlarmStore.isUserUnlocked(this)) {
                        runCatching { CrashLogStore.writeCrashLog(this, e) }
                    }
                    stopSelf()
                    return START_NOT_STICKY
                }

                val label = intent?.getStringExtra(AlarmReceiver.EXTRA_ALARM_LABEL) ?: "Alarm"
                val vibrationEnabled = intent?.getBooleanExtra(AlarmReceiver.EXTRA_VIBRATION, true) ?: true
                val gradualSeconds = intent?.getIntExtra(AlarmReceiver.EXTRA_GRADUAL_SECONDS, 60) ?: 60
                val captchaType = intent?.getStringExtra(AlarmReceiver.EXTRA_CAPTCHA_TYPE) ?: "NONE"
                val alarmId = intent?.getLongExtra(AlarmReceiver.EXTRA_ALARM_ID, -1L) ?: -1L
                val wakeWindowMinutes = intent?.getIntExtra(
                    AlarmReceiver.EXTRA_WAKE_WINDOW_MINUTES, AlarmReceiver.NO_WAKE_WINDOW
                ) ?: AlarmReceiver.NO_WAKE_WINDOW
                val soundUri = intent?.getStringExtra(AlarmReceiver.EXTRA_SOUND_URI).orEmpty()
                val isSnoozeFire = intent?.getBooleanExtra(AlarmReceiver.EXTRA_IS_SNOOZE, false) ?: false
                val scheduledTriggerMillis = intent?.getLongExtra(
                    AlarmReceiver.EXTRA_SCHEDULED_TRIGGER_MILLIS, -1L
                ) ?: -1L
                val firedAtMillis = System.currentTimeMillis()

                // Tear down any prior ringing episode before starting the new one so overlapping
                // alarms never leak MediaPlayer instances or exclusive AudioFocusRequests (F-06).
                stopAlarm()
                val episode = ++alarmEpisode
                currentAlarmId = alarmId
                currentAlarmSnapshot = null
                currentWakeWindowMinutes = wakeWindowMinutes.takeIf { it > 0 }
                if (alarmId != -1L) {
                    // Any pending snooze for this alarm has now fired (or been superseded by a regular fire).
                    PendingSnoozeStore.remove(this, alarmId)
                    if (DirectBootAlarmStore.isUserUnlocked(this)) {
                        serviceScope.launch(Dispatchers.IO) {
                            val alarm = alarmRepository.get().getAlarm(alarmId)
                            if (alarm != null) {
                                currentAlarmSnapshot = alarm
                                recordEvent(AlarmEventType.FIRED)
                                if (!isSnoozeFire) {
                                    if (alarm.repeatDays.isEmpty()) {
                                        alarmRepository.get().setEnabled(alarmId, false)
                                        DirectBootAlarmStore.remove(this@AlarmService, alarmId)
                                    } else {
                                        // AlarmManager.setAlarmClock() is a one-shot trigger. Re-arm
                                        // strictly after the occurrence that fired so smart-wake early
                                        // fires and early OS delivery never re-arm the same day (F-05).
                                        alarmScheduler.get().scheduleAfterFire(
                                            alarm = alarm,
                                            firedAtMillis = firedAtMillis,
                                            scheduledTriggerMillis = scheduledTriggerMillis
                                        )
                                    }
                                }
                            }
                        }
                    } else if (!isSnoozeFire) {
                        // Direct Boot path: re-arm repeating alarms or remove one-shot from DE mirror.
                        val mirrored = DirectBootAlarmStore.get(this, alarmId)
                        if (mirrored != null) {
                            if (mirrored.repeatDays.isEmpty()) {
                                DirectBootAlarmStore.remove(this, alarmId)
                            } else {
                                AlarmReceiver.scheduleAlarm(
                                    context = this,
                                    alarmId = mirrored.id,
                                    timeInMillis = mirrored.nextTriggerAfterFire(
                                        firedAtMillis = firedAtMillis,
                                        scheduledTriggerMillis = scheduledTriggerMillis
                                    ),
                                    label = mirrored.label,
                                    vibration = mirrored.vibrationEnabled,
                                    gradualSeconds = mirrored.gradualVolumeSeconds,
                                    captchaType = mirrored.captchaType.name,
                                    wakeWindowMinutes = mirrored.wakeWindowMinutes,
                                    soundUri = mirrored.soundUri
                                )
                            }
                        }
                    }
                }

                _currentAlarmLabel.value = label
                _currentCaptchaType.value = captchaType
                _isAlarmFiring.value = true
                _phase.value = AlarmPhase.FIRING
                wakeConfirmJob?.cancel()
                wakeConfirmJob = null
                wakeConfirmAttempts = 0
                lastVibrationEnabled = vibrationEnabled
                lastGradualSeconds = gradualSeconds
                lastSoundUri = soundUri

                startAlarm(vibrationEnabled, gradualSeconds, episode, soundUri)
            }
        }
        return START_NOT_STICKY
    }

    /**
     * Promotes the service to foreground with the mediaPlayback type.
     *
     * Android 14+ (targetSdk 34+) throws MissingForegroundServiceTypeException when the two-arg
     * overload is used while the manifest declares a foreground-service type ("mediaPlayback").
     * mediaPlayback has no runtime-permission requirement, so the type can be passed
     * unconditionally, it exactly matches the manifest declaration. The three-arg overload only
     * exists from API 29 (Q), on API 26-28 the two-arg version is required.
     */
    private fun startAlarmForeground() {
        val notification = createNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        // Foreground at last: the receiver's CPU hold has done its job (#171).
        AlarmReceiver.releaseFireWakeLock()
    }

    private fun startAlarm(
        vibrationEnabled: Boolean,
        gradualSeconds: Int,
        episode: Int = alarmEpisode,
        soundUri: String = ""
    ) {
        startAlarmJob?.cancel()
        startAlarmJob = serviceScope.launch {
            if (episode != alarmEpisode) return@launch
            val profile = if (DirectBootAlarmStore.isUserUnlocked(this@AlarmService)) {
                userProfileRepository.get().getProfile()
            } else {
                null
            }
            if (episode != alarmEpisode) return@launch
            val asdMode = profile?.neurodivergentProfile?.asdMode == true

            // If ASD mode is on, force vibration only, no sound
            val playSound = !asdMode
            var soundStarted = false

            if (playSound) {
                // prepare()/start() block synchronously, run off Dispatchers.Main so a slow or
                // stuck ringtone provider cannot ANR the exact moment the alarm is meant to fire.
                soundStarted = withContext(Dispatchers.IO) {
                    var acquiredFocus: AudioFocusRequest? = null
                    var createdPlayer: MediaPlayer? = null
                    try {
                        val alarmAttributes = AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()

                        // Without audio focus, another media app holding playback can make
                        // the ringtone inaudible while the code believes it is playing (#171).
                        // Denied focus takes the same vibration fallback as a failed start.
                        val focusRequest = AudioFocusRequest.Builder(
                            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
                        )
                            .setAudioAttributes(alarmAttributes)
                            .setOnAudioFocusChangeListener { focusChange -> onAudioFocusChange(focusChange) }
                            .build()
                        val audioManager = getSystemService(AudioManager::class.java)
                        val focusResult = audioManager.requestAudioFocus(focusRequest)
                        if (focusResult != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                            val denied = IllegalStateException("Audio focus denied ($focusResult) at alarm start")
                            android.util.Log.e("AlarmService", denied.message ?: "audio focus denied")
                            if (DirectBootAlarmStore.isUserUnlocked(this@AlarmService)) {
                                runCatching { CrashLogStore.writeCrashLog(this@AlarmService, denied) }
                            }
                            return@withContext false
                        }
                        acquiredFocus = focusRequest

                        val candidates = resolveAlarmSoundCandidates(
                            customSoundUri = soundUri,
                            defaultAlarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                            defaultNotificationUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                        )
                        if (candidates.isEmpty()) {
                            throw IllegalStateException("No alarm sound URI available")
                        }

                        var startedPlayer: MediaPlayer? = null
                        for ((index, candidateUri) in candidates.withIndex()) {
                            var attemptPlayer: MediaPlayer? = null
                            try {
                                attemptPlayer = MediaPlayer().apply {
                                    setAudioAttributes(alarmAttributes)
                                    // Hold the CPU awake while ringing; without a wake mode the
                                    // device can suspend between audio buffers once the screen
                                    // goes dark and playback stalls (#171).
                                    setWakeMode(applicationContext, PowerManager.PARTIAL_WAKE_LOCK)
                                    setDataSource(this@AlarmService, candidateUri)
                                    isLooping = true
                                    setVolume(0f, 0f)
                                    prepare()
                                    start()
                                }
                                startedPlayer = attemptPlayer
                                break
                            } catch (candidateError: Exception) {
                                runCatching {
                                    if (attemptPlayer?.isPlaying == true) attemptPlayer.stop()
                                    attemptPlayer?.release()
                                }
                                if (index < candidates.lastIndex) {
                                    android.util.Log.w(
                                        "AlarmService",
                                        "Custom alarm sound unavailable, falling back to default",
                                        candidateError
                                    )
                                } else {
                                    throw candidateError
                                }
                            }
                        }
                        createdPlayer = startedPlayer
                            ?: throw IllegalStateException("No alarm sound could be prepared")

                        // If a newer episode or dismiss arrived while preparing on IO, release
                        // our local resources immediately so nothing is leaked (F-06).
                        if (episode != alarmEpisode || !_isAlarmFiring.value) {
                            runCatching {
                                if (createdPlayer.isPlaying) createdPlayer.stop()
                                createdPlayer.release()
                            }
                            audioManager.abandonAudioFocusRequest(focusRequest)
                            return@withContext false
                        }

                        audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
                        audioFocusRequest = focusRequest
                        mediaPlayer?.let { prior ->
                            runCatching {
                                if (prior.isPlaying) prior.stop()
                                prior.release()
                            }
                        }
                        mediaPlayer = createdPlayer
                        true
                    } catch (e: Exception) {
                        android.util.Log.e("AlarmService", "Alarm sound failed to start, falling back to vibration", e)
                        if (DirectBootAlarmStore.isUserUnlocked(this@AlarmService)) {
                            runCatching { CrashLogStore.writeCrashLog(this@AlarmService, e) }
                        }
                        runCatching {
                            if (createdPlayer?.isPlaying == true) createdPlayer.stop()
                            createdPlayer?.release()
                        }
                        acquiredFocus?.let {
                            getSystemService(AudioManager::class.java)?.abandonAudioFocusRequest(it)
                        }
                        false
                    }
                }

                if (episode != alarmEpisode || !_isAlarmFiring.value) {
                    stopAlarm()
                    return@launch
                }

                if (soundStarted) {
                    // Gradually increase volume
                    volumeJob?.cancel()
                    volumeJob = launch {
                        val steps = gradualSeconds * 2  // Update every 500ms
                        for (i in 1..steps) {
                            val volume = i.toFloat() / steps
                            mediaPlayer?.setVolume(volume, volume)
                            delay(500)
                        }
                    }
                }
            }

            if (episode != alarmEpisode || !_isAlarmFiring.value) return@launch

            // The code also forces Vibration on when sound failed to start (or was never attempted due
            // to ASD mode). A broken/missing ringtone never leaves the alarm completely silent.
            val finalVibrationEnabled = vibrationEnabled || asdMode || !soundStarted
            if (finalVibrationEnabled) {
                vibrator = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                    val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                    vm.defaultVibrator
                } else {
                    @Suppress("DEPRECATION")
                    getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                }

                val pattern = longArrayOf(0, 500, 500, 500, 500, 500)
                val effect = VibrationEffect.createWaveform(pattern, 0)
                // USAGE_ALARM tagging (API 33+ attribute overload): untagged vibration is
                // treated as ordinary notification vibration and can be dropped by
                // silent/DND policies on some OEM builds, alarm vibration must not be.
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                    val alarmAttributes = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                    vibrator?.vibrate(effect, alarmAttributes)
                } else {
                    vibrator?.vibrate(effect)
                }
            }
            onStartAlarmSettledForTest?.invoke()
        }
    }

    /** WAKE-01: stops the ring and either starts a wake-confirmation countdown or dismisses outright. */
    private suspend fun handleRequestDismiss(episode: Int) {
        if (!DirectBootAlarmStore.isUserUnlocked(this)) {
            if (episode == alarmEpisode) performFullDismiss()
            return
        }
        val enabled = preferencesRepository.get().wakeVerificationEnabled.first()
        // S1: a newer alarm started on this instance while suspended — this
        // dismiss belongs to the previous episode and must not touch it.
        if (episode != alarmEpisode) return
        if (!enabled || wakeConfirmAttempts >= MAX_WAKE_CONFIRM_ATTEMPTS) {
            performFullDismiss()
            return
        }

        // WAKE-01: post-dismiss wake verification always uses the user's configured
        // confirmation timeout (seconds, 5..60), never the smart-wake early window (minutes) (F-32).
        val windowSeconds = resolveWakeVerificationWindowSeconds(
            preferencesRepository.get().wakeVerificationWindowSeconds.first()
        )
        if (episode != alarmEpisode) return
        stopAlarm()
        _phase.value = AlarmPhase.AWAITING_WAKE_CONFIRMATION
        val deadlineMillis = System.currentTimeMillis() + windowSeconds * 1000L
        _wakeConfirmDeadlineMillis.value = deadlineMillis
        scheduleWakeConfirmDeadline(deadlineMillis, episode)

        wakeConfirmJob = serviceScope.launch {
            delay(windowSeconds * 1000L)
            handleWakeConfirmExpired(episode)
        }
    }

    @Synchronized
    private fun handleWakeConfirmExpired(episode: Int) {
        if (episode != alarmEpisode || _phase.value != AlarmPhase.AWAITING_WAKE_CONFIRMATION) return
        wakeConfirmJob?.cancel()
        wakeConfirmJob = null
        cancelWakeConfirmDeadline()
        // WAKE-02: window elapsed without confirmation, re-ring via the CAPTCHA engine,
        // unless the fail-open cap has been hit, in which case dismiss rather than ring forever.
        wakeConfirmAttempts++
        _wakeConfirmDeadlineMillis.value = null
        if (wakeConfirmAttempts >= MAX_WAKE_CONFIRM_ATTEMPTS) {
            // Never acknowledged and the fail-open cap hit: history calls this MISSED.
            performFullDismiss(AlarmEventType.MISSED)
        } else {
            reRing()
        }
    }

    private fun wakeConfirmPendingIntent(episode: Int): android.app.PendingIntent {
        val intent = Intent(this, AlarmService::class.java).apply {
            action = ACTION_WAKE_CONFIRM_EXPIRED
            putExtra(EXTRA_WAKE_CONFIRM_EPISODE, episode)
        }
        return android.app.PendingIntent.getService(
            this,
            WAKE_CONFIRM_REQUEST_CODE,
            intent,
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun scheduleWakeConfirmDeadline(deadlineMillis: Long, episode: Int) {
        val am = getSystemService(android.app.AlarmManager::class.java) ?: return
        val pi = wakeConfirmPendingIntent(episode)
        runCatching {
            val canExact = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                am.canScheduleExactAlarms()
            } else {
                true
            }
            if (canExact) {
                am.setExactAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, deadlineMillis, pi)
            } else {
                am.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, deadlineMillis, pi)
            }
        }
    }

    private fun cancelWakeConfirmDeadline() {
        val am = getSystemService(android.app.AlarmManager::class.java) ?: return
        runCatching { am.cancel(wakeConfirmPendingIntent(alarmEpisode)) }
    }

    private fun handleConfirmAwake() {
        wakeConfirmJob?.cancel()
        wakeConfirmJob = null
        cancelWakeConfirmDeadline()
        _wakeConfirmDeadlineMillis.value = null
        // Both history rows are recorded asynchronously by the dismiss sequence
        // (F-S1): no suspension before the stops below.
        performFullDismiss(alsoRecord = AlarmEventType.CONFIRMED_AWAKE)
    }

    /** Best-effort history write; a DB hiccup must never block stopping the alarm. */
    private suspend fun recordEvent(
        type: AlarmEventType,
        detail: String = "",
        snapshot: dev.vic41148.somn.core.domain.model.Alarm? = currentAlarmSnapshot,
        eventSnoozeCount: Int = snoozeCount
    ) {
        if (!DirectBootAlarmStore.isUserUnlocked(this)) return
        val alarm = snapshot ?: return
        if (alarm.id == -1L) return
        runCatching {
            alarmEventRepository.get().record(
                alarmId = alarm.id,
                type = type,
                label = alarm.label,
                hour = alarm.hour,
                minute = alarm.minute,
                snoozeCount = eventSnoozeCount,
                detail = detail
            )
        }
    }

    private fun reRing() {
        _phase.value = AlarmPhase.FIRING
        _isAlarmFiring.value = true
        startAlarm(lastVibrationEnabled, lastGradualSeconds, soundUri = lastSoundUri)
    }

    private fun performFullDismiss(
        type: AlarmEventType = AlarmEventType.DISMISSED,
        alsoRecord: AlarmEventType? = null
    ) {
        // Capture episode state synchronously: the async record runs after the reset
        // below (and possibly after a next episode started on this instance) (F-S1).
        val capturedSnapshot = currentAlarmSnapshot
        val capturedSnoozeCount = snoozeCount
        if (currentAlarmId != -1L) {
            AlarmReceiver.cancelSnooze(this, currentAlarmId)
        }
        wakeConfirmJob?.cancel()
        wakeConfirmJob = null
        cancelWakeConfirmDeadline()
        snoozeCount = 0
        _canSnooze.value = true
        _phase.value = AlarmPhase.DISMISSED
        _wakeConfirmDeadlineMillis.value = null
        // Stops first, no suspension before them: suspending here risks a stale
        // stopSelf() killing the next alarm's episode on this service instance.
        // The backup is enqueued as WorkManager work, and the history record is
        // handed to eventRecordScope, which outlives this service (onDestroy
        // cancels serviceScope, which would drop a record launched just before
        // stopSelf()).
        val unlocked = DirectBootAlarmStore.isUserUnlocked(this)
        AlarmDismissSequence.run(
            stopAlarm = { stopAlarm() },
            stopForeground = { stopForeground(STOP_FOREGROUND_REMOVE) },
            enqueueDismissBackup = {
                if (unlocked) backupRepository.get().enqueueDismissBackup()
            },
            recordEventAsync = {
                if (unlocked) {
                    eventRecordScope.launch {
                        alsoRecord?.let {
                            recordEvent(
                                it,
                                snapshot = capturedSnapshot,
                                eventSnoozeCount = capturedSnoozeCount
                            )
                        }
                        recordEvent(
                            type,
                            snapshot = capturedSnapshot,
                            eventSnoozeCount = capturedSnoozeCount
                        )
                    }
                }
            },
            stopSelf = { stopSelf() }
        )
    }

    private fun onAudioFocusChange(focusChange: Int) {
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> runCatching { mediaPlayer?.pause() }
            AudioManager.AUDIOFOCUS_GAIN -> runCatching { mediaPlayer?.start() }
        }
    }

    private fun stopAlarm() {
        startAlarmJob?.cancel()
        startAlarmJob = null
        volumeJob?.cancel()
        volumeJob = null
        mediaPlayer?.let { player ->
            runCatching {
                if (player.isPlaying) player.stop()
                player.release()
            }
        }
        mediaPlayer = null
        audioFocusRequest?.let {
            getSystemService(AudioManager::class.java)?.abandonAudioFocusRequest(it)
        }
        audioFocusRequest = null

        vibrator?.cancel()
        vibrator = null

        _isAlarmFiring.value = false
        _currentAlarmLabel.value = ""
    }

    private fun createNotificationChannel() {
        val localized = runCatching { withAppLocale() }.getOrDefault(this)
        val channel = NotificationChannel(
            CHANNEL_ID,
            localized.getString(dev.vic41148.somn.feature.alarm.R.string.alarm),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = localized.getString(dev.vic41148.somn.feature.alarm.R.string.alarm_notifications)
            setBypassDnd(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(channel)
    }

    private fun createNotification(): Notification {
        val localized = runCatching { withAppLocale() }.getOrDefault(this)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(localized.getString(dev.vic41148.somn.feature.alarm.R.string.alarm))
            .setContentText(localized.getString(dev.vic41148.somn.feature.alarm.R.string.time_to_wake))
            .setSmallIcon(dev.vic41148.somn.core.ui.R.drawable.ic_somn_notification)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setOngoing(true)
            .setFullScreenIntent(
                android.app.PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, dev.vic41148.somn.feature.alarm.ui.AlarmActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    },
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
                ),
                true
            )
            .setContentIntent(
                android.app.PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, dev.vic41148.somn.feature.alarm.ui.AlarmActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    },
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopAlarm()
        cancelWakeConfirmDeadline()
        AlarmReceiver.releaseFireWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }
}

/**
 * Builds ordered, deduplicated playback URI candidates: custom sound first (when non-blank
 * and parseable), then default alarm URI, then default notification URI.
 */
internal fun resolveAlarmSoundCandidates(
    customSoundUri: String?,
    defaultAlarmUri: android.net.Uri?,
    defaultNotificationUri: android.net.Uri?
): List<android.net.Uri> {
    val candidates = LinkedHashSet<android.net.Uri>()
    customSoundUri?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
        runCatching { android.net.Uri.parse(raw) }.getOrNull()?.let { candidates.add(it) }
    }
    defaultAlarmUri?.let { candidates.add(it) }
    defaultNotificationUri?.let { candidates.add(it) }
    return candidates.toList()
}

/**
 * Computes the post-dismiss wake verification countdown (in seconds).
 * Always reflects [preferenceSeconds] rather than an alarm's pre-alarm smart-wake window.
 */
internal fun resolveWakeVerificationWindowSeconds(preferenceSeconds: Int): Int =
    preferenceSeconds.coerceAtLeast(5)

/**
 * Dismiss stop sequence (F-S1): the alarm stops, the service leaves the foreground,
 * and the backup is enqueued — all with no suspension — and only then is the history
 * record handed to an outliving scope, followed by stopSelf(). Recording first (the
 * old behaviour) let a second alarm starting during the write be stopped by this
 * dismiss path when it resumed on the same service instance.
 */
internal object AlarmDismissSequence {
    fun run(
        stopAlarm: () -> Unit,
        stopForeground: () -> Unit,
        enqueueDismissBackup: () -> Unit,
        recordEventAsync: () -> Unit,
        stopSelf: () -> Unit
    ) {
        stopAlarm()
        stopForeground()
        enqueueDismissBackup()
        recordEventAsync()
        stopSelf()
    }
}
