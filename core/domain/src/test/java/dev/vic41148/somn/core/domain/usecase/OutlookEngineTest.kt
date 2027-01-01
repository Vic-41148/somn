package dev.vic41148.somn.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.domain.model.DebtLevel
import dev.vic41148.somn.core.domain.model.DebtTrend
import dev.vic41148.somn.core.domain.model.SleepDebt
import org.junit.Test

class OutlookEngineTest {

    private fun readiness(zone: ReadinessZone) = ReadinessResult(
        score = 80, zone = zone, contributors = emptyList(), nightsUsed = 7, isCalibrated = true
    )

    private fun debt() = SleepDebt(
        totalDebtMinutes = 90, trend = DebtTrend.IMPROVING,
        level = DebtLevel.MILD, dailyBreakdown = emptyList()
    )

    @Test
    fun `null readiness never returns blank morning`() {
        val s = buildOutlook(null, null, null, isMorning = true)
        assertThat(s).isNotEmpty()
    }

    @Test
    fun `null readiness never returns blank evening`() {
        val s = buildOutlook(null, null, null, isMorning = false)
        assertThat(s).isNotEmpty()
    }

    @Test
    fun `morning READY names the zone and the advice`() {
        val s = buildOutlook(readiness(ReadinessZone.READY), debt(), null, isMorning = true)
        assertThat(s).contains("primed")
        assertThat(s).contains("push")
    }

    @Test
    fun `morning REST advises rest`() {
        val s = buildOutlook(readiness(ReadinessZone.REST), debt(), null, isMorning = true)
        assertThat(s).contains("Recovery day")
        assertThat(s).contains("light")
    }

    @Test
    fun `correlation insight is appended when present`() {
        val insight = "Late caffeine adds 20 min to your onset."
        val s = buildOutlook(readiness(ReadinessZone.STEADY), debt(), insight, isMorning = true)
        assertThat(s).contains(insight)
    }

    @Test
    fun `evening uses recovery hint when present`() {
        val s = buildOutlook(readiness(ReadinessZone.STEADY), debt(), null, 30, isMorning = false)
        assertThat(s).contains("30 extra minutes")
    }

    @Test
    fun `evening without hint falls back to consistency line`() {
        val s = buildOutlook(readiness(ReadinessZone.STEADY), null, null, null, isMorning = false)
        assertThat(s).contains("consistent bedtime")
    }

    @Test
    fun `rest mode reframes the morning copy`() {
        val s = buildOutlook(readiness(ReadinessZone.READY), debt(), null, isMorning = true, restMode = true)
        assertThat(s).contains("Rest Mode is on")
        assertThat(s).contains("streak")
    }

    @Test
    fun `luteal coaching appends to morning copy`() {
        val s = buildOutlook(
            readiness(ReadinessZone.STEADY), debt(), null,
            isMorning = true, cycleCoaching = "Luteal phase: test coaching."
        )
        assertThat(s).contains("Luteal phase: test coaching.")
    }

    @Test
    fun `evening copy ignores cycle coaching`() {
        val s = buildOutlook(
            readiness(ReadinessZone.STEADY), null, null, null,
            isMorning = false, cycleCoaching = "Luteal phase: test coaching."
        )
        assertThat(s).doesNotContain("Luteal phase")
    }

    @Test
    fun `high prior-day activity appends push sentence`() {
        val activity = ActivityDeviation(priorDaySteps = 12_000, priorDayActiveMinutes = 60)
        val s = buildOutlook(
            readiness(ReadinessZone.READY), debt(), null, isMorning = true, activity = activity
        )
        assertThat(s).contains("movement backs readiness")
    }

    @Test
    fun `quiet prior-day activity appends nudge sentence`() {
        val activity = ActivityDeviation(priorDaySteps = 1_200, priorDayActiveMinutes = null)
        val s = buildOutlook(
            readiness(ReadinessZone.STEADY), debt(), null, isMorning = true, activity = activity
        )
        assertThat(s).contains("was quiet")
    }

    // ---- Coach template v2 (4.12 F21): labelled grogginess + focus windows ----

    @Test
    fun `grogginess window sentence is labelled with minutes`() {
        val s = buildOutlook(
            readiness(ReadinessZone.READY), debt(), null, isMorning = true,
            grogginessMinutes = 45
        )
        assertThat(s).contains("Grogginess window")
        assertThat(s).contains("45 minutes")
    }

    @Test
    fun `focus window derives from chronotype midpoint`() {
        val s = buildOutlook(
            readiness(ReadinessZone.READY), debt(), null, isMorning = true,
            chronotypeMidpointMinutes = 210 // 03:30 sleep midpoint -> focus 09:30-11:30
        )
        assertThat(s).contains("Focus window")
        assertThat(s).contains("09:30")
        assertThat(s).contains("11:30")
    }

    @Test
    fun `focus window wraps past midnight`() {
        val s = buildOutlook(
            readiness(ReadinessZone.READY), debt(), null, isMorning = true,
            chronotypeMidpointMinutes = 19 * 60 // 19:00 sleep midpoint -> 01:00-03:00
        )
        assertThat(s).contains("01:00")
        assertThat(s).contains("03:00")
    }

    @Test
    fun `coach windows absent by default`() {
        val s = buildOutlook(readiness(ReadinessZone.READY), debt(), null, isMorning = true)
        assertThat(s).doesNotContain("Grogginess window")
        assertThat(s).doesNotContain("Focus window")
    }

    @Test
    fun `coach windows render in russian`() {
        val s = buildOutlook(
            readiness(ReadinessZone.READY), debt(), null, isMorning = true,
            grogginessMinutes = 30,
            chronotypeMidpointMinutes = 240,
            locale = java.util.Locale("ru")
        )
        assertThat(s).contains("Окно вялости")
        assertThat(s).contains("концентрации")
    }

    @Test
    fun `two-process model prediction replaces rough focus heuristic in EN and RU`() {
        val utc = java.time.ZoneId.of("UTC")
        val wake = java.time.LocalDateTime.of(2026, 2, 10, 7, 0).atZone(utc).toInstant().toEpochMilli()
        val session = dev.vic41148.somn.core.domain.model.SleepSession(
            id = 1L,
            startTimeMillis = wake - 8 * 3_600_000L,
            endTimeMillis = wake,
            sleepDurationMinutes = 480,
            isCompleted = true,
            alarmUsed = false
        )
        val prediction = TwoProcessAlertnessUseCase().predict(listOf(session), zone = utc)!!

        val en = buildOutlook(
            readiness(ReadinessZone.READY), debt(), null, isMorning = true,
            twoProcessPrediction = prediction, zone = utc
        )
        val ru = buildOutlook(
            readiness(ReadinessZone.READY), debt(), null, isMorning = true,
            twoProcessPrediction = prediction, zone = utc, locale = java.util.Locale("ru")
        )

        assertThat(en).contains("Model estimate:")
        assertThat(en).contains("siesta dip around")
        assertThat(ru).contains("Оценка по двухпроцессной модели:")
        assertThat(ru).contains("сиесты")
    }

    @Test
    fun `evening copy ignores coach windows`() {
        val s = buildOutlook(
            readiness(ReadinessZone.STEADY), debt(), null, null,
            isMorning = false, grogginessMinutes = 30, chronotypeMidpointMinutes = 90
        )
        assertThat(s).doesNotContain("Grogginess")
        assertThat(s).doesNotContain("Focus window")
    }

    @Test
    fun `inertia window tiers by last night score`() {
        fun session(score: Int, type: dev.vic41148.somn.core.domain.model.SessionType =
            dev.vic41148.somn.core.domain.model.SessionType.MAIN_SLEEP) =
            dev.vic41148.somn.core.domain.model.SleepSession(
                startTimeMillis = 1_767_841_200_000L,
                endTimeMillis = 1_767_870_000_000L,
                sleepDurationMinutes = 480,
                sleepScore = score,
                isCompleted = true,
                sessionType = type
            )

        assertThat(inertiaWindowMinutes(session(40))).isEqualTo(60)
        assertThat(inertiaWindowMinutes(session(60))).isEqualTo(45)
        assertThat(inertiaWindowMinutes(session(90))).isEqualTo(30)
        // Diary scores are duration sub-scores (D13): no inertia claim from them.
        assertThat(
            inertiaWindowMinutes(
                session(40, dev.vic41148.somn.core.domain.model.SessionType.DIARY)
            )
        ).isNull()
        assertThat(inertiaWindowMinutes(null)).isNull()
    }

    @Test
    fun `evening copy ignores activity`() {
        val activity = ActivityDeviation(priorDaySteps = 12_000)
        val s = buildOutlook(
            readiness(ReadinessZone.STEADY), debt(), null, null,
            isMorning = false, activity = activity
        )
        assertThat(s).doesNotContain("readiness")
    }

    @Test
    fun `inertia window returns null when last session is older than 24 hours`() {
        val wake = 1_767_870_000_000L
        val session = dev.vic41148.somn.core.domain.model.SleepSession(
            startTimeMillis = wake - 8 * 3_600_000L,
            endTimeMillis = wake,
            sleepDurationMinutes = 480,
            sleepScore = 60,
            isCompleted = true
        )
        assertThat(inertiaWindowMinutes(session, nowMillis = wake + 12 * 3_600_000L)).isEqualTo(45)
        assertThat(inertiaWindowMinutes(session, nowMillis = wake + 25 * 3_600_000L)).isNull()
    }

    @Test
    fun `isMorningBriefingHour matches shared 4am to 4pm window`() {
        for (h in 0..23) {
            assertThat(isMorningBriefingHour(h)).isEqualTo(h in 4..16)
        }
    }

    @Test
    fun `russian evening recovery hint pluralizes minutes accurately`() {
        val ru = java.util.Locale("ru")
        fun hint(n: Int) = buildOutlook(readiness(ReadinessZone.STEADY), debt(), null, n, isMorning = false, locale = ru)
        assertThat(hint(1)).contains("1 минуту")
        assertThat(hint(2)).contains("2 минуты")
        assertThat(hint(21)).contains("21 минуту")
        assertThat(hint(22)).contains("22 минуты")
        assertThat(hint(78)).contains("78 минут")
    }
}
