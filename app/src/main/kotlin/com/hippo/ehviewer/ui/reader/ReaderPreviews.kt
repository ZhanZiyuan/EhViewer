package com.hippo.ehviewer.ui.reader

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import coil3.imageLoader
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import com.ehviewer.core.i18n.R
import com.ehviewer.core.model.GalleryDetail
import com.ehviewer.core.model.GalleryInfo
import com.ehviewer.core.model.GalleryPreview
import com.ehviewer.core.ui.component.CrystalCard
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.EhApplication.Companion.thumbCache
import com.hippo.ehviewer.client.EhEngine
import com.hippo.ehviewer.client.EhUrl
import com.hippo.ehviewer.coil.read
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.ehviewer.gallery.PageLoader
import com.hippo.ehviewer.ktbuilder.imageRequest
import com.hippo.ehviewer.ui.main.EhPreviewCard
import com.hippo.ehviewer.ui.main.PreviewPages
import com.hippo.ehviewer.ui.main.previewPages
import com.hippo.ehviewer.ui.screen.detailCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import moe.tarsin.coroutines.NamedMutex
import moe.tarsin.coroutines.withLock

private val detailRequests = NamedMutex<Long>()

internal fun showPreviews(visible: Boolean, seekbar: Boolean, enabled: Boolean, size: Int) = visible && seekbar && enabled && size > 1

// Keep failures local to the strip. Hiding the toolbar cancels the owning composition.
internal suspend fun <T> previewOrNull(timeout: Long = 10_000, load: suspend () -> T): T? = try {
    withTimeoutOrNull(timeout) { load() }
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

internal suspend fun readerDetail(
    info: GalleryInfo,
    size: Int,
    online: Boolean,
    cached: () -> GalleryDetail?,
    store: (GalleryDetail) -> Unit,
    fetch: suspend () -> GalleryDetail,
): GalleryDetail? = detailRequests.withLock(info.gid) {
    val previous = cached()
    val detail = previous ?: if (online) fetch() else return@withLock null
    if (detail.gid != info.gid || detail.token != info.token || detail.pages != size) return@withLock null
    if (detail.previewList.isEmpty() || detail.previewList.size > size ||
        detail.previewList.withIndex().any { (i, item) -> item.position != i }
    ) {
        return@withLock null
    }
    if (previous == null && cached() == null) store(detail)
    detail
}

private fun Context.isOnline(): Boolean {
    val manager = getSystemService(ConnectivityManager::class.java) ?: return false
    return manager.getNetworkCapabilities(manager.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
}

// Never pass a remote URL as Coil's data in local-only mode, even if the file is evicted.
private fun Context.localThumbnail(preview: GalleryPreview): ImageRequest? {
    val request = imageRequest(preview)
    val key = requireNotNull(request.memoryCacheKey)
    val memory = MemoryCache.Key(key, request.memoryCacheKeyExtras)
    val local = thumbCache.read(key) { data.toFile() }
        ?: memory.takeIf { imageLoader.memoryCache?.get(it) != null }
        ?: return null
    return request.newBuilder().data(local).networkCachePolicy(CachePolicy.DISABLED).build()
}

private class PreviewStrip(val pages: PreviewPages, val online: Boolean)

@Composable
internal fun ReaderPreviews(loader: PageLoader, currentPage: Int, isRtl: Boolean, background: Color, onPick: (Int) -> Unit) {
    val info = loader.info ?: return
    val context = LocalContext.current
    val strip by produceState<PreviewStrip?>(null, loader) {
        value = previewOrNull {
            val online = loader.allowRemotePreviews && DownloadManager.getDownloadInfo(info.gid) == null && context.isOnline()
            val detail = readerDetail(
                info,
                loader.size,
                online,
                cached = { detailCache[info.gid] },
                store = { detailCache[info.gid] = it },
                fetch = { withIOContext { EhEngine.getGalleryDetail(EhUrl.getGalleryDetailUrl(info.gid, info.token)) } },
            ) ?: return@previewOrNull null
            val pages = detail.previewPages()
            val available = online || withIOContext {
                pages.cached().any {
                    currentCoroutineContext().ensureActive()
                    context.localThumbnail(it) != null
                }
            }
            if (available) PreviewStrip(pages, online) else null
        }
    }
    val data = strip ?: return
    CompositionLocalProvider(LocalLayoutDirection provides if (isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
        data.Content(currentPage, background, onPick)
    }
}

@Composable
private fun PreviewStrip.Content(currentPage: Int, background: Color, onPick: (Int) -> Unit) {
    val state = rememberLazyListState(currentPage - 1)
    LaunchedEffect(currentPage) { state.requestScrollToItem(currentPage - 1) }
    if (online) {
        val visiblePages by remember(state, pages) {
            derivedStateOf { state.layoutInfo.visibleItemsInfo.map { it.index / pages.pageSize }.distinct() }
        }
        for (page in visiblePages) {
            key(page) {
                LaunchedEffect(pages) { previewOrNull { pages.load(page) } }
            }
        }
    }
    BoxWithConstraints(Modifier.background(background)) {
        val windowHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
        val compact = windowHeight < 400.dp
        val height = if (compact) 60.dp else 88.dp
        val width = if (compact) 52.dp else 64.dp
        LazyRow(
            state = state,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(horizontal = (maxWidth - width).coerceAtLeast(0.dp) / 2, vertical = 6.dp),
        ) {
            items(pages.size) { index ->
                val number = index + 1
                val active = number == currentPage
                val model = pages[index]
                val label = stringResource(R.string.go_to_hint, number, pages.size)
                val modifier = Modifier.fillMaxSize().semantics {
                    contentDescription = label
                    selected = active
                }
                val click = { onPick(number) }
                val colors = MaterialTheme.colorScheme
                val outline = if (active) Modifier.border(3.dp, colors.primary, RoundedCornerShape(12.dp)) else Modifier
                Box(Modifier.size(width, height).then(outline).padding(4.dp)) {
                    val context = LocalContext.current
                    val request = if (online || model == null) {
                        null
                    } else {
                        produceState<ImageRequest?>(null, model) {
                            value = previewOrNull { withIOContext { context.localThumbnail(model) } }
                        }.value
                    }
                    if (model != null && (online || request != null)) {
                        EhPreviewCard(model, click, modifier, request)
                    } else {
                        CrystalCard(onClick = click, modifier = modifier) {}
                    }
                    Text(
                        text = number.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (active) colors.onPrimary else colors.inverseOnSurface,
                        maxLines = 1,
                        modifier = Modifier.align(Alignment.BottomCenter).clearAndSetSemantics {}
                            .background(if (active) colors.primary else colors.inverseSurface, RoundedCornerShape(6.dp))
                            .padding(horizontal = 5.dp),
                    )
                }
            }
        }
    }
}
