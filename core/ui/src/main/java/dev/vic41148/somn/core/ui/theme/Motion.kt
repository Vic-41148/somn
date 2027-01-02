package dev.vic41148.somn.core.ui.theme

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.ui.Alignment

/**
 * Shared top-anchored vertical expand/collapse transitions for accordions and
 * collapsible cards inside scrollable lists.
 *
 * Compose's default [expandVertically] / [shrinkVertically] align to
 * [Alignment.Bottom], which fights bottom scroll-clamping in a LazyColumn
 * (the header drops down over stationary content and clips from the top).
 * Anchoring to [Alignment.Top] keeps content pinned beneath its header, and
 * matching the fade duration to the height tween avoids a blank void tail
 * after the content fades out.
 */
object SomnMotion {
    const val EXPAND_DURATION_MS = 240
    const val COLLAPSE_DURATION_MS = 200
    const val FADE_DURATION_MS = 180

    fun expandTop(): EnterTransition =
        expandVertically(
            animationSpec = tween(durationMillis = EXPAND_DURATION_MS, easing = FastOutSlowInEasing),
            expandFrom = Alignment.Top
        ) + fadeIn(animationSpec = tween(durationMillis = FADE_DURATION_MS))

    fun collapseTop(): ExitTransition =
        shrinkVertically(
            animationSpec = tween(durationMillis = COLLAPSE_DURATION_MS, easing = FastOutSlowInEasing),
            shrinkTowards = Alignment.Top
        ) + fadeOut(animationSpec = tween(durationMillis = FADE_DURATION_MS))
}
