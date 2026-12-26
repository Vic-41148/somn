package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.SleepStage
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartAlarmUseCaseTest {

    private val useCase = SmartAlarmUseCase()
    private val alarmTime = 1_800_000_000_000L

    @Test
    fun `light sleep inside the window wakes early`() {
        val inside = alarmTime - 10 * 60 * 1000L
        assertTrue(useCase.shouldWakeEarly(inside, alarmTime, 30, SleepStage.LIGHT))
        assertTrue(useCase.shouldWakeEarly(inside, alarmTime, 30, SleepStage.AWAKE))
    }

    @Test
    fun `deep or rem sleep inside the window does not wake early`() {
        val inside = alarmTime - 10 * 60 * 1000L
        assertFalse(useCase.shouldWakeEarly(inside, alarmTime, 30, SleepStage.DEEP))
        assertFalse(useCase.shouldWakeEarly(inside, alarmTime, 30, SleepStage.REM))
    }

    @Test
    fun `outside the window never wakes early`() {
        val beforeWindow = alarmTime - 31 * 60 * 1000L
        assertFalse(useCase.shouldWakeEarly(beforeWindow, alarmTime, 30, SleepStage.AWAKE))
    }

    @Test
    fun `zero window disables early wake before the set time`() {
        // Per-alarm opt-out representation: wakeWindowMinutes = 0.
        val justBefore = alarmTime - 1_000L
        assertFalse(useCase.shouldWakeEarly(justBefore, alarmTime, 0, SleepStage.AWAKE))
        assertFalse(useCase.shouldWakeEarly(justBefore, alarmTime, 0, SleepStage.LIGHT))
    }

    @Test
    fun `at or after the set time always wakes`() {
        assertTrue(useCase.shouldWakeEarly(alarmTime, alarmTime, 30, SleepStage.DEEP))
        assertTrue(useCase.shouldWakeEarly(alarmTime + 60_000L, alarmTime, 0, SleepStage.DEEP))
    }

    @Test
    fun `movement magnitude below sensitivity floor holds off early wake`() {
        val inside = alarmTime - 10 * 60 * 1000L
        assertFalse(
            useCase.shouldWakeEarly(
                inside, alarmTime, 30, SleepStage.LIGHT,
                movementMagnitude = 0.03f,
                minMovementMagnitude = SmartAlarmUseCase.PRESET_TURN
            )
        )
        assertTrue(
            useCase.shouldWakeEarly(
                inside, alarmTime, 30, SleepStage.LIGHT,
                movementMagnitude = 0.06f,
                minMovementMagnitude = SmartAlarmUseCase.PRESET_TURN
            )
        )
        // Sharp lift/motion (>= 1.5 m/s^2) clears even the highest sustained preset (0.15).
        assertTrue(
            useCase.shouldWakeEarly(
                inside, alarmTime, 30, SleepStage.AWAKE,
                movementMagnitude = 1.6f,
                minMovementMagnitude = SmartAlarmUseCase.PRESET_SUSTAINED
            )
        )
        // At exact alarm time, threshold never blocks waking.
        assertTrue(
            useCase.shouldWakeEarly(
                alarmTime, alarmTime, 30, SleepStage.DEEP,
                movementMagnitude = 0f,
                minMovementMagnitude = SmartAlarmUseCase.MAX_MIN_MAGNITUDE
            )
        )
    }
}
