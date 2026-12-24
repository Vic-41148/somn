package dev.vic41148.somn.app.navigation

// Gradle: androidx.graphics:graphics-shapes:1.0.1
//         implementation("androidx.graphics:graphics-shapes:1.0.1")

import android.os.SystemClock
import androidx.compose.ui.res.stringResource
import dev.vic41148.somn.app.R
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.graphics.shapes.CornerRounding
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import kotlin.math.roundToInt
import kotlinx.coroutines.withTimeoutOrNull

/** Hold time before the dock bubble appears. Shorter than the platform long-press (500 ms). */
private const val DOCK_LONG_PRESS_MS = 350L

/**
 * Floating dock bar. At rest it's a flat pill with the selected tab tinted.
 *
 * A short tap commits the tab on release, with no bubble, so the screen never
 * starts navigating under the finger. Holding for [DOCK_LONG_PRESS_MS] raises
 * the bubble over the tab under the finger; dragging then previews tabs and the
 * release commits one. Spatial motion (position, scale) shares one motionScheme
 * spring, color/alpha share the effects spec. The pill stays flat (no notch),
 * the bubble shadow carries the elevation and its shape morphs circle -> squircle.
 */
@Composable
fun SomnBottomBar(
    screens: List<Screen>,
    selectedIndex: Int,
    onSelect: (Screen) -> Unit,
    bubbleOnPress: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val count = screens.size

    val barHeight = 64.dp
    val bubbleSize = 56.dp
    val iconSize = 24.dp
    // How far the bubble's bottom edge dips into the pill zone. The rest of
    // the bubble overflows above the bar onto the content behind (neither the
    // Box nor the Scaffold slot clips it), so no dead reserve space is kept
    // for it, an empty reserve would paint as a black band over content.
    val bubbleOverlap = 10.dp
    val pillShape = remember { RoundedCornerShape(percent = 50) }

    var barWidthPx by remember { mutableFloatStateOf(0f) }
    fun xFor(index: Int): Float {
        if (barWidthPx <= 0f) return 0f
        val slot = barWidthPx / count
        return slot * (index + 0.5f)
    }
    fun indexAt(xPx: Float): Int {
        if (barWidthPx <= 0f) return selectedIndex
        val raw = ((xPx / barWidthPx) * count).toInt().coerceIn(0, count - 1)
        return if (isRtl) count - 1 - raw else raw
    }

    // The bubble only exists while a finger is down.
    var pressedIndex by remember { mutableIntStateOf(-1) }
    val pressing = pressedIndex >= 0
    val bubbleRider = (if (pressing) pressedIndex else selectedIndex).coerceIn(0, count - 1)

    // One coherent motion source: springs for spatial changes (position, scale),
    // a tween for color. (motionScheme is internal in material3 1.4.0, so the
    // specs are spelled out until it goes public.)
    val glideSpec = spring<Float>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMedium,
    )
    val popSpec = spring<Float>(
        dampingRatio = Spring.DampingRatioMediumBouncy,
        stiffness = Spring.StiffnessMedium,
    )
    val sizeSpec = spring<Dp>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMedium,
    )
    val tintSpec = tween<Color>(durationMillis = 200)

    val scoopX by animateFloatAsState(
        targetValue = xFor(bubbleRider),
        animationSpec = glideSpec,
        label = "dockBubbleX",
    )
    // Allowed to overshoot past 1 slightly for a soft bounce on pop-in, only
    // the alpha derived from it gets coerced, not the scale.
    val pressProgress by animateFloatAsState(
        targetValue = if (pressing) 1f else 0f,
        animationSpec = popSpec,
        label = "dockBubblePress",
    )

    val pillColor = MaterialTheme.colorScheme.surfaceContainer
    val circleColor = MaterialTheme.colorScheme.primary
    val onCircleColor = MaterialTheme.colorScheme.onPrimary
    val idleIconColor = MaterialTheme.colorScheme.onSurfaceVariant
    val selectedIconColor = MaterialTheme.colorScheme.primary

    // Morph endpoints, equal vertex counts: a fully-rounded square reads as a
    // circle and eases toward a soft squircle as press progress rises.
    val circleShape = remember { RoundedPolygon(numVertices = 4, rounding = CornerRounding(1f)) }
    val squircleShape = remember { RoundedPolygon(numVertices = 4, rounding = CornerRounding(0.6f)) }
    val bubbleMorph = remember(circleShape, squircleShape) { Morph(circleShape, squircleShape) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .navigationBarsPadding()
            .padding(bottom = 8.dp)
            // Pill height only, the bubble overflows above the bar instead of
            // sitting in a reserved band, so there is no dead strip painting
            // over content at rest.
            .height(barHeight),
    ) {
        // The flat pill. No notch, just a shadow and a background fill.
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(barHeight)
                .shadow(elevation = 3.dp, shape = pillShape, clip = false)
                .background(pillColor, pillShape)
                .onSizeChanged { barWidthPx = it.width.toFloat() }
                .pointerInput(count, bubbleOnPress) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        var idx = indexAt(down.position.x)
                        val downPosition = down.position
                        var longPressActive = false
                        if (bubbleOnPress) {
                            // Instant bubble (the pre-#149 feel, setting-controlled): pop on
                            // touch and glide with the drag below. Commit still
                            // happens on release only, so nothing navigates under
                            // the finger; a quick tap just flashes the bubble.
                            pressedIndex = idx
                        }

                        // Hold detection. A normal tap must not flash the bubble or
                        // start navigation while the finger is still down, which is
                        // what made short tab taps look like a flicker. Sub-slop
                        // jitter is ignored so holding still actually works.
                        val deadline = SystemClock.uptimeMillis() + DOCK_LONG_PRESS_MS
                        while (true) {
                            val remaining = deadline - SystemClock.uptimeMillis()
                            if (remaining <= 0) {
                                longPressActive = true
                                pressedIndex = idx
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                break
                            }
                            val event = withTimeoutOrNull(remaining) { awaitPointerEvent() }
                            if (event == null) {
                                longPressActive = true
                                pressedIndex = idx
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                break
                            }
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                // Short tap: commit on release, exactly once.
                                change.consume()
                                val tapped = indexAt(change.position.x)
                                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                onSelect(screens[tapped])
                                pressedIndex = -1
                                return@awaitEachGesture
                            }
                            change.consume()
                            if ((change.position - downPosition).getDistance() > viewConfiguration.touchSlop) {
                                // Dragging before the hold threshold: no bubble,
                                // just track the finger until release.
                                break
                            }
                        }

                        try {
                            var pointerUp = false
                            while (!pointerUp) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id }
                                if (change == null || !change.pressed) {
                                    pointerUp = true
                                    change?.consume()
                                } else {
                                    change.consume()
                                    val newIdx = indexAt(change.position.x)
                                    if (newIdx != idx) {
                                        idx = newIdx
                                        if (longPressActive || bubbleOnPress) {
                                            // Bubble previews the tab; commit on release.
                                            pressedIndex = idx
                                            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                        }
                                    }
                                }
                            }
                            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            onSelect(screens[idx])
                        } finally {
                            // Guaranteed reset even if the gesture is cancelled
                            // (e.g. stolen by a parent scroll), so the bubble
                            // never gets stuck showing.
                            pressedIndex = -1
                        }
                    }
                },
        ) {
            screens.forEachIndexed { index, screen ->
                val label = stringResource(screen.label)
                val selectLabel = stringResource(R.string.nav_select, label)
                val isSelected = index == selectedIndex
                val isRider = index == bubbleRider
                val tint by animateColorAsState(
                    targetValue = if (isSelected) selectedIconColor else idleIconColor,
                    animationSpec = tintSpec,
                    label = "tabTint",
                )
                val iconSizeAnim by animateDpAsState(
                    targetValue = if (isSelected) 26.dp else 24.dp,
                    animationSpec = sizeSpec,
                    label = "tabIconSize",
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .semantics(mergeDescendants = true) {
                            contentDescription = label
                            role = Role.Tab
                            selected = isSelected
                            onClick(label = selectLabel) {
                                onSelect(screen)
                                true
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    // Fades under the bubble instead of vanishing abruptly.
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.graphicsLayer {
                            alpha = if (isRider) (1f - pressProgress).coerceIn(0f, 1f) else 1f
                        },
                    ) {
                        Icon(
                            imageVector = screen.icon,
                            contentDescription = null,
                            tint = tint,
                            modifier = Modifier.size(iconSizeAnim),
                        )
                        // One line always: the bar height is fixed, and a longer
                        // translated label ("Будильник", "Настройки") must not wrap
                        // into a second line and push the icon off-centre.
                        Text(
                            text = label,
                            fontSize = 11.sp,
                            color = tint,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        // The bubble: one layer carrying shape, scale, shadow, and icon
        // together, so nothing can drift out of sync with anything else.
        if (pressProgress > 0.01f) {
            val bubblePx = with(density) { bubbleSize.toPx() }
            val xPx = scoopX - bubblePx / 2f
            // Bottom edge dips into the pill, the rest overflows above the bar
            // (Box and Scaffold slot don't clip), rising over the tab content.
            val yPx = with(density) { bubbleOverlap.toPx() } - bubblePx
            Box(
                modifier = Modifier
                    .offset { IntOffset(xPx.roundToInt(), yPx.roundToInt()) }
                    .size(bubbleSize)
                    .graphicsLayer {
                        scaleX = pressProgress
                        scaleY = pressProgress
                        alpha = pressProgress.coerceIn(0f, 1f)
                        shadowElevation = 8.dp.toPx() * pressProgress.coerceIn(0f, 1f)
                        shape = BubbleMorphShape(bubbleMorph, (pressProgress * 0.4f).coerceIn(0f, 1f))
                        clip = true
                    }
                    .background(circleColor),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = screens[bubbleRider].icon,
                    contentDescription = null,
                    tint = onCircleColor,
                    modifier = Modifier.size(iconSize),
                )
            }
        }
    }
}

/** Clips a box to a point on the circle -> squircle morph. The library exposes
 *  the morphed outline as cubics, so the path is rebuilt here (unit square
 *  [-1, 1] mapped onto the box) with an explicit matrix reset to stay safe
 *  across recompositions. */
private class BubbleMorphShape(
    private val morph: Morph,
    private val progress: Float,
) : Shape {
    private val matrix = Matrix()

    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        matrix.reset()
        matrix.scale(size.width / 2f, size.height / 2f)
        matrix.translate(1f, 1f)
        val androidPath = android.graphics.Path()
        var first = true
        morph.forEachCubic(progress, androidx.graphics.shapes.MutableCubic()) { cubic ->
            if (first) {
                androidPath.moveTo(cubic.anchor0X, cubic.anchor0Y)
                first = false
            }
            androidPath.cubicTo(
                cubic.control0X, cubic.control0Y,
                cubic.control1X, cubic.control1Y,
                cubic.anchor1X, cubic.anchor1Y,
            )
        }
        androidPath.close()
        val path = androidPath.asComposePath()
        path.transform(matrix)
        return Outline.Generic(path)
    }
}
