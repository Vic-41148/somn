package dev.vic41148.somn.core.ui.components

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class SlidingPillSelectorTest {

    @Test
    fun pillSegmentWidth_splitsPaddedContentWidthEvenlyWithoutDoublePaddingSubtraction() {
        assertEquals(70.dp.value, pillSegmentWidth(350.dp, 5).value, 0.001f)
        assertEquals(80.dp.value, pillSegmentWidth(320.dp, 4).value, 0.001f)
        assertEquals(0.dp.value, pillSegmentWidth(320.dp, 0).value, 0.001f)
    }
}
