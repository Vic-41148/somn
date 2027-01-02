package dev.vic41148.somn.core.audio.sensor

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Collects accelerometer data at ~10Hz and produces epoch summaries
 * every 30 seconds using wall-clock time.
 *
 * Enhanced with phone-lifted detection: detects significant Z-axis
 * orientation changes that indicate the user picked up their phone,
 * which can auto-pause tracking or mark awake events.
 */
class AccelerometerCollector(context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private val epochChannel = Channel<EpochData>(Channel.BUFFERED)
    val epochFlow: Flow<EpochData> = epochChannel.receiveAsFlow()

    // Accumulator for current epoch
    private val samples = mutableListOf<Float>()
    private var epochStartTime = 0L
    private val gravityBaseline = GravityBaseline()
    private val vectorMovementTracker = VectorMovementTracker()
    private val gapDiagnostics = SensorGapDiagnosticsTracker()
    private var lastPowerPollWallMs = 0L
    private var cachedScreenOff = false
    private var cachedDoze = false

    // 3.2: DND notification buzzes read as sustained small magnitude jitter,
    // decoupled from the gross-motion/lift events above. Confirmed bursts are
    // reported as lift events so the tracking service can drop the audio they
    // contaminate; they never insert epochs (handled by the service side).
    private val vibrationBurstDetector = VibrationBurstDetector()

    // Phone-lifted detection state
    private var lastZ = 0f
    private var awaitingFirstSample = true
    private var liftDetected = false
    private val liftEventChannel = Channel<LiftEvent>(Channel.BUFFERED)
    val liftEvents: Flow<LiftEvent> = liftEventChannel.receiveAsFlow()

    // 3.9: raw per-sample deviation for the foreground sensor-test trace. The epoch
    // flow stays the tracking source of truth; this is an advisory tap only.
    private val magnitudeChannel = Channel<Float>(Channel.BUFFERED)
    val magnitudeFlow: Flow<Float> = magnitudeChannel.receiveAsFlow()

    // registerListener() with no Handler dispatches onSensorChanged on the calling thread's
    // Looper - for a foreground service that is the main thread, so a whole night of 10Hz
    // accelerometer callbacks would otherwise contend with the UI thread whenever the app is
    // in the foreground. A dedicated background thread keeps sensor processing off it.
    private var handlerThread: HandlerThread? = null

    companion object {
        private const val EPOCH_DURATION_MS = 30_000L  // 30-second epoch window (wall-clock)
        private const val SENSOR_DELAY_US = 100_000    // 100ms = 10Hz sampling rate
        private const val GRAVITY = 9.81f
        private const val LIFT_Z_THRESHOLD = 4.0f          // Z-axis change indicating pickup
        private const val SIGNIFICANT_MOTION_THRESHOLD = 1.5f  // Large movement = likely awake
    }

    fun start() {
        samples.clear()
        gravityBaseline.reset()
        vectorMovementTracker.reset()
        vibrationBurstDetector.reset()
        gapDiagnostics.reset()
        lastPowerPollWallMs = 0L
        epochStartTime = System.currentTimeMillis()
        // First sample establishes lastZ: assuming flat (z=+9.81) false-triggers a lift
        // when tracking starts with the phone upright in hand (z≈0), which inserts an
        // AWAKE epoch and can fire smart wake immediately inside the window.
        awaitingFirstSample = true
        liftDetected = false

        val thread = HandlerThread("AccelerometerCollector").apply { start() }
        handlerThread = thread

        accelerometer?.let {
            sensorManager.registerListener(
                this,
                it,
                SENSOR_DELAY_US,  // Explicit 10Hz (100ms between samples)
                100_000,  // 100ms max reporting latency for battery
                Handler(thread.looper)
            )
        }
    }

    fun stop() {
        sensorManager.unregisterListener(this)
        samples.clear()
        vectorMovementTracker.reset()
        handlerThread?.quitSafely()
        handlerThread = null
    }

    fun consumeGapDiagnosticsSnapshot(): SensorGapDiagnosticsSnapshot =
        gapDiagnostics.snapshotAndReset()

    override fun onSensorChanged(event: SensorEvent?) {
        if (event?.sensor?.type != Sensor.TYPE_ACCELEROMETER) return

        val nowWallMs = System.currentTimeMillis()
        if (nowWallMs - lastPowerPollWallMs >= 1_000L) {
            lastPowerPollWallMs = nowWallMs
            cachedScreenOff = powerManager?.let { !it.isInteractive } ?: false
            cachedDoze = powerManager?.isDeviceIdleMode ?: false
        }
        gapDiagnostics.record(
            sensorTimestampNs = event.timestamp,
            wallMillis = nowWallMs,
            isScreenOff = cachedScreenOff,
            isDoze = cachedDoze
        )

        val x = event.values[0]
        val y = event.values[1]
        val z = event.values[2]

        // Deviation from this device's resting magnitude baseline (GravityBaseline):
        // a fixed 9.81 reference misclassifies every epoch AWAKE on sensors whose rest
        // magnitude sits further than the 0.15 awake threshold from nominal.
        val magnitude = sqrt(x * x + y * y + z * z)
        val absMagnitude = gravityBaseline.sample(magnitude, event.timestamp)
        vectorMovementTracker.sample(x, y, z, event.timestamp)
        samples.add(absMagnitude)
        magnitudeChannel.trySend(absMagnitude)

        // Phone-lifted detection: significant Z-axis change from resting position
        val zDelta = abs(z - lastZ)
        if (awaitingFirstSample) {
            lastZ = z
            awaitingFirstSample = false
        } else if (zDelta > LIFT_Z_THRESHOLD && !liftDetected) {
            liftDetected = true
            liftEventChannel.trySend(
                LiftEvent(
                    timestampMillis = System.currentTimeMillis(),
                    type = LiftEventType.PHONE_LIFTED,
                    movementMagnitude = absMagnitude
                )
            )
        } else if (zDelta < 1.0f && liftDetected) {
            // Phone put back down
            liftDetected = false
            liftEventChannel.trySend(
                LiftEvent(
                    timestampMillis = System.currentTimeMillis(),
                    type = LiftEventType.PHONE_PLACED_DOWN
                )
            )
        }
        lastZ = z

        // Significant motion detection (possible awake event)
        if (absMagnitude > SIGNIFICANT_MOTION_THRESHOLD) {
            liftEventChannel.trySend(
                LiftEvent(
                    timestampMillis = System.currentTimeMillis(),
                    type = LiftEventType.SIGNIFICANT_MOTION,
                    movementMagnitude = absMagnitude
                )
            )
        }

        // Vibration-burst detection (3.2): sustained sub-threshold jitter from a
        // notification buzz. Reported on the same channel with its own type so
        // the service can spike-mark the audio window without touching epochs.
        vibrationBurstDetector.onSample(absMagnitude, System.currentTimeMillis())?.let { burstStartMs ->
            liftEventChannel.trySend(
                LiftEvent(
                    timestampMillis = burstStartMs,
                    type = LiftEventType.VIBRATION_BURST
                )
            )
        }

        // Time-based epoch window: process after 30 seconds of real time
        val elapsed = System.currentTimeMillis() - epochStartTime
        if (elapsed >= EPOCH_DURATION_MS && samples.isNotEmpty()) {
            processEpoch()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // No-op
    }

    private fun processEpoch() {
        if (samples.isEmpty()) return

        val magnitudeList = samples.toList()
        val mean = magnitudeList.average().toFloat()
        val variance = magnitudeList.map { (it - mean) * (it - mean) }
            .average().toFloat()
        val stdDev = sqrt(variance.toDouble()).toFloat()

        val vectorFeatures = vectorMovementTracker.consumeEpochFeatures()
        val epoch = EpochData(
            timestampMillis = epochStartTime,
            movementMagnitude = mean,
            movementVariability = stdDev,
            vecRms = vectorFeatures?.vecRms,
            deltaThetaMaxDeg = vectorFeatures?.deltaThetaMaxDeg,
            featureVersion = vectorFeatures?.featureVersion
        )

        epochChannel.trySend(epoch)

        samples.clear()
        // F-9: advance on the fixed 30s grid instead of resetting to "now", so
        // processing delay cannot drift the cadence into 44-51s gaps.
        val nowMs = System.currentTimeMillis()
        val steps = ((nowMs - epochStartTime) / EPOCH_DURATION_MS).coerceAtLeast(1)
        epochStartTime += steps * EPOCH_DURATION_MS
    }

    data class EpochData(
        val timestampMillis: Long,
        val movementMagnitude: Float,
        val movementVariability: Float,
        val vecRms: Float? = null,
        val deltaThetaMaxDeg: Float? = null,
        val featureVersion: Int? = null
    )

    data class LiftEvent(
        val timestampMillis: Long,
        val type: LiftEventType,
        /** Baseline-relative deviation of the triggering sample (m/s^2); 0 for non-spike events. */
        val movementMagnitude: Float = 0f
    )

    enum class LiftEventType {
        PHONE_LIFTED,
        PHONE_PLACED_DOWN,
        SIGNIFICANT_MOTION,

        /** Sustained vibration-motor jitter (DND buzz), see VibrationBurstDetector. */
        VIBRATION_BURST
    }
}
