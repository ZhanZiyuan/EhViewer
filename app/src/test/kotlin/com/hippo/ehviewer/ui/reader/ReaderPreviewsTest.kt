package com.hippo.ehviewer.ui.reader

import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.model.GalleryCommentList
import com.ehviewer.core.model.GalleryDetail
import com.ehviewer.core.model.GalleryPreviewList
import com.ehviewer.core.model.V1GalleryPreview
import com.hippo.ehviewer.ui.main.PreviewPages
import com.hippo.ehviewer.ui.main.canCropPreview
import com.hippo.ehviewer.ui.main.previewPages
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderPreviewsTest {
    private val info = BaseGalleryInfo(gid = 1L, pages = 7)
    private fun previews(range: IntRange) = range.map { V1GalleryPreview("local-$it", it, "") }
    private val detail = GalleryDetail(
        galleryInfo = info,
        tagGroups = emptyList(),
        comments = GalleryCommentList(emptyList(), false),
        previewList = previews(0..2),
    )

    @Test
    fun invalidSpriteOffsetsCannotCrashTheReader() {
        assertTrue(canCropPreview(320, 100, 240, 81, 101))
        assertFalse(canCropPreview(320, 100, -1, 80, 100))
        assertFalse(canCropPreview(320, 100, Int.MAX_VALUE, 80, 100))
        assertFalse(canCropPreview(320, 100, 240, 82, 100))
        assertFalse(canCropPreview(320, 100, 240, 80, 102))
        assertFalse(canCropPreview(320, 100, 0, 0, 0))
    }

    @Test
    fun hiddenDisabledAndSinglePageReadersDoNotOpenPreviews() {
        assertFalse(showPreviews(false, true, true, 7))
        assertFalse(showPreviews(true, false, true, 7))
        assertFalse(showPreviews(true, true, false, 7))
        assertFalse(showPreviews(true, true, true, 1))
        assertTrue(showPreviews(true, true, true, 7))
    }

    @Test
    fun concurrentOpenSharesOneDetailRequestAndReopeningReusesTheResult() = runBlocking {
        var cached: GalleryDetail? = null
        var requests = 0
        suspend fun open(online: Boolean) = readerDetail(info, 7, online, { cached }, { cached = it }) {
            requests++
            yield()
            detail
        }
        assertNull(open(false))
        assertEquals(0, requests)
        List(8) { async { open(true) } }.awaitAll().forEach { assertSame(detail, it) }
        assertEquals(1, requests)
        assertSame(detail, open(true))
        assertSame(detail, open(false))
        assertEquals(1, requests)
        assertSame(detail.previewPages(), cached!!.previewPages())
    }

    @Test
    fun inconsistentMetadataNeverEntersTheCache() = runBlocking {
        var writes = 0
        suspend fun accept(candidate: GalleryDetail) = readerDetail(info, 7, true, { null }, { writes++ }) { candidate }
        assertNull(accept(detail.copy(previewList = emptyList())))
        assertNull(accept(detail.copy(previewList = previews(1..3))))
        assertNull(accept(detail.copy(galleryInfo = BaseGalleryInfo(gid = 2, pages = 7))))
        assertNull(accept(detail.copy(galleryInfo = BaseGalleryInfo(gid = 1, pages = 6))))
        assertEquals(0, writes)
    }

    @Test
    fun lastPageLoadsOnceWithoutFetchingTheMiddle() = runBlocking {
        val requests = mutableListOf<Int>()
        val pages = PreviewPages(7, detail.previewList) { page ->
            requests.add(page)
            yield()
            GalleryPreviewList(previews(6..6), 7)
        }
        pages.load(0)
        assertTrue(requests.isEmpty())
        assertNull(pages[6])
        List(8) { async { pages.load(2) } }.awaitAll()
        assertEquals(listOf(2), requests)
        assertEquals(6, pages[6]?.position)
        assertNull(pages[3])
        assertEquals(4, pages.cached().count())
        pages.load(2)
        assertEquals(1, requests.size)
    }

    @Test
    fun cancelledFailedAndIncompletePagesCanBeRetried() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var attempts = 0
        val pages = PreviewPages(7, detail.previewList) {
            when (++attempts) {
                1 -> {
                    started.complete(Unit)
                    awaitCancellation()
                }
                2 -> error("unavailable")
                3 -> GalleryPreviewList(previews(3..5), 6)
                4 -> GalleryPreviewList(previews(3..4), 7)
                else -> GalleryPreviewList(previews(3..5), 7)
            }
        }
        val pending = launch { previewOrNull { pages.load(1) } }
        started.await()
        pending.cancelAndJoin()
        assertTrue(pending.isCancelled)
        repeat(3) {
            assertNull(previewOrNull { pages.load(1) })
            assertNull(pages[3])
        }
        assertEquals(3, pages.load(1).size)
        assertEquals(5, pages[5]?.position)
        assertNull(previewOrNull<Unit>(10) { awaitCancellation() })
    }
}
