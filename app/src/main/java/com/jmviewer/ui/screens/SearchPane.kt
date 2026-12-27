package com.jmviewer.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jmviewer.JMApp
import com.jmviewer.ui.Action
import com.jmviewer.ui.CoverCard
import com.jmviewer.ui.Notice
import com.jmviewer.ui.primary
import com.jmviewer.ui.secondary
import com.jmviewer.vm.HomeViewModel
import com.jmviewer.vm.SearchViewModel
import com.pico.spatial.ui.design.SearchField
import com.pico.spatial.ui.design.Text

@Composable
internal fun SearchPane(search: SearchViewModel, @Suppress("UNUSED_PARAMETER") home: HomeViewModel, onOpen: (String) -> Unit) {
    val state by search.state.collectAsState()
    val sourceList by JMApp.instance.sources.sources.collectAsState()
    var query by remember { mutableStateOf(state.query) }
    // 从详情页点作者/标签跳过来时，状态里的 query 会变，输入框要跟着同步
    androidx.compose.runtime.LaunchedEffect(state.query) {
        if (state.query != query) query = state.query
    }
    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().height(64.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("搜索", color = primary, fontSize = 22.sp)
            SearchField(
                value = query,
                onValueChange = {
                    query = it
                    search.updateQuery(it)
                },
                onSearch = { search.searchKeyword(it) },
                modifier = Modifier.weight(1f),
                placeholder = { Text("漫画名 / 作者 / 标签") },
            )
            Box(Modifier.height(40.dp)) {
                Action(label = "取消", enabled = state.submitted.isNotEmpty() || query.isNotEmpty(), onClick = {
                    query = ""
                    search.clear()
                })
            }
        }
        if (sourceList.isEmpty()) {
            Notice("还没有配置漫画源，请先到「设置 → 漫画源」导入规则")
            return@Column
        }
        if (state.history.isNotEmpty() && state.submitted.isEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("最近搜索", color = secondary, fontSize = 15.sp)
                state.history.take(10).forEach { h ->
                    Action(label = h, onClick = { query = h; search.searchKeyword(h) })
                }
                Action(label = "清空", onClick = { search.clearHistory() })
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("搜索源", color = secondary, fontSize = 14.sp)
            sourceList.forEach { desc ->
                Action(
                    label = desc.name,
                    selected = state.sourceKey == desc.key,
                    onClick = {
                        search.clear()
                        home.selectSource(desc.key)
                    },
                )
            }
        }
        val error = state.error
        when {
            state.loading && state.items.isEmpty() -> Notice("正在搜索…")
            error != null && state.items.isEmpty() -> Notice(error) { search.submit() }
            state.submitted.isEmpty() && state.suggestions.isEmpty() -> Notice("输入关键词开始搜索")
            !state.loading && state.items.isEmpty() && state.submitted.isNotEmpty() -> Notice("没有找到「${state.submitted}」")
            else -> LazyVerticalGrid(
                columns = GridCells.Adaptive(160.dp),
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(top = 8.dp, bottom = 36.dp),
            ) {
                items(state.items, key = { it.sourceKey + ":" + it.id }) { item ->
                    CoverCard(item = item, onClick = { onOpen(item.id) })
                }
                if (state.canLoadMore) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                            Action(label = if (state.loadingMore) "加载中…" else "加载更多", enabled = !state.loadingMore, onClick = { search.loadMore() })
                        }
                    }
                }
            }
        }
    }
}
