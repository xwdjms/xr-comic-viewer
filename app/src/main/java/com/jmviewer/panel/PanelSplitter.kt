package com.jmviewer.panel

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * 漫画格切分（纯本地像素分析，不依赖模型）。
 *
 * 1. 在原分辨率上工作，不先缩图：几像素宽的分格线、黑色画框和扫描页的灰底都要保留。
 * 2. 只把「与纸边同色的平坦中性带」认成格间留白。判断同时看三项：中性像素比例、
 *    整行/整列方差、以及平均色是否接近由页边估出的纸底颜色。黑发、黑衣服、大面积
 *    黑色速度线、暗背景里的纯黑矩形虽然又黑又平坦，但不是纸色，不能当成分格线。
 * 3. 先剥掉页外框，再按整条横向/纵向留白递归切成矩形。每一刀都要求缝隙横跨
 *    当前整块区域；被对话框、越格插画局部挡住的缝隙不会把画格切碎。
 * 4. 过滤白边、页码等非画格区域；末尾的纸色页脚如果下面还接着成块的印刷内容，
 *    在页脚起点收住，不把页脚和画格并成一块。
 */
internal object PanelSplitter {

    data class Panel(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
    }

    // 留白：中性暗底（RGB 各通道都不高、通道差很小），行内 88% 以上是底色，亮度标准差不超过 2。
    private const val NEUTRAL_MAX = 36
    private const val NEUTRAL_CHROMA = 12
    private const val FLAT_FRACTION = 0.88
    private const val FLAT_STD = 2.0

    // 数字漫画/扫描页的格间留白通常 10~18 像素（按 1240 宽页面）。更宽或更窄的平坦段
    // 多是画框、整块暗画或页脚，不参与内部分格。仅按固定像素，不做比例缩放。
    private const val MIN_GUTTER = 10
    private const val MAX_GUTTER = 18
    private const val BG_TOLERANCE = 8.0
    private const val MAX_PEEL = 20
    private const val MIN_SIDE = 10
    private const val MIN_AREA_FRAC = 0.008
    private const val MIN_REGION_STD = 12.0
    private const val MIN_CONTRAST = 45.0
    private const val WHITE_LEVEL = 235f
    private const val FOOTER_MIN_FRAC = 0.02
    private const val TAG = "PanelSplitter"

    private data class RectI(val l: Int, val t: Int, val r: Int, val b: Int) {
        val area: Int get() = (r - l).coerceAtLeast(0) * (b - t).coerceAtLeast(0)
    }

    private data class Band(val start: Int, val end: Int)
    private data class RegionStats(val std: Double, val contrast: Double, val white: Double)

    fun split(file: File, onProgress: (Float, String) -> Unit = { _, _ -> }): List<Panel> {
        val bmp = try {
            BitmapFactory.decodeFile(file.absolutePath)
        } catch (e: Throwable) {
            null
        } ?: return emptyList()
        return try {
            split(bmp, onProgress)
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
    }

    fun split(src: Bitmap, onProgress: (Float, String) -> Unit = { _, _ -> }): List<Panel> {
        if (src.width <= 0 || src.height <= 0) return emptyList()
        val w = src.width
        val h = src.height
        val px = IntArray(w * h)
        onProgress(0.01f, "读取画面")
        src.getPixels(px, 0, w, 0, 0, w, h)
        onProgress(0.02f, "定位画面")
        return splitRgb(px, w, h, onProgress)
    }

    /** 纯像素入口，供单元测试直接喂合成页；[pixels] 为 ARGB_8888。 */
    internal fun splitRgb(
        pixels: IntArray,
        w: Int,
        h: Int,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): List<Panel> {
        if (w <= 0 || h <= 0 || pixels.size < w * h) return emptyList()
        return Analyzer(pixels, w, h, onProgress).run()
    }

    private class Profile(
        val rowNeutral: DoubleArray,
        val rowStd: DoubleArray,
        val rowMean: DoubleArray,
        val colNeutral: DoubleArray,
        val colStd: DoubleArray,
        val colMean: DoubleArray,
    )

    private class Analyzer(
        pixels: IntArray,
        val w: Int,
        val h: Int,
        private val onProgress: (Float, String) -> Unit,
    ) {
        private val lum = FloatArray(w * h)
        private val neutral = BooleanArray(w * h)
        private val bg: Double
        private val hasInk: Boolean
        private val leaves = ArrayList<RectI>()
        private val pageArea = w.toLong() * h
        private var reportAt = 0L
        private var lastStage = ""
        /** 本次递归已扫描的像素量；只用于估算进度，不参与分割判定。 */
        private var recurseWork = 0.0

        /**
         * 进度来自真实完成的扫描量，并给出当前阶段。像素总成本事先未知，
         * 所以用渐近曲线换算成 0..1；它始终单调，不会在复杂页面上算到 100% 后卡住。
         * 回调发生在切分线程，UI 负责切回主线程。
         */
        private fun report(progress: Float, stage: String, force: Boolean = false) {
            val now = System.nanoTime()
            if (!force && stage == lastStage && now - reportAt < 80_000_000L) return
            reportAt = now
            lastStage = stage
            onProgress(progress.coerceIn(0f, 1f), stage)
        }

        init {
            for (y in 0 until h) {
                val base = y * w
                for (x in 0 until w) {
                    val i = base + x
                    val p = pixels[i]
                    val r = (p shr 16) and 255
                    val g = (p shr 8) and 255
                    val b = p and 255
                    lum[i] = (r * 0.299f + g * 0.587f + b * 0.114f)
                    val mx = maxOf(r, g, b)
                    val mn = minOf(r, g, b)
                    neutral[i] = mx <= NEUTRAL_MAX && mx - mn <= NEUTRAL_CHROMA
                }
                if ((y and 15) == 0) report(0.03f + 0.11f * y / h, "分析像素")
            }
            // 以第一条有内容的行(再往下一像素)的亮度中位数作为纸底/页边底色。
            // 黑底页得到十几，白底漫画页得到二百多，均能自动适配。
            var inkRow = -1
            outer@ for (y in 0 until h) {
                val base = y * w
                for (x in 0 until w) {
                    if (lum[base + x] < 242f) {
                        inkRow = y
                        break@outer
                    }
                }
            }
            hasInk = inkRow >= 0
            if (hasInk) {
                val sy = minOf(inkRow + 1, h - 1)
                val vals = DoubleArray(w) { lum[sy * w + it].toDouble() }
                vals.sort()
                bg = if (w % 2 == 1) vals[w / 2] else (vals[w / 2 - 1] + vals[w / 2]) * 0.5
            } else {
                bg = 255.0
            }
        }

        fun run(): List<Panel> {
            if (!hasInk) return emptyList()
            var x0 = w
            var x1 = -1
            var y0 = h
            var y1 = -1
            report(0.14f, "定位画面", true)
            for (y in 0 until h) {
                val base = y * w
                for (x in 0 until w) {
                    if (lum[base + x] < 242f) {
                        if (x < x0) x0 = x
                        if (x > x1) x1 = x
                        if (y < y0) y0 = y
                        if (y > y1) y1 = y
                    }
                }
                if ((y and 15) == 0) report(0.14f + 0.08f * y / h, "定位画面")
            }
            x0 += 1
            y0 += 1
            // 与参考实现一致：右/下边界取最后一个非白像素的坐标（半开区间）。
            if (x1 <= x0 || y1 <= y0) return emptyList()

            // 逐像素剥掉页外框；只有最外侧整行/整列都是平坦中性底才前进。
            for (step in 0 until MAX_PEEL) {
                if (x1 - x0 < MIN_SIDE || y1 - y0 < MIN_SIDE) return emptyList()
                report(0.23f + 0.15f * step / MAX_PEEL, "剥离页边", true)
                val p = profile(x0, y0, x1, y1)
                when {
                    p.rowNeutral[0] >= FLAT_FRACTION && p.rowStd[0] <= FLAT_STD -> y0 += 1
                    p.colNeutral[0] >= FLAT_FRACTION && p.colStd[0] <= FLAT_STD -> x0 += 1
                    p.rowNeutral.last() >= FLAT_FRACTION && p.rowStd.last() <= FLAT_STD -> y1 -= 1
                    p.colNeutral.last() >= FLAT_FRACTION && p.colStd.last() <= FLAT_STD -> x1 -= 1
                    else -> break
                }
            }
            if (x1 - x0 < MIN_SIDE || y1 - y0 < MIN_SIDE) return emptyList()
            rec(x0, y0, x1, y1)
            report(0.81f, "校验分镜", true)
            return validateAndNormalize()
        }

        /** 计算区域每行/每列的中性像素占比、亮度均值与标准差。O(area)。 */
        private fun profile(x0: Int, y0: Int, x1: Int, y1: Int): Profile {
            val rw = x1 - x0
            val rh = y1 - y0
            val rowCount = IntArray(rh)
            val rowSum = DoubleArray(rh)
            val rowSq = DoubleArray(rh)
            val colCount = IntArray(rw)
            val colSum = DoubleArray(rw)
            val colSq = DoubleArray(rw)
            for (y in 0 until rh) {
                val base = (y0 + y) * w + x0
                val ri = y
                for (x in 0 until rw) {
                    val i = base + x
                    if (neutral[i]) {
                        rowCount[ri]++
                        colCount[x]++
                    }
                    val v = lum[i].toDouble()
                    rowSum[ri] += v
                    rowSq[ri] += v * v
                    colSum[x] += v
                    colSq[x] += v * v
                }
            }
            val rn = DoubleArray(rh)
            val rs = DoubleArray(rh)
            val rm = DoubleArray(rh)
            val cn = DoubleArray(rw)
            val cs = DoubleArray(rw)
            val cm = DoubleArray(rw)
            for (y in 0 until rh) {
                val denom = rw.toDouble()
                val mean = rowSum[y] / denom
                rm[y] = mean
                rn[y] = rowCount[y] / denom
                rs[y] = sqrt((rowSq[y] / denom - mean * mean).coerceAtLeast(0.0))
            }
            for (x in 0 until rw) {
                val denom = rh.toDouble()
                val mean = colSum[x] / denom
                cm[x] = mean
                cn[x] = colCount[x] / denom
                cs[x] = sqrt((colSq[x] / denom - mean * mean).coerceAtLeast(0.0))
            }
            return Profile(rn, rs, rm, cn, cs, cm)
        }

        /** 在 [p] 上找横跨整条区域的平坦纸色带；必须与估计的纸底同色，排除暗插画内的纯黑条。 */
        private fun gutters(frac: DoubleArray, sd: DoubleArray, mean: DoubleArray, minLen: Int, maxLen: Int): List<Band> {
            val out = ArrayList<Band>()
            var i = 0
            while (i < frac.size) {
                if (frac[i] < FLAT_FRACTION || sd[i] > FLAT_STD) {
                    i++
                    continue
                }
                val s = i
                while (i < frac.size && frac[i] >= FLAT_FRACTION && sd[i] <= FLAT_STD) i++
                val e = i
                val len = e - s
                if (len !in minLen..maxLen) continue
                var sum = 0.0
                for (k in s until e) sum += mean[k]
                if (abs(sum / len - bg) <= BG_TOLERANCE) out.add(Band(s, e))
            }
            return out
        }

        private fun rec(x0: Int, y0: Int, x1: Int, y1: Int) {
            if (x1 - x0 < MIN_SIDE || y1 - y0 < MIN_SIDE) return
            recurseWork += (x1 - x0).toLong() * (y1 - y0)
            // 递归工作量随分镜数和层级增长；ease-out 避免高估后提前停在 100%。
            val budget = (pageArea * 3.0).coerceAtLeast(1.0)
            report((0.39 + 0.39 * (1.0 - exp(-recurseWork / budget))).toFloat(), "寻找分格线")
            val p = profile(x0, y0, x1, y1)
            // 不采纳紧贴区域边缘的带：那是外框/上一刀留下的边，不是内部格缝。
            val hb = gutters(p.rowNeutral, p.rowStd, p.rowMean, MIN_GUTTER, MAX_GUTTER)
                .filter { it.start >= 1 && it.end <= p.rowNeutral.size - 1 }
            val vb = gutters(p.colNeutral, p.colStd, p.colMean, MIN_GUTTER, MAX_GUTTER)
                .filter { it.start >= 1 && it.end <= p.colNeutral.size - 1 }
            if (hb.isEmpty() && vb.isEmpty()) {
                leaves.add(RectI(x0, y0, x1, y1))
                return
            }
            if (hb.isNotEmpty()) {
                var prev = 0
                for (b in hb) {
                    if (b.start - prev > 1) rec(x0, y0 + prev, x1, y0 + b.start)
                    prev = b.end
                }
                rec(x0, y0 + prev, x1, y1)
            } else {
                var prev = 0
                for (b in vb) {
                    if (b.start - prev > 1) rec(x0 + prev, y0, x0 + b.start, y1)
                    prev = b.end
                }
                rec(x0 + prev, y0, x1, y1)
            }
        }

        private fun regionStats(x0: Int, y0: Int, x1: Int, y1: Int): RegionStats {
            val hist = IntArray(256)
            var whites = 0
            var sum = 0.0
            var sq = 0.0
            var n = 0
            for (y in y0 until y1) {
                val base = y * w
                for (x in x0 until x1) {
                    val v = lum[base + x]
                    if (v > WHITE_LEVEL) whites++
                    sum += v
                    sq += v.toDouble() * v
                    val bin = v.toInt().coerceIn(0, 255)
                    hist[bin]++
                    n++
                }
            }
            if (n == 0) return RegionStats(0.0, 0.0, 0.0)
            val mean = sum / n
            val std = sqrt((sq / n - mean * mean).coerceAtLeast(0.0))
            return RegionStats(std, percentile(hist, n, 0.95) - percentile(hist, n, 0.05), whites.toDouble() / n)
        }

        private fun percentile(hist: IntArray, n: Int, q: Double): Double {
            val rank = q * (n - 1)
            var acc = 0
            val target = rank.toInt()
            var value = 0.0
            for (v in 0..255) {
                if (hist[v] == 0) continue
                if (acc + hist[v] > target) {
                    value = v.toDouble()
                    break
                }
                acc += hist[v]
            }
            return value
        }

        private fun validateAndNormalize(): List<Panel> {
            val pageArea = w.toDouble() * h.toDouble()
            val out = ArrayList<Panel>()
            val totalLeaves = leaves.size.coerceAtLeast(1)
            for ((leafIndex, leaf) in leaves.withIndex()) {
                report(0.82f + 0.13f * leafIndex / totalLeaves, "校验分镜", true)
                val x0 = leaf.l
                val y0 = leaf.t
                val x1 = leaf.r
                val y1 = leaf.b
                val p = profile(x0, y0, x1, y1)
                var bottom = y1
                // 页脚：面积较大的平坦纸底带（比普通格缝更厚），并且它下面仍有带层次的画面。
                // 在前者起点收笔；若纸带只是画面尾部的小暗边、后面没有内容，则保留整格。
                var i = 0
                while (i < p.rowNeutral.size) {
                    val ok = p.rowNeutral[i] >= FLAT_FRACTION && p.rowStd[i] <= FLAT_STD && abs(p.rowMean[i] - bg) <= BG_TOLERANCE
                    if (!ok) {
                        i++
                        continue
                    }
                    val s = i
                    while (i < p.rowNeutral.size) {
                        val ok2 = p.rowNeutral[i] >= FLAT_FRACTION && p.rowStd[i] <= FLAT_STD && abs(p.rowMean[i] - bg) <= BG_TOLERANCE
                        if (!ok2) break
                        i++
                    }
                    val e = i
                    if (e - s > MAX_GUTTER && p.rowNeutral.size - e >= h * FOOTER_MIN_FRAC) {
                        if (regionStats(x0, y0 + e, x1, y1).std > MIN_REGION_STD) {
                            bottom = y0 + s
                            break
                        }
                    }
                }
                val area = (x1 - x0).toLong() * (bottom - y0).toLong()
                if (area < pageArea * MIN_AREA_FRAC) continue
                val stats = regionStats(x0, y0, x1, bottom)
                if (stats.std <= MIN_REGION_STD || stats.contrast <= MIN_CONTRAST) continue
                // 大面积几乎纯白的空页边/留白格，不是可阅读的画面。
                if (stats.white > 0.90 && area > pageArea * 0.04) continue
                out.add(
                    Panel(
                        left = x0.toFloat() / w,
                        top = y0.toFloat() / h,
                        right = x1.toFloat() / w,
                        bottom = bottom.toFloat() / h,
                    )
                )
            }
            report(0.96f, "整理阅读顺序", true)
            val sorted = sortReadingOrder(out)
            report(0.99f, "分镜计算完成", true)
            return sorted
        }
    }

    /**
     * 阅读顺序：日漫从右上开始。先按顶边把同一排的格聚在一起（顶边有明显上下错位但同排的也允许），
     * 排内从右到左，再从上到下。对通栏下格、错落上格都稳定。
     */
    private fun sortReadingOrder(list: List<Panel>): List<Panel> {
        if (list.size <= 1) return list
        val sorted = list.sortedBy { it.top }
        val rows = ArrayList<MutableList<Panel>>()
        for (p in sorted) {
            val last = rows.lastOrNull()
            // 同一排必须和这一排已有格有实质纵向重叠。只隔一条格缝(顶边错开一点)不算同排：
            // 否则「上左右两格 + 下通栏」会把下格并进上排，排内按 right 排序后顺序就乱了。
            val canJoin = last != null && last.all { other ->
                val ov = minOf(other.bottom, p.bottom) - maxOf(other.top, p.top)
                ov > minOf(other.height, p.height) * 0.35f
            }
            if (last != null && canJoin) last.add(p) else rows.add(mutableListOf(p))
        }
        val out = ArrayList<Panel>(list.size)
        for (row in rows) out.addAll(row.sortedByDescending { it.right })
        return out
    }
}
