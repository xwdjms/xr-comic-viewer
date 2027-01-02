package com.jmviewer.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jmviewer.JMApp
import com.jmviewer.ui.Action
import com.jmviewer.ui.FeedbackPanel
import com.jmviewer.ui.primary
import com.jmviewer.ui.secondary
import com.jmviewer.ui.target
import com.jmviewer.vm.SettingsViewModel
import com.pico.spatial.ui.design.Switch
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.TextField

private val READ_MODE_LABELS = listOf("从左到右", "从右到左")
private val LAYOUT_LABELS = listOf("单页", "双页", "连续")

private data class RuleRepo(val name: String, val url: String, val note: String)

/** 公开的 Venera 兼容规则仓库；只作为浏览器入口，不自动下载或执行任何脚本。 */
private val RULE_REPOS = listOf(
    RuleRepo(
        name = "venera-app/venera-configs",
        url = "https://github.com/venera-app/venera-configs",
        note = "Venera 官方规则库",
    ),
    RuleRepo(
        name = "token1008/venera-cn-64bit",
        url = "https://github.com/token1008/venera-cn-64bit",
        note = "中文规则聚合 · sources-direct",
    ),
    RuleRepo(
        name = "handahao666-boop/venera_comic_source",
        url = "https://github.com/handahao666-boop/venera_comic_source",
        note = "社区中文漫画源合集",
    ),
    RuleRepo(
        name = "NONO-ChisaKotegawa/venera-sources",
        url = "https://github.com/NONO-ChisaKotegawa/venera-sources",
        note = "社区中文漫画源合集",
    ),
)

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
    var repoStatus by remember { mutableStateOf("") }
    var feedbackOpen by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val currentVersion = remember { settings.currentVersionName() }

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

        Group("快速反馈") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "遇到问题或有新功能想法？直接写给我们，自动附带版本和设备信息。",
                    color = secondary,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    modifier = Modifier.weight(1f),
                )
                Action(
                    label = if (feedbackOpen) "收起" else "快速反馈",
                    selected = feedbackOpen,
                    onClick = { feedbackOpen = !feedbackOpen },
                )
            }
            if (feedbackOpen) {
                FeedbackPanel(
                    contextHint = "设置页 · 当前漫画源：${activeSource.ifBlank { "未选择" }}",
                    onClose = { feedbackOpen = false },
                    showHeader = false,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        Group("漫画源（内置 6 条 + 可自由导入）") {
            Text(
                "内置看漫画、腾讯漫画、漫客栈、知音漫客、Comick、优酷漫画六条实测可用规则，默认首页为「看漫画」。点「使用」切换当前源，不需要的可以删除；删光后首页会提示添加配置，也可以随时点「恢复内置规则」。仍支持粘贴或从 URL 导入更多 Venera 兼容 .js。",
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

        Group("规则来源（仓库）") {
            Text(
                "想找更多漫画源？打开下面的公开仓库，进入仓库后选择单个 .js 规则：复制 Raw 链接粘贴到上方「规则脚本 URL」，或复制脚本全文粘贴到「导入脚本」。",
                color = secondary,
                fontSize = 13.sp,
                lineHeight = 19.sp,
            )
            RULE_REPOS.forEach { repo ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            repo.name,
                            color = primary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            repo.note,
                            color = secondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Action(label = "打开", onClick = {
                        repoStatus = "正在打开：${repo.name}"
                        runCatching { uriHandler.openUri(repo.url) }.onFailure {
                            repoStatus = "无法打开浏览器，请点「复制」后手动访问：${repo.url}"
                        }
                    })
                    Action(label = "复制", onClick = {
                        runCatching {
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            clipboard?.setPrimaryClip(
                                ClipData.newPlainText("规则仓库链接", repo.url),
                            )
                            repoStatus = "已复制仓库链接：${repo.url}"
                        }.onFailure {
                            repoStatus = "复制失败，请手动访问：${repo.url}"
                        }
                    })
                }
            }
            if (repoStatus.isNotBlank()) {
                Text(repoStatus, color = secondary, fontSize = 13.sp)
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
