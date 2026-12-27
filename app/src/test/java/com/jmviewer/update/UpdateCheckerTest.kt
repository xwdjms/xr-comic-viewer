package com.jmviewer.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import kotlinx.coroutines.runBlocking

class UpdateCheckerTest {
    @Test
    fun versionTagsNormalizeAndCompareNumerically() {
        assertEquals("2.1.13", UpdateChecker.normalizeVersion("v2.1.13"))
        assertEquals("2.1.13", UpdateChecker.normalizeVersion("release-2.1.13"))
        assertTrue(UpdateChecker.compareVersions("v2.1.10", "2.1.9") > 0)
        assertTrue(UpdateChecker.compareVersions("2.1.13", "v2.1.12") > 0)
        assertEquals(0, UpdateChecker.compareVersions("v2.1.13", "2.1.13"))
    }

    @Test
    fun parsesLatestReleaseAndPrefersArm64Apk() {
        val release = UpdateChecker.parseLatestRelease(SAMPLE_RELEASE)
        requireNotNull(release)
        assertEquals("v2.1.13", release.tag)
        assertEquals("2.1.13", release.version)
        assertEquals("https://github.com/xwdjms/jmviewer-psp/releases/tag/v2.1.13", release.htmlUrl)
        assertEquals("新增检测更新", release.body)
        assertEquals("jmviewer-psp-2.1.13-arm64.apk", release.apkName)
        assertEquals("https://github.com/xwdjms/jmviewer-psp/releases/download/v2.1.13/jmviewer-psp-2.1.13-arm64.apk", release.apkUrl)
        assertEquals(1024L * 1024L * 120L, release.apkSize)
        assertEquals("a".repeat(64), release.apkSha256)
    }

    @Test
    fun evaluatesAvailableAndUpToDate() {
        val release = requireNotNull(UpdateChecker.parseLatestRelease(SAMPLE_RELEASE))
        val available = UpdateChecker.evaluate("2.1.12", release)
        assertTrue(available is UpdateCheckResult.Available)
        assertEquals("2.1.12", (available as UpdateCheckResult.Available).currentVersion)

        val upToDate = UpdateChecker.evaluate("2.1.13", release)
        assertTrue(upToDate is UpdateCheckResult.UpToDate)
        val newerLocal = UpdateChecker.evaluate("2.1.14", release)
        assertTrue(newerLocal is UpdateCheckResult.UpToDate)
    }

    @Test
    fun malformedOrNonReleaseResponseIsRejected() {
        assertNull(UpdateChecker.parseLatestRelease("not json"))
        assertNull(UpdateChecker.parseLatestRelease("""{"message":"Not Found"}"""))
    }

    @Test
    fun liveGitHubReleaseRequestWorks() = runBlocking {
        assumeTrue("未设置 JMVIEWER_IT=1，跳过联网测试", System.getenv("JMVIEWER_IT") == "1")
        val result = UpdateChecker.checkUpdate(
            currentVersion = "0.0.1",
            apiUrl = "https://api.github.com/repos/xwdjms/kazumi-psp/releases/latest",
        )
        assertTrue("实际 GitHub Release 请求失败：$result", result is UpdateCheckResult.Available)
    }

    private companion object {
        val SAMPLE_RELEASE = """
            {
              "tag_name": "v2.1.13",
              "html_url": "https://github.com/xwdjms/jmviewer-psp/releases/tag/v2.1.13",
              "body": "新增检测更新",
              "published_at": "2026-12-27T12:00:00Z",
              "assets": [
                {
                  "name": "jmviewer-psp-2.1.13-x86_64.apk",
                  "size": 100,
                  "browser_download_url": "https://github.com/xwdjms/jmviewer-psp/releases/download/v2.1.13/jmviewer-psp-2.1.13-x86_64.apk"
                },
                {
                  "name": "jmviewer-psp-2.1.13-arm64.apk",
                  "size": 125829120,
                  "digest": "sha256:${"a".repeat(64)}",
                  "browser_download_url": "https://github.com/xwdjms/jmviewer-psp/releases/download/v2.1.13/jmviewer-psp-2.1.13-arm64.apk"
                }
              ]
            }
        """.trimIndent()
    }
}
