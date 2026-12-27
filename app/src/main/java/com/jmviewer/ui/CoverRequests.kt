package com.jmviewer.ui

import com.jmviewer.data.AlbumDetail
import com.jmviewer.data.ComicItem
import com.jmviewer.data.DownloadEntry
import com.jmviewer.data.FavoriteEntry
import com.jmviewer.data.HistoryEntry
import com.jmviewer.net.ImageRequests
import com.jmviewer.net.JmImageRequest

internal fun coverRequest(item: ComicItem): JmImageRequest =
    ImageRequests.cover(item.cover, item.coverHeaders)

internal fun coverRequest(album: AlbumDetail, @Suppress("UNUSED_PARAMETER") big: Boolean = false): JmImageRequest =
    ImageRequests.cover(album.cover, album.coverHeaders)

internal fun coverRequest(
    @Suppress("UNUSED_PARAMETER") sourceKey: String,
    @Suppress("UNUSED_PARAMETER") albumId: String,
    cover: String,
    coverHeaders: Map<String, String>,
): JmImageRequest = ImageRequests.cover(cover, coverHeaders)

internal fun coverRequest(entry: FavoriteEntry): JmImageRequest =
    ImageRequests.cover(entry.cover, entry.coverHeaders)

internal fun coverRequest(entry: HistoryEntry): JmImageRequest =
    ImageRequests.cover(entry.cover, entry.coverHeaders)

internal fun coverRequest(entry: DownloadEntry): JmImageRequest =
    ImageRequests.cover(entry.cover, entry.coverHeaders)
