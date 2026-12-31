package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.HemisphereOverride
import dev.vic41148.somn.core.domain.model.MIN_SESSIONS_PER_SEASON
import dev.vic41148.somn.core.domain.model.Season
import dev.vic41148.somn.core.domain.model.SeasonalAnalysis
import dev.vic41148.somn.core.domain.model.SeasonalPattern
import dev.vic41148.somn.core.domain.model.SeasonalTrend
import dev.vic41148.somn.core.domain.model.SeasonalTrendType
import dev.vic41148.somn.core.domain.model.SleepSession
import java.time.Instant
import java.time.ZoneId

/**
 * Detects seasonal patterns in sleep duration and quality.
 *
 * Method:
 *   1. Map each session to a [Season] based on its start month and hemisphere
 *   2. Aggregate mean duration, score, and efficiency per season
 *   3. Compare the current season against the user's annual average
 *   4. Classify trend: WINTER_HYPERSOMNIA / SUMMER_INSOMNIA / STABLE / INSUFFICIENT
 *
 * Hemisphere determination:
 *   - Classifies the session/device IANA [ZoneId] by geographic region and Southern Hemisphere
 *     zone identifiers (Australia, Antarctica, America/Argentina, Brazil, Chile, southern
 *     America/Africa/Pacific/Indian/Atlantic, and Indonesian/Timor zones) instead of UTC offset (F-15).
 *   - [HemisphereOverride] in settings pins Northern/Southern explicitly.
 *
 * Research basis §2.8: SAD affects 1.4–9.9% of the population. Subsyndromal SAD
 * ("winter blues") affects ~14.3% (NIMH). Both winter and summer patterns are circadian
 * disruptions, not behavioral problems. Light therapy timing is the evidence-based intervention.
 */
class SeasonalAnalysisUseCase {

    /**
     * @param sessions All completed sleep sessions (no date range limit, more = better).
     * @param deviceTimezoneId The current device timezone for hemisphere detection.
     * @param hemisphereOverride User override. [HemisphereOverride.AUTO] detects from IANA [ZoneId].
     */
    fun analyze(
        sessions: List<SleepSession>,
        deviceTimezoneId: String = ZoneId.systemDefault().id,
        hemisphereOverride: HemisphereOverride = HemisphereOverride.AUTO
    ): SeasonalAnalysis {
        val northernHemisphere = when (hemisphereOverride) {
            HemisphereOverride.AUTO -> isNorthernHemisphere(deviceTimezoneId)
            HemisphereOverride.NORTHERN -> true
            HemisphereOverride.SOUTHERN -> false
        }
        val currentSeason = currentSeason(deviceTimezoneId, northernHemisphere)

        val completed = sessions.filter { it.isCompleted && it.endTimeMillis > 0 }

        if (completed.isEmpty()) {
            return SeasonalAnalysis(
                currentSeason    = currentSeason,
                seasonalPatterns = emptyList(),
                currentTrend     = null,
                insight          = null,
                russianInsight   = null
            )
        }

        // Group sessions by season
        val bySeasonRaw: Map<Season, List<SleepSession>> = completed.groupBy { session ->
            val zone  = runCatching { ZoneId.of(session.timezoneId) }.getOrDefault(ZoneId.systemDefault())
            val month = Instant.ofEpochMilli(session.startTimeMillis).atZone(zone).monthValue
            Season.fromMonth(month, northernHemisphere)
        }

        // Build patterns only for seasons with sufficient data
        val seasonalPatterns: List<SeasonalPattern> = bySeasonRaw
            .filter { (_, sessions) -> sessions.size >= MIN_SESSIONS_PER_SEASON }
            .map { (season, sessions) ->
                // Duration averages over every night; score/efficiency only over
                // sensor-derived nights (diary synthetic scores and self-reported
                // efficiency never enter a seasonal baseline).
                val scored = sessions.filter { it.countsTowardStageBaselines() }
                SeasonalPattern(
                    season               = season,
                    avgDurationMinutes   = sessions.map { it.sleepDurationMinutes.toFloat() }.average().toFloat(),
                    avgScore             = if (scored.isEmpty()) 0f else scored.map { it.sleepScore.toFloat() }.average().toFloat(),
                    avgEfficiency        = if (scored.isEmpty()) 0f else scored.map { it.sleepEfficiency }.average().toFloat(),
                    sessionCount         = sessions.size
                )
            }
            .sortedBy { pattern ->
                // Sort: Spring, Summer, Autumn, Winter
                Season.values().indexOf(pattern.season)
            }

        val currentTrend = computeTrend(currentSeason, seasonalPatterns)

        return SeasonalAnalysis(
            currentSeason    = currentSeason,
            seasonalPatterns = seasonalPatterns,
            currentTrend     = currentTrend,
            insight          = buildInsight(currentSeason, currentTrend, seasonalPatterns.size, bySeasonRaw.size),
            russianInsight   = buildInsight(currentSeason, currentTrend, seasonalPatterns.size, bySeasonRaw.size, russian = true)
        )
    }

    // ---- Trend detection ----

    private fun computeTrend(
        currentSeason: Season,
        patterns: List<SeasonalPattern>
    ): SeasonalTrend? {
        if (patterns.size < 2) return null  // need at least current + one other for comparison

        val currentPattern = patterns.find { it.season == currentSeason } ?: return null
        val annualAvgDuration = patterns.map { it.avgDurationMinutes }.average().toFloat()
        val delta = currentPattern.avgDurationMinutes - annualAvgDuration

        // Thresholds: ±30 min deviation from annual average is meaningful
        val type = when {
            currentSeason == Season.WINTER && delta > 30f  -> SeasonalTrendType.WINTER_HYPERSOMNIA
            currentSeason == Season.SUMMER && delta < -30f -> SeasonalTrendType.SUMMER_INSOMNIA
            else                                           -> SeasonalTrendType.STABLE
        }

        return SeasonalTrend(
            type                 = type,
            durationDeltaMinutes = delta,
            insight              = buildTrendInsight(type, delta, currentSeason),
            russianInsight       = buildTrendInsight(type, delta, currentSeason, russian = true)
        )
    }

    private fun buildTrendInsight(
        type: SeasonalTrendType,
        delta: Float,
        season: Season,
        russian: Boolean = false
    ): String {
        val absDelta = kotlin.math.abs(delta).toInt()
        if (russian) return when (type) {
            SeasonalTrendType.WINTER_HYPERSOMNIA ->
                "Этой зимой вы спите примерно на $absDelta мин дольше, чем в среднем за год. " +
                    "Это согласуется с зимней перестройкой циркадных ритмов: короткий день снижает утренний свет, " +
                    "мелатонин вырабатывается дольше, и сонливость наступает раньше. " +
                    "Утренний яркий свет с 7 до 9 утра помогает закрепить ритм."
            SeasonalTrendType.SUMMER_INSOMNIA ->
                "Этим летом вы спите примерно на $absDelta мин меньше, чем в среднем за год. " +
                    "Долгий световой день подавляет мелатонин и отодвигает засыпание. " +
                    "Помогут плотные шторы и прохладная спальня (18–20 °C). " +
                    "Старайтесь готовиться ко сну в одно и то же время независимо от освещения."
            SeasonalTrendType.STABLE ->
                "Длительность сна стабильна в разные сезоны, заметного сезонного сдвига нет."
            SeasonalTrendType.INSUFFICIENT ->
                "Пока недостаточно данных за разные сезоны, чтобы заметить сезонную закономерность."
        }
        return when (type) {
            SeasonalTrendType.WINTER_HYPERSOMNIA ->
                "You're sleeping about ${absDelta}m longer this winter than your annual average. " +
                "This is consistent with winter-pattern circadian change. Shorter days reduce " +
                "morning light exposure, causing melatonin overproduction and earlier sleep pressure. " +
                "Morning light therapy between 7–9 AM can help anchor your rhythm."
            SeasonalTrendType.SUMMER_INSOMNIA ->
                "You're sleeping about ${absDelta}m less this summer than your annual average. " +
                "Extended daylight suppresses melatonin and delays sleep onset. " +
                "Blackout curtains and keeping your bedroom cool (18–20°C) can help. " +
                "Aim for consistent wind-down at the same time regardless of outside brightness."
            SeasonalTrendType.STABLE ->
                "Your sleep duration is consistent across seasons, no significant seasonal drift detected."
            SeasonalTrendType.INSUFFICIENT ->
                "Not enough cross-season data yet to detect a seasonal pattern."
        }
    }

    private fun buildInsight(
        currentSeason: Season,
        trend: SeasonalTrend?,
        patternCount: Int,
        seasonsPresent: Int = patternCount,
        russian: Boolean = false
    ): String? {
        if (patternCount == 0) return null
        if (trend == null) {
            if (russian) {
                val seasons = when (patternCount) {
                    1 -> "1 сезон"
                    in 2..4 -> "$patternCount сезона"
                    else -> "$patternCount сезонов"
                }
                return "Данных достаточно за $seasons. Продолжайте отслеживание в сезон «" +
                    "${seasonNameRu(currentSeason)}», чтобы построить сезонную норму."
            }
            return "Tracking across $seasonsPresent season(s). Currently ${patternCount} season(s) " +
                   "have enough data. Keep tracking through ${currentSeason.displayName} " +
                   "to build your seasonal baseline."
        }
        return if (russian) trend.russianInsight else trend.insight
    }

    private fun seasonNameRu(season: Season): String = when (season) {
        Season.SPRING -> "весна"
        Season.SUMMER -> "лето"
        Season.AUTUMN -> "осень"
        Season.WINTER -> "зима"
    }

    // ---- Hemisphere & season detection ----

    /**
     * Determine the current season from the device timezone.
     */
    private fun currentSeason(timezoneId: String, northernHemisphere: Boolean): Season {
        val zone  = runCatching { ZoneId.of(timezoneId) }.getOrDefault(ZoneId.systemDefault())
        val month = java.time.LocalDate.now(zone).monthValue
        return Season.fromMonth(month, northernHemisphere)
    }

    /**
     * Determines hemisphere from the IANA [timezoneId] rather than longitude/UTC offset (F-15).
     * Falls back to Northern Hemisphere for unrecognized/UTC zones.
     */
    private fun isNorthernHemisphere(timezoneId: String): Boolean {
        val zoneId = runCatching { ZoneId.of(timezoneId).id }.getOrNull() ?: return true
        if (SOUTHERN_PREFIXES.any { zoneId.startsWith(it) }) return false
        return zoneId !in SOUTHERN_ZONES
    }

    private companion object {
        val SOUTHERN_PREFIXES = listOf(
            "Australia/",
            "Antarctica/",
            "America/Argentina/",
            "Brazil/",
            "Chile/"
        )

        val SOUTHERN_ZONES = setOf(
            "NZ", "NZ-CHAT",
            // Southern America
            "America/Araguaina", "America/Asuncion", "America/Bahia", "America/Belem",
            "America/Buenos_Aires", "America/Campo_Grande", "America/Catamarca",
            "America/Cordoba", "America/Coyhaique", "America/Cuiaba", "America/Eirunepe",
            "America/Fortaleza", "America/Guayaquil", "America/Jujuy", "America/La_Paz",
            "America/Lima", "America/Maceio", "America/Manaus", "America/Mendoza",
            "America/Montevideo", "America/Noronha", "America/Porto_Acre",
            "America/Porto_Velho", "America/Punta_Arenas", "America/Recife",
            "America/Rio_Branco", "America/Rosario", "America/Santarem",
            "America/Santiago", "America/Sao_Paulo",
            // Southern Africa
            "Africa/Blantyre", "Africa/Brazzaville", "Africa/Bujumbura",
            "Africa/Dar_es_Salaam", "Africa/Gaborone", "Africa/Harare",
            "Africa/Johannesburg", "Africa/Kigali", "Africa/Kinshasa",
            "Africa/Libreville", "Africa/Luanda", "Africa/Lubumbashi",
            "Africa/Lusaka", "Africa/Maputo", "Africa/Maseru", "Africa/Mbabane",
            "Africa/Nairobi", "Africa/Windhoek",
            // Southern Pacific / Oceania
            "Pacific/Apia", "Pacific/Auckland", "Pacific/Bougainville",
            "Pacific/Chatham", "Pacific/Easter", "Pacific/Efate", "Pacific/Enderbury",
            "Pacific/Fakaofo", "Pacific/Fiji", "Pacific/Funafuti", "Pacific/Galapagos",
            "Pacific/Gambier", "Pacific/Guadalcanal", "Pacific/Kanton", "Pacific/Marquesas",
            "Pacific/Nauru", "Pacific/Niue", "Pacific/Norfolk", "Pacific/Noumea",
            "Pacific/Pago_Pago", "Pacific/Pitcairn", "Pacific/Port_Moresby",
            "Pacific/Rarotonga", "Pacific/Tahiti", "Pacific/Tongatapu", "Pacific/Wallis",
            // Southern Indian / Atlantic / Asia
            "Indian/Antananarivo", "Indian/Chagos", "Indian/Christmas", "Indian/Cocos",
            "Indian/Comoro", "Indian/Kerguelen", "Indian/Mahe", "Indian/Mauritius",
            "Indian/Mayotte", "Indian/Reunion",
            "Atlantic/Falkland", "Atlantic/South_Georgia", "Atlantic/St_Helena",
            "Asia/Dili", "Asia/Jakarta", "Asia/Jayapura", "Asia/Makassar", "Asia/Pontianak"
        )
    }
}
