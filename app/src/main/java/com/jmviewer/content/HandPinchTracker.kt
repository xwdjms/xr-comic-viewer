package com.jmviewer.content

import android.content.Context
import android.util.Log
import com.pico.spatial.tracking.DataProvider
import com.pico.spatial.tracking.hand.HandJoint
import com.pico.spatial.tracking.hand.HandPose
import com.pico.spatial.tracking.hand.HandTrackingProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.sqrt

/**
 * 手部捏合追踪（照 spatial-snap 的 GesturePhotoCaptureController）：
 * 持续读取左右手拇指尖与食指尖的距离，供 3DGS 手势判定
 * 「左手捏合 = 旋转、右手捏合 = 空间移动、双手开合 = 缩放」。
 */
internal class HandPinchTracker(
    context: Context,
    private val scope: CoroutineScope,
) {
    @Volatile var leftPinchDist: Float = Float.MAX_VALUE
        private set
    @Volatile var rightPinchDist: Float = Float.MAX_VALUE
        private set

    private var provider: HandTrackingProvider? = null
    private var job: Job? = null

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.Default) {
            var p: HandTrackingProvider? = null
            for (attempt in 1..6) {
                if (!isActive) return@launch
                try {
                    val cand = HandTrackingProvider()
                    val res = cand.start()
                    p = cand
                    provider = cand
                    Log.i(TAG, "HandTrackingProvider start=$res state=${cand.state} support=${cand.supportState} (attempt=$attempt)")
                    if (cand.state == DataProvider.State.STARTED || attempt == 6) break
                    runCatching { cand.stop() }
                    delay(400L)
                } catch (t: Throwable) {
                    Log.w(TAG, "HandTrackingProvider start attempt $attempt failed: ${t.message}")
                    if (attempt < 6) delay(600L)
                }
            }
            val active = p ?: return@launch
            try {
                active.dataFlow.collect { data ->
                    val l = pinchDistance(data.left)
                    val r = pinchDistance(data.right)
                    leftPinchDist = l
                    rightPinchDist = r
                }
            } catch (t: Throwable) {
                Log.w(TAG, "dataFlow collect failed: ${t.message}")
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        leftPinchDist = Float.MAX_VALUE
        rightPinchDist = Float.MAX_VALUE
        runCatching { provider?.stop() }
        provider = null
    }

    /** 只读快照：返回 (leftPinchDist, rightPinchDist)。 */
    fun snapshot(): Pair<Float, Float> = leftPinchDist to rightPinchDist

    private fun pinchDistance(pose: HandPose?): Float {
        if (pose == null) return Float.MAX_VALUE
        val thumb = pose.joint(HandJoint.Index.THUMB_TIP)?.position ?: return Float.MAX_VALUE
        val index = pose.joint(HandJoint.Index.INDEX_TIP)?.position ?: return Float.MAX_VALUE
        return sqrt(
            (thumb.x - index.x) * (thumb.x - index.x) +
                (thumb.y - index.y) * (thumb.y - index.y) +
                (thumb.z - index.z) * (thumb.z - index.z)
        )
    }

    private companion object {
        const val TAG = "PanelHandPinch"
    }
}
