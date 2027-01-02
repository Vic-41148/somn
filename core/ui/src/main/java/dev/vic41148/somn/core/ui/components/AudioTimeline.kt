package dev.vic41148.somn.core.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.vic41148.somn.core.domain.model.AudioEvent
import dev.vic41148.somn.core.domain.model.AudioEventType
import dev.vic41148.somn.core.ui.R
import dev.vic41148.somn.core.ui.theme.AudioEventCough
import dev.vic41148.somn.core.ui.theme.AudioEventSnore
import dev.vic41148.somn.core.ui.theme.AudioEventTalk
import kotlin.math.abs

/**
 * Picks which events the timeline canvas draws. At or under [maxBars] every event draws.
 * Above it, events are bucketed by session fraction (pixel column) and only the loudest
 * event per bucket draws — drawing thousands of minimum-width bars overdraws them into a
 * clipped solid mass. The selected event is always included so its outline is never
 * bucketed away. Pure function of the inputs so the policy is unit-testable without a
 * Canvas; tap hit-testing always searches the full list.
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

/** Above this many events the timeline buckets markers per pixel column (see Canvas). */
private const val MAX_TIMELINE_BARS = 240

/**
 * F-4: bucket count derived from the actual canvas width (at most one bar per
 * ~2px column) instead of a fixed 240-bar cap unrelated to the surface, which
 * overdrew into a solid wall at 288 events on a ~323dp canvas.
 */
internal fun timelineBucketCount(widthPx: Float, pxPerBar: Float = 2f): Int {
    if (!widthPx.isFinite() || widthPx <= 0f || pxPerBar <= 0f) return MAX_TIMELINE_BARS
    return (widthPx / pxPerBar).toInt().coerceIn(1, MAX_TIMELINE_BARS * 16)
}

/**
 * F-4: minimum bar width in px. Sparse timelines keep the comfortable
 * [normalMinPx] floor; dense ones (allocated column narrower than the floor)
 * drop to a 2px hairline so bars stay distinct instead of overdrawing.
 */
internal fun timelineMinBarWidthPx(allocatedPxPerBar: Float, normalMinPx: Float): Float =
    if (allocatedPxPerBar < normalMinPx) minOf(2f, normalMinPx) else normalMinPx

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

/**
 * Full-session audio event strip: one tappable marker per event, bar height scaled by
 * loudness, full alpha for events that kept a recording. Tapping a marker calls
 * [onEventSelected], the caller decides whether that plays a clip. Wrap in [SleepCard].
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
    onEventSelected: (AudioEvent) -> Unit = {}
) {
    if (events.isEmpty() || sessionDurationMillis <= 0) return

    val talkColor = AudioEventTalk
    val snoreColor = AudioEventSnore
    val coughColor = AudioEventCough
    val otherColor = MaterialTheme.colorScheme.onSurfaceVariant
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val selectionColor = MaterialTheme.colorScheme.primary
    fun AudioEvent.color() = when (type) {
        AudioEventType.TALK -> talkColor
        AudioEventType.SNORE -> snoreColor
        AudioEventType.COUGH, AudioEventType.SNEEZE -> coughColor
        AudioEventType.BREATHING,
        AudioEventType.MOVEMENT,
        AudioEventType.AMBIENT,
        AudioEventType.DEVICE_NOISE,
        AudioEventType.ANOMALY -> otherColor
    }

    val counts = remember(events) { events.groupingBy { it.type }.eachCount() }
    val eventLabels = AudioEventType.entries.associateWith { it.localizedLabel() }
    val summary = stringResource(
        R.string.audio_timeline_summary,
        AudioEventType.entries.mapNotNull { type ->
            counts[type]?.let { "$it ${eventLabels.getValue(type).lowercase()}" }
        }.joinToString(", ")
    )
    val density = LocalDensity.current
    // Custom Canvas drawing never inherits RTL mirroring, mirror the time axis explicitly.
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    fun xFor(timestampMillis: Long, width: Float): Float {
        val fraction = ((timestampMillis - sessionStartTime).toFloat() / sessionDurationMillis)
            .coerceIn(0f, 1f)
        return (if (rtl) 1f - fraction else fraction) * width
    }

    Column(modifier = modifier.fillMaxWidth()) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            AudioEventType.entries.forEach { type ->
                val count = counts[type] ?: return@forEach
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        modifier = Modifier.size(10.dp),
                        shape = CircleShape,
                        color = when (type) {
                            AudioEventType.TALK -> talkColor
                            AudioEventType.SNORE -> snoreColor
                            AudioEventType.COUGH, AudioEventType.SNEEZE -> coughColor
                            AudioEventType.BREATHING,
                            AudioEventType.MOVEMENT,
                            AudioEventType.AMBIENT,
                            AudioEventType.DEVICE_NOISE,
                            AudioEventType.ANOMALY -> otherColor
                        }
                    ) {}
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.audio_event_count, eventLabels.getValue(type), count),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(96.dp)
                .semantics {
                    contentDescription = summary
                    role = Role.Image
                }
                .pointerInput(events, sessionStartTime, sessionDurationMillis, rtl) {
                    detectTapGestures { tap ->
                        val slopPx = with(density) { 24.dp.toPx() }
                        val hit = events.minByOrNull { event ->
                            abs(tap.x - xFor(event.timestampMillis, size.width.toFloat()))
                        }
                        hit?.let { event ->
                            if (abs(tap.x - xFor(event.timestampMillis, size.width.toFloat())) <= slopPx) {
                                onEventSelected(event)
                            }
                        }
                    }
                }
        ) {
            val normalBarMinPx = with(density) { 6.dp.toPx() }
            drawLine(
                color = gridColor,
                start = Offset(0f, size.height),
                end = Offset(size.width, size.height),
                strokeWidth = 2f
            )
            // F-4: bucket by actual canvas pixel width, and only keep the 6dp
            // bar-width floor when the allocated column can afford it.
            val toDraw = bucketTimelineEvents(
                events = events,
                sessionStartTime = sessionStartTime,
                sessionDurationMillis = sessionDurationMillis,
                selectedEventId = selectedEventId,
                maxBars = timelineBucketCount(size.width)
            )
            val allocatedPx = if (toDraw.isNotEmpty()) size.width / toDraw.size else normalBarMinPx
            val barMinPx = timelineMinBarWidthPx(allocatedPx, normalBarMinPx)
            toDraw.forEach { event ->
                val width = maxOf(
                    (event.durationSeconds * 1000f / sessionDurationMillis) * size.width,
                    barMinPx
                )
                // Clamp so bars (and the selection outline) never draw past the canvas edge.
                val startX = xFor(event.timestampMillis, size.width)
                    .coerceIn(0f, maxOf(0f, size.width - width))
                // Loudness-scaled bar so a loud cough reads louder than a faint snore.
                val loudness =
                    ((event.intensityDecibels - 30) / 60f).coerceIn(0f, 1f)
                val barHeight = size.height * (0.3f + 0.7f * loudness)
                val hasClip = event.clipPath != null
                drawRoundRect(
                    color = event.color().copy(alpha = if (hasClip) 1f else 0.45f),
                    topLeft = Offset(startX, size.height - barHeight),
                    size = Size(width, barHeight),
                    cornerRadius = CornerRadius(4f, 4f)
                )
                if (event.id == selectedEventId) {
                    drawRoundRect(
                        color = selectionColor,
                        topLeft = Offset(startX - 2f, size.height - barHeight - 2f),
                        size = Size(width + 4f, barHeight + 4f),
                        cornerRadius = CornerRadius(6f, 6f),
                        style = Stroke(width = 3f)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = startLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = endLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
