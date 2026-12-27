package com.jmviewer.image

import android.graphics.Bitmap

/** 通用漫画图片解码与采样（适用于所有导入的规则源）。 */
object ImageUnscrambler {

    /** 计算采样率，避免超大图 OOM */
    fun sampleSizeFor(width: Int, height: Int, maxSide: Int = 4096): Int {
        var sample = 1
        var w = width
        var h = height
        while (w / 2 >= maxSide || h / 2 >= maxSide) {
            w /= 2
            h /= 2
            sample *= 2
        }
        return sample
    }

    /**
     * 条漫（滚动模式）用的采样率：按总像素预算降采样，保住窄条漫的宽度分辨率。
     */
    fun sampleSizeForPixels(width: Int, height: Int, maxPixels: Int): Int {
        var sample = 1
        while (width.toLong() / sample * (height.toLong() / sample) > maxPixels.toLong()) sample *= 2
        return sample
    }

    /** 按最长边 / 像素预算解码通用规则源图片。 */
    fun decodeSampled(
        bytes: ByteArray,
        maxSide: Int = 4096,
        maxPixels: Int = 0,
    ): Bitmap? {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val opts = android.graphics.BitmapFactory.Options().apply {
            inSampleSize = if (maxPixels > 0)
                sampleSizeForPixels(bounds.outWidth, bounds.outHeight, maxPixels)
            else
                sampleSizeFor(bounds.outWidth, bounds.outHeight, maxSide)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }
}
