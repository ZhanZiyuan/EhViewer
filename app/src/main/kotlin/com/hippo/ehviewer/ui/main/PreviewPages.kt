package com.hippo.ehviewer.ui.main

import androidx.collection.SieveCache
import androidx.compose.runtime.mutableStateMapOf
import com.ehviewer.core.model.GalleryDetail
import com.ehviewer.core.model.GalleryPreview
import com.ehviewer.core.model.GalleryPreviewList
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.client.EhEngine
import com.hippo.ehviewer.client.EhUrl
import moe.tarsin.coroutines.NamedMutex
import moe.tarsin.coroutines.withLock

// Share metadata, never decoded images or a screen's coroutine scope.
private val recentPreviews = SieveCache<Long, PreviewPages>(2)

internal fun GalleryDetail.previewPages(): PreviewPages = synchronized(recentPreviews) {
    recentPreviews[gid]?.takeIf { it.initial === previewList && it.size == pages } ?: PreviewPages(pages, previewList) { page ->
        withIOContext { EhEngine.getPreviewList(EhUrl.getGalleryDetailUrl(gid, token, page)) }
    }.also { recentPreviews[gid] = it }
}

internal class PreviewPages(
    val size: Int,
    val initial: List<GalleryPreview>,
    private val fetch: suspend (Int) -> GalleryPreviewList,
) {
    val pageSize = initial.size
    private val locks = NamedMutex<Int>()
    private val loaded = mutableStateMapOf(0 to initial.associateBy { it.position })

    operator fun get(index: Int) = loaded[index / pageSize]?.get(index)

    fun cached() = loaded.values.asSequence().flatMap { it.values }

    // Recheck under the per-page lock. A cancelled owner leaves no failed entry behind.
    suspend fun load(page: Int): List<GalleryPreview> = locks.withLock(page) {
        if (page in loaded) return@withLock emptyList()
        val start = page * pageSize
        require(start in 0 until size)
        val end = minOf(start + pageSize, size)
        val result = fetch(page)
        check(result.total == size)
        val entries = result.previews.associateBy { it.position }
        check(entries.size == end - start && entries.keys.all { it in start until end })
        loaded[page] = entries
        result.previews
    }
}
