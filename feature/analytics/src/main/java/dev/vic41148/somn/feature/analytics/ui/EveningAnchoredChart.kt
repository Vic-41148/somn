package dev.vic41148.somn.feature.analytics.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.vic41148.somn.core.domain.model.SessionType
import dev.vic41148.somn.core.domain.model.SleepSession
import dev.vic41148.somn.core.ui.components.SleepCard
import dev.vic41148.somn.feature.analytics.R
import java.time.LocalDate
import java.time.ZoneId

/**
 * 4.10 (F11): evening-anchored sleep bars. Each row is one evening day —
 * 18:00 to next-day 18:00 — so an overnight block belongs to the evening it
 * started in and is never split at midnight the way calendar-day charts do.
 */
internal data class EveningBar(
    val date: LocalDate,
    val startMinute: Float,
    val endMinute: Float,
    val sessionId: Long,
    val isNap: Boolean,
    val windowMinutes: Float = 1440f
)

/**
 * Evening window date for a timestamp: anything before 18:00 local time belongs
 * to the previous calendar day's 18:00-to-18:00 evening window.
 */
internal fun eveningAnchorDate(startMillis: Long, zone: ZoneId): LocalDate {
    val local = java.time.Instant.ofEpochMilli(startMillis).atZone(zone)
    return if (local.hour < 18) local.toLocalDate().minusDays(1) else local.toLocalDate()
}

/**
 * Projects sessions onto [dayCount] evening-anchored rows ending at
 * [anchorDate]. Returns one bar per overlapping session; when nothing
 * overlapped at all, one empty placeholder bar per row (sessionId -1,
 * zero width) so callers can still render the row skeleton.
 */
internal fun eveningAnchoredBars(
    sessions: List<SleepSession>,
    zone: ZoneId,
    anchorDate: LocalDate,
    dayCount: Int
): List<EveningBar> {
    require(dayCount >= 1) { "dayCount must be at least 1" }
    val completed = sessions.filter { it.isCompleted && it.endTimeMillis > it.startTimeMillis }
    val bars = (dayCount - 1 downTo 0).flatMap { daysBack ->
        val date = anchorDate.minusDays(daysBack.toLong())
        val windowStartMillis = date.atTime(18, 0).atZone(zone).toInstant().toEpochMilli()
        val windowEndMillis = date.plusDays(1).atTime(18, 0).atZone(zone).toInstant().toEpochMilli()
        val windowMinutes = ((windowEndMillis - windowStartMillis) / 60_000f).coerceAtLeast(1f)
        completed.mapNotNull { session ->
            val overlapStart = maxOf(session.startTimeMillis, windowStartMillis)
            val overlapEnd = minOf(session.endTimeMillis, windowEndMillis)
            if (overlapEnd <= overlapStart) {
                null
            } else {
                EveningBar(
                    date = date,
                    startMinute = (overlapStart - windowStartMillis) / 60_000f,
                    endMinute = (overlapEnd - windowStartMillis) / 60_000f,
                    sessionId = session.id,
                    isNap = session.sessionType == SessionType.NAP || session.sessionType == SessionType.COMMUTE,
                    windowMinutes = windowMinutes
                )
            }
        }
    }
    return bars.ifEmpty {
        (dayCount - 1 downTo 0).map { daysBack ->
            EveningBar(anchorDate.minusDays(daysBack.toLong()), 0f, 0f, -1L, false)
        }
    }
}

/** Card wrapper: caption makes the honest 18:00 anchoring explicit. */
@Composable
fun EveningAnchoredCard(
    sessions: List<SleepSession>,
    modifier: Modifier = Modifier
) {
    val zone = remember { ZoneId.systemDefault() }
    val anchorDate = remember(sessions) {
        sessions.maxByOrNull { it.startTimeMillis }
            ?.let { eveningAnchorDate(it.startTimeMillis, zone) }
            ?: eveningAnchorDate(System.currentTimeMillis(), zone)
    }
    val bars = remember(sessions, anchorDate) {
        eveningAnchoredBars(sessions, zone, anchorDate, dayCount = 14)
    }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val mainColor = MaterialTheme.colorScheme.primary
    val napColor = MaterialTheme.colorScheme.secondary
    val gridColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.18f)

    SleepCard(modifier = modifier) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = stringResource(R.string.evening_chart_title),
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                text = stringResource(R.string.evening_chart_caption),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))
            // Hour axis across the 18:00-to-18:00 window, matching the gridlines:
            // without labels the raster bars are unreadable clock positions.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween
            ) {
                listOf("18", "00", "06", "12", "18").forEach { label ->
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(modifier = Modifier.height(2.dp))
            val rowCount = 14
            Box(modifier = Modifier.fillMaxWidth().height((rowCount * 18).dp)) {
                Canvas(modifier = Modifier.matchParentSize()) {
                    val rowHeightPx = size.height / rowCount
                    // 6-hour gridlines across the 24h evening window.
                    for (hour in 0..24 step 6) {
                        val fraction = hour / 24f
                        val x = if (rtl) size.width * (1f - fraction) else size.width * fraction
                        drawLine(color = gridColor, start = Offset(x, 0f), end = Offset(x, size.height))
                    }
                    bars.forEach { bar ->
                        if (bar.sessionId < 0) return@forEach
                        val rowIndex = bar.date.toEpochDay() -
                            anchorDate.minusDays(13).toEpochDay()
                        if (rowIndex !in 0 until rowCount) return@forEach
                        val top = rowIndex.toFloat() * rowHeightPx
                        val startFraction = (bar.startMinute / bar.windowMinutes).coerceIn(0f, 1f)
                        val endFraction = (bar.endMinute / bar.windowMinutes).coerceIn(0f, 1f)
                        val left = if (rtl) size.width * (1f - endFraction) else size.width * startFraction
                        val width = ((endFraction - startFraction) * size.width).coerceAtLeast(2f)
                        val barHeight = rowHeightPx * if (bar.isNap) 0.5f else 0.75f
                        drawRect(
                            color = if (bar.isNap) napColor else mainColor,
                            topLeft = Offset(left, top + (rowHeightPx - barHeight) / 2f),
                            size = Size(width = width, height = barHeight)
                        )
                    }
                }
            }
        }
    }
}
