package com.hippo.ehviewer.ui.screen

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class SearchSuggestionsTest {
    private class Item(override val keyword: String, source: String) : Suggestion(source) {
        override fun onClick() = Unit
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
