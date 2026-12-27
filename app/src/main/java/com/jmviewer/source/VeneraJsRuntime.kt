package com.jmviewer.source

import android.content.Context
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.function
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** 一个已导入 Venera JS 源的运行时。所有调用在同一 IO mutex 下串行执行。 */
internal class VeneraJsRuntime(
    context: Context,
    val sourceKey: String,
    private val script: String,
) {
    private val app = context.applicationContext
    private val host = JsHost(app, sourceKey)
    private val quickJs = QuickJs.create(Dispatchers.IO).apply {
        memoryLimit = 48L * 1024 * 1024
        maxStackSize = 768L * 1024
    }
    private val mutex = Mutex()
    @Volatile private var ready = false
    @Volatile private var className = ""

    init {
        // Venera's runtime expects a global synchronous sendMessage. QuickJS-KT's
        // native host function blocks the dedicated IO thread as needed.
        quickJs.function("sendMessage") { args -> host.handle(args.firstOrNull()) }
    }

    data class RawResult(val ok: Boolean, val data: Any?, val error: String, val raw: String)

    private suspend fun evaluateLocked(code: String, filename: String): String = withContext(Dispatchers.IO) {
        try {
            quickJs.evaluate<String?>(code, filename = filename) ?: ""
        } finally {
            runCatching { QuickJsAsyncLifecycle.settle(quickJs) }
        }
    }

    private suspend fun evaluateAnyLocked(code: String, filename: String): Any? = withContext(Dispatchers.IO) {
        try {
            quickJs.evaluate<Any?>(code, filename = filename)
        } finally {
            runCatching { QuickJsAsyncLifecycle.settle(quickJs) }
        }
    }

    private suspend fun ensureReady() {
        if (ready) return
        val runtime = app.assets.open("venera/_venera_.js").bufferedReader().use { it.readText() }
        val bridge = app.assets.open("venera/xr_bridge.js").bufferedReader().use { it.readText() }
        val init = """
            globalThis.appVersion = '1.7.0';
            $runtime
            $bridge
        """.trimIndent()
        val initResult = evaluateAnyLocked(init, "venera_runtime.js")
        if (initResult?.toString()?.contains("\"__xrFatal\"") == true) error(initResult.toString().take(300))
        evaluateAnyLocked(script, "source.js")
        val name = evaluateLocked("""
            (() => {
                const m = ${JSONObject.quote(script)}.match(/class\s+([A-Za-z_$][\w$]*)\s+extends\s+ComicSource/);
                return m ? m[1] : '';
            })()
        """.trimIndent(), "find_class.js").trim().trim('"')
        if (name.isBlank()) error("脚本中未找到 extends ComicSource 的源类")
        className = name
        val sourceCheck = evaluateLocked("""
            (() => {
                try {
                    globalThis.__xrSrc = new $name();
                    globalThis.__xrInited = false;
                    return JSON.stringify({ok:true, key:String(__xrSrc.key||''), name:String(__xrSrc.name||'')});
                } catch (e) {
                    return JSON.stringify({ok:false,error:String(e && e.message ? e.message : e)});
                }
            })()
        """.trimIndent(), "instantiate.js")
        val check = runCatching { JSONObject(sourceCheck) }.getOrNull()
        if (check == null || !check.optBoolean("ok")) {
            error("源脚本初始化失败：${check?.optString("error").orEmpty().ifBlank { sourceCheck.take(200) }}")
        }
        val actualKey = check.optString("key").ifBlank { sourceKey }
        val defaults = evaluateLocked("""
            (() => {
                const out = {};
                const s = globalThis.__xrSrc.settings || {};
                for (const k of Object.keys(s)) {
                    const v = s[k];
                    if (v && typeof v === 'object' && v.default !== undefined) out[k] = String(v.default);
                }
                return JSON.stringify(out);
            })()
        """.trimIndent(), "settings.js")
        runCatching {
            val obj = JSONObject(defaults)
            val map = HashMap<String, String>()
            obj.keys().forEach { k -> map[k] = obj.optString(k) }
            host.setSettingDefaults(map)
        }
        ready = true
    }

    /** 读取源脚本声明的元信息，不执行 init()。 */
    suspend fun describe(): SourceDescriptor = mutex.withLock {
        ensureReady()
        val raw = evaluateLocked("""
            (() => {
                try {
                    const s = globalThis.__xrSrc;
                    const explore = Array.isArray(s.explore) ? s.explore.map(e => ({
                        title: String(e && (e.title ?? e.name) || '发现'),
                        type: String(e && e.type || '')
                    })) : [];
                    return JSON.stringify({ok:true, data:{
                        key: String(s.key || ${JSONObject.quote(sourceKey)}),
                        name: String(s.name || s.key || ${JSONObject.quote(sourceKey)}),
                        version: String(s.version || '1.0'),
                        url: String(s.url || ''),
                        minAppVersion: String(s.minAppVersion || ''),
                        explore: explore
                    }});
                } catch (e) {
                    return JSON.stringify({ok:false,error:String(e && e.message ? e.message : e)});
                }
            })()
        """.trimIndent(), "describe.js")
        val obj = JSONObject(raw)
        if (!obj.optBoolean("ok")) error(obj.optString("error").ifBlank { "源脚本校验失败" })
        val d = obj.getJSONObject("data")
        val ex = d.optJSONArray("explore") ?: JSONArray()
        val titles = (0 until ex.length()).map { ex.optJSONObject(it)?.optString("title").orEmpty().ifBlank { "发现 ${it + 1}" } }
        SourceDescriptor(
            key = d.optString("key").ifBlank { sourceKey },
            name = d.optString("name").ifBlank { d.optString("key") },
            version = d.optString("version").ifBlank { "1.0" },
            url = d.optString("url"),
            minAppVersion = d.optString("minAppVersion"),
            explore = titles,
        )
    }

    private suspend fun invokeLocked(expr: String): RawResult {
        val code = """
            await (async () => {
                try {
                    await __xrEnsureInit(__xrSrc);
                    const __value = await (async () => { return ($expr); })();
                    return JSON.stringify({ok:true, data:__xrNorm(__value)});
                } catch (e) {
                    return JSON.stringify({
                        ok:false,
                        error:String(e && e.message ? e.message : e),
                        detail:String(e && e.stack ? e.stack : '')
                    });
                }
            })()
        """.trimIndent()
        val raw = evaluateLocked(code, "call.js")
        val obj = runCatching { JSONObject(raw) }.getOrNull()
            ?: return RawResult(false, null, if (raw.isBlank()) "源脚本无响应" else raw.take(200), raw)
        return RawResult(obj.optBoolean("ok"), obj.opt("data"), obj.optString("error"), raw)
    }

    private fun q(value: String): String = JSONObject.quote(value)

    suspend fun search(keyword: String, page: Int): RawResult = mutex.withLock {
        ensureReady()
        invokeLocked("__xrSearch(__xrSrc, ${q(keyword)}, ${page.coerceAtLeast(1)})")
    }

    suspend fun explore(index: Int, page: Int): RawResult = mutex.withLock {
        ensureReady()
        invokeLocked("__xrExplore(__xrSrc, $index, ${page.coerceAtLeast(1)})")
    }

    suspend fun info(comicId: String): RawResult = mutex.withLock {
        ensureReady()
        invokeLocked("__xrComicInfo(__xrSrc, ${q(comicId)})")
    }

    suspend fun chapterPages(comicId: String, epId: String): RawResult = mutex.withLock {
        ensureReady()
        invokeLocked("__xrChapterPages(__xrSrc, ${q(comicId)}, ${q(epId)})")
    }

    suspend fun thumbnails(urls: List<String>): List<ResolvedImage> {
        if (urls.isEmpty()) return emptyList()
        val r = mutex.withLock {
            ensureReady()
            invokeLocked("__xrThumbs(__xrSrc, ${JSONArray(urls).toString()})")
        }
        return parseResolvedImages(r)
    }

    suspend fun comments(comicId: String, subId: String, page: Int): RawResult = mutex.withLock {
        ensureReady()
        invokeLocked("__xrComments(__xrSrc, ${q(comicId)}, ${q(subId)}, ${page.coerceAtLeast(1)})")
    }

    fun cookieHeader(url: String): String = host.cookieHeader(url)

    fun parseResolvedImages(result: RawResult): List<ResolvedImage> {
        if (!result.ok) return emptyList()
        val arr = result.data as? JSONArray ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val url = o.optString("url")
            if (url.isBlank()) return@mapNotNull null
            val headers = LinkedHashMap<String, String>()
            o.optJSONObject("headers")?.let { h ->
                h.keys().forEach { k -> h.optString(k).takeIf { it.isNotBlank() }?.let { headers[k] = it } }
            }
            ResolvedImage(url, headers, o.optString("modifyImage").takeIf { it.isNotBlank() && it != "null" })
        }
    }
}

internal data class ResolvedImage(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val modifyImage: String? = null,
)
