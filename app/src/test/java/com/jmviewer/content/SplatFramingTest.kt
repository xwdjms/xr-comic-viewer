package com.jmviewer.content

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SplatFramingTest {
    @Test
    fun groundingKeepsWholeBoundsInTheVisibleDepthBand() {
        val bounds = SplatBounds(
            1f, 0f, 0f, 0.78f, 1.07f, 1000, 4096L,
            zFar = 1.16f, radius = 0.77f, halfX = 0.39f, halfY = 0.54f, halfZ = 0.0675f,
        )
        val normal = frameSplat(0.8f, 0.6f, bounds)

        assertTrue(normal.baseScale > 0f)
        assertEquals(SPLAT_FRONT_MARGIN + normal.appliedScale * bounds.halfZ, normal.centerZ, 0.0001f)
        assertTrue(normal.centerZ - normal.appliedScale * bounds.halfZ >= SPLAT_FRONT_MARGIN - 0.0001f)
        assertTrue(normal.centerZ + normal.appliedScale * bounds.halfZ <= SPLAT_MAX_CENTER_Z + 0.0001f)
        assertTrue("initial position stays near the original visible depth", normal.centerZ < 0.1f)

        val zoomed = frameSplat(0.8f, 0.6f, bounds, userScale = 3f)
        assertEquals(normal.baseScale, zoomed.baseScale, 0.0001f)
        assertEquals(normal.appliedScale * 3f, zoomed.appliedScale, 0.0001f)
        assertEquals(SPLAT_FRONT_MARGIN + zoomed.appliedScale * bounds.halfZ, zoomed.centerZ, 0.0001f)
    }

    @Test
    fun deepOrWidePointCloudIsShrunkUntilItGroundsSafely() {
        // 深度远大于可见宽度：只适配屏幕宽高会把主体推到近裁面之外，深度上限必须接管。
        val slender = SplatBounds(
            1f, 0f, 0f, 0.8f, 0.8f, 2000, 50000L,
            zFar = 40f, radius = 25f, halfX = 0.4f, halfY = 0.4f, halfZ = 19.5f,
        )
        val grounded = frameSplat(1.2f, 0.9f, slender)

        assertTrue(grounded.appliedScale * slender.halfZ <= SPLAT_MAX_CENTER_Z - SPLAT_FRONT_MARGIN + 0.0001f)
        assertEquals(SPLAT_MAX_CENTER_Z, grounded.centerZ, 0.0001f)
        assertEquals(SPLAT_FRONT_MARGIN, grounded.centerZ - grounded.appliedScale * slender.halfZ, 0.0001f)
    }

    @Test
    fun sidewaysRotationUsesDepthSafetyInsteadOfPushingCloudOutOfView() {
        val bounds = SplatBounds(
            1f, 0f, 0f, 0.78f, 1.07f, 1000, 4096L,
            zFar = 1.16f, radius = 0.77f, halfX = 0.39f, halfY = 0.54f, halfZ = 0.0675f,
        )
        val front = frameSplat(0.704f, 0.6288f, bounds)
        val back = frameSplat(0.704f, 0.6288f, bounds, yawDeg = 90f)

        assertEquals(SPLAT_FRONT_MARGIN + back.appliedScale * bounds.halfX, back.centerZ, 0.0001f)
        assertTrue(back.centerZ <= SPLAT_MAX_CENTER_Z + 0.0001f)
        assertTrue(back.appliedScale <= front.appliedScale + 0.0001f)
        assertTrue("the rotated cloud remains visible-sized", back.appliedScale > 0.33f)
    }

    @Test
    fun boundsUseThreeDimensionalCenterAndIgnoreExtremeOutlier() {
        val count = 201
        val xs = FloatArray(count)
        val ys = FloatArray(count)
        val zs = FloatArray(count)
        for (i in 0 until count - 1) {
            val col = i % 10
            val row = i / 10
            xs[i] = 3f + (col - 4.5f) * 0.1f
            ys[i] = -2f + (row - 9.5f) * 0.1f
            zs[i] = 1.2f + row * 0.08f
        }
        xs[count - 1] = 1_000_000f
        ys[count - 1] = -1_000_000f
        zs[count - 1] = 1_000_000f

        val b = measureSplatBounds(xs, ys, zs, count, 50_000, 123456L)

        assertTrue("center X should follow real cluster, got ${b.frontCx}", b.frontCx in 2.7f..3.3f)
        assertTrue("center Y should follow real cluster, got ${b.frontCy}", b.frontCy in -2.3f..-1.7f)
        assertTrue("outlier must not inflate zFar, got ${b.zFar}", b.zFar in 1.0f..3.0f)
        assertTrue("outlier must not inflate radius, got ${b.radius}", b.radius in 0.3f..3f)
        assertTrue(b.frontW > 0f && b.frontH > 0f)
        assertEquals(50_000, b.vertexCount)
        assertEquals(123456L, b.sizeBytes)
    }
}
