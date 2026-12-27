package com.jmviewer.source

import android.content.Context
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.runBlocking
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URL
import java.nio.charset.Charset
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random

/**
 * Venera JS 宿主的原生侧能力：HTTP、Cookie、编码/哈希、HTML 解析、本地存储等。
 * 采用同步桥运行在专用 IO 线程上，便于源脚本里的同步 API（Convert/Html）直接使用。
 *
 * 协议与兼容思路参考 Ciallo-Reader（MIT）的 JsMessageHandler；这里不包含账号登录能力。
 */
internal class JsHost(
    context: Context,
    private val sourceKey: String,
) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("xr_source_data", Context.MODE_PRIVATE)
    private val html = JsHtmlStore()
    private val settingDefaults = HashMap<String, String>()
    private val cookieStore = ConcurrentHashMap<String, MutableList<Cookie>>()

    private val cookies = object : CookieJar {
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val list = cookieStore.getOrPut(url.host) { mutableListOf() }
            synchronized(list) {
                cookies.forEach { c ->
                    list.removeAll { it.name == c.name && it.path == c.path }
                    if (c.expiresAt > System.currentTimeMillis()) list.add(c)
                }
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val now = System.currentTimeMillis()
            val out = ArrayList<Cookie>()
            var host = url.host
            while (host.isNotBlank()) {
                cookieStore[host]?.let { list ->
                    synchronized(list) {
                        list.removeAll { it.expiresAt <= now }
                        out.addAll(list.filter { it.matches(url) })
                    }
                }
                if (!host.contains('.')) break
                host = host.substringAfter('.', "")
            }
            return out.distinctBy { it.name to it.path }
        }
    }

    private val client: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookies)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .callTimeout(40, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    fun setSettingDefaults(defaults: Map<String, String>) {
        settingDefaults.clear()
        settingDefaults.putAll(defaults)
    }

    fun cookieHeader(url: String): String = runCatching {
        val httpUrl = url.toHttpUrlOrNull() ?: return@runCatching ""
        cookies.loadForRequest(httpUrl).joinToString("; ") { "${it.name}=${it.value}" }
    }.getOrDefault("")

    fun handle(message: Any?): Any? {
        val msg = message as? Map<*, *> ?: return null
        return when (msg["method"] as? String) {
            "delay" -> {
                val ms = ((msg["time"] as? Number)?.toLong() ?: 0L).coerceIn(0L, 10_000L)
                if (ms > 0) Thread.sleep(ms)
                null
            }
            "convert" -> handleConvert(msg)
            "http" -> runBlocking { handleHttp(msg) }
            "cookie" -> handleCookie(msg)
            "html" -> handleHtml(msg)
            "load_data" -> loadStored(msg)
            "save_data" -> saveStored(msg)
            "delete_data" -> {
                prefs.edit().remove(dataKey(msg)).apply()
                null
            }
            "load_setting" -> {
                val key = msg["setting_key"]?.toString().orEmpty()
                settingDefaults[key] ?: ""
            }
            "isLogged" -> false
            "uuid" -> UUID.randomUUID().toString()
            "random" -> handleRandom(msg)
            "log" -> {
                Log.d("XrSource[$sourceKey]", "${msg["level"]}: ${msg["title"]}: ${msg["content"]}")
                null
            }
            "UI" -> handleUi(msg)
            "getLocale" -> "zh_CN"
            "getPlatform" -> "android"
            "setClipboard", "getClipboard", "compute" -> null
            else -> null
        }
    }

    // ------------------------------------------------------------------ HTTP

    private fun handleHttp(msg: Map<*, *>): Any? {
        val url = msg["url"] as? String ?: return errorJson("缺少 url")
        val method = (msg["http_method"] as? String ?: "GET").uppercase()
        val bytes = msg["bytes"] == true
        return try {
            val headers = LinkedHashMap<String, String>()
            (msg["headers"] as? Map<*, *>)?.forEach { (k, v) ->
                if (k != null && v != null) headers[k.toString()] = v.toString()
            }
            if (headers.keys.none { it.equals("User-Agent", true) }) {
                headers["User-Agent"] =
                    "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
            }
            if (headers.keys.none { it.equals("Accept", true) }) {
                headers["Accept"] = "text/html,application/xhtml+xml,application/xml;q=0.9,application/json,*/*;q=0.8"
            }
            if (headers.keys.none { it.equals("Accept-Language", true) }) headers["Accept-Language"] = "zh-CN,zh;q=0.9,en;q=0.7"
            headers.keys.filter { it.equals("Host", true) || it.equals("Content-Length", true) || it.equals("Connection", true) }.forEach { headers.remove(it) }

            val data = msg["data"]
            val structured = data is Map<*, *> || data is List<*>
            val bytesBody: ByteArray? = when (data) {
                is ByteArray -> data
                is String -> data.toByteArray(Charsets.UTF_8)
                is Map<*, *>, is List<*> -> wrapJson(data).toByteArray(Charsets.UTF_8)
                else -> if (method in setOf("POST", "PUT", "PATCH")) ByteArray(0) else null
            }
            val declaredType = headers.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value?.toMediaTypeOrNull()
            val mediaType = declaredType ?: when {
                structured -> "application/json; charset=utf-8".toMediaType()
                data is ByteArray -> "application/octet-stream".toMediaType()
                data is String -> "text/plain; charset=utf-8".toMediaType()
                else -> null
            }
            val requestBody = if (method in setOf("GET", "HEAD")) null
            else (bytesBody ?: ByteArray(0)).toRequestBody(mediaType)

            val builder = Request.Builder().url(url)
            headers.forEach { (k, v) -> if (!k.equals("Content-Type", true) || declaredType != null) builder.header(k, v) }
            if (mediaType != null && declaredType == null) builder.header("Content-Type", mediaType.toString())
            val response = client.newCall(builder.method(method, requestBody).build()).execute()
            response.use { resp ->
                val obj = JSONObject()
                obj.put("status", resp.code)
                obj.put("url", resp.request.url.toString())
                val outHeaders = JSONObject()
                resp.headers.forEach { (k, v) -> if (outHeaders.isNull(k)) outHeaders.put(k, v) }
                obj.put("headers", outHeaders)
                val bodyBytes = resp.body?.bytes()
                if (bytes) {
                    val ct = resp.header("Content-Type").orEmpty()
                    if (!resp.isSuccessful || ct.contains("text/html", true) || ct.contains("json", true)) {
                        val sample = bodyBytes?.let { String(it, 0, minOf(it.size, 180), Charsets.UTF_8) }.orEmpty()
                        Log.w("XrSource[$sourceKey]", "HTTP ${resp.code} [$ct] ${resp.request.url} body=${sample.replace('\n', ' ')}")
                    }
                    obj.put("body", bodyBytes?.let { Base64.encodeToString(it, Base64.NO_WRAP) } ?: JSONObject.NULL)
                } else {
                    val charset = resp.body?.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
                    val text = bodyBytes?.toString(charset) ?: ""
                    if (!resp.isSuccessful || text.trimStart().startsWith("<")) {
                        Log.w("XrSource[$sourceKey]", "HTTP ${resp.code} ${resp.request.url} body=${text.take(160).replace('\n', ' ')}")
                    }
                    obj.put("body", text)
                }
                obj.toString()
            }
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            errorJson(t.message ?: t.javaClass.simpleName)
        }
    }

    private fun wrapJson(value: Any?): String = when (value) {
        null -> "null"
        is Map<*, *>, is List<*> -> JSONObject.wrap(value)?.toString() ?: JSONArray().put(value).let { it.getString(0) }
        else -> value.toString()
    }

    private fun errorJson(message: String): String =
        JSONObject().put("error", message.ifBlank { "请求失败" }).toString()

    // ------------------------------------------------------------------ 转换

    private fun handleConvert(msg: Map<*, *>): Any? {
        val type = msg["type"] as? String ?: return null
        val value = msg["value"]
        val encode = msg["isEncode"] == true
        val stringResult = msg["isString"] == true
        return try {
            when (type) {
                "utf8", "gbk" -> {
                    val cs = if (type == "gbk") Charset.forName("GBK") else Charsets.UTF_8
                    if (encode) value?.toString()?.toByteArray(cs) else bytesOf(value)?.toString(cs)
                }
                "base64" -> if (encode) bytesOf(value)?.let { Base64.encodeToString(it, Base64.NO_WRAP) }
                    else (value as? String)?.let { Base64.decode(it, Base64.NO_WRAP) }
                "md5", "sha1", "sha256", "sha512" -> {
                    val alg = when (type) { "md5" -> "MD5"; "sha1" -> "SHA-1"; "sha256" -> "SHA-256"; else -> "SHA-512" }
                    bytesOf(value)?.let { MessageDigest.getInstance(alg).digest(it) }
                }
                "hmac" -> {
                    val key = bytesOf(msg["key"]) ?: return null
                    val data = bytesOf(value) ?: return null
                    val alg = when (msg["hash"] as? String) {
                        "md5" -> "HmacMD5"; "sha1" -> "HmacSHA1"; "sha512" -> "HmacSHA512"; else -> "HmacSHA256"
                    }
                    val mac = Mac.getInstance(alg)
                    mac.init(SecretKeySpec(key, alg))
                    val digest = mac.doFinal(data)
                    if (stringResult) digest.joinToString("") { "%02x".format(it) } else digest
                }
                "aes-ecb", "aes-cbc", "aes-cfb", "aes-ofb" -> {
                    val mode = when (type) {
                        "aes-ecb" -> "AES/ECB/NoPadding"; "aes-cbc" -> "AES/CBC/PKCS5Padding"
                        "aes-cfb" -> "AES/CFB/NoPadding"; else -> "AES/OFB/NoPadding"
                    }
                    val key = bytesOf(msg["key"]) ?: return null
                    val data = bytesOf(value) ?: return null
                    val cipher = Cipher.getInstance(mode)
                    val keySpec = SecretKeySpec(key, "AES")
                    val iv = bytesOf(msg["iv"])
                    if (iv != null && iv.isNotEmpty()) cipher.init(Cipher.DECRYPT_MODE, keySpec, IvParameterSpec(iv))
                    else cipher.init(Cipher.DECRYPT_MODE, keySpec)
                    cipher.doFinal(data)
                }
                "hex" -> bytesOf(value)?.joinToString("") { "%02x".format(it) }
                else -> null
            }
        } catch (t: Throwable) {
            Log.w("XrSource[$sourceKey]", "convert $type failed: ${t.message}")
            null
        }
    }

    private fun bytesOf(value: Any?): ByteArray? = when (value) {
        is ByteArray -> value
        is ByteBufferLike -> value.bytes
        is List<*> -> ByteArray(value.size) { i -> ((value[i] as? Number)?.toInt() ?: 0).toByte() }
        is String -> value.toByteArray(Charsets.UTF_8)
        else -> null
    }

    private interface ByteBufferLike { val bytes: ByteArray }

    // ------------------------------------------------------------------ Cookie / HTML

    private fun handleCookie(msg: Map<*, *>): Any? {
        val function = msg["function"] as? String ?: return null
        val url = msg["url"] as? String ?: return null
        return when (function) {
            "get" -> {
                val httpUrl = url.toHttpUrlOrNull() ?: return "[]"
                val arr = JSONArray()
                cookies.loadForRequest(httpUrl).forEach { c ->
                    arr.put(JSONObject().put("name", c.name).put("value", c.value).put("domain", c.domain).put("path", c.path))
                }
                arr.toString()
            }
            "set" -> {
                val httpUrl = url.toHttpUrlOrNull() ?: return null
                val list = (msg["cookies"] as? List<*>)?.mapNotNull { raw ->
                    val m = raw as? Map<*, *> ?: return@mapNotNull null
                    val name = m["name"]?.toString() ?: return@mapNotNull null
                    val value = m["value"]?.toString().orEmpty()
                    val domain = m["domain"]?.toString()?.trimStart('.') ?: httpUrl.host
                    Cookie.Builder().name(name).value(value).domain(domain).path(m["path"]?.toString() ?: "/").build()
                }.orEmpty()
                cookies.saveFromResponse(httpUrl, list)
                null
            }
            "delete" -> {
                val httpUrl = url.toHttpUrlOrNull()
                cookieStore.remove(httpUrl?.host)
                null
            }
            else -> null
        }
    }

    private fun handleHtml(msg: Map<*, *>): Any? {
        val fn = msg["function"] as? String ?: return null
        val key = (msg["key"] as? Number)?.toInt() ?: -1
        return try {
            when (fn) {
                "parse" -> html.parse(key, msg["data"] as? String ?: "")
                "dispose" -> html.dispose(key)
                "querySelector" -> html.querySelector(key, msg["query"] as? String ?: "")
                "querySelectorAll" -> html.querySelectorAll(key, msg["query"] as? String ?: "")
                "getElementById" -> html.getElementById(key, msg["id"] as? String ?: "")
                "dom_querySelector" -> html.domQuerySelector(key, msg["query"] as? String ?: "")
                "dom_querySelectorAll" -> html.domQuerySelectorAll(key, msg["query"] as? String ?: "")
                "getText" -> html.getText(key)
                "getAttributes" -> JSONObject(html.getAttributes(key)).toString()
                "getChildren" -> html.getChildren(key)
                "getNodes" -> html.getNodes(key)
                "getInnerHTML" -> html.getInnerHTML(key)
                "getParent" -> html.getParent(key)
                "getClassNames" -> html.getClassNames(key)
                "getId" -> html.getId(key)
                "getLocalName" -> html.getLocalName(key)
                "getPreviousSibling" -> html.getPreviousSibling(key)
                "getNextSibling" -> html.getNextSibling(key)
                "node_text" -> html.nodeText(key)
                "node_type" -> html.nodeType(key)
                "node_toElement" -> html.nodeToElement(key)
                else -> null
            }
        } catch (t: Throwable) {
            Log.w("XrSource[$sourceKey]", "html $fn failed: ${t.message}")
            null
        }
    }

    // ------------------------------------------------------------------ 存储 / 杂项

    private fun dataKey(msg: Map<*, *>): String =
        "data_${sourceKey}_${msg["data_key"]?.toString().orEmpty()}"

    private fun loadStored(msg: Map<*, *>): Any? = prefs.getString(dataKey(msg), null)

    private fun saveStored(msg: Map<*, *>): Any? {
        val value = msg["data"]
        val encoded = when (value) {
            null -> null
            is String -> value
            is Boolean, is Number -> value.toString()
            else -> runCatching { "JSON:" + wrapJson(value) }.getOrNull()
        }
        prefs.edit().apply {
            if (encoded == null) remove(dataKey(msg)) else putString(dataKey(msg), encoded)
        }.apply()
        return null
    }

    private fun handleRandom(msg: Map<*, *>): Any? {
        val min = (msg["min"] as? Number)?.toDouble() ?: 0.0
        val max = (msg["max"] as? Number)?.toDouble() ?: 1.0
        return when (msg["type"] as? String) {
            "int" -> if (max.toLong() <= min.toLong()) min.toLong() else Random.nextLong(min.toLong(), max.toLong())
            else -> if (max <= min) min else Random.nextDouble(min, max)
        }
    }

    private fun handleUi(msg: Map<*, *>): Any? {
        val fn = msg["function"] as? String
        return when (fn) {
            "showMessage" -> { Log.i("XrSource[$sourceKey]", "UI: ${msg["message"]}"); null }
            "showLoading" -> 0
            "showInputDialog" -> null
            "showSelectDialog" -> 0
            else -> null
        }
    }
}
