package dev.vic41148.somn.core.ui.components

import android.text.format.DateFormat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import dev.vic41148.somn.core.domain.model.AudioEvent
import dev.vic41148.somn.core.domain.model.AudioEventType
import dev.vic41148.somn.core.domain.model.SleepStage
import dev.vic41148.somn.core.ui.R
import dev.vic41148.somn.core.ui.theme.AudioEventCough
import dev.vic41148.somn.core.ui.theme.AudioEventSnore
import dev.vic41148.somn.core.ui.theme.AudioEventTalk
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
 * F-4: elapsed-time fraction of [timestampMillis] over the real session span
 * [[startMillis], [endMillis]), null when the span is degenerate or the instant
 * falls outside it. Chart bars, hour ticks and audio markers all position by
 * this so non-uniform epoch cadence (lift inserts, bursts, gaps) cannot drift.
 */
internal fun hypnogramTimeFraction(
    timestampMillis: Long,
    startMillis: Long,
    endMillis: Long
): Float? {
    val span = endMillis - startMillis
    if (span <= 0) return null
    val fraction = ((timestampMillis - startMillis).toDouble() / span.toDouble()).toFloat()
    return fraction.takeIf { it in 0f..1f }
}

/**
 * Fraction range one epoch occupies: from its own timestamp to the next epoch's
 * (or the session end for the last). Null for degenerate spans/indices.
 */
internal fun hypnogramEpochRangeFraction(
    index: Int,
    timestampsMillis: List<Long>,
    spanStartMillis: Long,
    spanEndMillis: Long
): Pair<Float, Float>? {
    if (index !in timestampsMillis.indices || spanEndMillis <= spanStartMillis) return null
    val start = hypnogramTimeFraction(timestampsMillis[index], spanStartMillis, spanEndMillis)
        ?: return null
    val endTs = if (index + 1 < timestampsMillis.size) timestampsMillis[index + 1] else spanEndMillis
    val end = hypnogramTimeFraction(endTs, spanStartMillis, spanEndMillis) ?: return null
    return start to end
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
    return hypnogramHourLabelsForSpan(startMillis, startMillis + totalMillis, zone, use24h)
}

/**
 * F-4: hour-boundary labels as fractions of the real span [[startMillis], [endMillis]),
 * so ticks sit on the bars they name even when epoch cadence is non-uniform.
 */
internal fun hypnogramHourLabelsForSpan(
    startMillis: Long,
    endMillis: Long,
    zone: java.time.ZoneId,
    use24h: Boolean = true
): List<Pair<Float, String>> {
    val totalMillis = endMillis - startMillis
    if (totalMillis <= 0) return emptyList()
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

/** Legend groups shown below the hypnogram's audio-event strip (#210). */
internal enum class HypnogramAudioCategory { SNORE, TALK, COUGH, OTHER }

internal fun hypnogramAudioLegendCategories(events: List<AudioEvent>): List<HypnogramAudioCategory> {
    if (events.isEmpty()) return emptyList()
    val present = events.mapTo(mutableSetOf()) { event ->
        when (event.type) {
            AudioEventType.SNORE -> HypnogramAudioCategory.SNORE
            AudioEventType.TALK -> HypnogramAudioCategory.TALK
            AudioEventType.COUGH, AudioEventType.SNEEZE -> HypnogramAudioCategory.COUGH
            AudioEventType.BREATHING,
            AudioEventType.MOVEMENT,
            AudioEventType.AMBIENT,
            AudioEventType.DEVICE_NOISE,
            AudioEventType.ANOMALY -> HypnogramAudioCategory.OTHER
        }
    }
    return HypnogramAudioCategory.entries.filter { it in present }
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
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Hypnogram(
    stages: List<SleepStage>,
    modifier: Modifier = Modifier,
    height: Dp = 120.dp,
    audioEvents: List<dev.vic41148.somn.core.domain.model.AudioEvent> = emptyList(),
    startTimeMillis: Long? = null,
    zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
    scrollable: Boolean = false,
    use24h: Boolean = true,
    /** F-4: real per-epoch timestamps; when size matches [stages], bars position by elapsed time. */
    epochTimestampsMillis: List<Long> = emptyList(),
    sessionEndMillis: Long? = null,
    epochSeconds: Int = 30,
    /** When false, omits the 4-stage Awake/REM/Light/Deep Y-axis labels (e.g. unestimated flat nights). */
    showStageLabels: Boolean = true,
    /** #210: show pinned stage labels and start/end times on compact non-scrollable preview. */
    showCompactLabels: Boolean = false
) {
    if (stages.isEmpty()) return

    // F-4: resolve the real span once; timestamp positioning only engages when
    // every stage has a timestamp and the span is sane, else uniform fallback.
    val spanStartMillis = startTimeMillis ?: epochTimestampsMillis.firstOrNull()
    val spanEndMillis = sessionEndMillis
        ?: epochTimestampsMillis.lastOrNull()?.plus(epochSeconds * 1000L)
    val useTimestamps = epochTimestampsMillis.size == stages.size &&
        spanStartMillis != null && spanEndMillis != null && spanEndMillis > spanStartMillis

    // Canvas bars never inherit RTL mirroring, flip run order explicitly so the night
    // still reads start-to-end in the layout direction.
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    if (!scrollable && !showCompactLabels) {
        Canvas(
            modifier = modifier
                .fillMaxWidth()
                .height(height)
        ) {
            drawStageRuns(stages, rtl, epochTimestampsMillis, spanStartMillis, spanEndMillis)
        }
        return
    }
    if (!scrollable) {
        val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
        val hasSpan = spanStartMillis != null && spanEndMillis != null && spanEndMillis > spanStartMillis
        val formatter = remember(use24h, locale, zone) {
            java.time.format.DateTimeFormatter
                .ofPattern(if (use24h) "HH:mm" else "h:mm a", locale)
                .withZone(zone)
        }
        Row(modifier = modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .width(IntrinsicSize.Max)
                    .widthIn(min = 44.dp)
                    .height(height)
            ) {
                listOf(SleepStage.AWAKE, SleepStage.REM, SleepStage.LIGHT, SleepStage.DEEP)
                    .forEach { stage ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .padding(end = 6.dp),
                            contentAlignment = Alignment.CenterEnd
                        ) {
                            Text(
                                text = stringResource(stage.shortLabelRes()),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
            }
            Column(modifier = Modifier.weight(1f)) {
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(height)
                ) {
                    drawStageRuns(stages, rtl, epochTimestampsMillis, spanStartMillis, spanEndMillis)
                }
                if (hasSpan) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = formatter.format(Instant.ofEpochMilli(spanStartMillis!!)),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                        Text(
                            text = formatter.format(Instant.ofEpochMilli(spanEndMillis!!)),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                }
            }
        }
        return
    }

    val scrollState = androidx.compose.foundation.rememberScrollState()
    val gridColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f)
    val stripTrackColor = MaterialTheme.colorScheme.surfaceVariant
    val markerColors = remember {
        mapOf(
            AudioEventType.SNORE to AudioEventSnore,
            AudioEventType.TALK to AudioEventTalk,
            AudioEventType.COUGH to AudioEventCough,
            AudioEventType.SNEEZE to AudioEventCough
        )
    }
    val fallbackMarkerColor = MaterialTheme.colorScheme.onSurfaceVariant
    val legendCategories = remember(audioEvents) { hypnogramAudioLegendCategories(audioEvents) }
    val showAudioStrip = audioEvents.isNotEmpty() && spanStartMillis != null
    val hourLabels = remember(startTimeMillis, stages.size, zone, use24h, epochTimestampsMillis, spanEndMillis) {
        when {
            useTimestamps && spanStartMillis != null && spanEndMillis != null ->
                hypnogramHourLabelsForSpan(spanStartMillis, spanEndMillis, zone, use24h = use24h)
            startTimeMillis != null ->
                hypnogramHourLabels(startTimeMillis, stages.size, zone, epochSeconds = epochSeconds, use24h = use24h)
            else -> emptyList()
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth()) {
            if (showStageLabels || showAudioStrip) {
                // Pinned stage labels: size to the widest single-word label so "Awake" never clips (#230).
                Column(modifier = Modifier.width(IntrinsicSize.Max).widthIn(min = 48.dp)) {
                    if (showStageLabels) {
                        Column(modifier = Modifier.fillMaxWidth().height(height)) {
                            listOf(SleepStage.AWAKE, SleepStage.REM, SleepStage.LIGHT, SleepStage.DEEP)
                                .forEach { stage ->
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .weight(1f)
                                            .padding(end = 6.dp),
                                        contentAlignment = Alignment.CenterEnd
                                    ) {
                                        Text(
                                            text = stringResource(stage.shortLabelRes()),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                        }
                    } else {
                        Spacer(modifier = Modifier.height(height))
                    }
                    if (hourLabels.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(18.dp))
                    }
                    if (showAudioStrip) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(AUDIO_STRIP_HEIGHT_DP.dp)
                                .padding(end = 6.dp),
                            contentAlignment = Alignment.CenterEnd
                        ) {
                            Text(
                                text = stringResource(R.string.hypnogram_audio_strip_label),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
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
                            drawStageRuns(stages, rtl, epochTimestampsMillis, spanStartMillis, spanEndMillis)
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
                        if (showAudioStrip && spanStartMillis != null) {
                            Canvas(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(AUDIO_STRIP_HEIGHT_DP.dp)
                            ) {
                                drawRect(color = stripTrackColor, size = size)
                                val barWidth = size.width / stages.size
                                audioEvents.forEach { event ->
                                    // F-4: position by true elapsed-time fraction over the
                                    // real span when timestamps are available; the uniform
                                    // 30s index grid drifts minutes on non-uniform nights.
                                    val centerFraction = if (useTimestamps && spanEndMillis != null) {
                                        hypnogramTimeFraction(event.timestampMillis, spanStartMillis, spanEndMillis)
                                            ?: return@forEach
                                    } else {
                                        val index = audioEventEpochIndex(
                                            event.timestampMillis, spanStartMillis, stages.size, epochSeconds
                                        ) ?: return@forEach
                                        (index + 0.5f) / stages.size
                                    }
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
        if (showAudioStrip && legendCategories.isNotEmpty()) {
            Spacer(modifier = Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                legendCategories.forEach { category ->
                    val (color, labelRes) = when (category) {
                        HypnogramAudioCategory.SNORE -> AudioEventSnore to R.string.audio_event_snore
                        HypnogramAudioCategory.TALK -> AudioEventTalk to R.string.audio_event_talk
                        HypnogramAudioCategory.COUGH -> AudioEventCough to R.string.audio_event_cough
                        HypnogramAudioCategory.OTHER -> fallbackMarkerColor to R.string.audio_event_other
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(
                            modifier = Modifier.size(8.dp),
                            shape = CircleShape,
                            color = color
                        ) {}
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(labelRes),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawStageRuns(
    stages: List<SleepStage>,
    rtl: Boolean,
    timestampsMillis: List<Long> = emptyList(),
    spanStartMillis: Long? = null,
    spanEndMillis: Long? = null
) {
    val barWidth = size.width / stages.size
    val stageHeight = size.height / 4f  // 4 stage levels
    val useTimestamps = timestampsMillis.size == stages.size &&
        spanStartMillis != null && spanEndMillis != null && spanEndMillis > spanStartMillis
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
        val (x, runWidth) = if (useTimestamps) {
            // F-4: run edges come from true epoch timestamps over the real span.
            val startRange = hypnogramEpochRangeFraction(runStart, timestampsMillis, spanStartMillis!!, spanEndMillis!!)
            val endRange = hypnogramEpochRangeFraction(runEnd, timestampsMillis, spanStartMillis, spanEndMillis)
            if (startRange != null && endRange != null) {
                val left = if (rtl) size.width * (1f - endRange.second) else size.width * startRange.first
                val width = ((endRange.second - startRange.first) * size.width + 1f).coerceAtLeast(1f)
                left to width
            } else {
                hypnogramRunXPx(runStart, runEnd, stages.size, size.width, rtl) to
                    (runEnd - runStart + 1) * barWidth + 1f
            }
        } else {
            hypnogramRunXPx(runStart, runEnd, stages.size, size.width, rtl) to
                (runEnd - runStart + 1) * barWidth + 1f
        }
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
    zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
    /** F-4: real per-epoch timestamps for true-time positioning (chart mode). */
    epochTimestampsMillis: List<Long> = emptyList(),
    sessionEndMillis: Long? = null,
    showStageLabels: Boolean = true
) {
    if (stages.isEmpty()) return
    var showTable by remember { mutableStateOf(false) }

    val runs = remember(stages) { buildStageRuns(stages) }
    val stageNames = SleepStage.entries.associateWith { stringResource(it.labelRes()) }
    // F-2 retroactive: with real timestamps the spoken/table totals use the same
    // timestamp-span math as Duration (800 epochs in 394 min reads 392m, not 400m).
    val runMinutes = remember(runs, epochTimestampsMillis, sessionEndMillis, epochSeconds) {
        stageRunMinutes(runs, epochTimestampsMillis, sessionEndMillis, epochSeconds)
    }
    val totals = stageTotalsMinutesFromRunMinutes(runs, runMinutes)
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
            StageRunsTable(runs = runs, runMinutes = runMinutes)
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
                use24h = use24h,
                epochTimestampsMillis = epochTimestampsMillis,
                sessionEndMillis = sessionEndMillis,
                epochSeconds = epochSeconds,
                showStageLabels = showStageLabels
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

/**
 * Minutes per run, aligned with [runs]. Falls back to epoch-count math when
 * timestamps are missing/mismatched; otherwise each epoch contributes its real
 * span to the next epoch (or session end), capped at one epoch length, so
 * burst/duplicate epochs contribute ~0 like the F-2 duration math.
 */
internal fun stageRunMinutes(
    runs: List<Pair<SleepStage, Int>>,
    timestampsMillis: List<Long>,
    sessionEndMillis: Long?,
    epochSeconds: Int
): List<Int> {
    val epochMs = epochSeconds.coerceAtLeast(1) * 1000L
    val epochCount = runs.sumOf { it.second }
    if (timestampsMillis.size != epochCount || epochCount == 0) {
        return runs.map { (_, count) -> count * epochSeconds / 60 }
    }
    val result = mutableListOf<Int>()
    var index = 0
    for ((_, count) in runs) {
        var runMs = 0L
        for (k in 0 until count) {
            val ts = timestampsMillis[index]
            val boundary = when {
                index + 1 < timestampsMillis.size -> timestampsMillis[index + 1]
                sessionEndMillis != null && sessionEndMillis > ts -> sessionEndMillis
                else -> ts + epochMs
            }
            runMs += (minOf(ts + epochMs, boundary) - ts).coerceIn(0L, epochMs)
            index++
        }
        result += (runMs / 60_000L).toInt()
    }
    return result
}

/** Per-stage totals from precomputed per-run minutes; stages under a minute drop out. */
internal fun stageTotalsMinutesFromRunMinutes(
    runs: List<Pair<SleepStage, Int>>,
    runMinutes: List<Int>
): Map<SleepStage, Int> {
    if (runMinutes.size != runs.size) return emptyMap()
    return runs.mapIndexed { i, (stage, _) -> stage to runMinutes[i] }
        .groupBy({ it.first }, { it.second })
        .mapValues { (_, minutes) -> minutes.sum() }
        .filterValues { minutes -> minutes >= 1 }
}

@Composable
private fun StageRunsTable(
    runs: List<Pair<SleepStage, Int>>,
    runMinutes: List<Int>
) {
    Column {
        // Runs rounding to 0 minutes hide, as before (see visibleStageRuns).
        val visible = runs.mapIndexed { i, run -> run to runMinutes.getOrElse(i) { 0 } }
            .filter { (_, minutes) -> minutes > 0 }
        visible.forEachIndexed { index, entry ->
            val stage = entry.first.first
            val minutes = entry.second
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
