package com.hippo.ehviewer.ui.screen

import androidx.compose.ui.Modifier
import com.ehviewer.core.ui.util.thenIf
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchSuggestionsTest {
    private class Item(override val keyword: String, source: String) : Suggestion(source) {
        override fun onClick() = Unit
    }

    @Test
    fun measuredInsetsAreAppliedOnceAndRecomputedOnRotation() {
        assertEquals(88f, searchTopPx(-Float.MAX_VALUE) { 88f })
        assertEquals(0f, searchTopPx(Float.NaN) { 0f })
        var reads = 0
        for (visible in listOf(88f, 46f, 0f)) {
            val top = searchTopPx(-88f) {
                reads++
                visible
            }
            assertEquals(88f, top)
        }
        assertEquals(0, reads)
        assertEquals(64f, searchTopPx(-64f) { 0f })
        assertEquals(0f, searchTopPx(0f) { 0f })
    }

    @Test
    fun disablingPlacementAnimationKeepsTheInteractiveRow() {
        val row = object : Modifier.Element {}
        val animation = object : Modifier.Element {}
        fun elements(animateItems: Boolean) = row.thenIf(animateItems) { then(animation) }
            .foldIn(emptyList<Modifier.Element>()) { items, element -> items + element }

        assertEquals(listOf(row), elements(false))
        assertEquals(listOf(row, animation), elements(true))
    }

    @Test
    fun prefixChangesDoNotInterruptAScrolledList() {
        assertTrue(shouldAnchorSuggestions(0, 0, null, "history:a"))
        assertTrue(shouldAnchorSuggestions(0, 0, "history:a", "tag:a"))
        assertFalse(shouldAnchorSuggestions(0, 0, "tag:a", "tag:a"))
        assertFalse(shouldAnchorSuggestions(0, 1, "history:a", "tag:a"))
        assertFalse(shouldAnchorSuggestions(3, 0, "history:a", null))
    }

    @Test
    fun preservesSourceOrderAndKeysWhenTheFirstItemChanges() = runBlocking {
        val first = Item("Aa", "provider")
        val second = Item("BB", "provider")
        val tag = Item("BB", "tag")
        val history = Item("BB", "history")
        assertEquals(first.keyword.hashCode(), second.keyword.hashCode())
        assertNotEquals(first.key, second.key)
        assertNotEquals(second.key, tag.key)
        val updates = mutableListOf<List<Suggestion>>()
        flowOf("b", "bb", "b").collectSuggestions(
            load = {
                when (updates.size) {
                    0 -> listOf(second, history, tag)
                    1 -> listOf(first, second, history, tag, Item("BB", "tag"))
                    else -> listOf(second, tag)
                }
            },
        ) { updates.add(it) }
        assertEquals(listOf(listOf(second, history, tag), listOf(first, second, history, tag), listOf(second, tag)), updates)
    }

    @Test
    fun quickTypingAndBackspaceCancelOldLookups() = runBlocking {
        val started = mutableListOf<String>()
        val published = mutableListOf<String>()
        withTimeout(5_000) {
            flowOf("a", "ab", "a").collectSuggestions(
                load = { query ->
                    started.add(query)
                    if (started.size < 3) awaitCancellation()
                    listOf(Item(query, "history"))
                },
            ) { published.add(it.single().keyword) }
        }
        assertEquals(listOf("a", "ab", "a"), started)
        assertEquals(listOf("a"), published)
    }
}
