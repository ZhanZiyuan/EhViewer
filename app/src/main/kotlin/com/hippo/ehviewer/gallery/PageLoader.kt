package com.hippo.ehviewer.gallery

import androidx.collection.SieveCache
import androidx.collection.mutableIntObjectMapOf
import arrow.fx.coroutines.ExitCase
import arrow.fx.coroutines.bracketCase
import com.ehviewer.core.model.GalleryInfo
import com.ehviewer.core.util.withNonCancellableContext
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.image.Image
import com.hippo.ehviewer.image.ImageSource
import com.hippo.ehviewer.util.FileUtils
import com.hippo.ehviewer.util.OSUtils
import com.hippo.ehviewer.util.detectAds
import com.hippo.ehviewer.util.displayString
import java.util.BitSet
import java.util.WeakHashMap
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.write
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import moe.tarsin.coroutines.NamedMutex
import moe.tarsin.coroutines.withLock
import okio.Path

private val progressScope = CoroutineScope(Dispatchers.IO)
private const val MAX_CACHE_SIZE = 512 * 1024 * 1024
private const val MIN_CACHE_SIZE = 256 * 1024 * 1024
private val activeLoaders = WeakHashMap<PageLoader, Unit>()

internal fun trimReaderMemory() {
    val loaders = synchronized(activeLoaders) { activeLoaders.keys.toList() }
    loaders.forEach { it.trimIdleImages() }
}

abstract class PageLoader(val scope: CoroutineScope, val info: GalleryInfo?, startPage: Int, val size: Int, val hasAds: Boolean = false) : AutoCloseable {
    @Volatile
    var startPage = startPage.coerceIn(0, size - 1)

    private val jobs = mutableIntObjectMapOf<Job>()
    private val mutex = NamedMutex<Int>()
    private val semaphore = Semaphore(4)

    private val cache = SieveCache<Int, Image>(
        maxSize = (OSUtils.totalMemory / 8).toInt().coerceIn(MIN_CACHE_SIZE, MAX_CACHE_SIZE),
        sizeOf = { _, v -> v.allocationSize.toInt() },
        onEntryRemoved = { k, o, n, _ -> if (o.unpin()) n ?: notifyPageWait(k) },
    )

    private suspend fun atomicallyDecodeAndUpdate(index: Int) {
        bracketCase(
            { openSource(index) },
            { src ->
                withNonCancellableContext {
                    notifyPageSucceed(index, Image.decode(src, hasAds && detectAds(index, size)))
                }
            },
            { src, case -> if (case !is ExitCase.Completed) src.close() },
        )
    }

    private val lock = ReentrantReadWriteLock()

    val pages = (0 until size).map { Page(it) }

    private val prefetchPageCount = Settings.preloadImage.value

    fun restart() {
        lock.write { cache.evictAll() }
        pages.forEach(Page::reset)
    }

    // Keep dimension metadata after eviction, without retaining images or collecting every Page.
    private val wide = MutableStateFlow(BitSet())
    val widePages = wide.asStateFlow()

    @Volatile
    private var visible: PageSlot? = null
    private val requested = BitSet()

    init {
        synchronized(activeLoaders) { activeLoaders[this] = Unit }
    }

    internal fun trimIdleImages() = lock.write {
        val current = visible ?: PageSlot(startPage)
        val candidates = mutableListOf<Int>()
        cache.forEach { index, image ->
            if (current.canEvict(index, image.refcnt.load())) candidates += index else image.trimMemory()
        }
        candidates.forEach { cache.remove(it) }
    }

    fun retryPage(index: Int, orgImg: Boolean = false) {
        notifyPageWait(index)
        lock.write { cache.remove(index) }
        onRequest(index, true, orgImg)
    }

    protected abstract fun prefetchPages(pages: List<Int>, bounds: IntRange)

    protected abstract fun onRequest(index: Int, force: Boolean = false, orgImg: Boolean = false)

    fun notifyPageWait(index: Int) {
        pages[index].reset()
    }

    fun notifyPagePercent(index: Int, percent: Float) {
        pages[index].statusFlow.update {
            when (it) {
                is PageStatus.Loading -> it.apply { progress.update { percent } }
                else -> PageStatus.Loading(MutableStateFlow(percent))
            }
        }
    }

    private fun notifyPageSucceed(index: Int, image: Image) = lock.write {
        val (width, height) = image.intrinsicSize
        val landscape = width > height
        if (wide.value[index] != landscape) {
            wide.value = (wide.value.clone() as BitSet).apply { set(index, landscape) }
        }
        cache[index] = image
        pages[index].statusFlow.value = if (image.hasQrCode) PageStatus.Blocked(image) else PageStatus.Ready(image)
    }

    fun notifyPageFailed(index: Int, error: String?) {
        pages[index].statusFlow.update { PageStatus.Error(error) }
    }

    override fun close() {
        synchronized(activeLoaders) { activeLoaders.remove(this) }
        lock.write { cache.evictAll() }
        info?.run {
            progressScope.launch {
                EhDB.putReadProgress(gid, startPage)
            }
        }
    }

    // Archives have no remote preview source, including managed CBZ files with gallery metadata.
    open val allowRemotePreviews: Boolean get() = false

    abstract val title: String

    protected abstract fun getImageExtension(index: Int): String?

    fun getImageFilename(index: Int): String? = getImageExtension(index)?.let {
        FileUtils.sanitizeFilename("$title - ${index + 1}.${it.lowercase()}")
    }

    fun request(index: Int, webtoon: Boolean) {
        synchronized(jobs) { requested.set(index) }
        val cached = lock.write {
            val image = cache[index] ?: return@write false
            val current = pages[index].status
            if (current !is PageStatus.Ready && current !is PageStatus.Blocked) {
                pages[index].statusFlow.value = if (image.hasQrCode) PageStatus.Blocked(image) else PageStatus.Ready(image)
            }
            true
        }
        if (!cached) {
            notifyPageWait(index)
            onRequest(index)
        }
        if (webtoon) show(PageSlot(index))
    }

    // Composing a neighbour (or the other half of a pair) must not reverse prefetch.
    fun show(slot: PageSlot) {
        val previous = visible
        if (previous == slot) return
        visible = slot
        val prefetchRange = slot.prefetch(previous, prefetchPageCount, size)

        // Prefetch to disk
        val pagesAbsent = prefetchRange.filter {
            when (pages[it].status) {
                PageStatus.Queued, is PageStatus.Error -> true
                else -> false
            }
        }
        val start = minOf(slot.first, prefetchRange.last)
        val end = maxOf(slot.last, prefetchRange.last)
        prefetchPages(pagesAbsent, start - 5..end + 5)
    }

    fun cancelRequest(index: Int) = synchronized(jobs) {
        requested.clear(index)
        jobs.remove(index)?.cancel()
    }

    abstract fun save(index: Int, file: Path): Boolean

    fun notifySourceReady(index: Int) = synchronized(jobs) {
        if (requested[index] && jobs[index]?.isActive != true) {
            jobs[index] = scope.launch {
                try {
                    mutex.withLock(index) {
                        semaphore.withPermit {
                            atomicallyDecodeAndUpdate(index)
                        }
                    }
                } catch (e: Throwable) {
                    if (e is CancellationException) {
                        throw e
                    } else {
                        notifyPageFailed(index, e.displayString())
                    }
                }
            }
        }
    }

    abstract fun openSource(index: Int): ImageSource
}
