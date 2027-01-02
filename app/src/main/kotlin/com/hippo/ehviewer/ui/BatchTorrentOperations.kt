package com.hippo.ehviewer.ui

import android.content.Context
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.res.stringResource
import arrow.fx.coroutines.parMap
import com.ehviewer.core.i18n.R
import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.EhEngine
import com.hippo.ehviewer.client.parser.Torrent
import com.hippo.ehviewer.ui.tools.DialogState
import com.hippo.ehviewer.ui.tools.dialog
import com.hippo.ehviewer.util.copyTextToClipboard
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.tarsin.snackbar
import moe.tarsin.string

internal enum class BatchTorrentPickMode {
    LARGEST_SIZE,
    LATEST_TIME,
    ;

    companion object {
        fun fromPreference(value: Int) = if (value == 1) LATEST_TIME else LARGEST_SIZE
    }
}

// SnapshotStateMap iteration is not display order. Keep selections outside the loaded
// paging window as well, with a stable fallback order for those entries.
internal fun orderedFavorites(loaded: List<BaseGalleryInfo>, selected: Map<Long, BaseGalleryInfo>): List<BaseGalleryInfo> {
    val remaining = selected.toMutableMap()
    return loaded.mapNotNull { remaining.remove(it.gid) } + remaining.values.sortedBy { it.gid }
}

internal class BatchTorrentResult(
    private val links: Set<String>,
    val unavailable: Int,
    val failed: Int,
) {
    suspend fun copyTo(write: (String) -> Unit): Int {
        if (links.isEmpty()) return 0
        val text = links.joinToString("\n")
        currentCoroutineContext().ensureActive()
        write(text)
        return links.size
    }
}

internal suspend fun collectBatchTorrents(
    galleries: List<BaseGalleryInfo>,
    mode: BatchTorrentPickMode,
    concurrency: Int,
    fetch: suspend (BaseGalleryInfo) -> List<Torrent>,
): BatchTorrentResult {
    val results = galleries.parMap(concurrency = concurrency.coerceIn(1, 4)) { gallery ->
        try {
            Result.success(fetch(gallery).batchMagnet(mode))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
    currentCoroutineContext().ensureActive()
    val links = linkedSetOf<String>()
    var unavailable = 0
    var failed = 0
    for (result in results) {
        val link = result.getOrNull()
        when {
            result.isFailure -> failed++
            link == null -> unavailable++
            else -> links.add(link)
        }
    }
    return BatchTorrentResult(links, unavailable, failed)
}

context(_: Context, _: DialogState, _: SnackbarHostState)
internal suspend fun copyFavoriteMagnets(galleries: List<BaseGalleryInfo>) {
    val mode = BatchTorrentPickMode.fromPreference(Settings.batchTorrentPickMode.value)
    val result = dialog<BatchTorrentResult> { continuation ->
        LaunchedEffect(continuation) {
            try {
                val batch = withIOContext {
                    collectBatchTorrents(galleries, mode, Settings.multiThreadDownload.value) {
                        EhEngine.getTorrentList(it.gid, it.token)
                    }
                }
                continuation.resume(batch)
            } catch (e: CancellationException) {
                continuation.cancel(e)
                throw e
            }
        }
        AlertDialog(
            onDismissRequest = { continuation.cancel() },
            title = { Text(stringResource(R.string.batch_torrent_copy)) },
            icon = { CircularWavyProgressIndicator() },
            text = { Text(stringResource(R.string.please_wait)) },
            confirmButton = {
                TextButton(onClick = { continuation.cancel() }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }
    val copied = try {
        result.copyTo { copyTextToClipboard(it, isSensitive = true) }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        snackbar(string(R.string.batch_torrent_clipboard_failed))
        return
    }
    snackbar(string(R.string.batch_torrent_result, copied, result.unavailable, result.failed))
}
