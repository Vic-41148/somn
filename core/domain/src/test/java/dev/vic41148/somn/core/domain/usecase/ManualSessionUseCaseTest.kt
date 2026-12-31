package dev.vic41148.somn.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.model.SleepStage
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class ManualSessionUseCaseTest {

    private val useCase = ManualSessionUseCase()

    private val start = 1_700_000_000_000L
    private val hourMillis = 60 * 60 * 1000L

    // ---- createManualSession ----

    @Test
    fun createManualSession_validTimes_returnsCompletedSession() {
        val end = start + 8 * hourMillis
        val session = useCase.createManualSession(start, end)

        assertThat(session).isNotNull()
        assertThat(session!!.startTimeMillis).isEqualTo(start)
        assertThat(session.endTimeMillis).isEqualTo(end)
        assertThat(session.sleepDurationMinutes).isEqualTo(480)
        assertThat(session.timeInBedMinutes).isEqualTo(480)
        // Manual entry has no sensor data, so sleep efficiency is assumed rather than measured.
        assertThat(session.sleepEfficiency).isEqualTo(90f)
        assertThat(session.isCompleted).isTrue()
        assertThat(session.sessionType).isEqualTo(SessionType.MAIN_SLEEP)
        assertThat(session.timezoneId).isEqualTo(ZoneId.systemDefault().id)
    }

    @Test
    fun createManualSession_explicitTimezone_isPreserved() {
        val session = useCase.createManualSession(start, start + 8 * hourMillis, timezoneId = "Asia/Tokyo")
        assertThat(session!!.timezoneId).isEqualTo("Asia/Tokyo")
    }

    @Test
    fun createManualSession_explicitSessionType_isPreserved() {
        for (type in SessionType.entries) {
            val session = useCase.createManualSession(
                startTimeMillis = start,
                endTimeMillis = start + 60 * 60_000L,
                sessionType = type
            )
            assertThat(session!!.sessionType).isEqualTo(type)
        }
    }

    @Test
    fun createManualSession_endBeforeStart_returnsNull() {
        assertThat(useCase.createManualSession(start, start - 60_000)).isNull()
    }

    @Test
    fun createManualSession_equalTimes_returnsNull() {
        assertThat(useCase.createManualSession(start, start)).isNull()
    }

    @Test
    fun createManualSession_underFifteenMinutes_returnsNull() {
        assertThat(useCase.createManualSession(start, start + 10 * 60_000)).isNull()
    }

    @Test
    fun createManualSession_exactlyFifteenMinutes_isValid() {
        val session = useCase.createManualSession(start, start + 15 * 60_000)
        assertThat(session).isNotNull()
        assertThat(session!!.sleepDurationMinutes).isEqualTo(15)
    }

    // ---- adjustSessionTimes ----

    @Test
    fun adjustSessionTimes_changesEnd_preservesSleepToBedRatio() {
        val session = useCase.createManualSession(start, start + 8 * hourMillis)!!
        val adjusted = useCase.adjustSessionTimes(session, newEndMillis = start + 10 * hourMillis)

        assertThat(adjusted.endTimeMillis).isEqualTo(start + 10 * hourMillis)
        assertThat(adjusted.timeInBedMinutes).isEqualTo(600)
        // ratio 480/480 = 1.0, so all 10h count as sleep
        assertThat(adjusted.sleepDurationMinutes).isEqualTo(600)
        assertThat(adjusted.sleepEfficiency).isEqualTo(100f)
    }

    @Test
    fun adjustSessionTimes_invalidOrder_returnsOriginalUnchanged() {
        val session = useCase.createManualSession(start, start + 8 * hourMillis)!!
        val adjusted = useCase.adjustSessionTimes(session, newEndMillis = start - 60_000)
        assertThat(adjusted).isEqualTo(session)
    }

    private fun diaryNight(): dev.vic41148.somn.core.domain.model.SleepSession =
        DiarySessionUseCase().build(
            startMillis = start,
            stopMillis = start + 8 * hourMillis,
            latencyMinutes = 30,
            awakenings = 1,
            wasoMinutes = 0,
            subjectiveQuality = 3,
            targetMinutes = 480,
            timezoneId = "UTC"
        )!!

    @Test
    fun editSessionTimes_diaryNoOpPreservesLatencyAdjustedMetrics() {
        val diary = diaryNight()
        // Stored diary start is bedtime + 30m latency: 480m in bed, 450m asleep.
        assertThat(diary.sleepDurationMinutes).isEqualTo(450)
        assertThat(diary.timeInBedMinutes).isEqualTo(480)

        val result = useCase.editSessionTimes(
            session = diary,
            epochs = emptyList(),
            newStartMillis = diary.startTimeMillis,
            newEndMillis = diary.endTimeMillis,
            editedAtMillis = diary.endTimeMillis + 60_000L,
            targetSleepMinutes = 480,
            oversleepThresholdMinutes = 120
        )!!

        assertThat(result.session.sleepDurationMinutes).isEqualTo(450)
        assertThat(result.session.timeInBedMinutes).isEqualTo(480)
        assertThat(result.session.sleepEfficiency).isWithin(0.01f).of(93.75f)
    }

    @Test
    fun editSessionTimes_diaryExtendedEndRecomputesWithoutDoubleSubtractingLatency() {
        val diary = diaryNight()
        val result = useCase.editSessionTimes(
            session = diary,
            epochs = emptyList(),
            newStartMillis = diary.startTimeMillis,
            newEndMillis = diary.endTimeMillis + 60 * 60_000L,
            editedAtMillis = diary.endTimeMillis + 3_600_000L,
            targetSleepMinutes = 480,
            oversleepThresholdMinutes = 120
        )!!

        // +60m awake-in-bed window: 540m in bed, 510m asleep (latency counted once).
        assertThat(result.session.timeInBedMinutes).isEqualTo(540)
        assertThat(result.session.sleepDurationMinutes).isEqualTo(510)
        assertThat(result.session.sleepEfficiency).isWithin(0.01f).of(94.44f)
    }

    // ---- extendSession ----

    @Test
    fun extendSession_addsMinutesToEndAndRecalculates() {
        val session = useCase.createManualSession(start, start + 8 * hourMillis)!!
        val extended = useCase.extendSession(session, 30)

        assertThat(extended.endTimeMillis).isEqualTo(start + 8 * hourMillis + 30 * 60_000L)
        assertThat(extended.timeInBedMinutes).isEqualTo(510)
        assertThat(extended.sleepDurationMinutes).isEqualTo(510)
    }

    // ---- editSessionTimes (#144) ----

    @Test
    fun validateEditWindow_rejectsInvalidRangesFutureAndOver36Hours() {
        val now = 1_800_000_000_000L
        assertThat(useCase.validateEditWindow(now - 60_000L, now - 120_000L, now))
            .isEqualTo(EditSessionTimeError.END_NOT_AFTER_START)
        assertThat(useCase.validateEditWindow(now - 60_000L, now + 1_000L, now))
            .isEqualTo(EditSessionTimeError.IN_FUTURE)
        assertThat(useCase.validateEditWindow(now - 30_000L, now, now))
            .isEqualTo(EditSessionTimeError.TOO_SHORT)
        assertThat(useCase.validateEditWindow(now - 37 * hourMillis, now, now))
            .isEqualTo(EditSessionTimeError.TOO_LONG)
        assertThat(useCase.validateEditWindow(now - 8 * hourMillis, now, now))
            .isNull()
    }

    @Test
    fun editSessionTimes_withEpochs_trimsOutsideStartEndAndRecomputesAllMetrics() {
        val baseStart = 1_750_000_000_000L
        val stages = listOf(
            SleepStage.AWAKE, // dropped (< newStart)
            SleepStage.LIGHT,
            SleepStage.DEEP,
            SleepStage.DEEP,
            SleepStage.AWAKE, // wake event #1
            SleepStage.REM,
            SleepStage.REM,
            SleepStage.LIGHT,
            SleepStage.AWAKE, // dropped (>= newEnd)
            SleepStage.AWAKE  // dropped (>= newEnd)
        )
        val epochs = stages.mapIndexed { idx, stage ->
            SleepEpoch(
                id = idx + 1L,
                sessionId = 42L,
                timestampMillis = baseStart + idx * EPOCH_DURATION_MS,
                stage = stage,
                movementMagnitude = 0.01f
            )
        }
        val original = SleepSession(
            id = 42L,
            startTimeMillis = baseStart,
            endTimeMillis = baseStart + stages.size * EPOCH_DURATION_MS,
            isCompleted = true
        )

        val newStart = baseStart + 1 * EPOCH_DURATION_MS
        val newEnd = baseStart + 8 * EPOCH_DURATION_MS
        val editedAt = newEnd + 60_000L

        val result = useCase.editSessionTimes(
            session = original,
            epochs = epochs,
            newStartMillis = newStart,
            newEndMillis = newEnd,
            editedAtMillis = editedAt
        )!!

        assertThat(result.droppedEpochCount).isEqualTo(3)
        assertThat(result.keptEpochs).hasSize(7)
        assertThat(result.session.editedAtMillis).isEqualTo(editedAt)
        assertThat(result.session.startTimeMillis).isEqualTo(newStart)
        assertThat(result.session.endTimeMillis).isEqualTo(newEnd)
        assertThat(result.session.sleepDurationMinutes).isEqualTo(3)
        assertThat(result.session.wakeEvents).isEqualTo(1)
        assertThat(result.session.deepSleepPercent).isWithin(0.1f).of(2f / 6f * 100f)
        assertThat(result.session.lightSleepPercent).isWithin(0.1f).of(2f / 6f * 100f)
        assertThat(result.session.remSleepPercent).isWithin(0.1f).of(2f / 6f * 100f)
        assertThat(result.session.sleepOnsetMinutes).isEqualTo(0)
    }

    @Test
    fun editSessionTimes_withoutEpochs_preservesStagePercentsAndScalesDuration() {
        val original = SleepSession(
            id = 7L,
            startTimeMillis = start,
            endTimeMillis = start + 8 * hourMillis,
            sleepDurationMinutes = 432,
            timeInBedMinutes = 480,
            sleepEfficiency = 90f,
            deepSleepPercent = 22f,
            lightSleepPercent = 58f,
            remSleepPercent = 20f,
            isCompleted = true
        )

        val editedAt = start + 9 * hourMillis
        val result = useCase.editSessionTimes(
            session = original,
            epochs = emptyList(),
            newStartMillis = start,
            newEndMillis = start + 6 * hourMillis,
            editedAtMillis = editedAt
        )!!

        assertThat(result.keptEpochs).isEmpty()
        assertThat(result.session.timeInBedMinutes).isEqualTo(360)
        assertThat(result.session.sleepDurationMinutes).isEqualTo(324)
        assertThat(result.session.deepSleepPercent).isEqualTo(22f)
        assertThat(result.session.lightSleepPercent).isEqualTo(58f)
        assertThat(result.session.remSleepPercent).isEqualTo(20f)
        assertThat(result.session.editedAtMillis).isEqualTo(editedAt)
    }

    @Test
    fun editSessionTimes_acrossDstSpringForwardAndFallBack_clipsByEpochInstant() {
        val ny = ZoneId.of("America/New_York")
        // Spring forward 2026-03-08 02:00 EST -> 03:00 EDT (23:00 -> 07:00 is 7 elapsed hours)
        val springStart = ZonedDateTime.of(2026, 3, 7, 23, 0, 0, 0, ny).toInstant().toEpochMilli()
        val springEnd = ZonedDateTime.of(2026, 3, 8, 7, 0, 0, 0, ny).toInstant().toEpochMilli()
        val springEpochs = (0 until (7 * 120)).map { i ->
            SleepEpoch(sessionId = 1L, timestampMillis = springStart + i * EPOCH_DURATION_MS, stage = SleepStage.LIGHT, movementMagnitude = 0.01f)
        }
        val trimmedSpringEnd = ZonedDateTime.of(2026, 3, 8, 6, 0, 0, 0, ny).toInstant().toEpochMilli()
        val springEdited = useCase.editSessionTimes(
            session = SleepSession(id = 1L, startTimeMillis = springStart, endTimeMillis = springEnd, isCompleted = true),
            epochs = springEpochs,
            newStartMillis = springStart,
            newEndMillis = trimmedSpringEnd,
            editedAtMillis = trimmedSpringEnd + 60_000L
        )!!
        assertThat(springEdited.session.timeInBedMinutes).isEqualTo(360)
        assertThat(springEdited.droppedEpochCount).isEqualTo(120)

        // Fall back 2026-11-01 02:00 EDT -> 01:00 EST (23:00 -> 07:00 is 9 elapsed hours)
        val fallStart = ZonedDateTime.of(2026, 10, 31, 23, 0, 0, 0, ny).toInstant().toEpochMilli()
        val fallEnd = ZonedDateTime.of(2026, 11, 1, 7, 0, 0, 0, ny).toInstant().toEpochMilli()
        val fallEpochs = (0 until (9 * 120)).map { i ->
            SleepEpoch(sessionId = 2L, timestampMillis = fallStart + i * EPOCH_DURATION_MS, stage = SleepStage.DEEP, movementMagnitude = 0.01f)
        }
        val trimmedFallStart = ZonedDateTime.of(2026, 11, 1, 0, 0, 0, 0, ny).toInstant().toEpochMilli()
        val fallEdited = useCase.editSessionTimes(
            session = SleepSession(id = 2L, startTimeMillis = fallStart, endTimeMillis = fallEnd, isCompleted = true),
            epochs = fallEpochs,
            newStartMillis = trimmedFallStart,
            newEndMillis = fallEnd,
            editedAtMillis = fallEnd + 60_000L
        )!!
        assertThat(fallEdited.session.timeInBedMinutes).isEqualTo(480)
        assertThat(fallEdited.droppedEpochCount).isEqualTo(120)
    }
}
