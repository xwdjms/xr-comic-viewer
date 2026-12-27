package com.jmviewer.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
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
import com.jmviewer.AppBus
import com.jmviewer.data.AlbumComment
import com.jmviewer.data.AlbumDetail
import com.jmviewer.data.ComicItem
import com.jmviewer.data.SeriesItem
import com.jmviewer.ui.Action
import com.jmviewer.ui.Notice
import com.jmviewer.ui.RefreshButton
import com.jmviewer.ui.coverRequest
import com.jmviewer.ui.primary
import com.jmviewer.ui.secondary
import com.jmviewer.ui.target
import com.jmviewer.ui.textTarget
import com.jmviewer.vm.DetailState
import com.jmviewer.vm.DetailViewModel
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.TextField

/** 章节显示名：服务端 `SeriesItem.name` 经常为空，空时退到「第 N 话」。 */
internal fun seriesLabel(s: SeriesItem, index: Int): String =
    s.name.ifBlank { "第 ${s.sort.takeIf { it > 0 } ?: (index + 1)} 话" }

/** 中栏：漫画详情（封面 / 标题 / 可点的作者与标签 / 阅读与下载 / 章节列表）。 */
@Composable
internal fun DetailPane(
    state: DetailState,
    onBack: () -> Unit,
    onRead: (albumId: String, chapterId: String, page: Int) -> Unit,
    vm: DetailViewModel,
) {
    val album = state.album
    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().height(60.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Action(label = "← 返回", onClick = onBack)
            Text(
                album?.name ?: "作品详情",
                color = primary,
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Action(
                label = if (state.isFavorite) "已收藏" else "收藏",
                selected = state.isFavorite,
                enabled = album != null && !state.loading,
                onClick = { vm.toggleFavorite() },
            )
            RefreshButton(enabled = !state.loading, onClick = { vm.load(state.albumId) })
        }
        val error = state.error
        when {
            state.loading && album == null -> Notice("正在加载作品…")
            error != null && album == null -> Notice(error) { vm.load(state.albumId) }
            album == null -> Notice("作品不存在")
            else -> DetailBody(album, state, onRead, vm)
        }
    }
}

@Composable
private fun DetailBody(
    album: AlbumDetail,
    state: DetailState,
    onRead: (albumId: String, chapterId: String, page: Int) -> Unit,
    vm: DetailViewModel,
) {
    val coverModel = coverRequest(album, big = true)
    val chapter = state.chapter
    val readChapterId = chapter?.id ?: album.series.firstOrNull()?.id.orEmpty()
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Box(
                modifier = Modifier
                    .width(196.dp)
                    .height(272.dp)
                    .clip(RoundedCornerShape(15.dp))
                    .background(primary.copy(alpha = .07f)),
            ) {
                AsyncImage(
                    model = coverModel,
                    contentDescription = album.name,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    album.name,
                    color = primary,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                )
                if (album.authors.isNotEmpty()) {
                    KeywordLine(label = "作者") {
                        album.authors.forEach { a -> ClickChip(a) }
                    }
                }
                if (album.totalPhotos > 0 || chapter != null) {
                    Text(
                        "页数：${chapter?.pageCount ?: album.totalPhotos}",
                        color = secondary,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                if (album.tags.isNotEmpty()) {
                    KeywordLine(label = "标签") {
                        album.tags.forEach { t -> ClickChip(t) }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        onClick = {
                            if (readChapterId.isNotBlank()) onRead(album.id, readChapterId, state.readingPage)
                        },
                        enabled = readChapterId.isNotBlank(),
                        size = ButtonDefaults.Regular,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (state.readingPage > 0) "继续阅读（第 ${state.readingPage + 1} 页）" else "开始阅读")
                    }
                    Action(
                        label = if (state.download?.status == 1) "重新下载" else "下载",
                        enabled = readChapterId.isNotBlank(),
                        onClick = { vm.refreshDownload() },
                    )
                }
                val download = state.download
                if (download != null) {
                    Text(
                        "下载：${download.done}/${download.total.coerceAtLeast(1)} ${if (download.status == 1) "已完成" else if (download.status == 2) "失败" else "进行中"}",
                        color = secondary,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
        if (album.description.isNotBlank()) {
            Text(
                album.description,
                color = secondary,
                fontSize = 14.sp,
                lineHeight = 21.sp,
                modifier = Modifier.padding(bottom = 12.dp),
            )
        }
        if (album.isSeries) {
            Text("章节（${album.series.size}）", color = primary, fontSize = 18.sp, modifier = Modifier.padding(bottom = 8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                album.series.forEachIndexed { idx, s ->
                    val selected = chapter?.id == s.id
                    Action(
                        label = seriesLabel(s, idx),
                        selected = selected,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { vm.loadChapter(s.id) },
                    )
                }
            }
        } else {
            Action(
                label = if (chapter != null) "本章共 ${chapter.pageCount} 页" else "加载章节…",
                modifier = Modifier.fillMaxWidth(),
                onClick = { if (readChapterId.isNotBlank()) onRead(album.id, readChapterId, 0) },
            )
        }
    }
}

/** 作者 / 标签一行：文字可点，点了发搜索请求，Home 窗口切到搜索页。 */
@Composable
private fun KeywordLine(label: String, content: @Composable () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text("$label：", color = secondary, fontSize = 14.sp)
        Row(
            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) { content() }
    }
}

@Composable
private fun ClickChip(text: String) {
    Text(
        text,
        color = primary,
        fontSize = 14.sp,
        maxLines = 1,
        modifier = Modifier.textTarget { AppBus.requestSearch(text) },
    )
}

/** 右栏上半部分：相关推荐（带缩略图、可点）。 */
@Composable
internal fun RelatedPanel(items: List<ComicItem>, onOpen: (String) -> Unit) {
    if (items.isEmpty()) {
        Notice("暂无相关推荐")
        return
    }
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items.forEach { item -> RelatedRow(item) { onOpen(item.id) } }
    }
}

@Composable
private fun RelatedRow(item: ComicItem, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(primary.copy(alpha = .045f))
            .target { onClick() }
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(width = 74.dp, height = 96.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(primary.copy(alpha = .07f)),
        ) {
            AsyncImage(
                model = coverRequest(item),
                contentDescription = item.name,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                item.name,
                color = primary,
                fontSize = 15.sp,
                lineHeight = 19.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.author.isNotBlank()) {
                Text(
                    item.author,
                    color = secondary,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** 右栏下半部分：评论（只读）。免登录版本不提供发评论。 */
@Composable
internal fun CommentsPanel(state: DetailState, vm: DetailViewModel) {
    val album = state.album
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "评论（${state.commentTotal}）",
                color = primary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            RefreshButton(enabled = album != null && !state.commentsLoading, onClick = { vm.loadComments() })
        }
        Column(
            modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val error = state.commentsError
            when {
                state.commentsLoading && state.comments.isEmpty() -> Notice("正在加载评论…")
                error != null && state.comments.isEmpty() -> Notice(error) { vm.loadComments() }
                state.comments.isEmpty() -> Notice("还没有评论")
                else -> state.comments.forEach { c -> CommentRow(c) }
            }
            if (state.canLoadMoreComments) {
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Action(
                        label = if (state.commentsLoading) "加载中…" else "加载更多",
                        enabled = !state.commentsLoading,
                        onClick = { vm.loadMoreComments() },
                    )
                }
            }
        }
        Text(
            "免登录模式：评论仅供浏览",
            color = secondary,
            fontSize = 13.sp,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
    }
}

@Composable
private fun CommentRow(c: AlbumComment) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(primary.copy(alpha = .045f))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(c.user, color = primary, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            Spacer(Modifier.weight(1f))
            if (c.time.isNotBlank()) Text(c.time, color = secondary, fontSize = 12.sp, maxLines = 1)
        }
        if (c.hasContent) {
            Text(c.content, color = secondary, fontSize = 14.sp, lineHeight = 19.sp)
        }
    }
}
