package com.jmviewer

import androidx.compose.ui.unit.dp
import com.jmviewer.content.ReaderWindow
import com.jmviewer.content.SplatWindow
import com.jmviewer.platform.ReaderActivity
import com.jmviewer.platform.SplatActivity
import com.jmviewer.ui.HomeWindow
import com.pico.spatial.ui.foundation.dsl.DefaultWindowContainer
import com.pico.spatial.ui.foundation.dsl.Form
import com.pico.spatial.ui.foundation.dsl.SpatialAppScope
import com.pico.spatial.ui.foundation.dsl.WindowContainer
import com.pico.spatial.ui.foundation.dsl.WindowContainerSize
import com.pico.spatial.ui.platform.resize.ContainerResizeRestriction
import com.pico.spatial.ui.platform.resize.ContainerResizeType

const val READER_WINDOW = "Reader"
const val HOME_WINDOW = "Home"
const val SPLAT_WINDOW = "Splat"

/**
 * PICO Spatial 空间应用入口。
 * 主窗口像 BiCoBiCo 一样是一个大窗口：点进漫画后呈现「左：列表 / 中：详情 / 右：相关+评论」三栏；
 * 阅读器是单独的 Planar 窗口，按漫画页比例自适应大小（单页 = 页宽，双页 = 页宽 × 2）。
 */
fun mainApp(scope: SpatialAppScope) = with(scope) {
    DefaultWindowContainer {
        HomeWindow()
    }
    WindowContainer(
        id = READER_WINDOW,
        form = Form.Planar,
        targetActivity = ReaderActivity::class.java,
        resizeType = ContainerResizeType.ContentSize,
        defaultResizeRestriction = ContainerResizeRestriction.UniformResizable,
        defaultSize = WindowContainerSize(width = 900.dp, height = 1120.dp),
        enableMaterialBackground = false,
    ) {
        ReaderWindow()
    }
    // 3DGS 专用独立窗口：每个实例有自己的 PLY，与阅读页不在同一个 SpatialView 中。
    WindowContainer(
        id = SPLAT_WINDOW,
        form = Form.Planar,
        targetActivity = SplatActivity::class.java,
        resizeType = ContainerResizeType.ContentSize,
        defaultResizeRestriction = ContainerResizeRestriction.UniformResizable,
        defaultSize = WindowContainerSize(width = 880.dp, height = 860.dp),
        enableMaterialBackground = true,
    ) {
        SplatWindow()
    }
}
