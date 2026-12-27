package com.jmviewer.content

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** PLY 的可见范围。zNear 是用于透视投影的近景分位，radius 是围住主体的三维包围球。 */
internal data class SplatBounds(
    val zNear: Float,
    /** 主体在原始 SHARP 坐标中的中心；独立查看器围绕这个点旋转和缩放。 */
    val frontCx: Float,
    val frontCy: Float,
    /** 投到近景平面后的 5%~95% 分位宽度/高度，仅用于初始画面大小适配。 */
    val frontW: Float,
    val frontH: Float,
    val vertexCount: Int,
    val sizeBytes: Long,
    val zFar: Float = zNear,
    val radius: Float = maxOf(maxOf(frontW, frontH), zNear) * 0.5f,
    /** 1%~99% 分位三维包围盒的半尺寸，用于按当前姿态让整个主体留在可见深度内。 */
    val halfX: Float = frontW * 0.5f,
    val halfY: Float = frontH * 0.5f,
    val halfZ: Float = (zFar - zNear).coerceAtLeast(0.01f) * 0.5f,
)

internal data class SplatGrounding(
    val baseScale: Float,
    val worldRadius: Float,
    val centerZ: Float,
    /** 应用当前用户缩放后的实际缩放值；到达深度安全边界时会小于 baseScale * userScale。 */
    val appliedScale: Float = baseScale,
)

internal const val SPLAT_FILL_FRACTION = 0.84f
internal const val SPLAT_FRONT_MARGIN = 0.024f
/** 保留原查看器已经验证可见的近景区域；不能把整体抬到 .3m 以外（会被近裁面吞掉）。 */
internal const val SPLAT_MAX_CENTER_Z = 0.16f

/**
 * 初始适配优先保持窗口内的观感；旋转或放大后，按**当前姿态下真正占用的 Z 向半厚度**
 * 把主体放到窗口前方。若会越过安全深度，只缩小到刚好容纳，而不是把整个点云推到相机外。
 */
internal fun frameSplat(
    viewW: Float,
    viewH: Float,
    bounds: SplatBounds,
    userScale: Float = 1f,
    pitchDeg: Float = 0f,
    yawDeg: Float = 0f,
): SplatGrounding {
    val w = viewW.coerceAtLeast(0.05f)
    val h = viewH.coerceAtLeast(0.05f)
    val fit = min(w / bounds.frontW.coerceAtLeast(0.01f), h / bounds.frontH.coerceAtLeast(0.01f))
    val safeUserScale = if (userScale.isFinite() && userScale > 0f) userScale else 1f
    val pitch = Math.toRadians(pitchDeg.toDouble().takeIf { it.isFinite() } ?: 0.0)
    val yaw = Math.toRadians(yawDeg.toDouble().takeIf { it.isFinite() } ?: 0.0)
    // 模型局部半尺寸经朝向旋转后，在最靠近窗口的方向上的占用厚度。
    val zSupport = (
        abs(sin(yaw)) * bounds.halfX.coerceAtLeast(0.005f) +
            abs(cos(yaw)) * (
                abs(sin(pitch)) * bounds.halfY.coerceAtLeast(0.005f) +
                    abs(cos(pitch)) * bounds.halfZ.coerceAtLeast(0.005f)
                )
        ).toFloat()
    val safeDepth = (SPLAT_MAX_CENTER_Z - SPLAT_FRONT_MARGIN).coerceAtLeast(0.01f)
    val baseScale = min(fit * SPLAT_FILL_FRACTION, safeDepth / zSupport).coerceIn(0.0005f, 400f)
    val appliedScale = min(baseScale * safeUserScale, safeDepth / zSupport).coerceAtLeast(0.0005f)
    val worldRadius = appliedScale * bounds.radius.coerceAtLeast(0.03f)
    return SplatGrounding(
        baseScale = baseScale,
        worldRadius = worldRadius,
        centerZ = SPLAT_FRONT_MARGIN + appliedScale * zSupport,
        appliedScale = appliedScale,
    )
}

private fun percentileIndex(count: Int, percent: Int): Int =
    ((count * percent + 99) / 100 - 1).coerceIn(0, count - 1)

/**
 * 从采样点求三维中心、包围球和近景投影尺寸。
 * 使用 1%~99% 分位过滤少量飞点；输入数组只读，不修改原始采样。
 */
internal fun measureSplatBounds(
    xs: FloatArray,
    ys: FloatArray,
    zs: FloatArray,
    count: Int,
    vertexCount: Int,
    sizeBytes: Long,
): SplatBounds {
    require(count > 0 && xs.size >= count && ys.size >= count && zs.size >= count)
    val zSorted = zs.copyOf(count).also { java.util.Arrays.sort(it) }
    val xSorted = xs.copyOf(count).also { java.util.Arrays.sort(it) }
    val ySorted = ys.copyOf(count).also { java.util.Arrays.sort(it) }

    val i01 = percentileIndex(count, 1)
    val i05 = percentileIndex(count, 5)
    val i95 = percentileIndex(count, 95)
    val i99 = percentileIndex(count, 99)

    val zLow = zSorted[i01].coerceAtLeast(0.01f)
    val zHigh = zSorted[i99].coerceAtLeast(zLow + 0.01f)
    val centerX = (xSorted[i01] + xSorted[i99]) * 0.5f
    val centerY = (ySorted[i01] + ySorted[i99]) * 0.5f
    val halfX = (xSorted[i99] - xSorted[i01]) * 0.5f
    val halfY = (ySorted[i99] - ySorted[i01]) * 0.5f
    val halfZ = (zHigh - zLow) * 0.5f
    val radius = (sqrt(halfX * halfX + halfY * halfY + halfZ * halfZ) * 1.08f).coerceAtLeast(0.08f)

    val zNear = zSorted[i05].coerceAtLeast(0.05f)
    val projX = FloatArray(count)
    val projY = FloatArray(count)
    for (i in 0 until count) {
        val s = zNear / zs[i].coerceAtLeast(0.05f)
        projX[i] = (xs[i] - centerX) * s
        projY[i] = (ys[i] - centerY) * s
    }
    java.util.Arrays.sort(projX)
    java.util.Arrays.sort(projY)
    val frontW = ((projX[i95] - projX[i05]) * 1.06f).coerceAtLeast(0.18f)
    val frontH = ((projY[i95] - projY[i05]) * 1.06f).coerceAtLeast(0.18f)
    return SplatBounds(
        zNear = zNear,
        frontCx = centerX,
        frontCy = centerY,
        frontW = frontW,
        frontH = frontH,
        vertexCount = vertexCount,
        sizeBytes = sizeBytes,
        zFar = zHigh,
        radius = radius,
        halfX = halfX,
        halfY = halfY,
        halfZ = halfZ,
    )
}
