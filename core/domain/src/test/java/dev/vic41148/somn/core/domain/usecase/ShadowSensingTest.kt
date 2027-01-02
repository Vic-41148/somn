package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.PhonePlacement
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepStage
import dev.vic41148.somn.core.domain.model.TrackingMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mandatory v0.2.9 regression tests (PLAN-v029.md §2 items 1, 2, 3, 4, 5, 7)
 * plus ShadowThreeStateClassifier coverage.
 */
class ShadowSensingTest {

    private val baseTs = 1_700_000_000_000L

    private fun epoch(
        index: Int,
        scalarMag: Float = 0.0017f,
        scalarVar: Float = 0.0004f,
        vecRms: Float? = 0.004f,
        deltaThetaMaxDeg: Float? = 0.05f,
        stage: SleepStage = SleepStage.LIGHT
    ) = SleepEpoch(
        id = index.toLong(),
        sessionId = 1L,
        timestampMillis = baseTs + index * 30_000L,
        stage = stage,
        movementMagnitude = scalarMag,
        movementVariability = scalarVar,
        vecRms = vecRms,
        deltaThetaMaxDeg = deltaThetaMaxDeg,
        featureVersion = if (vecRms != null) 2 else null
    )

    // Test 1: Constant features -> 100% UNKNOWN and shadow gate fails.
    @Test
    fun `constant features produce 100 percent UNKNOWN and fail shadow gate`() {
        val epochs = List(300) { i ->
            epoch(i, scalarMag = 0.0016f, scalarVar = 0.0003f, vecRms = 0.0035f, deltaThetaMaxDeg = 0.04f)
        }
        val visible = AdaptiveStageClassifier().finalizeTrackedEpochs(
            epochs = epochs,
            mode = TrackingMode.ACCELEROMETER,
            placement = PhonePlacement.MATTRESS
        )
        assertTrue(visible.lowMovementSignal)
        assertTrue(visible.epochs.all { it.stage == SleepStage.UNKNOWN })

        val gate = AdaptiveStageClassifier.evaluateShadowVectorSettlingGate(epochs)
        assertFalse(gate.passed)
        assertTrue(gate.ratio < AdaptiveStageClassifier.SHADOW_GATE_MIN_RATIO)
    }

    // Test 2: Handling-then-stillness 400-epoch, 20/3 synthetic splice -> n >= 240 AND fails on ratio < 3.0.
    @Test
    fun `handling then stillness 400-epoch 20-3 splice fails specifically on ratio`() {
        val epochs = List(400) { i ->
            when {
                i < 40 -> epoch(i, vecRms = 0.25f, deltaThetaMaxDeg = 4.0f) // 20 min handling
                i >= 394 -> epoch(i, vecRms = 0.20f, deltaThetaMaxDeg = 3.5f) // 3 min tail handling
                else -> epoch(
                    i,
                    vecRms = 0.0035f + (i % 7) * 0.0002f, // quiet floor, small ripple (ratio ~1.2)
                    deltaThetaMaxDeg = 0.04f + (i % 5) * 0.01f
                )
            }
        }
        val gate = AdaptiveStageClassifier.evaluateShadowVectorSettlingGate(epochs)
        assertTrue("Expected settledCount >= 240, got ${gate.settledCount}", gate.settledCount >= 240)
        assertFalse("Expected splice to fail gate", gate.passed)
        assertTrue("Expected failure on ratio < 3.0, got ${gate.ratio}", gate.ratio < 3.0f)
    }

    // Test 3: Synthetic multi-hour active-night fixture -> PASSES K=2 settling gate (linear interpolation).
    @Test
    fun `synthetic active night passes K=2 shadow settling gate`() {
        val epochs = List(600) { i ->
            val vec = when {
                i < 6 -> 0.12f // placement burst (settled after 2 quiet epochs)
                i % 45 in 0..5 -> 0.035f + (i % 3) * 0.012f // periodic turns (~13% of night)
                i % 13 == 0 -> 0.018f // minor shifts
                else -> 0.0036f + (i % 4) * 0.0002f // quiet baseline
            }
            val tilt = if (i % 45 in 0..5) 0.8f else 0.05f
            epoch(i, vecRms = vec, deltaThetaMaxDeg = tilt)
        }
        val gate = AdaptiveStageClassifier.evaluateShadowVectorSettlingGate(epochs)
        assertTrue("Expected gate pass, got $gate", gate.passed)
        assertTrue(gate.settledCount >= 240)
        assertTrue(gate.ratio >= 3.0f)
        assertTrue(gate.movementEpochs >= 4)
        assertEquals(7, gate.excludedCount) // 6 burst + 1st quiet epoch; 2nd quiet epoch settles and counts
    }

    // Test 4: Settling resets after every lift/null-vecRms row in shadow gate,
    // while CausalSmartWakeDetector treats null-vecRms as movement, keeps settled state
    // and baseline without adding null, and stays silent until >= 40 settled epochs.
    @Test
    fun `null vecRms resets shadow gate settling but preserves causal detector state`() {
        val epochs = MutableList(300) { i -> epoch(i, vecRms = 0.004f) }
        epochs[100] = epoch(100, vecRms = null, deltaThetaMaxDeg = null)
        val gate = AdaptiveStageClassifier.evaluateShadowVectorSettlingGate(epochs)
        // 1st initial quiet + 1 null + 1st post-null quiet = 3 excluded (2nd quiet epoch settles & counts)
        assertEquals(3, gate.excludedCount)

        val detector = CausalSmartWakeDetector()
        // First 9 stable epochs: not settled yet
        repeat(9) { i ->
            val d = detector.onEpoch(baseTs + i * 30_000L, 0.004f, 0.05f)
            assertFalse(d.settled)
            assertFalse(d.ready)
            assertFalse(d.fired2of4)
            assertFalse(d.fired6of8)
        }
        // Null before settling clears the 10-epoch stability window
        val nullBefore = detector.onEpoch(baseTs + 9 * 30_000L, null, null)
        assertFalse(nullBefore.settled)
        assertTrue(nullBefore.isMovement)

        // Feed 10 stable epochs -> settles on the 10th; baseline not ready until 40 more
        repeat(10) { k ->
            val idx = 10 + k
            val d = detector.onEpoch(baseTs + idx * 30_000L, 0.004f, 0.05f)
            if (k < 9) assertFalse(d.settled) else assertTrue(d.settled)
            assertFalse(d.ready)
            assertFalse(d.fired2of4)
        }
        // Feed 39 more quiet epochs (total 40 in baselineHistory after settle epoch)
        repeat(39) { k ->
            val d = detector.onEpoch(baseTs + (20 + k) * 30_000L, 0.004f, 0.05f)
            assertTrue(d.settled)
            assertFalse("Should not be ready at baseline size ${k + 1}", d.ready)
        }
        // Now 40 epochs are in baselineHistory -> ready!
        val readyNull = detector.onEpoch(baseTs + 59 * 30_000L, null, null)
        assertTrue(readyNull.settled)
        assertTrue(readyNull.ready)
        assertTrue(readyNull.isMovement)
        assertNotNull(readyNull.baselineP25)
        assertEquals(0.004f, readyNull.baselineP25!!, 1e-6f)

        // A second valid epoch right after null sees the exact same baselineP25 (null was not added).
        val afterNull = detector.onEpoch(baseTs + 60 * 30_000L, 0.004f, 0.05f)
        assertTrue(afterNull.settled)
        assertTrue(afterNull.ready)
        assertFalse(afterNull.isMovement)
        assertEquals(0.004f, afterNull.baselineP25!!, 1e-6f)
    }

    // Test 5: Future-invariance: mutating epochs t+1..N produces identical CausalSmartWakeDetector decisions at 0..t.
    @Test
    fun `causal smart wake detector is strictly future-invariant`() {
        val original = List(120) { i ->
            val v = if (i in 75..78) 0.04f else 0.004f + (i % 3) * 0.0002f
            val t = if (i in 75..78) 0.8f else 0.05f
            Triple(baseTs + i * 30_000L, v as Float?, t as Float?)
        }
        val mutated = original.mapIndexed { i, item ->
            if (i > 65) Triple(item.first, 5.0f as Float?, 12.0f as Float?) else item
        }
        val d1 = CausalSmartWakeDetector()
        val d2 = CausalSmartWakeDetector()
        val alarm = baseTs + 100 * 30_000L
        val out1 = original.map { (ts, v, t) -> d1.onEpoch(ts, v, t, alarm, 30) }
        val out2 = mutated.map { (ts, v, t) -> d2.onEpoch(ts, v, t, alarm, 30) }
        assertEquals(out1.take(66), out2.take(66))
        assertNull(d1.summary().firstWindowFire6of8Millis)
        assertTrue(out2.last().fired2of4)
    }

    // Test 7 (Blocker guard): flat scalar movement + passing vector shadow gate -> all visible non-awake stages remain UNKNOWN.
    @Test
    fun `blocker guard keeps visible non-awake stages UNKNOWN even when shadow vector gate passes`() {
        val epochs = List(600) { i ->
            val vec = when {
                i % 40 in 0..5 -> 0.045f
                i % 10 == 0 -> 0.020f
                else -> 0.0036f
            }
            val tilt = if (i % 40 in 0..5) 0.9f else 0.05f
            epoch(
                index = i,
                scalarMag = 0.0017f, // flat MEMS scalar floor
                scalarVar = 0.0003f,
                vecRms = vec,
                deltaThetaMaxDeg = tilt,
                stage = if (i == 10) SleepStage.AWAKE else SleepStage.LIGHT
            )
        }
        val shadowGate = AdaptiveStageClassifier.evaluateShadowVectorSettlingGate(epochs)
        assertTrue("Shadow vector gate must pass for this blocker fixture", shadowGate.passed)

        val visible = AdaptiveStageClassifier().finalizeTrackedEpochs(
            epochs = epochs,
            mode = TrackingMode.ACCELEROMETER,
            placement = PhonePlacement.UNDER_PILLOW
        )
        assertTrue(visible.lowMovementSignal)
        val nonAwake = visible.epochs.filter { it.stage != SleepStage.AWAKE }
        assertTrue(nonAwake.isNotEmpty())
        assertTrue(nonAwake.all { it.stage == SleepStage.UNKNOWN })
        assertEquals(SleepStage.AWAKE, visible.epochs[10].stage)
    }

    @Test
    fun `shadow three-state classifies awake, restless, and still when gate passes`() {
        val epochs = List(400) { i ->
            val vec = when {
                i in 50..65 -> 0.05f // sustained awake bout (>= 60% of 10-epoch window)
                i in 150..151 -> 0.05f // brief restlessness
                i % 12 == 0 -> 0.02f // periodic shifts for gate ratio
                else -> 0.0036f
            }
            epoch(i, vecRms = vec, deltaThetaMaxDeg = if (vec > 0.03f) 0.8f else 0.05f)
        }
        val summary = ShadowThreeStateClassifier.classify(epochs)
        assertTrue(summary.gatePassed)
        assertEquals(epochs.size, summary.states.size)
        assertTrue(summary.awakeEpochs > 0)
        assertTrue(summary.restlessEpochs > 0)
        assertTrue(summary.stillEpochs > 0)
        assertEquals(epochs.size, summary.awakeEpochs + summary.restlessEpochs + summary.stillEpochs)
    }

    // S-1 regression: sparse v2 active night (~2% single-epoch turns, p90/p25 < 1.5) passes BTA.
    @Test
    fun `sparse v2 active night passes BTA gate despite low p90 over p25 ratio`() {
        val turnIndices = setOf(30, 80, 130, 180, 230, 280, 330, 380, 430, 480, 530, 570)
        val epochs = List(600) { i ->
            if (i in turnIndices) {
                epoch(i, vecRms = 0.04f, deltaThetaMaxDeg = 1.2f)
            } else {
                epoch(i, vecRms = 0.004f, deltaThetaMaxDeg = 0.05f)
            }
        }
        val gate = AdaptiveStageClassifier.evaluateShadowVectorSettlingGate(epochs)
        assertTrue("Expected low p90/p25 ratio < 1.5, got ${gate.ratio}", gate.ratio < 1.5f)
        assertTrue("Expected interiorBouts >= 4, got ${gate.interiorBouts}", gate.interiorBouts >= 4)
        assertTrue("Expected sparse v2 active night to pass BTA gate, got $gate", gate.passed)
    }

    // S-1 regression: Pause-2 in handling collapses into 1 interior bout and fails BTA.
    @Test
    fun `pause-2 handling burst followed by stillness fails BTA gate`() {
        val epochs = List(400) { i ->
            when {
                i < 10 -> epoch(i, vecRms = 0.25f, deltaThetaMaxDeg = 4.0f) // initial handling
                i in 10..11 -> epoch(i, vecRms = 0.004f, deltaThetaMaxDeg = 0.05f) // K=2 settle
                i in 12..26 -> epoch(i, vecRms = 0.25f, deltaThetaMaxDeg = 4.0f) // 1 interior bout
                else -> epoch(i, vecRms = 0.004f, deltaThetaMaxDeg = 0.05f) // long stillness
            }
        }
        val gate = AdaptiveStageClassifier.evaluateShadowVectorSettlingGate(epochs)
        assertTrue("Expected settledCount >= 240, got ${gate.settledCount}", gate.settledCount >= 240)
        assertTrue("Expected interiorMovementEpochs >= 15, got ${gate.interiorMovementEpochs}", gate.interiorMovementEpochs >= 15)
        assertEquals(1, gate.interiorBouts)
        assertFalse("Expected pause-2 handling splice to fail BTA gate, got $gate", gate.passed)
    }

    // S-1 regression: 800-epoch tail-45 splice leaves only 1 interior bout and fails BTA.
    @Test
    fun `tail-45 splice on 800-epoch quiet night fails BTA gate`() {
        val epochs = List(800) { i ->
            if (i >= 755) {
                epoch(i, vecRms = 0.20f, deltaThetaMaxDeg = 3.5f)
            } else {
                epoch(i, vecRms = 0.004f, deltaThetaMaxDeg = 0.05f)
            }
        }
        val gate = AdaptiveStageClassifier.evaluateShadowVectorSettlingGate(epochs)
        assertTrue("Expected settledCount >= 240, got ${gate.settledCount}", gate.settledCount >= 240)
        assertEquals(1, gate.interiorBouts)
        assertFalse("Expected tail-45 splice to fail BTA gate, got $gate", gate.passed)
    }

    // Audit M01: tilt-only movement epochs satisfy the BTA gate above threshold and fail below.
    @Test
    fun `tilt-only movement epochs gate on SHADOW_TILT_DEG_THRESHOLD`() {
        val tiltIndices = setOf(40, 100, 160, 220, 280, 340, 400, 460)
        val above = List(600) { i ->
            epoch(i, vecRms = 0.004f, deltaThetaMaxDeg = if (i in tiltIndices) 0.8f else 0.05f)
        }
        val aboveGate = AdaptiveStageClassifier.evaluateShadowVectorSettlingGate(above)
        assertEquals(8, aboveGate.movementEpochs)
        assertEquals(8, aboveGate.interiorBouts)
        assertTrue("Expected tilt-only 0.8 deg epochs to pass BTA gate, got $aboveGate", aboveGate.passed)

        val below = List(600) { i ->
            epoch(i, vecRms = 0.004f, deltaThetaMaxDeg = if (i in tiltIndices) 0.4f else 0.05f)
        }
        val belowGate = AdaptiveStageClassifier.evaluateShadowVectorSettlingGate(below)
        assertEquals(0, belowGate.movementEpochs)
        assertFalse("Expected tilt-only 0.4 deg epochs to fail BTA gate, got $belowGate", belowGate.passed)
    }

    // Audit M02: exact 6-of-8 vs 5-of-8 consensus boundary on CausalSmartWakeDetector.
    @Test
    fun `causal smart wake detector requires 6 of 8 movement epochs for fired6of8`() {
        val detector = CausalSmartWakeDetector()
        // 10 epochs settle + 40 epochs baseline history
        repeat(50) { i ->
            val d = detector.onEpoch(baseTs + i * 30_000L, 0.004f, 0.05f)
            assertFalse(d.fired6of8)
        }
        // Feed 5 movement epochs followed by 3 quiet epochs -> 5-of-8 must NOT fire.
        var last = detector.onEpoch(baseTs + 50 * 30_000L, 0.05f, 0.8f)
        assertFalse(last.fired6of8)
        repeat(4) { k ->
            last = detector.onEpoch(baseTs + (51 + k) * 30_000L, 0.05f, 0.8f)
            assertFalse("5-of-8 window must not fire at move #${k + 2}", last.fired6of8)
        }
        repeat(3) { k ->
            last = detector.onEpoch(baseTs + (55 + k) * 30_000L, 0.004f, 0.05f)
            assertFalse("5-of-8 window must not fire on quiet epoch ${k + 1}", last.fired6of8)
        }
        // Next epoch pushes out the oldest movement epoch if quiet; reset cleanly with a fresh detector for 6-of-8.
        val d2 = CausalSmartWakeDetector()
        repeat(50) { i ->
            d2.onEpoch(baseTs + i * 30_000L, 0.004f, 0.05f)
        }
        var d2Last = d2.onEpoch(baseTs + 50 * 30_000L, 0.05f, 0.8f)
        repeat(5) { k ->
            d2Last = d2.onEpoch(baseTs + (51 + k) * 30_000L, 0.05f, 0.8f)
            if (k < 4) assertFalse("Should not fire before 6th movement epoch", d2Last.fired6of8)
        }
        assertTrue("Expected 6-of-8 movement epochs to fire", d2Last.fired6of8)
    }
}
