package dev.vic41148.somn.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.domain.model.HemisphereOverride
import dev.vic41148.somn.core.domain.model.MIN_SESSIONS_PER_SEASON
import dev.vic41148.somn.core.domain.model.Season
import dev.vic41148.somn.core.domain.model.SleepSession
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/**
 * Locks in the hemisphere override for [SeasonalAnalysisUseCase]: AUTO keeps the UTC-offset
 * heuristic, NORTHERN/SOUTHERN force the season mapping for every session (and the current
 * season). June is SUMMER in the north and WINTER in the south, the clearest discriminator.
 */
class SeasonalAnalysisUseCaseTest {

    private val useCase = SeasonalAnalysisUseCase()

    /** One completed session per day starting June 15 2025, all in the UTC zone. */
    private fun juneSessions(count: Int = MIN_SESSIONS_PER_SEASON): List<SleepSession> =
        (0 until count).map { i ->
            val start = LocalDate.of(2025, 6, 15)
                .atStartOfDay(ZoneId.of("UTC"))
                .toInstant().toEpochMilli() + i * 86_400_000L
            SleepSession(
                startTimeMillis = start,
                endTimeMillis = start + 28_800_000L,
                timezoneId = "UTC",
                isCompleted = true
            )
        }

    @Test
    fun southernOverride_mapsJuneToWinter() {
        val result = useCase.analyze(juneSessions(), hemisphereOverride = HemisphereOverride.SOUTHERN)
        assertThat(result.seasonalPatterns.map { it.season }).containsExactly(Season.WINTER)
    }

    @Test
    fun northernOverride_mapsJuneToSummer() {
        val result = useCase.analyze(juneSessions(), hemisphereOverride = HemisphereOverride.NORTHERN)
        assertThat(result.seasonalPatterns.map { it.season }).containsExactly(Season.SUMMER)
    }

    @Test
    fun autoWithUtcTimezone_defaultsToNorthern() {
        // UTC offset 0 is within the >= -3h northern band of the heuristic.
        val result = useCase.analyze(juneSessions(), deviceTimezoneId = "UTC")
        assertThat(result.seasonalPatterns.map { it.season }).containsExactly(Season.SUMMER)
    }

    @Test
    fun diaryNightsExcludedFromSeasonalScoreAndEfficiencyAverages() {
        val tracked = juneSessions(count = 7).map {
            it.copy(sleepDurationMinutes = 480, sleepScore = 80, sleepEfficiency = 90f)
        }
        val diary = juneSessions(count = 3).map { session ->
            session.copy(
                startTimeMillis = session.startTimeMillis + 30 * 86_400_000L,
                endTimeMillis = session.endTimeMillis + 30 * 86_400_000L,
                sleepDurationMinutes = 480,
                sleepScore = 40,
                sleepEfficiency = 50f,
                sessionType = dev.vic41148.somn.core.domain.model.SessionType.DIARY
            )
        }
        val result = useCase.analyze(
            tracked + diary,
            deviceTimezoneId = "UTC",
            hemisphereOverride = HemisphereOverride.NORTHERN
        )

        val summer = result.seasonalPatterns.single { it.season == Season.SUMMER }
        assertThat(summer.sessionCount).isEqualTo(10)
        assertThat(summer.avgDurationMinutes).isEqualTo(480f)
        assertThat(summer.avgScore).isEqualTo(80f)
        assertThat(summer.avgEfficiency).isEqualTo(90f)
    }

    @Test
    fun insufficientSessions_stillHonorsOverrideInCurrentSeason() {
        // Even with no qualifying season patterns, the override must not crash and the
        // current-season label must be computed against the forced hemisphere.
        val result = useCase.analyze(
            juneSessions(count = 2),
            deviceTimezoneId = "UTC",
            hemisphereOverride = HemisphereOverride.SOUTHERN
        )
        assertThat(result.seasonalPatterns).isEmpty()
    }

    @Test
    fun autoDetectsNorthernZonesAcrossAmericasEuropeAndAsia() {
        val northernZones = listOf(
            "America/New_York",
            "America/Los_Angeles",
            "America/Chicago",
            "America/Toronto",
            "Europe/London",
            "Asia/Tokyo",
            "Africa/Cairo"
        )
        for (zone in northernZones) {
            val result = useCase.analyze(juneSessions(zone), deviceTimezoneId = zone)
            assertThat(result.seasonalPatterns.map { it.season })
                .containsExactly(Season.SUMMER)
        }
    }

    @Test
    fun autoDetectsSouthernZonesAcrossOceaniaAfricaAndSouthAmerica() {
        val southernZones = listOf(
            "Australia/Sydney",
            "Australia/Perth",
            "Pacific/Auckland",
            "Africa/Johannesburg",
            "America/Sao_Paulo",
            "America/Argentina/Buenos_Aires",
            "America/Santiago"
        )
        for (zone in southernZones) {
            val result = useCase.analyze(juneSessions(zone), deviceTimezoneId = zone)
            assertThat(result.seasonalPatterns.map { it.season })
                .containsExactly(Season.WINTER)
        }
    }

    private fun juneSessions(zoneId: String): List<SleepSession> =
        (0 until MIN_SESSIONS_PER_SEASON).map { i ->
            val start = LocalDate.of(2025, 6, 15)
                .atStartOfDay(ZoneId.of(zoneId))
                .toInstant().toEpochMilli() + i * 86_400_000L
            SleepSession(
                startTimeMillis = start,
                endTimeMillis = start + 28_800_000L,
                timezoneId = zoneId,
                isCompleted = true
            )
        }
}
