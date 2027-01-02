package dev.vic41148.somn.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.domain.model.Chronotype
import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.model.SleepStage
import dev.vic41148.somn.core.domain.model.UserProfile
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class ShiftWorkModeTest {

    private val utc = ZoneId.of("UTC")

    private fun shiftSession(
        id: Long,
        start: LocalDateTime,
        durationMinutes: Int = 420,
        alarmUsed: Boolean = false
    ): SleepSession {
        val startMs = start.atZone(utc).toInstant().toEpochMilli()
        val endMs = startMs + durationMinutes * 60_000L
        return SleepSession(
            id = id,
            startTimeMillis = startMs,
            endTimeMillis = endMs,
            sleepDurationMinutes = durationMinutes,
            timeInBedMinutes = durationMinutes,
            sleepEfficiency = 90f,
            sleepScore = 80,
            isCompleted = true,
            alarmUsed = alarmUsed,
            sessionType = SessionType.SHIFT,
            timezoneId = "UTC"
        )
    }

    @Test
    fun shiftCountsAsPrimaryNightAndFeedsTwoProcessAlertness() {
        val shift = shiftSession(1L, LocalDateTime.of(2026, 12, 1, 8, 0), durationMinutes = 420)
        assertThat(shift.countsAsPrimaryNight()).isTrue()

        val prediction = TwoProcessAlertnessUseCase().predict(listOf(shift), freeRunning = false, zone = utc)
        assertThat(prediction).isNotNull()
        assertThat(prediction!!.anchorWakeMillis).isEqualTo(shift.endTimeMillis)
    }

    @Test
    fun shiftFlagsOversleepInBothEpochSummaryAndManualEdit() {
        val startMs = LocalDateTime.of(2026, 12, 1, 8, 0).atZone(utc).toInstant().toEpochMilli()
        val endMs = startMs + 620 * 60_000L
        val epochs = List(1240) { i ->
            SleepEpoch(
                sessionId = 1L,
                timestampMillis = startMs + i * EPOCH_DURATION_MS,
                stage = SleepStage.LIGHT,
                movementMagnitude = 0.04f,
                movementVariability = 0.02f
            )
        }
        val base = SleepSession(
            id = 1L,
            startTimeMillis = startMs,
            endTimeMillis = 0L,
            isCompleted = false,
            sessionType = SessionType.SHIFT,
            timezoneId = "UTC"
        )
        val summarized = summarizeEpochsIntoSession(
            session = base,
            epochs = epochs,
            endTimeMillis = endMs,
            targetSleepMinutes = 480,
            oversleepThresholdMinutes = 120
        )
        assertThat(summarized.isOversleep).isTrue()

        val edited = ManualSessionUseCase().editSessionTimes(
            session = base.copy(isCompleted = true, endTimeMillis = startMs + 480 * 60_000L, sleepDurationMinutes = 480, timeInBedMinutes = 480),
            epochs = emptyList(),
            newStartMillis = startMs,
            newEndMillis = startMs + 620 * 60_000L,
            editedAtMillis = endMs + 60_000L,
            targetSleepMinutes = 480,
            oversleepThresholdMinutes = 120
        )!!
        assertThat(edited.session.isOversleep).isTrue()
    }

    @Test
    fun shiftIsExcludedFromFixedDaytimeCircadianAssumptions() {
        // 14 consecutive daytime shift sleeps covering weekdays and weekends.
        val shifts = (0L until 14L).map { d ->
            shiftSession(d + 1L, LocalDateTime.of(2026, 12, 1, 8, 0).plusDays(d), durationMinutes = 420)
        }

        assertThat(SocialJetLagUseCase().calculate(shifts)).isNull()
        assertThat(FreeRunningDriftUseCase().fit(shifts, utc)).isNull()

        val assessment = ChronotypeAssessmentUseCase().assess(
            profile = UserProfile(chronotype = Chronotype.INTERMEDIATE),
            sessions = shifts
        )
        assertThat(assessment.alarmFreeNightsUsed).isEqualTo(0)
        assertThat(assessment.dataDriven).isNull()
    }
}
