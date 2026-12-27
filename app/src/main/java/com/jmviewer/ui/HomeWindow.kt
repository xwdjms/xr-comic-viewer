package com.jmviewer.ui

import android.os.Bundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.jmviewer.AppBus
import com.jmviewer.READER_WINDOW
import com.jmviewer.ui.screens.CommentsPanel
import com.jmviewer.ui.screens.DetailPane
import com.jmviewer.ui.screens.DiscoverPane
import com.jmviewer.ui.screens.LibraryPane
import com.jmviewer.ui.screens.RelatedPanel
import com.jmviewer.ui.screens.SearchPane
import com.jmviewer.ui.screens.SettingsPane
import com.jmviewer.vm.DetailViewModel
import com.jmviewer.vm.HomeViewModel
import com.jmviewer.vm.LibraryViewModel
import com.jmviewer.vm.SearchViewModel
import com.jmviewer.vm.SettingsViewModel
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.windows.SubwindowPlacement
import com.pico.spatial.ui.design.windows.TabBar
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import com.pico.spatial.ui.platform.containers.WindowContainerScope

/** 主页窗口：顶栏 TabBar + 内容；打开作品后变成「左相关推荐 / 中详情 / 右评论」三栏，照 BiCoBiCo。 */
@Composable
internal fun WindowContainerScope.HomeWindow() {
    PicoTheme {
        var tab by remember { mutableStateOf(AppTab.DISCOVER) }
        var openAlbum by remember { mutableStateOf<String?>(null) }
        var openChapter by remember { mutableStateOf<String?>(null) }
        // 详情页是从哪个标签进来的，返回时回到那个标签（不强行跳回「发现」）。
        var tabBeforeDetail by remember { mutableStateOf(AppTab.DISCOVER) }

        val home: HomeViewModel = viewModel()
        val search: SearchViewModel = viewModel()
        val library: LibraryViewModel = viewModel()
        val settings: SettingsViewModel = viewModel()
        val detailVm: DetailViewModel = viewModel()
        val detailState by detailVm.state.collectAsState()
        val navigator = LocalSpatialNavigator.current

        val read: (String, String, Int) -> Unit = { albumId, chapterId, page ->
            navigator.openWindowContainer(
                READER_WINDOW,
                "read-$chapterId-$page",
                Bundle().apply {
                    putString("albumId", albumId)
                    putString("chapterId", chapterId)
                    putInt("page", page)
                },
            )
        }

        val openAlbumById: (String) -> Unit = { id ->
            if (openAlbum == null) tabBeforeDetail = tab
            openAlbum = id
            openChapter = null
        }

        // 顶栏在详情页也必须可用：点任一标签 = 关掉详情回到那个标签页。
        val selectTab: (AppTab) -> Unit = { t ->
            if (openAlbum != null) {
                openAlbum = null
                openChapter = null
            }
            tab = t
        }

        // 作者 / 标签点击：切到搜索页并立即搜索（详情页里点也要关掉详情）
        LaunchedEffect(Unit) {
            AppBus.searchRequest.collect { term ->
                if (term != null) {
                    openAlbum = null
                    openChapter = null
                    tab = AppTab.SEARCH
                    search.searchKeyword(term)
                    AppBus.consumeSearch()
                }
            }
        }

        LaunchedEffect(openAlbum) {
            val id = openAlbum
            if (id != null) detailVm.load(id, openChapter)
        }

        WindowName("XR漫画阅读器", tab.label)

        Column(modifier = Modifier.fillMaxSize().windowConstraints(minWidth = 900.dp, minHeight = 600.dp)) {
            Header(tab, selectTab)
            Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                if (openAlbum != null) {
                    DetailPane(
                        state = detailState,
                        onBack = { openAlbum = null; openChapter = null; tab = tabBeforeDetail },
                        onRead = read,
                        vm = detailVm,
                    )
                } else {
                    TabContent(
                        tab = tab,
                        home = home,
                        search = search,
                        library = library,
                        settings = settings,
                        onOpen = openAlbumById,
                        onRead = read,
                        onOpenSettings = { selectTab(AppTab.SETTINGS) },
                    )
                }
            }
        }

        // 三栏：左侧【相关推荐】，右侧【评论】，中间详情。
        if (openAlbum != null) {
            SidePanel(SubwindowPlacement.Left) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Text(
                        "相关推荐",
                        color = primary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                    Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                        RelatedPanel(detailState.related) { id -> openAlbumById(id) }
                    }
                }
            }
            SidePanel(SubwindowPlacement.Right) {
                CommentsPanel(detailState, detailVm)
            }
        }
    }
}

private enum class AppTab(val label: String) {
    DISCOVER("发现"), SEARCH("搜索"), LIBRARY("书库"), SETTINGS("设置")
}

@Composable
private fun TabContent(
    tab: AppTab,
    home: HomeViewModel,
    search: SearchViewModel,
    library: LibraryViewModel,
    settings: SettingsViewModel,
    onOpen: (String) -> Unit,
    onRead: (albumId: String, chapterId: String, page: Int) -> Unit,
    onOpenSettings: () -> Unit,
) {
    when (tab) {
        AppTab.DISCOVER -> DiscoverPane(home, onOpen = onOpen, onOpenSettings = onOpenSettings)
        AppTab.SEARCH -> SearchPane(search, home, onOpen = onOpen)
        AppTab.LIBRARY -> LibraryPane(library, settings) { id, chapterId ->
            if (chapterId.isNullOrBlank()) onOpen(id) else onRead(id, chapterId, 0)
        }
        AppTab.SETTINGS -> SettingsPane(settings)
    }
}

@Composable
private fun Header(current: AppTab, select: (AppTab) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(84.dp)
            .padding(horizontal = 32.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Text(
            "XR漫画阅读器",
            color = primary,
            fontWeight = FontWeight.Bold,
            fontSize = 26.sp,
        )
        Spacer(Modifier.weight(1f))
        val surface = selectedSurface
        TabBar {
            AppTab.entries.forEach { t ->
                item(
                    selected = current == t,
                    onClick = { select(t) },
                    modifier = Modifier.navSelection(current == t, surface),
                    mainContent = {
                        Text(t.label, fontSize = 18.sp, color = primary)
                    },
                )
            }
        }
    }
}
