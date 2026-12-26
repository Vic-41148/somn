package dev.vic41148.somn.feature.alarm.captcha.tasks

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/**
 * Regression tests for F-09: real oscillatory shaking crosses ~1g twice per cycle and must
 * smoothly reach 100% instead of resetting to 0% on every direction reversal.
 */
class ShakeProgressTrackerTest {

    @Test
    fun oscillatoryBackAndForthShake_reachesCompletionInThreeSeconds() {
        val tracker = ShakeProgressTracker()
        val sampleIntervalMs = 20L // 50 Hz
        val frequencyHz = 3.0
        val peakG = 3.2
        var now = 1_000L
        var maxProgress = 0f

        repeat(160) { i -> // 3.2 seconds
            val tSec = (i * sampleIntervalMs) / 1000.0
            val x = (peakG * ShakeProgressTracker.GRAVITY_MPS2 * sin(2.0 * PI * frequencyHz * tSec)).toFloat()
            val z = ShakeProgressTracker.GRAVITY_MPS2
            maxProgress = maxOf(maxProgress, tracker.onSample(x, 0f, z, now))
            now += sampleIntervalMs
        }

        assertThat(maxProgress).isEqualTo(1.0f)
        assertThat(tracker.progress).isEqualTo(1.0f)
    }

    @Test
    fun stationaryPhone_neverAccumulatesProgress() {
        val tracker = ShakeProgressTracker()
        var now = 1_000L
        repeat(200) {
            val p = tracker.onSample(0f, 0f, ShakeProgressTracker.GRAVITY_MPS2, now)
            assertThat(p).isEqualTo(0f)
            now += 20L
        }
    }

    @Test
    fun stoppingMidShake_decaysProgressBackToZero() {
        val tracker = ShakeProgressTracker()
        var now = 1_000L
        // Shake briefly for 1 second
        repeat(50) { i ->
            val x = if (i % 4 == 0) 3.0f * ShakeProgressTracker.GRAVITY_MPS2 else 0f
            tracker.onSample(x, 0f, ShakeProgressTracker.GRAVITY_MPS2, now)
            now += 20L
        }
        assertThat(tracker.progress).isGreaterThan(0.25f)
        assertThat(tracker.progress).isLessThan(1.0f)

        // Hold completely still for 5 seconds
        repeat(250) {
            tracker.onSample(0f, 0f, ShakeProgressTracker.GRAVITY_MPS2, now)
            now += 20L
        }
        assertThat(tracker.progress).isEqualTo(0f)
    }
}
