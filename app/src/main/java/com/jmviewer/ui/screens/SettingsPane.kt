package com.jmviewer.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jmviewer.JMApp
import com.jmviewer.update.UpdateCheckResult
import com.jmviewer.ui.Action
import com.jmviewer.ui.primary
import com.jmviewer.ui.secondary
import com.jmviewer.ui.target
import com.jmviewer.vm.SettingsViewModel
import com.pico.spatial.ui.design.Switch
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.TextField

private val READ_MODE_LABELS = listOf("从左到右", "从右到左")
private val LAYOUT_LABELS = listOf("单页", "双页", "连续")

@Composable
internal fun SettingsPane(settings: SettingsViewModel) {
    val tick by settings.refresh.collectAsState()
    val sourceList by JMApp.instance.sources.sources.collectAsState()
    val activeSource by JMApp.instance.sources.activeKey.collectAsState()
    val prefs = settings.prefs
    var sourceUrl by remember { mutableStateOf("") }
    var scriptText by remember { mutableStateOf("") }
    var importing by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var updateBusy by remember { mutableStateOf(false) }
    var updateResult by remember { mutableStateOf<UpdateCheckResult?>(null) }
    val currentVersion = remember { settings.currentVersionName() }
    val uriHandler = LocalUriHandler.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(64.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("设置", color = primary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text("XR漫画阅读器 · $currentVersion", color = secondary, fontSize = 14.sp)
            Box(Modifier.weight(1f))
            Text("免登录 · 本地收藏", color = secondary, fontSize = 14.sp)
        }

        Group("漫画源（内置 6 条 + 可自由导入）") {
            Text(
                "内置优酷漫画、看漫画、腾讯漫画、漫客栈、知音漫客、Comick 六条实测可用规则。点「使用」切换当前源，不需要的可以删除；删光后首页会提示添加配置，也可以随时点「恢复内置规则」。仍支持粘贴或从 URL 导入更多 Venera 兼容 .js。",
                color = secondary,
                fontSize = 13.sp,
                lineHeight = 19.sp,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextField(
                    value = sourceUrl,
                    onValueChange = { sourceUrl = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("规则脚本 URL（如 raw.githubusercontent.com/.../xxx.js）") },
                )
                Action(
                    label = if (importing) "导入中…" else "从链接导入",
                    enabled = sourceUrl.isNotBlank() && !importing,
                    onClick = {
                        importing = true
                        status = "正在获取规则脚本…"
                        settings.importSourceUrl(sourceUrl) { msg, ok ->
                            importing = false
                            status = msg
                            if (ok) sourceUrl = ""
                        }
                    },
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextField(
                    value = scriptText,
                    onValueChange = { scriptText = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("或直接粘贴 .js 规则脚本内容") },
                )
                Action(
                    label = if (importing) "导入中…" else "导入脚本",
                    enabled = scriptText.isNotBlank() && !importing,
                    onClick = {
                        importing = true
                        status = "正在校验并导入规则脚本…"
                        settings.importSource(scriptText) { msg, ok ->
                            importing = false
                            status = msg
                            if (ok) scriptText = ""
                        }
                    },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "已安装的漫画源（${sourceList.size}）· 点「使用」切换",
                    color = secondary,
                    fontSize = 13.sp,
                    modifier = Modifier.weight(1f),
                )
                Action(label = "恢复内置规则", onClick = {
                    settings.restoreBundledRules { msg -> status = msg }
                })
            }
            sourceList.forEach { desc ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            desc.name + (if (desc.key == activeSource) " · 当前" else ""),
                            color = primary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "key=${desc.key} · v${desc.version}" + if (desc.explore.isNotEmpty()) " · ${desc.explore.size} 个发现栏目" else "",
                            color = secondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Action(
                        label = if (desc.key == activeSource) "使用中" else "使用",
                        selected = desc.key == activeSource,
                        enabled = desc.key != activeSource,
                        onClick = {
                            settings.selectSource(desc.key)
                            status = "已切换到：${desc.name}"
                        },
                    )
                    Action(label = "删除", onClick = {
                        settings.removeSource(desc.key) { msg -> status = msg }
                    })
                }
            }
            if (status.isNotBlank()) {
                Text(status, color = secondary, fontSize = 13.sp)
            }
        }

        Group("更新") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "当前版本：$currentVersion",
                    color = primary,
                    fontSize = 16.sp,
                    modifier = Modifier.weight(1f),
                )
                val available = updateResult as? UpdateCheckResult.Available
                val release = available?.release
                val actionUrl = release?.let { it.apkUrl?.takeIf(String::isNotBlank) ?: it.htmlUrl }
                if (actionUrl != null && release != null) {
                    Action(label = if (release.apkUrl.isNullOrBlank()) "打开发布页" else "下载新版", onClick = {
                        runCatching { uriHandler.openUri(actionUrl) }.onFailure {
                            updateResult = UpdateCheckResult.Failure("无法打开浏览器，请手动访问 ${release.htmlUrl}")
                        }
                    })
                }
                Action(
                    label = if (updateBusy) "检测中…" else "检测更新",
                    enabled = !updateBusy,
                    onClick = {
                        updateBusy = true
                        updateResult = null
                        settings.checkForUpdate { result ->
                            updateResult = result
                            updateBusy = false
                        }
                    },
                )
            }
            when (val result = updateResult) {
                is UpdateCheckResult.UpToDate -> Text("已是最新版本（${result.latestVersion}）", color = secondary, fontSize = 14.sp)
                is UpdateCheckResult.Failure -> Text("检测失败：${result.message}", color = secondary, fontSize = 14.sp)
                is UpdateCheckResult.Available -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "发现新版本 v${result.release.version}（当前 ${result.currentVersion}）",
                        color = primary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    val apk = result.release
                    if (!apk.apkName.isNullOrBlank()) {
                        val size = if (apk.apkSize > 0) " · %.1f MB".format(apk.apkSize / 1024f / 1024f) else ""
                        Text("安装包：${apk.apkName}$size", color = secondary, fontSize = 13.sp)
                    }
                    if (!apk.apkSha256.isNullOrBlank()) {
                        Text("SHA-256：${apk.apkSha256}", color = secondary, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    val notes = apk.body.trim()
                    if (notes.isNotEmpty()) {
                        Text(notes.take(600), color = secondary, fontSize = 13.sp, maxLines = 8, overflow = TextOverflow.Ellipsis)
                    }
                }
                null -> {}
            }
        }

        Group("阅读") {
            SwitchRow("从右向左翻页", prefs.rightToLeft) { settings.setRtl(it) }
            OptionRow("阅读方向", READ_MODE_LABELS, prefs.readMode) { settings.setReadMode(it) }
            OptionRow("页面布局", LAYOUT_LABELS, prefs.pageLayout) { settings.setPageLayout(it) }
            SwitchRow("预加载", prefs.preload) { settings.setPreload(it) }
            StepRow("预加载页数", prefs.preloadCount, 1..20) { settings.setPreloadCount(it) }
            SwitchRow("手势缩放", prefs.zoomEnabled) { settings.setZoom(it) }
            SwitchRow("全屏", prefs.fullscreen) { settings.setFullscreen(it) }
            SwitchRow("保持屏幕常亮", prefs.keepScreenOn) { settings.setKeepScreenOn(it) }
            SwitchRow("显示页码", prefs.showPageNumber) { settings.setShowPageNumber(it) }
            SwitchRow("自动标记已读", prefs.autoMarkRead) { settings.setAutoMarkRead(it) }
            StepRow("最大图片边长", prefs.maxImageSide, 1024..4096, step = 128) { settings.setMaxSide(it) }
        }

        Text(
            if (status.isBlank()) "立体阅读：在当前章节的阅读窗里，拖动「强度」并打开「实时 3D」即可在 PICO 头显里看到左右眼视差画面。" else status,
            color = secondary,
            fontSize = 14.sp,
            modifier = Modifier.padding(bottom = 28.dp),
        )
    }
}

@Composable
private fun Group(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (title.isNotEmpty()) Text(title, color = secondary, fontSize = 15.sp)
        Column(
            Modifier
                .fillMaxWidth()
                .background(
                    Color.White.copy(alpha = if (primary.red > .5f) .08f else .24f),
                    RoundedCornerShape(19.dp),
                )
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}

@Composable
private fun SwitchRow(name: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(44.dp).target { change(!checked) }.padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, Modifier.weight(1f), color = primary, fontSize = 16.sp)
        Switch(checked = checked, onCheckedChange = change)
    }
}

@Composable
private fun OptionRow(name: String, labels: List<String>, current: Int, choose: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(name, color = secondary, fontSize = 14.sp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            labels.forEachIndexed { i, label ->
                Box(
                    Modifier
                        .weight(1f)
                        .height(40.dp)
                        .background(
                            if (current == i) primary.copy(alpha = .16f) else primary.copy(alpha = .05f),
                            RoundedCornerShape(13.dp),
                        )
                        .target(RoundedCornerShape(13.dp)) { choose(i) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        color = if (current == i) primary else secondary,
                        fontSize = 15.sp,
                        fontWeight = if (current == i) FontWeight.Bold else FontWeight.Medium,
                    )
                }
            }
        }
    }
}

@Composable
private fun StepRow(name: String, value: Int, range: IntRange, step: Int = 1, change: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.weight(1f), color = primary, fontSize = 16.sp)
        Row(
            Modifier
                .height(40.dp)
                .background(primary.copy(alpha = .065f), RoundedCornerShape(11.dp))
                .padding(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StepButton("−", value > range.first) { change((value - step).coerceIn(range)) }
            Spacer(Modifier.weight(1f))
            Text("$value", color = primary, fontSize = 15.sp)
            Spacer(Modifier.weight(1f))
            StepButton("+", value < range.last) { change((value + step).coerceIn(range)) }
        }
    }
}

@Composable
private fun StepButton(symbol: String, enabled: Boolean, click: () -> Unit) {
    Box(
        Modifier
            .padding(horizontal = 2.dp)
            .background(if (enabled) Color.White.copy(alpha = .18f) else Color.Transparent, RoundedCornerShape(9.dp))
            .then(if (enabled) Modifier.target(RoundedCornerShape(9.dp)) { click() } else Modifier)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(symbol, color = primary.copy(alpha = if (enabled) .86f else .28f), fontSize = 20.sp)
    }
}
