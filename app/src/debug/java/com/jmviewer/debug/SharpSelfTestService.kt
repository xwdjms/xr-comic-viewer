package com.jmviewer.debug

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import com.pico.spatial.core.ecs.LoadType
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.resource.GaussianSplattingResource
import com.jmviewer.panel.PanelSplitter
import com.jmviewer.panel.PanelSession
import kotlinx.coroutines.delay
import com.sharp.qnn.pipeline.QnnJni
import com.yuha.picosharpqnn.qnn.QnnSharpPipeline
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File

/** Debug-build-only device fixture; not included in the release APK. */
class SharpSelfTestService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Sharp device self-test", NotificationManager.IMPORTANCE_LOW))
        val notification: Notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("SHARP device self-test")
            .setContentText("Checking on-device inference")
            .build()
        startForeground(161, notification)
        val wake = (getSystemService(PowerManager::class.java)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jm:sharp-selftest")
        wake.acquire(12 * 60 * 1000L)
        scope.launch {
            try {
                if (intent?.action == ACTION_HD_PANEL) {
                    runHdPanelAttachTest()
                    return@launch
                }
                if (intent?.action == ACTION_SPLIT_TEST) {
                    val fixture = syntheticPanels()
                    val t0 = System.currentTimeMillis()
                    val boxes = PanelSplitter.split(fixture)
                    fixture.recycle()
                    Log.i(TAG, "SPLIT_TEST count=${boxes.size} ms=${System.currentTimeMillis() - t0} boxes=$boxes")
                    return@launch
                }
                val splitStart = System.currentTimeMillis()
                val panels = PanelSplitter.split(syntheticPanels())
                Log.i(TAG, "SHARP_SELFTEST split=${panels.size} ms=${System.currentTimeMillis() - splitStart} boxes=$panels")
                val input = File(getExternalFilesDir(null), "selftest_input.jpg")
                if (!input.exists() || input.length() < 1000) {
                    Log.e(TAG, "SHARP_SELFTEST input missing at ${input.absolutePath}")
                    return@launch
                }
                Log.i(TAG, "SHARP_SELFTEST input=${input.absolutePath} bytes=${input.length()}")
                val pipeline = QnnSharpPipeline(applicationContext)
                val logJob = launch {
                    pipeline.uiState.collect { s ->
                        Log.i(TAG, "SHARP_SELFTEST stage=${s.currentStage} progress=${s.progress} detail=${s.progressDetail} running=${s.isRunning}")
                    }
                }
                val started = System.currentTimeMillis()
                val result = runBlocking {
                    pipeline.convertPhoto(input, optimizePly = true, saveDirectly = false, buildMeshCaches = false)
                }
                logJob.cancel()
                result.fold(
                    onSuccess = { ply ->
                        val bytes = ply.length()
                        Log.i(TAG, "SHARP_SELFTEST SUCCESS ms=${System.currentTimeMillis() - started} ply=$ply bytes=$bytes")
                        val temp = ply.readBytes()
                        Log.i(TAG, "SHARP_SELFTEST header=${String(temp, 0, minOf(temp.size, 180), Charsets.US_ASCII).replace('\n', ' ')}")
                        Log.i(TAG, "SHARP_SELFTEST tail=${String(temp, maxOf(0, temp.size - 200), minOf(temp.size, 200), Charsets.US_ASCII).replace('\n', ' ')}")
                        val loadStart = System.currentTimeMillis()
                        runCatching {
                            val resource = GaussianSplattingResource.load(ply.absolutePath, LoadType.FROM_STORAGE)
                            Log.i(TAG, "SHARP_SELFTEST RESOURCE_LOADED ms=${System.currentTimeMillis() - loadStart} class=${resource.javaClass.name} ptr=${System.identityHashCode(resource)}")
                            resource.close()
                            Log.i(TAG, "SHARP_SELFTEST RESOURCE_CLOSED")
                        }.onFailure { e ->
                            Log.e(TAG, "SHARP_SELFTEST RESOURCE_LOAD_FAILED ms=${System.currentTimeMillis() - loadStart} ${e.javaClass.name}: ${e.message}", e)
                        }
                        val meshStart = System.currentTimeMillis()
                        val built = pipeline.buildProjectiveMeshCacheForPly(input, ply)
                        val glbFile = pipeline.projectiveMeshGlbFile(ply)
                        val alphaFile = pipeline.projectiveMeshAlphaFile(ply)
                        Log.i(TAG, "SHARP_SELFTEST PMESH_BUILD ok=$built ms=${System.currentTimeMillis() - meshStart} glb=${glbFile.exists()} size=${glbFile.length()} alpha=${alphaFile.exists()} asize=${alphaFile.length()}")
                        if (built) {
                            runCatching {
                                val ab = alphaFile.readBytes()
                                val hdr = java.nio.ByteBuffer.wrap(ab, 0, 8).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                                val aw = hdr.int
                                val ah = hdr.int
                                val src = BitmapFactory.decodeFile(input.absolutePath)
                                Log.i(TAG, "SHARP_SELFTEST PMESH_ALPHA w=$aw h=$ah bytes=${ab.size} bitmap=${src.width}x${src.height}")
                                val mw = src.width
                                val mh = src.height
                                val px = IntArray(mw * mh)
                                src.getPixels(px, 0, mw, 0, 0, mw, mh)
                                val maskBytes = ab.copyOfRange(8, 8 + aw * ah)
                                val rgba = ByteArray(mw * mh * 4)
                                val t0 = System.currentTimeMillis()
                                QnnJni.nativeApplyStraightAlphaMask(px, mw, mh, maskBytes, aw, ah, rgba, true)
                                val bmp = Bitmap.createBitmap(mw, mh, Bitmap.Config.ARGB_8888).apply {
                                    isPremultiplied = false
                                    copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(rgba))
                                }
                                Log.i(TAG, "SHARP_SELFTEST PMESH_MASK ok=true ms=${System.currentTimeMillis() - t0} bmp=${bmp.width}x${bmp.height} rx=${bmp.getPixel(mw / 2, mh / 2)} bytes=${rgba.size}")
                                src.recycle()
                                bmp.recycle()
                            }.onFailure { e ->
                                Log.e(TAG, "SHARP_SELFTEST PMESH_MASK_FAILED ${e.javaClass.name}: ${e.message}", e)
                            }
                            val meshLoadStart = System.currentTimeMillis()
                            runCatching {
                                val ent = runBlocking { Entity.loadSuspend(glbFile) }
                                var modelCount = 0
                                fun visit(e: Entity) {
                                    if (e.components.get<ModelComponent>() != null) modelCount++
                                    for (c in e.getChildren()) visit(c)
                                }
                                runBlocking(Dispatchers.Main) {
                                    visit(ent)
                                    runCatching { ent.destroy(true) }
                                }
                                Log.i(TAG, "SHARP_SELFTEST PMESH_GLB_LOADED ms=${System.currentTimeMillis() - meshLoadStart} models=$modelCount")
                            }.onFailure { e ->
                                Log.e(TAG, "SHARP_SELFTEST PMESH_GLB_FAILED ms=${System.currentTimeMillis() - meshLoadStart} ${e.javaClass.name}: ${e.message}", e)
                            }
                        }
                        val deleted = ply.delete()
                        Log.i(TAG, "SHARP_SELFTEST RESOURCE_AFTER_DELETE deleted=$deleted exists=${ply.exists()}")
                        listOf(glbFile, alphaFile).forEach { runCatching { it.delete() } }
                    },
                    onFailure = { e ->
                        Log.e(TAG, "SHARP_SELFTEST FAILED ms=${System.currentTimeMillis() - started} ${e.javaClass.name}: ${e.message}", e)
                    }
                )
                Log.i(TAG, "SHARP_SELFTEST finalState=${pipeline.uiState.value.copy(logs = emptyList())}")
            } catch (t: Throwable) {
                Log.e(TAG, "SHARP_SELFTEST EXCEPTION", t)
            } finally {
                runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                runCatching { if (wake.isHeld) wake.release() }
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    /** 走一遍分镜切分 + 生成 PLY + 独立窗口交接回调，验证旧叠层彻底移除。 */
    private suspend fun runHdPanelAttachTest() {
        var session: PanelSession? = null
        try {
            val input = File(getExternalFilesDir(null), "selftest_input.jpg")
            val bmp = BitmapFactory.decodeFile(input.absolutePath)
            Log.i(TAG, "HD_PANEL start input=${bmp?.width}x${bmp?.height}")
            if (bmp == null) return
            val s = PanelSession(applicationContext)
            session = s
            var handedFile: String? = null
            s.onSplatGenerated = { payload ->
                handedFile = payload.file.absolutePath
                Log.i(TAG, "HD_PANEL handoff path=${payload.file.name} points=${payload.bounds.vertexCount} zNear=${payload.bounds.zNear}")
                true // 模拟独立窗口接管；测试末尾自行删除
            }
            val t0 = System.currentTimeMillis()
            s.onPage("hd_panel_attach_test", bmp, true)
            var wait = 0
            while (s.panels.isEmpty() && wait < 150) {
                delay(40); wait++
            }
            Log.i(TAG, "HD_PANEL split panels=${s.panels.size} busy=${s.splitBusy} ms=${System.currentTimeMillis() - t0} status=${s.status}")
            if (s.panels.isEmpty()) return
            s.makeSplat(0)
            var elapsed = 0L
            while (s.splatBusy && elapsed < 90_000L) {
                delay(250)
                elapsed += 250
            }
            val handed = handedFile
            Log.i(TAG, "HD_PANEL result ms=${System.currentTimeMillis() - t0} busy=${s.splatBusy} handed=${handed != null} status=${s.status}")
            if (handed != null) runCatching { File(handed).delete() }
        } catch (t: Throwable) {
            Log.e(TAG, "HD_PANEL EXCEPTION", t)
        } finally {
            runCatching { session?.close() }
        }
    }

    private fun syntheticPanels(): Bitmap {
        val bmp = Bitmap.createBitmap(900, 1200, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        val fill = Paint().apply { style = Paint.Style.FILL }
        val line = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 7f; color = Color.BLACK }
        c.drawRect(40f, 48f, 430f, 680f, fill.apply { color = Color.rgb(180, 210, 230) })
        c.drawRect(470f, 48f, 860f, 680f, fill.apply { color = Color.rgb(240, 200, 180) })
        c.drawRect(40f, 715f, 860f, 1150f, fill.apply { color = Color.rgb(180, 225, 180) })
        c.drawRect(40f, 48f, 430f, 680f, line)
        c.drawRect(470f, 48f, 860f, 680f, line)
        c.drawRect(40f, 715f, 860f, 1150f, line)
        line.strokeWidth = 16f
        c.drawLine(470f, 120f, 700f, 600f, line)
        c.drawLine(90f, 600f, 390f, 90f, line)
        c.drawCircle(450f, 980f, 140f, line)
        return bmp
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "SharpSelfTest"
        private const val CHANNEL = "sharp_selftest"
        const val ACTION_HD_PANEL = "com.jmviewer.debug.HD_PANEL"
        const val ACTION_SPLIT_TEST = "com.jmviewer.debug.SPLIT_TEST"
    }
}
