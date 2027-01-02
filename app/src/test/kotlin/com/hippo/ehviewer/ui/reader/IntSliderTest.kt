package com.hippo.ehviewer.ui.reader

import com.ehviewer.core.ui.component.IntSliderState
import com.hippo.ehviewer.gallery.PageSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class IntSliderTest {
    @Test
    fun materialTicksAndExternalChangesDoNotEchoWrites() {
        val slider = IntSliderState(17, 20..60, 7)
        val writes = mutableListOf<Int>()
        assertEquals(20, slider.value)
        for (input in listOf(19f, 23f, 25.1f, 38f, 61f, Float.NaN)) {
            slider.change(input) { writes.add(it) }
            slider.sync(slider.value)
        }
        repeat(100) { slider.sync(30) }
        assertEquals(30, slider.value)
        assertEquals(listOf(25, 40, 60), writes)
        val threshold = IntSliderState(0, 0..16384, 3)
        threshold.change(7000f) { assertEquals(8192, it) }
        assertEquals(8192, threshold.value)
    }

    @Test
    fun roundsBrightnessAndPreservesOtherChannels() {
        val brightness = IntSliderState(-100, -75..100, 0)
        val writes = mutableListOf<Int>()
        for (v in listOf(-76f, -1.6f, -1.9f, 0.6f, 101f)) brightness.change(v) { writes.add(it) }
        assertEquals(listOf(-2, 1, 100), writes)
        val color = 0x80123456.toInt()
        assertEquals(0x80ff3456.toInt(), color.withChannel(16, 256))
        assertEquals(0x00123456, color.withChannel(24, -1))
        assertEquals(0x8012abef.toInt(), color.withChannel(8, 0xab).withChannel(0, 0xef))
    }

    @Test
    fun originalPageWinsDuringDragAndFollowsLaterNavigation() {
        val saved = mutableListOf<Int>()
        val reader = ReaderPosition(8, 100) { saved.add(it) }
        val slider = IntSliderState(9, 1..100, 98)
        for (input in listOf(10f, 99f, 100f)) {
            slider.change(input) { reader.seek(it, drag = true) }
            assertFalse(reader.follow(PageSlot(0, 1), reader.seekId))
            slider.sync(reader.index + 1)
        }
        reader.finishDrag()
        assertFalse(reader.follow(PageSlot(98, 99), reader.seekId))
        reader.seek(44)
        slider.sync(reader.index + 1)
        assertEquals(44, slider.value)
        assertEquals(listOf(9, 98, 99, 43), saved)
    }
}
