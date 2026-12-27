package com.jmviewer.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jmviewer.JMApp
import com.jmviewer.data.DownloadEntry
import com.jmviewer.data.FavoriteEntry
import com.jmviewer.data.HistoryEntry
import com.jmviewer.update.UpdateChecker
import com.jmviewer.update.UpdateCheckResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class LibraryUiState(
    val history: List<HistoryEntry> = emptyList(),
    val downloads: List<DownloadEntry> = emptyList(),
    /** 只在本地保存的收藏，不依赖登录或源站书库。 */
    val favorites: List<FavoriteEntry> = emptyList(),
)

/** 书库状态：历史、下载、本地收藏均来自 library.json。 */
class LibraryViewModel : ViewModel() {
    private val app get() = JMApp.instance
    private val _state = MutableStateFlow(LibraryUiState())
    val state: StateFlow<LibraryUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            app.library.snapshot.collect { snap ->
                _state.value = LibraryUiState(
                    history = snap.history,
                    downloads = snap.downloads,
                    favorites = snap.favorites,
                )
            }
        }
    }

    fun refreshLocal() {
        app.library.reload()
    }

    fun unfavorite(albumId: String) {
        val entry = _state.value.favorites.firstOrNull { it.albumId == albumId } ?: return
        app.library.removeFavorite(entry.sourceKey, entry.albumId)
    }

    fun clearHistory() = app.library.clearHistory()

    fun removeDownload(chapterId: String) {
        val entry = app.library.downloadFor(chapterId) ?: return
        runCatching { java.io.File(entry.dir).deleteRecursively() }
        app.library.removeDownload(chapterId)
    }
}

class SettingsViewModel : ViewModel() {
    private val app get() = JMApp.instance

    private val _refresh = MutableStateFlow(0)
    val refresh: StateFlow<Int> = _refresh.asStateFlow()

    val prefs get() = app.prefs

    fun touch() {
        _refresh.value = _refresh.value + 1
    }

    fun setRtl(v: Boolean) { app.prefs.rightToLeft = v; touch() }
    fun setReadMode(v: Int) { app.prefs.readMode = v; touch() }
    fun setPageLayout(v: Int) { app.prefs.pageLayout = v; touch() }
    fun setPreload(v: Boolean) { app.prefs.preload = v; touch() }
    fun setPreloadCount(v: Int) { app.prefs.preloadCount = v; touch() }
    fun setZoom(v: Boolean) { app.prefs.zoomEnabled = v; touch() }
    fun setFullscreen(v: Boolean) { app.prefs.fullscreen = v; touch() }
    fun setKeepScreenOn(v: Boolean) { app.prefs.keepScreenOn = v; touch() }
    fun setShowPageNumber(v: Boolean) { app.prefs.showPageNumber = v; touch() }
    fun setMaxSide(v: Int) { app.prefs.maxImageSide = v; touch() }
    fun setAutoMarkRead(v: Boolean) { app.prefs.autoMarkRead = v; touch() }

    fun currentVersionName(): String = runCatching {
        app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty()
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: "3.0.0"

    fun checkForUpdate(onResult: (UpdateCheckResult) -> Unit) {
        viewModelScope.launch {
            onResult(UpdateChecker.checkUpdate(currentVersionName()))
        }
    }

    /** 导入规则脚本（粘贴或文件内容），完成后刷新源列表。 */
    fun importSource(script: String, onResult: (String, Boolean) -> Unit) {
        viewModelScope.launch {
            try {
                val desc = app.sources.importScript(script)
                app.sources.selectSource(desc.key)
                touch()
                onResult("已导入并启用：${desc.name}（${desc.version}）", true)
            } catch (t: Throwable) {
                onResult("导入失败：${t.message ?: "未知错误"}", false)
            }
        }
    }

    /** 从 GitHub raw / 任意 http(s) 地址拉取一个 Venera 兼容 .js 并导入。 */
    fun importSourceUrl(url: String, onResult: (String, Boolean) -> Unit) {
        viewModelScope.launch {
            try {
                val desc = app.sources.importFromUrl(url)
                app.sources.selectSource(desc.key)
                touch()
                onResult("已导入并启用：${desc.name}（${desc.version}）", true)
            } catch (t: Throwable) {
                onResult("导入失败：${t.message ?: "未知错误"}", false)
            }
        }
    }

    fun removeSource(key: String, onResult: (String) -> Unit) {
        viewModelScope.launch {
            try {
                val d = app.sources.sources.value.firstOrNull { it.key == key }
                app.sources.removeSource(key)
                touch()
                onResult("已删除：${d?.name ?: key}")
            } catch (t: Throwable) {
                onResult("删除失败：${t.message ?: "未知错误"}")
            }
        }
    }

    /** 重新安装/覆盖 APK 内置的 6 条规则，方便用户删除后找回。 */
    fun restoreBundledRules(onResult: (String) -> Unit) {
        runCatching {
            val count = app.sources.restoreBundledRules()
            touch()
            onResult("已恢复 $count 条内置规则")
        }.onFailure {
            onResult("恢复失败：${it.message ?: "未知错误"}")
        }
    }

    fun selectSource(key: String) {
        app.sources.selectSource(key)
        touch()
    }
}
