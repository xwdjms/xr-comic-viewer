package com.jmviewer.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import com.jmviewer.JMApp
import com.jmviewer.image.ImageUnscrambler
import com.jmviewer.source.SourceIds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicInteger

/**
 * 前台下载服务：整章图片下载 → 解码去混淆 → 落盘为 00001.jpg。
 *
 * 已存在的文件直接跳过，因此中断后再点下载即为断点续传。
 * 进度实时写进 DownloadBus，界面能立刻看到反馈。
 */
class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    private val app: JMApp get() = application as JMApp

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android 8+ / 12+ 要求 startForegroundService 后必须尽快 startForeground
        ensureChannel()
        startForeground(NOTIF_ID, buildNotification("准备中…", 0, 0))

        when (intent?.action ?: ACTION_START) {
            ACTION_STOP -> {
                job?.cancel()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }

            ACTION_START -> {
                val albumId = intent?.getStringExtra(EXTRA_ALBUM_ID).orEmpty()
                val albumName = intent?.getStringExtra(EXTRA_ALBUM_NAME).orEmpty()
                val chapterId = intent?.getStringExtra(EXTRA_CHAPTER_ID).orEmpty()
                val chapterName = intent?.getStringExtra(EXTRA_CHAPTER_NAME).orEmpty()
                val chapterSort = intent?.getIntExtra(EXTRA_CHAPTER_SORT, 0) ?: 0
                val chapterCount = intent?.getIntExtra(EXTRA_CHAPTER_COUNT, 0) ?: 0
                if (chapterId.isNotBlank()) {
                    start(albumId, albumName, chapterId, chapterName, chapterSort, chapterCount)
                } else {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }

            else -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "下载", NotificationManager.IMPORTANCE_LOW),
                )
            }
        }
    }

    private fun buildNotification(text: String, progress: Int, max: Int): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        builder
            .setContentTitle("正在下载")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (max > 0) builder.setProgress(max, progress, false)
        return builder.build()
    }

    private fun notifyProgress(text: String, progress: Int, max: Int) {
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildNotification(text, progress, max))
        }
    }

    private fun start(
        albumId: String,
        albumName: String,
        chapterId: String,
        chapterName: String,
        chapterSort: Int,
        chapterCount: Int,
    ) {
        job?.cancel()
        job = scope.launch {
            var owner = albumId.ifBlank { chapterId }
            var total = 0
            val done = AtomicInteger(0)
            val failed = AtomicInteger(0)
            try {
                // 先占位一条「下载中」，界面立刻能显示出来
                DownloadBus.publish(
                    DownloadEntry(
                        albumId = owner,
                        albumName = albumName,
                        chapterId = chapterId,
                        chapterName = chapterName,
                        total = 0,
                        done = 0,
                        status = STATUS_RUNNING,
                        chapterSort = chapterSort,
                        chapterCount = chapterCount,
                        cover = "",
                        sourceKey = SourceIds.decodeAlbum(albumId)?.first.orEmpty(),
                    ),
                )

                val chapter = app.sources.chapter(chapterId, albumId)
                total = chapter.images.size
                owner = albumId.ifBlank { chapter.seriesId.ifBlank { chapterId } }
                val dir = downloadDir(owner, chapterId).apply { mkdirs() }
                val cover = ""

                val semaphore = Semaphore(4)
                val maxSide = app.prefs.maxImageSide
                var lastPublish = 0L

                fun publish() {
                    val d = done.get()
                    val f = failed.get()
                    val entry = DownloadEntry(
                        albumId = owner,
                        albumName = albumName,
                        chapterId = chapterId,
                        chapterName = chapterName,
                        total = total,
                        done = d,
                        dir = dir.absolutePath,
                        failed = f,
                        status = STATUS_RUNNING,
                        chapterSort = chapterSort,
                        chapterCount = chapterCount,
                        cover = cover,
                        sourceKey = chapter.sourceKey,
                    )
                    DownloadBus.publish(entry)
                    notifyProgress("$d/${total.ifZero(1)}", d, total)
                }

                publish()

                chapter.images.mapIndexed { index, name -> index to name }
                    .map { (index, name) ->
                        scope.launch {
                            semaphore.withPermit {
                                val target = File(dir, String.format("%05d.jpg", index + 1))
                                if (target.exists() && target.length() > 0) {
                                    done.incrementAndGet()
                                    return@withPermit
                                }
                                try {
                                    val bytes = app.sources.downloadBytes(chapter, name)
                                    val bitmap = ImageUnscrambler.decodeSampled(bytes, maxSide = maxSide)
                                    if (bitmap == null) {
                                        failed.incrementAndGet()
                                    } else {
                                        FileOutputStream(target).use { out ->
                                            bitmap.compress(
                                                android.graphics.Bitmap.CompressFormat.JPEG,
                                                95,
                                                out,
                                            )
                                        }
                                        bitmap.recycle()
                                        done.incrementAndGet()
                                    }
                                } catch (t: Throwable) {
                                    failed.incrementAndGet()
                                }
                                // 每 300ms 刷一次，避免高频写 StateFlow
                                val now = System.currentTimeMillis()
                                if (now - lastPublish > 300) {
                                    lastPublish = now
                                    publish()
                                }
                            }
                        }
                    }
                    .forEach { it.join() }

                writeChapterMeta(
                    dir = dir,
                    chapterId = chapterId,
                    chapterName = chapterName,
                    seriesId = chapter.seriesId,
                    images = chapter.images,
                    total = total,
                    failed = failed.get(),
                )

                val finalEntry = DownloadEntry(
                    albumId = owner,
                    albumName = albumName,
                    chapterId = chapterId,
                    chapterName = chapterName,
                    total = total,
                    done = done.get(),
                    dir = dir.absolutePath,
                    time = System.currentTimeMillis(),
                    failed = failed.get(),
                    cover = cover,
                    chapterSort = chapterSort,
                    chapterCount = chapterCount,
                    status = if (failed.get() > 0 && done.get() == 0) STATUS_FAILED else STATUS_DONE,
                    sourceKey = chapter.sourceKey,
                )
                app.library.upsertDownload(finalEntry)
                DownloadBus.publish(finalEntry)
                notifyProgress("完成 ${done.get()}/$total", total, total)
                delay(1500)
                // 完成后把任务从「进行中」列表里撤掉，避免界面一直转圈
                DownloadBus.clear(chapterId)
            } catch (t: Throwable) {
                notifyProgress("失败：${t.message}", 0, 0)
                DownloadBus.publish(
                    DownloadEntry(
                        albumId = owner,
                        albumName = albumName,
                        chapterId = chapterId,
                        chapterName = chapterName,
                        total = total,
                        done = done.get(),
                        failed = failed.get(),
                        status = STATUS_FAILED,
                        chapterSort = chapterSort,
                        chapterCount = chapterCount,
                    ),
                )
            } finally {
                delay(800)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun Int.ifZero(fallback: Int): Int = if (this <= 0) fallback else this

    private fun writeChapterMeta(
        dir: File,
        chapterId: String,
        chapterName: String,
        seriesId: String,
        images: List<String>,
        total: Int,
        failed: Int,
    ) {
        runCatching {
            val json = JSONObject()
                .put("id", chapterId)
                .put("name", chapterName)
                .put("seriesId", seriesId)
                .put("total", total)
                .put("failed", failed)
                .put("images", images.joinToString(","))
            File(dir, "chapter.json").writeText(json.toString())
        }
    }

    private fun downloadDir(albumId: String, chapterId: String): File =
        File(app.getExternalFilesDir(null) ?: app.filesDir, "downloads/$albumId/$chapterId")

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "jm_download"
        private const val NOTIF_ID = 1001

        const val STATUS_RUNNING = 0
        const val STATUS_DONE = 1
        const val STATUS_FAILED = 2

        const val ACTION_START = "com.jmviewer.action.DOWNLOAD_START"
        const val ACTION_STOP = "com.jmviewer.action.DOWNLOAD_STOP"
        const val EXTRA_ALBUM_ID = "album_id"
        const val EXTRA_ALBUM_NAME = "album_name"
        const val EXTRA_CHAPTER_ID = "chapter_id"
        const val EXTRA_CHAPTER_NAME = "chapter_name"
        const val EXTRA_CHAPTER_SORT = "chapter_sort"
        const val EXTRA_CHAPTER_COUNT = "chapter_count"

        fun start(
            context: Context,
            albumId: String,
            albumName: String,
            chapterId: String,
            chapterName: String,
            chapterSort: Int = 0,
            chapterCount: Int = 0,
        ) {
            val intent = Intent(context, DownloadService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_ALBUM_ID, albumId)
                putExtra(EXTRA_ALBUM_NAME, albumName)
                putExtra(EXTRA_CHAPTER_ID, chapterId)
                putExtra(EXTRA_CHAPTER_NAME, chapterName)
                putExtra(EXTRA_CHAPTER_SORT, chapterSort)
                putExtra(EXTRA_CHAPTER_COUNT, chapterCount)
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }
    }
}
