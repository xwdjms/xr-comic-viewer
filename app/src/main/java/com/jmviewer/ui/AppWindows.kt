package com.jmviewer.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.windows.Subwindow
import com.pico.spatial.ui.design.windows.SubwindowPlacement
import com.pico.spatial.ui.foundation.geometry.NormalizedPoint3D
import com.pico.spatial.ui.foundation.geometry.Rotation3D
import com.pico.spatial.ui.foundation.geometry.RotationAxis3D

/** 两侧栏绕内侧转轴向中间收拢 30°，从主窗口看过去更朝向视线中心。 */
private const val DEFAULT_PANEL_TILT = 30f

/** 侧边面板向内的倾角：绕内缘竖轴旋转，左右两块面板的正面都朝主窗口内侧偏。 */
private fun panelRotation(side: SubwindowPlacement, angle: Float): Rotation3D {
    val left = side == SubwindowPlacement.Left
    return Rotation3D(
        angle,
        if (left) RotationAxis3D.Y else -RotationAxis3D.Y,
        if (left) NormalizedPoint3D.Right else NormalizedPoint3D.Left,
    )
}

/**
 * 左右侧栏：贴在主窗口两侧（SDK Subwindow），宽度固定 360dp、高度跟随主窗口。
 * 左栏放列表/结果，右栏放相关推荐或评论。
 */
@Composable
internal fun SidePanel(
    side: SubwindowPlacement,
    content: @Composable BoxScope.() -> Unit,
) {
    val angle by animateFloatAsState(DEFAULT_PANEL_TILT, tween(180))
    Subwindow(
        placement = side,
        rotation3D = panelRotation(side, angle),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(28.dp))
                .background(Color.Black.copy(alpha = .28f))
                .padding(horizontal = 16.dp, vertical = 12.dp),
            content = content,
        )
    }
}
