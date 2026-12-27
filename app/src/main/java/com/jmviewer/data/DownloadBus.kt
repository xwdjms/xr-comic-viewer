package com.jmviewer.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 下载进度广播：下载服务把每个章节的实时进度写进来，界面订阅后就能
 * 立刻看到「已加入下载 / 3/40 / 完成」这类反馈，而不是等它默默进书库。
 */
object DownloadBus {

    private val _tasks = MutableStateFlow<Map<String, DownloadEntry>>(emptyMap())
    val tasks: StateFlow<Map<String, DownloadEntry>> = _tasks.asStateFlow()

    fun publish(entry: DownloadEntry) {
        _tasks.value = _tasks.value.toMutableMap().apply { put(entry.chapterId, entry) }
    }

    fun task(chapterId: String): DownloadEntry? = _tasks.value[chapterId]

    fun clear(chapterId: String) {
        _tasks.value = _tasks.value.toMutableMap().apply { remove(chapterId) }
    }
}
