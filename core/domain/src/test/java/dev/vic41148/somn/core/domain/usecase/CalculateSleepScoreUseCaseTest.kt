package dev.vic41148.somn.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.domain.model.BiologicalSex
import dev.vic41148.somn.core.domain.model.Chronotype
import dev.vic41148.somn.core.domain.model.LifeStage
import dev.vic41148.somn.core.domain.model.MenstrualCyclePhase
import dev.vic41148.somn.core.domain.model.NeurodivergentProfile
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.model.UserProfile
import org.junit.Test
import java.time.LocalDate

class CalculateSleepScoreUseCaseTest {

    private val useCase = CalculateSleepScoreUseCase()

    private fun session(
        sleepDurationMinutes: Int = 480,
        sleepEfficiency: Float = 95f,
        deepSleepPercent: Float = 20f,
        wakeEvents: Int = 0
    ) = SleepSession(
        startTimeMillis = 0L,
        sleepDurationMinutes = sleepDurationMinutes,
        sleepEfficiency = sleepEfficiency,
        deepSleepPercent = deepSleepPercent,
        wakeEvents = wakeEvents,
        isCompleted = true
    )

    private fun profile(
        dateOfBirth: LocalDate? = null,
        lifeStage: LifeStage = LifeStage.DEFAULT,
        pregnancyTrimester: Int? = null,
        chronotype: Chronotype = Chronotype.UNKNOWN,
        adhdMode: Boolean = false
    ) = UserProfile(
        dateOfBirth = dateOfBirth,
        biologicalSex = BiologicalSex.NOT_SPECIFIED,
        lifeStage = lifeStage,
        chronotype = chronotype,
        neurodivergentProfile = NeurodivergentProfile(adhdMode = adhdMode),
        pregnancyTrimester = pregnancyTrimester
    )

    // ---- invoke(), no profile ----

    @Test
    fun invoke_perfectNight_scoresNinetyNine() {
        // duration=100, efficiency=100, deepSleep=100, wakeEvents=100, consistency=96 (10min variance)
        // 100*.25 + 100*.20 + 100*.20 + 96*.20 + 100*.15 = 99.2 -> truncated to 99
        val score = useCase(session(), efficiencyAndStagesEstimated = true, averageBedtimeVarianceMinutes = 10f)
        assertThat(score.totalScore).isEqualTo(99)
        assertThat(score.explanation).isEqualTo("Great night! All your sleep metrics look healthy.")
    }

    @Test
    fun invoke_poorNight_scoresTwentyFive() {
        val poorSession = session(
            sleepDurationMinutes = 180,
            sleepEfficiency = 50f,
            deepSleepPercent = 5f,
            wakeEvents = 6
        )
        val score = useCase(poorSession, efficiencyAndStagesEstimated = true, averageBedtimeVarianceMinutes = 90f)
        assertThat(score.totalScore).isEqualTo(25)
    }

    @Test
    fun invoke_totalScore_isClampedToZeroToHundredRange() {
        val extremeSession = session(
            sleepDurationMinutes = 0,
            sleepEfficiency = 0f,
            deepSleepPercent = 0f,
            wakeEvents = 50
        )
        val score = useCase(extremeSession, efficiencyAndStagesEstimated = true, averageBedtimeVarianceMinutes = 500f)
        assertThat(score.totalScore).isAtLeast(0)
        assertThat(score.totalScore).isAtMost(100)
    }

    @Test
    fun invoke_massiveOversleep_isPenalizedNotPerfect() {
        // 16h against an 8h target (ratio 2.0) used to fall through to the same formula as
        // near-target sleep and get coerced to a perfect 100, the oversleep branch was
        // unreachable. It must now score no higher than the oversleep floor of 60.
        val oversleptSession = session(sleepDurationMinutes = 960)
        val score = useCase(oversleptSession, efficiencyAndStagesEstimated = true, averageBedtimeVarianceMinutes = 10f)
        assertThat(score.durationScore).isEqualTo(60)
    }

    /**
     * Deliberately mediocre (not perfect) session so raw score has headroom below 100,
     * otherwise adjustedScore's final coerceIn(0,100) silently clips the very adjustment
     * deltas these tests exist to verify. Raw score works out to 79 (see calculateWithProfile
     * default-profile math below), leaving room for adjustments up to the +20 cap.
     */
    private fun moderateSession() = session(
        sleepDurationMinutes = 480,
        sleepEfficiency = 70f,
        deepSleepPercent = 10f,
        wakeEvents = 0
    )

    // ---- calculateWithProfile(), biological adjustments ----

    @Test
    fun calculateWithProfile_noTriggeredAdjustments_adjustedEqualsRaw() {
        val neutralProfile = profile(dateOfBirth = LocalDate.now().minusYears(25))
        val result = useCase.calculateWithProfile(session(), neutralProfile, efficiencyAndStagesEstimated = true)
        assertThat(result.adjustmentReasons).isEmpty()
        assertThat(result.adjustedScore).isEqualTo(result.rawScore)
    }

    @Test
    fun calculateWithProfile_ageCalibratedDeepSleep_addsThreePoints() {
        val olderProfile = profile(dateOfBirth = LocalDate.now().minusYears(60))
        // deepSleepTargetPercent for age 56-75 is 12.5, band is target*0.7..target*1.3 = 8.75..16.25
        val matchingSession = session(deepSleepPercent = 12f)
        val result = useCase.calculateWithProfile(matchingSession, olderProfile, efficiencyAndStagesEstimated = true)
        assertThat(result.adjustmentReasons).hasSize(1)
        assertThat(result.adjustmentReasons.single().adjustment).isEqualTo(3)
        assertThat(result.adjustedScore - result.rawScore).isEqualTo(3)
    }

    @Test
    fun calculateWithProfile_pregnancyThirdTrimester_addsTenPoints() {
        val pregnantProfile = profile(lifeStage = LifeStage.PREGNANT, pregnancyTrimester = 3)
        val result = useCase.calculateWithProfile(moderateSession(), pregnantProfile, efficiencyAndStagesEstimated = true)
        assertThat(result.adjustmentReasons).hasSize(1)
        assertThat(result.adjustmentReasons.single().adjustment).isEqualTo(10)
        assertThat(result.adjustedScore - result.rawScore).isEqualTo(10)
    }

    @Test
    fun calculateWithProfile_postpartum_addsEightPointsUnconditionally() {
        val postpartumProfile = profile(lifeStage = LifeStage.POSTPARTUM)
        val result = useCase.calculateWithProfile(moderateSession(), postpartumProfile, efficiencyAndStagesEstimated = true)
        assertThat(result.adjustmentReasons).hasSize(1)
        assertThat(result.adjustedScore - result.rawScore).isEqualTo(8)
    }

    @Test
    fun calculateWithProfile_menopauseWithFrequentWaking_addsSixPoints() {
        val menopauseProfile = profile(lifeStage = LifeStage.MENOPAUSE)
        val result = useCase.calculateWithProfile(
            moderateSession().copy(wakeEvents = 4), menopauseProfile, efficiencyAndStagesEstimated = true
        )
        assertThat(result.adjustmentReasons).hasSize(1)
        assertThat(result.adjustedScore - result.rawScore).isEqualTo(6)
    }

    @Test
    fun calculateWithProfile_menopauseWithFewWakes_noBonusApplied() {
        val menopauseProfile = profile(lifeStage = LifeStage.MENOPAUSE)
        val result = useCase.calculateWithProfile(
            moderateSession().copy(wakeEvents = 2), menopauseProfile, efficiencyAndStagesEstimated = true
        )
        assertThat(result.adjustmentReasons).isEmpty()
        assertThat(result.adjustedScore).isEqualTo(result.rawScore)
    }

    @Test
    fun calculateWithProfile_totalAdjustment_isCappedAtTwentyPoints() {
        // Pregnancy T3 (+10) + ADHD evening chronotype (+3) + menstrual cyclePhase (+8) = 21 raw, capped to 20.
        // ADHD's own leniency also raises the consistency sub-score, so this uses a lower-still
        // baseline than moderateSession() to keep rawScore + 20 safely clear of the 100 ceiling.
        val lowSession = session(
            sleepDurationMinutes = 480,
            sleepEfficiency = 50f,
            deepSleepPercent = 0f,
            wakeEvents = 0
        )
        val stackedProfile = profile(
            lifeStage = LifeStage.PREGNANT,
            pregnancyTrimester = 3,
            chronotype = Chronotype.DEFINITE_EVENING,
            adhdMode = true
        )
        val result = useCase.calculateWithProfile(
            lowSession,
            stackedProfile,
            efficiencyAndStagesEstimated = true,
            cyclePhase = MenstrualCyclePhase.MENSTRUAL
        )
        assertThat(result.adjustmentReasons).hasSize(3)
        assertThat(result.adjustmentReasons.sumOf { it.adjustment }).isEqualTo(21)
        assertThat(result.adjustedScore - result.rawScore).isEqualTo(20)
    }

    @Test
    fun calculateWithProfile_adhdConsistencyLeniency_scoresHigherThanWithoutAdhd() {
        // 20min variance: ADHD leniency (1.5x) keeps it in the top consistency bucket,
        // non-ADHD does not, isolates the leniency branch since every other sub-score is identical.
        val baseSession = session()
        val adhdResult = useCase.calculateWithProfile(
            baseSession, profile(adhdMode = true), efficiencyAndStagesEstimated = true, averageBedtimeVarianceMinutes = 20f
        )
        val nonAdhdResult = useCase.calculateWithProfile(
            baseSession, profile(adhdMode = false), efficiencyAndStagesEstimated = true, averageBedtimeVarianceMinutes = 20f
        )
        assertThat(adhdResult.rawScore - nonAdhdResult.rawScore).isEqualTo(1)
    }

    @Test
    fun scoreForSession_usesProfileTargetsWhenProfilePresent() {
        val shortTargetProfile = UserProfile(targetSleepHours = 6.0f)
        val sixHourSession = session(sleepDurationMinutes = 360)
        val withProfile = useCase.scoreForSession(sixHourSession, shortTargetProfile, efficiencyAndStagesEstimated = true)
        val withoutProfile = useCase.scoreForSession(sixHourSession, profile = null, efficiencyAndStagesEstimated = true)
        assertThat(withProfile).isGreaterThan(withoutProfile)
    }

    @Test
    fun scoreDetailsForSession_reflectsProfileAdjustmentsInTotalScoreAndExplanation() {
        val pregnant = profile(lifeStage = LifeStage.PREGNANT, pregnancyTrimester = 3)
        val details = useCase.scoreDetailsForSession(moderateSession(), pregnant, efficiencyAndStagesEstimated = true)
        val baseline = useCase.invoke(moderateSession(), efficiencyAndStagesEstimated = true)
        assertThat(details.totalScore).isEqualTo(useCase.calculateWithProfile(moderateSession(), pregnant, efficiencyAndStagesEstimated = true).adjustedScore)
        assertThat(details.totalScore).isGreaterThan(baseline.totalScore)
    }

    // ---- Honest scoring when efficiency and stages are not estimated ----

    @Test
    fun invoke_unestimated_renormalizesRemainingWeightsOverSixtyAndIgnoresEfficiencyAndDeep() {
        // Perfect remaining factors: dur=100, cons=100 (variance 0), wake=100 -> (2500+2000+1500)/60 = 100
        val perfectFlat = session(sleepDurationMinutes = 480, sleepEfficiency = 0f, deepSleepPercent = 0f, wakeEvents = 0)
        val perfectFlatAlt = session(sleepDurationMinutes = 480, sleepEfficiency = 100f, deepSleepPercent = 20f, wakeEvents = 0)

        val scoreA = useCase(perfectFlat, efficiencyAndStagesEstimated = false, averageBedtimeVarianceMinutes = 0f)
        val scoreB = useCase(perfectFlatAlt, efficiencyAndStagesEstimated = false, averageBedtimeVarianceMinutes = 0f)
        assertThat(scoreA.totalScore).isEqualTo(100)
        assertThat(scoreB.totalScore).isEqualTo(100)
        assertThat(scoreA.efficiencyScore).isEqualTo(0)
        assertThat(scoreA.deepSleepScore).isEqualTo(0)

        // Moderate: dur=100, cons=79 (30m variance hits the <45 bucket), wake=75 (2 wakes) -> 86
        val modFlat = session(sleepDurationMinutes = 480, sleepEfficiency = 100f, deepSleepPercent = 0f, wakeEvents = 2)
        val modScore = useCase(modFlat, efficiencyAndStagesEstimated = false, averageBedtimeVarianceMinutes = 30f)
        assertThat(modScore.consistencyScore).isEqualTo(79)
        assertThat(modScore.totalScore).isEqualTo(86)

        // Poor: dur=24 (180m), cons=10 (90m var), wake=20 (6 wakes) -> (600+200+300)/60 = 18
        val poorFlat = session(sleepDurationMinutes = 180, sleepEfficiency = 100f, deepSleepPercent = 0f, wakeEvents = 6)
        val poorScore = useCase(poorFlat, efficiencyAndStagesEstimated = false, averageBedtimeVarianceMinutes = 90f)
        assertThat(poorScore.totalScore).isEqualTo(18)
    }

    @Test
    fun invoke_unestimated_explanationsNeverNameDroppedComponentsInEnOrRu() {
        val tiers = listOf(
            session(sleepDurationMinutes = 480, sleepEfficiency = 0f, deepSleepPercent = 0f, wakeEvents = 0) to 10f,
            session(sleepDurationMinutes = 360, sleepEfficiency = 0f, deepSleepPercent = 0f, wakeEvents = 2) to 30f,
            session(sleepDurationMinutes = 240, sleepEfficiency = 0f, deepSleepPercent = 0f, wakeEvents = 4) to 50f,
            session(sleepDurationMinutes = 120, sleepEfficiency = 0f, deepSleepPercent = 0f, wakeEvents = 8) to 90f
        )
        for ((s, variance) in tiers) {
            val score = useCase(s, efficiencyAndStagesEstimated = false, averageBedtimeVarianceMinutes = variance)
            val en = score.explanation.lowercase()
            val ru = score.russianExplanation.lowercase()
            assertThat(en).doesNotContain("efficiency")
            assertThat(en).doesNotContain("deep sleep")
            assertThat(ru).doesNotContain("эффективность")
            assertThat(ru).doesNotContain("глубокий сон")
        }
    }

    @Test
    fun calculateWithProfile_unestimated_renormalizesAndSkipsAgeDeepSleepAdjustment() {
        val olderProfile = profile(dateOfBirth = LocalDate.now().minusYears(60))
        // deep=12% would trigger +3 age-calibrated deep sleep if estimated, must NOT when unestimated
        val flat = session(sleepDurationMinutes = 480, sleepEfficiency = 100f, deepSleepPercent = 12f, wakeEvents = 0)
        val result = useCase.calculateWithProfile(
            flat, olderProfile, efficiencyAndStagesEstimated = false, averageBedtimeVarianceMinutes = 0f
        )
        assertThat(result.rawScore).isEqualTo(100)
        assertThat(result.adjustmentReasons).isEmpty()
        assertThat(result.explanation.lowercase()).doesNotContain("deep sleep")
        assertThat(result.explanation.lowercase()).doesNotContain("efficiency")
        assertThat(result.russianExplanation.lowercase()).doesNotContain("глубокий сон")
        assertThat(result.russianExplanation.lowercase()).doesNotContain("эффективность")

        val pregnantProfile = profile(lifeStage = LifeStage.PREGNANT, pregnancyTrimester = 3)
        // dur=100, cons=80 (30m var), wake=100 -> (2500+1600+1500)/60 = 93 -> +10 capped at 100; try shorter duration
        val modFlat = session(sleepDurationMinutes = 360, sleepEfficiency = 100f, deepSleepPercent = 0f, wakeEvents = 2)
        val details = useCase.scoreDetailsForSession(
            modFlat, pregnantProfile, efficiencyAndStagesEstimated = false, averageBedtimeVarianceMinutes = 30f
        )
        val expectedAdj = useCase.calculateWithProfile(
            modFlat, pregnantProfile, efficiencyAndStagesEstimated = false, averageBedtimeVarianceMinutes = 30f
        )
        assertThat(details.totalScore).isEqualTo(expectedAdj.adjustedScore)
        assertThat(details.efficiencyScore).isEqualTo(0)
        assertThat(details.deepSleepScore).isEqualTo(0)
        assertThat(details.explanation.lowercase()).doesNotContain("deep sleep")
        assertThat(details.explanation.lowercase()).doesNotContain("efficiency")
        assertThat(details.russianExplanation.lowercase()).doesNotContain("глубокий сон")
        assertThat(details.russianExplanation.lowercase()).doesNotContain("эффективность")
    }

    @Test
    fun manualEntry_deepZero_keepsExistingFiveComponentScoreUnchanged() {
        val manual = session(sleepDurationMinutes = 480, sleepEfficiency = 90f, deepSleepPercent = 0f, wakeEvents = 0)
        val score = useCase(manual, efficiencyAndStagesEstimated = true, averageBedtimeVarianceMinutes = 30f)
        // dur=100*0.25 + eff=100*0.20 + deep=0*0.20 + cons=79*0.20 + wake=100*0.15 = 25+20+0+15.8+15 = 75.8 -> 75
        assertThat(score.totalScore).isEqualTo(75)
        assertThat(score.deepSleepScore).isEqualTo(0)
        assertThat(score.efficiencyScore).isEqualTo(100)
    }

    @Test
    fun shiftWork_dropsConsistencyAndRenormalizesOverEightyAndForty() {
        val shiftEstimated = session(
            sleepDurationMinutes = 360,
            sleepEfficiency = 90f,
            deepSleepPercent = 20f,
            wakeEvents = 2
        ).copy(sessionType = dev.vic41148.somn.core.domain.model.SessionType.SHIFT)

        // With 120m bedtime variance, consistency would be 0 if included.
        val scoreEst = useCase(shiftEstimated, efficiencyAndStagesEstimated = true, averageBedtimeVarianceMinutes = 120f)
        assertThat(scoreEst.consistencyScore).isEqualTo(0)
        val expectedEst = (scoreEst.durationScore * 25 + scoreEst.efficiencyScore * 20 +
            scoreEst.deepSleepScore * 20 + scoreEst.wakeEventsScore * 15) / 80
        assertThat(scoreEst.totalScore).isEqualTo(expectedEst)
        assertThat(scoreEst.explanation.lowercase()).doesNotContain("consistency")
        assertThat(scoreEst.russianExplanation.lowercase()).doesNotContain("регулярность")

        val scoreUnest = useCase(shiftEstimated, efficiencyAndStagesEstimated = false, averageBedtimeVarianceMinutes = 120f)
        assertThat(scoreUnest.consistencyScore).isEqualTo(0)
        val expectedUnest = (scoreUnest.durationScore * 25 + scoreUnest.wakeEventsScore * 15) / 40
        assertThat(scoreUnest.totalScore).isEqualTo(expectedUnest)
        assertThat(scoreUnest.explanation.lowercase()).doesNotContain("consistency")
        assertThat(scoreUnest.russianExplanation.lowercase()).doesNotContain("регулярность")

        // Profile path drops consistency identically for SHIFT.
        val prof = profile(adhdMode = false)
        val details = useCase.scoreDetailsForSession(
            shiftEstimated, prof, efficiencyAndStagesEstimated = false, averageBedtimeVarianceMinutes = 120f
        )
        assertThat(details.consistencyScore).isEqualTo(0)
        assertThat(details.totalScore).isEqualTo(expectedUnest)
    }

    // ---- Short-night duration cap, thin-history consistency, explanations & DIARY ----

    @Test
    fun shortUnestimatedNight_111m_staysBelow45WithAndWithoutProfile() {
        val shortFlat = session(
            sleepDurationMinutes = 111,
            sleepEfficiency = 0f,
            deepSleepPercent = 0f,
            wakeEvents = 1
        )

        // Thin history (null variance), no profile -> raw 43 capped to 33.
        val noProfile = useCase(shortFlat, efficiencyAndStagesEstimated = false, averageBedtimeVarianceMinutes = null)
        assertThat(noProfile.consistencyScore).isEqualTo(0)
        assertThat(noProfile.totalScore).isEqualTo(33)
        assertThat(noProfile.totalScore).isLessThan(45)

        // ADHD + evening chronotype (+3 scaled by 111/480 -> +0) -> 33.
        val adhdEvening = profile(chronotype = Chronotype.DEFINITE_EVENING, adhdMode = true)
        val withAdhd = useCase.scoreDetailsForSession(
            shortFlat, adhdEvening, efficiencyAndStagesEstimated = false, averageBedtimeVarianceMinutes = 30f
        )
        assertThat(withAdhd.totalScore).isEqualTo(33)
        assertThat(withAdhd.totalScore).isLessThan(45)

        // Menstrual phase (+8 scaled by 111/480 -> +1) -> 34.
        val withMenstrual = useCase.calculateWithProfile(
            shortFlat,
            profile(),
            efficiencyAndStagesEstimated = false,
            cyclePhase = MenstrualCyclePhase.MENSTRUAL,
            averageBedtimeVarianceMinutes = 30f
        )
        assertThat(withMenstrual.rawScore).isEqualTo(33)
        assertThat(withMenstrual.adjustedScore).isEqualTo(34)
        assertThat(withMenstrual.adjustedScore).isLessThan(45)
    }

    @Test
    fun shortEstimatedNight_120m_isCappedBelow45EvenWithPerfectOtherFactors() {
        val twoHours = session(
            sleepDurationMinutes = 120,
            sleepEfficiency = 95f,
            deepSleepPercent = 20f,
            wakeEvents = 0
        )
        val adhdEvening = profile(chronotype = Chronotype.DEFINITE_EVENING, adhdMode = true)

        val result = useCase.calculateWithProfile(
            twoHours,
            adhdEvening,
            efficiencyAndStagesEstimated = true,
            averageBedtimeVarianceMinutes = 0f
        )
        assertThat(result.rawScore).isEqualTo(35)
        assertThat(result.adjustedScore).isEqualTo(35)
        assertThat(result.adjustedScore).isLessThan(45)
    }

    @Test
    fun normalAndOversleepNights_6hTo11h_areUnchangedByDurationCap() {
        val expectations = listOf(
            360 to 86,
            420 to 93,
            450 to 94,
            480 to 94,
            540 to 93,
            660 to 87
        )
        for ((mins, expectedEst) in expectations) {
            val s = session(sleepDurationMinutes = mins, sleepEfficiency = 90f, deepSleepPercent = 20f, wakeEvents = 1)
            val est = useCase(s, efficiencyAndStagesEstimated = true, averageBedtimeVarianceMinutes = 30f)
            assertThat(est.totalScore).isEqualTo(expectedEst)
        }
    }

    @Test
    fun thinHistory_nullVariance_omitsConsistencyAndExcludesItFromExplanations() {
        val s = session(sleepDurationMinutes = 360, sleepEfficiency = 90f, deepSleepPercent = 20f, wakeEvents = 1)

        val est = useCase(s, efficiencyAndStagesEstimated = true, averageBedtimeVarianceMinutes = null)
        assertThat(est.consistencyScore).isEqualTo(0)
        assertThat(est.totalScore).isEqualTo((est.durationScore * 25 + est.efficiencyScore * 20 + est.deepSleepScore * 20 + est.wakeEventsScore * 15) / 80)
        assertThat(est.explanation.lowercase()).doesNotContain("consistency")
        assertThat(est.russianExplanation.lowercase()).doesNotContain("регулярность")

        val unest = useCase(s, efficiencyAndStagesEstimated = false, averageBedtimeVarianceMinutes = null)
        assertThat(unest.consistencyScore).isEqualTo(0)
        assertThat(unest.totalScore).isEqualTo((unest.durationScore * 25 + unest.wakeEventsScore * 15) / 40)
        assertThat(unest.explanation.lowercase()).doesNotContain("consistency")
        assertThat(unest.russianExplanation.lowercase()).doesNotContain("регулярность")
    }

    @Test
    fun adjustedExplanation_keepsWeakestFactorAndBelow40TierInEnAndRu() {
        // Empty adjustments branch still names weakest factor.
        val noAdj = useCase.calculateWithProfile(
            session(sleepDurationMinutes = 111, wakeEvents = 1),
            profile(),
            efficiencyAndStagesEstimated = false,
            averageBedtimeVarianceMinutes = null
        )
        assertThat(noAdj.adjustedScore).isLessThan(40)
        assertThat(noAdj.explanation.lowercase()).contains("sleep duration")
        assertThat(noAdj.russianExplanation.lowercase()).contains("длительность сна")

        // Non-empty adjustment branch keeps < 40 tier and names weakest factor.
        val withAdj = useCase.calculateWithProfile(
            session(sleepDurationMinutes = 111, wakeEvents = 1),
            profile(),
            efficiencyAndStagesEstimated = false,
            cyclePhase = MenstrualCyclePhase.MENSTRUAL,
            averageBedtimeVarianceMinutes = null
        )
        assertThat(withAdj.adjustedScore).isLessThan(40)
        assertThat(withAdj.explanation.lowercase()).contains("sleep duration")
        assertThat(withAdj.explanation).contains("${withAdj.rawScore}")
        assertThat(withAdj.explanation).contains("${withAdj.adjustedScore}")
        assertThat(withAdj.russianExplanation.lowercase()).contains("длительность сна")
        assertThat(withAdj.russianExplanation.lowercase()).contains("восстановления")
    }

    @Test
    fun diaryScoreDetails_preservesStoredScoreAndNeverNamesSensorComponents() {
        val diary = session(
            sleepDurationMinutes = 420,
            sleepEfficiency = 90f,
            deepSleepPercent = 0f,
            wakeEvents = 1
        ).copy(
            sessionType = dev.vic41148.somn.core.domain.model.SessionType.DIARY,
            sleepScore = 72,
            moodRating = 4
        )
        val details = useCase.diaryScoreDetails(diary, targetHours = 8.0f)
        assertThat(details.totalScore).isEqualTo(72)
        assertThat(details.efficiencyScore).isEqualTo(0)
        assertThat(details.deepSleepScore).isEqualTo(0)
        assertThat(details.consistencyScore).isEqualTo(0)
        assertThat(details.explanation.lowercase()).contains("diary")
        assertThat(details.explanation.lowercase()).contains("4/5")
        assertThat(details.explanation.lowercase()).doesNotContain("efficiency")
        assertThat(details.explanation.lowercase()).doesNotContain("deep sleep")
        assertThat(details.explanation.lowercase()).doesNotContain("consistency")
        assertThat(details.russianExplanation.lowercase()).contains("дневника")
        assertThat(details.russianExplanation.lowercase()).doesNotContain("эффективность")
        assertThat(details.russianExplanation.lowercase()).doesNotContain("глубокий сон")
    }

    @Test
    fun invoke_unequalDurationAndEfficiency_appliesDistinctWeights() {
        // High duration (100 * 0.25 = 25) + low efficiency (28 * 0.20 = 5.6) + 20 + 20 + 15 = 85.6 -> 85.
        // Swapping weights (0.20 <-> 0.25) would yield 82.
        val highDurLowEff = session(
            sleepDurationMinutes = 480,
            sleepEfficiency = 40f,
            deepSleepPercent = 20f,
            wakeEvents = 0
        )
        val scoreA = useCase(highDurLowEff, efficiencyAndStagesEstimated = true, averageBedtimeVarianceMinutes = 0f)
        assertThat(scoreA.durationScore).isEqualTo(100)
        assertThat(scoreA.efficiencyScore).isEqualTo(28)
        assertThat(scoreA.totalScore).isEqualTo(85)

        // Reverse: low duration (360m = 75% uncapped, score 70 * 0.25 = 17.5) + high efficiency (100 * 0.20 = 20) + 20 + 20 + 15 = 92.5 -> 92.
        // Swapping weights (0.20 <-> 0.25) would yield 94.
        val lowDurHighEff = session(
            sleepDurationMinutes = 360,
            sleepEfficiency = 95f,
            deepSleepPercent = 20f,
            wakeEvents = 0
        )
        val scoreB = useCase(lowDurHighEff, efficiencyAndStagesEstimated = true, averageBedtimeVarianceMinutes = 0f)
        assertThat(scoreB.durationScore).isEqualTo(70)
        assertThat(scoreB.efficiencyScore).isEqualTo(100)
        assertThat(scoreB.totalScore).isEqualTo(92)
    }
}
