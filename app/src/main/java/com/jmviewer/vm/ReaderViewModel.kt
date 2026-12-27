package com.jmviewer.vm

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.jmviewer.JMApp
import com.jmviewer.data.ProgressEntry
import com.jmviewer.data.SeriesItem
import com.jmviewer.net.ImageRequests
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class ReaderState(
    val albumId: String = "",
    val albumName: String = "",
    val chapterId: String = "",
    val chapterName: String = "",
    val chapters: List<SeriesItem> = emptyList(),
    val chapterIndex: Int = 0,
    val pages: List<ReaderViewModel.Page> = emptyList(),
    val scrambleId: Long = 0L,
    val currentPage: Int = 0,
    val total: Int = 0,
    val loading: Boolean = true,
    val error: String? = null,
    val downloaded: Boolean = false,
    /** 双页模式下左右并排的两页，单页模式长度为 1 */
    val spreadSize: Int = 1,
    /**
     * 跳页信号：每次「用户主动要求跳页」都 +1。
     * 界面只靠 currentPage 判断会漏掉「目标页 == 当前页」和
     * 「翻页动画还没停就又点了一次」这两种情况，所以单独给一个计数器。
     */
    val seekTick: Int = 0,
    val albumCover: String = "",
    val albumCoverHeaders: Map<String, String> = emptyMap(),
    val albumSourceKey: String = "",
) {
    val hasPrevChapter: Boolean get() = chapterIndex > 0
    val hasNextChapter: Boolean get() = chapterIndex in 0 until chapters.lastIndex
    val chapterCount: Int get() = chapters.size
    val chapterSort: Int get() = chapters.getOrNull(chapterIndex)?.sort ?: 0
}

class ReaderViewModel : ViewModel() {

    sealed interface Page {
        data class Remote(
            val url: String,
            val fileName: String,
            val headers: Map<String, String> = emptyMap(),
        ) : Page

        data class Local(val path: String) : Page
    }

    private val app get() = JMApp.instance
    private val _state = MutableStateFlow(ReaderState())
    val state: StateFlow<ReaderState> = _state.asStateFlow()

    private var albumId: String = ""
    private val preloadJobs = mutableMapOf<Int, Job>()
    private val preloaded = mutableSetOf<String>()

    fun load(albumId: String, chapterId: String, startPage: Int = 0) {
        this.albumId = albumId
        _state.value = _state.value.copy(loading = true, error = null)
        viewModelScope.launch {
            try {
                val (album, chapter) = withContext(Dispatchers.IO) {
                    val a = app.sources.album(albumId)
                    val c = app.sources.chapter(chapterId, a.id)
                    a to c
                }
                val chapters = album.series.ifEmpty {
                    listOf(SeriesItem(chapter.id, album.name, 1))
                }
                val idx = chapters.indexOfFirst { it.id == chapterId }
                    .let { if (it >= 0) it else chapters.indexOfFirst { it.id == chapter.id } }

                val localFiles = app.library.downloadFor(chapter.id)
                    ?.let { File(it.dir) }
                    ?.takeIf { it.isDirectory }
                    ?.listFiles { f -> f.isFile && f.name.endsWith(".jpg", ignoreCase = true) }
                    ?.sortedBy { it.name }
                    ?.takeIf { it.size >= chapter.images.size }

                val pages: List<Page> = if (localFiles != null) {
                    localFiles.map { Page.Local(it.absolutePath) }
                } else {
                    chapter.images.map { url ->
                        Page.Remote(
                            url = url,
                            fileName = url.substringAfterLast('/').substringBefore('?').ifBlank { "page.jpg" },
                            headers = app.sources.imageHeaders(chapter, url),
                        )
                    }
                }

                val resume = app.library.progressFor(album.id)
                    ?.takeIf { it.chapterId == chapter.id }?.page ?: 0
                val begin = if (startPage > 0) startPage else resume

                _state.value = ReaderState(
                    albumId = album.id,
                    albumName = album.name,
                    chapterId = chapter.id,
                    chapterName = chapter.name.ifBlank { chapters.getOrNull(idx.coerceAtLeast(0))?.name.orEmpty() },
                    chapters = chapters,
                    chapterIndex = idx.coerceAtLeast(0),
                    pages = pages,
                    scrambleId = 0L,
                    currentPage = begin.coerceIn(0, (pages.size - 1).coerceAtLeast(0)),
                    total = pages.size,
                    loading = false,
                    downloaded = localFiles != null,
                    albumCover = album.cover,
                    albumCoverHeaders = album.coverHeaders,
                    albumSourceKey = album.sourceKey,
                )
                preloaded.clear()
                preloadJobs.values.forEach { it.cancel() }
                preloadJobs.clear()
                schedulePreload(begin)
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                _state.value = _state.value.copy(loading = false, error = t.message ?: "加载失败")
            }
        }
    }

    fun switchChapter(chapterId: String) {
        load(albumId, chapterId, 0)
    }

    fun nextChapter() {
        val s = _state.value
        s.chapters.getOrNull(s.chapterIndex + 1)?.let { switchChapter(it.id) }
    }

    fun prevChapter() {
        val s = _state.value
        s.chapters.getOrNull(s.chapterIndex - 1)?.let { switchChapter(it.id) }
    }

    fun setPage(page: Int) {
        if (page == _state.value.currentPage) return
        _state.value = _state.value.copy(currentPage = page)
        schedulePreload(page)
        saveProgress(page)
    }

    /** 双页模式一次翻两页 */
    fun setSpreadSize(size: Int) {
        if (size == _state.value.spreadSize) return
        _state.value = _state.value.copy(spreadSize = size.coerceIn(1, 2))
    }

    private fun saveProgress(page: Int) {
        val s = _state.value
        if (s.total <= 0 || s.albumId.isBlank()) return
        app.library.recordReading(
            history = com.jmviewer.data.HistoryEntry(
                albumId = s.albumId,
                albumName = s.albumName,
                chapterId = s.chapterId,
                chapterName = s.chapterName,
                page = page,
                total = s.total,
                cover = s.albumCover,
                chapterSort = s.chapterSort,
                chapterCount = s.chapterCount,
                sourceKey = s.albumSourceKey,
                coverHeaders = s.albumCoverHeaders,
            ),
            progress = ProgressEntry(
                albumId = s.albumId,
                chapterId = s.chapterId,
                chapterName = s.chapterName,
                chapterSort = s.chapterSort,
                chapterCount = s.chapterCount,
                page = page,
                total = s.total,
            ),
        )
    }

    // ---------------------------------------------------------------- 预加载

    private fun schedulePreload(fromPage: Int) {
        // 预加载统一由 ComicSession 负责（与解码/深度共用同一份缓存）。
        if (true) return
        val s = _state.value
        if (!app.prefs.preload || s.pages.isEmpty()) return
        val count = app.prefs.preloadCount.coerceIn(0, 12)
        if (count == 0) return
        val back = (fromPage - 2).coerceAtLeast(0)
        val end = (fromPage + count).coerceAtMost(s.pages.lastIndex)
        for (i in back..end) {
            if (i == fromPage) continue
            val page = s.pages.getOrNull(i) ?: continue
            if (page is Page.Local) continue
            val key = "preload:${s.chapterId}:$i"
            if (!preloaded.add(key)) continue
            preloadJobs[i] = viewModelScope.launch {
                runCatching { preloadOne(page, s) }
            }
        }
        if (preloaded.size > 64) {
            val keep = back..end
            preloaded.retainAll { k ->
                val idx = k.substringAfterLast(':').toIntOrNull() ?: return@retainAll false
                idx in keep
            }
        }
    }

    private suspend fun preloadOne(page: Page, s: ReaderState) {
        if (page !is Page.Remote) return
        val ctx: Context = app
        val model = ImageRequests.photo(
            url = page.url,
            chapterId = s.chapterId,
            fileName = page.fileName,
            scrambleId = s.scrambleId,
            headers = page.headers,
        )
        val request = ImageRequest.Builder(ctx)
            .data(model)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCachePolicy(CachePolicy.ENABLED)
            .build()
        ctx.imageLoader.execute(request)
    }

    /** 用户手动跳页：给界面一个跳页信号，由界面滚过去 */
    fun jumpTo(page: Int) {
        val target = page.coerceIn(0, (_state.value.pages.size - 1).coerceAtLeast(0))
        _state.value = _state.value.copy(
            currentPage = target,
            seekTick = _state.value.seekTick + 1,
        )
        schedulePreload(target)
        saveProgress(target)
    }
}
