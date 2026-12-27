package com.jmviewer.stereo

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Arrays
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * IW3 风格的前向深度熔接（forward splatting）以及补洞前后的降采样/回贴工具。
 *
 * 原来的 GPU 着色器是「逆向」采样：屏幕上的每个像素去原图里找颜色，深度不连续处只会把
 * 前景/背景拉成橡皮筋，不会产生真正的遮挡洞。这里改成 IW3 的做法：每个源像素按深度
 * 平移到左/右眼的落点（就近覆盖，近处 z 更大者胜出），没有被任何源像素落到的格子就是
 * 遮挡洞（disocclusion hole），交给 AI inpainting 去补。
 *
 * 纯 JVM（不依赖 Android），可以在单元测试里直接跑。
 */
internal object Iw3Warp {

    private const val OPAQUE = -0x1000000 // 0xFF000000
    private const val OPAQUE_BLACK = OPAQUE

    /** 一只眼的熔接结果：rgb 为 RGBA（R 在低字节）的打包 int；holes[i] != 0 表示该像素是洞。 */
    class Eye(val rgb: IntArray, val holes: ByteArray, var holeCount: Int)

    /** RGBA little-endian 字节 -> 打包 int（R 低字节）。入参缓冲区只读，不改它的 position。 */
    fun toInts(rgba: ByteBuffer): IntArray {
        val buf = rgba.duplicate()
        buf.rewind()
        val out = IntArray(buf.remaining() / 4)
        buf.order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(out)
        return out
    }

    private fun smoothstep(e0: Float, e1: Float, x: Float): Float {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private class RowBuf(w: Int) {
        val zF = FloatArray(w)
        val zC = FloatArray(w)
        val wF = FloatArray(w)
        val wC = FloatArray(w)
        val cF = IntArray(w)
        val cC = IntArray(w)
    }

    /**
     * 同时算左右眼。视差/边缘衰减曲线与原 GPU 着色器一致：
     *   zn = 深度 [0,1]（近 = 大）
     *   z  = (zn-.5) * smoothstep(0,.11,|zn-.5|) * (z<0 ? .65 : 1)
     *   左眼 dest = x + z*S*fade；右眼 dest = x - z*S*fade（S = stereoDisparity*scale*W）
     */
    fun warp(src: IntArray, w: Int, h: Int, depth: ByteArray, side: Int, options: StereoOptions): Pair<Eye, Eye> {
        val n = w * h
        val left = Eye(IntArray(n), ByteArray(n), 0)
        val right = Eye(IntArray(n), ByteArray(n), 0)
        val maxShift = stereoDisparity(options.strength, options.reverse) * options.scale * w
        val vFade = options.verticalFade.coerceIn(0f, 1f)
        val zRow = FloatArray(w)
        val buf = RowBuf(w)
        val neg = -Float.MAX_VALUE
        for (y in 0 until h) {
            val v = (y + 0.5f) / h
            val ty = v * side - 0.5f
            val iy = if (ty >= 0f) ty.toInt() else ty.toInt() - 1
            val fy = ty - iy
            val ya = iy.coerceIn(0, side - 1)
            val yb = (iy + 1).coerceIn(0, side - 1)
            val rowA = ya * side
            val rowB = yb * side
            val borderY = minOf(v, 1f - v)
            // 原着色器 mix(1., border.y, verticalFade)：整页模式上下边缘也衰减，滚动模式（0）不衰减。
            val vertical = 1f + (borderY - 1f) * vFade
            for (x in 0 until w) {
                val u = (x + 0.5f) / w
                val tx = u * side - 0.5f
                val ix = if (tx >= 0f) tx.toInt() else tx.toInt() - 1
                val fx = tx - ix
                val xa = ix.coerceIn(0, side - 1)
                val xb = (ix + 1).coerceIn(0, side - 1)
                val d00 = depth[rowA + xa].toInt() and 255
                val d01 = depth[rowA + xb].toInt() and 255
                val d10 = depth[rowB + xa].toInt() and 255
                val d11 = depth[rowB + xb].toInt() and 255
                val top = d00 + (d01 - d00) * fx
                val bot = d10 + (d11 - d10) * fx
                val zn = (top + (bot - top) * fy) / 255f
                val borderX = minOf(u, 1f - u)
                val edge = minOf(borderX, vertical)
                var z = zn - .5f
                z *= smoothstep(0f, .11f, abs(z)) * (if (z < 0f) .65f else 1f)
                zRow[x] = z * smoothstep(.01f, .09f, edge) * maxShift
            }
            left.holeCount += splatRow(zRow, src, y, w, +1f, left, buf, neg)
            right.holeCount += splatRow(zRow, src, y, w, -1f, right, buf, neg)
        }
        return left to right
    }

    /**
     * 一行的前向 splat：
     * IW3 的 ordered_index_copy 按深度升序逐个覆盖写入，后写的（更近的）留在目标格子上。
     * 这里等价地给每个目标格子记录「目前写入过的最大 z」。floor 落点和 ceil 落点各有一份
     * 记录（颜色 + 权重），最后按权重混合两份；两份都没有 = 洞。
     */
    private fun splatRow(zRow: FloatArray, src: IntArray, y: Int, w: Int, sign: Float, out: Eye, buf: RowBuf, neg: Float): Int {
        val zF = buf.zF
        val zC = buf.zC
        val wF = buf.wF
        val wC = buf.wC
        val cF = buf.cF
        val cC = buf.cC
        Arrays.fill(zF, neg)
        Arrays.fill(zC, neg)
        val srcRow = y * w
        val maxX = w - 1
        for (x in 0 until w) {
            val z = zRow[x]
            val xf = x + sign * z
            if (xf < 0f || xf > maxX) continue
            val i0 = xf.toInt()
            val f = xf - i0
            val c = src[srcRow + x]
            if (z >= zF[i0]) {
                zF[i0] = z
                wF[i0] = 1f - f
                cF[i0] = c
            }
            val i1 = i0 + 1
            if (f > 1e-5f && i1 < w && z >= zC[i1]) {
                zC[i1] = z
                wC[i1] = f
                cC[i1] = c
            }
        }
        var holes = 0
        val dst = out.rgb
        val hole = out.holes
        for (j in 0 until w) {
            val a = zF[j] != neg
            val b = zC[j] != neg
            val c: Int
            if (!a && !b) {
                dst[srcRow + j] = OPAQUE_BLACK
                hole[srcRow + j] = 1
                holes++
                continue
            } else if (a && b) {
                val w0 = wF[j]
                val w1 = wC[j]
                val inv = 1f / (w0 + w1)
                val c0 = cF[j]
                val c1 = cC[j]
                val r = (((c0 and 255) * w0 + (c1 and 255) * w1) * inv + .5f).toInt()
                val g = ((((c0 shr 8) and 255) * w0 + ((c1 shr 8) and 255) * w1) * inv + .5f).toInt()
                val bl = ((((c0 shr 16) and 255) * w0 + ((c1 shr 16) and 255) * w1) * inv + .5f).toInt()
                c = r or (g shl 8) or (bl shl 16) or OPAQUE
            } else if (a) {
                c = cF[j]
            } else {
                c = cC[j]
            }
            dst[srcRow + j] = (c and 0x00FFFFFF) or OPAQUE
        }
        return holes
    }

    // ------------------------------------------------------------------ inpaint 前后的缩放

    /** LightInpaint 的输入：CHW float [0,1] 图像（洞处为黑）与 HW float {0,1} 掩码。 */
    class LowRes(val w: Int, val h: Int, val image: FloatArray, val mask: FloatArray)

    /** 模型输入尺寸：64 的倍数，长边约等于 maxSide（模型是窗口注意力，要求 64 对齐）。 */
    fun modelSize(w: Int, h: Int, maxSide: Int): IntArray {
        val s = minOf(1f, maxSide.toFloat() / maxOf(w, h))
        val tw = (w * s / 64f).roundToInt().coerceAtLeast(1) * 64
        val th = (h * s / 64f).roundToInt().coerceAtLeast(1) * 64
        return intArrayOf(tw, th)
    }

    /**
     * 把一只眼的熔接结果降采样到模型分辨率（区域平均，只平均非洞像素，避免把洞的黑色混进去）。
     * 一个低分辨率格子里只要包含洞像素，mask 就记 1。
     */
    fun downsample(eye: Eye, w: Int, h: Int, tw: Int, th: Int): LowRes {
        val plane = tw * th
        val img = FloatArray(3 * plane)
        val mask = FloatArray(plane)
        for (ty in 0 until th) {
            val sy0 = (ty.toLong() * h / th).toInt()
            val sy1 = maxOf(sy0 + 1, ((ty + 1).toLong() * h / th).toInt()).coerceAtMost(h)
            for (tx in 0 until tw) {
                val sx0 = (tx.toLong() * w / tw).toInt()
                val sx1 = maxOf(sx0 + 1, ((tx + 1).toLong() * w / tw).toInt()).coerceAtMost(w)
                var rs = 0L
                var gs = 0L
                var bs = 0L
                var cnt = 0
                var holes = 0
                for (y in sy0 until sy1) {
                    val row = y * w
                    for (x in sx0 until sx1) {
                        val p = row + x
                        if (eye.holes[p].toInt() != 0) {
                            holes++
                            continue
                        }
                        val c = eye.rgb[p]
                        rs += c and 255
                        gs += (c shr 8) and 255
                        bs += (c shr 16) and 255
                        cnt++
                    }
                }
                val idx = ty * tw + tx
                if (cnt > 0) {
                    val f = 1f / (cnt * 255f)
                    img[idx] = rs * f
                    img[plane + idx] = gs * f
                    img[2 * plane + idx] = bs * f
                }
                mask[idx] = if (holes > 0) 1f else 0f
            }
        }
        return LowRes(tw, th, img, mask)
    }

    /**
     * 把模型输出（CHW float [0,1]）双线性放大回原分辨率；只有原来的洞像素采用补全结果，
     * 其余像素保持前向熔接出来的原样。
     */
    fun composite(eye: Eye, w: Int, h: Int, tw: Int, th: Int, filled: FloatArray): IntArray {
        val res = IntArray(w * h)
        val plane = tw * th
        val maxY = (th - 1).toFloat()
        val maxX = (tw - 1).toFloat()
        for (y in 0 until h) {
            val fy = (((y + .5f) * th / h) - .5f).coerceIn(0f, maxY)
            val y0 = fy.toInt()
            val y1 = minOf(y0 + 1, th - 1)
            val ay = fy - y0
            val row = y * w
            for (x in 0 until w) {
                val p = row + x
                if (eye.holes[p].toInt() == 0) {
                    res[p] = eye.rgb[p]
                    continue
                }
                val fx = (((x + .5f) * tw / w) - .5f).coerceIn(0f, maxX)
                val x0 = fx.toInt()
                val x1 = minOf(x0 + 1, tw - 1)
                val ax = fx - x0
                val i00 = y0 * tw + x0
                val i01 = y0 * tw + x1
                val i10 = y1 * tw + x0
                val i11 = y1 * tw + x1
                var r = 0
                var g = 0
                var b = 0
                for (c in 0 until 3) {
                    val off = c * plane
                    val v0 = filled[off + i00] + (filled[off + i01] - filled[off + i00]) * ax
                    val v1 = filled[off + i10] + (filled[off + i11] - filled[off + i10]) * ax
                    val v = (v0 + (v1 - v0) * ay).coerceIn(0f, 1f)
                    val q = (v * 255f + .5f).toInt()
                    if (c == 0) r = q else if (c == 1) g = q else b = q
                }
                res[p] = r or (g shl 8) or (b shl 16) or OPAQUE
            }
        }
        return res
    }
}
