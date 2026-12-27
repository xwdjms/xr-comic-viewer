package com.jmviewer.stereo

import kotlin.math.abs
import kotlin.math.max

/**
 * Pure-Kotlin depth heuristic used when the TFLite CPU kernels run through an ARM translation
 * layer (e.g. the x86_64 PICO emulator executing arm64 code via Houdini), where TFLite's native
 * kernels crash the process with SIGSEGV. Produces a 256 x 256 R8 inverse-depth map with the same
 * convention as ZipDepth: larger value = nearer to the viewer.
 */
internal object HeuristicDepth {

    private const val SIDE = ComicPage.SIDE
    private const val TAG = "HeuristicDepth"

    fun estimate(rgb: ByteArray): ByteArray {
        val n = SIDE * SIDE
        val gray = FloatArray(n)
        var o = 0
        for (i in 0 until n) {
            val r = rgb[o++].toInt() and 255
            val g = rgb[o++].toInt() and 255
            val b = rgb[o++].toInt() and 255
            gray[i] = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
        }
        val blur = boxBlur(gray, SIDE, 3)
        val values = FloatArray(n)
        for (y in 0 until SIDE) {
            val row = y * SIDE
            for (x in 0 until SIDE) {
                val i = row + x
                val gx = sobel(gray, x, y, 1, 0)
                val gy = sobel(gray, x, y, 0, 1)
                val edge = minOf(1f, kotlin.math.sqrt(gx * gx + gy * gy) * 1.6f)
                // Dark ink / line art sits closer to the viewer, bright paper recedes.
                val ink = 1f - blur[i]
                // Gentle top-far / bottom-near ramp keeps the panel readable as a 3D surface.
                val ramp = y.toFloat() / (SIDE - 1)
                values[i] = 0.55f * ink + 0.20f * ramp + 0.25f * edge
            }
        }
        val map = normalizeToBytes(values)
        android.util.Log.i(TAG, "heuristic 256x256")
        return map
    }

    private fun sobel(src: FloatArray, x: Int, y: Int, dx: Int, dy: Int): Float {
        fun at(xx: Int, yy: Int) = src[yy.coerceIn(0, SIDE - 1) * SIDE + xx.coerceIn(0, SIDE - 1)]
        val c = at(x + dx, y + dy)
        val a = at(x - dx, y - dy)
        return abs(c - a)
    }

    private fun boxBlur(src: FloatArray, side: Int, radius: Int): FloatArray {
        val out = FloatArray(src.size)
        val tmp = FloatArray(src.size)
        val win = 2 * radius + 1
        for (y in 0 until side) {
            for (x in 0 until side) {
                var sum = 0f
                var count = 0
                for (k in -radius..radius) {
                    val xx = (x + k).coerceIn(0, side - 1)
                    sum += src[y * side + xx]
                    count++
                }
                tmp[y * side + x] = sum / count
            }
        }
        for (y in 0 until side) {
            for (x in 0 until side) {
                var sum = 0f
                var count = 0
                for (k in -radius..radius) {
                    val yy = (y + k).coerceIn(0, side - 1)
                    sum += tmp[yy * side + x]
                    count++
                }
                out[y * side + x] = sum / count
            }
        }
        return out
    }

    private fun normalizeToBytes(values: FloatArray): ByteArray {
        var low = Float.POSITIVE_INFINITY
        var high = Float.NEGATIVE_INFINITY
        for (v in values) if (v.isFinite()) { low = minOf(low, v); high = maxOf(high, v) }
        val range = high - low
        val out = ByteArray(values.size)
        if (range.isFinite() && range > 1e-5f) {
            for (i in values.indices) {
                out[i] = (((values[i] - low) / range).coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte()
            }
        } else {
            for (i in values.indices) out[i] = 128.toByte()
        }
        return out
    }
}
