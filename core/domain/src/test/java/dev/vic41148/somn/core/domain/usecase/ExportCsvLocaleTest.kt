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
}
