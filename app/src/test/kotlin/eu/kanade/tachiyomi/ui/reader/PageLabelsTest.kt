package eu.kanade.tachiyomi.ui.reader

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageLabelsTest {
    @Test
    fun reservesEveryDigitEvenBeforeTheTransition() {
        for (total in listOf(10, 100, 999, 1000)) {
            val labels = PageLabels(total, 10.dp)
            for (page in listOf(9, 10, 99, 100, total).filter { it <= total }) {
                val padding = labels.digits - page.toString().length
                assertTrue(padding >= 0)
                assertEquals(10.dp * (page.toString().length + padding), labels.width)
            }
            assertEquals(total.toString().length * 10, labels.width.value.toInt())
        }
    }

    @Test
    fun makesRoomForTheSliderOnNarrowScreensWithLargeText() {
        val phone = 320.dp - 64.dp
        val tablet = 800.dp - 80.dp
        val large = PageLabels(10000, 20.dp)
        assertFalse(large.fitBesideSlider(phone))
        assertTrue(large.fitBesideSlider(tablet))
        assertTrue(PageLabels(10000, 10.dp).fitBesideSlider(phone))
        assertTrue(large.fitBesideSlider(296.dp))
        assertFalse(large.fitBesideSlider(295.dp))
    }
}
