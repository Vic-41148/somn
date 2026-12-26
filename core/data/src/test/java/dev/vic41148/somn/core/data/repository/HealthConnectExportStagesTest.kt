package dev.vic41148.somn.core.data.repository

import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.metadata.Metadata
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.domain.model.SleepEpoch
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.model.SleepStage
import dev.vic41148.somn.core.domain.usecase.ExportableSleepStages
import dev.vic41148.somn.core.domain.usecase.exportableSleepStages
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

/**
 * PR 1 gate: sanitized windows from a night with lift artifacts must build a
 * real SleepSessionRecord without throwing, where the raw epoch mapping does
 * (see R0 V2: alpha10 constructor rejects overlapping stages and stages
 * ending after the session end).
 */
class HealthConnectExportStagesTest {

    private val baseMillis = 1_700_000_000_000L

    private fun epoch(atSec: Long, stage: SleepStage = SleepStage.LIGHT) = SleepEpoch(
        sessionId = 1,
        timestampMillis = baseMillis + atSec * 1000,
        stage = stage,
        movementMagnitude = 0f,
    )

    @Test
    fun `sanitized windows from a lift night build a valid record`() {
        val session = SleepSession(
            startTimeMillis = baseMillis,
            endTimeMillis = baseMillis + 3_600_000,
            isCompleted = true,
        )
        // Out-of-order on purpose, with a mid-window lift awake epoch and a
        // final awake epoch starting 8 seconds before the session end.
        val epochs = buildList {
            add(epoch(120, SleepStage.AWAKE))
            add(epoch(0))
            add(epoch(30))
            add(epoch(125, SleepStage.DEEP))
            add(epoch(60))
            add(epoch(90))
            add(epoch(3592, SleepStage.AWAKE))
            add(epoch(180))
        }

        val windows = (exportableSleepStages(session, epochs) as ExportableSleepStages.Ready).stages
        val hcStages = windows.map { window ->
            SleepSessionRecord.Stage(
                startTime = Instant.ofEpochMilli(window.startMillis),
                endTime = Instant.ofEpochMilli(window.endMillis),
                stage = when (window.stage) {
                    SleepStage.AWAKE -> SleepSessionRecord.STAGE_TYPE_AWAKE
                    SleepStage.LIGHT -> SleepSessionRecord.STAGE_TYPE_LIGHT
                    SleepStage.DEEP -> SleepSessionRecord.STAGE_TYPE_DEEP
                    SleepStage.REM -> SleepSessionRecord.STAGE_TYPE_REM
                    SleepStage.UNKNOWN -> SleepSessionRecord.STAGE_TYPE_UNKNOWN
                },
            )
        }

        val record = SleepSessionRecord(
            startTime = Instant.ofEpochMilli(session.startTimeMillis),
            startZoneOffset = ZoneOffset.UTC,
            endTime = Instant.ofEpochMilli(session.endTimeMillis),
            endZoneOffset = ZoneOffset.UTC,
            title = "Somn Sleep Session",
            stages = hcStages,
            metadata = Metadata.autoRecorded(
                device = androidx.health.connect.client.records.metadata.Device(
                    type = androidx.health.connect.client.records.metadata.Device.TYPE_PHONE
                )
            ),
        )

        assertThat(record.stages).isNotEmpty()
        assertThat(record.stages.all { it.endTime.isAfter(it.startTime) }).isTrue()
        for (i in 0 until record.stages.size - 1) {
            assertThat(record.stages[i].endTime <= record.stages[i + 1].startTime).isTrue()
        }
        assertThat(record.stages.first().startTime >= record.startTime).isTrue()
        assertThat(record.stages.last().endTime <= record.endTime).isTrue()
    }
}
