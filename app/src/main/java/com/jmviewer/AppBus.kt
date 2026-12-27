package com.jmviewer

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 跨窗口的小型通信总线。
 * Home 窗口与 Detail 窗口属于不同 Activity（不同 ViewModelStore），需要靠这里共享
 * “正在看的漫画 / 请求搜索的关键词 / 当前选集”。
 */
internal object AppBus {
    private val _searchRequest = MutableStateFlow<String?>(null)
    val searchRequest: StateFlow<String?> = _searchRequest.asStateFlow()

    fun requestSearch(term: String) {
        val value = term.trim()
        if (value.isNotEmpty()) _searchRequest.value = value
    }

    fun consumeSearch() {
        _searchRequest.value = null
    }
}
