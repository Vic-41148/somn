package dev.vic41148.somn.core.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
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
    fun `toYamnetWindows slices multi-second buffer into 50 percent overlapping 15600-sample windows`() {
        val twoPointFiveSec = ShortArray(40_000) { i -> i.toShort() }
        val windows = YamnetAudioClassifier.toYamnetWindows(twoPointFiveSec)
        // Offsets: 0, 7800, 15600, 23400, 31200 (8800 samples + zero-pad) -> 5 windows.
        assertEquals(5, windows.size)
        windows.forEach { assertEquals(YamnetAudioClassifier.WINDOW_SAMPLE_COUNT, it.size) }
        assertEquals(7800f / 32768f, windows[1][0], 0.0001f)
        assertEquals(windows[0][7800], windows[1][0], 0.0001f)
        assertEquals(0f, windows[4][8800], 0.0001f)
    }

    @Test
    fun `toYamnetWindows caps buffers longer than MAX_SECONDS`() {
        val fortySec = ShortArray(40 * AudioCollector.SAMPLE_RATE) { 500 }
        val windows = YamnetAudioClassifier.toYamnetWindows(fortySec)
        // 30s * 16000 = 480000; 7800-sample hop until offset + 15600 >= 480000 -> 61 windows.
        assertEquals(61, windows.size)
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
    fun `YamnetActor scores all 61 overlapping windows of a 30 second event sequentially with zero drops`() {
        // Regression: the old 8-slot drop-oldest queue silently skipped most windows
        // of a 30s event, so a speech veto could miss whole seconds.
        val executed = java.util.Collections.synchronizedList(mutableListOf<Float>())
        val actor = YamnetActor<Float>(work = { arr ->
            executed += arr[0]
            arr[0]
        })
        try {
            val windows = (0 until 61).map { floatArrayOf(it.toFloat()) }
            val results = actor.submitBatch(windows).get(5, TimeUnit.SECONDS)

            assertEquals(61, results.size)
            assertTrue(results.all { it.isSuccess })
            assertEquals((0 until 61).map { it.toFloat() }, executed.toList())
            assertEquals(0, actor.droppedCount)
        } finally {
            actor.close()
        }
    }

    @Test
    fun `YamnetActor batch failure on one window does not drop the remaining windows`() {
        val actor = YamnetActor<Float>(work = { arr ->
            if (arr[0] == 13f) throw IllegalStateException("window failed")
            arr[0]
        })
        try {
            val windows = (0 until 31).map { floatArrayOf(it.toFloat()) }
            val results = actor.submitBatch(windows).get(5, TimeUnit.SECONDS)

            assertEquals(31, results.size)
            assertTrue(results[13].isFailure)
            assertTrue(results.allSuccessfulExcept(13))
            assertEquals(0, actor.droppedCount)
        } finally {
            actor.close()
        }
    }
}

private fun List<Result<Float>>.allSuccessfulExcept(failedIndex: Int): Boolean =
    indices.all { index -> index == failedIndex || this[index].isSuccess }
