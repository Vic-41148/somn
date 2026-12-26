package dev.vic41148.somn.core.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Decides whether equal-width [SegmentedButton] cells would clip or break a label
 * mid-word at the current [fontScale] / viewport width (F-50).
 */
internal fun shouldWrapSegmentedLabels(
    maxLabelWidthPx: Float,
    segmentWidthPx: Float,
    segmentPaddingPx: Float,
    fontScale: Float
): Boolean = fontScale >= 1.4f || (segmentWidthPx > 0f && maxLabelWidthPx > (segmentWidthPx - segmentPaddingPx))

/**
 * Responsive single-choice segmented selector: uses a Material 3
 * [SingleChoiceSegmentedButtonRow] when every label fits cleanly on one line, and switches
 * to a wrapping [FlowRow] of single-line [FilterChip]s when enlarged font scaling (e.g.
 * `fontScale = 2.0`) or narrow screens would otherwise break labels mid-word (F-50).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun <T> AdaptiveSegmentedSelector(
    options: List<T>,
    selectedOption: T,
    labelFor: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier
) {
    if (options.isEmpty()) return
    val labels = options.map { labelFor(it) }
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelLarge
    val density = LocalDensity.current
    val fontScale = LocalConfiguration.current.fontScale

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val maxWidthPx = with(density) { maxWidth.toPx() }
        val segmentPaddingPx = with(density) { 36.dp.toPx() }
        val segmentWidthPx = maxWidthPx / options.size.coerceAtLeast(1)
        val maxLabelWidthPx = labels.maxOfOrNull { label ->
            textMeasurer.measure(
                text = label,
                style = labelStyle,
                maxLines = 1,
                softWrap = false
            ).size.width.toFloat()
        } ?: 0f

        if (shouldWrapSegmentedLabels(maxLabelWidthPx, segmentWidthPx, segmentPaddingPx, fontScale)) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                options.forEachIndexed { index, option ->
                    FilterChip(
                        selected = option == selectedOption,
                        onClick = { onSelect(option) },
                        label = {
                            Text(
                                text = labels[index],
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    )
                }
            }
        } else {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                options.forEachIndexed { index, option ->
                    SegmentedButton(
                        selected = option == selectedOption,
                        onClick = { onSelect(option) },
                        shape = SegmentedButtonDefaults.itemShape(
                            index = index,
                            count = options.size
                        ),
                        label = {
                            Text(
                                text = labels[index],
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    )
                }
            }
        }
    }
}
