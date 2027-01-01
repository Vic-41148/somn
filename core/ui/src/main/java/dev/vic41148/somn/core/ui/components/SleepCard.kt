package dev.vic41148.somn.core.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Reusable card for sleep data display (session summaries, stats, etc.)
 */
@Composable
fun SleepCard(
    modifier: Modifier = Modifier,
    title: String? = null,
    containerColor: androidx.compose.ui.graphics.Color? = null,
    action: (@Composable () -> Unit)? = null,
    onHeaderClick: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = containerColor ?: MaterialTheme.colorScheme.surfaceContainerLow
        ),
        shape = MaterialTheme.shapes.large
    ) {
        Column(
            modifier = Modifier.padding(20.dp)
        ) {
            if (title != null) {
                Row(
                    modifier = if (onHeaderClick != null) {
                        Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .clickable(onClick = onHeaderClick)
                    } else {
                        Modifier.fillMaxWidth()
                    },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    action?.invoke()
                }
                Spacer(modifier = Modifier.height(12.dp))
            }
            content()
        }
    }
}

/**
 * Small chip to display a metric value with label.
 *
 * Pill standard (M3 chips/segmented-button rules applied to our custom stat pills):
 * fixed minimum height, equal-width siblings, centered single-line text with ellipsis.
 * Use inside [PillRow] with `Modifier.weight(1f)` so every pill in the row shares the
 * same height and width, never SpaceEvenly with wrap content, which is what made rows
 * of mixed-length values ("0h 2m" vs "100%") render ragged.
 */
@Composable
fun MetricChip(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null
) {
    val content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit = {
        // fillMaxSize is the actual centering fix: without it this Column wraps its
        // content and sits start-aligned in the card, so CenterHorizontally below only
        // centers text inside a left-hugging box, the "off-center pills" bug.
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.7f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }
    }
    if (onClick != null) {
        Card(
            onClick = onClick,
            modifier = modifier.heightIn(min = 68.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer
            ),
            shape = MaterialTheme.shapes.small,
            content = content
        )
    } else {
        Card(
            modifier = modifier.heightIn(min = 68.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer
            ),
            shape = MaterialTheme.shapes.small,
            content = content
        )
    }
}

/**
 * The only sanctioned row for [MetricChip]s. Fixes the row height to the tallest pill
 * ([IntrinsicSize.Max]) so every sibling fits its content fully and shorter ones stretch
 * via `fillMaxHeight` instead of floating, pair with `Modifier.weight(1f)` on each chip
 * for equal widths. (Min was tried: it pins the row to the smallest height and clips
 * chip text the moment a larger font scale makes content taller than the minimum.)
 */
@Composable
fun PillRow(
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Max),
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
        content = content
    )
}
