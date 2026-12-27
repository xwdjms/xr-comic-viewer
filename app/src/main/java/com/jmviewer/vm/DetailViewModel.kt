package com.jmviewer.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jmviewer.JMApp
import com.jmviewer.data.AlbumDetail
import com.jmviewer.data.ChapterDetail
import com.jmviewer.data.ComicItem
import com.jmviewer.data.DownloadEntry
import com.jmviewer.data.FavoriteEntry
import com.jmviewer.data.HistoryEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

data class DetailState(
    val albumId: String = "",
    val album: AlbumDetail? = null,
    val chapter: ChapterDetail? = null,
    val loading: Boolean = true,
    val error: String? = null,
    val isFavorite: Boolean = false,
    val readingPage: Int = 0,
    val download: DownloadEntry? = null,
    /** 一次性提示（收藏结果等），消费后置空 */
    val message: String? = null,
    val comments: List<com.jmviewer.data.AlbumComment> = emptyList(),
    val commentTotal: Int = 0,
    val commentPage: Int = 1,
    val commentsLoading: Boolean = false,
    val commentsError: String? = null,
    val postingComment: Boolean = false,
) {
    val related: List<ComicItem> get() = album?.related ?: emptyList()
    val canLoadMoreComments: Boolean
        get() = commentTotal > 0 && comments.size < commentTotal && !commentsLoading
}

class DetailViewModel : ViewModel() {

    private val app get() = JMApp.instance
    private val _state = MutableStateFlow(DetailState())
    val state: StateFlow<DetailState> = _state.asStateFlow()

    fun load(albumId: String, chapterId: String? = null) {
        _state.value = _state.value.copy(albumId = albumId, loading = true, error = null)
        viewModelScope.launch {
            try {
                val album = app.sources.album(albumId)
                val progress = app.library.progressFor(album.id)
                val wanted = chapterId
                    ?: progress?.chapterId?.takeIf { it.isNotBlank() && belongsTo(it, album) }
                    ?: app.library.historyFor(album.id, "")?.chapterId?.takeIf { it.isNotBlank() && belongsTo(it, album) }
                    ?: album.series.firstOrNull()?.id
                val target = wanted?.takeIf { it.isNotBlank() } ?: album.series.firstOrNull()?.id.orEmpty()
                var chapter = loadChapter(album, target)
                if (chapter == null && target != album.series.firstOrNull()?.id) {
                    chapter = loadChapter(album, album.series.firstOrNull()?.id.orEmpty())
                }
                val actualId = chapter?.id ?: target
                val resumePage = when {
                    progress != null && progress.chapterId == actualId -> progress.page
                    else -> app.library.historyFor(album.id, actualId)?.page ?: 0
                }
                _state.value = DetailState(
                    albumId = album.id,
                    album = album,
                    chapter = chapter,
                    loading = false,
                    isFavorite = app.library.isFavorite(album.sourceKey, album.id),
                    readingPage = resumePage,
                    download = chapter?.let { app.library.downloadFor(it.id) },
                )
                loadComments()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                _state.value = _state.value.copy(loading = false, error = t.message ?: "加载失败")
            }
        }
    }

    private fun belongsTo(chapterId: String, album: AlbumDetail): Boolean {
        if (album.series.any { it.id == chapterId }) return true
        val decoded = com.jmviewer.source.SourceIds.decodeChapter(chapterId) ?: return false
        return decoded.first == album.id
    }

    private suspend fun loadChapter(album: AlbumDetail, chapterId: String): ChapterDetail? {
        if (chapterId.isBlank()) return null
        return try {
            app.sources.chapter(chapterId, album.id)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            if (chapterId == album.series.firstOrNull()?.id) throw t
            null
        }
    }

    fun loadChapter(chapterId: String) {
        val album = _state.value.album ?: return
        viewModelScope.launch {
            try {
                val chapter = app.sources.chapter(chapterId, album.id)
                val history = app.library.historyFor(album.id, chapterId)
                val downloaded = app.library.downloadFor(chapterId)
                _state.value = _state.value.copy(
                    chapter = chapter,
                    readingPage = history?.page ?: 0,
                    download = downloaded,
                    error = null,
                )
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                _state.value = _state.value.copy(error = t.message ?: "章节加载失败")
            }
        }
    }

    /** 收藏只写本地 library.json，不发送任何账号或收藏请求。 */
    fun toggleFavorite() {
        val album = _state.value.album ?: return
        val entry = FavoriteEntry(
            sourceKey = album.sourceKey,
            albumId = album.id,
            name = album.name,
            cover = album.cover,
            coverHeaders = album.coverHeaders,
            author = album.authors.joinToString(" / "),
            category = album.tags.firstOrNull().orEmpty(),
            tags = album.tags,
        )
        val now = app.library.toggleFavorite(entry)
        _state.value = _state.value.copy(
            isFavorite = now,
            message = if (now) "已加入本地收藏" else "已取消本地收藏",
        )
    }

    fun consumeMessage() {
        if (_state.value.message != null) _state.value = _state.value.copy(message = null)
    }

    fun saveProgress(page: Int) {
        val album = _state.value.album ?: return
        val chapter = _state.value.chapter ?: return
        app.library.recordHistory(
            HistoryEntry(
                albumId = album.id,
                albumName = album.name,
                chapterId = chapter.id,
                chapterName = chapter.name,
                page = page,
                total = chapter.images.size,
                sourceKey = album.sourceKey,
                cover = album.cover,
                coverHeaders = album.coverHeaders,
            ),
        )
    }

    fun refreshDownload() {
        val chapter = _state.value.chapter ?: return
        _state.value = _state.value.copy(download = app.library.downloadFor(chapter.id))
    }

    // ------------------------------------------------------------ 评论（只读，无需登录）

    fun loadComments() {
        val album = _state.value.album ?: return
        if (_state.value.commentsLoading) return
        _state.value = _state.value.copy(commentsLoading = true, commentsError = null)
        viewModelScope.launch {
            try {
                val page = app.sources.comments(album.id, album.subId, 1)
                _state.value = _state.value.copy(
                    comments = page.items,
                    commentTotal = if (page.total > 0) page.total else page.items.size,
                    commentPage = 1,
                    commentsLoading = false,
                )
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                _state.value = _state.value.copy(
                    commentsLoading = false,
                    commentsError = t.message ?: "评论加载失败",
                )
            }
        }
    }

    fun loadMoreComments() {
        val album = _state.value.album ?: return
        val s = _state.value
        if (s.commentsLoading || !s.canLoadMoreComments) return
        _state.value = s.copy(commentsLoading = true, commentsError = null)
        viewModelScope.launch {
            try {
                val next = s.commentPage + 1
                val page = app.sources.comments(album.id, album.subId, next)
                val merged = (_state.value.comments + page.items).distinctBy { it.id }
                _state.value = _state.value.copy(
                    comments = merged,
                    commentTotal = if (page.total > 0) page.total else merged.size,
                    commentPage = next,
                    commentsLoading = false,
                )
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                _state.value = _state.value.copy(
                    commentsLoading = false,
                    commentsError = t.message ?: "评论加载失败",
                )
            }
        }
    }

    /** 免登录版本不提供发评论；保留接口让界面给出明确说明。 */
    fun postComment(text: String) {
        _state.value = _state.value.copy(message = "当前为免登录模式，评论仅支持浏览")
    }

    fun clearCommentsError() {
        if (_state.value.commentsError != null) {
            _state.value = _state.value.copy(commentsError = null)
        }
    }

    fun deleteDownload() {
        val d = _state.value.download ?: return
        runCatching { File(d.dir).deleteRecursively() }
        app.library.removeDownload(d.chapterId)
        _state.value = _state.value.copy(download = null)
    }
}
