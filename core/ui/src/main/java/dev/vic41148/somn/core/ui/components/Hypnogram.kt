package dev.vic41148.somn.core.ui.components

import android.text.format.DateFormat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.vic41148.somn.core.domain.model.SleepStage
import dev.vic41148.somn.core.ui.R
import dev.vic41148.somn.core.ui.theme.StageAwake
import dev.vic41148.somn.core.ui.theme.StageDeep
import dev.vic41148.somn.core.ui.theme.StageLight
import dev.vic41148.somn.core.ui.theme.StageRem
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Locale

/** 4.10: minimum horizontal space one epoch gets in the scrollable chart. */
internal const val MIN_EPOCH_WIDTH_DP = 4f

/** 4.10: audio-event marker strip height under the chart. */
internal const val AUDIO_STRIP_HEIGHT_DP = 20f

/**
 * Scrollable content width: at least the viewport, at least 4dp per epoch.
 * Degenerate constraints (infinite/NaN/zero viewport, as produced when this is
 * mistakenly measured inside a horizontal scroll) fall back to the epoch-driven
 * width so the canvas can never collapse to Infinity/NaN/0.
 */
internal fun hypnogramContentWidthDp(
    epochCount: Int,
    viewportWidthDp: Float,
    minEpochWidthDp: Float = MIN_EPOCH_WIDTH_DP
): Float {
    val viewport = viewportWidthDp.takeIf { it.isFinite() && it > 0f } ?: 0f
    val epochWidth = (epochCount.coerceAtLeast(0) * minEpochWidthDp)
        .takeIf { it.isFinite() && it > 0f } ?: 0f
    return maxOf(viewport, epochWidth)
}

/** Epoch index an audio event starts in, null when it falls outside the chart. */
internal fun audioEventEpochIndex(
    eventMillis: Long,
    startMillis: Long,
    epochCount: Int,
    epochSeconds: Int = 30
): Int? {
    if (epochCount <= 0 || epochSeconds <= 0) return null
    val index = ((eventMillis - startMillis) / 1000L / epochSeconds).toInt()
    return index.takeIf { it in 0 until epochCount }
}

/**
 * (fraction across the chart, clock label) at every whole-hour boundary falling
 * inside [startMillis, startMillis + epochCount * epochSeconds * 1000). Works
 * regardless of what second the session started on and handles DST cleanly.
 */
internal fun hypnogramHourLabels(
    startMillis: Long,
    epochCount: Int,
    zone: java.time.ZoneId,
    epochSeconds: Int = 30,
    use24h: Boolean = true
): List<Pair<Float, String>> {
    if (epochCount <= 0 || epochSeconds <= 0) return emptyList()
    val totalMillis = epochCount.toLong() * epochSeconds * 1000L
    val endMillis = startMillis + totalMillis
    val startZoned = Instant.ofEpochMilli(startMillis).atZone(zone)
    val truncated = startZoned.truncatedTo(ChronoUnit.HOURS)
    var cursor = if (truncated.toInstant().toEpochMilli() == startMillis) {
        truncated
    } else {
        truncated.plusHours(1)
    }
    val labels = mutableListOf<Pair<Float, String>>()
    while (true) {
        val boundaryMillis = cursor.toInstant().toEpochMilli()
        if (boundaryMillis >= endMillis) break
        val fraction = ((boundaryMillis - startMillis).toDouble() / totalMillis.toDouble())
            .toFloat().coerceIn(0f, 1f)
        val label = if (use24h) {
            String.format(Locale.US, "%02d:00", cursor.hour)
        } else {
            val h12 = cursor.hour % 12
            val displayHour = if (h12 == 0) 12 else h12
            val suffix = if (cursor.hour < 12) "a" else "p"
            "$displayHour$suffix"
        }
        labels += fraction to label
        cursor = cursor.plusHours(1)
    }
    return labels
}

/** Left edge of a stage run, mirrored under RTL so the night reads start-to-end. */
internal fun hypnogramRunXPx(
    runStart: Int,
    runEnd: Int,
    epochCount: Int,
    widthPx: Float,
    rtl: Boolean
): Float {
    if (epochCount <= 0) return 0f
    val barWidth = widthPx / epochCount
    return if (rtl) widthPx - (runEnd + 1) * barWidth else runStart * barWidth
}

/**
 * Visual timeline of sleep stages across the night (hypnogram).
 * Renders as stacked colored bars showing the progression of stages.
 *
 * Compact mode ([scrollable] = false, default) renders a full-night fit-to-width
 * overview suitable for small preview cards like HomeScreen's 56dp preview.
 * Scrollable mode ([scrollable] = true, used by [HypnogramWithTable]) renders
 * a pinned Y stage-label column, horizontally scrollable canvas at >= 4dp/epoch,
 * hour gridlines/labels when [startTimeMillis] is known, and a 20dp audio-event
 * marker strip below the chart.
 */
@Composable
fun Hypnogram(
    stages: List<SleepStage>,
    modifier: Modifier = Modifier,
    height: Dp = 120.dp,
    audioEvents: List<dev.vic41148.somn.core.domain.model.AudioEvent> = emptyList(),
    startTimeMillis: Long? = null,
    zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
    scrollable: Boolean = false,
    use24h: Boolean = true
) {
    if (stages.isEmpty()) return

    // Canvas bars never inherit RTL mirroring, flip run order explicitly so the night
    // still reads start-to-end in the layout direction.
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    if (!scrollable) {
        Canvas(
            modifier = modifier
                .fillMaxWidth()
                .height(height)
        ) {
            drawStageRuns(stages, rtl)
        }
        return
    }

    val scrollState = androidx.compose.foundation.rememberScrollState()
    val gridColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f)
    val stripTrackColor = MaterialTheme.colorScheme.surfaceVariant
    val markerColors = remember {
        mapOf(
            dev.vic41148.somn.core.domain.model.AudioEventType.SNORE to Color(0xFF2E7D32),
            dev.vic41148.somn.core.domain.model.AudioEventType.TALK to Color(0xFF6A1B9A),
            dev.vic41148.somn.core.domain.model.AudioEventType.COUGH to Color(0xFFEF6C00)
        )
    }
    val fallbackMarkerColor = MaterialTheme.colorScheme.onSurfaceVariant
    val hourLabels = remember(startTimeMillis, stages.size, zone, use24h) {
        startTimeMillis?.let { hypnogramHourLabels(it, stages.size, zone, use24h = use24h) }.orEmpty()
    }

    Row(modifier = modifier.fillMaxWidth()) {
        // Pinned stage labels: one quarter-height row per stage level.
        Column(modifier = Modifier.width(40.dp).height(height)) {
            listOf(SleepStage.AWAKE, SleepStage.REM, SleepStage.LIGHT, SleepStage.DEEP)
                .forEach { stage ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = stringResource(stage.labelRes()),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                }
        }
        Column(modifier = Modifier.weight(1f)) {
            // BoxWithConstraints must sit OUTSIDE horizontalScroll: inside it,
            // maxWidth is infinite, which collapsed the chart canvas to ~0 width.
            androidx.compose.foundation.layout.BoxWithConstraints(
                modifier = Modifier.fillMaxWidth()
            ) {
                val viewportWidthDp = maxWidth.value
                val contentWidthDp = hypnogramContentWidthDp(stages.size, viewportWidthDp)
                Column(modifier = Modifier.horizontalScroll(scrollState)) {
                Column(modifier = Modifier.width(contentWidthDp.dp)) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(height)
                    ) {
                        // Hour gridlines under the runs.
                        hourLabels.forEach { (fraction, _) ->
                            val x = if (rtl) size.width * (1f - fraction) else size.width * fraction
                            drawLine(
                                color = gridColor,
                                start = Offset(x, 0f),
                                end = Offset(x, size.height)
                            )
                        }
                        drawStageRuns(stages, rtl)
                    }
                    if (hourLabels.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(18.dp)
                        ) {
                            val maxOffset = (contentWidthDp - 34f).coerceAtLeast(0f)
                            hourLabels.forEach { (fraction, label) ->
                                val xDp = if (rtl) {
                                    contentWidthDp * (1f - fraction)
                                } else {
                                    contentWidthDp * fraction
                                }
                                val clampedX = (xDp - 14f).coerceIn(0f, maxOffset)
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    modifier = Modifier.offset(x = clampedX.dp)
                                )
                            }
                        }
                    }
                    if (audioEvents.isNotEmpty() && startTimeMillis != null) {
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(AUDIO_STRIP_HEIGHT_DP.dp)
                        ) {
                            drawRect(color = stripTrackColor, size = size)
                            val barWidth = size.width / stages.size
                            audioEvents.forEach { event ->
                                val index = audioEventEpochIndex(
                                    event.timestampMillis, startTimeMillis, stages.size
                                ) ?: return@forEach
                                val centerFraction = (index + 0.5f) / stages.size
                                val centerX = if (rtl) {
                                    size.width * (1f - centerFraction)
                                } else {
                                    size.width * centerFraction
                                }
                                drawRect(
                                    color = markerColors[event.type] ?: fallbackMarkerColor,
                                    topLeft = Offset(centerX - barWidth / 2f, 2f),
                                    size = Size(
                                        width = barWidth.coerceAtLeast(3f),
                                        height = size.height - 4f
                                    )
                                )
                            }
                        }
                    }
                }
                }
            }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawStageRuns(
    stages: List<SleepStage>,
    rtl: Boolean
) {
    val barWidth = size.width / stages.size
    val stageHeight = size.height / 4f  // 4 stage levels
    // Merge consecutive same-stage epochs into one rect per run.
    var runStart = 0
    while (runStart < stages.size) {
        val stage = stages[runStart]
        var runEnd = runStart
        while (runEnd + 1 < stages.size && stages[runEnd + 1] == stage) runEnd++

        val yOffset = when (stage) {
            SleepStage.AWAKE -> 0f
            SleepStage.REM -> stageHeight
            SleepStage.LIGHT -> stageHeight * 2
            SleepStage.DEEP -> stageHeight * 3
            SleepStage.UNKNOWN -> stageHeight * 2
        }
        val barHeight = size.height - yOffset
        val runWidth = (runEnd - runStart + 1) * barWidth + 1f
        val x = hypnogramRunXPx(runStart, runEnd, stages.size, size.width, rtl)
        drawRect(
            color = stage.toColor(),
            topLeft = Offset(x = x, y = yOffset),
            size = Size(width = runWidth, height = barHeight)
        )
        runStart = runEnd + 1
    }
}

fun SleepStage.toColor(): Color = when (this) {
    SleepStage.AWAKE -> StageAwake
    SleepStage.LIGHT -> StageLight
    SleepStage.DEEP -> StageDeep
    SleepStage.REM -> StageRem
    SleepStage.UNKNOWN -> StageLight.copy(alpha = 0.3f)
}

/**
 * Hypnogram with a "View as table" toggle: the same stage runs as real text rows
 * (stage + minutes per run, totals per stage), which is what TalkBack reads. The chart
 * itself announces a one-line summary.
 */
@Composable
fun HypnogramWithTable(
    stages: List<SleepStage>,
    modifier: Modifier = Modifier,
    height: Dp = 120.dp,
    /** Seconds each stage entry represents (tracking epochs are 30 s). */
    epochSeconds: Int = 30,
    /** 4.10: markers for the audio strip under the chart (chart mode only). */
    audioEvents: List<dev.vic41148.somn.core.domain.model.AudioEvent> = emptyList(),
    startTimeMillis: Long? = null,
    zone: java.time.ZoneId = java.time.ZoneId.systemDefault()
) {
    if (stages.isEmpty()) return
    var showTable by remember { mutableStateOf(false) }

    val runs = remember(stages) { buildStageRuns(stages) }
    val stageNames = SleepStage.entries.associateWith { stringResource(it.labelRes()) }
    val totals = stageRunTotalsMinutes(runs, epochSeconds)
    val stageParts = mutableListOf<String>()
    for ((stage, minutes) in totals.entries) {
        stageParts.add(
            stringResource(R.string.stage_stage_minutes, stageNames.getValue(stage), minutes)
        )
    }
    val stageList = stageParts.joinToString(", ")
    val summary = stringResource(R.string.sleep_stages_summary, stageList)

    Column(modifier = modifier.fillMaxWidth()) {
        TableToggleRow(showTable = showTable, onToggle = { showTable = !showTable })
        if (showTable) {
            StageRunsTable(runs = runs, epochSeconds = epochSeconds)
        } else {
            val use24h = DateFormat.is24HourFormat(LocalContext.current)
            Hypnogram(
                stages = stages,
                modifier = Modifier.semantics { contentDescription = summary },
                height = height,
                audioEvents = audioEvents,
                startTimeMillis = startTimeMillis,
                zone = zone,
                scrollable = true,
                use24h = use24h
            )
        }
    }
}

/** Consecutive same-stage epochs merged into one run of (stage, epoch count). */
internal fun buildStageRuns(stages: List<SleepStage>): List<Pair<SleepStage, Int>> =
    buildList {
        var start = 0
        while (start < stages.size) {
            var end = start
            while (end + 1 < stages.size && stages[end + 1] == stages[start]) end++
            add(stages[start] to (end - start + 1))
            start = end + 1
        }
    }

/**
 * Runs the table shows: a run that rounds to 0 minutes (a single 30 s epoch) hides,
 * so a night never ends with a row like "Awake 0:00" from an alarm dismissed inside
 * one epoch. Stored epochs stay untouched; this only changes what renders.
 */
internal fun visibleStageRuns(
    runs: List<Pair<SleepStage, Int>>,
    epochSeconds: Int
): List<Pair<SleepStage, Int>> =
    runs.filter { (_, count) -> count * epochSeconds / 60 > 0 }

/**
 * Per-stage totals in minutes for the chart summary. A stage totals 0 minutes only
 * when it never reaches a full minute all night, and then it drops out of the
 * summary entirely; sub-minute runs still count toward a stage that does reach one.
 */
internal fun stageRunTotalsMinutes(
    runs: List<Pair<SleepStage, Int>>,
    epochSeconds: Int
): Map<SleepStage, Int> =
    runs.groupBy({ it.first }, { it.second })
        .mapValues { (_, counts) -> counts.sum() * epochSeconds / 60 }
        .filterValues { minutes -> minutes >= 1 }

@Composable
private fun StageRunsTable(
    runs: List<Pair<SleepStage, Int>>,
    epochSeconds: Int
) {
    Column {
        visibleStageRuns(runs, epochSeconds).forEachIndexed { index, (stage, count) ->
            val minutes = count * epochSeconds / 60
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${index + 1}. ${stage.localizedDisplayName()}",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = if (minutes >= 60) {
                        stringResource(R.string.duration_hours_minutes, minutes / 60, minutes % 60)
                    } else {
                        stringResource(R.string.duration_minutes_short, minutes)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
        }
    }
}
