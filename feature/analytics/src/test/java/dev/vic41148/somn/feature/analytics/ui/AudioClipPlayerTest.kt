package dev.vic41148.somn.feature.analytics.ui

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.domain.model.AudioEvent
import dev.vic41148.somn.core.domain.model.AudioEventType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class AudioClipPlayerTest {

    private lateinit var context: Context
    private lateinit var scope: CoroutineScope
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
        tempDir = File(context.cacheDir, "player_test_${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        scope.cancel()
        tempDir.deleteRecursively()
    }

    private fun drain() {
        repeat(6) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            java.util.concurrent.locks.LockSupport.parkNanos(5_000_000L)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun switchingClipsMidDecryptCancelsPreviousJobAndCleansUpTempFile() {
        val started1 = CountDownLatch(1)
        val release1 = CountDownLatch(1)
        val finished1 = CountDownLatch(1)
        val clip1Temp = File(tempDir, "play_1.wav").apply { writeBytes(byteArrayOf(0)) }
        val clip2Missing = File(tempDir, "missing_2.wav")

        val player = AudioClipPlayer(scope) { path ->
            if (path == "clip1") {
                started1.countDown()
                release1.await(5, TimeUnit.SECONDS)
                finished1.countDown()
                clip1Temp
            } else {
                clip2Missing
            }
        }

        val event1 = AudioEvent(id = 1L, sessionId = 1L, timestampMillis = 100L, durationSeconds = 2, type = AudioEventType.TALK, intensityDecibels = 50, clipPath = "clip1")
        val event2 = AudioEvent(id = 2L, sessionId = 1L, timestampMillis = 200L, durationSeconds = 2, type = AudioEventType.SNORE, intensityDecibels = 55, clipPath = "clip2")

        player.play(event1)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertThat(started1.await(5, TimeUnit.SECONDS)).isTrue()

        // Immediately switch to clip2 while clip1 decrypt is blocked on IO.
        player.play(event2)
        drain()
        release1.countDown()
        assertThat(finished1.await(5, TimeUnit.SECONDS)).isTrue()
        drain()

        // Clip1 must not hijack state after clip2 took over, and clip1's temp copy is cleaned up.
        val currentState = player.state
        assertThat(currentState).isInstanceOf(ClipPlayback.Failed::class.java)
        assertThat((currentState as ClipPlayback.Failed).eventId).isEqualTo(2L)
        assertThat(clip1Temp.exists()).isFalse()
        player.release()
    }

    /** Minimal valid PCM16 mono WAV (0.5 s of silence at 8 kHz) for the shadow MediaPlayer. */
    private fun writeWav(file: File) {
        val sampleRate = 8000
        val dataBytes = sampleRate // 0.5 s * 2 bytes per sample
        val header = ByteArray(44)
        fun put32(offset: Int, value: Int) {
            header[offset] = (value and 0xFF).toByte()
            header[offset + 1] = ((value shr 8) and 0xFF).toByte()
            header[offset + 2] = ((value shr 16) and 0xFF).toByte()
            header[offset + 3] = ((value shr 24) and 0xFF).toByte()
        }
        fun put16(offset: Int, value: Int) {
            header[offset] = (value and 0xFF).toByte()
            header[offset + 1] = ((value shr 8) and 0xFF).toByte()
        }
        "RIFF".toByteArray().copyInto(header, 0)
        put32(4, 36 + dataBytes)
        "WAVE".toByteArray().copyInto(header, 8)
        "fmt ".toByteArray().copyInto(header, 12)
        put32(16, 16)
        put16(20, 1) // PCM
        put16(22, 1) // mono
        put32(24, sampleRate)
        put32(28, sampleRate * 2) // byte rate
        put16(32, 2) // block align
        put16(34, 16) // bits per sample
        "data".toByteArray().copyInto(header, 36)
        put32(40, dataBytes)
        file.writeBytes(header + ByteArray(dataBytes))
    }

    @Test
    fun prepareSuccessTransitionsLoadingToActive() {
        // Regression: the load coroutine completes as soon as prepareAsync() returns,
        // so an `isActive` guard inside OnPrepared dropped every prepared callback and
        // playback stuck on Loading forever. The prepared path must reach Active.
        val clip = File(tempDir, "play_ok.wav").also { writeWav(it) }
        org.robolectric.shadows.ShadowMediaPlayer.addMediaInfo(
            org.robolectric.shadows.util.DataSource.toDataSource(clip.absolutePath),
            org.robolectric.shadows.ShadowMediaPlayer.MediaInfo(500, 0)
        )
        val player = AudioClipPlayer(scope) { clip }
        val event = AudioEvent(id = 7L, sessionId = 1L, timestampMillis = 100L, durationSeconds = 1, type = AudioEventType.SNORE, intensityDecibels = 50, clipPath = "clip7")

        player.queue = listOf(event)
        player.play(event)

        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        var active = false
        while (System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val current = player.state
            if (current is ClipPlayback.Active && current.eventId == 7L) {
                active = true
                break
            }
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L)
        }
        assertThat(player.state).isInstanceOf(ClipPlayback.Active::class.java)
        val activeState = player.state as ClipPlayback.Active
        assertThat(activeState.paused).isFalse()
        player.release()
    }

    @Test
    fun completionStopsAtTappedClipByDefault() {
        // F-10: a 1s clip must not jump to queue[currentIndex + 1] while the
        // user is reaching for Pause. Next/Prev remain explicit controls.
        assertThat(clipCompletionAction(autoAdvance = false, hasNext = true))
            .isEqualTo(ClipCompletionAction.STOP)
        assertThat(clipCompletionAction(autoAdvance = false, hasNext = false))
            .isEqualTo(ClipCompletionAction.STOP)
        assertThat(clipCompletionAction(autoAdvance = true, hasNext = true))
            .isEqualTo(ClipCompletionAction.ADVANCE)
        assertThat(clipCompletionAction(autoAdvance = true, hasNext = false))
            .isEqualTo(ClipCompletionAction.STOP)
    }

    @Test
    fun recordingsPageExpandsToIncludeSelectionBeyondFirstPage() {
        val events = (1L..120L).map { id ->
            AudioEvent(
                id = id, sessionId = 1L, timestampMillis = id * 1000L, durationSeconds = 1,
                type = AudioEventType.COUGH, intensityDecibels = 60, clipPath = "clip$id"
            )
        }
        // Selection inside the composed page: no change.
        assertThat(recordingsVisibleCountForSelection(50, events, 10L)).isEqualTo(50)
        // Selection past the page (e.g. tapped on the timeline): page grows to it.
        assertThat(recordingsVisibleCountForSelection(50, events, 87L)).isEqualTo(87)
        // No selection / unknown id: no change.
        assertThat(recordingsVisibleCountForSelection(50, events, null)).isEqualTo(50)
        assertThat(recordingsVisibleCountForSelection(50, events, 999L)).isEqualTo(50)
    }

    @Test
    fun releaseMidDecryptCancelsLoadAndCleansUpTempFile() {
        val started = CountDownLatch(1)
        val releaseGate = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val clipTemp = File(tempDir, "play_release.wav").apply { writeBytes(byteArrayOf(0)) }
        val player = AudioClipPlayer(scope) {
            started.countDown()
            releaseGate.await(5, TimeUnit.SECONDS)
            finished.countDown()
            clipTemp
        }
        val event = AudioEvent(id = 9L, sessionId = 1L, timestampMillis = 100L, durationSeconds = 2, type = AudioEventType.COUGH, intensityDecibels = 60, clipPath = "clip9")

        player.play(event)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue()

        player.release()
        releaseGate.countDown()
        assertThat(finished.await(5, TimeUnit.SECONDS)).isTrue()
        drain()

        assertThat(player.state).isNotInstanceOf(ClipPlayback.Active::class.java)
        assertThat(clipTemp.exists()).isFalse()
    }

    @Test
    fun completionKeepsClipDockedPausedForReplayUntilStopped() {
        val clipTemp = File(tempDir, "play_complete.wav").also { writeWav(it) }
        org.robolectric.shadows.ShadowMediaPlayer.addMediaInfo(
            org.robolectric.shadows.util.DataSource.toDataSource(clipTemp.absolutePath),
            org.robolectric.shadows.ShadowMediaPlayer.MediaInfo(500, 0)
        )
        val player = AudioClipPlayer(scope) { clipTemp }
        val event = AudioEvent(
            id = 11L, sessionId = 1L, timestampMillis = 100L, durationSeconds = 1,
            type = AudioEventType.SNORE, intensityDecibels = 50, clipPath = "clip11"
        )
        player.queue = listOf(event)
        player.play(event)

        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (player.state is ClipPlayback.Active) break
            java.util.concurrent.locks.LockSupport.parkNanos(20_000_000L)
        }
        assertThat(player.state).isInstanceOf(ClipPlayback.Active::class.java)

        val mediaPlayer = player.javaClass.getDeclaredField("mediaPlayer").apply { isAccessible = true }
            .get(player) as android.media.MediaPlayer
        val shadowPlayer = Shadows.shadowOf(mediaPlayer)
        shadowPlayer.onCompletionListener?.onCompletion(mediaPlayer)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val afterComplete = player.state as ClipPlayback.Active
        assertThat(afterComplete.eventId).isEqualTo(11L)
        assertThat(afterComplete.paused).isTrue()
        assertThat(afterComplete.positionMs).isEqualTo(0)
        assertThat(clipTemp.exists()).isTrue()

        player.stop()
        assertThat(player.state).isEqualTo(ClipPlayback.Idle)
        assertThat(clipTemp.exists()).isFalse()
        player.release()
    }

    @Test
    fun seekToPreventsRefreshSnapBackUntilSeekCompletesAndClampsPosition() {
        val clip = File(tempDir, "play_seek.wav").also { writeWav(it) }
        org.robolectric.shadows.ShadowMediaPlayer.addMediaInfo(
            org.robolectric.shadows.util.DataSource.toDataSource(clip.absolutePath),
            org.robolectric.shadows.ShadowMediaPlayer.MediaInfo(1000, 0)
        )
        val player = AudioClipPlayer(scope) { clip }
        val event = AudioEvent(
            id = 12L, sessionId = 1L, timestampMillis = 100L, durationSeconds = 1,
            type = AudioEventType.COUGH, intensityDecibels = 55, clipPath = "clip12"
        )
        player.queue = listOf(event)
        player.play(event)

        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (player.state is ClipPlayback.Active) break
            java.util.concurrent.locks.LockSupport.parkNanos(20_000_000L)
        }
        val mediaPlayer = player.javaClass.getDeclaredField("mediaPlayer").apply { isAccessible = true }
            .get(player) as android.media.MediaPlayer
        val shadowPlayer = Shadows.shadowOf(mediaPlayer)
        // Simulate stale pre-seek currentPosition before the async seek finishes.
        val seekListenerField = player.javaClass.getDeclaredField("seeking").apply { isAccessible = true }
        player.seekTo(750)
        assertThat((player.state as ClipPlayback.Active).positionMs).isEqualTo(750)
        // Force seeking=true in case Robolectric shadow completes seekTo synchronously.
        seekListenerField.setBoolean(player, true)
        shadowPlayer.setCurrentPosition(100)
        player.refresh()
        assertThat((player.state as ClipPlayback.Active).positionMs).isEqualTo(750)

        // Once seek completes, refresh resumes and clamps overshoot to durationMs.
        seekListenerField.setBoolean(player, false)
        shadowPlayer.setCurrentPosition(1500)
        player.refresh()
        assertThat((player.state as ClipPlayback.Active).positionMs).isEqualTo(1000)
        player.release()
    }

    @Test
    fun cycleSpeedWhilePausedDoesNotStartPlayback() {
        val clip = File(tempDir, "play_speed_paused.wav").also { writeWav(it) }
        org.robolectric.shadows.ShadowMediaPlayer.addMediaInfo(
            org.robolectric.shadows.util.DataSource.toDataSource(clip.absolutePath),
            org.robolectric.shadows.ShadowMediaPlayer.MediaInfo(1000, 0)
        )
        val player = AudioClipPlayer(scope) { clip }
        val event = AudioEvent(
            id = 13L, sessionId = 1L, timestampMillis = 100L, durationSeconds = 1,
            type = AudioEventType.TALK, intensityDecibels = 55, clipPath = "clip13"
        )
        player.queue = listOf(event)
        player.play(event)

        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (player.state is ClipPlayback.Active) break
            java.util.concurrent.locks.LockSupport.parkNanos(20_000_000L)
        }
        val mediaPlayer = player.javaClass.getDeclaredField("mediaPlayer").apply { isAccessible = true }
            .get(player) as android.media.MediaPlayer

        player.pause()
        assertThat((player.state as ClipPlayback.Active).paused).isTrue()
        assertThat(mediaPlayer.isPlaying).isFalse()

        player.cycleSpeed()
        val afterSpeed = player.state as ClipPlayback.Active
        assertThat(afterSpeed.speed).isEqualTo(1.25f)
        assertThat(afterSpeed.paused).isTrue()
        assertThat(mediaPlayer.isPlaying).isFalse()

        player.toggle(event)
        val resumed = player.state as ClipPlayback.Active
        assertThat(resumed.paused).isFalse()
        assertThat(resumed.speed).isEqualTo(1.25f)
        player.release()
    }

    @Test
    fun pauseIsSafeNoOpWhenIdleAndPausesActivePlayback() {
        val clip = File(tempDir, "play_pause.wav").also { writeWav(it) }
        org.robolectric.shadows.ShadowMediaPlayer.addMediaInfo(
            org.robolectric.shadows.util.DataSource.toDataSource(clip.absolutePath),
            org.robolectric.shadows.ShadowMediaPlayer.MediaInfo(1000, 0)
        )
        val player = AudioClipPlayer(scope) { clip }
        player.pause()
        assertThat(player.state).isEqualTo(ClipPlayback.Idle)

        val event = AudioEvent(
            id = 14L, sessionId = 1L, timestampMillis = 100L, durationSeconds = 1,
            type = AudioEventType.SNORE, intensityDecibels = 50, clipPath = "clip14"
        )
        player.queue = listOf(event)
        player.play(event)

        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (player.state is ClipPlayback.Active) break
            java.util.concurrent.locks.LockSupport.parkNanos(20_000_000L)
        }
        val mediaPlayer = player.javaClass.getDeclaredField("mediaPlayer").apply { isAccessible = true }
            .get(player) as android.media.MediaPlayer
        Shadows.shadowOf(mediaPlayer).setCurrentPosition(420)

        player.pause()
        val paused = player.state as ClipPlayback.Active
        assertThat(paused.paused).isTrue()
        assertThat(paused.positionMs).isEqualTo(420)
        assertThat(mediaPlayer.isPlaying).isFalse()

        // Repeating pause while already paused keeps position intact.
        player.pause()
        assertThat((player.state as ClipPlayback.Active).positionMs).isEqualTo(420)
        player.release()
    }

    @Test
    fun audioFocusRequestedOnPlayAndAbandonedOnPauseAndStop() {
        val clip = File(tempDir, "play_focus.wav").also { writeWav(it) }
        org.robolectric.shadows.ShadowMediaPlayer.addMediaInfo(
            org.robolectric.shadows.util.DataSource.toDataSource(clip.absolutePath),
            org.robolectric.shadows.ShadowMediaPlayer.MediaInfo(1000, 0)
        )
        val audioManager = context.getSystemService(android.media.AudioManager::class.java)!!
        val shadowAm = Shadows.shadowOf(audioManager)
        val player = AudioClipPlayer(scope, audioManager) { clip }
        val event = AudioEvent(
            id = 15L, sessionId = 1L, timestampMillis = 100L, durationSeconds = 1,
            type = AudioEventType.COUGH, intensityDecibels = 55, clipPath = "clip15"
        )
        player.queue = listOf(event)
        player.play(event)

        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (player.state is ClipPlayback.Active) break
            java.util.concurrent.locks.LockSupport.parkNanos(20_000_000L)
        }
        assertThat(shadowAm.lastAudioFocusRequest).isNotNull()
        assertThat(shadowAm.lastAbandonedAudioFocusRequest).isNull()

        player.pause()
        assertThat(shadowAm.lastAbandonedAudioFocusRequest).isNotNull()

        player.stop()
        assertThat(player.state).isEqualTo(ClipPlayback.Idle)
        player.release()
    }

    @Test
    fun nowPlayingSwipeDownDismissThresholds() {
        val threshold = 200f
        assertThat(shouldDismissNowPlayingDrag(offsetPx = 0f, velocityPxPerSec = 0f, thresholdPx = threshold)).isFalse()
        assertThat(shouldDismissNowPlayingDrag(offsetPx = 120f, velocityPxPerSec = 300f, thresholdPx = threshold)).isFalse()
        assertThat(shouldDismissNowPlayingDrag(offsetPx = 200f, velocityPxPerSec = 0f, thresholdPx = threshold)).isTrue()
        assertThat(shouldDismissNowPlayingDrag(offsetPx = 40f, velocityPxPerSec = 900f, thresholdPx = threshold)).isTrue()
        assertThat(shouldDismissNowPlayingDrag(offsetPx = 0f, velocityPxPerSec = 1200f, thresholdPx = threshold)).isFalse()
    }
}
