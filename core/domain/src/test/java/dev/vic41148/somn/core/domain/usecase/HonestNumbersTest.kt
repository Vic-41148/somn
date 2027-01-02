package dev.vic41148.somn.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.model.SleepStage
import org.json.JSONArray
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

class HonestNumbersTest {

    private val zone: ZoneId = ZoneId.of("UTC")

    private fun epochList(
        count: Int,
        stage: SleepStage,
        magnitude: Float = 0.0005f,
        variability: Float = 0.0001f,
        sessionId: Long = 1L
    ): List<SleepEpoch> = (0 until count).map { i ->
        SleepEpoch(
            sessionId = sessionId,
            timestampMillis = 1_767_841_200_000L + i * EPOCH_DURATION_MS,
            stage = stage,
            movementMagnitude = magnitude,
            movementVariability = variability
        )
    }

    private fun flatUnknownEpochs(sessionId: Long = 1L): List<SleepEpoch> =
        epochList(count = 20, stage = SleepStage.UNKNOWN, magnitude = 0.0005f, sessionId = sessionId)

    private fun preV027FlatLightEpochs(sessionId: Long = 1L): List<SleepEpoch> =
        epochList(count = 20, stage = SleepStage.LIGHT, magnitude = 0.0005f, sessionId = sessionId)

    private fun normalEpochs(sessionId: Long = 2L): List<SleepEpoch> =
        (0 until 20).map { i ->
            val stage = when {
                i < 4 -> SleepStage.DEEP
                i < 8 -> SleepStage.REM
                else -> SleepStage.LIGHT
            }
            SleepEpoch(
                sessionId = sessionId,
                timestampMillis = 1_767_841_200_000L + i * EPOCH_DURATION_MS,
                stage = stage,
                movementMagnitude = if (i % 2 == 0) 0.005f else 0.04f,
                movementVariability = if (i % 2 == 0) 0.002f else 0.02f
            )
        }

    private fun sessionDaysAgo(
        id: Long,
        daysAgo: Long,
        efficiency: Float,
        deep: Float,
        light: Float,
        rem: Float,
        score: Int = 75,
        sessionType: SessionType = SessionType.MAIN_SLEEP
    ): SleepSession {
        val date = LocalDate.now(ZoneId.systemDefault()).minusDays(daysAgo)
        return SleepSession(
            id = id,
            startTimeMillis = date.atTime(23, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
            endTimeMillis = date.plusDays(1).atTime(7, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
            sleepDurationMinutes = 420,
            timeInBedMinutes = 480,
            sleepEfficiency = efficiency,
            sleepScore = score,
            deepSleepPercent = deep,
            lightSleepPercent = light,
            remSleepPercent = rem,
            isCompleted = true,
            timezoneId = "UTC",
            sessionType = sessionType
        )
    }

    // ---- Test 1: Display metrics for flat, partial-coverage, all-awake, manual, normal ----

    @Test
    fun flatTrackedNight_unknownEpochs_displaysDashesForEfficiencyAndStages() {
        val session = sessionDaysAgo(id = 1L, daysAgo = 1, efficiency = 100f, deep = 0f, light = 0f, rem = 0f)
        val epochs = flatUnknownEpochs(sessionId = 1L)

        assertThat(efficiencyNotEstimated(epochs)).isTrue()
        val metrics = sessionDisplayMetrics(session, epochs)
        assertThat(metrics.stagesNotEstimated).isTrue()
        assertThat(metrics.efficiencyNotEstimated).isTrue()
        assertThat(metrics.efficiencyText).isEqualTo("—")
        assertThat(metrics.deepText).isEqualTo("—")
        assertThat(metrics.remText).isEqualTo("—")
        assertThat(metrics.lightText).isEqualTo("—")
    }

    @Test
    fun preV027FlatAllLightNight_displaysDashesForEfficiencyAndStages() {
        val session = sessionDaysAgo(id = 1L, daysAgo = 1, efficiency = 100f, deep = 0f, light = 100f, rem = 0f)
        val epochs = preV027FlatLightEpochs(sessionId = 1L)

        assertThat(efficiencyNotEstimated(epochs)).isTrue()
        val metrics = sessionDisplayMetrics(session, epochs)
        assertThat(metrics.stagesNotEstimated).isTrue()
        assertThat(metrics.efficiencyNotEstimated).isTrue()
        assertThat(metrics.efficiencyText).isEqualTo("—")
        assertThat(metrics.deepText).isEqualTo("—")
    }

    @Test
    fun lowKnownNonAwakeCoverage_belowEightyPercent_marksEfficiencyNotEstimated() {
        // 7 known non-awake + 3 UNKNOWN = 7/10 = 0.70 < 0.80
        val belowThreshold = (0 until 10).map { i ->
            SleepEpoch(
                sessionId = 1L,
                timestampMillis = 1_767_841_200_000L + i * EPOCH_DURATION_MS,
                stage = if (i < 7) SleepStage.LIGHT else SleepStage.UNKNOWN,
                movementMagnitude = if (i % 2 == 0) 0.005f else 0.04f
            )
        }
        assertThat(efficiencyNotEstimated(belowThreshold)).isTrue()

        // 8 known non-awake + 2 UNKNOWN = 8/10 = 0.80 (not < 0.80f)
        val atThreshold = (0 until 10).map { i ->
            SleepEpoch(
                sessionId = 1L,
                timestampMillis = 1_767_841_200_000L + i * EPOCH_DURATION_MS,
                stage = if (i < 8) SleepStage.LIGHT else SleepStage.UNKNOWN,
                movementMagnitude = if (i % 2 == 0) 0.005f else 0.04f
            )
        }
        assertThat(efficiencyNotEstimated(atThreshold)).isFalse()
    }

    @Test
    fun allAwakeSessionWithEpochs_marksEfficiencyNotEstimatedWithoutNaN() {
        val allAwake = epochList(count = 15, stage = SleepStage.AWAKE, magnitude = 0.25f)
        assertThat(efficiencyNotEstimated(allAwake)).isTrue()
    }

    // ---- Test 6: Manual / diary / no-epoch entries unchanged ----

    @Test
    fun manualAndDiaryNoEpochSessions_keepEfficiencyUnchanged() {
        val manual = sessionDaysAgo(id = 10L, daysAgo = 1, efficiency = 90f, deep = 0f, light = 0f, rem = 0f)
        assertThat(efficiencyNotEstimated(emptyList())).isFalse()
        assertThat(manual.hasUnestimatedEfficiency(hasEpochs = false)).isFalse()

        val metrics = sessionDisplayMetrics(manual, emptyList())
        assertThat(metrics.efficiencyNotEstimated).isFalse()
        assertThat(metrics.efficiencyText).isEqualTo("90%")

        val diary = manual.copy(id = 11L, sessionType = SessionType.DIARY, sleepEfficiency = 85f)
        assertThat(diary.hasUnestimatedEfficiency(hasEpochs = false)).isFalse()
        assertThat(sessionDisplayMetrics(diary, emptyList()).efficiencyText).isEqualTo("85%")
    }

    // ---- Test 7: Normal estimated night unchanged ----

    @Test
    fun normalEstimatedNight_keepsAllMetricsUnchanged() {
        val normal = sessionDaysAgo(id = 2L, daysAgo = 1, efficiency = 92f, deep = 20f, light = 60f, rem = 20f)
        val epochs = normalEpochs(sessionId = 2L)

        assertThat(efficiencyNotEstimated(epochs)).isFalse()
        assertThat(normal.hasUnestimatedEfficiency(hasEpochs = true)).isFalse()

        val metrics = sessionDisplayMetrics(normal, epochs)
        assertThat(metrics.stagesNotEstimated).isFalse()
        assertThat(metrics.efficiencyNotEstimated).isFalse()
        assertThat(metrics.efficiencyText).isEqualTo("92%")
        assertThat(metrics.deepText).isEqualTo("20%")
        assertThat(metrics.remText).isEqualTo("20%")
        assertThat(metrics.lightText).isEqualTo("60%")
    }

    // ---- Test 3: Reports (7/30/365) skip flat tracked nights for efficiency, deep, REM ----

    @Test
    fun summarizeSessionsAndReports_skipFlatTrackedNightsForEfficiencyAndStages() {
        val flat = sessionDaysAgo(id = 1L, daysAgo = 1, efficiency = 100f, deep = 0f, light = 0f, rem = 0f)
        val normal = sessionDaysAgo(id = 2L, daysAgo = 2, efficiency = 84f, deep = 20f, light = 58f, rem = 22f)
        val manual = sessionDaysAgo(id = 3L, daysAgo = 3, efficiency = 90f, deep = 0f, light = 0f, rem = 0f)
        val epochIds = setOf(1L, 2L)

        val mixedSummary = summarizeSessions(listOf(flat, normal, manual), sessionIdsWithEpochs = epochIds)!!
        assertThat(mixedSummary.hasEstimatedEfficiency).isTrue()
        // Efficiency averages normal (84) and manual (90) only — skips flat (100).
        assertThat(mixedSummary.avgEfficiencyPercent).isEqualTo(87)
        assertThat(mixedSummary.avgDeepPercent).isEqualTo(20)
        assertThat(mixedSummary.avgRemPercent).isEqualTo(22)

        for (window in listOf(ReportWindow.WEEK, ReportWindow.MONTH, ReportWindow.YEAR)) {
            val report = buildPeriodReport(listOf(flat, normal, manual), window, sessionIdsWithEpochs = epochIds)
            assertThat(report.summary!!.hasEstimatedEfficiency).isTrue()
            assertThat(report.summary!!.avgEfficiencyPercent).isEqualTo(87)
            assertThat(report.summary!!.avgDeepPercent).isEqualTo(20)
            assertThat(report.summary!!.avgRemPercent).isEqualTo(22)
        }

        val onlyFlatSummary = summarizeSessions(listOf(flat), sessionIdsWithEpochs = setOf(1L))!!
        assertThat(onlyFlatSummary.hasEstimatedEfficiency).isFalse()
        assertThat(onlyFlatSummary.avgDeepPercent).isEqualTo(0)
        assertThat(onlyFlatSummary.avgRemPercent).isEqualTo(0)
    }

    // ---- Exports: CSV, JSON, clinician packet, PDF models ----

    @Test
    fun exportCsv_blanksUnestimatedEfficiencyAndStagesForFlatTrackedNight() {
        val flat = sessionDaysAgo(id = 1L, daysAgo = 1, efficiency = 100f, deep = 0f, light = 0f, rem = 0f)
        val manual = sessionDaysAgo(id = 2L, daysAgo = 2, efficiency = 90f, deep = 0f, light = 0f, rem = 0f)
        val normal = sessionDaysAgo(id = 3L, daysAgo = 3, efficiency = 88.5f, deep = 18.0f, light = 62.0f, rem = 20.0f)

        val rows = ExportCsvUseCase()(listOf(flat, manual, normal), sessionIdsWithEpochs = setOf(1L, 3L))
            .lines()
            .filter { it.isNotBlank() }
            .drop(1)

        val flatCols = rows[0].split(",")
        assertThat(flatCols[4]).isEmpty() // Efficiency blank, not 100.0
        assertThat(flatCols[5]).isEmpty() // Deep blank, not 0.0
        assertThat(flatCols[6]).isEmpty() // Light blank, not 0.0

        val manualCols = rows[1].split(",")
        assertThat(manualCols[4]).isEqualTo("90.0") // Manual keeps efficiency
        assertThat(manualCols[5]).isEmpty() // No estimated stages
        assertThat(manualCols[6]).isEmpty()

        val normalCols = rows[2].split(",")
        assertThat(normalCols[4]).isEqualTo("88.5")
        assertThat(normalCols[5]).isEqualTo("18.0")
        assertThat(normalCols[6]).isEqualTo("62.0")
    }

    @Test
    fun exportJson_writesNotEstimatedForFlatTrackedNight() {
        val flat = sessionDaysAgo(id = 1L, daysAgo = 1, efficiency = 100f, deep = 0f, light = 0f, rem = 0f)
        val manual = sessionDaysAgo(id = 2L, daysAgo = 2, efficiency = 90f, deep = 0f, light = 0f, rem = 0f)
        val normal = sessionDaysAgo(id = 3L, daysAgo = 3, efficiency = 88.5f, deep = 18.0f, light = 62.0f, rem = 20.0f)

        val arr = JSONArray(ExportJsonUseCase()(listOf(flat, manual, normal), sessionIdsWithEpochs = setOf(1L, 3L)))

        val flatObj = arr.getJSONObject(0)
        assertThat(flatObj.getString("sleepEfficiency")).isEqualTo("Not estimated")
        assertThat(flatObj.getString("deepSleepPercent")).isEqualTo("Not estimated")
        assertThat(flatObj.getString("lightSleepPercent")).isEqualTo("Not estimated")
        assertThat(flatObj.getString("remSleepPercent")).isEqualTo("Not estimated")

        val manualObj = arr.getJSONObject(1)
        assertThat(manualObj.getDouble("sleepEfficiency")).isEqualTo(90.0)

        val normalObj = arr.getJSONObject(2)
        assertThat(normalObj.getDouble("sleepEfficiency")).isEqualTo(88.5)
        assertThat(normalObj.getDouble("deepSleepPercent")).isEqualTo(18.0)
        assertThat(normalObj.getDouble("lightSleepPercent")).isEqualTo(62.0)
        assertThat(normalObj.getDouble("remSleepPercent")).isEqualTo(20.0)
    }

    @Test
    fun exportClinicianPacket_blanksUnestimatedEfficiencyInSessionsAndQualityCsv() {
        val flat = sessionDaysAgo(id = 1L, daysAgo = 1, efficiency = 100f, deep = 0f, light = 0f, rem = 0f)
        val manual = sessionDaysAgo(id = 2L, daysAgo = 2, efficiency = 90f, deep = 0f, light = 0f, rem = 0f)
        val normal = sessionDaysAgo(id = 3L, daysAgo = 3, efficiency = 88.5f, deep = 20f, light = 60f, rem = 20f)
        val preV027 = sessionDaysAgo(id = 4L, daysAgo = 4, efficiency = 100f, deep = 0f, light = 100f, rem = 0f)

        val packet = ExportClinicianPacketUseCase().build(
            sessions = listOf(flat, manual, normal, preV027),
            epochsBySessionId = mapOf(
                1L to flatUnknownEpochs(1L),
                3L to normalEpochs(3L),
                4L to preV027FlatLightEpochs(4L)
            ),
            audioBySessionId = emptyMap(),
            zone = zone
        )

        val sessionRows = packet.sessionsCsv.lines().filter { it.isNotBlank() }.drop(1)
            .associateBy { it.substringBefore(",").toLong() }
        val qualityRows = packet.qualityCsv.lines().filter { it.isNotBlank() }.drop(1)
            .associateBy { it.substringBefore(",").toLong() }

        assertThat(sessionRows[1L]!!.split(",")[5]).isEmpty()
        assertThat(qualityRows[1L]!!.split(",")[3]).isEmpty()
        assertThat(sessionRows[4L]!!.split(",")[5]).isEmpty()
        assertThat(qualityRows[4L]!!.split(",")[3]).isEmpty()

        assertThat(sessionRows[2L]!!.split(",")[5]).isEqualTo("90.0")
        assertThat(qualityRows[2L]!!.split(",")[3]).isEqualTo("90.0")
        assertThat(sessionRows[3L]!!.split(",")[5]).isEqualTo("88.5")
        assertThat(qualityRows[3L]!!.split(",")[3]).isEqualTo("88.5")
    }

    @Test
    fun pdfModels_showNotEstimatedEnAndDashRuForFlatTrackedNight() {
        val flat = sessionDaysAgo(id = 1L, daysAgo = 1, efficiency = 100f, deep = 0f, light = 0f, rem = 0f)
        val epochIds = setOf(1L)

        val reportEn = buildPeriodReport(listOf(flat), ReportWindow.WEEK, sessionIdsWithEpochs = epochIds)
        val pdfEn = toReportPdfModel(reportEn, emptyList(), locale = Locale.US)
        val statsEn = pdfEn.sections.first { it.heading == "Sleep summary" }.rows.toMap()
        assertThat(statsEn["Average efficiency"]).isEqualTo("Not estimated")

        val pdfRu = toReportPdfModel(reportEn, emptyList(), locale = Locale("ru"))
        val statsRu = pdfRu.sections.first { it.heading == "Сводка сна" }.rows.toMap()
        assertThat(statsRu["Средняя эффективность"]).isEqualTo("—")

        val clinEn = toClinicianPdfModel(listOf(flat), sessionIdsWithEpochs = epochIds, locale = Locale.US)
        val clinAvgEn = clinEn.sections.first { it.heading == "Summary" }.rows.toMap()
        assertThat(clinAvgEn["Average efficiency"]).isEqualTo("Not estimated")
        val clinRowEn = clinEn.sections.first { it.heading == "30-night summary" }.rows.single().second
        assertThat(clinRowEn).contains("Not estimated")
        assertThat(clinRowEn).doesNotContain("100%")

        val clinRu = toClinicianPdfModel(listOf(flat), sessionIdsWithEpochs = epochIds, locale = Locale("ru"))
        val clinAvgRu = clinRu.sections.first { it.heading == "Сводка" }.rows.toMap()
        assertThat(clinAvgRu["Средняя эффективность"]).isEqualTo("—")
        val clinRowRu = clinRu.sections.first { it.heading == "Сводка за 30 ночей" }.rows.single().second
        assertThat(clinRowRu).contains("—")
        assertThat(clinRowRu).doesNotContain("100%")
    }

    @Test
    fun sessionDisplayMetrics_honorsPhonePlacementAndTrackingMode() {
        val start = 1_767_841_200_000L
        val session = sessionDaysAgo(id = 42L, daysAgo = 1, efficiency = 90f, deep = 20f, light = 60f, rem = 20f)
        // IQR = 0.0015f, p75 = 0.0030f: flat under MATTRESS (1.0x), valid under UNDER_PILLOW (0.55x).
        val epochs = (0 until 20).map { i ->
            SleepEpoch(
                sessionId = 42L,
                timestampMillis = start + i * 30_000L,
                stage = SleepStage.LIGHT,
                movementMagnitude = if (i % 2 == 0) 0.0015f else 0.0030f,
                movementVariability = if (i % 2 == 0) 0.0010f else 0.0020f
            )
        }

        val mattress = sessionDisplayMetrics(
            session = session,
            epochs = epochs,
            mode = dev.vic41148.somn.core.domain.model.TrackingMode.ACCELEROMETER,
            placement = dev.vic41148.somn.core.domain.model.PhonePlacement.MATTRESS
        )
        assertThat(mattress.stagesNotEstimated).isTrue()
        assertThat(mattress.efficiencyNotEstimated).isTrue()
        assertThat(mattress.efficiencyText).isEqualTo("—")

        val underPillow = sessionDisplayMetrics(
            session = session,
            epochs = epochs,
            mode = dev.vic41148.somn.core.domain.model.TrackingMode.ACCELEROMETER,
            placement = dev.vic41148.somn.core.domain.model.PhonePlacement.UNDER_PILLOW
        )
        assertThat(underPillow.stagesNotEstimated).isFalse()
        assertThat(underPillow.efficiencyNotEstimated).isFalse()
        assertThat(underPillow.efficiencyText).isEqualTo("90%")

        val sonar = sessionDisplayMetrics(
            session = session,
            epochs = epochs,
            mode = dev.vic41148.somn.core.domain.model.TrackingMode.SONAR,
            placement = dev.vic41148.somn.core.domain.model.PhonePlacement.UNDER_PILLOW
        )
        assertThat(sonar.stagesNotEstimated).isTrue()
        assertThat(sonar.efficiencyNotEstimated).isTrue()
    }

    @Test
    fun dec28FlatNight_staysWithoutStagesAndDurationNeverExceedsTimeInBed() {
        // 788 epochs spanning 394 minutes: flat resting floor with 8 brief spikes (> 3x rest).
        val start = 1_766_913_420_000L
        val end = start + 394 * 60_000L
        val spikeIndices = setOf(100, 180, 260, 340, 420, 500, 580, 660)
        val epochs = (0 until 788).map { i ->
            val mag = if (i in spikeIndices) 0.0020f else 0.0005f + (i % 3) * 0.0001f
            SleepEpoch(
                sessionId = 28L,
                timestampMillis = start + i * EPOCH_DURATION_MS,
                stage = SleepStage.LIGHT,
                movementMagnitude = mag,
                movementVariability = if (i in spikeIndices) 0.0010f else 0.0001f
            )
        }

        val finalized = AdaptiveStageClassifier().finalizeTrackedEpochs(epochs)
        assertThat(finalized.lowMovementSignal).isTrue()
        assertThat(finalized.epochs.none {
            it.stage == SleepStage.DEEP || it.stage == SleepStage.LIGHT || it.stage == SleepStage.REM
        }).isTrue()

        val durationMin = timestampDerivedSleepDurationMinutes(finalized.epochs, start, end)
        assertThat(durationMin).isAtMost(394)
    }

    @Test
    fun session2UnestimatedOnset_showsDashAndExportsBlankOrNotEstimatedWhileManualAndDiaryKeepOnset() {
        val start = 1_798_789_207_000L
        val flat = SleepSession(
            id = 2L,
            startTimeMillis = start,
            endTimeMillis = start + 439 * 60_000L,
            sleepDurationMinutes = 436,
            timeInBedMinutes = 439,
            sleepEfficiency = 99.3f,
            sleepOnsetMinutes = 0,
            sleepScore = 62,
            wakeEvents = 8,
            isCompleted = true,
            timezoneId = "UTC",
            sessionType = SessionType.MAIN_SLEEP
        )
        val manual = flat.copy(id = 10L, sleepOnsetMinutes = 12, sleepScore = 80, sleepEfficiency = 90f)
        val diary = flat.copy(
            id = 11L,
            sessionType = SessionType.DIARY,
            sleepOnsetMinutes = 15,
            sleepScore = 76,
            sleepEfficiency = 85f
        )
        val flatEpochs = epochList(count = 887, stage = SleepStage.UNKNOWN, magnitude = 0.0005f, sessionId = 2L)

        val flatMetrics = sessionDisplayMetrics(flat, flatEpochs)
        assertThat(flatMetrics.onsetNotEstimated).isTrue()
        assertThat(sessionDisplayMetrics(manual, emptyList()).onsetNotEstimated).isFalse()
        assertThat(sessionDisplayMetrics(diary, emptyList()).onsetNotEstimated).isFalse()

        val packet = ExportClinicianPacketUseCase().build(
            sessions = listOf(flat, manual, diary),
            epochsBySessionId = mapOf(2L to flatEpochs),
            audioBySessionId = emptyMap(),
            zone = zone
        )
        val sessionRows = packet.sessionsCsv.lines().filter { it.isNotBlank() }.drop(1)
            .associateBy { it.substringBefore(",").toLong() }
        // Column 11 is sleep_onset_minutes.
        assertThat(sessionRows[2L]!!.split(",")[11]).isEmpty()
        assertThat(sessionRows[10L]!!.split(",")[11]).isEqualTo("12")
        assertThat(sessionRows[11L]!!.split(",")[11]).isEqualTo("15")

        val json = JSONArray(ExportJsonUseCase()(listOf(flat, manual, diary), sessionIdsWithEpochs = setOf(2L)))
        assertThat(json.getJSONObject(0).getString("sleepOnsetMinutes")).isEqualTo("Not estimated")
        assertThat(json.getJSONObject(1).getInt("sleepOnsetMinutes")).isEqualTo(12)
        assertThat(json.getJSONObject(2).getInt("sleepOnsetMinutes")).isEqualTo(15)
    }

    @Test
    fun unestimatedTrackedNightWithZeroWakeEvents_neverShowsOrExportsScoreOf100() {
        val start = 1_798_789_207_000L
        val flatZeroWakes = SleepSession(
            id = 99L,
            startTimeMillis = start,
            endTimeMillis = start + 480 * 60_000L,
            sleepDurationMinutes = 480,
            timeInBedMinutes = 480,
            sleepEfficiency = 100f,
            sleepOnsetMinutes = 0,
            sleepScore = 100, // legacy inflated score if computed without stages
            wakeEvents = 0,
            isCompleted = true,
            timezoneId = "UTC",
            sessionType = SessionType.MAIN_SLEEP
        )
        val manualZeroWakes = flatZeroWakes.copy(id = 100L, sleepScore = 95, sleepOnsetMinutes = 10)
        val flatEpochs = flatUnknownEpochs(sessionId = 99L)

        assertThat(shouldComputeOvernightScore(flatZeroWakes, flatEpochs)).isFalse()
        assertThat(shouldComputeOvernightScore(manualZeroWakes, emptyList())).isTrue()

        val csvRows = ExportCsvUseCase()(listOf(flatZeroWakes, manualZeroWakes), sessionIdsWithEpochs = setOf(99L))
            .lines().filter { it.isNotBlank() }.drop(1)
        assertThat(csvRows[0].split(",")[10]).isEmpty()
        assertThat(csvRows[1].split(",")[10]).isEqualTo("95")

        val json = JSONArray(ExportJsonUseCase()(listOf(flatZeroWakes, manualZeroWakes), sessionIdsWithEpochs = setOf(99L)))
        assertThat(json.getJSONObject(0).getString("sleepScore")).isEqualTo("Not estimated")
        assertThat(json.getJSONObject(1).getInt("sleepScore")).isEqualTo(95)

        val packet = ExportClinicianPacketUseCase().build(
            sessions = listOf(flatZeroWakes, manualZeroWakes),
            epochsBySessionId = mapOf(99L to flatEpochs),
            audioBySessionId = emptyMap(),
            zone = zone
        )
        val sRows = packet.sessionsCsv.lines().filter { it.isNotBlank() }.drop(1)
            .associateBy { it.substringBefore(",").toLong() }
        val qRows = packet.qualityCsv.lines().filter { it.isNotBlank() }.drop(1)
            .associateBy { it.substringBefore(",").toLong() }
        assertThat(sRows[99L]!!.split(",")[8]).isEmpty()
        assertThat(qRows[99L]!!.split(",")[4]).isEmpty()
        assertThat(sRows[100L]!!.split(",")[8]).isEqualTo("95")
        assertThat(qRows[100L]!!.split(",")[4]).isEqualTo("95")
    }

    @Test
    fun manualSession_withoutStages_isNotPenalizedForZeroDeepSleep() {
        val start = 1_767_841_200_000L
        val end = start + 8 * 3_600_000L
        val manual = ManualSessionUseCase().createManualSession(start, end, timezoneId = "UTC")!!

        val included = scoreIncludesEfficiencyAndStages(manual, emptyList())
        assertThat(included).isFalse()

        val score = CalculateSleepScoreUseCase()(
            session = manual,
            efficiencyAndStagesEstimated = included,
            averageBedtimeVarianceMinutes = 30f
        )
        assertThat(score.totalScore).isEqualTo(93)
        assertThat(score.totalScore).isAtLeast(90)
        assertThat(score.explanation.lowercase()).doesNotContain("deep")
        assertThat(score.explanation.lowercase()).doesNotContain("efficiency")
        assertThat(score.russianExplanation.lowercase()).doesNotContain("глубокий")
        assertThat(score.russianExplanation.lowercase()).doesNotContain("эффективност")
    }

    @Test
    fun manualSession_withProfile_skipsDeepSleepPenaltyAndAgeBonus() {
        val start = 1_767_841_200_000L
        val end = start + 8 * 3_600_000L
        val manual = ManualSessionUseCase().createManualSession(start, end, timezoneId = "UTC")!!
        val profile = dev.vic41148.somn.core.domain.model.UserProfile(
            dateOfBirth = LocalDate.now().minusYears(60),
            targetSleepHours = 8.0f
        )

        val adjustment = CalculateSleepScoreUseCase().calculateWithProfile(
            session = manual,
            profile = profile,
            efficiencyAndStagesEstimated = scoreIncludesEfficiencyAndStages(manual, emptyList()),
            averageBedtimeVarianceMinutes = 30f
        )
        assertThat(adjustment.rawScore).isAtLeast(90)
        assertThat(adjustment.adjustmentReasons.map { it.factor })
            .doesNotContain("Age-calibrated deep sleep")
    }

    @Test
    fun importedSession_withStages_keepsFiveFactorScoring_whileStageLessDropsStages() {
        val withStages = sessionDaysAgo(id = 10L, daysAgo = 1, efficiency = 90f, deep = 22f, light = 58f, rem = 20f)
        val stageLess = sessionDaysAgo(id = 11L, daysAgo = 1, efficiency = 90f, deep = 0f, light = 0f, rem = 0f)

        assertThat(scoreIncludesEfficiencyAndStages(withStages, emptyList())).isTrue()
        assertThat(scoreIncludesEfficiencyAndStages(stageLess, emptyList())).isFalse()
    }
}
