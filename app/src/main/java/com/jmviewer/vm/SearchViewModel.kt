package com.jmviewer.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jmviewer.JMApp
import com.jmviewer.data.ComicItem
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

data class SearchState(
    val query: String = "",
    val submitted: String = "",
    val items: List<ComicItem> = emptyList(),
    val total: Int = 0,
    val page: Int = 1,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
    val suggestions: List<String> = emptyList(),
    val redirectAlbumId: String? = null,
    val history: List<String> = emptyList(),
    val sourceKey: String = "",
) {
    val canLoadMore: Boolean get() = items.size < total && total > 0 && !loadingMore && !loading
}

class SearchViewModel : ViewModel() {

    private val app get() = JMApp.instance
    private val _state = MutableStateFlow(SearchState())
    val state: StateFlow<SearchState> = _state.asStateFlow()

    private val queryFlow = MutableStateFlow("")
    private var job: Job? = null

    init {
        observeQuery()
        viewModelScope.launch {
            app.library.snapshot.collect { snap ->
                _state.value = _state.value.copy(history = snap.searchHistory)
            }
        }
        viewModelScope.launch {
            app.sources.activeKey.collect { key ->
                job?.cancel()
                _state.value = _state.value.copy(
                    sourceKey = key,
                    submitted = "",
                    items = emptyList(),
                    total = 0,
                    page = 1,
                    loading = false,
                    loadingMore = false,
                    error = null,
                    redirectAlbumId = null,
                )
            }
        }
    }

    @OptIn(FlowPreview::class)
    private fun observeQuery() {
        viewModelScope.launch {
            queryFlow.debounce(400).drop(1).collect { q ->
                if (q.length >= 2) fetch(q, 1, recordHistory = false)
            }
        }
    }

    fun updateQuery(text: String) {
        _state.value = _state.value.copy(query = text)
        queryFlow.value = text
    }

    fun submit() {
        val q = _state.value.query.trim()
        if (q.isEmpty()) return
        app.library.addSearchHistory(q)
        fetch(q, 1, recordHistory = true)
    }

    /** 从详情页点标签跳过来：直接把关键词塞进去并搜索 */
    fun searchKeyword(keyword: String) {
        val k = keyword.trim()
        if (k.isEmpty()) return
        _state.value = _state.value.copy(query = k)
        queryFlow.value = k
        app.library.addSearchHistory(k)
        fetch(k, 1, recordHistory = true)
    }

    fun clear() {
        job?.cancel()
        _state.value = _state.value.copy(
            query = "",
            submitted = "",
            items = emptyList(),
            total = 0,
            error = null,
            suggestions = emptyList(),
        )
        queryFlow.value = ""
    }

    fun removeHistory(keyword: String) = app.library.removeSearchHistory(keyword)

    fun clearHistory() = app.library.clearSearchHistory()

    private fun fetch(query: String, page: Int, recordHistory: Boolean) {
        job?.cancel()
        val s = _state.value
        _state.value = s.copy(
            submitted = query,
            loading = page == 1,
            loadingMore = page > 1,
            error = null,
            items = if (page == 1) emptyList() else s.items,
        )
        job = viewModelScope.launch {
            try {
                val result = app.sources.search(_state.value.sourceKey, query, page)
                _state.value = _state.value.copy(
                    items = if (page == 1) result.items else (_state.value.items + result.items)
                        .distinctBy { it.sourceKey to it.id },
                    total = result.total,
                    page = page,
                    loading = false,
                    loadingMore = false,
                    suggestions = result.tagSuggestions,
                    redirectAlbumId = result.redirectAlbumId,
                )
            } catch (t: Throwable) {
                _state.value = _state.value.copy(
                    loading = false,
                    loadingMore = false,
                    error = t.message ?: "搜索失败",
                )
            }
        }
    }

    fun loadMore() {
        val s = _state.value
        if (!s.canLoadMore || s.submitted.isBlank()) return
        fetch(s.submitted, s.page + 1, recordHistory = false)
    }

    fun consumeRedirect(): String? {
        val id = _state.value.redirectAlbumId ?: return null
        _state.value = _state.value.copy(redirectAlbumId = null)
        return id
    }
}
