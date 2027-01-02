package com.jmviewer.content

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.jmviewer.SPLAT_WINDOW
import com.jmviewer.panel.PanelSession
import com.jmviewer.stereo.StereoOptions
import com.jmviewer.ui.Action
import com.jmviewer.ui.FeedbackPanel
import com.jmviewer.ui.WindowName
import com.jmviewer.ui.primary
import com.jmviewer.ui.secondary
import com.jmviewer.vm.ReaderState
import com.jmviewer.vm.ReaderViewModel
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Slider
import com.pico.spatial.ui.design.SliderDefaults
import com.pico.spatial.ui.design.Switch
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.gesture.TargetEntity
import com.pico.spatial.ui.foundation.gesture.detectSpatialTransformGesture
import com.pico.spatial.ui.foundation.layout.DepthAlignment
import com.pico.spatial.ui.foundation.layout.alignDepth
import com.pico.spatial.ui.foundation.layout.depth
import com.pico.spatial.ui.foundation.material.backgroundMaterial
import com.pico.spatial.ui.platform.LengthUnit
import com.pico.spatial.ui.platform.LocalPhysicalLengthConverter
import com.pico.spatial.ui.platform.Material
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import com.pico.spatial.ui.platform.containers.WindowContainerScope
import com.pico.spatial.ui.platform.resize.SpatialContainerUtils
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 独立阅读窗口：漫画页作为 SIDE_BY_SIDE 立体面板。
 *
 * - 翻页模式（默认）：一屏一跨页，窗口宽度随页宽自适应（双页 = 单页宽 × 2），点击画面左/右半边翻页。
 * - 滚动模式（条漫）：整章拼成一条长卷，**捏住画面上下拖 = 连续滚动**（带惯性），不再点击翻页；
 *   画面区只上传当前可见那一段（原始分辨率），没下载完的页先画懒加载占位符，后台补齐后原地替换。
 * - 状态条在画面上方、控制区在画面下方，两块都不与漫画画面重叠。
 * - 控制区两行紧凑排布：第一行按钮 + 开关，第二行进度/景深两条滑块。
 * - 实时 3D 默认关闭（进入先看平面页，点开关后才算深度）；景深 = 立体强度。
 * - 分镜模式：按格子自动切分镜，单击分镜生成 3DGS；生成后拖拽旋转 / 捏合缩放（照 spatial-snap）。
 */
@Composable
internal fun WindowContainerScope.ReaderWindow() {
    PicoTheme {
        val vm: ReaderViewModel = viewModel()
        val state by vm.state.collectAsState()
        val args = bundle ?: android.os.Bundle.EMPTY
        val albumId = args.getString("albumId").orEmpty()
        val chapterId = args.getString("chapterId").orEmpty()
        val startPage = args.getInt("page", 0)
        LaunchedEffect(albumId, chapterId) {
            if (albumId.isNotBlank() && chapterId.isNotBlank()) {
                vm.load(albumId, chapterId, startPage)
            }
        }
        ReaderBody(vm, state)
    }
}

private const val TOOLBAR_DP = 150f
private const val PICTURE_HEIGHT_DP = 920f
private const val STATUS_BAR_DP = 64f

@Composable
private fun ReaderBody(vm: ReaderViewModel, state: ReaderState) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val session = remember { ComicSession(context) }
    val panels = remember { PanelSession(context) }
    val scope = rememberCoroutineScope()
    DisposableEffect(session) { onDispose { session.close() } }
    DisposableEffect(panels) { onDispose { panels.close() } }

    WindowName("阅读", if (state.albumName.isNotBlank()) "${state.albumName} · ${state.chapterName}" else "")

    var strength by remember { mutableFloatStateOf(StereoOptions.DEFAULT_STRENGTH) }
    var doublePage by remember { mutableStateOf(false) }
    var scroll by remember { mutableStateOf(false) }
    var live3d by remember { mutableStateOf(false) }
    var aiFill by remember { mutableStateOf(false) }
    var panelMode by remember { mutableStateOf(false) }
    var showFeedback by remember { mutableStateOf(false) }
    var lastRequestedSize by remember { mutableStateOf("") }
    var flingJob by remember { mutableStateOf<Job?>(null) }

    val spread = if (doublePage && !scroll) 2 else 1
    val navigator = LocalSpatialNavigator.current

    // 反向立体、亮度调节已移除：始终按正常左右眼次序输出，只保留景深。
    fun push() = session.updateOptions(StereoOptions(strength = strength, reverse = false))

    // 分镜生成完成后，把 PLY 交给独立的 Splat 窗口。该窗口只有高斯点云，
    // 没有漫画平面、深度网格或 HD 投影叠层，所以不会被阅读页挡住。
    DisposableEffect(panels, navigator) {
        panels.onSplatGenerated = { payload ->
            runCatching {
                val args = android.os.Bundle().apply {
                    putString(EXTRA_SPLAT_PATH, payload.file.absolutePath)
                    putInt(EXTRA_SPLAT_PANEL_INDEX, payload.panelIndex)
                    putFloat(EXTRA_SPLAT_Z_NEAR, payload.bounds.zNear)
                    putFloat(EXTRA_SPLAT_CENTER_X, payload.bounds.frontCx)
                    putFloat(EXTRA_SPLAT_CENTER_Y, payload.bounds.frontCy)
                    putFloat(EXTRA_SPLAT_WIDTH, payload.bounds.frontW)
                    putFloat(EXTRA_SPLAT_HEIGHT, payload.bounds.frontH)
                    putInt(EXTRA_SPLAT_VERTICES, payload.bounds.vertexCount)
                    putFloat(EXTRA_SPLAT_Z_FAR, payload.bounds.zFar)
                    putFloat(EXTRA_SPLAT_RADIUS, payload.bounds.radius)
                    putFloat(EXTRA_SPLAT_HALF_X, payload.bounds.halfX)
                    putFloat(EXTRA_SPLAT_HALF_Y, payload.bounds.halfY)
                    putFloat(EXTRA_SPLAT_HALF_Z, payload.bounds.halfZ)
                }
                navigator.openWindowContainer(SPLAT_WINDOW, "splat-${payload.panelIndex}-${System.nanoTime()}", args)
                true
            }.getOrElse { err ->
                android.util.Log.w("ReaderWindow", "open splat window failed", err)
                false
            }
        }
        onDispose { panels.onSplatGenerated = null }
    }

    // Launch spread starts at an aligned page boundary, same rule as the session.
    val alignedPage = if (state.total <= 0) 0 else (state.currentPage / spread) * spread

    LaunchedEffect(state.pages, alignedPage, state.chapterId, state.scrambleId, spread) {
        session.display(state.chapterId, state.scrambleId, state.pages, alignedPage, true, spread)
    }
    // 双页/单页切换、换章后把 currentPage 对齐回页边界，进度条和页码保持一致。
    LaunchedEffect(spread, state.chapterId, state.total) {
        if (state.total > 0 && !scroll) {
            val target = (state.currentPage / spread) * spread
            if (target != state.currentPage) vm.setPage(target)
        }
    }

    // 滚动模式：视口停在第几页就记成第几页的进度（换章/退出后从这页继续）。
    LaunchedEffect(scroll, session.scrollPage, state.total) {
        if (scroll && state.total > 0 && session.scrollPage != state.currentPage) {
            vm.setPage(session.scrollPage)
        }
    }

    // Window width follows the page aspect: single page = page width, double page = 2× width.
    // 滚动模式也保持页面宽高比（只是纵向连续滚动），不再切成固定宽屏窗口。
    val pageAspect = session.singleAspect
    LaunchedEffect(pageAspect, spread, scroll, state.chapterId) {
        if (pageAspect <= .05f) return@LaunchedEffect
        // Snap to 0.01 so sub-pixel jitter from decoding never re-triggers a resize.
        val snapped = (pageAspect * spread * 100).roundToInt() / 100f
        val key = snapped.toString()
        if (key == lastRequestedSize) return@LaunchedEffect
        lastRequestedSize = key
        val pictureHeight = PICTURE_HEIGHT_DP
        // Tall webtoon strips are not squeezed horizontally: width follows the real page aspect,
        // clamped to a readable range (very tall strips still fit by height). The lower bound keeps
        // the control row (buttons + switches + three sliders) fully visible.
        val width = (pictureHeight * snapped).coerceIn(760f, 1900f)
        val height = pictureHeight + TOOLBAR_DP + STATUS_BAR_DP
        with(density) {
            SpatialContainerUtils.resizeCurrentWindowContainer(
                context, width.dp.roundToPx(), height.dp.roundToPx(),
            )
        }
    }

    LaunchedEffect(scroll) {
        flingJob?.cancel()
        session.applyScrollMode(scroll)
        panelMode = false
        panels.toggle(false, "", null)
    }

    // 分镜帧同步：画面/深度更新（翻页、实时立体完成、尺寸变化）时把当前位图交给分镜会话。
    LaunchedEffect(session.frameSeq, panelMode, scroll) {
        if (!panelMode) { panels.onPage("", null, false); return@LaunchedEffect }
        if (scroll) return@LaunchedEffect
        val (key, bmp, _) = session.panelPage()
        panels.onPage(key, bmp, true)
    }

    fun next() {
        val target = alignedPage + spread
        if (target < state.total) vm.setPage(target) else if (state.hasNextChapter) vm.nextChapter()
    }

    fun prev() {
        val target = alignedPage - spread
        if (target >= 0) vm.setPage(target) else if (state.hasPrevChapter) vm.prevChapter()
    }

    /** 滚动模式：滚一屏（约 90%，留一点重叠）；滚到头就接下一章/上一章。 */
    fun scrollStep(down: Boolean) {
        val moved = session.scrollByScreens(if (down) .9f else -.9f)
        if (moved != 0f) return
        if (down) { if (state.hasNextChapter) vm.nextChapter() } else if (state.hasPrevChapter) vm.prevChapter()
    }

    fun step(down: Boolean) = if (scroll) scrollStep(down) else if (down) next() else prev()

    fun jump(page: Int) {
        if (state.total <= 0) return
        if (scroll) {
            flingJob?.cancel()
            session.scrollToPage(page)
            return
        }
        val target = (page.coerceIn(0, state.total - 1) / spread) * spread
        vm.jumpTo(target)
    }

    Box(modifier = Modifier.fillMaxSize()) {
      Column(modifier = Modifier.fillMaxSize()) {
        // 状态/进度独立占顶部一行，不压在 3D 画面上：避开与平面网格的排序竞争，也不挡漫画。
        Box(
            modifier = Modifier.fillMaxWidth().height(STATUS_BAR_DP.dp),
            contentAlignment = Alignment.Center,
        ) {
            ReaderStatusBadge(panels, state, scroll, session, Modifier.align(Alignment.Center))
            Action(
                label = "反馈",
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 12.dp),
                onClick = { showFeedback = true },
            )
        }

        // ---------- 画面区：翻页模式点左/右半边翻页；滚动模式捏住上下拖 ----------
        Box(modifier = Modifier.fillMaxWidth().weight(1f).alignDepth(DepthAlignment.DepthBack)) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val converter = LocalPhysicalLengthConverter.current
                val widthMeters = converter.dpToLength(maxWidth, LengthUnit.Meters)
                val heightMeters = converter.dpToLength(maxHeight, LengthUnit.Meters)
                val boxWidthPx = with(density) { maxWidth.roundToPx() }.coerceAtLeast(1)
                val boxHeightPx = with(density) { maxHeight.roundToPx() }.coerceAtLeast(1)
                SpatialView(
                    // 与 2D SpatialUI 共用窗口背面：漫画不再物理性地浮在控件之前。
                    modifier = Modifier.fillMaxSize().depth(0.dp),
                    initial = { content, _ ->
                        session.attach(widthMeters, heightMeters)
                        content.addEntity(session.panel)
                    },
                )
                LaunchedEffect(widthMeters, heightMeters) {
                    session.resize(widthMeters, heightMeters)
                }

                // 分镜框叠加层：按画面实际显示区域（等比居中）画每个分镜的边框。
                if (panelMode && !scroll) {
                    val list = panels.panels
                    val picAspect = session.contentAspect
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        if (list.isEmpty() || picAspect <= 0f) return@Canvas
                        val boxAspect = size.width / size.height.coerceAtLeast(1f)
                        val pw: Float
                        val ph: Float
                        if (boxAspect > picAspect) { ph = size.height; pw = size.height * picAspect }
                        else { pw = size.width; ph = size.width / picAspect }
                        val ox = (size.width - pw) * 0.5f
                        val oy = (size.height - ph) * 0.5f
                        for ((i, p) in list.withIndex()) {
                            val left = ox + p.left * pw
                            val top = oy + p.top * ph
                            val w = p.width * pw
                            val h = p.height * ph
                            val active = i == panels.selected
                            val boxSize = androidx.compose.ui.geometry.Size(w, h)
                            if (active) {
                                // 选中格：亮粉填充 + 深色底描边，压在亮/暗画面上都清晰可辨。
                                drawRect(color = Color(0x55FF2D7A), topLeft = Offset(left, top), size = boxSize)
                            }
                            drawRect(
                                color = Color(0xE6000000),
                                topLeft = Offset(left, top),
                                size = boxSize,
                                style = androidx.compose.ui.graphics.drawscope.Stroke(width = if (active) 11f else 8f),
                            )
                            drawRect(
                                color = if (active) Color(0xFFFF2D7A) else Color(0xFFFFD60A),
                                topLeft = Offset(left, top),
                                size = boxSize,
                                style = androidx.compose.ui.graphics.drawscope.Stroke(width = if (active) 7f else 4f),
                            )
                        }
                    }
                }

                if (scroll) {
                    // 捏住画面往下滑 = 看后面的内容（连续滚动 + 惯性）。点击不再翻页。
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(boxWidthPx, state.hasNextChapter, state.hasPrevChapter) {
                                var moved = 0f
                                var startedAt = 0L
                                var chapterAsked = false
                                detectVerticalDragGestures(
                                    onDragStart = {
                                        flingJob?.cancel()
                                        flingJob = null
                                        moved = 0f
                                        chapterAsked = false
                                        startedAt = System.nanoTime()
                                    },
                                    onDragEnd = {
                                        val seconds = ((System.nanoTime() - startedAt) / 1e9f).coerceAtLeast(.001f)
                                        // 手指往上甩 = 内容继续往上走 = 继续往下看
                                        val velocity = -moved / seconds
                                        if (abs(velocity) > 120f) {
                                            var v = velocity
                                            flingJob = scope.launch {
                                                while (!session.closed && abs(v) > 40f) {
                                                    val step = v * .016f
                                                    val done = session.scrollByWidthFraction(step / boxWidthPx)
                                                    if (done == 0f) break
                                                    v *= .93f
                                                    delay(16)
                                                }
                                            }
                                        }
                                    },
                                    onDragCancel = { flingJob?.cancel(); flingJob = null },
                                    onVerticalDrag = { change, dragAmount ->
                                        change.consume()
                                        // 手指下移 → 画面跟着下移 → 看到更靠前的内容
                                        val done = session.scrollByWidthFraction(-dragAmount / boxWidthPx)
                                        moved += dragAmount
                                        if (done == 0f && !chapterAsked) {
                                            // 已经拖到长卷尽头：继续往同一方向拖 = 换章
                                            chapterAsked = true
                                            if (dragAmount < 0f) {
                                                if (state.hasNextChapter) vm.nextChapter()
                                            } else if (state.hasPrevChapter) vm.prevChapter()
                                        } else if (done != 0f) {
                                            chapterAsked = false
                                        }
                                    },
                                )
                            },
                    )
                } else if (panelMode) {
                    // 3DGS 已独立成窗；阅读页只保留分镜选择框。
                    // 这一层必须接管点击，否则事件被下面的 SpatialView/Canvas 吃掉，点格子没有反应。
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(panels, boxWidthPx, boxHeightPx) {
                                detectTapGestures { offset ->
                                    panels.tapAt(
                                        offset.x,
                                        offset.y,
                                        boxWidthPx.toFloat(),
                                        boxHeightPx.toFloat(),
                                    )
                                }
                            },
                    )
                } else {
                    Row(modifier = Modifier.fillMaxSize()) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxSize()
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = { prev() },
                                ),
                        )
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxSize()
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = { next() },
                                ),
                        )
                    }
                }
            }
        }

        // ---------- 控制区：独立在画面下方，不覆盖画面 ----------
        // 窗口本身不开材质背景（enableMaterialBackground = false）以保证画面区通透，
        // 所以控制区自己铺一层磨砂玻璃材质；文字沿用主题的深色 label，压在亮色磨砂上才看得清。
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .clip(RoundedCornerShape(20.dp))
                .backgroundMaterial(style = Material.Thick)
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(Color(0x22000000)),
            )
            // 当前显示的页（滚动模式取视口页顶，翻页模式取跨页起点）。
            val shownPage = if (scroll) session.scrollPage else alignedPage
            val endPage = (alignedPage + spread).coerceAtMost(state.total).coerceAtLeast(1)
            val pageText = if (!scroll && spread > 1 && state.total > 0) "${alignedPage + 1}-$endPage/${state.total}"
            else "${shownPage + 1}/${state.total.coerceAtLeast(1)}"
            // 第一行：翻页 + 模式 + 开关。全部用 weight/自动宽度，窗口变窄也不会被挤出。
            Row(
                modifier = Modifier.fillMaxWidth().height(44.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Action(label = "返回", onClick = { navigator.closeWindowContainer() })
                Action(
                    label = if (scroll) "上一屏" else "上一页",
                    enabled = if (scroll) session.scrollRange > 0f || state.hasPrevChapter
                    else alignedPage > 0 || state.hasPrevChapter,
                    onClick = { step(false) },
                )
                Text(
                    text = pageText,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Medium,
                    color = primary,
                    maxLines = 1,
                )
                Action(
                    label = if (scroll) "下一屏" else "下一页",
                    enabled = if (scroll) !session.atStripEnd || state.hasNextChapter
                    else alignedPage + spread < state.total || state.hasNextChapter,
                    onClick = { step(true) },
                )
                Action(
                    label = if (doublePage && !scroll) "双页" else "单页",
                    selected = doublePage && !scroll,
                    onClick = { scroll = false; doublePage = !doublePage },
                )
                Action(
                    label = "滚动",
                    selected = scroll,
                    onClick = { if (!scroll) doublePage = false; scroll = !scroll },
                )
                Action(
                    label = "分镜",
                    selected = panelMode,
                    enabled = !scroll,
                    onClick = {
                        panelMode = !panelMode
                        if (panelMode) {
                            val (key, bmp, _) = session.panelPage()
                            panels.toggle(true, key, bmp)
                        } else {
                            panels.toggle(false, "", null)
                        }
                    },
                )
                Spacer(Modifier.weight(1f))
                Text("实时3D", fontSize = 16.sp, color = secondary, maxLines = 1)
                Switch(
                    checked = live3d,
                    onCheckedChange = {
                        live3d = it
                        session.useLiveEstimate(it)
                    },
                )
                Text("AI补洞", fontSize = 16.sp, color = secondary, maxLines = 1)
                Switch(
                    checked = aiFill,
                    onCheckedChange = {
                        aiFill = it
                        // AI 补洞要喂真实深度，没开实时 3D 时顺手打开。
                        if (it && !live3d) {
                            live3d = true
                            session.useLiveEstimate(true)
                        }
                        session.setAiFill(it)
                    },
                )
            }

            // 两行控制之间留出明确间隔，避免点景深时误触上排模式按钮。
            Spacer(Modifier.height(14.dp))

            // 第二行：进度 + 景深，两条滑块按权重平分剩余宽度；亮度调节已移除。
            Row(
                modifier = Modifier.fillMaxWidth().height(36.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("进度", fontSize = 15.sp, color = secondary)
                var dragValue by remember { mutableFloatStateOf(shownPage.toFloat()) }
                LaunchedEffect(shownPage) { dragValue = shownPage.toFloat() }
                Slider(
                    modifier = Modifier.weight(1f),
                    value = dragValue,
                    valueRange = 0f..(state.total - 1).coerceAtLeast(1).toFloat(),
                    sliderSpec = SliderDefaults.Small,
                    enabled = state.total > 1,
                    onValueChange = { dragValue = it },
                    onValueChangeFinished = { jump(dragValue.roundToInt()) },
                )
                Text("景深", fontSize = 15.sp, color = secondary)
                Slider(
                    modifier = Modifier.weight(1f),
                    value = strength,
                    valueRange = 0f..1f,
                    sliderSpec = SliderDefaults.Small,
                    onValueChange = { strength = it; push() },
                    onValueChangeFinished = {},
                )
                Text("${(strength * 100).roundToInt()}", fontSize = 13.sp, color = secondary)
            }
        }
      }
      if (showFeedback) {
          val feedbackContext = buildString {
              append("阅读器")
              if (state.albumName.isNotBlank()) append(" · ${state.albumName}")
              if (state.chapterName.isNotBlank()) append(" · ${state.chapterName}")
              val currentPage = if (scroll) session.scrollPage else alignedPage
              append(" · 第 ${currentPage + 1}/${state.total.coerceAtLeast(1)} 页")
              append(if (scroll) " · 滚动模式" else if (doublePage) " · 双页模式" else " · 单页模式")
              if (live3d) append(" · 实时3D")
              if (panelMode) append(" · 分镜模式")
          }
          Box(
              modifier = Modifier
                  .fillMaxSize()
                  .background(Color.Black.copy(alpha = .52f))
                  .clickable(
                      interactionSource = remember { MutableInteractionSource() },
                      indication = null,
                      onClick = {},
                  ),
              contentAlignment = Alignment.Center,
          ) {
              FeedbackPanel(
                  contextHint = feedbackContext,
                  onClose = { showFeedback = false },
                  modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
              )
          }
      }
    }
}

/** 只在这里订阅分镜/点云进度，进度高频变化时不会重组漫画区和其他按钮。 */
@Composable
private fun ReaderStatusBadge(
    panels: PanelSession,
    state: ReaderState,
    scroll: Boolean,
    session: ComicSession,
    modifier: Modifier = Modifier,
) {
    val badgeText = when {
        panels.splatBusy -> panels.status.ifBlank { "正在生成 3DGS…" }
        panels.splitBusy -> panels.status.ifBlank { "正在切分分镜…" }
        state.loading -> "正在加载章节…"
        state.error != null -> "加载失败：${state.error}"
        scroll -> {
            val base = "第 ${session.scrollPage + 1}/${state.total.coerceAtLeast(1)} 页 · 滚动"
            if (session.stripBusy) "$base · 加载中…" else base
        }
        panels.status.isNotBlank() && (panels.splitting || panels.selected >= 0) -> panels.status
        else -> if (!scroll && session.aiFill && session.aiState.isNotBlank())
            "${session.status} · ${session.aiState}" else session.status
    }
    val badgeBusy = panels.splatBusy || panels.splitBusy || state.loading ||
        if (scroll) session.stripBusy else session.busy
    StatusBadge(
        text = badgeText,
        busy = badgeBusy,
        progress = when {
            panels.splatBusy -> panels.splatProgress
            panels.splitBusy -> panels.splitProgress
            else -> null
        },
        modifier = modifier,
    )
}

@Composable
private fun StatusBadge(text: String, busy: Boolean, progress: Float? = null, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(16.dp)
    val accent = if (busy) Color(0xFFFF4D8D) else Color(0xFFFFD54F)
    val progressValue = progress?.coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .width(520.dp)
            .clip(shape)
            // 完全不透明的深色底，避免半透明 UI 在空间合成中逐帧变化而闪烁。
            .background(Color(0xFF181524))
            .border(2.dp, accent, shape)
            .padding(horizontal = 18.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (busy) {
                    val spin by rememberInfiniteTransition(label = "status-spin").animateFloat(
                        initialValue = 0f,
                        targetValue = 360f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(850, easing = LinearEasing),
                            repeatMode = RepeatMode.Restart,
                        ),
                        label = "status-spin-angle",
                    )
                    Canvas(Modifier.size(22.dp)) {
                        drawArc(
                            color = Color.White,
                            startAngle = spin,
                            sweepAngle = 285f,
                            useCenter = false,
                            style = androidx.compose.ui.graphics.drawscope.Stroke(
                                width = 3.dp.toPx(),
                                cap = StrokeCap.Round,
                            ),
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                }
                Text(
                    text = text,
                    modifier = Modifier.weight(1f),
                    color = Color.White,
                    fontSize = 16.sp,
                    lineHeight = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (progressValue != null) {
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "${(progressValue * 100).toInt()}%",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
            if (progressValue != null) {
                Spacer(Modifier.height(5.dp))
                // 线性进度条：3DGS 生成各阶段（裁剪 / 深度 / 高斯 / 加载）对应的完成比例。
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(Color(0xFF3A3548)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(progressValue.coerceAtLeast(0.02f))
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(accent),
                    )
                }
            }
        }
    }
}
