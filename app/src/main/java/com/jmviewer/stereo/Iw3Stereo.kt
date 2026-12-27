package com.jmviewer.stereo

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * IW3 风格立体合成：前向熔接产生左右眼视差，遮挡洞用 LightInpaint (nunif iw3 的轻量补洞模型,
 * 已导出为 ONNX，含 mask_blur/回贴后处理) 在 ORT CPU 上补全。
 *
 * 与 GPU 逆向光栅的几何曲线一致，所以开关 AI 补洞时构图不会跳变，只是前景边缘背后的
 * 区域不再被拉伸，而是由模型续画。
 */
internal class Iw3Stereo(private val modelLoader: () -> ByteArray) : AutoCloseable {

    class Result(
        val rgba: ByteBuffer,
        val width: Int,
        val height: Int,
        val holes: Int,
        val leftHoles: Int,
        val rightHoles: Int,
        val ms: Long,
        val warpMs: Long,
        val inpaintMs: Long,
    )

    private var env: OrtEnvironment? = null
    private var session: OrtSession? = null
    @Volatile
    private var closed = false

    private fun ensureSession(): OrtSession {
        session?.let { return it }
        val e = OrtEnvironment.getEnvironment()
        val bytes = modelLoader()
        val opts = OrtSession.SessionOptions()
        opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        opts.setIntraOpNumThreads(INPAINT_THREADS)
        opts.setInterOpNumThreads(1)
        val s = e.createSession(bytes, opts)
        env = e
        session = s
        return s
    }

    /**
     * [packed] 原页 RGBA，[depth] side×side R8 深度（近=大），[options] 与 GPU 渲染同一套视差参数。
     * 返回 SBS RGBA（左眼 | 右眼）的 direct buffer；被取消（翻页/再调参数/关闭）时返回 null。
     */
    fun synthesize(packed: ComicPagePixels, depth: ByteArray, options: StereoOptions, isCancelled: () -> Boolean): Result? {
        if (closed || isCancelled()) return null
        val wall = System.nanoTime()
        val w = packed.width
        val h = packed.height
        val src = Iw3Warp.toInts(packed.rgba)
        if (src.size < w * h) return null
        val warpStart = System.nanoTime()
        val (left, right) = Iw3Warp.warp(src, w, h, depth, ComicPage.SIDE, options)
        val warpMs = (System.nanoTime() - warpStart) / 1_000_000L
        if (isCancelled()) return null
        val holeTotal = left.holeCount + right.holeCount
        var mergedL = left.rgb
        var mergedR = right.rgb
        var inpaintMs = 0L
        if (holeTotal > 0) {
            val t1 = System.nanoTime()
            val s = ensureSession()
            val dims = Iw3Warp.modelSize(w, h, INPAINT_MAX_SIDE)
            val tw = dims[0]
            val th = dims[1]
            if (left.holeCount > 0) {
                val low = Iw3Warp.downsample(left, w, h, tw, th)
                if (isCancelled()) return null
                val filled = runInpaint(s, low) ?: return null
                mergedL = Iw3Warp.composite(left, w, h, tw, th, filled)
            }
            if (right.holeCount > 0) {
                val low = Iw3Warp.downsample(right, w, h, tw, th)
                if (isCancelled()) return null
                val filled = runInpaint(s, low) ?: return null
                mergedR = Iw3Warp.composite(right, w, h, tw, th, filled)
            }
            inpaintMs = (System.nanoTime() - t1) / 1_000_000L
        }
        if (isCancelled()) return null
        val sbsW = w * 2
        val out = ByteBuffer.allocateDirect(sbsW * h * 4).order(ByteOrder.nativeOrder())
        val ib = out.asIntBuffer()
        for (y in 0 until h) {
            ib.put(mergedL, y * w, w)
            ib.put(mergedR, y * w, w)
        }
        ib.rewind()
        out.rewind()
        val ms = (System.nanoTime() - wall) / 1_000_000L
        return Result(out, sbsW, h, holeTotal, left.holeCount, right.holeCount, ms, warpMs, inpaintMs)
    }

    private fun runInpaint(session: OrtSession, low: Iw3Warp.LowRes): FloatArray? {
        val e = env ?: return null
        val tw = low.w
        val th = low.h
        val plane = tw * th
        val imgDims = longArrayOf(1, 3, th.toLong(), tw.toLong())
        return OnnxTensor.createTensor(e, FloatBuffer.wrap(low.image), imgDims).use { tImg ->
            OnnxTensor.createTensor(e, FloatBuffer.wrap(low.mask), longArrayOf(1, 1, th.toLong(), tw.toLong())).use { tMask ->
                session.run(mapOf("image" to tImg, "mask" to tMask)).use { result ->
                    val outT = result.get(0) as OnnxTensor
                    @Suppress("UNCHECKED_CAST")
                    val v = outT.value as Array<Array<Array<FloatArray>>>
                    val out = FloatArray(3 * plane)
                    val ch = v[0]
                    for (c in 0 until 3) {
                        val dst = c * plane
                        val rows = ch[c]
                        for (y in 0 until th) System.arraycopy(rows[y], 0, out, dst + y * tw, tw)
                    }
                    out
                }
            }
        }
    }

    override fun close() {
        closed = true
        runCatching { session?.close() }
        session = null
    }

    companion object {
        const val INPAINT_MAX_SIDE = 768
        const val INPAINT_THREADS = 4
    }
}
