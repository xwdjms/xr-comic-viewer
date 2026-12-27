package com.jmviewer.stereo

import org.junit.Assert.assertEquals
import org.junit.Test

class StereoOptionsTest {
    @Test
    fun defaultDepthIsFortyPercent() {
        assertEquals(0.4f, StereoOptions.DEFAULT_STRENGTH, 0.0001f)
        assertEquals(0.4f, StereoOptions().strength, 0.0001f)
    }
}
