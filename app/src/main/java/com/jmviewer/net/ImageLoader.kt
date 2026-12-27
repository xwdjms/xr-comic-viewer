package com.jmviewer.net

import android.content.Context
import android.graphics.Bitmap
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.key.Keyer
import coil.request.Options
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Coil 用的图片请求描述：URL + 规则源给出的请求头。 */
data class JmImageRequest(
    val url: String,
    val chapterId: String = "",
    val fileName: String = "",
    val scrambleId: Long = 0L,
    val headers: Map<String, String> = emptyMap(),
)

object ImageRequests {
    fun cover(url: String, headers: Map<String, String> = emptyMap()) =
        JmImageRequest(url = url, headers = headers)

    fun photo(
        url: String,
        chapterId: String = "",
        fileName: String = "",
        scrambleId: Long = 0L,
        headers: Map<String, String> = emptyMap(),
    ) = JmImageRequest(url, chapterId, fileName, scrambleId, headers)
}

/** 统一走 OkHttp 拉图：带规则源 onImageLoad/onThumbnailLoad 返回的请求头。 */
class JmImageFetcher(
    private val data: JmImageRequest,
    private val options: Options,
) : Fetcher {

    override suspend fun fetch(): FetchResult = withContext(Dispatchers.IO) {
        val builder = Request.Builder().url(data.url)
        data.headers.forEach { (k, v) -> builder.header(k, v) }
        if (data.headers.keys.none { it.equals("User-Agent", true) }) {
            builder.header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36")
        }

        val bytes = http.newCall(builder.get().build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code} ${data.url}")
            resp.body?.bytes() ?: throw IOException("empty body")
        }

        SourceResult(
            source = ImageSource(Buffer().write(bytes), options.context),
            mimeType = null,
            dataSource = DataSource.NETWORK,
        )
    }

    class Factory : Fetcher.Factory<JmImageRequest> {
        override fun create(data: JmImageRequest, options: Options, imageLoader: ImageLoader): Fetcher =
            JmImageFetcher(data, options)
    }

    private companion object {
        val http: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}

/** 磁盘缓存键要区分请求头，避免同一图片 URL 在不同 Referer 下串缓存。 */
class JmImageKeyer : Keyer<JmImageRequest> {
    override fun key(data: JmImageRequest, options: Options): String? {
        val headerKey = data.headers.toSortedMap().entries.joinToString("&") { "${it.key}=${it.value}" }
        return "${data.url}#${headerKey.hashCode()}#${data.chapterId}"
    }
}

fun buildImageLoader(context: Context): ImageLoader = ImageLoader.Builder(context)
    .components {
        add(JmImageFetcher.Factory())
        add(JmImageKeyer())
    }
    .crossfade(true)
    .respectCacheHeaders(false)
    .build()
