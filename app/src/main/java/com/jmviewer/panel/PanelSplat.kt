package com.jmviewer.panel

import android.graphics.Bitmap
import com.jmviewer.stereo.ComicPage
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 把一个漫画面板（位图 + 该面板自己的 256×256 深度图）转换成 PICO Spatial SDK 可渲染的 3DGS PLY。
 *
 * 与 suwenyuan-beep/spatial-snap 的 save_ply / unproject 对齐的要点：
 *  - 每个采样点 = 一个 3D 高斯 (xyz / SH DC 颜色 / opacity / scale / 四元数 rot)；
 *  - 位置来自真实深度反投影：x,y = 面板平面坐标，z 由该面板自己的深度图决定（近 = 高 = z 向观察者）；
 *  - 颜色：漫图像素已经是 sRGB，直接转 SH DC `(srgb - 0.5) * 3.5449`（不要再做一次 gamma，
 *    之前「像素当 linear 再转 sRGB」会把整页洗白，这正是效果差的根因之一）；
 *  - 高斯不再是等方小球：用深度图局部的 xy 斜率算表面法线，把每个高斯的短轴转到法线方向
 *    （长轴沿表面切平面），形成贴合表面的「纸片」式高斯，翻转时有真实视差；
 *  - 不丢弃白色纸面像素（只降低一点不透明度），避免画面出现空洞；
 *  - 附带 extrinsic/intrinsic/image_size/frame/disparity/color_space/version 元数据块，
 *    结构与 spatial-snap 的 save_ply.c 保持一致。
 *
 * 约束：最多 [MAX_POINTS] 个高斯（默认 12 万，PLY 约 6.7MB），内存可控、加载快。
 */
internal object PanelSplat {

    /** 每个高斯的字节数：3(xyz)+3(SH)+1(opacity)+3(scale)+4(rot) = 14 float。 */
    private const val VERTEX_FLOATS = 14
    private const val MAX_POINTS = 160_000
    /** 浅景深：z 幅度仅 0.015（分镜短边归一化），保证文字与画面不因深度噪声被拉扯变形，仍保留轻微视差。 */
    private const val DEPTH_SCALE = 0.015f
    private const val WHITE_LUM = 244f
    /** 墨迹像素不透明度 logit（≈0.988）。 */
    private const val OPACITY_INK = 4.4f
    /** 白纸像素不透明度 logit（≈0.95）。 */
    private const val OPACITY_PAPER = 3.0f
    private const val SH0 = 3.54490770181f
    private const val DEPTH_SIDE = ComicPage.SIDE
    /** 大半径平滑：只保留低频立体起伏，去掉墨迹/文字边缘的深度悬崖。 */
    private const val SMOOTH_RADIUS = 6
    /** 表面斜率上限（约 16°）：漫画主要是纸面，轻微倾斜即可提供立体感，绝不让文字笔画翻折。 */
    private const val MAX_SLOPE = 0.28f

    /**
     * 把 [bitmap]（分镜裁剪后的位图）和 [panelDepth]（该分镜自己的 SIDE×SIDE 深度图，near = 高）
     * 转成 binary_little_endian PLY 字节数组。失败返回 null。
     */
    fun buildPly(bitmap: Bitmap, panelDepth: ByteArray?): ByteArray? {
        return try {
            build(bitmap, panelDepth)
        } catch (e: Throwable) {
            null
        }
    }

    private fun build(src: Bitmap, panelDepth: ByteArray?): ByteArray {
        val bw = src.width.coerceAtLeast(1)
        val bh = src.height.coerceAtLeast(1)
        val aspect = bw.toFloat() / bh.toFloat()
        val targetW = max(8, sqrt(MAX_POINTS.toDouble() * aspect).roundToInt())
        val targetH = max(8, sqrt(MAX_POINTS.toDouble() / aspect).roundToInt())
        val count = targetW * targetH
        val normPx = min(targetW, targetH).toFloat().coerceAtLeast(1f)

        val scaled = if (targetW == bw && targetH == bh) src
        else Bitmap.createScaledBitmap(src, targetW, targetH, true)
        val pixels = IntArray(count)
        scaled.getPixels(pixels, 0, targetW, 0, 0, targetW, targetH)
        if (scaled !== src && !scaled.isRecycled) scaled.recycle()

        // ---- 深度图重采样到采样网格（双线性），得到 0..1 的 near=高 深度 ----
        val depthN = FloatArray(count) { 0.5f }
        val dm = panelDepth
        if (dm != null && dm.size >= DEPTH_SIDE * DEPTH_SIDE) {
            val last = (DEPTH_SIDE - 1).toFloat()
            for (y in 0 until targetH) {
                val fy = (y.toFloat() / (targetH - 1).coerceAtLeast(1)) * last
                val y0 = fy.toInt().coerceIn(0, DEPTH_SIDE - 1)
                val y1 = min(DEPTH_SIDE - 1, y0 + 1)
                val wy = fy - y0.toFloat()
                for (x in 0 until targetW) {
                    val fx = (x.toFloat() / (targetW - 1).coerceAtLeast(1)) * last
                    val x0 = fx.toInt().coerceIn(0, DEPTH_SIDE - 1)
                    val x1 = min(DEPTH_SIDE - 1, x0 + 1)
                    val wx = fx - x0.toFloat()
                    val d00 = (dm[y0 * DEPTH_SIDE + x0].toInt() and 255) / 255f
                    val d10 = (dm[y0 * DEPTH_SIDE + x1].toInt() and 255) / 255f
                    val d01 = (dm[y1 * DEPTH_SIDE + x0].toInt() and 255) / 255f
                    val d11 = (dm[y1 * DEPTH_SIDE + x1].toInt() and 255) / 255f
                    val top = d00 * (1f - wx) + d10 * wx
                    val bot = d01 * (1f - wx) + d11 * wx
                    depthN[y * targetW + x] = top * (1f - wy) + bot * wy
                }
            }
        }
        // 大范围可分离盒状模糊（两次通过，O(N)）：漫画深度模型的笔画级高频噪声
        // 会让文字/线稿变成 3D 悬崖，只保留低频的「人物前景 vs 背景」起伏即可。
        val tmp = FloatArray(count)
        val blurred = FloatArray(count)
        val r = SMOOTH_RADIUS
        for (y in 0 until targetH) {
            val row = y * targetW
            var sum = 0f
            for (dx in -r..r) sum += depthN[row + (dx + targetW) % targetW]
            val span = 2 * r + 1
            for (x in 0 until targetW) {
                tmp[row + x] = sum / span
                sum += depthN[row + ((x + r + 1) % targetW)] - depthN[row + ((x - r + targetW) % targetW)]
            }
        }
        for (x in 0 until targetW) {
            var sum = 0f
            for (dy in -r..r) sum += tmp[((dy + targetH) % targetH) * targetW + x]
            val span = 2 * r + 1
            for (y in 0 until targetH) {
                blurred[y * targetW + x] = sum / span
                sum += tmp[((y + r + 1) % targetH) * targetW + x] - tmp[((y - r + targetH) % targetH) * targetW + x]
            }
        }
        System.arraycopy(blurred, 0, depthN, 0, count)

        // 极浅景深：平滑后仅保留低频前景/背景起伏，文字笔画完全贴在同一纸面上。
        val zs = FloatArray(count)
        for (i in 0 until count) {
            zs[i] = ((depthN[i] - 0.5f) * 0.5f).coerceIn(-0.25f, 0.25f) * DEPTH_SCALE
        }

        val aspectX = targetW / normPx
        val aspectY = targetH / normPx
        val cell = 1f / normPx
        // 高斯半径与采样网格严格匹配（不互相挤压导致画面波纹），厚度轴薄以保文字清晰。
        val logTan = ln(cell * 1.2f)
        val logNor = ln(cell * 0.15f)

        // ---- 头部 ----
        val head = buildString {
            append("ply\nformat binary_little_endian 1.0\n")
            append("element vertex $count\n")
            append("property float x\n")
            append("property float y\n")
            append("property float z\n")
            append("property float f_dc_0\n")
            append("property float f_dc_1\n")
            append("property float f_dc_2\n")
            append("property float opacity\n")
            append("property float scale_0\n")
            append("property float scale_1\n")
            append("property float scale_2\n")
            append("property float rot_0\n")
            append("property float rot_1\n")
            append("property float rot_2\n")
            append("property float rot_3\n")
            append("element extrinsic 16\nproperty float extrinsic\n")
            append("element intrinsic 9\nproperty float intrinsic\n")
            append("element image_size 2\nproperty uint image_size\n")
            append("element frame 2\nproperty int frame\n")
            append("element disparity 2\nproperty float disparity\n")
            append("element color_space 1\nproperty uchar color_space\n")
            append("element version 3\nproperty uchar version\n")
            append("end_header\n")
        }
        val out = ByteArrayOutputStream(head.length + count * VERTEX_FLOATS * 4 + 128)
        out.write(head.toByteArray(Charsets.US_ASCII))
        val buf = ByteBuffer.allocate(count * VERTEX_FLOATS * 4).order(ByteOrder.LITTLE_ENDIAN)

        fun zAt(x: Int, y: Int): Float =
            zs[y.coerceIn(0, targetH - 1) * targetW + x.coerceIn(0, targetW - 1)]

        val wLast = (targetW - 1).coerceAtLeast(1).toFloat()
        val hLast = (targetH - 1).coerceAtLeast(1).toFloat()
        val dispSamples = FloatArray(min(count, 4096))

        var si = 0
        for (y in 0 until targetH) {
            val py = -(y.toFloat() / hLast - 0.5f) * aspectY
            for (x in 0 until targetW) {
                val i = y * targetW + x
                val p = pixels[i]
                val r = (p shr 16) and 255
                val g = (p shr 8) and 255
                val b = p and 255
                val lum = 0.299f * r + 0.587f * g + 0.114f * b

                val px = (x.toFloat() / wLast - 0.5f) * aspectX
                val pz = zs[i]

                // 表面法线：在大步长上取差分，避免单像素噪声进入斜率。
                val sd = 4
                var dzdx = (zAt(x + sd, y) - zAt(x - sd, y)) * normPx / (2f * sd)
                var dzdy = -(zAt(x, y + sd) - zAt(x, y - sd)) * normPx / (2f * sd)
                dzdx = dzdx.coerceIn(-MAX_SLOPE, MAX_SLOPE)
                dzdy = dzdy.coerceIn(-MAX_SLOPE, MAX_SLOPE)
                var nx = -dzdx
                var ny = -dzdy
                var nz = 1f
                val inv = 1f / sqrt(nx * nx + ny * ny + nz * nz)
                nx *= inv; ny *= inv; nz *= inv

                // 把局部 +z 轴转到法线 n 的四元数（轴 = z × n，都在 xy 平面内）。
                // 平坦区域严格保持 (1,0,0,0)，避免极小的深度噪声让文字像素微旋转。
                val ax = -ny
                val ay = nx
                val len = sqrt(ax * ax + ay * ay)
                val qw: Float; val qx: Float; val qy: Float
                if (len < 0.01f) {
                    qw = 1f; qx = 0f; qy = 0f
                } else {
                    val half = 0.5f * atan2(len, nz)
                    val s = sin(half) / len
                    qw = cos(half); qx = ax * s; qy = ay * s
                }

                val opacity = if (lum >= WHITE_LUM) OPACITY_PAPER else OPACITY_INK

                buf.putFloat(px)
                buf.putFloat(py)
                buf.putFloat(pz)
                buf.putFloat((r / 255f - 0.5f) * SH0)
                buf.putFloat((g / 255f - 0.5f) * SH0)
                buf.putFloat((b / 255f - 0.5f) * SH0)
                buf.putFloat(opacity)
                buf.putFloat(logTan)
                buf.putFloat(logTan)
                buf.putFloat(logNor)
                buf.putFloat(qw)
                buf.putFloat(qx)
                buf.putFloat(qy)
                buf.putFloat(0f)

                if (si < dispSamples.size && (i and 15) == 0) {
                    dispSamples[si++] = 1f / (pz + 1.0f)
                }
            }
        }
        out.write(buf.array(), 0, buf.position())

        // ---- 元数据块（与 spatial-snap save_ply.c 对齐） ----
        val valid = dispSamples.copyOf(si)
        valid.sort()
        val dispLow = if (si > 0) valid[(si * 10 / 100).coerceIn(0, si - 1)] else 1f
        val dispHigh = if (si > 0) valid[(si * 90 / 100).coerceIn(0, si - 1)] else 1f

        val meta = ByteBuffer.allocate(16 * 4 + 9 * 4 + 2 * 4 + 2 * 4 + 2 * 4 + 1 + 3)
            .order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 16) meta.putFloat(if (i % 5 == 0) 1f else 0f)
        val f = normPx * 1.2f
        meta.putFloat(f); meta.putFloat(0f); meta.putFloat(targetW * 0.5f)
        meta.putFloat(0f); meta.putFloat(f); meta.putFloat(targetH * 0.5f)
        meta.putFloat(0f); meta.putFloat(0f); meta.putFloat(1f)
        meta.putInt(targetW); meta.putInt(targetH)
        meta.putInt(1); meta.putInt(count)
        meta.putFloat(dispLow); meta.putFloat(dispHigh)
        // color_space = 0 (sRGB)，与 spatial-snap 一致
        meta.put(0.toByte())
        meta.put(1.toByte()); meta.put(5.toByte()); meta.put(0.toByte())
        out.write(meta.array())

        return out.toByteArray()
    }
}
