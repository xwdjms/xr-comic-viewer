package com.jmviewer.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.jmviewer.data.ComicItem
import com.jmviewer.data.DownloadEntry
import com.jmviewer.data.FavoriteEntry
import com.jmviewer.data.HistoryEntry
import com.jmviewer.ui.Action
import com.jmviewer.ui.CoverCard
import com.jmviewer.ui.Notice
import com.jmviewer.ui.RefreshButton
import com.jmviewer.ui.coverRequest
import com.jmviewer.ui.primary
import com.jmviewer.ui.secondary
import com.jmviewer.ui.textTarget
import com.jmviewer.vm.LibraryUiState
import com.jmviewer.vm.LibraryViewModel
import com.jmviewer.vm.SettingsViewModel
import com.pico.spatial.ui.design.Text

private enum class LibraryTab(val label: String) { FAVORITES("本地收藏"), HISTORY("历史"), DOWNLOADS("下载") }

@Composable
internal fun LibraryPane(
    vm: LibraryViewModel,
    @Suppress("UNUSED_PARAMETER") settings: SettingsViewModel,
    onOpen: (String, String?) -> Unit,
) {
    val state by vm.state.collectAsState()
    var tab by remember { mutableStateOf(LibraryTab.FAVORITES) }
    Column(Modifier.fillMaxSize().padding(horizontal = 32.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().height(64.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("书库", color = primary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            LibraryTab.entries.forEach { t ->
                Action(label = t.label, selected = tab == t, onClick = { tab = t })
            }
            Box(Modifier.weight(1f))
            Text(
                when (tab) {
                    LibraryTab.FAVORITES -> "仅保存在本机 · 无账号同步"
                    LibraryTab.HISTORY -> "最近阅读"
                    LibraryTab.DOWNLOADS -> "离线章节"
                },
                color = secondary,
                fontSize = 13.sp,
            )
            RefreshButton(onClick = { vm.refreshLocal() })
        }
        when (tab) {
            LibraryTab.FAVORITES -> FavoriteList(state, vm, onOpen)
            LibraryTab.HISTORY -> HistoryList(state.history, onOpen)
            LibraryTab.DOWNLOADS -> DownloadList(vm, state.downloads, onOpen)
        }
    }
}

@Composable
private fun FavoriteList(state: LibraryUiState, vm: LibraryViewModel, onOpen: (String, String?) -> Unit) {
    if (state.favorites.isEmpty()) {
        Notice("还没有本地收藏。打开作品详情点「收藏」，就会保存在这台设备上。")
        return
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(160.dp),
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(bottom = 36.dp),
    ) {
        items(state.favorites, key = { it.sourceKey + "\u0000" + it.albumId }) { fav ->
            FavoriteCard(fav, onOpen = { onOpen(fav.albumId, null) }, onRemove = { vm.unfavorite(fav.albumId) })
        }
    }
}

@Composable
private fun FavoriteCard(fav: FavoriteEntry, onOpen: () -> Unit, onRemove: () -> Unit) {
    val item = ComicItem(
        id = fav.albumId,
        name = fav.name,
        author = fav.author,
        category = fav.category,
        tags = fav.tags,
        cover = fav.cover,
        coverHeaders = fav.coverHeaders,
        sourceKey = fav.sourceKey,
    )
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        CoverCard(item = item, onClick = onOpen)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Action(label = "移除", onClick = onRemove)
        }
    }
}

@Composable
private fun HistoryList(items: List<HistoryEntry>, onOpen: (String, String?) -> Unit) {
    if (items.isEmpty()) {
        Notice("还没有阅读记录")
        return
    }
    Column(Modifier.fillMaxSize().columnScroll()) {
        items.forEach { e ->
            Row(
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).padding(vertical = 6.dp)
                    .textTarget { onOpen(e.albumId, e.chapterId) },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CoverThumb(coverRequest(e))
                Column(Modifier.weight(1f)) {
                    Text(e.albumName, color = primary, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${e.chapterName} · 第 ${e.page + 1}/${e.total.coerceAtLeast(1)} 页",
                        color = secondary,
                        fontSize = 13.sp,
                    )
                }
                Action(label = "继续", onClick = { onOpen(e.albumId, e.chapterId) })
            }
        }
    }
}

@Composable
private fun DownloadList(
    vm: LibraryViewModel,
    items: List<DownloadEntry>,
    onOpen: (String, String?) -> Unit,
) {
    if (items.isEmpty()) {
        Notice("没有已下载的章节")
        return
    }
    Column(Modifier.fillMaxSize().columnScroll()) {
        items.forEach { d ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CoverThumb(coverRequest(d))
                Column(Modifier.weight(1f)) {
                    Text(d.albumName, color = primary, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${d.chapterName} · ${if (d.status == 1) "已完成" else if (d.status == 2) "失败" else "下载中"} ${d.done}/${d.total.coerceAtLeast(1)}",
                        color = secondary,
                        fontSize = 13.sp,
                    )
                }
                if (d.status == 1) {
                    Action(label = "阅读", onClick = { onOpen(d.albumId, d.chapterId) })
                }
                Action(label = "删除", onClick = { vm.removeDownload(d.chapterId) })
            }
        }
    }
}

@Composable
private fun CoverThumb(model: Any) {
    Box(
        Modifier
            .size(72.dp, 96.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(primary.copy(alpha = .07f)),
    ) {
        AsyncImage(
            model = model,
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
        )
    }
}

@Composable
private fun Modifier.columnScroll(): Modifier = this.verticalScroll(rememberScrollState())
