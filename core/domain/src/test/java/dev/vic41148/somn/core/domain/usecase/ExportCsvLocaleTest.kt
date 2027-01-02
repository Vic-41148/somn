package dev.vic41148.somn.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepSession
import org.junit.Test
import java.util.Locale

class ExportCsvLocaleTest {

    @Test
    fun `floats use dot decimals even in comma-decimal locales`() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val session = SleepSession(
                id = 1L,
                startTimeMillis = 1_700_000_000_000L,
                endTimeMillis = 1_700_028_800_000L,
                sleepDurationMinutes = 420,
                timeInBedMinutes = 480,
                sleepEfficiency = 87.5f,
                sleepOnsetMinutes = 12,
                wakeEvents = 3,
                deepSleepPercent = 18.3f,
                lightSleepPercent = 55.5f,
                remSleepPercent = 20f,
                sleepScore = 82,
                moodRating = 4,
                notes = "Slept ok",
                isCompleted = true,
                timezoneId = "Europe/Berlin",
                isHomeSleep = true,
                alarmUsed = true,
                avgBreathingRateBrpm = null,
                coughEventCount = 0,
                isPartial = false,
                sessionType = SessionType.MAIN_SLEEP,
                isOversleep = false,
                healthConnectRecordId = null
            )

            val csv = ExportCsvUseCase()(listOf(session))

            // A comma decimal ("87,5") would split one field into two and corrupt the row.
            assertThat(csv).contains("87.5")
            assertThat(csv).doesNotContain("87,5")
            assertThat(csv).doesNotContain("55,5")
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun `appends session_type column with each session type name`() {
        val base = SleepSession(
            id = 1L,
            startTimeMillis = 1_700_000_000_000L,
            endTimeMillis = 1_700_028_800_000L,
            sleepDurationMinutes = 420,
            timeInBedMinutes = 480,
            sleepEfficiency = 87.5f,
            sleepOnsetMinutes = 12,
            wakeEvents = 2,
            deepSleepPercent = 20f,
            lightSleepPercent = 60f,
            remSleepPercent = 20f,
            sleepScore = 80,
            moodRating = 4,
            notes = "test",
            isCompleted = true,
            timezoneId = "UTC",
            isHomeSleep = true,
            alarmUsed = false,
            avgBreathingRateBrpm = null,
            coughEventCount = 0,
            isPartial = false,
            sessionType = SessionType.MAIN_SLEEP,
            isOversleep = false,
            healthConnectRecordId = null
        )

        val csv = ExportCsvUseCase()(
            listOf(
                base.copy(id = 1L, sessionType = SessionType.MAIN_SLEEP),
                base.copy(id = 2L, sessionType = SessionType.NAP),
                base.copy(id = 3L, sessionType = SessionType.SHIFT),
                base.copy(id = 4L, sessionType = SessionType.DIARY)
            )
        )
        val lines = csv.trimEnd().lines()
        assertThat(lines[0]).endsWith(",session_type")
        assertThat(lines[1]).endsWith(",MAIN_SLEEP")
        assertThat(lines[2]).endsWith(",NAP")
        assertThat(lines[3]).endsWith(",SHIFT")
        assertThat(lines[4]).endsWith(",DIARY")
    }
}
