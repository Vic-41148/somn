package dev.vic41148.somn.core.domain.model

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dev.vic41148.somn.core.domain.usecase.countsAsPrimaryNight
import dev.vic41148.somn.core.domain.usecase.countsTowardStageBaselines
import org.junit.Test
import java.io.File

/**
 * Honesty truth table for the three SessionType classification helpers, plus a
 * ratchet against new inline re-implementations of the primary-night set.
 *
 * Adding a sixth SessionType must fail here until every cell is decided:
 * the table is asserted to cover SessionType.entries exhaustively.
 */
class SessionTypeTruthTableTest {

    private data class Row(
        val type: SessionType,
        /** duration > 0 */
        val primaryNight: Boolean,
        val overnightScored: Boolean,
        /** duration > 0 */
        val towardStageBaselines: Boolean
    )

    private val expected = listOf(
        // MAIN_SLEEP: primary night, overnight scored, feeds stage baselines.
        Row(SessionType.MAIN_SLEEP, primaryNight = true, overnightScored = true, towardStageBaselines = true),
        // NAP: tracked/scored individually, never a primary night or overnight.
        Row(SessionType.NAP, primaryNight = false, overnightScored = false, towardStageBaselines = true),
        // COMMUTE: like NAP for aggregates.
        Row(SessionType.COMMUTE, primaryNight = false, overnightScored = false, towardStageBaselines = true),
        // SHIFT: primary night (shift-work parity), overnight scored, stage baselines.
        Row(SessionType.SHIFT, primaryNight = true, overnightScored = true, towardStageBaselines = true),
        // DIARY: primary night for duration/streak/debt, overnight scored label,
        // but never sensor stage baselines (self-reported, no epochs).
        Row(SessionType.DIARY, primaryNight = true, overnightScored = true, towardStageBaselines = false)
    )

    private fun session(type: SessionType, durationMinutes: Int): SleepSession =
        SleepSession(
            startTimeMillis = 1_700_000_000_000L,
            endTimeMillis = 1_700_000_000_000L + durationMinutes * 60_000L,
            sleepDurationMinutes = durationMinutes,
            timeInBedMinutes = durationMinutes,
            isCompleted = true,
            sessionType = type
        )

    @Test
    fun truthTable_coversEverySessionType() {
        assertThat(expected.map { it.type }.toSet())
            .containsExactlyElementsIn(SessionType.entries)
        assertThat(SessionType.entries).hasSize(5)
    }

    @Test
    fun helpers_matchTruthTable_atZeroAndPositiveDuration() {
        for (row in expected) {
            assertWithMessage("${row.type} isOvernightScored")
                .that(row.type.isOvernightScored()).isEqualTo(row.overnightScored)

            val zero = session(row.type, durationMinutes = 0)
            assertWithMessage("${row.type} duration=0 countsAsPrimaryNight (zero-duration rows are never nights)")
                .that(zero.countsAsPrimaryNight()).isFalse()
            assertWithMessage("${row.type} duration=0 countsTowardStageBaselines")
                .that(zero.countsTowardStageBaselines()).isFalse()

            val positive = session(row.type, durationMinutes = 60)
            assertWithMessage("${row.type} duration=60 countsAsPrimaryNight")
                .that(positive.countsAsPrimaryNight()).isEqualTo(row.primaryNight)
            assertWithMessage("${row.type} duration=60 countsTowardStageBaselines")
                .that(positive.countsTowardStageBaselines()).isEqualTo(row.towardStageBaselines)
        }
    }

    /**
     * Files allowed to spell out a `sessionType == ... || sessionType == ...`
     * chain because their predicate is a deliberate variant of the canonical
     * helpers (each with its own rationale in code). New variants must be
     * extracted into a named predicate on SessionType/SleepSession instead of
     * adding a seventh inline copy — or allowlisted here with the rationale.
     */
    private val chainAllowlistFiles = setOf(
        // Canonical definitions of countsAsPrimaryNight/countsTowardStageBaselines.
        "DiarySessionUseCase.kt",
        // Bedtime-variance baseline excludes SHIFT; oversleep uses MAIN/SHIFT.
        "SleepSessionMetrics.kt",
        // Edited-session oversleep re-derivation (MAIN/SHIFT/DIARY).
        "ManualSessionUseCase.kt",
        // Two-process anchor set (MAIN/DIARY/SHIFT with duration floor).
        "TwoProcessAlertnessUseCase.kt",
        // Free-running onsets accept MAIN/DIARY (self-reported bedtimes count).
        "FreeRunningDriftUseCase.kt",
        // Nap-credit inversion (NAP/COMMUTE only).
        "TonightNeedUseCase.kt",
        // Raster isNap classification (NAP/COMMUTE) — same inversion as above.
        "EveningAnchoredChart.kt"
    )

    @Test
    fun noNewInlineSessionTypeChainsOutsideAllowlist() {
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null && !File(dir, "settings.gradle.kts").exists()) {
            dir = dir.parentFile
        }
        val root = dir ?: error("Could not locate repo root from ${System.getProperty("user.dir")}")
        val chain = Regex(
            """[\w.]*sessionType\s*==\s*SessionType\.\w+\s*\|\|\s*[\w.]*sessionType\s*==\s*SessionType\.\w+"""
        )

        val offenders = mutableListOf<String>()
        for (top in listOf("app", "core", "feature")) {
            root.resolve(top).walkTopDown()
                .filter { it.isFile && it.extension == "kt" && "/src/main/" in it.path.replace('\\', '/') }
                .forEach { file ->
                    if (file.name in chainAllowlistFiles) return@forEach
                    val text = file.readText()
                    for (match in chain.findAll(text)) {
                        val line = text.take(match.range.first).count { it == '\n' } + 1
                        offenders += "${file.relativeTo(root).path}:$line -> ${match.value.replace('\n', ' ').take(120)}"
                    }
                }
        }

        assertWithMessage(
            "New inline sessionType == ... || sessionType == ... chains found. " +
                "Reuse countsAsPrimaryNight()/isOvernightScored()/countsTowardStageBaselines(), " +
                "extract a named predicate, or allowlist the file in SessionTypeTruthTableTest " +
                "with the variant rationale:\n" + offenders.joinToString("\n") { "  $it" }
        ).that(offenders).isEmpty()
    }
}
