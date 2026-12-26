package dev.vic41148.somn.core.ui.components

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class SlidingPillSelectorTest {

    @Test
    fun pillSegmentWidth_splitsPaddedContentWidthEvenlyWithoutDoublePaddingSubtraction() {
        assertEquals(70.dp.value, pillSegmentWidth(350.dp, 5).value, 0.001f)
        assertEquals(80.dp.value, pillSegmentWidth(320.dp, 4).value, 0.001f)
        assertEquals(0.dp.value, pillSegmentWidth(320.dp, 0).value, 0.001f)
    }

    @Test
    fun slidingPillSelector_centersSegmentTextInsideEachCell() {
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null && !File(dir, "core/ui/src/main").exists()) {
            dir = dir.parentFile
        }
        val source = File(
            requireNotNull(dir),
            "core/ui/src/main/java/dev/vic41148/somn/core/ui/components/SlidingPillSelector.kt"
        ).readText()
        assertEquals(false, source.contains("maxWidth - 8.dp"))
        assertEquals(true, source.contains("TextAlign.Center"))
    }
}
