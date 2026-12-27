package com.jmviewer.stereo

/** Crop rectangle of the source inside the panel; u/v are the visible UV spans. */
internal data class VideoRect(val width: Float = 1f, val height: Float = 1f, val u: Float = 1f, val v: Float = 1f)

/**
 * Maximum left/right separation in fractions of one eye's width, before border attenuation.
 * The old 0.010 base was almost invisible on a comic panel at the usual window size, so dragging
 * the depth slider appeared to do nothing. 0.030 gives a clearly readable pop at 100%.
 */
internal fun stereoDisparity(strength: Float, reverse: Boolean): Float {
    val magnitude = (.030f * strength.coerceIn(0f, 1f))
    return if (reverse) -magnitude else magnitude
}

/** Limit the physical distance between corresponding features as the panel grows. */
internal fun projectionScale(widthMeters: Float, rect: VideoRect): Float {
    val projectedWidth = widthMeters * rect.width / rect.u
    return if (projectedWidth.isFinite() && projectedWidth > 0f) minOf(1f, 1.2f / projectedWidth) else 0f
}

internal data class StereoOptions(
    /** 默认景深 40：兼顾立体层次和漫画文字清晰度。 */
    val strength: Float = DEFAULT_STRENGTH,
    val reverse: Boolean = false,
    /** 亮度调节入口已移除；固定 1f 保持既有着色器兼容。 */
    val brightness: Float = 1f,
    val scale: Float = 1f,
    /** 滚动模式：每只眼内画面的水平/垂直占比（<1 表示留黑边），以及从页顶开始的纵向偏移（0..1-spanV）。 */
    val spanU: Float = 1f,
    val spanV: Float = 1f,
    val vStart: Float = 0f,
    /** 1 = 上下边缘也做视差衰减（整页模式）；0 = 只衰减左右边缘（滚动模式，否则上下会出现一圈视差渐隐带）。 */
    val verticalFade: Float = 1f,
) {
    companion object {
        const val DEFAULT_STRENGTH = .4f
    }
}
