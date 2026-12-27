package com.jmviewer.stereo

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** One comic page: RGBA pixels at panel size plus a SIDE x SIDE depth map (near = high). */
internal class ComicPage(
    val rgba: ByteBuffer,
    val width: Int,
    val height: Int,
    val depth: ByteArray,
    val source: String,
) {
    companion object {
        const val SIDE = 256

        /** Pack an ARGB_8888 bitmap into a direct RGBA byte buffer, scaled to fit [maxSide]. */
        fun pack(bitmap: Bitmap, maxSide: Int = 1440): ComicPagePixels {
            val scale = minOf(1f, maxSide.toFloat() / maxOf(bitmap.width, bitmap.height).toFloat())
            val w = maxOf(1, (bitmap.width * scale).toInt())
            val h = maxOf(1, (bitmap.height * scale).toInt())
            val scaled = if (w == bitmap.width && h == bitmap.height) bitmap
            else Bitmap.createScaledBitmap(bitmap, w, h, true)
            val pixels = IntArray(w * h)
            scaled.getPixels(pixels, 0, w, 0, 0, w, h)
            if (scaled !== bitmap) scaled.recycle()
            val out = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            for (p in pixels) {
                out.put((p shr 16 and 255).toByte())
                out.put((p shr 8 and 255).toByte())
                out.put((p and 255).toByte())
                out.put(255.toByte())
            }
            out.rewind()
            return ComicPagePixels(out, w, h)
        }

        /** RGB bytes for the 256x256 model input, nearest-neighbour sampled from the page. */
        fun resampleBitmapToRgb(bitmap: Bitmap, side: Int = SIDE): ByteArray {
            val out = ByteArray(side * side * 3)
            val sw = bitmap.width
            val sh = bitmap.height
            var o = 0
            for (y in 0 until side) {
                val sy = (y * sh / side).coerceIn(0, sh - 1)
                for (x in 0 until side) {
                    val sx = (x * sw / side).coerceIn(0, sw - 1)
                    val p = bitmap.getPixel(sx, sy)
                    out[o++] = (p shr 16 and 255).toByte()
                    out[o++] = (p shr 8 and 255).toByte()
                    out[o++] = (p and 255).toByte()
                }
            }
            return out
        }

        /** RGB bytes for the 256x256 model input, nearest-neighbour sampled from the page. */
        fun resampleRgbaToRgb(source: ByteBuffer, sw: Int, sh: Int, side: Int = SIDE): ByteArray {
            val out = ByteArray(side * side * 3)
            var o = 0
            for (y in 0 until side) {
                val sy = (y * sh / side).coerceIn(0, sh - 1)
                for (x in 0 until side) {
                    val sx = (x * sw / side).coerceIn(0, sw - 1)
                    val i = (sy * sw + sx) * 4
                    out[o++] = source.get(i)
                    out[o++] = source.get(i + 1)
                    out[o++] = source.get(i + 2)
                }
            }
            return out
        }

        /** A flat depth map, used while the real estimate is still running. */
        fun flatDepth(value: Byte = 127): ByteArray = ByteArray(SIDE * SIDE) { value }

        /**
         * 滚动模式：把整页位图纵向裁出 [y0, y0+band) 这一段（像素）并打包。
         * 源图不回收（它留在会话缓存里，翻页/切模式还要用）。
         */
        fun packBand(bitmap: Bitmap, y0: Int, band: Int, maxSide: Int = 1440): ComicPagePixels {
            val h = bitmap.height
            val top = y0.coerceIn(0, (h - 1).coerceAtLeast(0))
            val rows = band.coerceIn(1, h - top)
            if (top == 0 && rows == h) return pack(bitmap, maxSide)
            val cut = Bitmap.createBitmap(bitmap, 0, top, bitmap.width, rows)
            val out = pack(cut, maxSide)
            if (cut !== bitmap) cut.recycle()
            return out
        }

        /**
         * 滚动模式：把整页的 SIDE×SIDE 深度图纵向裁出同一段并重采样回 SIDE×SIDE。
         * [topFrac]/[spanFrac] 是相对整页高度的比例，第 0 行 = 该段顶。
         */
        fun cropDepth(depth: ByteArray, topFrac: Float, spanFrac: Float, side: Int = SIDE): ByteArray {
            val out = ByteArray(side * side)
            val span = spanFrac.coerceIn(1e-4f, 1f)
            for (y in 0 until side) {
                val f = topFrac + (y.toFloat() / side) * span
                val sy = (f * side).toInt().coerceIn(0, side - 1)
                System.arraycopy(depth, sy * side, out, y * side, side)
            }
            return out
        }

        /**
         * Combine the pages of one spread into a single RGBA page. Two pages are laid side by side
         * on a white canvas; with [rightToLeft] the first page (smaller index) sits on the right,
         * matching the original 2D reader's reverseLayout behavior.
         */
        fun composeSpread(bitmaps: List<Bitmap>, rightToLeft: Boolean, maxSide: Int = 1440): ComicPagePixels {
            if (bitmaps.size == 1) return pack(bitmaps[0], maxSide)
            val ordered = if (rightToLeft) bitmaps.reversed() else bitmaps
            // Scale each page to the same height, then place them side by side on a white page.
            val scale = minOf(
                maxSide.toFloat() / maxOf(ordered.maxOf { it.height }, 1).toFloat(),
                2048f / maxOf(ordered.sumOf { it.width }, 1).toFloat(),
            ).coerceAtMost(1f)
            val h = maxOf(1, (ordered.maxOf { it.height } * scale).toInt())
            val widths = ordered.map { maxOf(1, (it.width * scale).toInt()) }
            val totalW = widths.sum()
            val canvas = Bitmap.createBitmap(totalW, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(canvas)
            c.drawColor(Color.WHITE)
            var x = 0
            ordered.forEachIndexed { i, bmp ->
                val w = widths[i]
                val drawH = (bmp.height * scale).toInt().coerceAtLeast(1)
                val top = (h - drawH) / 2
                c.drawBitmap(bmp, null, RectF(x.toFloat(), top.toFloat(), (x + w).toFloat(), (top + drawH).toFloat()), null)
                x += w
            }
            val pixels = pack(canvas, maxSide)
            canvas.recycle()
            return pixels
        }

        /**
         * Stitch per-page square depth maps (left-to-right visual order) into one SIDE x SIDE
         * map covering the combined double-page spread. Each part is resampled horizontally.
         */
        fun stitchDepth(parts: List<ByteArray>, side: Int = SIDE): ByteArray {
            if (parts.isEmpty()) return flatDepth()
            if (parts.size == 1) return parts[0]
            val n = parts.size
            val out = ByteArray(side * side)
            for (x in 0 until side) {
                val f = x.toFloat() * n / side
                val part = f.toInt().coerceIn(0, n - 1)
                val local = ((f - part) * side).toInt().coerceIn(0, side - 1)
                val src = parts[part]
                for (y in 0 until side) {
                    out[y * side + x] = src[y * side + local]
                }
            }
            return out
        }
    }
}

internal class ComicPagePixels(
    val rgba: ByteBuffer,
    val width: Int,
    val height: Int,
)
