package com.hippo.ehviewer.ui.screen

import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.util.containsIgnoreCase
import com.hippo.ehviewer.download.DownloadsFilterMode
import com.hippo.ehviewer.download.SortMode
import kotlinx.serialization.Serializable

@Serializable
data class DownloadsFilterState(
    val mode: DownloadsFilterMode,
    val label: String?,
    val state: Int = -1,
    val keyword: String = "",
) {
    val allowsGalleryReorder get() = keyword.isEmpty() && state == -1 && (label == "" || mode == DownloadsFilterMode.CUSTOM)

    fun canReorder(sort: SortMode, grid: Boolean, searching: Boolean, selecting: Boolean) = sort == SortMode.Custom && allowsGalleryReorder && !grid && !searching && !selecting
}

fun DownloadsFilterState.take(info: DownloadInfo) = mode.take(info, label) &&
    (state == -1 || info.state == state) &&
    with(info) {
        title.containsIgnoreCase(keyword) ||
            titleJpn.containsIgnoreCase(keyword) ||
            simpleTags?.any { it.containsIgnoreCase(keyword) } == true
    }
