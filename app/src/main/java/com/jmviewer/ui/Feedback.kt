package com.jmviewer.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.TextField

private const val FEEDBACK_REPO = "xwdjms/xr-comic-viewer"
private const val FEEDBACK_ISSUE_URL = "https://github.com/$FEEDBACK_REPO/issues/new"

private enum class FeedbackKind(val label: String, val prefix: String) {
    BUG("问题反馈", "[Bug]"),
    SUGGESTION("功能建议", "[建议]"),
    OTHER("其他", "[反馈]"),
}

/**
 * 快速反馈：在应用内写下问题/建议，自动附带版本、设备与当前界面状态；
 * 不依赖自建服务器，一键打开 GitHub 新建 Issue 页面，同时把内容复制到剪贴板兜底。
 */
@Composable
internal fun FeedbackPanel(
    contextHint: String = "",
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    showHeader: Boolean = true,
) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    var kind by remember { mutableStateOf(FeedbackKind.BUG) }
    var message by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    val appVersion = remember {
        runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "3.2.0"
    }

    fun feedbackBody(): String = buildString {
        appendLine("### 反馈内容")
        appendLine(message.trim())
        if (contextHint.isNotBlank()) {
            appendLine()
            appendLine("### 当前界面")
            appendLine(contextHint)
        }
        appendLine()
        appendLine("### 环境信息")
        appendLine("- 应用：XR漫画阅读器 $appVersion（${context.packageName}）")
        appendLine("- 设备：${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("- 系统：Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）")
        appendLine("- 来源：App 内快速反馈")
    }

    fun feedbackTitle(): String {
        val firstLine = message.trim().lineSequence().firstOrNull()?.trim().orEmpty()
        return "${kind.prefix} ${firstLine.ifBlank { "快速反馈" }}".take(90)
    }

    fun feedbackUrl(): String {
        val title = Uri.encode(feedbackTitle())
        val body = Uri.encode(feedbackBody())
        return "$FEEDBACK_ISSUE_URL?title=$title&body=$body"
    }

    fun copyBody(): Boolean = runCatching {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText("快速反馈", feedbackBody()))
        clipboard != null
    }.getOrDefault(false)

    val cardColor = Color(0xFFF2F2F7)
    val titleColor = Color(0xFF18171F)
    val mutedColor = Color(0xFF5D6272)

    Column(
        modifier = modifier
            .background(cardColor, RoundedCornerShape(24.dp))
            .border(1.dp, titleColor.copy(alpha = .14f), RoundedCornerShape(24.dp))
            .padding(horizontal = 22.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (showHeader) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text("快速反馈", color = titleColor, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text("遇到问题或有新功能想法，一句话也可以", color = mutedColor, fontSize = 13.sp)
                }
                Action(label = "关闭", onClick = onClose)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("类型", color = mutedColor, fontSize = 14.sp)
            FeedbackKind.entries.forEach { item ->
                Action(label = item.label, selected = kind == item, onClick = {
                    kind = item
                    status = ""
                })
            }
        }

        TextField(
            value = message,
            onValueChange = {
                message = it.take(500)
                status = ""
            },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("描述你遇到的问题或想要的功能…") },
        )

        Text(
            "会自动附带应用版本、设备型号、系统版本和当前界面状态。提交会打开 GitHub 新建 Issue 页面，内容公开，请勿填写隐私信息。",
            color = mutedColor,
            fontSize = 12.sp,
            lineHeight = 18.sp,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Action(
                label = "复制反馈",
                enabled = message.isNotBlank(),
                onClick = {
                    status = if (copyBody()) {
                        "已复制反馈内容，可粘贴到 GitHub Issue 或直接发给开发者"
                    } else {
                        "复制失败，请稍后重试"
                    }
                },
            )
            Spacer(Modifier.weight(1f))
            Action(
                label = "提交到 GitHub",
                selected = message.isNotBlank(),
                enabled = message.isNotBlank(),
                onClick = {
                    val copied = copyBody()
                    runCatching { uriHandler.openUri(feedbackUrl()) }
                        .onSuccess {
                            status = if (copied) {
                                "已打开 GitHub Issue 页面，反馈内容也已复制；登录后点 Create 即可提交"
                            } else {
                                "已打开 GitHub Issue 页面，登录后点 Create 即可提交"
                            }
                        }
                        .onFailure {
                            status = if (copied) {
                                "无法打开浏览器，反馈内容已复制，可粘贴到 GitHub Issues 或发给开发者"
                            } else {
                                "无法打开浏览器，请检查网络后重试"
                            }
                        }
                },
            )
        }

        if (status.isNotBlank()) {
            Text(status, color = mutedColor, fontSize = 13.sp, lineHeight = 19.sp)
        }
    }
}
