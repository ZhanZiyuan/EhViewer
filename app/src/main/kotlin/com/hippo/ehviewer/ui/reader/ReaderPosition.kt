package com.hippo.ehviewer.ui.reader

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.hippo.ehviewer.gallery.PageLoader
import com.hippo.ehviewer.gallery.PageSlot
import com.hippo.ehviewer.gallery.PageSlots
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/** Only original page indices are saved. A displayed slot can change as image sizes arrive. */
@Stable
internal class ReaderPosition(initial: Int, private val size: Int, private val save: (Int) -> Unit) {
    var index by mutableIntStateOf(initial.coerceIn(0, size - 1))
        private set
    var seekId by mutableIntStateOf(0)
        private set
    private var dragging = false

    private fun select(target: Int) {
        if (index != target) {
            index = target
            save(index)
        }
    }

    fun seek(pageNumber: Int, drag: Boolean = false) {
        dragging = drag
        select(pageNumber.coerceIn(1, size) - 1)
        seekId++
    }

    fun finishDrag() {
        if (dragging) seek(index + 1)
    }

    fun follow(slot: PageSlot, observedSeek: Int): Boolean {
        if (observedSeek != seekId || dragging || index in slot) return false
        select(slot.first)
        return true
    }
}

@Composable
internal fun rememberReaderPosition(pageLoader: PageLoader): ReaderPosition {
    fun position(index: Int) = ReaderPosition(index, pageLoader.size) { pageLoader.startPage = it }
    return rememberSaveable(
        saver = Saver(save = { it.index }, restore = { position(it) }),
    ) { position(pageLoader.startPage) }
}

@Composable
internal fun ReaderPosition.Sync(
    webtoon: Boolean,
    slots: PageSlots,
    lazyListState: LazyListState,
    pagerState: PagerState,
    pageLoader: PageLoader,
    onPageSelected: () -> Unit,
) {
    val request = seekId
    LaunchedEffect(webtoon, slots, request) {
        val target = index
        pageLoader.startPage = target
        // A gesture can interrupt a scroll. Keep collecting subsequent manual turns in that case.
        if (webtoon) {
            if (lazyListState.firstVisibleItemIndex != target) {
                launch { lazyListState.scrollToItem(target) }.join()
            }
            snapshotFlow {
                with(lazyListState.layoutInfo) {
                    visibleItemsInfo.lastOrNull {
                        it.offset <= maxOf(viewportStartOffset, viewportEndOffset - it.size)
                    }?.index
                }
            }.filterNotNull().drop(1).collect {
                if (follow(PageSlot(it), request)) onPageSelected()
            }
        } else {
            val slot = slots.slotOf(target)
            pageLoader.show(slots[slot])
            if (pagerState.currentPage != slot) {
                launch { pagerState.scrollToPage(slot) }.join()
            }
            snapshotFlow { pagerState.currentPage }.collect {
                if (it in 0 until slots.size && follow(slots[it], request)) {
                    pageLoader.show(slots[it])
                    onPageSelected()
                }
            }
        }
    }
}
