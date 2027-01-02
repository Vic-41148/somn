package dev.vic41148.somn.core.ui.components

import android.text.format.DateFormat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.vic41148.somn.core.domain.model.AudioEvent
import dev.vic41148.somn.core.domain.model.AudioEventType
import dev.vic41148.somn.core.domain.model.isNotableSound
import dev.vic41148.somn.core.ui.R
import dev.vic41148.somn.core.ui.theme.AudioEventCough
import dev.vic41148.somn.core.ui.theme.AudioEventSnore
import dev.vic41148.somn.core.ui.theme.AudioEventSnoreLight
import dev.vic41148.somn.core.ui.theme.AudioEventTalk
import dev.vic41148.somn.core.ui.theme.SomnMotion
import java.time.Instant
import java.time.ZoneId
import java.util.Date
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow

/**
 * Legacy helper retained for compatibility with existing bucket unit tests.
 * Picks which events the timeline canvas draws. At or under [maxBars] every event draws.
 * Above it, events are bucketed by session fraction and only the loudest event per bucket
 * draws (always preserving [selectedEventId]).
 */
internal fun bucketTimelineEvents(
    events: List<AudioEvent>,
    sessionStartTime: Long,
    sessionDurationMillis: Long,
    selectedEventId: Long? = null,
    maxBars: Int = MAX_TIMELINE_BARS
): List<AudioEvent> {
    if (events.size <= maxBars || sessionDurationMillis <= 0) return events
    val bucketed = events.groupBy { event ->
        val fraction = ((event.timestampMillis - sessionStartTime).toFloat() /
            sessionDurationMillis).coerceIn(0f, 1f)
        (fraction * maxBars).toInt().coerceIn(0, maxBars - 1)
    }.values.mapNotNull { bucket -> bucket.maxByOrNull { it.intensityDecibels } }
    val selected = events.firstOrNull { it.id == selectedEventId }
    return if (selected != null && bucketed.none { it.id == selected.id }) {
        bucketed + selected
    } else {
        bucketed
    }
}

/** Above this many events the legacy bucket helper groups markers per pixel column. */
private const val MAX_TIMELINE_BARS = 240
private const val SPARSE_CEILING_FLOOR = 4
private const val BAR_POWER_EXPONENT = 0.65f
private const val MAX_DEFAULT_LANES = 4

internal fun timelineBucketCount(widthPx: Float, pxPerBar: Float = 2f): Int {
    if (!widthPx.isFinite() || widthPx <= 0f || pxPerBar <= 0f) return MAX_TIMELINE_BARS
    return (widthPx / pxPerBar).toInt().coerceIn(1, MAX_TIMELINE_BARS * 16)
}

internal fun timelineMinBarWidthPx(allocatedPxPerBar: Float, normalMinPx: Float): Float =
    if (allocatedPxPerBar < normalMinPx) minOf(2f, normalMinPx) else normalMinPx

/** Aggregated time bucket for a single swimlane inside [AudioTimeline]. */
internal data class AudioTimelineBin(
    val binIndex: Int,
    val startMillis: Long,
    val endMillis: Long,
    /** Ordered: selected first, then clip-bearing loudest first, then metadata-only loudest first. */
    val events: List<AudioEvent>,
    val maxDecibels: Int,
    val playableCount: Int,
    val containsSelected: Boolean
) {
    val count: Int get() = events.size
    val hasClip: Boolean get() = playableCount > 0
    val representativeEvent: AudioEvent get() = events.first()
}

/**
 * Picks how many equal time bins fit calmly inside a swimlane of [widthDp].
 * Targets ~8.5dp pitch (`20..40` bins) so bars stay readable with clean gaps.
 */
internal fun swimlaneBinCount(widthDp: Float, targetSlotDp: Float = 8.5f): Int {
    if (!widthDp.isFinite() || widthDp <= 0f || !targetSlotDp.isFinite() || targetSlotDp <= 0f) {
        return 32
    }
    return floor(widthDp / targetSlotDp).toInt().coerceIn(20, 40)
}

/**
 * Power-dampened global density scale with a sparse-night ceiling floor so dense nights
 * preserve true cross-lane magnitude and sparse nights render as calm mid-height markers.
 */
internal fun swimlaneBarHeightFraction(
    binCount: Int,
    globalMaxBinCount: Int
): Float {
    if (binCount <= 0) return 0f
    val ceiling = maxOf(globalMaxBinCount, SPARSE_CEILING_FLOOR).toFloat()
    return (binCount.toFloat() / ceiling).pow(BAR_POWER_EXPONENT).coerceIn(0f, 1f)
}

internal fun binSwimlaneEvents(
    events: List<AudioEvent>,
    sessionStartTime: Long,
    sessionDurationMillis: Long,
    binCount: Int,
    selectedEventId: Long? = null
): List<AudioTimelineBin> {
    if (events.isEmpty() || sessionDurationMillis <= 0L || binCount <= 0) return emptyList()
    return events
        .groupBy { event ->
            val fraction = ((event.timestampMillis - sessionStartTime).toDouble() /
                sessionDurationMillis.toDouble()).coerceIn(0.0, 0.9999999)
            (fraction * binCount).toInt().coerceIn(0, binCount - 1)
        }
        .entries
        .sortedBy { it.key }
        .map { (binIdx, binEvents) ->
            val sorted = binEvents.sortedWith(
                compareByDescending<AudioEvent> { it.id == selectedEventId }
                    .thenByDescending { it.clipPath != null }
                    .thenByDescending { it.intensityDecibels }
                    .thenBy { it.timestampMillis }
            )
            AudioTimelineBin(
                binIndex = binIdx,
                startMillis = sessionStartTime + (sessionDurationMillis * binIdx) / binCount,
                endMillis = sessionStartTime + (sessionDurationMillis * (binIdx + 1)) / binCount,
                events = sorted,
                maxDecibels = sorted.maxOf { it.intensityDecibels },
                playableCount = sorted.count { it.clipPath != null },
                containsSelected = selectedEventId != null && sorted.any { it.id == selectedEventId }
            )
        }
}

/**
 * Whole-hour interior clock ticks reusing [hypnogramHourLabelsForSpan] for visual cohesion,
 * stepped by session duration and pruned when within [minEdgeClearanceDp] of start/end labels.
 */
internal fun computeAudioAxisTicks(
    sessionStartTime: Long,
    sessionDurationMillis: Long,
    plotWidthDp: Float,
    zone: ZoneId,
    use24h: Boolean,
    minEdgeClearanceDp: Float = 48f
): List<Pair<Float, String>> {
    if (sessionDurationMillis <= 0L || plotWidthDp <= 0f) return emptyList()
    val hours = sessionDurationMillis / 3_600_000.0
    val stepHours = when {
        hours <= 5.5 -> 1
        hours <= 12.5 -> 2
        hours <= 18.0 -> 3
        else -> 4
    }
    val edgeFrac = (minEdgeClearanceDp / plotWidthDp).coerceIn(0.10f, 0.28f)
    val allHours = hypnogramHourLabelsForSpan(
        startMillis = sessionStartTime,
        endMillis = sessionStartTime + sessionDurationMillis,
        zone = zone,
        use24h = use24h
    )
    return allHours.filter { (frac, _) ->
        if (frac < edgeFrac || frac > 1f - edgeFrac) return@filter false
        if (stepHours == 1) return@filter true
        val boundaryMs = sessionStartTime + (sessionDurationMillis * frac).toLong()
        val hour = Instant.ofEpochMilli(boundaryMs).atZone(zone).hour
        hour % stepHours == 0
    }
}

internal fun findNearestBinIndex(
    tapX: Float,
    plotWidthPx: Float,
    binCount: Int,
    bins: List<AudioTimelineBin>,
    maxSnapPx: Float,
    rtl: Boolean
): Int? {
    if (bins.isEmpty() || plotWidthPx <= 0f || binCount <= 0) return null
    val slotWidth = plotWidthPx / binCount
    var bestBin: AudioTimelineBin? = null
    var bestDist = maxSnapPx
    for (bin in bins) {
        val visualIdx = if (rtl) (binCount - 1 - bin.binIndex) else bin.binIndex
        val centerX = (visualIdx + 0.5f) * slotWidth
        val dist = abs(tapX - centerX)
        if (dist <= bestDist) {
            bestDist = dist
            bestBin = bin
        }
    }
    return bestBin?.binIndex
}

/** Screen-reader and legend label per audio event type. */
fun AudioEventType.label(): String = when (this) {
    AudioEventType.TALK -> "Talk"
    AudioEventType.SNORE -> "Snore"
    AudioEventType.COUGH -> "Cough"
    AudioEventType.SNEEZE -> "Sneeze"
    AudioEventType.BREATHING -> "Breathing"
    AudioEventType.MOVEMENT -> "Movement"
    AudioEventType.AMBIENT -> "Ambient"
    AudioEventType.DEVICE_NOISE -> "Device noise"
    AudioEventType.ANOMALY -> "Other"
}

@Composable
fun AudioEventType.localizedLabel(): String = stringResource(
    when (this) {
        AudioEventType.TALK -> R.string.audio_event_talk
        AudioEventType.SNORE -> R.string.audio_event_snore
        AudioEventType.COUGH -> R.string.audio_event_cough
        AudioEventType.SNEEZE -> R.string.audio_event_sneeze
        AudioEventType.BREATHING -> R.string.audio_event_breathing
        AudioEventType.MOVEMENT -> R.string.audio_event_movement
        AudioEventType.AMBIENT -> R.string.audio_event_ambient
        AudioEventType.DEVICE_NOISE -> R.string.audio_event_device_noise
        AudioEventType.ANOMALY -> R.string.audio_event_other
    }
)

private data class SwimlaneModel(
    val key: String,
    val label: String,
    val color: Color,
    val events: List<AudioEvent>,
    val foldedTypeCount: Int = 0
)

private data class InspectedBin(
    val laneKey: String,
    val binIndex: Int,
    val eventIndex: Int = 0
)

/**
 * Full-session audio event timeline rendered as separate density-binned swimlanes per
 * active event type with whole-hour clock ticks, additive clip dots (only when clips
 * exist), and a lightweight inline two-step bin inspector. Wrap in [SleepCard].
 */
@Composable
fun AudioTimeline(
    events: List<AudioEvent>,
    sessionStartTime: Long,
    sessionDurationMillis: Long,
    startLabel: String,
    endLabel: String,
    modifier: Modifier = Modifier,
    selectedEventId: Long? = null,
    onEventSelected: (AudioEvent) -> Unit = {},
    formatTime: ((Long) -> String)? = null,
    zone: ZoneId = ZoneId.systemDefault(),
    use24h: Boolean? = null,
    playingEventId: Long? = null,
    isPlaying: Boolean = false,
    onPlayClip: ((AudioEvent) -> Unit)? = null
) {
    if (events.isEmpty() || sessionDurationMillis <= 0L) return

    val context = LocalContext.current
    val resolvedUse24h = use24h ?: DateFormat.is24HourFormat(context)
    val resolvedFormatTime: (Long) -> String = remember(context, formatTime) {
        formatTime ?: { ms -> DateFormat.getTimeFormat(context).format(Date(ms)) }
    }

    val isLightSurface = MaterialTheme.colorScheme.surfaceContainerLow.luminance() > 0.5f
    val talkColor = AudioEventTalk
    val snoreColor = if (isLightSurface) AudioEventSnoreLight else AudioEventSnore
    val coughColor = AudioEventCough
    val otherColor = MaterialTheme.colorScheme.onSurfaceVariant
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.24f)
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val selectionColor = MaterialTheme.colorScheme.primary

    fun colorFor(type: AudioEventType): Color = when (type) {
        AudioEventType.TALK -> talkColor
        AudioEventType.SNORE -> snoreColor
        AudioEventType.COUGH, AudioEventType.SNEEZE -> coughColor
        AudioEventType.BREATHING,
        AudioEventType.MOVEMENT,
        AudioEventType.AMBIENT,
        AudioEventType.DEVICE_NOISE,
        AudioEventType.ANOMALY -> otherColor
    }

    val eventLabels = AudioEventType.entries.associateWith { it.localizedLabel() }
    val otherLabel = stringResource(R.string.audio_event_other)

    var showAllLanes by remember(events) { mutableStateOf(false) }
    val groupedTypes = remember(events) {
        AudioEventType.entries
            .mapNotNull { type ->
                val group = events.filter { it.type == type }
                if (group.isEmpty()) null else type to group
            }
            .sortedWith(
                compareByDescending<Pair<AudioEventType, List<AudioEvent>>> { (_, g) ->
                    g.any { it.isNotableSound() }
                }.thenByDescending { (_, g) -> g.size }
            )
    }

    val lanes = remember(groupedTypes, showAllLanes, isLightSurface, otherColor, eventLabels) {
        if (groupedTypes.size <= MAX_DEFAULT_LANES || showAllLanes) {
            groupedTypes.map { (type, group) ->
                SwimlaneModel(
                    key = type.name,
                    label = eventLabels.getValue(type),
                    color = colorFor(type),
                    events = group
                )
            }
        } else {
            val top = groupedTypes.take(MAX_DEFAULT_LANES - 1).map { (type, group) ->
                SwimlaneModel(
                    key = type.name,
                    label = eventLabels.getValue(type),
                    color = colorFor(type),
                    events = group
                )
            }
            val tail = groupedTypes.drop(MAX_DEFAULT_LANES - 1)
            top + SwimlaneModel(
                key = "FOLDED_OTHER",
                label = otherLabel,
                color = otherColor,
                events = tail.flatMap { it.second },
                foldedTypeCount = tail.size
            )
        }
    }

    val sessionHasAnyClips = remember(events) { events.any { it.clipPath != null } }
    val density = LocalDensity.current
    // Custom Canvas drawing never inherits RTL mirroring; mirror the time axis explicitly.
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    var inspected by remember(events) { mutableStateOf<InspectedBin?>(null) }

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val plotWidthDp = maxWidth.value
        val binCount = remember(plotWidthDp) { swimlaneBinCount(plotWidthDp) }
        val laneBins = remember(lanes, sessionStartTime, sessionDurationMillis, binCount, selectedEventId) {
            lanes.associate { lane ->
                lane.key to binSwimlaneEvents(
                    events = lane.events,
                    sessionStartTime = sessionStartTime,
                    sessionDurationMillis = sessionDurationMillis,
                    binCount = binCount,
                    selectedEventId = selectedEventId
                )
            }
        }
        val globalMaxBinCount = remember(laneBins) {
            laneBins.values.flatten().maxOfOrNull { it.count } ?: 1
        }
        val interiorTicks = remember(sessionStartTime, sessionDurationMillis, plotWidthDp, zone, resolvedUse24h) {
            computeAudioAxisTicks(
                sessionStartTime = sessionStartTime,
                sessionDurationMillis = sessionDurationMillis,
                plotWidthDp = plotWidthDp,
                zone = zone,
                use24h = resolvedUse24h
            )
        }

        // Sync external selection (e.g., user tapped Next in AudioNowPlayingDeck)
        LaunchedEffect(selectedEventId, laneBins) {
            if (selectedEventId == null) return@LaunchedEffect
            for (lane in lanes) {
                val bins = laneBins[lane.key].orEmpty()
                val match = bins.firstOrNull { bin -> bin.events.any { it.id == selectedEventId } }
                if (match != null) {
                    val idx = match.events.indexOfFirst { it.id == selectedEventId }.coerceAtLeast(0)
                    inspected = InspectedBin(lane.key, match.binIndex, idx)
                    break
                }
            }
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            lanes.forEachIndexed { laneIndex, lane ->
                if (laneIndex > 0) Spacer(modifier = Modifier.height(8.dp))
                val bins = laneBins[lane.key].orEmpty()
                val laneClipCount = remember(lane.events) { lane.events.count { it.clipPath != null } }
                val barTrackHeight = 28.dp
                val pipStripHeight = if (sessionHasAnyClips) 6.dp else 0.dp
                val laneDescription = stringResource(
                    R.string.audio_event_count,
                    lane.label,
                    lane.events.size
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics(mergeDescendants = true) {
                            contentDescription = laneDescription
                            role = Role.Button
                            onClick {
                                val target = bins.maxByOrNull { it.playableCount * 1000 + it.count }
                                if (target != null) {
                                    inspected = InspectedBin(lane.key, target.binIndex, 0)
                                    onEventSelected(target.representativeEvent)
                                    true
                                } else {
                                    false
                                }
                            }
                        }
                ) {
                    // Lane header (18dp)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(18.dp)
                    ) {
                        Surface(
                            modifier = Modifier.size(8.dp),
                            shape = CircleShape,
                            color = lane.color
                        ) {}
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = lane.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (lane.foldedTypeCount > 1) {
                            Text(
                                text = "+${lane.foldedTypeCount}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .clickable { showAllLanes = true }
                                    .padding(horizontal = 6.dp)
                            )
                        }
                        Text(
                            text = "${lane.events.size}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (laneClipCount > 0) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Icon(
                                imageVector = Icons.Default.GraphicEq,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(12.dp)
                            )
                            Spacer(modifier = Modifier.width(2.dp))
                            Text(
                                text = "$laneClipCount",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    val snapPx = with(density) { 24.dp.toPx() }
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(barTrackHeight + pipStripHeight)
                            .pointerInput(bins, binCount, rtl, lane.key) {
                                detectTapGestures { tap ->
                                    val hitIdx = findNearestBinIndex(
                                        tapX = tap.x,
                                        plotWidthPx = size.width.toFloat(),
                                        binCount = binCount,
                                        bins = bins,
                                        maxSnapPx = snapPx,
                                        rtl = rtl
                                    )
                                    if (hitIdx == null) {
                                        inspected = null
                                    } else if (inspected?.laneKey == lane.key && inspected?.binIndex == hitIdx) {
                                        inspected = null
                                    } else {
                                        inspected = InspectedBin(lane.key, hitIdx, 0)
                                        bins.firstOrNull { it.binIndex == hitIdx }?.let {
                                            onEventSelected(it.representativeEvent)
                                        }
                                    }
                                }
                            }
                            .pointerInput(bins, binCount, rtl, lane.key) {
                                detectHorizontalDragGestures { change, _ ->
                                    change.consume()
                                    val hitIdx = findNearestBinIndex(
                                        tapX = change.position.x,
                                        plotWidthPx = size.width.toFloat(),
                                        binCount = binCount,
                                        bins = bins,
                                        maxSnapPx = snapPx,
                                        rtl = rtl
                                    ) ?: return@detectHorizontalDragGestures
                                    if (inspected?.laneKey != lane.key || inspected?.binIndex != hitIdx) {
                                        inspected = InspectedBin(lane.key, hitIdx, 0)
                                        bins.firstOrNull { it.binIndex == hitIdx }?.let {
                                            onEventSelected(it.representativeEvent)
                                        }
                                    }
                                }
                            }
                    ) {
                        val barAreaHeight = barTrackHeight.toPx()
                        val trackRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
                        val strokePx = 1.dp.toPx()
                        val slotWidth = size.width / binCount

                        // Subtle track backdrop
                        drawRoundRect(
                            color = trackColor,
                            topLeft = Offset.Zero,
                            size = Size(size.width, barAreaHeight),
                            cornerRadius = trackRadius
                        )

                        // Cross-lane vertical highlight for currently inspected time bin
                        inspected?.let { active ->
                            val visualIdx = if (rtl) (binCount - 1 - active.binIndex) else active.binIndex
                            drawRect(
                                color = selectionColor.copy(alpha = 0.08f),
                                topLeft = Offset(visualIdx * slotWidth, 0f),
                                size = Size(slotWidth, barAreaHeight)
                            )
                        }

                        // Whole-hour vertical reference gridlines
                        interiorTicks.forEach { (frac, _) ->
                            val x = (if (rtl) 1f - frac else frac) * size.width
                            drawLine(
                                color = gridColor.copy(alpha = 0.28f),
                                start = Offset(x, 0f),
                                end = Offset(x, barAreaHeight),
                                strokeWidth = strokePx
                            )
                        }

                        // Crisp baseline inside canvas bounds
                        val baselineY = barAreaHeight - strokePx / 2f
                        drawLine(
                            color = gridColor.copy(alpha = 0.55f),
                            start = Offset(0f, baselineY),
                            end = Offset(size.width, baselineY),
                            strokeWidth = strokePx
                        )

                        if (bins.isEmpty()) return@Canvas

                        val gapPx = (slotWidth * 0.24f).coerceIn(1.5.dp.toPx(), 3.dp.toPx())
                        val barWidth = (slotWidth - gapPx).coerceAtLeast(3.dp.toPx())
                        val minBarH = 4.dp.toPx()
                        val maxBarH = (barAreaHeight - 2.dp.toPx()).coerceAtLeast(minBarH)
                        val barCorner = CornerRadius(
                            minOf(barWidth / 2f, 2.5.dp.toPx()),
                            minOf(barWidth / 2f, 2.5.dp.toPx())
                        )
                        val pipRadius = 1.5.dp.toPx()
                        val pipCenterY = barAreaHeight + 3.dp.toPx()
                        val hasSelection = inspected != null

                        bins.forEach { bin ->
                            val visualIdx = if (rtl) (binCount - 1 - bin.binIndex) else bin.binIndex
                            val startX = (visualIdx * slotWidth + gapPx / 2f)
                                .coerceIn(0f, maxOf(0f, size.width - barWidth))
                            val frac = swimlaneBarHeightFraction(bin.count, globalMaxBinCount)
                            val barHeight = minBarH + (maxBarH - minBarH) * frac
                            val topY = barAreaHeight - barHeight
                            val isSelectedBar = inspected?.laneKey == lane.key &&
                                inspected?.binIndex == bin.binIndex

                            val alpha = when {
                                isSelectedBar -> 1f
                                hasSelection -> 0.35f
                                else -> 0.90f
                            }

                            drawRoundRect(
                                color = lane.color.copy(alpha = alpha),
                                topLeft = Offset(startX, topY),
                                size = Size(barWidth, barHeight),
                                cornerRadius = barCorner
                            )

                            if (isSelectedBar) {
                                drawRoundRect(
                                    color = selectionColor,
                                    topLeft = Offset(startX, topY),
                                    size = Size(barWidth, barHeight),
                                    cornerRadius = barCorner,
                                    style = Stroke(width = 1.5.dp.toPx())
                                )
                            }

                            // Additive clip indicator (only on sessions with >= 1 recording)
                            if (sessionHasAnyClips && bin.hasClip) {
                                drawCircle(
                                    color = lane.color.copy(alpha = if (hasSelection && !isSelectedBar) 0.4f else 0.95f),
                                    radius = pipRadius,
                                    center = Offset(startX + barWidth / 2f, pipCenterY)
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // X-axis aligned to exact gridline fractions (matches Hypnogram.kt)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(18.dp)
            ) {
                Text(
                    text = startLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.align(Alignment.CenterStart)
                )
                val maxInteriorOffset = (plotWidthDp - 34f).coerceAtLeast(0f)
                interiorTicks.forEach { (frac, label) ->
                    val xDp = if (rtl) plotWidthDp * (1f - frac) else plotWidthDp * frac
                    val clampedX = (xDp - 14f).coerceIn(0f, maxInteriorOffset)
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .offset(x = clampedX.dp)
                    )
                }
                Text(
                    text = endLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.align(Alignment.CenterEnd)
                )
            }

            // Two-step inline bin inspector strip
            val activeLane = inspected?.let { sel -> lanes.firstOrNull { it.key == sel.laneKey } }
            val activeBin = inspected?.let { sel ->
                laneBins[sel.laneKey]?.firstOrNull { it.binIndex == sel.binIndex }
            }
            val activeEventIndex = inspected?.eventIndex?.coerceIn(0, (activeBin?.count ?: 1) - 1) ?: 0
            val activeEvent = activeBin?.events?.getOrNull(activeEventIndex)

            AnimatedVisibility(
                visible = activeLane != null && activeBin != null && activeEvent != null,
                enter = SomnMotion.expandTop(),
                exit = SomnMotion.collapseTop()
            ) {
                if (activeLane != null && activeBin != null && activeEvent != null) {
                    val eventIsPlaying = isPlaying && playingEventId == activeEvent.id
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)
                        ) {
                            Surface(
                                modifier = Modifier.size(8.dp),
                                shape = CircleShape,
                                color = activeLane.color
                            ) {}
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                val timeText = if (activeBin.count == 1) {
                                    resolvedFormatTime(activeEvent.timestampMillis)
                                } else {
                                    "${resolvedFormatTime(activeBin.startMillis)}–${resolvedFormatTime(activeBin.endMillis)}"
                                }
                                Text(
                                    text = "${activeEvent.type.localizedLabel()} · $timeText",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${activeEvent.intensityDecibels} dB · ${activeEvent.durationSeconds}s",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }

                            if (activeBin.count > 1) {
                                IconButton(
                                    onClick = {
                                        val prev = (activeEventIndex - 1 + activeBin.count) % activeBin.count
                                        inspected = inspected?.copy(eventIndex = prev)
                                        onEventSelected(activeBin.events[prev])
                                    }
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                        contentDescription = null
                                    )
                                }
                                Text(
                                    text = "${activeEventIndex + 1}/${activeBin.count}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                IconButton(
                                    onClick = {
                                        val next = (activeEventIndex + 1) % activeBin.count
                                        inspected = inspected?.copy(eventIndex = next)
                                        onEventSelected(activeBin.events[next])
                                    }
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                        contentDescription = null
                                    )
                                }
                            }

                            if (activeEvent.clipPath != null) {
                                FilledTonalIconButton(
                                    onClick = {
                                        if (onPlayClip != null) onPlayClip(activeEvent)
                                        else onEventSelected(activeEvent)
                                    }
                                ) {
                                    Icon(
                                        imageVector = if (eventIsPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                        contentDescription = null
                                    )
                                }
                            }

                            IconButton(onClick = { inspected = null }) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
