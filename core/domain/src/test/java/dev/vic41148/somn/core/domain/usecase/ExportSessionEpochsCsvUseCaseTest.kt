package dev.vic41148.somn.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.domain.model.PhonePlacement
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepStage
import dev.vic41148.somn.core.domain.model.TrackingMode
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class ExportSessionEpochsCsvUseCaseTest {

    private val useCase = ExportSessionEpochsCsvUseCase()

    private fun epoch(
        timestampMillis: Long,
        stage: SleepStage,
        magnitude: Float,
        variability: Float,
        vecRms: Float? = null,
        deltaThetaMaxDeg: Float? = null,
        featureVersion: Int? = null
    ) =
        SleepEpoch(
            sessionId = 7L,
            timestampMillis = timestampMillis,
            stage = stage,
            movementMagnitude = magnitude,
            movementVariability = variability,
            vecRms = vecRms,
            deltaThetaMaxDeg = deltaThetaMaxDeg,
            featureVersion = featureVersion
        )

    @Test
    fun emptyEpochList_producesHeaderOnlyCsv() {
        val csv = useCase(emptyList())

        assertThat(csv).isEqualTo(
            "timestamp_iso_with_offset,stage,movement_magnitude,movement_variability,vec_rms,delta_theta_max_deg,feature_version\r\n"
        )
    }

    @Test
    fun populatedEpochs_areSortedWithRfc4180CrlfAndUsDecimals() {
        val later = Instant.parse("2026-01-15T10:00:30.123Z").toEpochMilli()
        val earlier = Instant.parse("2026-01-15T10:00:00Z").toEpochMilli()
        val csv = useCase(
            listOf(
                epoch(later, SleepStage.LIGHT, 0.0738f, 0.0215f, vecRms = 0.25f, deltaThetaMaxDeg = 12.5f, featureVersion = 1),
                epoch(earlier, SleepStage.AWAKE, 0.2f, 0.05f)
            ),
            ZoneId.of("UTC")
        )

        val lines = csv.removeSuffix("\r\n").split("\r\n")
        assertThat(lines).hasSize(3)
        assertThat(lines[0]).isEqualTo(
            "timestamp_iso_with_offset,stage,movement_magnitude,movement_variability,vec_rms,delta_theta_max_deg,feature_version"
        )
        assertThat(lines[1]).isEqualTo("2026-01-15T10:00:00Z,AWAKE,0.200000,0.050000,,,")
        assertThat(lines[2]).isEqualTo("2026-01-15T10:00:30.123Z,LIGHT,0.073800,0.021500,0.250000,12.500000,1")
        // Every row has exactly seven comma-separated fields, decimals use a dot.
        lines.forEach { line -> assertThat(line.split(",")).hasSize(7) }
        assertThat(csv.endsWith("\r\n")).isTrue()
        assertThat(csv).doesNotContain("\n\n")
    }

    @Test
    fun timezoneOffset_isFormattedFromTheGivenZone() {
        val atUtc = Instant.parse("2026-01-15T10:00:00Z").toEpochMilli()
        val epochs = listOf(epoch(atUtc, SleepStage.DEEP, 0.01f, 0.005f))

        val kolkata = useCase(epochs, ZoneId.of("Asia/Kolkata"))
        val newYork = useCase(epochs, ZoneId.of("America/New_York"))

        assertThat(kolkata).contains("2026-01-15T15:30:00+05:30,DEEP")
        assertThat(newYork).contains("2026-01-15T05:00:00-05:00,DEEP")
    }

    @Test
    fun metadata_prependsCommentLinesBeforeAnUnchangedHeaderAndRows() {
        val atUtc = Instant.parse("2026-01-15T10:00:00Z").toEpochMilli()
        val csv = useCase(
            listOf(epoch(atUtc, SleepStage.LIGHT, 0.0738f, 0.0215f, vecRms = 0.25f, deltaThetaMaxDeg = 12.5f, featureVersion = 1)),
            ZoneId.of("UTC"),
            placement = PhonePlacement.UNDER_PILLOW,
            mode = TrackingMode.ACCELEROMETER,
            appVersion = "0.2.9",
            deviceModel = "Pixel 8"
        )

        val lines = csv.removeSuffix("\r\n").split("\r\n")
        assertThat(lines).hasSize(6)
        assertThat(lines[0]).isEqualTo("# placement=UNDER_PILLOW")
        assertThat(lines[1]).isEqualTo("# mode=ACCELEROMETER")
        assertThat(lines[2]).isEqualTo("# app_version=0.2.9")
        assertThat(lines[3]).isEqualTo("# device_model=Pixel 8")
        assertThat(lines[4]).isEqualTo(
            "timestamp_iso_with_offset,stage,movement_magnitude,movement_variability,vec_rms,delta_theta_max_deg,feature_version"
        )
        assertThat(lines[5]).isEqualTo("2026-01-15T10:00:00Z,LIGHT,0.073800,0.021500,0.250000,12.500000,1")
        // Data rows keep the legacy seven fields; only leading #-lines are added.
        assertThat(lines[5].split(",")).hasSize(7)
        assertThat(csv.endsWith("\r\n")).isTrue()
    }

    @Test
    fun partialMetadata_emitsOnlySuppliedLinesAndSanitizesNewlines() {
        val atUtc = Instant.parse("2026-01-15T10:00:00Z").toEpochMilli()
        val csv = useCase(
            listOf(epoch(atUtc, SleepStage.DEEP, 0.01f, 0.005f)),
            ZoneId.of("UTC"),
            appVersion = "0.2.9\nFAKE,ROW\r\n# injected"
        )

        val lines = csv.removeSuffix("\r\n").split("\r\n")
        assertThat(lines).hasSize(3)
        assertThat(lines[0]).isEqualTo("# app_version=0.2.9 FAKE,ROW  # injected")
        assertThat(lines[1]).startsWith("timestamp_iso_with_offset,")
        assertThat(lines[2].split(",")).hasSize(7)
    }

    @Test
    fun defaultZone_isSystemDefault() {
        val atUtc = Instant.parse("2026-01-15T10:00:00Z").toEpochMilli()

        val csv = useCase(listOf(epoch(atUtc, SleepStage.REM, 0.05f, 0.04f)))

        val expectedOffset = java.time.ZonedDateTime.ofInstant(
            Instant.ofEpochMilli(atUtc), ZoneId.systemDefault()
        ).offset
        assertThat(csv).contains("REM,0.050000,0.040000")
        assertThat(csv).contains(expectedOffset.id)
    }
}
