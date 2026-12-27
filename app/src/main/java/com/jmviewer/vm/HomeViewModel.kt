package com.jmviewer.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jmviewer.JMApp
import com.jmviewer.data.ComicItem
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class FeedState(
    val items: List<ComicItem> = emptyList(),
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val page: Int = 1,
    val total: Int = 0,
    val error: String? = null,
    val sourceKey: String = "",
    val categories: List<String> = emptyList(),
    val category: String = "0",
) {
    val canLoadMore: Boolean get() = items.size < total && total > 0 && !loadingMore && !loading
    val hasSource: Boolean get() = sourceKey.isNotBlank()
}

/** 发现页：没有导入源时保持空状态，由首页提示用户先添加配置。 */
class HomeViewModel : ViewModel() {

    private val app get() = JMApp.instance
    private val _state = MutableStateFlow(FeedState())
    val state: StateFlow<FeedState> = _state.asStateFlow()
    private var job: Job? = null

    init {
        viewModelScope.launch {
            app.sources.activeKey.collect { key ->
                job?.cancel()
                if (key.isBlank()) {
                    _state.value = FeedState()
                    return@collect
                }
                val desc = app.sources.sources.value.firstOrNull { it.key == key }
                _state.value = FeedState(
                    sourceKey = key,
                    categories = desc?.explore.orEmpty(),
                    category = "0",
                )
                reload()
            }
        }
    }

    fun selectSource(key: String) {
        app.sources.selectSource(key)
    }

    fun selectCategory(category: String) {
        if (category == _state.value.category) return
        _state.value = _state.value.copy(category = category)
        reload()
    }

    fun reload() {
        job?.cancel()
        val s = _state.value
        if (s.sourceKey.isBlank()) return
        if (s.categories.isEmpty()) {
            _state.value = s.copy(loading = false, items = emptyList(), total = 0, error = "这个源没有提供发现栏目，请到「搜索」里查找作品")
            return
        }
        _state.value = s.copy(loading = true, error = null, page = 1, items = emptyList())
        job = viewModelScope.launch {
            try {
                val result = app.sources.browse(
                    sourceKey = s.sourceKey,
                    categoryIndex = s.category.toIntOrNull() ?: 0,
                    page = 1,
                )
                _state.value = _state.value.copy(
                    items = result.items,
                    total = result.total,
                    page = 1,
                    loading = false,
                )
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                _state.value = _state.value.copy(loading = false, error = t.message ?: "加载失败")
            }
        }
    }

    fun loadMore() {
        val s = _state.value
        if (!s.canLoadMore || s.sourceKey.isBlank()) return
        _state.value = s.copy(loadingMore = true)
        viewModelScope.launch {
            try {
                val next = s.page + 1
                val result = app.sources.browse(
                    sourceKey = s.sourceKey,
                    categoryIndex = s.category.toIntOrNull() ?: 0,
                    page = next,
                )
                _state.value = _state.value.copy(
                    items = (_state.value.items + result.items).distinctBy { it.sourceKey to it.id },
                    page = next,
                    total = result.total,
                    loadingMore = false,
                )
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                _state.value = _state.value.copy(loadingMore = false, error = t.message)
            }
        }
    }
}
