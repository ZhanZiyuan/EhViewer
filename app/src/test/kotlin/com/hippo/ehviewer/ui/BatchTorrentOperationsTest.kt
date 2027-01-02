package com.hippo.ehviewer.ui

import com.ehviewer.core.model.BaseGalleryInfo
import com.hippo.ehviewer.client.parser.Torrent
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchTorrentOperationsTest {
    private val largest = BatchTorrentPickMode.LARGEST_SIZE
    private val latest = BatchTorrentPickMode.LATEST_TIME

    private fun gallery(id: Int) = BaseGalleryInfo(gid = id.toLong())

    private fun torrent(
        digit: Char,
        size: String = "1 MiB",
        posted: String = "2025-03-02 10:00",
        outdated: Boolean = false,
    ) = Torrent(
        outdated, posted, size, 1, 2, 3, "private",
        "https://example.invalid/account/${digit.toString().repeat(40)}.torrent?key=private#fragment",
        "private name",
    )

    private fun expected(digit: Char) = "magnet:?xt=urn:btih:" + digit.toString().repeat(40)

    @Test
    fun largestIsDefaultAndUnitsAreComparedInBytes() {
        assertEquals(largest, BatchTorrentPickMode.fromPreference(0))
        assertEquals(largest, BatchTorrentPickMode.fromPreference(99))
        assertEquals(latest, BatchTorrentPickMode.fromPreference(1))
        for ((size, bytes) in listOf(
            "512 B" to 512L,
            "2kb" to 2000L,
            "2 KiB" to 2048L,
            "1.5 MiB" to 1572864L,
            "1 GB" to 1000000000L,
            "1.5 TiB" to 1649267441664L,
        )) {
            assertEquals(bytes, torrentBytes(size)?.longValueExact())
        }
        for (size in listOf("0 B", "-1 GB", "1.2.3 MB", "3 PiB", "1 GiB extra", "1e8 B", "9999999999999999999 TiB")) {
            assertNull(torrentBytes(size))
        }
        val options = listOf(torrent('a', "1000 MiB"), torrent('b', "1.0 GiB"), torrent('c', "1 GB"))
        assertEquals(expected('b'), options.batchMagnet(largest))
    }

    @Test
    fun currentEntriesWinAndTiesKeepSourceOrder() {
        val entries = listOf(
            torrent('a', "2 TiB", "2026-01-01 16:20", outdated = true),
            torrent('b', "1 GiB", "2025-01-01 11:00"),
            torrent('c', "1024 MiB", "2025-01-01 11:01"),
            torrent('d', "5 MiB", "2025-01-01 11:01"),
        )
        assertEquals(expected('b'), entries.batchMagnet(largest))
        assertEquals(expected('c'), entries.batchMagnet(latest))
        assertEquals(expected('d'), listOf(torrent('a', posted = "2026-02-29"), torrent('d', posted = "2024-02-29")).batchMagnet(latest))
        assertNull(listOf(torrent('a', posted = "2025-03-30 26:00")).batchMagnet(latest))
        assertNull(listOf(torrent('a', size = "broken")).batchMagnet(largest))
        assertNull(listOf(torrent('a', outdated = true)).batchMagnet(largest))
        assertNull(emptyList<Torrent>().batchMagnet(latest))
    }

    @Test
    fun onlyAnExactHashFromTheFileNameIsExported() {
        val good = torrent('A')
        val name = "a".repeat(40) + ".torrent"
        assertEquals(expected('a'), listOf(good).batchMagnet(largest))
        for (url in listOf(
            "bad input",
            "https://example.invalid/x$name",
            "https://example.invalid/?target=$name",
            "https://example.invalid/$name.php",
            "file://example.invalid/$name",
            torrent('z').url,
            good.url.replaceFirst("AA", "A"),
        )) {
            assertNull(listOf(good.copy(url = url)).batchMagnet(largest))
        }
        assertEquals(expected('c'), listOf(torrent('z', "1 TiB"), torrent('c')).batchMagnet(largest))
    }

    @Test
    fun orderIsStableAcrossPagingReorderedCompletionsAndDuplicateHashes() = runBlocking {
        val selected = listOf(1, 4, 3, 2, 5).associate { it.toLong() to gallery(it) }
        val ordered = orderedFavorites(listOf(4, 2, 3, 3, 8).map(::gallery), selected)
        assertEquals(listOf(4L, 2L, 3L, 1L, 5L), ordered.map { it.gid })
        val later = CompletableDeferred<Unit>()
        val result = withTimeout(5_000) {
            collectBatchTorrents(ordered, largest, 3) {
                when (it.gid) {
                    4L -> {
                        later.await()
                        listOf(torrent('b'))
                    }
                    2L -> {
                        later.complete(Unit)
                        listOf(torrent('a'))
                    }
                    3L -> listOf(torrent('B'))
                    1L -> emptyList()
                    else -> throw IOException("unavailable")
                }
            }
        }
        val clipboard = mutableListOf<String>()
        assertEquals(2, result.copyTo { clipboard.add(it) })
        assertEquals(listOf(expected('b') + "\n" + expected('a')), clipboard)
        assertEquals(1, result.failed)
        assertEquals(1, result.unavailable)
        assertEquals(5, selected.size)
    }

    @Test
    fun honorsBothTheConfiguredLimitAndTheFourRequestCap() = runBlocking {
        for (limit in listOf(0, 1, 2, 3, 4, 10)) {
            val active = AtomicInteger()
            val peak = AtomicInteger()
            val full = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val expected = limit.coerceIn(1, 4)
            withTimeout(5_000) {
                val work = async {
                    collectBatchTorrents((1..12).map(::gallery), largest, limit) {
                        val count = active.incrementAndGet()
                        peak.accumulateAndGet(count, ::maxOf)
                        if (count == expected) full.complete(Unit)
                        release.await()
                        active.decrementAndGet()
                        emptyList()
                    }
                }
                full.await()
                yield()
                release.complete(Unit)
                assertEquals(12, work.await().unavailable)
            }
            assertEquals(expected, peak.get())
            assertEquals(0, active.get())
        }
    }

    @Test
    fun emptyOrFailedBatchesKeepTheClipboard() = runBlocking {
        var clipboard = "original"
        val selected = listOf(gallery(1), gallery(2))
        val empty = collectBatchTorrents(selected, latest, 2) { emptyList() }
        val failed = collectBatchTorrents(selected, latest, 2) { throw IOException() }
        assertEquals(2, empty.unavailable)
        assertEquals(2, failed.failed)
        for (batch in listOf(empty, failed)) assertEquals(0, batch.copyTo { clipboard = it })
        assertEquals("original", clipboard)
    }

    @Test
    fun cancellationDiscardsPartialAndCompletedResults() = runBlocking {
        val waiting = CompletableDeferred<Unit>()
        var writes = 0
        val work = launch {
            collectBatchTorrents((1..3).map(::gallery), largest, 1) {
                if (it.gid == 1L) return@collectBatchTorrents listOf(torrent('a'))
                waiting.complete(Unit)
                awaitCancellation()
            }.copyTo { writes++ }
        }
        withTimeout(5_000) { waiting.await() }
        work.cancelAndJoin()
        assertTrue(work.isCancelled)
        val ready = collectBatchTorrents(listOf(gallery(1)), largest, 1) { listOf(torrent('a')) }
        launch {
            cancel()
            ready.copyTo { writes++ }
        }.join()
        assertEquals(0, writes)
    }
}
