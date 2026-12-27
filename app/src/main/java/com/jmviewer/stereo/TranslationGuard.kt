package com.jmviewer.stereo

import android.os.Build
import android.util.Log
import java.io.File

/**
 * Detects an ARM translation layer (Houdini / Intel Bridge / libndk_translation) that is actually
 * carrying arm64 native code on a non-ARM host.
 *
 * The old implementation also flagged any device whose SUPPORTED_ABIS listed both arm64-v8a and
 * x86_64. The PICO x86_64 emulator reports both, even though it runs the x86_64 native libraries
 * shipped in this APK directly — that false positive made live depth estimation look
 * unsupported and left the "实时 3D" switch permanently disabled. Real ARM headsets never match
 * the maps markers, and the emulator loads its own x86_64 slice, so only the loaded-library
 * check remains.
 */
internal object TranslationGuard {

    private const val TAG = "TranslationGuard"

    private val markers = listOf("houdini", "ndk_translation", "libarm")

    /** True when this process runs arm64 code through a translation layer. */
    val translated: Boolean by lazy {
        val loaded = markers.any { marker ->
            runCatching {
                File("/proc/self/maps").useLines { lines -> lines.any { it.contains(marker, true) } }
            }.getOrDefault(false)
        }
        val abis = Build.SUPPORTED_ABIS.joinToString()
        Log.i(TAG, "translated=$loaded abis=$abis")
        loaded
    }
}
