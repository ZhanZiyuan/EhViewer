package com.hippo.ehviewer.ui.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.hippo.ehviewer.gallery.PageSlot
import com.hippo.ehviewer.gallery.PageSlots
import java.util.BitSet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderPositionTest {
    @Test
    fun onlyTheAvailableWindowAndPagedModeEnablePairs() {
        assertFalse(useDoublePage(0, false, 800, 400))
        assertTrue(useDoublePage(1, false, 400, 800))
        assertFalse(useDoublePage(1, true, 800, 400))
        assertTrue(useDoublePage(2, false, 800, 400))
        assertFalse(useDoublePage(2, false, 400, 400))
        assertFalse(useDoublePage(2, false, 400, 800))
    }

    @Test
    fun lateSizesRotationAndReopeningKeepTheSelectedSecondPage() {
        var saved = 0
        val position = ReaderPosition(saved, 7) { saved = it }
        position.seek(6)
        val pairs = PageSlots(7, true, false)
        assertEquals(2, pairs.slotOf(position.index))
        assertFalse(position.follow(pairs[2], position.seekId))
        val late = PageSlots(7, true, false, BitSet().apply { set(2) })
        assertEquals(3, late.slotOf(position.index))
        assertFalse(position.follow(late[3], position.seekId))
        val split = PageSlots(
            7,
            true,
            false,
            BitSet().apply {
                set(2)
                set(4)
            },
        )
        assertEquals(PageSlot(5), split[split.slotOf(position.index)])
        assertEquals(5, PageSlots(7, false, false).slotOf(position.index))
        assertEquals(5, ReaderPosition(saved, 7) {}.index)
        assertTrue(position.follow(pairs[1], position.seekId))
        assertEquals(2, saved)
    }

    @Test
    fun fastSeeksAndDragWinOverStaleEventsThenResumeFollowingTurns() {
        val writes = mutableListOf<Int>()
        val position = ReaderPosition(0, 7) { writes.add(it) }
        position.seek(2)
        val old = position.seekId
        position.seek(7, true)
        position.seek(4, true)
        assertFalse(position.follow(PageSlot(6), position.seekId))
        position.finishDrag()
        assertFalse(position.follow(PageSlot(0, 1), old))
        assertFalse(position.follow(PageSlot(2, 3), position.seekId))
        assertTrue(position.follow(PageSlot(4, 5), position.seekId))
        position.seek(100)
        assertEquals(listOf(1, 6, 3, 4, 6), writes)
    }

    @Test
    fun hitTestUsesUnclippedTransformedWidthsInBothDirections() {
        val bounds = Rect(-300f, -50f, 900f, 950f)
        fun hit(x: Float, rtl: Boolean) = hitPartner(bounds, Offset(x, 100f), 400, 1200, rtl)
        assertEquals(false, hit(99f, false))
        assertEquals(true, hit(101f, false))
        assertEquals(true, hit(499f, true))
        assertEquals(false, hit(501f, true))
        assertNull(hit(900f, false))
        assertNull(hitPartner(bounds, Offset.Zero, 0, 0, false))
        // Pixel rounding on the first child must also affect the boundary after zoom.
        assertEquals(false, hitPartner(bounds, Offset(100f, 0f), 401, 1200, false))
        assertNull(hitPartner(bounds, Offset(0f, 951f), 400, 1200, true))
    }
}
