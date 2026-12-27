package com.jmviewer.panel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin

/** JVM 回归：直接给 PanelSplitter 喂 ARGB 像素，不需要设备或 Android Bitmap 实现。 */
class PanelSplitterTest {

    private fun page(w: Int = 1240, h: Int = 1754): IntArray = IntArray(w * h) { rgb(250, 250, 250) }

    private fun rgb(r: Int, g: Int, b: Int): Int = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    /** 有亮暗层次和非中性色的画面，模拟插画/照片；不是可由留白检测误吃的整块平色。 */
    private fun fillArt(px: IntArray, w: Int, x0: Int, y0: Int, x1: Int, y1: Int, seed: Int) {
        for (y in y0 until y1) for (x in x0 until x1) {
            val wave = sin(x * 0.061 + y * 0.017 + seed) + 0.6 * sin(x * 0.027 - y * 0.091 + seed * 2)
            val band = ((x / 19 + y / 43 + seed) % 5) * 14
            val g = (112 + wave * 55 + band).toInt().coerceIn(38, 228)
            val r = (g + 15 + seed * 7).coerceIn(0, 255)
            val b = (g - 11 + seed * 3).coerceIn(0, 255)
            px[y * w + x] = rgb(r, g, b)
        }
    }

    private fun drawFrame(px: IntArray, w: Int, bg: Int = rgb(16, 16, 18)) {
        for (y in 40 until 1715) for (x in 40 until 1200) px[y * w + x] = bg
    }

    @Test
    fun rightLeftBottomThreePanels_stayThree_andKeepReadingOrder() {
        val w = 1240
        val h = 1754
        val px = page(w, h)
        drawFrame(px, w)
        // 上左、上右（中间 14px 竖格缝），下通栏（上排与下格间 14px 横格缝）。
        fillArt(px, w, 46, 46, 560, 760, 1)
        fillArt(px, w, 574, 46, 1200, 760, 2)
        fillArt(px, w, 46, 774, 1200, 1715, 3)

        val panels = PanelSplitter.splitRgb(px, w, h)
        assertEquals("左右上格 + 下通栏应恰好三格", 3, panels.size)
        val expect = listOf(
            // 日漫：右上 → 左上 → 下格。
            floatArrayOf(574f / w, 46f / h, 1199f / w, 760f / h),
            floatArrayOf(46f / w, 46f / h, 560f / w, 760f / h),
            // 下格画面一直铺到页底外框；外框本身是暗色页边，不缩画格。
            floatArrayOf(46f / w, 774f / h, 1199f / w, 1714f / h),
        )
        for (i in 0 until 3) {
            val p = panels[i]
            val actual = floatArrayOf(p.left, p.top, p.right, p.bottom)
            for (k in 0 until 4) assertTrue("panel $i edge $k actual=${actual[k]} expected=${expect[i][k]}", abs(actual[k] - expect[i][k]) < 0.004f)
        }
    }

    @Test
    fun blackArtStripesAndPageFooter_doNotSplitOrStretchPanels() {
        val w = 1240
        val h = 1754
        val px = page(w, h)
        drawFrame(px, w)
        fillArt(px, w, 46, 46, 600, 600, 1)
        fillArt(px, w, 614, 46, 1196, 600, 2)
        fillArt(px, w, 46, 614, 1196, 1120, 3)
        fillArt(px, w, 46, 1134, 1196, 1500, 4)
        // 暗插画内的纯黑中性竖条：颜色接近 0，不是纸底 16。不应被当格缝切成两格。
        for (y in 70 until 500) for (x in 800 until 820) px[y * w + x] = rgb(1, 2, 2)
        // 暗插画内横跨整格的厚黑带，同样不是纸色。
        for (y in 700 until 730) for (x in 70 until 1170) px[y * w + x] = rgb(1, 1, 2)
        // 最后一格下方的同色页脚（59px）以及页脚之后的一小块印刷/装饰，应在页脚起点截断。
        for (y in 1500 until 1559) for (x in 46 until 1196) px[y * w + x] = rgb(14, 14, 18)
        fillArt(px, w, 90, 1580, 380, 1680, 7)

        val panels = PanelSplitter.splitRgb(px, w, h)
        assertEquals("顶左/顶右/中栏/暗插画下格，共四格；纯黑条与页脚不增不减", 4, panels.size)
        val last = panels.maxByOrNull { it.bottom }!!
        assertTrue("末格应截止到页脚 y=1500，而不是 1559/1680", abs(last.bottom - 1500f / h) < 0.004f)
    }

    @Test
    fun pureWhiteOrBlankInput_returnsNoPanels() {
        val w = 400
        val h = 600
        val white = IntArray(w * h) { rgb(250, 250, 250) }
        assertEquals(0, PanelSplitter.splitRgb(white, w, h).size)
        val flat = IntArray(w * h) { rgb(16, 16, 18) }
        assertEquals(0, PanelSplitter.splitRgb(flat, w, h).size)
    }
}
