package com.jmviewer.content

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.jmviewer.JMApp
import com.jmviewer.image.ImageUnscrambler
import com.jmviewer.stereo.ComicPage
import com.jmviewer.stereo.ComicPagePixels
import com.jmviewer.stereo.ComicStereoRenderer
import com.jmviewer.stereo.Iw3Stereo
import com.jmviewer.stereo.StereoOptions
import com.jmviewer.stereo.ZipDepth
import com.jmviewer.vm.ReaderViewModel
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.SortAsUIElementComponent
import com.pico.spatial.core.ecs.VideoComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MaterialCullingMode
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.SurfaceRenderTexture
import com.pico.spatial.core.ecs.resource.VideoMaterial
import com.pico.spatial.core.ecs.video.VideoDimensionMode
import com.pico.spatial.core.math.Color4
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Owns one comic page panel: a SIDE_BY_SIDE video surface fed by [ComicStereoRenderer].
 *
 * 两种显示模式：
 * - 翻页模式（默认）：一屏一跨页，窗口宽度跟着页宽走。
 * - 滚动模式（条漫）：整章所有页纵向拼成一条长卷，捏住画面上下拖就是连续滚动；只把当前可见的
 *   那一段按原始分辨率裁出来上传，所以长卷也是清晰的。没下载到的页先画**懒加载占位符**
 *   （灰底 + 页码 + 「加载中…」），后台线程补上后原地替换，不打断滚动。
 */
internal class ComicSession(context: Context) {

    private val context = context.applicationContext
    private val jmApp get() = JMApp.instance
    private val decodePool = Executors.newFixedThreadPool(2)
    private val depthPool = Executors.newSingleThreadExecutor()
    private val prefetchPool = Executors.newFixedThreadPool(2)
    /** 滚动模式裁段上传专用（单线程，滚动时只保留最后一次请求）。 */
    private val bandPool = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val zipLock = Any()
    private val engineName: String =
        if (com.jmviewer.stereo.TranslationGuard.translated) "启发式深度" else "ZipDepth"
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    val panel = Entity()

    private var mesh: MeshResource? = null
    private var target: SurfaceRenderTexture? = null
    private var surface: Surface? = null
    private var renderer: ComicStereoRenderer? = null
    private var zip: ZipDepth? = null

    // ---- AI 补洞：IW3 前向熔接 + LightInpaint（ONNX / ORT CPU）----
    private val aiPool = Executors.newSingleThreadExecutor { r -> Thread(r, "comic-iw3").apply { isDaemon = true } }
    @Volatile private var aiWorker: Iw3Stereo? = null
    private var aiToken = 0
    /** AI 补洞开关（界面的 Switch 读写）：用 IW3 前向熔接替代 GPU 逆向光栅，遮挡洞交给 AI 填补。仅整页/双页模式。 */
    private var aiFillState by mutableStateOf(false)
    val aiFill: Boolean get() = aiFillState
    /** 补洞状态文本，界面可显示在开关旁。 */
    var aiState by mutableStateOf("")
        private set

    /** 界面层读它来停掉惯性滚动协程。 */
    @Volatile var closed = false
        private set
    private var token = 0

    var status by mutableStateOf("准备中…")
        private set
    var busy by mutableStateOf(false)
        private set
    var page by mutableIntStateOf(0)
        private set
    var liveEstimate by mutableStateOf(false)
        private set
    var liveEstimateAvailable by mutableStateOf(true)
        private set
    var depthFromModel by mutableStateOf(false)
        private set
    /** Width / height of the current spread (double page ≈ 2× single page). */
    var contentAspect by mutableFloatStateOf(0f)
        private set
    /** Width / height of a single page in the current spread (window sizing uses this × spread). */
    var singleAspect by mutableFloatStateOf(0f)
        private set

    var options by mutableStateOf(StereoOptions())
        private set

    /** 画面/深度更新后回调（主线程），分镜 3DGS 会话用它同步当前页位图与深度。 */
    var frameListener: (() -> Unit)? = null

    var frameSeq by mutableIntStateOf(0)
        private set

    private fun notifyFrame() {
        frameSeq++
        runCatching { frameListener?.invoke() }
    }

    // -------------------------------------------------------------- 滚动模式状态

    /** 滚动模式：整章纵向长卷，窗口不随页宽变化。 */
    var scrollMode by mutableStateOf(false)
        private set

    /** 滚动模式：视口顶部在长卷里的位置（虚拟像素，长卷宽度恒为 [STRIP_W]）。 */
    private var scrollY by mutableFloatStateOf(0f)

    /** 滚动模式：可滚动的总距离（虚拟像素）。 */
    var scrollRange by mutableFloatStateOf(0f)
        private set

    /** 滚动模式：视口顶部落在第几页（0 起）。 */
    var scrollPage by mutableIntStateOf(0)
        private set

    /** 滚动模式：可见范围内还有页没下载完（正在显示占位符）。 */
    var stripBusy by mutableStateOf(false)
        private set

    /** 滚动模式：整条长卷的页数 / 每页高度（虚拟像素）/ 是否已量过真实尺寸 / 前缀和。 */
    private var stripN = 0
    private var stripHeights = IntArray(0)
    private var stripKnown = BooleanArray(0)
    private var stripTops = IntArray(1)
    private var stripAvgAspect = DEFAULT_ASPECT
    /**
     * 滚动模式实际使用的「一屏整页」列宽比（宽/高）。
     * 使用页面比例而不是画面区比例：窗口保持竖屏页宽，长卷按整页高度居中铺开，
     * 这样滚动模式不会变成宽屏，一屏也能看到完整一页。
     */
    private var stripColumnAspect = DEFAULT_ASPECT
    private var stripColumnLocked = false
    private var stripToken = 0
    private val stripLock = Any()
    private val stripLoading = HashSet<String>()
    private val stripFailed = HashMap<String, Long>()
    private val stripDepthLoading = HashSet<String>()
    private var bandToken = 0
    private var bandRunning = false
    private var bandDirty = false

    private var pages: List<ReaderViewModel.Page> = emptyList()
    private var chapterId: String = ""
    private var scrambleId: Long = 0L
    private var currentIndex = -1
    private var currentIndices: List<Int> = emptyList()
    private var spreadSize = 1
    private var rightToLeft = true
    private var currentKey: String = ""

    private var widthMeters = 0f
    private var heightMeters = 0f
    private var surfaceAspect = 0f

    private var lastPacked: ComicPagePixels? = null
    private var lastDepth: ByteArray? = null
    private var lastLabel = ""

    private data class PendingFrame(val packed: ComicPagePixels, val aspect: Float, val depth: ByteArray)

    private var pendingFrame: PendingFrame? = null
    private var rebuilding = false

    /** Decoded page bitmaps (LRU). */
    private var bitmapLimit = 14
    private val bitmapCache = object : LinkedHashMap<String, Bitmap>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?): Boolean {
            // Never recycle on eviction: another thread may still be compositing this bitmap.
            return size > bitmapLimit
        }
    }

    /** Per-page depth maps (LRU), keyed by source + scramble id. */
    private val depthCache = object : LinkedHashMap<String, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?): Boolean = size > 24
    }

    // -------------------------------------------------------------- lifecycle

    fun attach(w: Float, h: Float) {
        if (closed) return
        widthMeters = w
        heightMeters = h
        if (scrollMode) {
            presentScroll()
            return
        }
        if (lastPacked != null && renderer == null && !rebuilding) {
            // The page arrived before the window was measured: build with its aspect.
            ensureSurface(lastPacked!!.width.toFloat() / lastPacked!!.height)
        } else if (lastPacked == null && renderer == null && !rebuilding) {
            status = if (pages.isEmpty()) "等待载入章节…" else "正在载入第 ${currentIndex + 1} 页…"
        }
    }

    /** Window size change: keep the panel proportional to the page, letterboxed inside the box. */
    fun resize(w: Float, h: Float) {
        if (closed || w <= 0f || h <= 0f) return
        widthMeters = w
        heightMeters = h
        if (scrollMode) {
            presentScroll()
            return
        }
        rebuildMesh()
        val aspect = if (surfaceAspect > 0f) surfaceAspect else w / h
        val prevScale = options.scale
        options = options.copy(scale = panelScale(aspect))
        renderer?.configure(options)
        if (aiFill && !scrollMode && options.scale != prevScale) {
            val p = lastPacked
            val d = lastDepth
            if (p != null && d != null && isRealDepth(d)) scheduleAi(p, d)
        }
    }

    // -------------------------------------------------------------- 滚动（整章长卷）

    /**
     * 滚动模式开关。开：整章拼成长卷、窗口铺满宽度、拖拽连续滚动；关：回到一屏一跨页。
     */
    fun applyScrollMode(enabled: Boolean) {
        if (closed || scrollMode == enabled) return
        aiToken++
        if (enabled && aiFill) aiState = "滚动模式不支持 AI 补洞"
        scrollMode = enabled
        bitmapLimit = if (enabled) SCROLL_BITMAP_LIMIT else 14
        pendingFrame = null
        if (enabled) {
            startStrip()
        } else {
            resetScrollState()
            loadCurrent()
        }
    }

    /** 滚动：dv 为虚拟像素，正数 = 往下看（内容上移）。返回实际滚动的量。 */
    fun scrollBy(dv: Float): Float {
        if (closed || !scrollMode) return 0f
        val total = stripTotal().toFloat()
        val viewH = viewHeightPx()
        if (total <= 0f || viewH <= 0f) return 0f
        val max = (total - viewH).coerceAtLeast(0f)
        val next = (scrollY + dv).coerceIn(0f, max)
        val moved = next - scrollY
        if (moved == 0f) return 0f
        scrollY = next
        refreshScrollBand()
        return moved
    }

    /** 滚动：按窗口宽度的比例滚（拖拽手势用，f = 拖动像素 / 画面区宽度像素）。 */
    fun scrollByWidthFraction(f: Float): Float {
        // 滚动列在画面区内等比居中，两侧可能有留白；按实际列宽换算，内容才会跟手。
        val visibleFraction = if (widthMeters > 0f && heightMeters > 0f) {
            (heightMeters * stripColumnAspect.coerceIn(.2f, 3f) / widthMeters).coerceIn(.05f, 1f)
        } else 1f
        return scrollBy(f * STRIP_W / visibleFraction)
    }

    /** 滚动：按一屏高度的比例滚（按钮 / 滚轮用，f = 1 即整屏）。 */
    fun scrollByScreens(f: Float): Float = scrollBy(f * viewHeightPx())

    /** 滚动：直接跳到某一页的页顶。 */
    fun scrollToPage(index: Int) {
        if (closed || !scrollMode || stripN <= 0) return
        val i = index.coerceIn(0, stripN - 1)
        scrollY = stripTops[i].toFloat()
        refreshScrollBand()
    }

    /** 是否已经滚到长卷底。 */
    val atStripEnd: Boolean
        get() = scrollMode && scrollRange > 0f && scrollY >= scrollRange - 1f

    /** 非滚动模式：把滚动状态复位（整页显示）。 */
    private fun resetScrollState() {
        scrollRange = 0f
        stripBusy = false
        options = options.copy(spanV = 1f, vStart = 0f, verticalFade = 1f)
        renderer?.configure(options)
    }

    /** 长卷：按当前章节重建页高表，并把视口定位到当前页的页顶。 */
    private fun startStrip() {
        val list = pages
        if (list.isEmpty()) {
            status = "本章没有可显示的页面"
            stripBusy = false
            return
        }
        stripToken++
        synchronized(stripLock) {
            stripLoading.clear()
            stripFailed.clear()
            stripDepthLoading.clear()
        }
        stripN = list.size
        stripColumnLocked = singleAspect > .05f
        stripColumnAspect = if (stripColumnLocked) singleAspect.coerceIn(.2f, 3f) else DEFAULT_ASPECT
        stripAvgAspect = stripColumnAspect
        val h = (STRIP_W / stripColumnAspect).roundToInt().coerceAtLeast(1)
        stripHeights = IntArray(stripN) { h }
        stripKnown = BooleanArray(stripN)
        rebuildStripTops()
        val idx = currentIndex.coerceIn(0, stripN - 1)
        scrollY = stripTops[idx].toFloat()
        scrollPage = idx
        page = idx
        options = options.copy(spanV = 1f, vStart = 0f, verticalFade = 0f)
        status = "第 ${idx + 1}/${stripN} 页 · 滚动"
        presentScroll()
    }

    private fun rebuildStripTops() {
        val tops = IntArray(stripN + 1)
        var acc = 0
        for (i in 0 until stripN) {
            tops[i] = acc
            acc += stripHeights[i]
        }
        tops[stripN] = acc
        stripTops = tops
    }

    private fun stripTotal(): Int = if (stripN <= 0) 0 else stripTops[stripN]

    private fun pageIndexAt(y: Float): Int {
        if (stripN <= 0) return 0
        var lo = 0
        var hi = stripN - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (stripTops[mid] <= y) lo = mid else hi = mid - 1
        }
        return lo
    }

    /** 长卷铺满画面区宽度时，一屏能看到的虚拟像素高度。 */
    private fun viewHeightPx(): Float {
        val aspect = stripColumnAspect.coerceIn(.2f, 3f)
        return if (aspect > 0f) STRIP_W / aspect else 0f
    }

    /** 某页解码完成后按真实宽高比修正它在长卷里的高度；视口上方的变化会平移视口，画面不跳。 */
    private fun updateStripHeight(index: Int, bmp: Bitmap) {
        if (index !in 0 until stripN) return
        val aspect = bmp.width.toFloat() / bmp.height.coerceAtLeast(1)
        var columnChanged = false
        if (!stripColumnLocked) {
            stripColumnLocked = true
            val candidate = aspect.coerceIn(.2f, 3f)
            if (abs(candidate - stripColumnAspect) > .01f) {
                val oldPage = pageIndexAt(scrollY)
                val oldOffset = (scrollY - stripTops.getOrElse(oldPage) { 0 }).coerceAtLeast(0f)
                stripColumnAspect = candidate
                stripAvgAspect = candidate
                columnChanged = true
                val fallbackHeight = (STRIP_W / candidate).roundToInt().coerceAtLeast(1)
                for (i in 0 until stripN) {
                    if (!stripKnown[i]) stripHeights[i] = fallbackHeight
                }
                rebuildStripTops()
                scrollY = (stripTops.getOrElse(oldPage) { 0 } + oldOffset).coerceAtLeast(0f)
            }
        }
        stripAvgAspect = (stripAvgAspect * 0.8f + aspect * 0.2f).coerceIn(0.2f, 3f)
        if (stripKnown[index]) {
            if (columnChanged) presentScroll() else if (index in visibleRange()) refreshScrollBand()
            return
        }
        stripKnown[index] = true
        val h = (STRIP_W / aspect).roundToInt().coerceAtLeast(1)
        val delta = h - stripHeights[index]
        if (delta == 0) {
            if (columnChanged) presentScroll() else if (index in visibleRange()) refreshScrollBand()
            return
        }
        val topPage = pageIndexAt(scrollY)
        val localOffset = (scrollY - stripTops.getOrElse(topPage) { 0 }).coerceAtLeast(0f)
        stripHeights[index] = h
        rebuildStripTops()
        scrollY = (stripTops.getOrElse(topPage) { 0 } + localOffset).coerceAtLeast(0f)
        if (columnChanged) presentScroll() else if (index in visibleRange()) refreshScrollBand()
    }

    /** 滚动模式：按页面列宽比建纹理与等比居中的网格，然后只上传当前可见段。 */
    private fun presentScroll() {
        if (closed || !scrollMode) return
        if (stripN <= 0) return
        if (widthMeters <= 0f || heightMeters <= 0f) return
        val aspect = stripColumnAspect.coerceIn(.2f, 3f)
        options = options.copy(spanV = 1f, vStart = 0f, verticalFade = 0f)
        renderer?.configure(options)
        contentAspect = aspect
        if (renderer == null || abs(surfaceAspect - aspect) / aspect > .025f) {
            ensureSurface(aspect)
        } else {
            rebuildMesh()
            refreshScrollBand()
        }
    }

    /** 滚动模式：把当前可见段从各页位图里拼出来、按原始分辨率打包上传（深度同步拼段）。 */
    private fun refreshScrollBand() {
        if (closed || !scrollMode) return
        if (bandRunning) {
            bandDirty = true
            return
        }
        val total = stripTotal().toFloat()
        val viewH = viewHeightPx()
        if (total <= 0f || viewH <= 0f || stripN <= 0) return
        val max = (total - viewH).coerceAtLeast(0f)
        scrollY = scrollY.coerceIn(0f, max)
        scrollRange = max
        val top = scrollY
        val first = pageIndexAt(top)
        val last = pageIndexAt((top + viewH).coerceAtMost(total - 1f))
        val list = pages
        val count = last - first + 1
        val tops = IntArray(count)
        val heights = IntArray(count)
        val shots = arrayOfNulls<Bitmap>(count)
        val fails = BooleanArray(count)
        var missing = false
        for (j in 0 until count) {
            val i = first + j
            tops[j] = stripTops[i]
            heights[j] = stripHeights[i]
            val p = list.getOrNull(i)
            val key = p?.let { cacheKey(it) }
            val bmp = if (key != null) synchronized(bitmapCache) { bitmapCache[key] } else null
            shots[j] = bmp
            if (bmp == null || bmp.isRecycled) {
                missing = true
                fails[j] = key != null && synchronized(stripLock) { stripFailed.containsKey(key) }
            }
        }
        stripBusy = missing
        scrollPage = first
        page = first
        requestStripPages(first - 1, last + PREFETCH_AHEAD)

        val r = renderer ?: return
        bandRunning = true
        val mine = ++bandToken
        val depthOn = liveEstimate && liveEstimateAvailable
        bandPool.execute {
            var packed: ComicPagePixels? = null
            var depth: ByteArray? = null
            try {
                if (!closed && mine == bandToken) {
                    packed = composeBand(top, viewH, first, tops, heights, shots, fails)
                    depth = if (depthOn) composeBandDepth(top, viewH, first, tops, heights) else null
                }
            } catch (e: Throwable) {
                Log.w(TAG, "band failed: ${e.javaClass.simpleName} ${e.message?.take(80)}")
            }
            main.post {
                bandRunning = false
                if (closed || !scrollMode) return@post
                if (packed != null && mine == bandToken) {
                    lastPacked = packed
                    val d = depth ?: ComicPage.flatDepth()
                    lastDepth = d
                    depthFromModel = depth != null
                    r.setFrame(packed.rgba, packed.width, packed.height, d, ComicPage.SIDE)
                }
                if (bandDirty) {
                    bandDirty = false
                    refreshScrollBand()
                }
            }
        }
    }

    /** 把可见段 [top, top+viewH) 画进一张和画面区同比例的位图，缺页画占位符。 */
    private fun composeBand(
        top: Float,
        viewH: Float,
        first: Int,
        tops: IntArray,
        heights: IntArray,
        shots: Array<Bitmap?>,
        fails: BooleanArray,
    ): ComicPagePixels {
        val scale = minOf(1f, BAND_MAX_SIDE / maxOf(STRIP_W, viewH))
        val bw = maxOf(16, (STRIP_W * scale).roundToInt())
        val bh = maxOf(16, (viewH * scale).roundToInt())
        val band = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(band)
        canvas.drawColor(PLACEHOLDER_BG)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val k = bw / STRIP_W
        val bottom = top + viewH
        for (j in tops.indices) {
            val pageTop = tops[j].toFloat()
            val pageH = heights[j].coerceAtLeast(1).toFloat()
            val y0 = maxOf(pageTop, top)
            val y1 = minOf(pageTop + pageH, bottom)
            if (y1 <= y0) continue
            val dTop = (y0 - top) * k
            val dBottom = (y1 - top) * k
            val bmp = shots[j]
            if (bmp == null || bmp.isRecycled) {
                drawPlaceholder(canvas, dTop, dBottom, bw.toFloat(), first + j, fails[j])
                continue
            }
            val sTop = ((y0 - pageTop) / pageH * bmp.height).toInt().coerceIn(0, bmp.height - 1)
            val sBottom = ((y1 - pageTop) / pageH * bmp.height).toInt().coerceIn(sTop + 1, bmp.height)
            canvas.drawBitmap(
                bmp,
                Rect(0, sTop, bmp.width, sBottom),
                // 相邻页共享边界时多铺 0.6px，下一页会盖上来，避免缩放取整留下 1px 亮/暗缝。
                RectF(0f, dTop, bw.toFloat(), dBottom + if (j < heights.size - 1) .6f else 0f),
                paint,
            )
        }
        val out = ComicPage.pack(band, BAND_MAX_SIDE)
        band.recycle()
        return out
    }

    /** 懒加载占位符：灰底 + 页码 + 状态字，页下载完会原地替换成正文。 */
    private fun drawPlaceholder(canvas: Canvas, top: Float, bottom: Float, width: Float, index: Int, failed: Boolean) {
        val h = bottom - top
        if (h <= 0f) return
        canvas.drawRect(0f, top, width, bottom, Paint().apply { color = PLACEHOLDER_BG })
        // 斜纹底：一眼能看出这块还没加载完
        val stripe = Paint().apply {
            color = PLACEHOLDER_STRIPE
            strokeWidth = maxOf(2f, width * .004f)
        }
        val step = maxOf(24f, width * .05f)
        var x = -h
        while (x < width + h) {
            canvas.drawLine(x, bottom, x + h, top, stripe)
            x += step
        }
        val size = (minOf(width, h) * .06f).coerceIn(18f, 46f)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = PLACEHOLDER_TEXT
            textSize = size
            textAlign = Paint.Align.CENTER
        }
        val cx = width / 2f
        val cy = (top + bottom) / 2f
        if (h > size * 3.2f) {
            canvas.drawText("第 ${index + 1} 页", cx, cy - size * .2f, text)
            canvas.drawText(if (failed) "加载失败，稍后重试" else "加载中…", cx, cy + size * 1.1f, text)
        } else if (h > size * 1.2f) {
            canvas.drawText("第 ${index + 1} 页", cx, cy + size * .35f, text)
        }
    }

    /** 滚动模式：把可见段对应的深度按行拼出来（每页一张 SIDE×SIDE，整页深度）。缺页深度返回 null。 */
    private fun composeBandDepth(
        top: Float,
        viewH: Float,
        first: Int,
        tops: IntArray,
        heights: IntArray,
    ): ByteArray? {
        val list = pages
        val side = ComicPage.SIDE
        val maps = arrayOfNulls<ByteArray>(tops.size)
        for (j in tops.indices) {
            val p = list.getOrNull(first + j) ?: return null
            maps[j] = synchronized(depthCache) { depthCache[sourceKey(p) + "#" + scrambleId] }
        }
        if (maps.any { it == null }) {
            requestStripDepth(first, first + tops.size - 1)
            return null
        }
        val out = ByteArray(side * side)
        for (y in 0 until side) {
            val sy = top + (y + .5f) / side * viewH
            var j = 0
            while (j < tops.size - 1 && sy >= tops[j] + heights[j]) j++
            val pageH = heights[j].coerceAtLeast(1).toFloat()
            val local = ((sy - tops[j]) / pageH).coerceIn(0f, .9999f)
            val row = (local * side).toInt().coerceIn(0, side - 1)
            System.arraycopy(maps[j]!!, row * side, out, y * side, side)
        }
        return out
    }

    /** 滚动模式：把还没下载的页丢给解码线程池（可见范围前后各多取几页，滚起来不空屏）。 */
    private fun requestStripPages(from: Int, to: Int) {
        val list = pages
        if (list.isEmpty()) return
        val cid = chapterId
        val scr = scrambleId
        val tokenNow = stripToken
        val now = System.currentTimeMillis()
        for (i in from.coerceAtLeast(0)..to.coerceAtMost(list.lastIndex)) {
            val p = list[i]
            val key = cacheKey(p)
            if (synchronized(bitmapCache) { bitmapCache.containsKey(key) }) continue
            synchronized(stripLock) {
                if (stripLoading.contains(key)) return@synchronized
                val failedAt = stripFailed[key]
                if (failedAt != null && now - failedAt < RETRY_MS) return@synchronized
                stripLoading.add(key)
            }
            decodePool.execute {
                val bmp = try {
                    loadBitmap(p)
                } catch (e: Throwable) {
                    Log.w(TAG, "strip page $i failed: ${e.javaClass.simpleName} ${e.message?.take(80)}")
                    null
                }
                main.post {
                    synchronized(stripLock) {
                        stripLoading.remove(key)
                        if (bmp == null) stripFailed[key] = System.currentTimeMillis() else stripFailed.remove(key)
                    }
                    if (closed || !scrollMode || tokenNow != stripToken || cid != chapterId || scr != scrambleId) return@post
                    if (bmp != null) {
                        updateStripHeight(i, bmp)
                        if (i in visibleRange()) refreshScrollBand()
                    } else if (i in visibleRange()) {
                        refreshScrollBand()
                    }
                }
            }
        }
    }

    private fun visibleRange(): IntRange {
        val total = stripTotal().toFloat()
        val viewH = viewHeightPx()
        if (total <= 0f || viewH <= 0f || stripN <= 0) return IntRange.EMPTY
        val top = scrollY.coerceIn(0f, (total - viewH).coerceAtLeast(0f))
        return pageIndexAt(top)..pageIndexAt((top + viewH).coerceAtMost(total - 1f))
    }

    /** 滚动模式：补算可见页的深度图。 */
    private fun requestStripDepth(from: Int, to: Int) {
        val list = pages
        val scr = scrambleId
        val tokenNow = stripToken
        for (i in from.coerceAtLeast(0)..to.coerceAtMost(list.lastIndex)) {
            val p = list[i]
            val key = sourceKey(p) + "#" + scr
            if (synchronized(depthCache) { depthCache.containsKey(key) }) continue
            val claimed = synchronized(stripLock) { stripDepthLoading.add(key) }
            if (!claimed) continue
            depthPool.execute {
                var ok = false
                try {
                    val bmp = loadBitmap(p)
                    if (bmp != null) {
                        val map = estimateDepth(ComicPage.resampleBitmapToRgb(bmp, ComicPage.SIDE))
                        synchronized(depthCache) { depthCache[key] = map }
                        ok = true
                    }
                } catch (e: Throwable) {
                    Log.w(TAG, "strip depth $i failed: ${e.javaClass.simpleName}")
                } finally {
                    main.post {
                        synchronized(stripLock) { stripDepthLoading.remove(key) }
                        if (ok && !closed && scrollMode && tokenNow == stripToken) refreshScrollBand()
                    }
                }
            }
        }
    }

    private fun panelScale(aspect: Float): Float = 1f

    private fun rebuildMesh() {
        if (closed) return
        val aspect = if (surfaceAspect > 0f) surfaceAspect else if (widthMeters > 0f) widthMeters / heightMeters else 0f
        if (aspect <= 0f || heightMeters <= 0f) return
        // 两种模式都按内容宽高比在画面区内等比居中；滚动模式的内容比例是页面列宽比。
        val meshW = minOf(widthMeters, heightMeters * aspect)
        val meshH = meshW / aspect
        val next = try {
            MeshResource.createVideoPanel(meshW, meshH, CORNER_RADIUS)
        } catch (e: Throwable) {
            Log.w(TAG, "mesh failed: ${e.javaClass.simpleName}")
            return
        }
        val video = panel.components.get(VideoComponent::class.java)
        if (video == null) {
            next.close()
            return
        }
        val old = mesh
        mesh = next
        video.setMesh(next)
        runCatching { old?.close() }
    }

    // -------------------------------------------------------------- display

    fun display(
        chapterId: String,
        scrambleId: Long,
        pages: List<ReaderViewModel.Page>,
        index: Int,
        readingDirectionRightToLeft: Boolean = true,
        spread: Int = 1,
    ) {
        if (closed) return
        val chapterChanged = chapterId != this.chapterId || scrambleId != this.scrambleId
        this.chapterId = chapterId
        this.scrambleId = scrambleId
        this.pages = pages
        val size = spread.coerceIn(1, 2)
        this.spreadSize = size
        this.rightToLeft = readingDirectionRightToLeft
        val clamped = if (pages.isEmpty()) -1 else index.coerceIn(0, pages.lastIndex)

        if (scrollMode) {
            // 滚动模式：位置由长卷自己管，只有换章 / 换页表才重置（否则拖拽会被状态回写打断）。
            if (chapterChanged || stripN != pages.size) {
                currentIndex = clamped.coerceAtLeast(0)
                currentIndices = if (clamped < 0) emptyList() else listOf(clamped)
                currentKey = "strip#$chapterId#$scrambleId"
                startStrip()
            }
            return
        }

        page = if (clamped < 0) 0 else clamped
        val start = if (clamped < 0) -1 else (clamped / size) * size
        currentIndex = start
        val idxList = if (start < 0) emptyList() else
            (0 until size).map { start + it }.filter { it in pages.indices }
        currentIndices = idxList
        val nextKey = spreadKey(chapterId, scrambleId, size, idxList, pages)
        if (nextKey != currentKey) {
            currentKey = nextKey
            if (idxList.isNotEmpty()) loadCurrent()
        }
    }

    private fun spreadKey(
        chapterId: String, scrambleId: Long, size: Int,
        idxList: List<Int>, all: List<ReaderViewModel.Page>,
    ): String = buildString {
        append(chapterId).append('#').append(size).append('#').append(scrambleId).append(':')
        for (i in idxList) {
            append(i).append('=').append(sourceKey(all[i])).append(';')
        }
    }

    fun useLiveEstimate(enabled: Boolean) {
        if (closed) return
        if (liveEstimate == enabled) return
        liveEstimate = enabled
        val sources = currentIndices.mapNotNull { pages.getOrNull(it) }
        if (sources.isEmpty()) return
        if (scrollMode) {
            // 滚动模式：深度是「整页深度」，切换后只重画当前可见段。
            if (!enabled) {
                depthFromModel = false
                refreshScrollBand()
            } else {
                status = "实时立体 · 计算中…"
                val range = visibleRange()
                if (!range.isEmpty()) requestStripDepth(range.first, range.last)
            }
            return
        }
        val packed = lastPacked ?: return
        if (!enabled) {
            // 关闭时直接用平面深度重绘当前页，不重载图片。
            val flat = ComicPage.flatDepth()
            lastDepth = flat
            depthFromModel = false
            renderer?.setFrame(packed.rgba, packed.width, packed.height, flat, ComicPage.SIDE)
            aiToken++
            if (aiFill) aiState = "等待实时深度…"
            notifyFrame()
            setStatus(token, if (spreadSize > 1)
                "第 ${currentIndices.first() + 1}–${currentIndices.last() + 1}/${pages.size} 页 · 平面模式"
            else "第 ${currentIndices.first() + 1}/${pages.size} 页 · 平面模式")
            return
        }
        val cached = depthParts(sources, true)
        if (cached != null) {
            val depth = ComicPage.stitchDepth(if (rightToLeft && cached.size > 1) cached.reversed() else cached)
            lastDepth = depth
            depthFromModel = true
            renderer?.setFrame(packed.rgba, packed.width, packed.height, depth, ComicPage.SIDE)
            if (aiFill) scheduleAi(packed, depth)
            notifyFrame()
            setStatus(token, if (spreadSize > 1)
                "第 ${currentIndices.first() + 1}–${currentIndices.last() + 1}/${pages.size} 页 · 实时立体 · $engineName"
            else "第 ${currentIndices.first() + 1}/${pages.size} 页 · 实时立体 · $engineName")
        } else {
            setStatus(token, "实时立体 · 计算中…")
            computeDepth(token, sources, rightToLeft)
        }
    }

    fun updateOptions(next: StereoOptions) {
        val prev = options
        options = next.copy(
            scale = options.scale,
            spanV = options.spanV,
            vStart = options.vStart,
            verticalFade = options.verticalFade,
        )
        renderer?.configure(options)
        // 景深/反向/投影比例变化会改变前向熔接的落点，需要重新合成；亮度只影响着色器，不用重算。
        if (aiFill && !scrollMode &&
            (options.strength != prev.strength || options.reverse != prev.reverse || options.scale != prev.scale)) {
            val p = lastPacked
            val d = lastDepth
            if (p != null && d != null && isRealDepth(d)) scheduleAi(p, d)
        }
    }

    // -------------------------------------------------------------- AI 补洞

    private fun isRealDepth(depth: ByteArray): Boolean {
        for (b in depth) if ((b.toInt() and 255) != 127) return true
        return false
    }

    /**
     * 打开/关闭 AI 补洞。关闭后立刻回到 GPU 光栅立体；打开后用当前页的真实深度在后台线程合成。
     * 还没拿到真实深度（刚翻页 / 实时 3D 关闭）时只挂起，等 computeDepth 完成后再自动触发。
     */
    fun setAiFill(enabled: Boolean) {
        if (closed || aiFillState == enabled) return
        aiFillState = enabled
        if (!enabled) {
            aiToken++
            aiState = ""
            if (!scrollMode) {
                val p = lastPacked
                val d = lastDepth
                if (p != null && d != null) renderer?.setFrame(p.rgba, p.width, p.height, d, ComicPage.SIDE)
            }
            return
        }
        val p = lastPacked
        val d = lastDepth
        if (p != null && d != null && !scrollMode && isRealDepth(d)) {
            scheduleAi(p, d)
        } else {
            aiState = if (scrollMode) "滚动模式不支持 AI 补洞" else "等待实时深度…"
        }
    }

    /** 单线程后台跑 IW3 合成。每换页 / 参数变化 / 关闭都递增 aiToken，旧任务的结果直接丢弃。 */
    private fun scheduleAi(packed: ComicPagePixels, depth: ByteArray) {
        if (!aiFill || closed || scrollMode) return
        val mine = ++aiToken
        val opts = options
        if (!aiState.startsWith("AI 已补洞")) aiState = "AI 补洞计算中…"
        aiPool.execute {
            try {
                // 拖滑块会连续触发，稍等一下把中间的改动合并掉。
                Thread.sleep(160)
                if (closed || mine != aiToken || !aiFill || scrollMode || lastPacked !== packed) return@execute
                val worker = aiWorker ?: Iw3Stereo {
                    context.assets.open(IW3_MODEL_ASSET).use { it.readBytes() }
                }.also { aiWorker = it }
                val cancelled = { closed || mine != aiToken || !aiFill || scrollMode }
                val res = worker.synthesize(packed, depth, opts, cancelled) ?: return@execute
                main.post {
                    if (closed || mine != aiToken || !aiFill || scrollMode) return@post
                    val r = renderer ?: return@post
                    r.setSbsFrame(res.rgba, res.width, res.height)
                    aiState = "AI 已补洞 ${res.holes}px"
                    Log.i(TAG, "AI fill: holes=${res.holes} (L=${res.leftHoles} R=${res.rightHoles}) " +
                        "sbs=${res.width}x${res.height} warp=${res.warpMs}ms inpaint=${res.inpaintMs}ms total=${res.ms}ms")
                }
            } catch (e: Throwable) {
                Log.w(TAG, "AI fill failed: ${e.javaClass.simpleName} ${e.message?.take(160)}", e)
                main.post { if (!closed && mine == aiToken) aiState = "AI 补洞失败：${e.javaClass.simpleName}" }
            }
        }
    }

    // -------------------------------------------------------------- loading

    private fun loadCurrent() {
        val positions = currentIndices
        val list = pages
        if (positions.isEmpty() || positions.any { it !in list.indices }) {
            status = "本章没有可显示的页面"
            busy = false
            return
        }
        val mine = ++token
        val useModel = liveEstimate && liveEstimateAvailable
        val spread = spreadSize
        val rtl = rightToLeft
        busy = true
        val first = positions.first()
        val last = positions.last()
        status = if (spread > 1) "正在载入第 ${first + 1}–${last + 1}/${list.size} 页…"
        else "正在载入第 ${first + 1}/${list.size} 页…"

        // Prefetch the neighbours while the current spread loads.
        schedulePrefetch(positions, spread, rtl)

        decodePool.execute {
            try {
                if (closed || mine != token) return@execute
                val sources = positions.map { list[it] }
                val loaded = ArrayList<Bitmap>(sources.size)
                for (p in sources) {
                    val bmp = loadBitmap(p) ?: throw IOException("图片解码失败")
                    loaded.add(bmp)
                    if (closed || mine != token) return@execute
                }
                val packed = ComicPage.composeSpread(loaded, rtl, maxSide = if (spread > 1) 2048 else 1440)
                val aspect = packed.width.toFloat() / packed.height.toFloat()
                val single = loaded.first().let { it.width.toFloat() / it.height.coerceAtLeast(1) }
                if (closed || mine != token) return@execute
                // Use cached depth immediately if present; otherwise show flat and refine.
                val parts = depthParts(sources, useModel)
                val cachedDepth = if (useModel && parts != null) {
                    ComicPage.stitchDepth(if (rtl && parts.size > 1) parts.reversed() else parts)
                } else null
                main.post {
                    if (closed || mine != token) return@post
                    val depth = cachedDepth ?: ComicPage.flatDepth()
                    val label = when {
                        !useModel -> "平面模式"
                        cachedDepth != null -> "实时立体 · $engineName"
                        else -> "实时立体 · 计算中…"
                    }
                    publish(packed, aspect, single, depth, label)
                    if (useModel && cachedDepth == null) computeDepth(mine, sources, rtl)
                    busy = false
                    val done = if (spread > 1) "第 ${first + 1}–${last + 1}/${list.size} 页 · $label"
                    else "第 ${first + 1}/${list.size} 页 · $label"
                    setStatus(mine, done)
                }
            } catch (e: Throwable) {
                Log.w(TAG, "page $positions failed", e)
                main.post {
                    if (!closed && mine == token) {
                        busy = false
                        status = "载入失败：${e.message?.take(60)}"
                    }
                }
            }
        }
    }

    private fun setStatus(mine: Int, text: String) {
        if (!closed && mine == token) {
            status = text
            page = currentIndex
        }
    }

    private fun publish(packed: ComicPagePixels, aspect: Float, single: Float, depth: ByteArray, label: String) {
        contentAspect = aspect
        singleAspect = single
        lastPacked = packed
        lastDepth = depth
        lastLabel = label
        options = options.copy(scale = panelScale(aspect))
        if (renderer == null || abs(surfaceAspect - aspect) / aspect > .025f) {
            pendingFrame = PendingFrame(packed, aspect, depth)
            ensureSurface(aspect)
        } else {
            renderer?.setFrame(packed.rgba, packed.width, packed.height, depth, ComicPage.SIDE)
            depthFromModel = label.startsWith("实时立体")
            renderer?.configure(options)
            if (aiFill) {
                if (isRealDepth(depth)) scheduleAi(packed, depth)
                else {
                    aiToken++
                    aiState = "等待实时深度…"
                }
            }
            rebuildMesh()
        }
        notifyFrame()
    }

    // -------------------------------------------------------------- surface

    private fun ensureSurface(aspect: Float) {
        if (closed) return
        if (renderer != null) {
            if (abs(surfaceAspect - aspect) / aspect > .025f) {
                rebuildSurface(aspect)
            }
            return
        }
        if (rebuilding) return
        buildSurface(aspect)
    }

    private fun rebuildSurface(aspect: Float) {
        if (rebuilding) return
        val old = renderer ?: run { buildSurface(aspect); return }
        rebuilding = true
        renderer = null
        val oldSurface = surface
        val oldTexture = target
        val oldMesh = mesh
        surface = null
        target = null
        mesh = null
        panel.components.remove(VideoComponent::class.java)
        old.close {
            runCatching { oldSurface?.release() }
            runCatching { oldTexture?.close() }
            runCatching { oldMesh?.close() }
            main.post { rebuilding = false; if (!closed) buildSurface(aspect) }
        }
    }

    private fun buildSurface(aspect: Float) {
        if (closed) return
        try {
            val h = 1440
            var w = (h * aspect).roundToInt()
            var hh = h
            if (w > 2880) { w = 2880; hh = (w / aspect).roundToInt() }
            w = w.coerceAtLeast(16)
            hh = hh.coerceAtLeast(16)
            val texture = SurfaceRenderTexture(w, hh)
            target = texture
            texture.toGlobal()
            val material = VideoMaterial(
                BlendingMode.TRANSPARENT,
                VideoDimensionMode.SIDE_BY_SIDE,
                MaterialCullingMode.BACK,
                Color4.TRANSPARENT,
            )
            material.bindSurfaceRenderTexture(texture)
            val out = checkNotNull(texture.acquireSurface()) { "acquireSurface returned null" }
            surface = out
            val meshW = if (heightMeters > 0f) minOf(widthMeters, heightMeters * aspect) else 1f
            val meshH = if (aspect > 0f) meshW / aspect else 1f
            val panelMesh = MeshResource.createVideoPanel(meshW.coerceAtLeast(.01f), meshH.coerceAtLeast(.01f), CORNER_RADIUS)
            mesh = panelMesh
            panel.components.set(VideoComponent(panelMesh, material))
            // 负偏置把点云/立体层放到 2D SpatialUI 之后，分镜高亮、进度和控件不再被漫画遮住。
            panel.components.set(SortAsUIElementComponent(distanceBias = -0.002f))
            surfaceAspect = aspect
            options = options.copy(scale = panelScale(aspect))
            val next = ComicStereoRenderer(out)
            renderer = next
            next.configure(options)
            next.start()
            if (scrollMode) {
                // 滚动模式：纹理内容由 presentScroll 按可见段上传。
                presentScroll()
                return
            }
            val pending = pendingFrame
            if (pending != null && abs(pending.aspect - aspect) / aspect < .05f) {
                next.setFrame(pending.packed.rgba, pending.packed.width, pending.packed.height, pending.depth, ComicPage.SIDE)
                pendingFrame = null
                lastDepth = pending.depth
            } else if (lastPacked != null && lastDepth != null) {
                next.setFrame(lastPacked!!.rgba, lastPacked!!.width, lastPacked!!.height, lastDepth!!, ComicPage.SIDE)
            }
            val lp = lastPacked
            val ld = lastDepth
            if (aiFill && !scrollMode && lp != null && ld != null && isRealDepth(ld)) scheduleAi(lp, ld)
        } catch (e: Throwable) {
            status = "立体初始化失败：${e.message?.take(60)}"
            Log.w(TAG, "buildSurface failed", e)
        }
    }

    // -------------------------------------------------------------- depth

    /** Returns per-page depth from cache if every page of the spread is cached, else null. */
    private fun depthParts(sources: List<ReaderViewModel.Page>, useModel: Boolean): List<ByteArray>? {
        if (!useModel) return null
        val parts = ArrayList<ByteArray>(sources.size)
        for (p in sources) {
            val key = sourceKey(p) + "#" + scrambleId
            val hit = synchronized(depthCache) { depthCache[key] }
            if (hit == null) return null
            parts.add(hit)
        }
        return parts
    }

    /**
     * Depth map for an arbitrary cropped panel bitmap (used by the 3DGS panel generator).
     * Runs the same ZipDepth ONNX model (or the heuristic fallback on translated emulators) on the
     * panel's own pixels instead of reusing the whole-page depth, so the depth field lines up
     * with the panel that is being splatted.
     */
    fun depthForPanel(bitmap: Bitmap): ByteArray {
        val rgb = ComicPage.resampleBitmapToRgb(bitmap, ComicPage.SIDE)
        return estimateDepth(rgb)
    }

    private fun estimateDepth(rgb: ByteArray): ByteArray {
        // Native inference kernels are unreliable under Houdini/ARM-translation (observed on the
        // x86_64 PICO emulator with the old TFLite build). Use the pure-Kotlin heuristic there so
        // live 3D stays usable.
        if (com.jmviewer.stereo.TranslationGuard.translated) {
            return com.jmviewer.stereo.HeuristicDepth.estimate(rgb)
        }
        val model = synchronized(zipLock) { zip ?: ZipDepth(jmApp).also { zip = it } }
        return synchronized(model) { model.estimate(rgb) }
    }

    private fun computeDepth(mine: Int, sources: List<ReaderViewModel.Page>, rtl: Boolean) {
        depthPool.execute {
            try {
                val parts = ArrayList<ByteArray>(sources.size)
                for (p in sources) {
                    if (closed || mine != token) return@execute
                    val key = sourceKey(p) + "#" + scrambleId
                    val cached = synchronized(depthCache) { depthCache[key] }
                    if (cached != null) {
                        parts.add(cached)
                        continue
                    }
                    val bmp = loadBitmap(p) ?: throw IOException("图片解码失败")
                    val fresh = estimateDepth(ComicPage.resampleBitmapToRgb(bmp, ComicPage.SIDE))
                    synchronized(depthCache) { depthCache[key] = fresh }
                    parts.add(fresh)
                }
                val depth = ComicPage.stitchDepth(if (rtl && parts.size > 1) parts.reversed() else parts)
                main.post {
                    if (closed || mine != token) return@post
                    val packed = lastPacked ?: return@post
                    renderer?.setFrame(packed.rgba, packed.width, packed.height, depth, ComicPage.SIDE)
                    lastDepth = depth
                    if (aiFill && !scrollMode) scheduleAi(packed, depth)
                    notifyFrame()
                    depthFromModel = true
                    val positions = currentIndices
                    if (positions.isNotEmpty()) {
                        val done = if (spreadSize > 1) "第 ${positions.first() + 1}–${positions.last() + 1}/${pages.size} 页 · 实时立体 · $engineName"
                        else "第 ${positions.first() + 1}/${pages.size} 页 · 实时立体 · $engineName"
                        setStatus(mine, done)
                    }
                }
            } catch (e: Throwable) {
                Log.w(TAG, "depth failed: ${e.javaClass.simpleName} ${e.message?.take(120)}")
                main.post {
                    if (closed) return@post
                    liveEstimate = false
                    status = "实时 3D 不可用（${e.javaClass.simpleName}），已回退平面模式"
                }
            }
        }
    }

    // -------------------------------------------------------------- prefetch

    private fun schedulePrefetch(positions: List<Int>, spread: Int, rtl: Boolean) {
        if (pages.isEmpty()) return
        val app = jmApp
        val count = app.prefs.preloadCount.coerceIn(0, 12)
        if (!app.prefs.preload) return
        val lastSpreadStart = ((pages.size - 1) / spread) * spread
        val cur = currentIndex
        val targets = ArrayList<Int>(6)
        // next two spreads, then previous one
        for (k in 1..2) {
            val s = cur + k * spread
            val start = (s / spread) * spread
            if (start in 0..lastSpreadStart) targets.add(start)
        }
        val prev = cur - spread
        if (prev >= 0) targets.add((prev / spread) * spread)
        val limit = if (count > 0) minOf(count, 6) else targets.size
        val chosen = targets.distinct().take(limit)
        if (chosen.isEmpty()) return
        val list = pages
        val cid = chapterId
        val scr = scrambleId
        val useModel = liveEstimate && liveEstimateAvailable
        prefetchPool.execute {
            for (start in chosen) {
                if (closed || cid != chapterId || scr != scrambleId) return@execute
                val idx = positions(start, spread, list.size)
                if (idx.isEmpty()) continue
                for (i in idx) {
                    val key = cacheKey(list[i])
                    val cached = synchronized(bitmapCache) { bitmapCache[key] }
                    if (cached != null) continue
                    runCatching { loadBitmap(list[i])?.let { storeBitmap(key, it) } }
                }
                if (useModel) {
                    for (i in idx) {
                        val p = list[i]
                        val dk = sourceKey(p) + "#" + scr
                        if (synchronized(depthCache) { depthCache[dk] } != null) continue
                        runCatching {
                            val bmp = synchronized(bitmapCache) { bitmapCache[cacheKey(p)] } ?: return@runCatching
                            val map = estimateDepth(ComicPage.resampleBitmapToRgb(bmp, ComicPage.SIDE))
                            synchronized(depthCache) { depthCache[dk] = map }
                        }
                    }
                }
            }
        }
    }

    private fun positions(start: Int, spread: Int, total: Int): List<Int> {
        if (start < 0) return emptyList()
        return (0 until spread).map { start + it }.filter { it in 0 until total }
    }

    // -------------------------------------------------------------- pixels

    private fun sourceKey(p: ReaderViewModel.Page): String = when (p) {
        is ReaderViewModel.Page.Local -> "local:" + p.path
        is ReaderViewModel.Page.Remote -> "remote:${p.url}"
    }

    private fun storeBitmap(key: String, bmp: Bitmap) {
        synchronized(bitmapCache) {
            if (bitmapCache.containsKey(key)) return
            bitmapCache[key] = bmp
        }
    }

    /**
     * 缓存键。滚动模式（条漫）按像素预算解码，和整页模式的最长边解码结果不同，所以分开缓存，
     * 否则两种模式来回切会拿到对方的糊图。
     */
    private fun cacheKey(p: ReaderViewModel.Page): String {
        val base = sourceKey(p)
        return if (scrollMode) "$base#scroll" else base
    }

    private fun loadBitmap(p: ReaderViewModel.Page): Bitmap? {
        val key = cacheKey(p)
        synchronized(bitmapCache) { bitmapCache[key] }?.let { if (!it.isRecycled) return it }
        val scrolling = scrollMode
        val bmp: Bitmap? = when (p) {
            is ReaderViewModel.Page.Local -> {
                if (scrolling) {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(File(p.path).absolutePath, bounds)
                    val opts = BitmapFactory.Options().apply {
                        inSampleSize = ImageUnscrambler.sampleSizeForPixels(bounds.outWidth, bounds.outHeight, SCROLL_MAX_PIXELS)
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                    }
                    BitmapFactory.decodeFile(File(p.path).absolutePath, opts)
                } else {
                    BitmapFactory.decodeFile(File(p.path).absolutePath)?.let { fitSize(it, 1600) }
                }
            }
            is ReaderViewModel.Page.Remote -> {
                val app = jmApp
                val builder = Request.Builder().url(p.url)
                p.headers.forEach { (k, v) -> builder.header(k, v) }
                val bytes = http.newCall(builder.get().build()).execute().use { resp ->
                    if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                    resp.body?.bytes() ?: throw IOException("图片为空")
                }
                ImageUnscrambler.decodeSampled(
                    bytes = bytes,
                    maxSide = minOf(1600, app.prefs.maxImageSide),
                    maxPixels = if (scrolling) SCROLL_MAX_PIXELS else 0,
                )
            }
        }
        if (bmp != null) storeBitmap(key, bmp)
        return bmp
    }

    private fun fitSize(src: Bitmap, maxSide: Int): Bitmap {
        val m = maxOf(src.width, src.height)
        if (m <= maxSide) return src
        val s = maxSide.toFloat() / m
        val out = Bitmap.createScaledBitmap(src, (src.width * s).toInt().coerceAtLeast(1), (src.height * s).toInt().coerceAtLeast(1), true)
        if (out !== src) src.recycle()
        return out
    }

    // -------------------------------------------------------------- panels (3DGS)

    /** Current video panel mesh size in meters (width, height); used to fit generated 3DGS objects. */
    fun panelMeters(): Pair<Float, Float> {
        val aspect = if (surfaceAspect > 0f) surfaceAspect else if (widthMeters > 0f && heightMeters > 0f) widthMeters / heightMeters else 0f
        if (aspect <= 0f) return 0f to 0f
        val w = if (scrollMode) widthMeters else minOf(widthMeters, heightMeters * aspect)
        return w to (if (scrollMode) heightMeters else w / aspect)
    }

    /** Cached bitmap of the currently displayed spread for panel splitting / 3DGS. */
    private var panelPacked: ComicPagePixels? = null
    private var panelBitmap: Bitmap? = null

    /**
     * Returns (pageKey, bitmap, depth) for the current spread. The bitmap is built lazily from the
     * last published RGBA pixels (same crop the video panel shows).
     */
    fun panelPage(): Triple<String, Bitmap?, ByteArray?> {
        val packed = lastPacked ?: return Triple(currentKey, null, lastDepth)
        if (panelPacked !== packed || panelBitmap == null || panelBitmap?.isRecycled == true) {
            panelBitmap?.let { if (!it.isRecycled) it.recycle() }
            panelBitmap = bitmapFromPixels(packed)
            panelPacked = packed
        }
        return Triple(currentKey, panelBitmap, lastDepth)
    }

    private fun bitmapFromPixels(p: ComicPagePixels): Bitmap? = try {
        val n = p.width * p.height
        val pixels = IntArray(n)
        val buf = p.rgba.duplicate().order(ByteOrder.nativeOrder())
        for (i in 0 until n) {
            val o = i * 4
            val r = buf.get(o).toInt() and 255
            val g = buf.get(o + 1).toInt() and 255
            val b = buf.get(o + 2).toInt() and 255
            val a = buf.get(o + 3).toInt() and 255
            pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
        Bitmap.createBitmap(pixels, p.width, p.height, Bitmap.Config.ARGB_8888)
    } catch (e: Throwable) {
        Log.w(TAG, "bitmapFromPixels failed", e)
        null
    }

    // -------------------------------------------------------------- close

    fun close() {
        if (closed) return
        closed = true
        token++
        stripToken++
        val active = renderer
        renderer = null
        val out = surface
        surface = null
        val texture = target
        target = null
        val panelMesh = mesh
        mesh = null
        decodePool.shutdown()
        depthPool.shutdown()
        prefetchPool.shutdown()
        bandPool.shutdown()
        aiToken++
        aiPool.shutdownNow()
        val worker = aiWorker
        aiWorker = null
        if (worker != null) Thread({ runCatching { worker.close() } }, "comic-iw3-close").start()
        runCatching { runCatching { zip?.close() } }
        zip = null
        val release: () -> Unit = {
            runCatching { out?.release() }
            runCatching { texture?.close() }
            runCatching { panelMesh?.close() }
            runCatching { panel.destroy(false) }
            runCatching { synchronized(bitmapCache) { bitmapCache.clear() } }
            runCatching { synchronized(depthCache) { depthCache.clear() } }
            Unit
        }
        if (active != null) active.close { main.post(release) } else release()
    }

    private companion object {
        const val TAG = "ComicSession"
        /** AI 补洞模型（nunif iw3 LightInpaint 导出为 ONNX，含 mask_blur 与回贴）。 */
        const val IW3_MODEL_ASSET = "iw3_light_inpaint_full.onnx"
        const val CORNER_RADIUS = 0.012f
        /** 长卷的虚拟宽度（像素）。每页按这个宽度等比缩放后纵向拼接。 */
        const val STRIP_W = 1000f
        /** 还没量过尺寸的页先按这个宽高比估高。 */
        const val DEFAULT_ASPECT = 0.7f
        /** 条漫整页很占内存，位图 LRU 收小。 */
        const val SCROLL_BITMAP_LIMIT = 6
        /** 条漫整页解码的像素预算（宽×高 上限），保证长条页不会 OOM。 */
        const val SCROLL_MAX_PIXELS = 12_000_000
        /** 每次裁出的可见段按最长边 1440 上传（和整页模式同一档）。 */
        const val BAND_MAX_SIDE = 1440
        /** 可见范围之外再多预取几页，滚起来不空屏。 */
        const val PREFETCH_AHEAD = 3
        /** 某一页下载失败后，隔多久才允许重试。 */
        const val RETRY_MS = 5_000L
        const val PLACEHOLDER_BG = 0xFF24262B.toInt()
        const val PLACEHOLDER_STRIPE = 0xFF2E3138.toInt()
        const val PLACEHOLDER_TEXT = 0xFFA9AEBB.toInt()
    }
}
