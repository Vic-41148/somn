package dev.vic41148.somn.core.domain.usecase

import dev.vic41148.somn.core.domain.model.HabitEntry
import dev.vic41148.somn.core.domain.model.HabitLog
import dev.vic41148.somn.core.domain.model.SleepSession
import java.time.ZoneId
import java.util.Locale
import kotlin.math.sqrt

/**
 * Computes Pearson correlation between lifestyle habits and sleep quality metrics.
 *
 * Each of the 4 correlations is calculated independently:
 *   1. Caffeine (after 14:00) → sleep onset latency (longer = worse)
 *   2. Alcohol units       → sleep efficiency (lower = worse)
 *   3. Stress level        → wake events (more = worse)
 *   4. Exercise that day   → sleep score (higher = better)
 *
 * Requires a minimum of [MIN_DATA_POINTS] paired data points for statistical validity.
 * Returns null for any correlation that lacks sufficient data. Below
 * [CorrelationConfidence.MEDIUM] (14 paired nights) insights use cautious
 * early-pattern wording with no causal claims, because small-sample r values are
 * too unstable to state as findings.
 */
class CorrelationUseCase {

    companion object {
        const val MIN_DATA_POINTS = 7
    }

    /**
     * @param sessions  All completed sleep sessions (each provides the outcome metrics).
     * @param habitLogs All habit logs (each provides the predictor variables, matched by date).
     */
    fun calculate(
        sessions: List<SleepSession>,
        habitLogs: List<HabitLog>,
        sessionIdsWithEpochs: Set<Long> = emptySet()
    ): CorrelationReport {
        // Bucket completed sessions by SleepDay.wakeDay() so pre-midnight bedtimes (e.g.
        // 23:00 on May 1 waking 07:00 May 2 -> wakeDay May 2) pair cleanly with wakeDay - 1
        // (May 1 afternoon/evening habits), and pick the longest main sleep if a day has two (F-16).
        val longestFirst = compareBy<SleepSession> { it.sleepDurationMinutes }
            .thenBy { it.endTimeMillis }
        val zone = ZoneId.systemDefault()
        val sessionByDate = sessions
            .filter { it.isCompleted }
            .groupBy { it.wakeDay(zone) }
            .mapValues { (_, daySessions) -> daySessions.maxWithOrNull(longestFirst)!! }

        // Index: date → list of HabitLog
        val habitsByDate = habitLogs.groupBy { it.date }

        return CorrelationReport(
            caffeineToOnset = computeCaffeineCorrelation(sessionByDate, habitsByDate, habitLogs, sessionIdsWithEpochs),
            alcoholToEfficiency = computeAlcoholCorrelation(sessionByDate, habitsByDate, habitLogs, sessionIdsWithEpochs),
            stressToWakes = computeStressCorrelation(sessionByDate, habitsByDate),
            exerciseToScore = computeExerciseCorrelation(sessionByDate, habitsByDate, habitLogs, sessionIdsWithEpochs)
        )
    }

    // ---- Individual correlations ----

    /** Late caffeine (after 14:00) → sleep onset latency minutes. */
    private fun computeCaffeineCorrelation(
        sessionByDate: Map<java.time.LocalDate, SleepSession>,
        habitsByDate: Map<java.time.LocalDate, List<HabitLog>>,
        allLogs: List<HabitLog>,
        sessionIdsWithEpochs: Set<Long>
    ): CorrelationResult? {
        if (allLogs.none { it.entry is HabitEntry.Caffeine }) return null
        val pairs = sessionByDate.keys.mapNotNull { date ->
            val session = sessionByDate[date] ?: return@mapNotNull null
            // Tracked nights without estimated stages have synthetic 0-minute onset
            // because UNKNOWN epochs count as sleep. Manual/diary (epoch-less) keep user values.
            if (session.hasUnestimatedEfficiency(session.id in sessionIdsWithEpochs)) return@mapNotNull null
            val dayLogs = habitsByDate[date.minusDays(1)] ?: return@mapNotNull null
            val lateCaffeineMg = dayLogs
                .filter { log ->
                    val entry = log.entry
                    entry is HabitEntry.Caffeine && entry.timeOfDay.hour >= 14
                }
                .sumOf { (it.entry as HabitEntry.Caffeine).mg }
                .toFloat()
            Pair(lateCaffeineMg, session.sleepOnsetMinutes.toFloat())
        }

        if (pairs.size < MIN_DATA_POINTS) return null

        val r = pearson(pairs)
        return CorrelationResult(
            factor = "Late Caffeine",
            unit = "mg after 2 PM",
            outcomeMetric = "sleep onset",
            outcomeUnit = "min",
            correlation = r,
            dataPoints = pairs.size,
            insight = buildCaffeineInsight(r, pairs, russian = false),
            russianInsight = buildCaffeineInsight(r, pairs, russian = true),
            higherOutcomeIsBetter = false
        )
    }

    /** Alcohol units → sleep efficiency. */
    private fun computeAlcoholCorrelation(
        sessionByDate: Map<java.time.LocalDate, SleepSession>,
        habitsByDate: Map<java.time.LocalDate, List<HabitLog>>,
        allLogs: List<HabitLog>,
        sessionIdsWithEpochs: Set<Long>
    ): CorrelationResult? {
        if (allLogs.none { it.entry is HabitEntry.Alcohol }) return null
        val pairs = sessionByDate.keys.mapNotNull { date ->
            val session = sessionByDate[date] ?: return@mapNotNull null
            // Diary efficiency is self-reported, not sensor-derived: never a data point here.
            if (!session.countsTowardStageBaselines()) return@mapNotNull null
            if (session.hasUnestimatedEfficiency(session.id in sessionIdsWithEpochs)) return@mapNotNull null
            val dayLogs = habitsByDate[date.minusDays(1)] ?: return@mapNotNull null
            val units = dayLogs
                .sumOf { log ->
                    if (log.entry is HabitEntry.Alcohol) log.entry.units.toDouble() else 0.0
                }
                .toFloat()
            Pair(units, session.sleepEfficiency)
        }

        if (pairs.size < MIN_DATA_POINTS) return null

        val r = pearson(pairs)
        return CorrelationResult(
            factor = "Alcohol",
            unit = "units",
            outcomeMetric = "sleep efficiency",
            outcomeUnit = "%",
            correlation = r,
            dataPoints = pairs.size,
            insight = buildAlcoholInsight(r, pairs, russian = false),
            russianInsight = buildAlcoholInsight(r, pairs, russian = true),
            higherOutcomeIsBetter = true
        )
    }

    /** Stress level → wake events. */
    private fun computeStressCorrelation(
        sessionByDate: Map<java.time.LocalDate, SleepSession>,
        habitsByDate: Map<java.time.LocalDate, List<HabitLog>>
    ): CorrelationResult? {
        val pairs = sessionByDate.keys.mapNotNull { date ->
            val session = sessionByDate[date] ?: return@mapNotNull null
            val stressEntry = habitsByDate[date.minusDays(1)]
                ?.mapNotNull { if (it.entry is HabitEntry.Stress) it.entry else null }
                ?.maxByOrNull { it.level }  // take peak stress for the day
            val stressLevel = stressEntry?.level?.toFloat() ?: return@mapNotNull null
            Pair(stressLevel, session.wakeEvents.toFloat())
        }

        if (pairs.size < MIN_DATA_POINTS) return null

        val r = pearson(pairs)
        return CorrelationResult(
            factor = "Stress",
            unit = "level (1-5)",
            outcomeMetric = "wake events",
            outcomeUnit = "count",
            correlation = r,
            dataPoints = pairs.size,
            insight = buildStressInsight(r, pairs, russian = false),
            russianInsight = buildStressInsight(r, pairs, russian = true),
            higherOutcomeIsBetter = false
        )
    }

    /** Exercise duration × intensity → sleep score. */
    private fun computeExerciseCorrelation(
        sessionByDate: Map<java.time.LocalDate, SleepSession>,
        habitsByDate: Map<java.time.LocalDate, List<HabitLog>>,
        allLogs: List<HabitLog>,
        sessionIdsWithEpochs: Set<Long>
    ): CorrelationResult? {
        if (allLogs.none { it.entry is HabitEntry.Exercise }) return null
        val pairs = sessionByDate.keys.mapNotNull { date ->
            val session = sessionByDate[date] ?: return@mapNotNull null
            // Diary scores are synthetic duration sub-scores, not sensor scores.
            if (!session.countsTowardStageBaselines()) return@mapNotNull null
            if (session.hasUnestimatedEfficiency(session.id in sessionIdsWithEpochs) || session.sleepScore <= 0) {
                return@mapNotNull null
            }
            val prevLogs = habitsByDate[date.minusDays(1)] ?: return@mapNotNull null
            val exerciseMinutes = prevLogs
                .sumOf { log ->
                    if (log.entry is HabitEntry.Exercise) log.entry.durationMinutes.toDouble() else 0.0
                }
                .toFloat()
            Pair(exerciseMinutes, session.sleepScore.toFloat())
        }

        if (pairs.size < MIN_DATA_POINTS) return null

        val r = pearson(pairs)
        return CorrelationResult(
            factor = "Exercise",
            unit = "minutes",
            outcomeMetric = "sleep score",
            outcomeUnit = "pts",
            correlation = r,
            dataPoints = pairs.size,
            insight = buildExerciseInsight(r, pairs, russian = false),
            russianInsight = buildExerciseInsight(r, pairs, russian = true),
            higherOutcomeIsBetter = true
        )
    }

    // ---- Pearson correlation ----

    private fun pearson(pairs: List<Pair<Float, Float>>): Float {
        val n = pairs.size
        val xs = pairs.map { it.first }
        val ys = pairs.map { it.second }

        val meanX = xs.average()
        val meanY = ys.average()

        val numerator = pairs.sumOf { (x, y) -> (x - meanX) * (y - meanY) }
        val denomX = sqrt(xs.sumOf { x -> (x - meanX) * (x - meanX) })
        val denomY = sqrt(ys.sumOf { y -> (y - meanY) * (y - meanY) })

        return if (denomX == 0.0 || denomY == 0.0) 0f
        else (numerator / (denomX * denomY)).toFloat()
    }

    // ---- Insight generators ----

    private fun buildCaffeineInsight(r: Float, pairs: List<Pair<Float, Float>>, russian: Boolean): String {
        val avgWithCaffeine = pairs.filter { it.first > 0 }.map { it.second }.average()
        val avgWithout = pairs.filter { it.first == 0f }.map { it.second }.average()
        val diffMinutes = (avgWithCaffeine - avgWithout).toInt()
        val early = pairs.size < CorrelationConfidence.MEDIUM.minNights
        return when {
            early && r > 0.15f ->
                if (russian) {
                    if (avgWithCaffeine.isFinite() && avgWithout.isFinite() && diffMinutes > 0) {
                        "Ранняя закономерность (${pairs.size} ночей): после позднего кофеина засыпание в среднем было примерно на $diffMinutes мин дольше. Стоит проверить на большем числе ночей."
                    } else {
                        "Ранняя закономерность (${pairs.size} ночей): после позднего кофеина засыпание в среднем было дольше. Стоит проверить на большем числе ночей."
                    }
                } else if (avgWithCaffeine.isFinite() && avgWithout.isFinite() && diffMinutes > 0) {
                    "Early pattern so far (${pairs.size} nights): nights after late caffeine averaged about $diffMinutes min longer sleep onset. Worth testing with more nights."
                } else {
                    "Early pattern so far (${pairs.size} nights): nights after late caffeine averaged longer sleep onset so far. Worth testing with more nights."
                }
            r > 0.3f && avgWithCaffeine.isFinite() && avgWithout.isFinite() ->
                if (russian) "По вашим записям кофеин после 14:00 связан с более долгим засыпанием: примерно на ${(avgWithCaffeine - avgWithout).toInt()} мин."
                else "Caffeine after 2 PM is associated with ${(avgWithCaffeine - avgWithout).toInt()} min longer sleep onset for you."
            r > 0.15f ->
                if (russian) "По вашим записям есть слабая связь между поздним приёмом кофеина и более долгим засыпанием."
                else "There's a mild link between late caffeine and longer sleep onset in your data."
            else ->
                if (russian) "По текущим записям заметной связи между поздним приёмом кофеина и временем засыпания нет."
                else "Late caffeine doesn't appear to significantly affect your sleep onset time."
        }
    }

    private fun buildAlcoholInsight(r: Float, pairs: List<Pair<Float, Float>>, russian: Boolean): String {
        val early = pairs.size < CorrelationConfidence.MEDIUM.minNights
        return when {
            early && r < -0.15f ->
                if (russian) "Ранняя закономерность (${pairs.size} ночей): после алкоголя эффективность сна в среднем была ниже. Стоит проверить на большем числе ночей."
                else "Early pattern so far (${pairs.size} nights): nights with alcohol averaged lower sleep efficiency so far. Worth testing with more nights."
            r < -0.3f ->
                if (russian) "По вашим записям алкоголь связан с заметным снижением эффективности сна."
                else "Alcohol is associated with noticeably lower sleep efficiency in your data."
            r < -0.15f ->
                if (russian) "По вашим записям есть слабая связь между употреблением алкоголя и снижением эффективности сна."
                else "There's a mild negative association between alcohol and your sleep efficiency."
            else ->
                if (russian) "По текущим записям выраженной связи между алкоголем и эффективностью сна нет."
                else "Alcohol doesn't show a strong effect on your sleep efficiency in your current data."
        }
    }

    private fun buildStressInsight(r: Float, pairs: List<Pair<Float, Float>>, russian: Boolean): String {
        val early = pairs.size < CorrelationConfidence.MEDIUM.minNights
        return when {
            early && r > 0.15f ->
                if (russian) "Ранняя закономерность (${pairs.size} ночей): в дни с более высоким стрессом пробуждений в среднем было больше. Стоит проверить на большем числе ночей."
                else "Early pattern so far (${pairs.size} nights): higher-stress days averaged more wake events so far. Worth testing with more nights."
            r > 0.3f ->
                if (russian) "В дни с более высоким стрессом вы чаще просыпались ночью. Попробуйте спокойную подготовку ко сну."
                else "Higher stress days are linked to more wake events in your data. Wind-down practices may help."
            r > 0.15f ->
                if (russian) "По вашим записям есть слабая связь между высоким стрессом днём и беспокойным сном ночью."
                else "There's a mild link between high-stress days and restless nights for you."
            else ->
                if (russian) "По текущим записям выраженной связи между уровнем стресса и сном нет."
                else "Your sleep doesn't appear to be strongly affected by stress levels in your data."
        }
    }

    private fun buildExerciseInsight(r: Float, pairs: List<Pair<Float, Float>>, russian: Boolean): String {
        val early = pairs.size < CorrelationConfidence.MEDIUM.minNights
        return when {
            early && r > 0.15f ->
                if (russian) "Ранняя закономерность (${pairs.size} ночей): в дни с физической нагрузкой оценки сна в среднем были выше. Стоит проверить на большем числе ночей."
                else "Early pattern so far (${pairs.size} nights): exercise days averaged higher sleep scores so far. Worth testing with more nights."
            r > 0.3f ->
                if (russian) "В дни с физической нагрузкой ваши оценки сна в среднем выше."
                else "Days with exercise are associated with higher sleep scores for you. Keep it up!"
            r > 0.15f ->
                if (russian) "По вашим записям есть слабая положительная связь между физической нагрузкой и качеством сна."
                else "Exercise shows a mild positive link with your sleep quality."
            else ->
                if (russian) "По текущим записям выраженной связи между временем или длительностью нагрузки и оценками сна нет."
                else "Exercise timing and duration haven't shown a strong pattern with your sleep scores yet."
        }
    }
}

/** Result for a single lifestyle → sleep metric correlation. */
data class CorrelationResult(
    val factor: String,
    val unit: String,
    val outcomeMetric: String,
    val outcomeUnit: String,
    /** Pearson r (-1.0 to 1.0). */
    val correlation: Float,
    val dataPoints: Int,
    val insight: String,
    val russianInsight: String = insight,
    val higherOutcomeIsBetter: Boolean = true
) {
    fun insightFor(locale: Locale): String = if (locale.language == "ru") russianInsight else insight

    /** How settled this read is, given how many nights it was computed from. */
    val confidence: CorrelationConfidence get() = CorrelationConfidence.from(dataPoints)
    val strength: CorrelationStrength get() = when {
        kotlin.math.abs(correlation) < 0.15f -> CorrelationStrength.NONE
        kotlin.math.abs(correlation) < 0.3f -> CorrelationStrength.MILD
        kotlin.math.abs(correlation) < 0.5f -> CorrelationStrength.MODERATE
        else -> CorrelationStrength.STRONG
    }
    val isPositive: Boolean get() = correlation >= 0
    /** True when the observed direction helps sleep quality (considers outcome polarity, F-16). */
    val isFavorable: Boolean get() = if (higherOutcomeIsBetter) correlation >= 0f else correlation <= 0f
}

enum class CorrelationStrength(val displayName: String) {
    NONE("No link"),
    MILD("Mild link"),
    MODERATE("Moderate link"),
    STRONG("Strong link")
}

/**
 * Statistical confidence of a correlation result, scaled by sample size. Distinct from
 * [CorrelationStrength] (which describes the magnitude of the effect): a "STRONG" r computed
 * from 7 nights is still an early, tentative read, while the same r from 30+ nights is far
 * more settled. Small-sample Pearson coefficients carry very wide confidence intervals, so
 * this qualifier exists so the UI never presents a bare-minimum finding as a settled one.
 */
enum class CorrelationConfidence(val displayName: String, val minNights: Int) {
    /** 7-13 nights, above the data floor but statistically underpowered. It may flip with a few more nights. */
    LOW("Low confidence", 7),
    /** 14-29 nights, two to four weeks of paired data. The pattern is visible but not yet stable. */
    MEDIUM("Medium confidence", 14),
    /** 30+ nights, a month or more. Close to the point where small-to-moderate effects become distinguishable from noise. */
    HIGH("High confidence", 30);

    companion object {
        fun from(dataPoints: Int): CorrelationConfidence = when {
            dataPoints < MEDIUM.minNights -> LOW
            dataPoints < HIGH.minNights -> MEDIUM
            else -> HIGH
        }
    }
}

/** All four lifestyle correlations bundled. */
data class CorrelationReport(
    val caffeineToOnset: CorrelationResult?,       // null if insufficient data
    val alcoholToEfficiency: CorrelationResult?,
    val stressToWakes: CorrelationResult?,
    val exerciseToScore: CorrelationResult?
) {
    val hasAnyData: Boolean get() =
        caffeineToOnset != null || alcoholToEfficiency != null ||
        stressToWakes != null || exerciseToScore != null

    val availableCorrelations: List<CorrelationResult> get() =
        listOfNotNull(caffeineToOnset, alcoholToEfficiency, stressToWakes, exerciseToScore)
}
