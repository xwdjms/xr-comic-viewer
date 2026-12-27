package com.jmviewer.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class HistoryEntry(
    val albumId: String,
    val albumName: String,
    val chapterId: String,
    val chapterName: String = "",
    val page: Int = 0,
    val total: Int = 0,
    val time: Long = 0L,
    val cover: String = "",
    /** 章节序号（合集里的第几话），用于「看到第几章」展示 */
    val chapterSort: Int = 0,
    val chapterCount: Int = 0,
    val sourceKey: String = "",
    val coverHeaders: Map<String, String> = emptyMap(),
)

@Serializable
data class DownloadEntry(
    val albumId: String,
    val albumName: String,
    val chapterId: String,
    val chapterName: String = "",
    val total: Int = 0,
    val done: Int = 0,
    val dir: String = "",
    val time: Long = 0L,
    val failed: Int = 0,
    val cover: String = "",
    val chapterSort: Int = 0,
    val chapterCount: Int = 0,
    /** 0 下载中 / 1 完成 / 2 失败 */
    val status: Int = 0,
    val sourceKey: String = "",
    val coverHeaders: Map<String, String> = emptyMap(),
)

@Serializable
data class ProgressEntry(
    val albumId: String,
    val chapterId: String,
    val chapterName: String = "",
    val chapterSort: Int = 0,
    val chapterCount: Int = 0,
    val page: Int = 0,
    val total: Int = 0,
    val time: Long = 0L,
)

/** 本地收藏条目：不依附任何账号，也不向源站同步。 */
@Serializable
data class FavoriteEntry(
    val sourceKey: String = "jm",
    val albumId: String,
    val name: String,
    val cover: String = "",
    val coverHeaders: Map<String, String> = emptyMap(),
    val author: String = "",
    val category: String = "",
    val tags: List<String> = emptyList(),
    val addedAt: Long = 0L,
)

@Serializable
data class LibrarySnapshot(
    val history: List<HistoryEntry> = emptyList(),
    val downloads: List<DownloadEntry> = emptyList(),
    val searchHistory: List<String> = emptyList(),
    /** 每个本子一条：上次读到哪一章哪一页 */
    val progress: List<ProgressEntry> = emptyList(),
    /** 本地收藏（书库收藏已完全改为离线保存） */
    val favorites: List<FavoriteEntry> = emptyList(),
)

/**
 * 本地书库：历史 / 下载记录 / 阅读进度 / 搜索历史。
 * 用单个 JSON 文件持久化，写入走临时文件 + 重命名，避免写一半断电损坏。
 *
 * 收藏也保存在这里：不登录、不访问云端收藏夹、不向任何账号同步。
 */
class LibraryStore(context: Context) {

    private val file = File(context.filesDir, "library.json")
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false; encodeDefaults = true }

    private val _snapshot = MutableStateFlow(load())
    val snapshot: StateFlow<LibrarySnapshot> = _snapshot.asStateFlow()

    /** 磁盘写入放到单线程后台，翻页时主线程不再被 JSON 序列化阻塞。 */
    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "LibraryStore-writer").apply { isDaemon = true }
    }

    @Volatile private var closed = false

    private fun load(): LibrarySnapshot = try {
        if (file.exists()) json.decodeFromString<LibrarySnapshot>(file.readText()) else LibrarySnapshot()
    } catch (t: Throwable) {
        LibrarySnapshot()
    }

    /** 从磁盘重读一遍，供下拉刷新用（下载服务改完文件后也能立刻看到） */
    fun reload() {
        _snapshot.value = load()
    }

    private fun save(snapshot: LibrarySnapshot) {
        _snapshot.value = snapshot
        if (closed) return
        writer.execute {
            try {
                val text = json.encodeToString(_snapshot.value)
                val tmp = File(file.parentFile, "library.json.tmp")
                tmp.writeText(text)
                if (file.exists()) file.delete()
                tmp.renameTo(file)
            } catch (_: Throwable) {
            }
        }
    }

    /** 一次写入进度和历史，只序列化一遍，翻页时省一半 IO。 */
    fun recordReading(history: HistoryEntry, progress: ProgressEntry) {
        val historyList = _snapshot.value.history.toMutableList()
        historyList.removeAll { it.albumId == history.albumId && it.chapterId == history.chapterId }
        historyList.add(0, history.copy(time = System.currentTimeMillis()))
        while (historyList.size > MAX_HISTORY) historyList.removeAt(historyList.size - 1)
        val progressList = _snapshot.value.progress.toMutableList()
        progressList.removeAll { it.albumId == progress.albumId }
        progressList.add(0, progress.copy(time = System.currentTimeMillis()))
        while (progressList.size > MAX_HISTORY) progressList.removeAt(progressList.size - 1)
        save(_snapshot.value.copy(history = historyList, progress = progressList))
    }

    // ----------------------------------------------------------- 历史

    fun recordHistory(entry: HistoryEntry) {
        val list = _snapshot.value.history.toMutableList()
        list.removeAll { it.albumId == entry.albumId && it.chapterId == entry.chapterId }
        list.add(0, entry.copy(time = System.currentTimeMillis()))
        while (list.size > MAX_HISTORY) list.removeAt(list.size - 1)
        save(_snapshot.value.copy(history = list))
    }

    fun historyFor(albumId: String, chapterId: String): HistoryEntry? =
        _snapshot.value.history.firstOrNull { it.albumId == albumId && it.chapterId == chapterId }

    fun clearHistory() = save(_snapshot.value.copy(history = emptyList()))

    // ----------------------------------------------------------- 阅读进度

    /** 记录「这个本子读到第几章第几页」，同一本子只留一条 */
    fun recordProgress(entry: ProgressEntry) {
        val list = _snapshot.value.progress.toMutableList()
        list.removeAll { it.albumId == entry.albumId }
        list.add(0, entry.copy(time = System.currentTimeMillis()))
        while (list.size > MAX_HISTORY) list.removeAt(list.size - 1)
        save(_snapshot.value.copy(progress = list))
    }

    fun progressFor(albumId: String): ProgressEntry? =
        _snapshot.value.progress.firstOrNull { it.albumId == albumId }

    // ----------------------------------------------------------- 下载

    fun upsertDownload(entry: DownloadEntry) {
        val list = _snapshot.value.downloads.toMutableList()
        val idx = list.indexOfFirst { it.chapterId == entry.chapterId }
        if (idx >= 0) list[idx] = entry else list.add(0, entry)
        save(_snapshot.value.copy(downloads = list))
    }

    fun removeDownload(chapterId: String) {
        val list = _snapshot.value.downloads.filterNot { it.chapterId == chapterId }
        save(_snapshot.value.copy(downloads = list))
    }

    fun downloadFor(chapterId: String): DownloadEntry? =
        _snapshot.value.downloads.firstOrNull { it.chapterId == chapterId }

    // ----------------------------------------------------------- 搜索历史

    fun addSearchHistory(keyword: String) {
        val k = keyword.trim()
        if (k.isEmpty()) return
        val list = _snapshot.value.searchHistory.toMutableList()
        list.removeAll { it.equals(k, ignoreCase = true) }
        list.add(0, k)
        while (list.size > MAX_SEARCH) list.removeAt(list.size - 1)
        save(_snapshot.value.copy(searchHistory = list))
    }

    fun removeSearchHistory(keyword: String) {
        val list = _snapshot.value.searchHistory.filterNot { it.equals(keyword, ignoreCase = true) }
        save(_snapshot.value.copy(searchHistory = list))
    }

    fun clearSearchHistory() = save(_snapshot.value.copy(searchHistory = emptyList()))

    // ----------------------------------------------------------- 本地收藏

    fun favorites(): List<FavoriteEntry> = _snapshot.value.favorites

    fun isFavorite(sourceKey: String, albumId: String): Boolean =
        _snapshot.value.favorites.any { it.sourceKey == sourceKey && it.albumId == albumId }

    /** 切换本地收藏，返回切换后的状态（true = 已收藏）。 */
    fun toggleFavorite(entry: FavoriteEntry): Boolean {
        val current = _snapshot.value.favorites
        val exists = current.any { it.sourceKey == entry.sourceKey && it.albumId == entry.albumId }
        val next = if (exists) {
            current.filterNot { it.sourceKey == entry.sourceKey && it.albumId == entry.albumId }
        } else {
            listOf(entry.copy(addedAt = System.currentTimeMillis())) + current
        }
        save(_snapshot.value.copy(favorites = next))
        return !exists
    }

    fun removeFavorite(sourceKey: String, albumId: String) {
        val next = _snapshot.value.favorites.filterNot {
            it.sourceKey == sourceKey && it.albumId == albumId
        }
        if (next.size != _snapshot.value.favorites.size) {
            save(_snapshot.value.copy(favorites = next))
        }
    }

    private companion object {
        const val MAX_HISTORY = 500
        const val MAX_SEARCH = 30
    }
}
