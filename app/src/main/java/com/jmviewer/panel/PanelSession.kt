package com.jmviewer.panel

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.jmviewer.JMApp
import com.jmviewer.content.SplatBounds
import com.jmviewer.content.SplatPayload
import com.jmviewer.content.measureSplatBounds
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min
import kotlinx.coroutines.runBlocking

/**
 * 分镜切分 + SHARP 3DGS 生成。
 *
 * 阅读窗口只负责选框和显示计算进度。生成的 PLY 交给 [onSplatGenerated]；阅读器
 * 用它打开独立的 Splat 窗口。本类不再创建任何高斯/投影实体，因此阅读页的平面
 * 或实时立体画面不可能遮挡点云。
 */
internal class PanelSession(context: Context) {
    private val appContext = context.applicationContext
    private val pool: ExecutorService = Executors.newSingleThreadExecutor()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    @Volatile private var closed = false
    @Volatile private var splitVersion = 0
    @Volatile private var splatVersion = 0
    private var currentKey = ""
    private var currentBitmap: Bitmap? = null

    /** 分镜框开关。 */
    var splitting by mutableStateOf(false)
        private set

    /** 当前画面的分镜（归一化矩形）。 */
    var panels by mutableStateOf<List<PanelSplitter.Panel>>(emptyList())
        private set

    var splitBusy by mutableStateOf(false)
        private set

    /** 0..1，由实际扫描像素量换算，并附带当前阶段。 */
    var splitProgress by mutableFloatStateOf(0f)
        private set

    /** 选中的分镜序号（-1 = 未选）。 */
    var selected by mutableIntStateOf(-1)
        private set

    var status by mutableStateOf("")
        internal set

    var splatBusy by mutableStateOf(false)
        private set

    /** 0..1，QNN 原生前向的真实阶段进度 + 后处理。 */
    var splatProgress by mutableFloatStateOf(0f)
        private set

    /**
     * PLY 已生成时在主线程回调。返回 true 表示新窗口已接收文件的所有权；
     * 返回 false 则生成器删除临时 PLY，并在状态中显示打开失败。
     */
    var onSplatGenerated: ((SplatPayload) -> Boolean)? = null

    fun toggle(on: Boolean, key: String, bitmap: Bitmap?) {
        splitting = on
        if (!on) {
            splitVersion++
            splatVersion++
            splitBusy = false
            splitProgress = 0f
            splatBusy = false
            splatProgress = 0f
            currentKey = ""
            currentBitmap = null
            selected = -1
            status = ""
            return
        }
        currentKey = key
        currentBitmap = bitmap
        selected = -1
        runSplit()
    }

    /** 当前画面变化（翻页/换章/跨页）时同步图像；换页后旧分镜及旧任务立即失效。 */
    fun onPage(key: String, bitmap: Bitmap?, enabled: Boolean) {
        if (key != currentKey) {
            splitVersion++
            splatVersion++
            currentKey = key
            currentBitmap = bitmap
            panels = emptyList()
            selected = -1
            splitBusy = false
            splitProgress = 0f
            splatBusy = false
            splatProgress = 0f
            status = if (enabled) "正在切分分镜…" else ""
        } else {
            currentBitmap = bitmap
        }
        if (enabled && panels.isEmpty() && !splitBusy && bitmap != null) runSplit()
    }

    private fun runSplit() {
        val bitmap = currentBitmap ?: run {
            panels = emptyList()
            splitBusy = false
            status = "当前页尚未加载完成"
            return
        }
        val key = currentKey
        val version = ++splitVersion
        splitBusy = true
        splitProgress = 0f
        panels = emptyList()
        selected = -1
        status = "正在切分分镜…"
        pool.execute {
            try {
                val list = PanelSplitter.split(bitmap) { p, stage ->
                    if (closed) return@split
                    val value = p.coerceIn(0f, 1f)
                    main.post {
                        if (!closed && splitBusy && version == splitVersion && key == currentKey) {
                            splitProgress = value.coerceAtLeast(splitProgress)
                            status = "正在切分分镜 · $stage ${(splitProgress * 100).toInt()}%"
                        }
                    }
                }
                main.post {
                    if (closed || version != splitVersion || key != currentKey) return@post
                    panels = list
                    splitBusy = false
                    splitProgress = 0f
                    status = if (list.isEmpty()) "没有识别到分镜" else "识别到 ${list.size} 个分镜，单击一个生成 3DGS"
                }
            } catch (e: Throwable) {
                Log.w(TAG, "split failed", e)
                main.post {
                    if (closed || version != splitVersion || key != currentKey) return@post
                    splitBusy = false
                    splitProgress = 0f
                    status = "切分失败：${e.message?.take(40)}"
                }
            }
        }
    }

    /** 点击归一化坐标 (u,v)，返回命中的分镜序号，未命中 -1。 */
    fun hit(u: Float, v: Float): Int {
        val list = panels
        for (i in list.indices.reversed()) {
            val p = list[i]
            if (u >= p.left && u <= p.right && v >= p.top && v <= p.bottom) return i
        }
        return -1
    }

    /** 单击分镜框：生成 3DGS。返回 true 表示点击已被处理。 */
    fun tap(u: Float, v: Float): Boolean {
        if (!splitting) return false
        val i = hit(u, v)
        if (i < 0) return false
        makeSplat(i)
        return true
    }

    /**
     * 把 SpatialView 内的像素坐标映射到当前页机密度的归一化坐标。
     * 画面按位图 aspect 等比居中，与 ComicSession 的贴图方式保持一致。
     */
    fun tapAt(x: Float, y: Float, boxWidth: Float, boxHeight: Float): Boolean {
        if (!splitting || boxWidth <= 0f || boxHeight <= 0f) return false
        val bmp = currentBitmap ?: return false
        val picAspect = bmp.width.toFloat() / bmp.height.coerceAtLeast(1)
        val boxAspect = boxWidth / boxHeight
        val pw: Float
        val ph: Float
        if (boxAspect > picAspect) { ph = boxHeight; pw = boxHeight * picAspect }
        else { pw = boxWidth; ph = boxWidth / picAspect }
        val u = (x - (boxWidth - pw) * 0.5f) / pw.coerceAtLeast(1f)
        val v = (y - (boxHeight - ph) * 0.5f) / ph.coerceAtLeast(1f)
        if (u < 0f || u > 1f || v < 0f || v > 1f) return false
        return tap(u, v)
    }

    fun makeSplat(index: Int) {
        val p = panels.getOrNull(index) ?: return
        val bitmap = currentBitmap ?: return
        if (splatBusy) return
        val key = currentKey
        val version = ++splatVersion
        selected = index
        splatBusy = true
        splatProgress = 0.04f
        status = "3DGS（分镜 ${index + 1}）：准备分镜图…"
        pool.execute {
            var inputFile: File? = null
            var outputFile: File? = null
            var watcher: Thread? = null
            try {
                val crop = cropPanel(bitmap, p) ?: throw IllegalStateException("分镜裁剪失败")
                val dir = File(appContext.cacheDir, "sharp_panel_input").apply { mkdirs() }
                val inp = File(dir, "panel_${System.nanoTime()}.png")
                inputFile = inp
                val wrote = try {
                    inp.outputStream().use { crop.compress(Bitmap.CompressFormat.PNG, 100, it) }
                } finally {
                    if (crop !== bitmap && !crop.isRecycled) crop.recycle()
                }
                if (!wrote || inp.length() < 64L) throw IllegalStateException("分镜导出失败")
                if (!isCurrent(version, key)) return@execute

                main.post { if (isCurrent(version, key)) status = "3DGS（分镜 ${index + 1}）：初始化 HTP…" }
                val pipeline = JMApp.instance.sharpPipeline
                val done = AtomicBoolean(false)
                watcher = Thread({
                    while (!done.get() && !closed) {
                        val st = pipeline.uiState.value
                        val stage = st.currentStage
                        val qnnProgress = st.progress.coerceIn(0f, 1f)
                        main.post {
                            if (isCurrent(version, key) && splatBusy) {
                                // QNN 的 progress 本身就是全流程累计值；取最大值防阶段切换时回退。
                                splatProgress = maxOf(splatProgress, 0.05f + 0.65f * qnnProgress)
                                status = "SHARP 3DGS（分镜 ${index + 1}）：$stage ${(qnnProgress * 100).toInt()}%"
                            }
                        }
                        try { Thread.sleep(150) } catch (_: InterruptedException) { break }
                    }
                }, "sharp-progress").apply { isDaemon = true }
                watcher.start()
                val result = runBlocking {
                    pipeline.convertPhoto(
                        photoFile = inp,
                        optimizePly = true,
                        saveDirectly = true,
                        buildMeshCaches = false,
                    )
                }
                done.set(true)
                val ply = result.getOrElse { err ->
                    throw IllegalStateException(err.message ?: "SHARP 推理失败", err)
                }
                outputFile = ply
                if (!ply.exists() || ply.length() < 256L) throw IllegalStateException("SHARP 未生成有效 PLY")
                if (!isCurrent(version, key)) return@execute

                main.post {
                    if (isCurrent(version, key)) {
                        splatProgress = maxOf(splatProgress, 0.73f)
                        status = "3DGS（分镜 ${index + 1}）：分析高斯点云范围…"
                    }
                }
                val bounds = computeSharpBounds(ply)
                main.post {
                    if (isCurrent(version, key)) {
                        splatProgress = maxOf(splatProgress, 0.88f)
                        status = "3DGS（分镜 ${index + 1}）：准备独立 3D 窗口…"
                    }
                }
                val payload = SplatPayload(ply, bounds, index)
                main.post {
                    if (!isCurrent(version, key)) {
                        runCatching { ply.delete() }
                        return@post
                    }
                    val accepted = runCatching { onSplatGenerated?.invoke(payload) ?: false }
                        .onFailure { Log.w(TAG, "open independent splat window failed", it) }
                        .getOrDefault(false)
                    splatBusy = false
                    splatProgress = 0f
                    if (accepted) {
                        status = "3DGS 已生成（分镜 ${index + 1}，${ply.length() / 1024} KB，${bounds.vertexCount} 点）· 独立窗口加载中"
                    } else {
                        runCatching { ply.delete() }
                        selected = -1
                        status = "3DGS 已生成，但未能打开独立 3D 窗口"
                    }
                }
            } catch (e: Throwable) {
                Log.w(TAG, "splat failed", e)
                runCatching { outputFile?.delete() }
                main.post {
                    if (!closed && version == splatVersion) {
                        splatBusy = false
                        splatProgress = 0f
                        selected = -1
                        status = "3DGS 生成失败：${e.message?.take(60) ?: "未知错误"}"
                    }
                }
            } finally {
                watcher?.interrupt()
                runCatching { inputFile?.delete() }
            }
        }
    }

    private fun isCurrent(version: Int, key: String): Boolean =
        !closed && version == splatVersion && key == currentKey

    private fun cropPanel(full: Bitmap, p: PanelSplitter.Panel): Bitmap? {
        val w = full.width
        val h = full.height
        val left = (p.left * w).toInt().coerceIn(0, w - 1)
        val top = (p.top * h).toInt().coerceIn(0, h - 1)
        val right = (p.right * w).toInt().coerceIn(left + 1, w)
        val bottom = (p.bottom * h).toInt().coerceIn(top + 1, h)
        return try {
            Bitmap.createBitmap(full, left, top, right - left, bottom - top)
        } catch (e: Throwable) {
            null
        }
    }

    /**
     * 采样 PLY 顶点的 XYZ，得到三维包围盒中心/半径和近景投影尺寸。
     * 独立窗口用它把点云整体放到窗口前方并围绕中心旋转，而不是只适配一张平面矩形。
     */
    private fun computeSharpBounds(plyFile: File): SplatBounds {
        val fallback = SplatBounds(1f, 0f, 0f, 2f, 2f, 0, 0L, zFar = 2f, radius = 1.5f)
        return try {
            RandomAccessFile(plyFile, "r").use { raf ->
                val headerMax = minOf(32768L, raf.length()).toInt()
                val headerBytes = ByteArray(headerMax)
                raf.readFully(headerBytes)
                val headerText = String(headerBytes, Charsets.ISO_8859_1)
                val marker = headerText.indexOf("end_header")
                if (marker < 0) return fallback
                var bodyStart = marker + "end_header".length
                while (bodyStart < headerText.length && (headerText[bodyStart] == '\r' || headerText[bodyStart] == '\n')) bodyStart++
                val dataOffset = bodyStart.toLong()
                var vertexCount = 0
                var strideBytes = 0
                var inVertex = false
                for (rawLine in headerText.substring(0, marker).lineSequence()) {
                    val line = rawLine.trim()
                    if (line.startsWith("element ")) {
                        inVertex = line.startsWith("element vertex ")
                        if (inVertex) vertexCount = line.removePrefix("element vertex ").trim().toIntOrNull() ?: 0
                    } else if (inVertex && line.startsWith("property ")) {
                        val parts = line.split(Regex("\\s+"))
                        if (parts.size >= 3 && parts[1] != "list") {
                            strideBytes += when (parts[1]) {
                                "float", "float32", "int", "int32", "uint", "uint32" -> 4
                                "double", "float64" -> 8
                                "short", "int16", "ushort", "uint16" -> 2
                                "uchar", "uint8", "char", "int8" -> 1
                                else -> 4
                            }
                        }
                    }
                }
                if (strideBytes < 12) strideBytes = 56
                if (vertexCount <= 0) vertexCount = ((raf.length() - dataOffset) / strideBytes).toInt()
                if (vertexCount <= 0) return fallback
                val step = maxOf(1, vertexCount / 2000)
                val cap = (vertexCount + step - 1) / step
                val xs = FloatArray(cap)
                val ys = FloatArray(cap)
                val zs = FloatArray(cap)
                val xyz = ByteArray(12)
                val bb = ByteBuffer.wrap(xyz).order(ByteOrder.LITTLE_ENDIAN)
                var m = 0
                var idx = 0L
                while (idx < vertexCount && m < cap) {
                    val pos = dataOffset + idx * strideBytes
                    if (pos + 12L > raf.length()) break
                    raf.seek(pos)
                    raf.readFully(xyz)
                    bb.rewind()
                    val x = bb.float
                    val y = bb.float
                    val z = bb.float
                    if (x.isFinite() && y.isFinite() && z.isFinite() && z > 1e-4f) {
                        xs[m] = x; ys[m] = y; zs[m] = z; m++
                    }
                    idx += step
                }
                if (m == 0) return fallback
                measureSplatBounds(xs, ys, zs, m, vertexCount, plyFile.length())
            }
        } catch (e: Throwable) {
            Log.w(TAG, "computeSharpBounds failed", e)
            fallback
        }
    }

    /** 分镜框关闭或换页时清除选择；后台结果通过版本号失效，不会弹出陈旧窗口。 */
    fun clearSplat() {
        splatVersion++
        splatBusy = false
        splatProgress = 0f
        selected = -1
        status = if (splitting) "点击一个分镜生成 3DGS" else ""
    }

    fun close() {
        if (closed) return
        closed = true
        splitVersion++
        splatVersion++
        pool.shutdownNow()
        currentBitmap = null
        onSplatGenerated = null
    }

    private companion object { const val TAG = "PanelSession" }
}
