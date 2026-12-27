package com.jmviewer.stereo

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtHardwareDevice
import ai.onnxruntime.OrtSession
import android.content.Context
import android.system.Os
import android.util.Log
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.security.MessageDigest
import java.util.concurrent.CancellationException

/**
 * ZipDepth relative inverse depth on ONNX Runtime.
 *
 * On Qualcomm arm64 hardware the graph is rebuilt for the Hexagon NPU (HTP) from
 * `zipdepth/256x256.bin` and executed through the QNN execution provider; if that is not
 * available (x86_64 emulator, missing QNN libraries or a failed HTP compile) the original
 * dynamic `zipdepth.onnx` is executed on the CPU. Output is planar float relative inverse depth
 * (nearer pixels have higher values), normalized to a SIDE x SIDE R8 map.
 */
internal class ZipDepth(context: Context) : AutoCloseable {

    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val input: FloatBuffer
    private val tensor: OnnxTensor
    private val feeds: Map<String, OnnxTensor>
    private val values = FloatArray(SIDE * SIDE)
    private val normalized = FloatArray(SIDE * SIDE)
    private val bins = IntArray(256)
    private val planes = FloatArray(SIDE * SIDE * 3)

    /** True when this instance is executing on the QNN NPU provider. */
    val onNpu: Boolean

    init {
        val created = createSession(context)
        session = created.first
        onNpu = created.second
        val direct = ByteBuffer.allocateDirect(SIDE * SIDE * 3 * 4).order(ByteOrder.nativeOrder())
        input = direct.asFloatBuffer()
        tensor = OnnxTensor.createTensor(env, input, longArrayOf(1, 3, SIDE.toLong(), SIDE.toLong()))
        feeds = mapOf(INPUT_NAME to tensor)
        Log.i(TAG, "session ready backend=${if (onNpu) "QNN NPU" else "CPU"} shape=[1,3,$SIDE,$SIDE]")
    }

    /** Runs the model on a SIDE x SIDE RGB byte array and returns a SIDE x SIDE R8 depth map. */
    fun estimate(rgb: ByteArray): ByteArray {
        val started = android.os.SystemClock.elapsedRealtime()
        require(rgb.size >= SIDE * SIDE * 3) { "rgb buffer too small: ${rgb.size}" }
        // The exported graph normalizes RGB internally; it reads planar NCHW floats in [0,1].
        val pixels = SIDE * SIDE
        var o = 0
        for (i in 0 until pixels) {
            planes[i] = (rgb[o++].toInt() and 255) / 255f
            planes[i + pixels] = (rgb[o++].toInt() and 255) / 255f
            planes[i + 2 * pixels] = (rgb[o++].toInt() and 255) / 255f
        }
        input.rewind()
        input.put(planes)
        input.rewind()
        session.run(feeds).use { result ->
            val out = result[0] as OnnxTensor
            val buffer = out.floatBuffer
            check(buffer.remaining() == values.size) { "unexpected ZipDepth output size ${buffer.remaining()}" }
            buffer.get(values)
        }
        if (onNpu) check(values.all { it.isFinite() }) { "NPU depth output contains non-finite values" }
        val map = normalize(values, normalized, bins)
        Log.i(TAG, "estimate ${SIDE}x$SIDE on ${if (onNpu) "NPU" else "CPU"} in ${android.os.SystemClock.elapsedRealtime() - started} ms")
        return map
    }

    override fun close() {
        runCatching { tensor.close() }
        runCatching { session.close() }
    }

    private fun createSession(context: Context): Pair<OrtSession, Boolean> {
        val base = context.assets.open(MODEL_ASSET).use { it.readBytes() }
        if (npuUsable(context)) {
            try {
                val npuSession = npuSession(context, base)
                return npuSession to true
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                npuUnavailable = true
                Log.w(TAG, "QNN NPU session failed, falling back to CPU ${SIDE}x$SIDE", error)
            } catch (error: LinkageError) {
                npuUnavailable = true
                Log.w(TAG, "QNN NPU libraries unavailable, falling back to CPU ${SIDE}x$SIDE", error)
            }
        }
        OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(2)
            options.setInterOpNumThreads(1)
            return env.createSession(base, options) to false
        }
    }

    private fun npuUsable(context: Context): Boolean {
        if (npuUnavailable) return false
        val dir = context.applicationInfo.nativeLibraryDir
        val ok = File(dir, "libQnnHtp.so").isFile &&
            File(dir, "libonnxruntime_providers_qnn.so").isFile
        if (!ok) Log.i(TAG, "QNN HTP libraries not packaged for this ABI, using CPU")
        return ok
    }

    private fun npuSession(context: Context, base: ByteArray): OrtSession {
        val dir = context.applicationInfo.nativeLibraryDir
        registerQnn(env, dir)
        val npu = env.epDevices.firstOrNull {
            it.epName.contains("QNN") && it.device.type == OrtHardwareDevice.OrtHardwareDeviceType.NPU
        } ?: error("QNN NPU device not reported by ONNX Runtime")
        val graph = DataInputStream(
            context.assets.open("zipdepth/${SIDE}x$SIDE.bin").buffered()
        ).use { unpackDepthGraph(base, it) }
        return OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(2)
            options.setInterOpNumThreads(1)
            options.addExecutionProvider(
                listOf(npu),
                mapOf(
                    "backend_path" to "$dir/libQnnHtp.so",
                    "enable_htp_fp16_precision" to "1",
                    "htp_performance_mode" to "sustained_high_performance",
                ),
            )
            options.addConfigEntry("session.disable_cpu_ep_fallback", "1")
            env.createSession(graph, options)
        }
    }

    companion object {
        private const val TAG = "ZipDepth"
        private const val SIDE = ComicPage.SIDE
        private const val MODEL_ASSET = "zipdepth.onnx"
        private const val INPUT_NAME = "pixel_values"

        @Volatile private var registered = false
        @Volatile private var npuUnavailable = false

        /**
         * Loads the QNN execution provider from the APK's native library directory. The HTP
         * skel/package libraries are unpacked next to it by the Android installer.
         */
        @Synchronized
        private fun registerQnn(env: OrtEnvironment, dir: String) {
            if (registered) return
            val old = Os.getenv("ADSP_LIBRARY_PATH") ?: "/vendor/lib/rfsa/adsp;/vendor/dsp"
            Os.setenv("ADSP_LIBRARY_PATH", "$dir;$old", true)
            env.registerExecutionProviderLibrary("QNN", "$dir/libonnxruntime_providers_qnn.so")
            registered = true
        }

        /**
         * The static HTP graphs share their large initializers with the dynamic CPU model.
         * Each `.bin` stores only the literal pieces plus (offset, length) slices copied from
         * `base`; the reconstructed graph is verified against its SHA-256 before use.
         */
        internal fun unpackDepthGraph(base: ByteArray, input: DataInputStream): ByteArray {
            val graph = ByteArray(input.readInt().also { require(it in 1..(base.size * 2)) })
            val expected = ByteArray(32).also { input.readFully(it) }
            var at = 0
            while (at < graph.size) {
                val literal = input.readInt()
                val offset = input.readInt()
                val length = input.readInt()
                require(literal >= 0 && length >= 0 && (literal > 0 || length > 0) && at + literal + length <= graph.size)
                input.readFully(graph, at, literal)
                at += literal
                base.copyInto(graph, at, offset, offset + length)
                at += length
            }
            check(MessageDigest.getInstance("SHA-256").digest(graph).contentEquals(expected)) { "ZipDepth graph digest mismatch" }
            return graph
        }

        /** Percentile-trimmed min/max so page borders do not compress the whole scene. */
        fun normalize(values: FloatArray, out: FloatArray, bins: IntArray): ByteArray {
            var low = Float.POSITIVE_INFINITY
            var high = Float.NEGATIVE_INFINITY
            for (v in values) if (v.isFinite()) { low = minOf(low, v); high = maxOf(high, v) }
            val full = high - low
            if (full.isFinite() && full > 1e-5f) {
                bins.fill(0)
                var count = 0
                for (v in values) if (v.isFinite()) {
                    bins[((v - low) / full * 255f).toInt().coerceIn(0, 255)]++
                    count++
                }
                val trim = count / 40
                var first = 0
                var last = 255
                var n = 0
                while (first < last && n + bins[first] <= trim) n += bins[first++]
                n = 0
                while (last > first && n + bins[last] <= trim) n += bins[last--]
                if (last - first >= 10) {
                    high = low + full * (last + 1).coerceAtMost(255) / 255f
                    low += full * (first - 1).coerceAtLeast(0) / 255f
                }
            }
            val range = high - low
            for (i in values.indices) {
                out[i] = if (range.isFinite() && range > 1e-5f && values[i].isFinite()) {
                    ((values[i] - low) / range).coerceIn(0f, 1f)
                } else {
                    .5f
                }
            }
            val map = ByteArray(values.size)
            for (i in values.indices) map[i] = (out[i] * 255f + .5f).toInt().toByte()
            return map
        }
    }
}
