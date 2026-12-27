package com.jmviewer.update

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

data class ReleaseInfo(
    val tag: String,
    val version: String,
    val htmlUrl: String,
    val body: String,
    val publishedAt: String,
    val apkUrl: String?,
    val apkName: String?,
    val apkSize: Long,
    val apkSha256: String?,
)

sealed interface UpdateCheckResult {
    data class UpToDate(val currentVersion: String, val latestVersion: String) : UpdateCheckResult
    data class Available(val currentVersion: String, val release: ReleaseInfo) : UpdateCheckResult
    data class Failure(val message: String) : UpdateCheckResult
}

/**
 * GitHub Releases 更新检测。
 *
 * 不依赖已安装 APK 的签名或应用商店，只要仓库公开且发布过 Release，
 * 客户端就能查到最新版本；Release 里带 APK 时优先给出 APK 下载地址。
 */
internal object UpdateChecker {
    const val REPO = "xwdjms/xr-comic-viewer"
    const val LATEST_RELEASE_API = "https://api.github.com/repos/$REPO/releases/latest"
    const val RELEASES_URL = "https://github.com/$REPO/releases/latest"

    private val json = Json { ignoreUnknownKeys = true }

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    suspend fun checkUpdate(
        currentVersion: String,
        apiUrl: String = LATEST_RELEASE_API,
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(apiUrl)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "xr-comic-viewer/${normalizeVersion(currentVersion)}")
            .get()
            .build()
        try {
            http.newCall(request).execute().use { response ->
                if (response.code == 404) {
                    return@withContext UpdateCheckResult.Failure(
                        "未找到 Release（仓库尚未公开或还没有发布版本）",
                    )
                }
                if (response.code == 403 || response.code == 429) {
                    return@withContext UpdateCheckResult.Failure("GitHub 请求受限，请稍后再试")
                }
                if (!response.isSuccessful) {
                    return@withContext UpdateCheckResult.Failure("GitHub 返回 HTTP ${response.code}")
                }
                val release = parseLatestRelease(response.body?.string().orEmpty())
                    ?: return@withContext UpdateCheckResult.Failure("更新信息格式异常")
                evaluate(currentVersion, release)
            }
        } catch (e: IOException) {
            UpdateCheckResult.Failure("网络连接失败：${e.message ?: "请检查网络后重试"}")
        }
    }

    /** 从 tag 中取出版本号：v2.1.13 / 2.1.13 / release-2.1.13 都归一为 2.1.13。 */
    fun normalizeVersion(raw: String): String =
        Regex("""\d+(?:\.\d+)*""").find(raw.trim())?.value
            ?: raw.trim().trimStart('v', 'V')

    /** 逐段数值比较，避免把 2.1.10 误判成小于 2.1.9。 */
    fun compareVersions(a: String, b: String): Int {
        val left = versionParts(a)
        val right = versionParts(b)
        for (i in 0 until maxOf(left.size, right.size)) {
            val x = left.getOrElse(i) { 0 }
            val y = right.getOrElse(i) { 0 }
            if (x != y) return x.compareTo(y)
        }
        return 0
    }

    private fun versionParts(raw: String): List<Int> =
        normalizeVersion(raw).split('.').mapNotNull { it.toIntOrNull() }

    fun evaluate(currentVersion: String, release: ReleaseInfo): UpdateCheckResult =
        if (compareVersions(release.version, currentVersion) > 0) {
            UpdateCheckResult.Available(currentVersion, release)
        } else {
            UpdateCheckResult.UpToDate(currentVersion, release.version)
        }

    fun parseLatestRelease(text: String): ReleaseInfo? {
        val root = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
        val tag = root.string("tag_name")?.takeIf { it.isNotBlank() } ?: return null
        val version = normalizeVersion(tag).takeIf { it.isNotBlank() } ?: return null
        val assets = root["assets"] as? JsonArray ?: JsonArray(emptyList())
        val apk = assets
            .mapNotNull { it as? JsonObject }
            .filter { it.string("name")?.endsWith(".apk", ignoreCase = true) == true }
            .let { apks ->
                apks.firstOrNull { it.string("name")?.contains("arm64", ignoreCase = true) == true }
                    ?: apks.firstOrNull()
            }
        val digest = apk?.string("digest")
            ?.takeIf { it.startsWith("sha256:", ignoreCase = true) }
            ?.substringAfter(':')
            ?.lowercase()
            ?.takeIf { it.length == 64 }
        return ReleaseInfo(
            tag = tag,
            version = version,
            htmlUrl = root.string("html_url")?.takeIf { it.isNotBlank() } ?: RELEASES_URL,
            body = root.string("body").orEmpty(),
            publishedAt = root.string("published_at").orEmpty(),
            apkUrl = apk?.string("browser_download_url")?.takeIf { it.isNotBlank() },
            apkName = apk?.string("name"),
            apkSize = (apk?.get("size") as? JsonPrimitive)?.longOrNull ?: 0L,
            apkSha256 = digest,
        )
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull
}
