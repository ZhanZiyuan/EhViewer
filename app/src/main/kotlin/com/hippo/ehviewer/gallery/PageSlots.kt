package com.hippo.ehviewer.gallery

import java.util.BitSet

/** Original, zero-based page indices in reading order, irrespective of layout direction. */
data class PageSlot(val first: Int, val last: Int = first) {
    operator fun contains(page: Int) = page in first..last

    fun prefetch(previous: PageSlot?, count: Int, size: Int): IntProgression = if (previous == null || first >= previous.first) {
        last + 1..minOf(last + count, size - 1)
    } else {
        first - 1 downTo maxOf(first - count, 0)
    }

    fun canEvict(index: Int, references: Int) = index !in this && references == 1
}

/**
 * Pair by original parity. A landscape page splits its own pair without shifting later pairs.
 * Only store exceptions, so an unopened gallery needs no per-page observers or slot table.
 */
class PageSlots(
    private val pages: Int,
    doublePage: Boolean,
    cover: Boolean,
    widePages: BitSet? = null,
) {
    private val singles = when {
        !doublePage -> pages
        cover -> 1
        else -> 0
    }
    private val splitPairs = buildList {
        if (widePages == null || singles == pages) return@buildList
        var page = widePages.nextSetBit(singles)
        while (page in singles until pages) {
            val pair = (page - singles) / 2
            val next = singles + pair * 2 + 2
            if (next <= pages) add(pair)
            page = widePages.nextSetBit(next)
        }
    }
    private val splitSlots = splitPairs.mapIndexed { extra, pair -> pair + extra }
    val size = singles + (pages - singles + 1) / 2 + splitPairs.size

    fun slotOf(page: Int): Int {
        if (page < singles) return page
        val pair = (page - singles) / 2
        val split = splitPairs.binarySearch(pair)
        val extra = if (split < 0) split.inv() else split + (page - singles) % 2
        return singles + pair + extra
    }

    operator fun get(slot: Int): PageSlot {
        if (slot < singles) return PageSlot(slot)
        val position = slot - singles
        val split = splitSlots.binarySearch(position)
        if (split >= 0) return PageSlot(singles + splitPairs[split] * 2)
        val before = split.inv()
        val first = singles + (position - before) * 2
        if (before > 0 && splitSlots[before - 1] + 1 == position) return PageSlot(first + 1)
        return PageSlot(first, minOf(first + 1, pages - 1))
    }
}
