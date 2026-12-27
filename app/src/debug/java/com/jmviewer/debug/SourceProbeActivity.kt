package com.jmviewer.debug

import android.app.Activity
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.util.Log
import com.jmviewer.JMApp
import com.jmviewer.data.DownloadService
import com.jmviewer.data.FavoriteEntry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import java.io.File

/**
 * 仅存在于 debug 构建的端到端自检入口（不进入 release）。
 * adb shell am start -n com.xrcomic.viewer/com.jmviewer.debug.SourceProbeActivity -e url http://10.0.2.2:8765/xr_demo.js
 */
class SourceProbeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent?.getStringExtra("url") ?: "http://10.0.2.2:8765/xr_demo.js"
        val describeOnly = intent?.getBooleanExtra("describeOnly", false) == true
        val live = intent?.getBooleanExtra("live", false) == true
        val modelsOnly = intent?.getBooleanExtra("modelsOnly", false) == true
        val keyword = intent?.getStringExtra("keyword") ?: "漫画"
        val category = intent?.getStringExtra("category")?.toIntOrNull() ?: 0
        Thread {
            runBlocking {
                when {
                    modelsOnly -> probeBundledModels()
                    describeOnly -> probeDescribe(url)
                    live -> probeLive(url, keyword, category)
                    else -> probe(url)
                }
            }
            runOnUiThread { finish() }
        }.start()
    }

    private fun append(line: String) {
        Log.i("XRProbe", line)
        File(filesDir, "xr_probe_result.txt").appendText(line + "\n")
    }

    private suspend fun probe(url: String) {
        val out = File(filesDir, "xr_probe_result.txt")
        out.writeText("")
        try {
            val app = application as JMApp
            val desc = app.sources.importFromUrl(url) { append("stage=$it") }
            append("IMPORT ok key=${desc.key} name=${desc.name} version=${desc.version} explore=${desc.explore}")
            app.sources.selectSource(desc.key)

            val search = app.sources.search(desc.key, "演示", 1)
            append("SEARCH items=${search.items.size} first=${search.items.firstOrNull()?.let { it.name + "|" + it.cover + "|" + it.author }}")
            val browse = app.sources.browse(desc.key, 0, 1)
            append("BROWSE items=${browse.items.size} total=${browse.total}")
            val item = browse.items.firstOrNull() ?: error("no browse items")
            val album = app.sources.album(item.id)
            append("ALBUM id=${album.id} name=${album.name} authors=${album.authors} tags=${album.tags} chapters=${album.series.size} related=${album.related.size} cover=${album.cover} coverHeaders=${album.coverHeaders}")
            val chapter = app.sources.chapter(album.series.first().id, album.id)
            append("CHAPTER id=${chapter.id} pages=${chapter.images.size} headers=${chapter.imageHeaders}")
            album.series.drop(1).forEach { s ->
                val c = app.sources.chapter(s.id, album.id)
                append("CHAPTER_EXTRA id=${c.id} pages=${c.images.size}")
            }
            val headers = app.sources.imageHeaders(chapter, chapter.images.first())
            append("IMAGE_HEADERS=$headers")
            val bytes = app.sources.downloadBytes(chapter, chapter.images.first())
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            append("IMAGE_DOWNLOAD bytes=${bytes.size} size=${bounds.outWidth}x${bounds.outHeight}")
            val comments = app.sources.comments(album.id, album.subId, 1)
            append("COMMENTS count=${comments.items.size} first=${comments.items.firstOrNull()?.user}|${comments.items.firstOrNull()?.content}")
            val fav = FavoriteEntry(
                sourceKey = album.sourceKey, albumId = album.id, name = album.name,
                cover = album.cover, coverHeaders = album.coverHeaders,
                author = album.authors.joinToString(" / "), tags = album.tags,
            )
            val added = app.library.toggleFavorite(fav)
            delay(500)
            app.library.reload()
            append("FAVORITE toggle=$added persisted=${app.library.isFavorite(album.sourceKey, album.id)} count=${app.library.favorites().size}")

            DownloadService.start(app, album.id, album.name, chapter.id, album.series.first().name, 0, album.series.size)
            var finished = false
            for (i in 0 until 50) {
                delay(300)
                val d = app.library.downloadFor(chapter.id)
                if (d != null && d.status != DownloadService.STATUS_RUNNING) {
                    val files = File(d.dir).listFiles { f -> f.name.endsWith(".jpg") }?.size ?: 0
                    append("DOWNLOAD status=${d.status} done=${d.done}/${d.total} files=$files")
                    finished = true
                    break
                }
            }
            if (!finished) append("DOWNLOAD timeout")
            append("PROBE_DONE")
        } catch (t: Throwable) {
            append("PROBE_FAIL ${t.javaClass.name}: ${t.message}")
            Log.e("XRProbe", "probe failed", t)
        }
    }

    private suspend fun probeDescribe(url: String) {
        val out = File(filesDir, "xr_probe_result.txt")
        out.writeText("")
        try {
            val app = application as JMApp
            val desc = app.sources.importFromUrl(url) { append("stage=$it") }
            append("IMPORT ok key=${desc.key} name=${desc.name} version=${desc.version} explore=${desc.explore} url=${desc.url}")
            append("PROBE_DONE")
        } catch (t: Throwable) {
            append("PROBE_FAIL ${t.javaClass.name}: ${t.message}")
        }
    }

    private suspend fun probeBundledModels() {
        val out = File(filesDir, "xr_probe_result.txt")
        out.writeText("")
        try {
            val app = application as JMApp
            val pipeline = app.sharpPipeline
            val start = System.currentTimeMillis()
            val installed = pipeline.ensureBundledModelsInstalled(force = true)
            val elapsed = System.currentTimeMillis() - start
            append("MODEL_INSTALL ok=$installed elapsedMs=$elapsed")
            val dir = File(pipeline.baseExternalDir(), "qnn_bin/v81")
            dir.listFiles()?.filter { it.name.endsWith(".bin") }?.sortedBy { it.name }?.forEach { f ->
                append("MODEL_FILE ${f.name} size=${f.length()}")
            }
            append("MODEL_STATE cached=${pipeline.uiState.value.cachedBinCount} ready=${pipeline.isModelEngineReady()} missing=${pipeline.missingDlcFileNames()}")
            append("MODEL_PROBE_DONE")
        } catch (t: Throwable) {
            append("MODEL_PROBE_FAIL ${t.javaClass.name}: ${t.message}")
        }
    }

    private suspend fun probeLive(url: String, keyword: String, category: Int) {
        val out = File(filesDir, "xr_probe_result.txt")
        out.writeText("")
        try {
            val app = application as JMApp
            val desc = app.sources.importFromUrl(url) { append("stage=$it") }
            append("IMPORT ok key=${desc.key} name=${desc.name} version=${desc.version} explore=${desc.explore}")
            app.sources.selectSource(desc.key)

            val browseRes = runCatching { app.sources.browse(desc.key, category, 1) }
            val browse = browseRes.getOrNull()
            if (browse != null) {
                append("BROWSE ok count=${browse.items.size} total=${browse.total} names=${browse.items.take(5).map { it.name }}")
            } else {
                append("BROWSE_FAIL ${browseRes.exceptionOrNull()?.message}")
            }

            val searchRes = runCatching { app.sources.search(desc.key, keyword, 1) }
            val search = searchRes.getOrNull()
            if (search != null) {
                append("SEARCH ok keyword=$keyword count=${search.items.size} names=${search.items.take(5).map { it.name }}")
            } else {
                append("SEARCH_FAIL ${searchRes.exceptionOrNull()?.message}")
            }
            val item = search?.items?.firstOrNull() ?: browse?.items?.firstOrNull()
                ?: error("search/browse returned no items")
            append("PICK id=${item.id} name=${item.name} author=${item.author} cover=${item.cover}")

            val album = app.sources.album(item.id)
            append("ALBUM name=${album.name} authors=${album.authors} chapters=${album.series.size} related=${album.related.size} cover=${album.cover}")
            val chapter = app.sources.chapter(album.series.first().id, album.id)
            append("CHAPTER pages=${chapter.images.size} first=${chapter.images.firstOrNull()}")
            val headers = app.sources.imageHeaders(chapter, chapter.images.first())
            append("IMAGE_HEADERS=$headers")
            val imgRes = runCatching { app.sources.downloadBytes(chapter, chapter.images.first()) }
            val bytes = imgRes.getOrNull()
            if (bytes != null) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                append("IMAGE_DOWNLOAD bytes=${bytes.size} size=${bounds.outWidth}x${bounds.outHeight}")
            } else {
                append("IMAGE_DOWNLOAD_FAIL ${imgRes.exceptionOrNull()?.message}")
            }
            val comments = runCatching { app.sources.comments(album.id, album.subId, 1) }
            append("COMMENTS count=${comments.getOrNull()?.items?.size ?: -1} error=${comments.exceptionOrNull()?.message}")
            append("LIVE_DONE")
        } catch (t: Throwable) {
            append("LIVE_FAIL ${t.javaClass.name}: ${t.message}")
            Log.e("XRProbe", "live probe failed", t)
        }
    }
}
