package com.jmviewer.stereo

import android.opengl.EGL14.*
import android.opengl.EGLConfig
import android.opengl.GLES30.*
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Page pixels + depth map -> two depth-warped views in one PICO video texture.
 * The output surface is the left half/right half of a SIDE_BY_SIDE VideoMaterial.
 * Everything stays on the GPU except the depth map, which is uploaded once per page.
 */
internal class ComicStereoRenderer(private val output: Surface) {

    private val thread = HandlerThread("ComicStereoGL").apply { start() }
    private val gl = Handler(thread.looper)
    private val quad = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
        rewind()
    }

    private var display = EGL_NO_DISPLAY
    private var eglContext = EGL_NO_CONTEXT
    private var window = EGL_NO_SURFACE
    private var program = 0
    private var width = 0
    private var height = 0

    private val textures = IntArray(2)
    private var videoW = 0
    private var videoH = 0

    private var strengthLoc = -1
    private var brightnessLoc = -1
    private var spanLoc = -1
    private var vStartLoc = -1
    private var verticalFadeLoc = -1
    private var sbsModeLoc = -1
    /** 0 = 原 GPU 逆向光栅（每帧传原页 + 深度）；1 = 直接显示外部算好的 SBS 合成帧（IW3+AI 补洞）。 */
    private var sbsMode = 0

    private var options = StereoOptions()
    private var hasFrame = false

    @Volatile private var closed = false

    fun start() = gl.post {
        try {
            initGl()
            clear()
        } catch (e: Throwable) {
            Log.w(TAG, "stereo init failed: ${e.javaClass.simpleName} ${e.message?.take(160)}")
        }
    }

    fun configure(next: StereoOptions) = gl.post {
        if (closed || options == next) return@post
        options = next
        if (hasFrame) draw()
    }

    /** Blank the output while a new page is loading so no stale frame flashes. */
    fun clear() = gl.post {
        if (closed || hasFrame) return@post
        try {
            glViewport(0, 0, width, height)
            glClearColor(0f, 0f, 0f, 0f)
            glClear(GL_COLOR_BUFFER_BIT)
            eglSwapBuffers(display, window)
        } catch (e: Throwable) {
            Log.w(TAG, "clear failed: ${e.javaClass.simpleName}")
        }
    }

    /** Uploads a new page. [rgba] is width*height*4 bytes, [depth] is side*side bytes. */
    fun setFrame(rgba: ByteBuffer, w: Int, h: Int, depth: ByteArray, side: Int) = gl.post {
        if (closed) return@post
        try {
            sbsMode = 0
            rgba.rewind()
            glActiveTexture(GL_TEXTURE0)
            glBindTexture(GL_TEXTURE_2D, textures[0])
            if (w != videoW || h != videoH) {
                glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, rgba)
                videoW = w
                videoH = h
            } else {
                glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, rgba)
            }
            val packed = ByteBuffer.allocateDirect(depth.size).order(ByteOrder.nativeOrder())
            packed.put(depth)
            packed.rewind()
            glActiveTexture(GL_TEXTURE1)
            glBindTexture(GL_TEXTURE_2D, textures[1])
            glPixelStorei(GL_UNPACK_ALIGNMENT, 1)
            glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, side, side, GL_RED, GL_UNSIGNED_BYTE, packed)
            hasFrame = true
            draw()
            Log.i(TAG, "frame ${w}x$h depth ${side}x$side -> ${width}x$height")
        } catch (e: Throwable) {
            Log.w(TAG, "frame upload failed: ${e.javaClass.simpleName} ${e.message?.take(160)}")
        }
    }

    /**
     * 上传一张已经合成好的 SBS RGBA 图（左眼占 [0,.5)，右眼占 [.5,1)，整行扫描），
     * 着色器把它原样铺到双眼纹理上，仅保留亮度控制。之后调用 [setFrame] 会切回逆向光栅。
     */
    fun setSbsFrame(rgba: ByteBuffer, w: Int, h: Int) = gl.post {
        if (closed) return@post
        try {
            rgba.rewind()
            glActiveTexture(GL_TEXTURE0)
            glBindTexture(GL_TEXTURE_2D, textures[0])
            if (w != videoW || h != videoH) {
                glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, rgba)
                videoW = w
                videoH = h
            } else {
                glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, rgba)
            }
            sbsMode = 1
            hasFrame = true
            draw()
            Log.i(TAG, "sbs frame ${w}x$h -> ${width}x$height")
        } catch (e: Throwable) {
            Log.w(TAG, "sbs upload failed: ${e.javaClass.simpleName} ${e.message?.take(160)}")
        }
    }

    private fun initGl() {
        display = eglGetDisplay(EGL_DEFAULT_DISPLAY)
        check(eglInitialize(display, null, 0, null, 0)) { "eglInitialize" }
        val configs = arrayOfNulls<EGLConfig>(1)
        val attributes = intArrayOf(
            EGL_RENDERABLE_TYPE, android.opengl.EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
            EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8,
            EGL_NONE,
        )
        check(eglChooseConfig(display, attributes, 0, configs, 0, 1, IntArray(1), 0) && configs[0] != null) { "eglChooseConfig" }
        eglContext = eglCreateContext(display, configs[0], EGL_NO_CONTEXT, intArrayOf(EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE), 0)
        window = eglCreateWindowSurface(display, configs[0], output, intArrayOf(EGL_NONE), 0)
        check(eglMakeCurrent(display, window, window, eglContext)) { "eglMakeCurrent ${eglGetError()}" }
        val size = IntArray(1)
        check(eglQuerySurface(display, window, EGL_WIDTH, size, 0)) { "eglQuerySurface width" }
        width = size[0]
        check(eglQuerySurface(display, window, EGL_HEIGHT, size, 0)) { "eglQuerySurface height" }
        height = size[0]
        check(width > 0 && height > 0) { "empty surface ${width}x$height" }
        Log.i(TAG, "gl ready ${width}x$height")

        program = glCreateProgram()
        val status = IntArray(1)
        for ((type, code) in listOf(GL_VERTEX_SHADER to VERTEX, GL_FRAGMENT_SHADER to FRAGMENT)) {
            val shader = glCreateShader(type)
            glShaderSource(shader, code)
            glCompileShader(shader)
            glGetShaderiv(shader, GL_COMPILE_STATUS, status, 0)
            check(status[0] != 0) { glGetShaderInfoLog(shader) }
            glAttachShader(program, shader)
            glDeleteShader(shader)
        }
        glLinkProgram(program)
        glGetProgramiv(program, GL_LINK_STATUS, status, 0)
        check(status[0] != 0) { glGetProgramInfoLog(program) }
        glUseProgram(program)
        val position = glGetAttribLocation(program, "position")
        glEnableVertexAttribArray(position)
        glVertexAttribPointer(position, 2, GL_FLOAT, false, 0, quad)
        glUniform1i(glGetUniformLocation(program, "video"), 0)
        glUniform1i(glGetUniformLocation(program, "depthMap"), 1)
        strengthLoc = glGetUniformLocation(program, "strength")
        brightnessLoc = glGetUniformLocation(program, "brightness")
        spanLoc = glGetUniformLocation(program, "spanV")
        vStartLoc = glGetUniformLocation(program, "vStart")
        verticalFadeLoc = glGetUniformLocation(program, "verticalFade")
        sbsModeLoc = glGetUniformLocation(program, "sbsMode")

        glGenTextures(textures.size, textures, 0)
        for (i in textures.indices) {
            glActiveTexture(if (i == 0) GL_TEXTURE0 else GL_TEXTURE1)
            glBindTexture(GL_TEXTURE_2D, textures[i])
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        }
        // Depth map: single channel, allocated once at SIDE x SIDE.
        glActiveTexture(GL_TEXTURE1)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_R8, ComicPage.SIDE, ComicPage.SIDE, 0, GL_RED, GL_UNSIGNED_BYTE, null)
        // Page texture starts as a 1x1 transparent pixel so nothing (white line etc.) shows
        // before the first page is uploaded.
        glActiveTexture(GL_TEXTURE0)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 1, 1, 0, GL_RGBA, GL_UNSIGNED_BYTE, ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()).apply { put(byteArrayOf(0, 0, 0, 0)); rewind() })
        glClearColor(0f, 0f, 0f, 0f)
        check(glGetError() == GL_NO_ERROR) { "init GL error" }
        videoW = 0
        videoH = 0
        hasFrame = false
    }

    private fun draw() {
        if (!hasFrame) {
            glViewport(0, 0, width, height)
            glClearColor(0f, 0f, 0f, 0f)
            glClear(GL_COLOR_BUFFER_BIT)
            check(glGetError() == GL_NO_ERROR && eglSwapBuffers(display, window)) { "draw failed" }
            return
        }
        glViewport(0, 0, width, height)
        glUniform1f(strengthLoc, stereoDisparity(options.strength, options.reverse) * options.scale)
        glUniform1f(brightnessLoc, options.brightness.coerceIn(.12f, 1f))
        // 滚动模式：每只眼只显示页面纵向的一段（spanV），从 vStart 开始；1/0 即整页。
        glUniform1f(spanLoc, options.spanV.coerceIn(.02f, 1f))
        glUniform1f(vStartLoc, options.vStart.coerceIn(0f, 1f - options.spanV.coerceIn(.02f, 1f)))
        glUniform1f(verticalFadeLoc, options.verticalFade.coerceIn(0f, 1f))
        glUniform1f(sbsModeLoc, if (sbsMode == 1) 1f else 0f)
        glClearColor(0f, 0f, 0f, 0f)
        glClear(GL_COLOR_BUFFER_BIT)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        check(glGetError() == GL_NO_ERROR && eglSwapBuffers(display, window)) { "draw failed" }
    }

    fun close(onClosed: () -> Unit = {}) = gl.post {
        closed = true
        if (display != EGL_NO_DISPLAY) {
            eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT)
            if (window != EGL_NO_SURFACE) eglDestroySurface(display, window)
            if (eglContext != EGL_NO_CONTEXT) eglDestroyContext(display, eglContext)
            eglReleaseThread()
            eglTerminate(display)
        }
        thread.quitSafely()
        onClosed()
    }

    private companion object {
        const val TAG = "ComicStereo"

        const val VERTEX = """
            attribute vec2 position;
            varying vec2 uv;
            void main() { gl_Position = vec4(position, 0., 1.); uv = position * .5 + .5; }
        """

        // Left eye occupies uv.x in [0,.5), right eye in [.5,1].
        // Both eyes sample depth at the same cyclopean coordinate, so the midpoint never slides.
        // The panel mesh and the render texture share the page's aspect ratio, so no stretching.
        const val FRAGMENT = """
            precision highp float;
            uniform sampler2D video;
            uniform highp sampler2D depthMap;
            uniform float strength;
            uniform float brightness;
            uniform float spanV;
            uniform float vStart;
            uniform float verticalFade;
            uniform float sbsMode;
            varying vec2 uv;
            vec3 sampleVideo(vec2 page) { return texture2D(video, page).rgb; }
            void main() {
                if (sbsMode > 0.5) {
                    // 外部已合成好的 SBS 帧：左眼在纹理左半、右眼在右半，直接按 uv 取样；
                    // 纹理第 0 行是画面顶部，所以纵向翻转一次。
                    gl_FragColor = vec4(texture2D(video, vec2(uv.x, 1. - uv.y)).rgb * brightness, 1.);
                    return;
                }
                vec2 p = vec2(fract(uv.x * 2.), uv.y);
                // 页面坐标（v=0 是页顶）：p.y=1 是画面上沿。滚动模式下只取 [vStart, vStart+spanV] 这段。
                float pageY = vStart + (1. - p.y) * spanV;
                float nearZ = texture2D(depthMap, vec2(p.x, pageY)).r;
                vec2 border = min(p, 1. - p);
                // 滚动模式下内容会滚出上下边，上下不能再衰减视差，否则会带一圈渐隐带。
                float edge = min(border.x, mix(1., border.y, verticalFade));
                float eye = uv.x < .5 ? -1. : 1.;
                float shift = eye * strength * smoothstep(.01, .09, edge);
                // Keep the screen plane fixed; compress distant disparities and ease small
                // fluctuations around zero, where speech bubbles and captions sit.
                float z = nearZ - .5;
                z *= smoothstep(0., .11, abs(z)) * (z < 0. ? .65 : 1.);
                vec3 rgb = sampleVideo(vec2(p.x + z * shift, pageY));
                gl_FragColor = vec4(rgb * brightness, 1.);
            }
        """
    }
}
