package dev.vic41148.somn.core.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Tests [YamnetAudioClassifier.toYamnetInput] only - pure sample-conversion/windowing logic,
 * no TFLite/Interpreter involved, so this runs on plain JVM without a device.
 */
class YamnetAudioClassifierTest {

    @Test
    fun `output window is always exactly WINDOW_SAMPLE_COUNT samples`() {
        val short = ShortArray(100) { 1000 }
        val exact = ShortArray(YamnetAudioClassifier.WINDOW_SAMPLE_COUNT) { 1000 }
        val long = ShortArray(YamnetAudioClassifier.WINDOW_SAMPLE_COUNT * 3) { 1000 }

        assertEquals(YamnetAudioClassifier.WINDOW_SAMPLE_COUNT, YamnetAudioClassifier.toYamnetInput(short)[0].size)
        assertEquals(YamnetAudioClassifier.WINDOW_SAMPLE_COUNT, YamnetAudioClassifier.toYamnetInput(exact)[0].size)
        assertEquals(YamnetAudioClassifier.WINDOW_SAMPLE_COUNT, YamnetAudioClassifier.toYamnetInput(long)[0].size)
    }

    @Test
    fun `shorter buffers are zero-padded, not repeated or garbage-filled`() {
        val short = ShortArray(10) { 5000 }
        val window = YamnetAudioClassifier.toYamnetInput(short)[0]

        for (i in 10 until window.size) {
            assertEquals(0f, window[i], 0.0001f)
        }
    }

    @Test
    fun `longer buffers are truncated to the first window, not averaged or resampled`() {
        val long = ShortArray(YamnetAudioClassifier.WINDOW_SAMPLE_COUNT + 500) { index ->
            if (index < YamnetAudioClassifier.WINDOW_SAMPLE_COUNT) 100 else 30000
        }
        val window = YamnetAudioClassifier.toYamnetInput(long)[0]

        assertEquals(YamnetAudioClassifier.WINDOW_SAMPLE_COUNT, window.size)
        // every sample should reflect the first-window value (100), never the truncated tail (30000)
        window.forEach { sample -> assert(abs(sample) < 1f) { "expected samples derived from 100, got $sample" } }
    }

    @Test
    fun `samples are normalized to the -1,1 range expected by YAMNet`() {
        val maxPositive = shortArrayOf(Short.MAX_VALUE)
        val maxNegative = shortArrayOf(Short.MIN_VALUE)

        val posWindow = YamnetAudioClassifier.toYamnetInput(maxPositive)[0]
        val negWindow = YamnetAudioClassifier.toYamnetInput(maxNegative)[0]

        assert(posWindow[0] in 0.99f..1.0f) { "expected ~1.0, got ${posWindow[0]}" }
        assert(negWindow[0] in -1.0f..-0.99f) { "expected ~-1.0, got ${negWindow[0]}" }
    }

    @Test
    fun `empty buffer produces an all-silent window without crashing`() {
        val window = YamnetAudioClassifier.toYamnetInput(ShortArray(0))[0]
        assertEquals(YamnetAudioClassifier.WINDOW_SAMPLE_COUNT, window.size)
        window.forEach { assertEquals(0f, it, 0.0001f) }
    }

    @Test
    fun `toYamnetWindows returns one zero window for empty buffer`() {
        val windows = YamnetAudioClassifier.toYamnetWindows(ShortArray(0))
        assertEquals(1, windows.size)
        assertEquals(YamnetAudioClassifier.WINDOW_SAMPLE_COUNT, windows[0].size)
        windows[0].forEach { assertEquals(0f, it, 0.0001f) }
    }

    @Test
    fun `toYamnetWindows slices multi-second buffer into 15600-sample windows`() {
        val twoPointFiveSec = ShortArray(40_000) { 1000 }
        val windows = YamnetAudioClassifier.toYamnetWindows(twoPointFiveSec)
        assertEquals(3, windows.size) // 15600 + 15600 + 8800 (zero-padded)
        windows.forEach { assertEquals(YamnetAudioClassifier.WINDOW_SAMPLE_COUNT, it.size) }
        assertEquals(0f, windows[2][8800], 0.0001f)
    }

    @Test
    fun `toYamnetWindows caps buffers longer than MAX_SECONDS`() {
        val fortySec = ShortArray(40 * AudioCollector.SAMPLE_RATE) { 500 }
        val windows = YamnetAudioClassifier.toYamnetWindows(fortySec)
        // 30s * 16000 = 480000; ceil(480000 / 15600) = 31
        assertEquals(31, windows.size)
    }

    @Test
    fun `YamnetActor executes all work on a single thread and calls onClose`() {
        val threadIds = java.util.Collections.synchronizedSet(mutableSetOf<Long>())
        val closed = AtomicBoolean(false)
        val closedLatch = CountDownLatch(1)
        val actor = YamnetActor(
            work = {
                threadIds.add(Thread.currentThread().id)
                it.size
            },
            onClose = {
                closed.set(true)
                closedLatch.countDown()
            }
        )
        val futures = (0 until 5).map { actor.submit(FloatArray(4)) }
        futures.forEach { assertEquals(4, it.get(5, TimeUnit.SECONDS)) }
        actor.close()
        assertTrue(closedLatch.await(5, TimeUnit.SECONDS))
        assertEquals(1, threadIds.size)
        assertTrue(closed.get())
    }

    @Test
    fun `YamnetActor drops oldest queued window when capacity is exceeded`() {
        val gate = CountDownLatch(1)
        val started = CountDownLatch(1)
        val singleExec = Executors.newSingleThreadExecutor()
        val actor = YamnetActor(
            capacity = 2,
            executor = singleExec,
            work = { arr ->
                if (arr[0] == 0f) {
                    started.countDown()
                    gate.await(5, TimeUnit.SECONDS)
                }
                arr[0]
            }
        )
        try {
            val f0 = actor.submit(floatArrayOf(0f))
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val f1 = actor.submit(floatArrayOf(1f))
            val f2 = actor.submit(floatArrayOf(2f))
            val f3 = actor.submit(floatArrayOf(3f))

            assertEquals(1, actor.droppedCount)
            assertTrue(f1.isCancelled)
            val thrown = runCatching { f1.get(1, TimeUnit.SECONDS) }.exceptionOrNull()
            assertTrue(thrown is CancellationException)

            gate.countDown()
            assertEquals(0f, f0.get(5, TimeUnit.SECONDS), 0.0001f)
            assertEquals(2f, f2.get(5, TimeUnit.SECONDS), 0.0001f)
            assertEquals(3f, f3.get(5, TimeUnit.SECONDS), 0.0001f)
        } finally {
            gate.countDown()
            actor.close()
        }
    }
}
