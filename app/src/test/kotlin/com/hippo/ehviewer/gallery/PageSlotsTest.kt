package com.hippo.ehviewer.gallery

import java.util.BitSet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageSlotsTest {
    @Test
    fun coverAndWidePagesKeepTheOriginalParity() {
        fun groups(cover: Boolean, vararg wide: Int): List<List<Int>> {
            val slots = PageSlots(7, true, cover, BitSet().apply { wide.forEach { set(it - 1) } })
            return List(slots.size) { (slots[it].first + 1..slots[it].last + 1).toList() }
        }
        assertEquals(listOf(listOf(1, 2), listOf(3, 4), listOf(5, 6), listOf(7)), groups(false))
        assertEquals(listOf(listOf(1), listOf(2, 3), listOf(4, 5), listOf(6, 7)), groups(true))
        val split = listOf(listOf(1, 2), listOf(3), listOf(4), listOf(5, 6), listOf(7))
        assertEquals(split, groups(false, 3))
        assertEquals(split, groups(false, 4))
        assertEquals(split, groups(false, 3, 4, 7))
    }

    @Test
    fun everyPageRoundTripsWithAnyCombinationOfWidePages() {
        for (size in 1..9) {
            for (mask in 0 until (1 shl size)) {
                val wide = BitSet.valueOf(longArrayOf(mask.toLong()))
                for (cover in listOf(true, false)) {
                    val slots = PageSlots(size, true, cover, wide)
                    var page = 0
                    repeat(slots.size) { i ->
                        val slot = slots[i]
                        assertEquals(page, slot.first)
                        val pair = page + 1 < size && page % 2 == (if (cover) 1 else 0) && !wide[page] && !wide[page + 1]
                        assertEquals(if (pair) page + 1 else page, slot.last)
                        for (index in slot.first..slot.last) assertEquals(i, slots.slotOf(index))
                        page = slot.last + 1
                    }
                    assertEquals(size, page)
                }
            }
        }
    }

    @Test
    fun longGalleryNeedsNoListOfOriginalPages() {
        val size = 100_000
        val single = PageSlots(size, false, true)
        val pairs = PageSlots(size, true, false)
        assertEquals(size, single.size)
        assertEquals(size / 2, pairs.size)
        repeat(size) { page ->
            assertEquals(PageSlot(page), single[single.slotOf(page)])
            assertTrue(page in pairs[pairs.slotOf(page)])
        }
    }

    @Test
    fun prefetchSkipsBothVisiblePagesAndOnlyUnpinnedNeighboursAreEvictable() {
        val current = PageSlot(4, 5)
        assertEquals(listOf(6, 7), current.prefetch(PageSlot(2, 3), 5, 8).toList())
        assertEquals(listOf(3, 2, 1), current.prefetch(PageSlot(6), 3, 8).toList())
        assertTrue(PageSlot(0).prefetch(current, 5, 8).none())
        assertTrue(PageSlot(7).prefetch(current, 5, 8).none())
        assertFalse(current.canEvict(4, 1))
        assertFalse(current.canEvict(5, 1))
        assertFalse(current.canEvict(6, 2))
        assertTrue(current.canEvict(6, 1))
    }
}
