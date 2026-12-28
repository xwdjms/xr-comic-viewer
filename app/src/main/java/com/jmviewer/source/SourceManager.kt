package com.jmviewer.source

import android.content.Context
import com.jmviewer.data.AlbumComment
import com.jmviewer.data.AlbumDetail
import com.jmviewer.data.ChapterDetail
import com.jmviewer.data.ComicItem
import com.jmviewer.data.CommentPage
import com.jmviewer.data.Prefs
import com.jmviewer.data.SearchResult
import com.jmviewer.data.SeriesItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.File
import java.nio.ByteBuffer
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class SourceException(message: String) : Exception(message)

@Serializable
data class SourceDescriptor(
    val key: String,
    val name: String,
    val version: String = "1.0",
    val url: String = "",
    val minAppVersion: String = "",
    val explore: List<String> = emptyList(),
)

/** 作品 / 章节 ID 编码：避免不同漫画源使用相同原始 ID 时互相撞车。 */
object SourceIds {
    private const val ALBUM_PREFIX = "xra1:"
    private const val CHAPTER_PREFIX = "xrc1:"

    private fun pack(first: String, second: String): String {
        val a = first.toByteArray(Charsets.UTF_8)
        val b = second.toByteArray(Charsets.UTF_8)
        val bytes = ByteBuffer.allocate(4 + a.size + b.size).putInt(a.size).put(a).put(b).array()
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun unpack(value: String): Pair<String, String>? {
        return try {
            val bytes = Base64.getUrlDecoder().decode(value)
            if (bytes.size < 4) return null
            val n = ByteBuffer.wrap(bytes, 0, 4).int
            if (n < 0 || n > bytes.size - 4) return null
            String(bytes, 4, n, Charsets.UTF_8) to String(bytes, 4 + n, bytes.size - 4 - n, Charsets.UTF_8)
        } catch (_: Throwable) {
            null
        }
    }

    fun encodeAlbum(sourceKey: String, rawId: String): String = ALBUM_PREFIX + pack(sourceKey, rawId)

    fun decodeAlbum(token: String): Pair<String, String>? {
        if (!token.startsWith(ALBUM_PREFIX)) return null
        return unpack(token.removePrefix(ALBUM_PREFIX))?.takeIf { it.first.isNotBlank() }
    }

    fun encodeChapter(albumToken: String, epId: String): String =
        CHAPTER_PREFIX + pack(albumToken, epId)

    fun decodeChapter(token: String): Pair<String, String>? {
        if (!token.startsWith(CHAPTER_PREFIX)) return null
        return unpack(token.removePrefix(CHAPTER_PREFIX))
    }
}

/** 漫画源注册表与统一数据入口：内置 6 条可切换/删除的规则，也支持用户继续导入。 */
class SourceManager(
    context: Context,
    private val prefs: Prefs,
) {
    private val app = context.applicationContext
    private val dir = File(app.filesDir, "sources").apply { mkdirs() }
    private val indexFile = File(dir, "index.json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    private val runtimes = ConcurrentHashMap<String, VeneraJsRuntime>()
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    private val _sources = MutableStateFlow<List<SourceDescriptor>>(emptyList())
    val sources: StateFlow<List<SourceDescriptor>> = _sources.asStateFlow()

    /** 当前源 key；没有任何导入源或未选中时为 ""。 */
    private val _activeKey = MutableStateFlow("")
    val activeKey: StateFlow<String> = _activeKey.asStateFlow()

    /** 随 APK 内置的 6 条实测可用规则；看漫画排第一并作为默认首页，优酷漫画排最后。 */
    private val bundledRules = listOf(
        SourceDescriptor(
            key = "kanman", name = "看漫画", version = "1.0.0",
            url = "https://raw.githubusercontent.com/token1008/venera-cn-64bit/main/sources-direct/kanman.js",
            minAppVersion = "1.0.0",
            explore = listOf(
                "全部", "热血", "玄幻", "恋爱", "古风", "搞笑", "穿越", "修真", "都市",
                "冒险", "生活", "漫改", "霸总", "神魔", "武侠", "科幻", "游戏", "动作",
                "悬疑", "战争", "历史", "萝莉", "连载", "完结", "精品",
            ),
        ),
        SourceDescriptor(
            key = "acqq", name = "腾讯漫画", version = "1.0.0",
            url = "https://raw.githubusercontent.com/token1008/venera-cn-64bit/main/sources-direct/acqq.js",
            minAppVersion = "1.0.0",
            explore = listOf(
                "全部", "条漫", "独家", "完结", "日漫", "韩漫", "恋爱", "玄幻", "热血",
                "悬疑", "少女", "科幻", "逗比", "校园", "都市", "治愈", "恐怖", "妖怪",
                "飙升榜", "畅销榜", "新作榜", "真香榜", "连载中", "免费作品",
            ),
        ),
        SourceDescriptor(
            key = "mkzhan", name = "漫客栈", version = "1.0.0",
            url = "https://raw.githubusercontent.com/token1008/venera-cn-64bit/main/sources-direct/mkzhan.js",
            minAppVersion = "1.0.0",
            explore = listOf(
                "全部", "更新时间", "连载", "完结", "免费", "VIP", "独家", "少年",
                "少女", "青年", "霸总", "修真", "恋爱", "校园", "冒险", "搞笑", "热血",
                "玄幻", "悬疑", "恐怖", "古风", "穿越", "竞技", "百合",
            ),
        ),
        SourceDescriptor(
            key = "zymk", name = "知音漫客", version = "1.0.0",
            url = "https://raw.githubusercontent.com/token1008/venera-cn-64bit/main/sources-direct/zymk.js",
            minAppVersion = "1.0.0",
            explore = listOf(
                "全部", "热血", "搞笑", "玄幻", "生活", "恋爱", "动作", "战争", "历史",
                "穿越", "后宫", "都市", "漫改", "连载", "完结", "少男", "少女", "青年",
                "修真", "霸总", "古风", "游戏", "武侠",
            ),
        ),
        SourceDescriptor(
            key = "comick", name = "Comick", version = "1.2.0",
            url = "https://raw.githubusercontent.com/venera-app/venera-configs/main/comick.js",
            minAppVersion = "1.4.0", explore = listOf("comick"),
        ),
        SourceDescriptor(
            key = "ykmh", name = "优酷漫画", version = "1.0.0",
            url = "https://raw.githubusercontent.com/venera-app/venera-configs/main/ykmh.js",
            minAppVersion = "1.4.0", explore = listOf("优酷漫画"),
        ),
    )

    init {
        seedBundledRulesIfNeeded()
        migrateBundledLayoutIfNeeded()
        val loaded = loadIndex()
        _sources.value = loaded
        val wanted = prefs.activeSource
        val active = loaded.firstOrNull { it.key == wanted }?.key ?: loaded.firstOrNull()?.key.orEmpty()
        _activeKey.value = active
        if (prefs.activeSource != active) prefs.activeSource = active
    }

    /**
     * 首次安装释放 6 条内置规则；只自动执行一次，用户之后主动删光时保持空配置，
     * 由首页提示添加，或手动点设置里的「恢复内置规则」。
     */
    private fun seedBundledRulesIfNeeded() {
        if (prefs.bundledRulesSeeded) return
        prefs.bundledRulesSeeded = true
        if (loadIndex().isNotEmpty()) return
        runCatching {
            installBundledRules(overwrite = true)
            prefs.activeSource = DEFAULT_SOURCE_KEY
            prefs.bundledRulesLayoutVersion = BUNDLED_LAYOUT_VERSION
        }
    }

    /**
     * 3.1.0 布局迁移：看漫画设为首页、优酷漫画移到最后。
     * 只调整已安装内置源的顺序，不恢复用户主动删除的规则，也不动自定义导入源。
     * 旧默认首页 ykmh 只迁移一次到 kanman；用户手动选过的其他源保持不变。
     */
    private fun migrateBundledLayoutIfNeeded() {
        if (prefs.bundledRulesLayoutVersion >= BUNDLED_LAYOUT_VERSION) return
        val existing = loadIndex()
        if (existing.isNotEmpty()) {
            _sources.value = orderSources(existing)
            saveIndex()
        }
        if (prefs.activeSource.isBlank() || prefs.activeSource == "ykmh") {
            prefs.activeSource = DEFAULT_SOURCE_KEY
        }
        prefs.bundledRulesLayoutVersion = BUNDLED_LAYOUT_VERSION
    }

    private fun orderSources(list: List<SourceDescriptor>): List<SourceDescriptor> {
        val orderedBundled = bundledRules.mapNotNull { b -> list.firstOrNull { it.key == b.key } }
        val custom = list.filter { d -> bundledRules.none { it.key == d.key } }.sortedBy { it.name.lowercase() }
        return orderedBundled + custom
    }

    /** 恢复全部内置规则（覆盖内置脚本，保留用户自己另外导入的规则）。返回内置规则数量。 */
    fun restoreBundledRules(): Int {
        installBundledRules(overwrite = true)
        if (_activeKey.value.isBlank()) {
            _activeKey.value = DEFAULT_SOURCE_KEY
            prefs.activeSource = DEFAULT_SOURCE_KEY
        }
        return bundledRules.size
    }

    private fun installBundledRules(overwrite: Boolean) {
        val existing = _sources.value.associateBy { it.key }.toMutableMap()
        for (desc in bundledRules) {
            val target = scriptPath(desc.key)
            if (overwrite || !target.exists() || target.length() == 0L) {
                app.assets.open("rules/${desc.key}.js").use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                }
            }
            runtimes.remove(desc.key)
            existing[desc.key] = desc
        }
        _sources.value = orderSources(existing.values.toList())
        saveIndex()
    }

    fun selectSource(key: String) {
        if (_sources.value.none { it.key == key }) return
        _activeKey.value = key
        prefs.activeSource = key
    }

    fun scriptPath(key: String): File = File(dir, "${safeFileName(key)}.js")

    private fun safeFileName(key: String): String = key.replace(Regex("[^A-Za-z0-9_.-]"), "_")

    private fun loadIndex(): List<SourceDescriptor> = runCatching {
        if (!indexFile.exists()) emptyList()
        else json.decodeFromString<List<SourceDescriptor>>(indexFile.readText())
    }.getOrDefault(emptyList()).filter { it.key.isNotBlank() && scriptPath(it.key).exists() }

    private fun saveIndex() {
        val tmp = File(dir, "index.json.tmp")
        tmp.writeText(json.encodeToString(_sources.value))
        if (indexFile.exists()) indexFile.delete()
        tmp.renameTo(indexFile)
    }

    private suspend fun runtimeFor(key: String): VeneraJsRuntime {
        if (key.isBlank()) throw SourceException("还没有配置漫画源，请先到设置添加规则")
        runtimes[key]?.let { return it }
        val script = withContext(Dispatchers.IO) {
            val f = scriptPath(key)
            if (!f.exists()) throw SourceException("漫画源脚本不存在：$key")
            f.readText()
        }
        return runtimes.computeIfAbsent(key) { VeneraJsRuntime(app, key, script) }
    }

    /** 校验并导入（同 key 覆盖）。返回实际注册的描述符。 */
    suspend fun importScript(rawScript: String, sourceUrl: String = "", onStage: (String) -> Unit = {}): SourceDescriptor {
        val script = rawScript.trim().removePrefix("\uFEFF")
        if (script.length < 40) throw SourceException("脚本内容过短")
        if (script.length > 512 * 1024) throw SourceException("脚本超过 512KB 上限")
        if (!Regex("""class\s+[A-Za-z_$][\w$]*\s+extends\s+ComicSource""").containsMatchIn(script)) {
            throw SourceException("未找到 class ... extends ComicSource，请导入 Venera 漫画源 JS")
        }
        onStage("正在校验源脚本…")
        val preview = VeneraJsRuntime(app, "import_preview", script)
        val desc = preview.describe()
        val key = desc.key.trim()
        if (!Regex("^[A-Za-z0-9_.-]{1,64}$").matches(key)) throw SourceException("源 key 不合法：$key")
        onStage("正在安装 ${desc.name}…")
        withContext(Dispatchers.IO) {
            scriptPath(key).writeText(script)
            runtimes.remove(key)
            val next = _sources.value.filterNot { it.key == key } + desc.copy(url = desc.url.ifBlank { sourceUrl })
            _sources.value = orderSources(next)
            saveIndex()
        }
        return desc
    }

    suspend fun importFromUrl(url: String, onStage: (String) -> Unit = {}): SourceDescriptor = withContext(Dispatchers.IO) {
        val clean = url.trim()
        if (!clean.startsWith("http://") && !clean.startsWith("https://")) throw SourceException("请输入 http(s) 脚本地址")
        onStage("正在下载脚本…")
        val text = http.newCall(Request.Builder().url(clean).header("User-Agent", "XR-Comic-Viewer/3.1").build()).execute()
            .use { resp ->
                if (!resp.isSuccessful) throw SourceException("下载失败：HTTP ${resp.code}")
                resp.body?.string().orEmpty()
            }
        if (text.isBlank()) throw SourceException("脚本地址返回空内容")
        importScript(text, clean, onStage)
    }

    suspend fun removeSource(key: String) {
        if (_sources.value.none { it.key == key }) return
        withContext(Dispatchers.IO) {
            scriptPath(key).delete()
            runtimes.remove(key)
            _sources.value = _sources.value.filterNot { it.key == key }
            saveIndex()
        }
        if (_activeKey.value == key) {
            val next = _sources.value.firstOrNull()?.key.orEmpty()
            _activeKey.value = next
            prefs.activeSource = next
        }
    }

    // ------------------------------------------------------------------ 列表映射

    private fun valueToString(v: Any?): String? = when (v) {
        null, JSONObject.NULL -> null
        is String -> v
        is Number, is Boolean -> v.toString()
        is JSONArray -> (0 until v.length()).mapNotNull { valueToString(v.opt(it)) }.joinToString(" / ").takeIf { it.isNotBlank() }
        else -> null
    }

    private fun firstString(o: JSONObject, vararg keys: String): String {
        for (k in keys) {
            val s = valueToString(o.opt(k))?.trim()
            if (!s.isNullOrBlank()) return s
        }
        return ""
    }

    private fun flattenTags(value: Any?): List<String> {
        val out = LinkedHashSet<String>()
        fun walk(v: Any?) {
            when (v) {
                null, JSONObject.NULL -> {}
                is String -> if (v.isNotBlank()) out.add(v.trim())
                is JSONArray -> for (i in 0 until v.length()) walk(v.opt(i))
                is JSONObject -> {
                    val named = firstString(v, "name", "title", "label", "value")
                    if (named.isNotBlank()) out.add(named)
                    else v.keys().forEach { k -> walk(v.opt(k)) }
                }
            }
        }
        walk(value)
        return out.toList()
    }

    private fun normalizeImageUrl(raw: String): String {
        val s = raw.trim()
        return when {
            s.startsWith("//") -> "https:$s"
            else -> s
        }
    }

    private fun mapComic(o: JSONObject, sourceKey: String): ComicItem? {
        val rawId = firstString(o, "id")
        if (rawId.isBlank()) return null
        val name = firstString(o, "title", "name")
        val author = firstString(o, "author", "authors", "artist", "subtitle", "subTitle")
        val tags = flattenTags(o.opt("tags"))
        return ComicItem(
            id = SourceIds.encodeAlbum(sourceKey, rawId),
            name = name.ifBlank { "未命名" },
            author = author,
            category = firstString(o, "category").ifBlank { tags.firstOrNull().orEmpty() },
            tags = tags,
            cover = normalizeImageUrl(firstString(o, "cover")),
            sourceKey = sourceKey,
        )
    }

    private suspend fun resolveForItems(
        items: List<ComicItem>,
        runtime: VeneraJsRuntime,
        extra: List<String> = emptyList(),
    ): Map<String, Map<String, String>> {
        val urls = (items.map { it.cover } + extra).filter { it.isNotBlank() }.distinct()
        if (urls.isEmpty()) return emptyMap()
        val resolved = runCatching { runtime.thumbnails(urls) }.getOrDefault(emptyList())
        val byInput = urls.mapIndexedNotNull { i, raw -> resolved.getOrNull(i)?.let { raw to it } }.toMap()
        return byInput.mapValues { it.value.headers }
    }

    private fun mapComicList(data: Any?, sourceKey: String): List<ComicItem> {
        val arr = data as? JSONArray ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { mapComic(it, sourceKey) } }
            .distinctBy { it.id }
    }

    // ------------------------------------------------------------------ 发现 / 搜索

    suspend fun search(sourceKey: String, keyword: String, page: Int): SearchResult {
        val rt = runtimeFor(sourceKey)
        val r = rt.search(keyword.trim(), page)
        if (!r.ok) throw SourceException(r.error.ifBlank { "搜索失败" })
        val obj = r.data as? JSONObject ?: throw SourceException("搜索结果格式异常")
        var items = mapComicList(obj.optJSONArray("comics"), sourceKey)
        val maxPage = obj.optInt("maxPage", page).coerceIn(1, 10_000)
        val headers = resolveForItems(items, rt)
        items = items.map { it.copy(coverHeaders = headers[it.cover] ?: emptyMap()) }
        return SearchResult(
            total = if (maxPage > page) maxPage * 20 else (page - 1) * 20 + items.size,
            page = page,
            items = items,
        )
    }

    suspend fun browse(sourceKey: String, categoryIndex: Int, page: Int): SearchResult {
        val rt = runtimeFor(sourceKey)
        val r = rt.explore(categoryIndex, page)
        if (!r.ok) throw SourceException(r.error.ifBlank { "发现页加载失败" })
        val obj = r.data as? JSONObject ?: throw SourceException("发现页数据格式异常")
        var items = mapComicList(obj.optJSONArray("comics"), sourceKey)
        val maxPage = obj.optInt("maxPage", page).coerceIn(1, 10_000)
        val headers = resolveForItems(items, rt)
        items = items.map { it.copy(coverHeaders = headers[it.cover] ?: emptyMap()) }
        return SearchResult(
            total = if (maxPage > page) maxPage * 20 else (page - 1) * 20 + items.size,
            page = page,
            items = items,
        )
    }

    // ------------------------------------------------------------------ 详情

    private fun decodeAlbumOrThrow(albumId: String): Pair<String, String> =
        SourceIds.decodeAlbum(albumId) ?: throw SourceException("无效的作品来源，请在当前漫画源中重新打开作品")

    suspend fun album(albumId: String): AlbumDetail {
        val (key, rawId) = decodeAlbumOrThrow(albumId)
        val rt = runtimeFor(key)
        val r = rt.info(rawId)
        if (!r.ok) throw SourceException(r.error.ifBlank { "作品详情加载失败" })
        val d = r.data as? JSONObject ?: throw SourceException("作品详情格式异常")
        val encoded = SourceIds.encodeAlbum(key, rawId)
        val chapters = d.optJSONArray("chapters") ?: JSONArray()
        val series = (0 until chapters.length()).mapNotNull { i ->
            val c = chapters.optJSONObject(i) ?: return@mapNotNull null
            val epId = firstString(c, "id")
            val title = firstString(c, "title", "name").ifBlank { "第 ${i + 1} 话" }
            SeriesItem(SourceIds.encodeChapter(encoded, epId), title, i + 1)
        }.ifEmpty { listOf(SeriesItem(SourceIds.encodeChapter(encoded, ""), "开始阅读", 1)) }

        val relatedRaw = mapComicList(d.optJSONArray("recommend"), key)
        val mainCoverRaw = normalizeImageUrl(firstString(d, "cover"))
        val coverHeaders = resolveForItems(relatedRaw, rt, extra = listOf(mainCoverRaw).filter { it.isNotBlank() })
        val related = relatedRaw.map { it.copy(coverHeaders = coverHeaders[it.cover].orEmpty()) }
        val rawMainHeaders = coverHeaders[mainCoverRaw].orEmpty()

        var authors = flattenTags(d.opt("authors")).ifEmpty { flattenTags(d.opt("author")) }
        if (authors.isEmpty()) {
            val sub = firstString(d, "subtitle", "subTitle", "artist")
            if (sub.isNotBlank()) authors = sub.split('/', '／', '・', ',', '，').map { it.trim() }.filter { it.isNotBlank() }
        }
        val tags = flattenTags(d.opt("tags"))
        val descriptionHtml = firstString(d, "description")
        val description = runCatching { Jsoup.parse(descriptionHtml).wholeText() }.getOrDefault(descriptionHtml)

        return AlbumDetail(
            id = encoded,
            name = firstString(d, "title", "name").ifBlank { "未命名" },
            description = description,
            authors = authors,
            tags = tags,
            works = tags,
            series = series,
            related = related,
            isFavorite = false,
            totalPhotos = d.optInt("maxPage", 0),
            cover = mainCoverRaw,
            coverHeaders = rawMainHeaders,
            sourceKey = key,
            url = firstString(d, "url"),
            status = firstString(d, "status"),
            uploader = firstString(d, "uploader"),
            subId = firstString(d, "subId", "sub_id"),
        )
    }

    // ------------------------------------------------------------------ 章节

    suspend fun chapter(chapterId: String, albumIdHint: String = ""): ChapterDetail {
        val decoded = SourceIds.decodeChapter(chapterId)
            ?: throw SourceException("无效的章节来源，请在当前漫画源中重新打开章节")
        val (albumToken, epId) = decoded
        val (key, rawComicId) = decodeAlbumOrThrow(albumToken.ifBlank { albumIdHint })
        val rt = runtimeFor(key)
        val r = rt.chapterPages(rawComicId, epId)
        if (!r.ok) throw SourceException(r.error.ifBlank { "章节加载失败" })
        val obj = r.data as? JSONObject ?: throw SourceException("章节数据格式异常")
        val arr = obj.optJSONArray("images") ?: throw SourceException("源站没有返回图片列表")
        val urls = ArrayList<String>()
        val headers = LinkedHashMap<String, Map<String, String>>()
        for (i in 0 until arr.length()) {
            val img = arr.optJSONObject(i) ?: continue
            val url = normalizeImageUrl(img.optString("url"))
            if (url.isBlank()) continue
            val h = LinkedHashMap<String, String>()
            img.optJSONObject("headers")?.let { ho ->
                ho.keys().forEach { k ->
                    val v = ho.optString(k)
                    if (v.isNotBlank()) h[k] = v
                }
            }
            urls.add(url)
            if (h.isNotEmpty()) headers[url] = h
        }
        if (urls.isEmpty()) throw SourceException("该章节没有可读取的图片")
        return ChapterDetail(
            id = chapterId,
            name = "",
            images = urls,
            seriesId = albumToken,
            imageHeaders = headers,
            sourceKey = key,
            rawChapterId = epId,
        )
    }

    fun imageHeaders(chapter: ChapterDetail, url: String): Map<String, String> {
        val h = LinkedHashMap<String, String>()
        h.putAll(chapter.imageHeaders[url].orEmpty())
        if (h.keys.none { it.equals("User-Agent", true) }) {
            h["User-Agent"] = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
        }
        if (h.keys.none { it.equals("Referer", true) }) {
            val origin = runCatching { java.net.URI(url).let { "${it.scheme}://${it.host}/" } }.getOrNull()
            if (origin != null) h["Referer"] = origin
        }
        return h
    }

    // ------------------------------------------------------------------ 评论（只读）

    suspend fun comments(albumId: String, subId: String, page: Int): CommentPage {
        val (key, rawId) = SourceIds.decodeAlbum(albumId) ?: return CommentPage(page = page)
        val rt = runtimeFor(key)
        val r = rt.comments(rawId, subId, page)
        if (!r.ok) return CommentPage(items = emptyList(), total = 0, page = page)
        val obj = r.data as? JSONObject ?: return CommentPage(page = page)
        val arr = obj.optJSONArray("comments") ?: JSONArray()
        val items = (0 until arr.length()).mapNotNull { i ->
            val c = arr.optJSONObject(i) ?: return@mapNotNull null
            val user = firstString(c, "userName", "user", "username", "author").ifBlank { "匿名" }
            val rawContent = firstString(c, "content", "text")
            val content = runCatching { Jsoup.parse(rawContent).wholeText() }.getOrDefault(rawContent)
            AlbumComment(
                id = firstString(c, "id").ifBlank { "$page-$i" },
                user = user,
                content = content,
                time = firstString(c, "time", "createAt"),
                likes = firstString(c, "score", "likes"),
                isMine = false,
            )
        }.filter { it.hasContent }
        val maxPage = obj.optInt("maxPage", page).coerceIn(1, 10_000)
        return CommentPage(
            items = items,
            total = if (maxPage > page) maxPage * CommentPage.PAGE_SIZE else (page - 1) * CommentPage.PAGE_SIZE + items.size,
            page = page,
        )
    }

    // ------------------------------------------------------------------ 图片地址

    fun coverUrl(cover: String): String = cover

    /** 下载一页原图字节，使用 onImageLoad 给出的请求头。 */
    suspend fun downloadBytes(chapter: ChapterDetail, url: String): ByteArray = withContext(Dispatchers.IO) {
        val builder = Request.Builder().url(url)
        imageHeaders(chapter, url).forEach { (k, v) -> builder.header(k, v) }
        http.newCall(builder.get().build()).execute().use { resp ->
            if (!resp.isSuccessful) throw java.io.IOException("图片下载失败 HTTP ${resp.code}")
            resp.body?.bytes() ?: throw java.io.IOException("图片为空")
        }
    }

    private companion object {
        const val DEFAULT_SOURCE_KEY = "kanman"
        const val BUNDLED_LAYOUT_VERSION = 2
    }
}
