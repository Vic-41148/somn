package dev.vic41148.somn.feature.analytics.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.domain.usecase.FreeRunningDriftUseCase
import dev.vic41148.somn.core.domain.usecase.TwoProcessAlertnessUseCase
import dev.vic41148.somn.core.domain.usecase.TwoProcessPrediction
import dev.vic41148.somn.core.ui.components.SleepCard
import dev.vic41148.somn.feature.analytics.R
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/**
 * 3.7 (#211): SuperMemo-style sleep chart. One row per day (newest last), the
 * 48h mode double-plotting each day with the next so a free-running sleeper's
 * drifting bedtime reads as a continuous diagonal instead of wrapping at
 * midnight. Natural nights, alarm-interrupted nights (marked wake edge), and
 * naps are coded apart. Pure projection below keeps Canvas and tests honest.
 */
internal enum class RasterKind { NATURAL, ALARM, NAP, PREDICTED_SLEEP, PREDICTED_SIESTA }

internal data class RasterSegment(
    val startMinute: Float,
    val endMinute: Float,
    val kind: RasterKind,
    val sessionId: Long
)

internal data class RasterRowData(
    val date: LocalDate,
    val segments: List<RasterSegment>
)

/**
 * Projects sessions onto [rowCount] day rows ending at [anchorDate], each row
 * spanning [spanHours] absolute hours from local midnight. DST-correct:
 * window bounds and segment minutes are elapsed minutes between instants, so
 * a spring-forward night measures 7 absolute hours into its row, not 8.
 */
internal fun rasterRows(
    sessions: List<SleepSession>,
    zone: ZoneId,
    spanHours: Int,
    rowCount: Int,
    anchorDate: LocalDate
): List<RasterRowData> {
    require(spanHours == 24 || spanHours == 48) { "Raster span must be 24h or 48h" }
    val completed = sessions.filter { it.isCompleted && it.endTimeMillis > it.startTimeMillis }
    return (rowCount - 1 downTo 0).map { daysBack ->
        val date = anchorDate.minusDays(daysBack.toLong())
        val windowStart = date.atStartOfDay(zone)
        val windowStartMillis = windowStart.toInstant().toEpochMilli()
        val windowEndMillis = windowStart.plusHours(spanHours.toLong()).toInstant().toEpochMilli()
        val segments = completed.mapNotNull { session ->
            val overlapStart = maxOf(session.startTimeMillis, windowStartMillis)
            val overlapEnd = minOf(session.endTimeMillis, windowEndMillis)
            if (overlapEnd <= overlapStart) {
                null
            } else {
                RasterSegment(
                    startMinute = (overlapStart - windowStartMillis) / 60_000f,
                    endMinute = (overlapEnd - windowStartMillis) / 60_000f,
                    kind = when (session.sessionType) {
                        SessionType.NAP, SessionType.COMMUTE -> RasterKind.NAP
                        else -> if (session.alarmUsed) RasterKind.ALARM else RasterKind.NATURAL
                    },
                    sessionId = session.id
                )
            }
        }
        RasterRowData(date = date, segments = segments)
    }
}

/**
 * Projects Two-Process predicted siesta dip and bedtime window onto [rowDate]
 * as outlined overlay segments so users clearly see them as model estimates.
 */
internal fun rasterPredictionSegments(
    prediction: TwoProcessPrediction,
    rowDate: LocalDate,
    zone: ZoneId,
    spanHours: Int
): List<RasterSegment> {
    val windowStart = rowDate.atStartOfDay(zone)
    val windowStartMillis = windowStart.toInstant().toEpochMilli()
    val windowEndMillis = windowStart.plusHours(spanHours.toLong()).toInstant().toEpochMilli()
    fun clip(startMs: Long, endMs: Long, kind: RasterKind, id: Long): RasterSegment? {
        val overlapStart = maxOf(startMs, windowStartMillis)
        val overlapEnd = minOf(endMs, windowEndMillis)
        if (overlapEnd <= overlapStart) return null
        return RasterSegment(
            startMinute = (overlapStart - windowStartMillis) / 60_000f,
            endMinute = (overlapEnd - windowStartMillis) / 60_000f,
            kind = kind,
            sessionId = id
        )
    }
    return listOfNotNull(
        clip(
            prediction.siestaDipWindow.startMillis,
            prediction.siestaDipWindow.endMillis,
            RasterKind.PREDICTED_SIESTA,
            id = -1L
        ),
        clip(
            prediction.predictedBedtimeWindow.startMillis,
            prediction.predictedBedtimeWindow.endMillis,
            RasterKind.PREDICTED_SLEEP,
            id = -2L
        )
    )
}

/**
 * F-5: distinct recorded sessions behind the chart rows. In 48h mode one
 * session projects onto two rows and predictions overlay the last row, so
 * segment counting reported "4 sleep blocks" for one real night.
 */
internal fun distinctRecordedSessionCount(rows: List<RasterRowData>): Int =
    rows.flatMap { it.segments }
        .filter {
            it.kind == RasterKind.NATURAL || it.kind == RasterKind.ALARM || it.kind == RasterKind.NAP
        }
        .map { it.sessionId }
        .distinct()
        .size

/** F-5: recorded sessions to list in the table, each once, at real start/end times. */
internal fun rasterTableRecordedSessions(
    rows: List<RasterRowData>,
    sessions: List<SleepSession>
): List<SleepSession> {
    val recordedIds = rows.flatMap { it.segments }
        .filter {
            it.kind == RasterKind.NATURAL || it.kind == RasterKind.ALARM || it.kind == RasterKind.NAP
        }
        .map { it.sessionId }
        .toSet()
    return sessions.filter { it.id in recordedIds }.sortedBy { it.startTimeMillis }
}

/** F-5: predicted overlay segments, kept apart from recorded rows in the table. */
internal fun rasterTablePredictedSegments(
    rows: List<RasterRowData>
): List<Pair<LocalDate, RasterSegment>> =
    rows.flatMap { row ->
        row.segments
            .filter { it.kind == RasterKind.PREDICTED_SLEEP || it.kind == RasterKind.PREDICTED_SIESTA }
            .map { row.date to it }
    }

/** X position for an axis fraction, mirrored under RTL so time still reads forward. */
internal fun rasterX(fraction: Float, widthPx: Float, rtl: Boolean): Float =
    if (rtl) widthPx * (1f - fraction) else widthPx * fraction

/** Top hour-axis tick labels matching the 6h (24h span) or 12h (48h span) grid. */
internal fun rasterAxisLabels(spanHours: Int): List<String> = when (spanHours) {
    24 -> listOf("00", "06", "12", "18", "00")
    48 -> listOf("00", "12", "00", "12", "00")
    else -> throw IllegalArgumentException("Raster span must be 24h or 48h")
}

/** Reference links for the About sheet - external browser only, no copied text. */
internal val SUPERMEMO_SLEEP_CHART_URLS = listOf(
    "https://supermemo.guru/wiki/SleepChart",
    "https://help.supermemo.org/wiki/Sleep_Chart",
    "https://supermemo.wiki/en/supermemo/sleep-chart/"
)

@Composable
fun SleepRasterCard(
    sessions: List<SleepSession>,
    freeRunning: Boolean,
    modifier: Modifier = Modifier,
    latestCheckInRating: Int? = null,
    onLogAlertnessCheckIn: ((Int) -> Unit)? = null
) {
    val zone = remember { ZoneId.systemDefault() }
    var spanHours by rememberSaveable { mutableStateOf(48) }
    var showTable by rememberSaveable { mutableStateOf(false) }
    var showAbout by remember { mutableStateOf(false) }

    val anchorDate = remember(sessions) {
        sessions.maxByOrNull { it.endTimeMillis }
            ?.let { java.time.Instant.ofEpochMilli(it.endTimeMillis).atZone(zone).toLocalDate() }
            ?: java.time.LocalDate.now(zone)
    }
    val twoProcessUseCase = remember { TwoProcessAlertnessUseCase() }
    val prediction = remember(sessions, freeRunning, zone) {
        twoProcessUseCase.predict(sessions, freeRunning, zone)
    }
    val rows = remember(sessions, spanHours, anchorDate, prediction) {
        val base = rasterRows(sessions, zone, spanHours, rowCount = 14, anchorDate = anchorDate)
        if (prediction == null || base.isEmpty()) {
            base
        } else {
            val lastIdx = base.lastIndex
            val last = base[lastIdx]
            val overlay = rasterPredictionSegments(prediction, last.date, zone, spanHours)
            if (overlay.isEmpty()) base
            else base.toMutableList().apply {
                this[lastIdx] = last.copy(segments = last.segments + overlay)
            }
        }
    }
    val driftUseCase = remember { FreeRunningDriftUseCase() }
    val fit = remember(sessions) { driftUseCase.fit(sessions, zone) }
    val consistencyMinutes = remember(sessions, freeRunning) {
        driftUseCase.consistencyMinutes(sessions, freeRunning, zone)
    }

    SleepCard(modifier = modifier) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.sleep_chart_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { showAbout = true }) {
                    Text(stringResource(R.string.sleep_chart_about))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(24, 48).forEach { hours ->
                    FilterChip(
                        selected = spanHours == hours,
                        onClick = { spanHours = hours },
                        label = {
                            Text(
                                stringResource(
                                    if (hours == 24) R.string.sleep_chart_24h else R.string.sleep_chart_48h
                                )
                            )
                        }
                    )
                }
                FilterChip(
                    selected = showTable,
                    onClick = { showTable = !showTable },
                    label = {
                        Text(
                            stringResource(
                                if (showTable) R.string.sleep_chart_view_chart
                                else R.string.sleep_chart_view_table
                            )
                        )
                    }
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            if (showTable) {
                RasterTable(rows = rows, spanHours = spanHours, zone = zone, sessions = sessions)
            } else {
                val recordedCount = distinctRecordedSessionCount(rows)
                val summary = if (recordedCount == 1) {
                    stringResource(R.string.sleep_chart_summary_one)
                } else {
                    stringResource(R.string.sleep_chart_summary, recordedCount)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    rasterAxisLabels(spanHours).forEach { label ->
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(modifier = Modifier.height(2.dp))
                RasterCanvas(
                    rows = rows,
                    spanHours = spanHours,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = summary }
                )
                if (spanHours == 48) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.sleep_chart_48h_overlap),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            fit?.let { drift ->
                Spacer(modifier = Modifier.height(8.dp))
                val tauText = String.format(Locale.US, "%.1f", drift.tauHours)
                Text(
                    text = if (freeRunning) {
                        stringResource(
                            R.string.raster_tau_line,
                            tauText,
                            kotlin.math.round(drift.residualStdMinutes).toInt()
                        )
                    } else {
                        stringResource(
                            R.string.raster_consistency_fixed,
                            kotlin.math.round(consistencyMinutes ?: drift.residualStdMinutes).toInt()
                        )
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            prediction?.let { pred ->
                val timeFmt = remember(zone) { java.time.format.DateTimeFormatter.ofPattern("HH:mm") }
                fun fmt(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(zone).format(timeFmt)
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = stringResource(
                        R.string.raster_prediction_caption,
                        fmt(pred.siestaDipWindow.startMillis),
                        fmt(pred.siestaDipWindow.endMillis),
                        fmt(pred.predictedBedtimeWindow.startMillis),
                        fmt(pred.predictedBedtimeWindow.endMillis)
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (onLogAlertnessCheckIn != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.alertness_checkin_prompt),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (1..5).forEach { rating ->
                        FilterChip(
                            selected = latestCheckInRating == rating,
                            onClick = { onLogAlertnessCheckIn(rating) },
                            label = { Text("$rating") }
                        )
                    }
                }
            }
        }
    }

    if (showAbout) {
        AboutSleepChartsSheet(onDismiss = { showAbout = false })
    }
}

@Composable
private fun RasterCanvas(
    rows: List<RasterRowData>,
    spanHours: Int,
    modifier: Modifier = Modifier
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val naturalColor = MaterialTheme.colorScheme.primary
    val alarmColor = MaterialTheme.colorScheme.tertiary
    val napColor = MaterialTheme.colorScheme.secondary
    val wakeEdgeColor = MaterialTheme.colorScheme.error
    val gridColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.18f)
    val rowHeightDp = 18.dp
    val rowHeightPx = with(androidx.compose.ui.platform.LocalDensity.current) { rowHeightDp.toPx() }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(rowHeightDp * rows.size.coerceAtLeast(1))
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val spanMinutes = spanHours * 60f
            // Six-hour gridlines, mirrored with the axis under RTL.
            var gridHour = 0
            while (gridHour <= spanHours) {
                val x = rasterX(gridHour * 60f / spanMinutes, size.width, rtl)
                drawLine(
                    color = gridColor,
                    start = Offset(x, 0f),
                    end = Offset(x, size.height)
                )
                gridHour += 6
            }
            rows.forEachIndexed { rowIndex, row ->
                val top = rowIndex * rowHeightPx
                row.segments.forEach { segment ->
                    val color = when (segment.kind) {
                        RasterKind.NATURAL -> naturalColor
                        RasterKind.ALARM -> alarmColor
                        RasterKind.NAP -> napColor
                        RasterKind.PREDICTED_SLEEP -> naturalColor.copy(alpha = 0.30f)
                        RasterKind.PREDICTED_SIESTA -> napColor.copy(alpha = 0.30f)
                    }
                    val heightPx = when (segment.kind) {
                        RasterKind.NAP, RasterKind.PREDICTED_SIESTA -> rowHeightPx * 0.55f
                        else -> rowHeightPx * 0.8f
                    }
                    val y = top + (rowHeightPx - heightPx) / 2f
                    val startFraction = segment.startMinute / spanMinutes
                    val endFraction = segment.endMinute / spanMinutes
                    val left = rasterX(startFraction, size.width, rtl)
                    val right = rasterX(endFraction, size.width, rtl)
                    val x = minOf(left, right)
                    val width = kotlin.math.abs(right - left).coerceAtLeast(2f)
                    drawRect(
                        color = color,
                        topLeft = Offset(x, y),
                        size = Size(width = width, height = heightPx)
                    )
                    if (segment.kind == RasterKind.PREDICTED_SLEEP || segment.kind == RasterKind.PREDICTED_SIESTA) {
                        val borderColor = if (segment.kind == RasterKind.PREDICTED_SLEEP) naturalColor else napColor
                        drawRect(
                            color = borderColor,
                            topLeft = Offset(x, y),
                            size = Size(width = width, height = heightPx),
                            style = Stroke(width = 2f)
                        )
                    }
                    if (segment.kind == RasterKind.ALARM) {
                        // Marked wake edge: the alarm cut this night short.
                        val edgeX = rasterX(endFraction, size.width, rtl)
                        drawLine(
                            color = wakeEdgeColor,
                            start = Offset(edgeX, top),
                            end = Offset(edgeX, top + rowHeightPx),
                            strokeWidth = 3f
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RasterTable(
    rows: List<RasterRowData>,
    spanHours: Int,
    zone: ZoneId,
    sessions: List<SleepSession>
) {
    val dateFormat = remember(zone) {
        java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd")
    }
    val timeFormat = remember(zone) { java.time.format.DateTimeFormatter.ofPattern("HH:mm") }
    val kindLabels = mapOf(
        RasterKind.NATURAL to stringResource(R.string.raster_kind_natural),
        RasterKind.ALARM to stringResource(R.string.raster_kind_alarm),
        RasterKind.NAP to stringResource(R.string.raster_kind_nap),
        RasterKind.PREDICTED_SLEEP to stringResource(R.string.raster_kind_predicted_sleep),
        RasterKind.PREDICTED_SIESTA to stringResource(R.string.raster_kind_predicted_siesta)
    )
    Column {
        // F-5: the header names the exact visible window for the selected span,
        // recorded sessions appear once at their real times (48h double-plotting
        // no longer duplicates rows), and predictions sit in their own section.
        val windowText = if (rows.isEmpty()) {
            ""
        } else {
            stringResource(
                if (spanHours == 48) R.string.sleep_chart_table_window_48h else R.string.sleep_chart_table_window_24h,
                rows.first().date.format(dateFormat),
                rows.last().date.format(dateFormat)
            )
        }
        if (windowText.isNotEmpty()) {
            Text(
                text = windowText,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(6.dp))
        }
        val recorded = rasterTableRecordedSessions(rows, sessions)
        if (recorded.isEmpty()) {
            Text(
                text = stringResource(R.string.raster_table_empty, rows.lastOrNull()?.date?.format(dateFormat) ?: ""),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        recorded.forEach { session ->
            val kind = when (session.sessionType) {
                SessionType.NAP, SessionType.COMMUTE -> RasterKind.NAP
                else -> if (session.alarmUsed) RasterKind.ALARM else RasterKind.NATURAL
            }
            val startTime = java.time.Instant.ofEpochMilli(session.startTimeMillis).atZone(zone)
            val endTime = java.time.Instant.ofEpochMilli(session.endTimeMillis).atZone(zone)
            Text(
                text = stringResource(
                    R.string.raster_table_line,
                    session.startTimeMillis.let {
                        java.time.Instant.ofEpochMilli(it).atZone(zone).toLocalDate().format(dateFormat)
                    },
                    startTime.format(timeFormat),
                    endTime.format(timeFormat),
                    kindLabels.getValue(kind) +
                        if (kind == RasterKind.ALARM) {
                            " " + stringResource(R.string.raster_kind_alarm_edge)
                        } else {
                            ""
                        }
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        val predicted = rasterTablePredictedSegments(rows)
        if (predicted.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.raster_table_predicted_heading),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(4.dp))
            predicted.forEach { (rowDate, segment) ->
                val windowStart = rowDate.atStartOfDay(zone)
                val startTime = windowStart.plusMinutes(segment.startMinute.toLong())
                val endTime = windowStart.plusMinutes(segment.endMinute.toLong())
                Text(
                    text = stringResource(
                        R.string.raster_table_line,
                        rowDate.format(dateFormat),
                        startTime.format(timeFormat),
                        endTime.format(timeFormat),
                        kindLabels.getValue(segment.kind)
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AboutSleepChartsSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.about_sleep_charts_title),
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                text = stringResource(R.string.about_sleep_charts_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            SUPERMEMO_SLEEP_CHART_URLS.forEach { url ->
                OutlinedButton(
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.outlinedButtonColors()
                ) {
                    Text(url.removePrefix("https://"))
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
