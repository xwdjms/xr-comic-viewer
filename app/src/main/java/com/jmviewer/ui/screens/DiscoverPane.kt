package com.jmviewer.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jmviewer.JMApp
import com.jmviewer.ui.Action
import com.jmviewer.ui.CoverCard
import com.jmviewer.ui.Notice
import com.jmviewer.ui.RefreshButton
import com.jmviewer.ui.primary
import com.jmviewer.ui.secondary
import com.jmviewer.vm.HomeViewModel
import com.pico.spatial.ui.design.Text

/** 发现页：只浏览用户自己导入的漫画源；没有配置时显示引导，不提供任何默认站点。 */
@Composable
internal fun DiscoverPane(home: HomeViewModel, onOpen: (String) -> Unit, onOpenSettings: () -> Unit) {
    val state by home.state.collectAsState()
    val sourceList by JMApp.instance.sources.sources.collectAsState()
    Column(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().height(56.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("发现", color = primary, fontSize = 22.sp)
                val activeName = sourceList.firstOrNull { it.key == state.sourceKey }?.name
                Text(
                    if (activeName != null) "· $activeName" else "· 未配置漫画源",
                    color = secondary,
                    fontSize = 15.sp,
                )
                Box(modifier = Modifier.weight(1f))
                if (state.hasSource) RefreshButton(enabled = !state.loading, onClick = { home.reload() })
            }
            if (sourceList.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("漫画源", color = secondary, fontSize = 14.sp)
                    sourceList.forEach { desc ->
                        Action(
                            label = desc.name,
                            selected = state.sourceKey == desc.key,
                            onClick = { home.selectSource(desc.key) },
                        )
                    }
                }
            }
            if (state.hasSource && state.categories.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    state.categories.forEachIndexed { index, name ->
                        Action(
                            label = name,
                            selected = state.category == index.toString(),
                            onClick = { home.selectCategory(index.toString()) },
                        )
                    }
                }
            }
        }
        if (sourceList.isEmpty()) {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("还没有添加漫画源", color = primary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text(
                    "导出一个 Venera 兼容的 .js 规则后，就能在这里浏览、搜索并加入本地收藏。",
                    color = secondary,
                    fontSize = 15.sp,
                    modifier = Modifier.padding(top = 10.dp, bottom = 18.dp),
                )
                Action(label = "去设置添加漫画源", selected = true, onClick = onOpenSettings)
            }
            return@Column
        }
        val error = state.error
        when {
            state.loading && state.items.isEmpty() -> Notice("正在载入…")
            error != null && state.items.isEmpty() -> Notice(error) { home.reload() }
            !state.loading && state.items.isEmpty() -> Notice("这个栏目暂时没有内容，可以到「搜索」里查找作品")
            else -> LazyVerticalGrid(
                columns = GridCells.Adaptive(160.dp),
                modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(top = 8.dp, bottom = 36.dp),
            ) {
                items(state.items, key = { it.sourceKey + ":" + it.id }) { item ->
                    CoverCard(item = item, onClick = { onOpen(item.id) })
                }
                if (state.canLoadMore) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Action(label = if (state.loadingMore) "加载中…" else "加载更多", enabled = !state.loadingMore, onClick = { home.loadMore() })
                        }
                    }
                }
            }
        }
    }
}
