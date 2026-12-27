package com.jmviewer.ui

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.jmviewer.data.ComicItem
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect

internal val primary @Composable get() = PicoTheme.colorScheme.labelPrimary

internal val secondary @Composable get() = PicoTheme.colorScheme.labelSecondary

internal val selectedSurface @Composable get() = PicoTheme.colorScheme.lightenHover

internal val pink @Composable get() = if (primary.red > .5f) Color(0xFFFF9EBE) else Color(0xFFAF245C)

@Composable
internal fun Modifier.choiceTarget(active: Boolean, shape: Shape, click: () -> Unit): Modifier = clip(shape)
    .background(if (active) selectedSurface else Color.Transparent)
    .semantics { selected = active }
    .spatialHoverEffect(enabled = !active)
    .clickable(role = Role.Button, onClick = click)

internal fun Modifier.target(click: () -> Unit) = target(RoundedCornerShape(12.dp), click)

internal fun Modifier.target(shape: Shape, click: () -> Unit) =
    clip(shape).spatialHoverEffect().clickable(role = Role.Button, onClick = click)

internal fun Modifier.textTarget(click: () -> Unit) =
    target(RoundedCornerShape(7.dp), click).padding(horizontal = 5.dp)

internal fun Modifier.navSelection(active: Boolean, color: Color) = semantics { selected = active }
    .background(if (active) color else Color.Transparent, CircleShape)

/** BiCoBiCo 风格胶囊按钮：选中态用 hover 底色 + 粉色文字。 */
@Composable
internal fun Action(
    label: String,
    selected: Boolean = false,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = modifier.clip(RoundedCornerShape(30.dp)).semantics { this.selected = selected },
        enabled = enabled,
        shape = RoundedCornerShape(30.dp),
        size = ButtonDefaults.buttonSize(minWidth = 62.dp, height = 40.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (selected) selectedSurface else primary.copy(alpha = .10f),
            contentColor = if (selected) pink else primary,
        ),
    ) {
        Text(label, fontSize = 16.sp, maxLines = 1)
    }
}

@Composable
internal fun RefreshButton(label: String = "刷新", enabled: Boolean = true, onClick: () -> Unit) {
    Action(label = label, enabled = enabled, onClick = onClick)
}

@Composable
internal fun Notice(text: String, retry: (() -> Unit)? = null) {
    Column(
        Modifier.fillMaxWidth().padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(text, color = secondary, fontSize = 19.sp)
        if (retry != null) RefreshButton("重试", onClick = retry)
    }
}

/** 封面卡片，参考 BiCoBiCo 的 CoverCard：封面 + 底部渐变 + 标题 + 副信息。 */
@Composable
internal fun CoverCard(
    item: ComicItem,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(15.dp))
            .background(primary.copy(alpha = .045f)),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(.72f)
                .target(RoundedCornerShape(13.dp)) { onClick() }
                .background(primary.copy(alpha = .07f)),
        ) {
            AsyncImage(
                model = coverRequest(item),
                contentDescription = item.name,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        0.48f to Color.Transparent,
                        1f to Color.Black.copy(alpha = .72f),
                    ),
                ),
            )
            if (item.category.isNotBlank()) {
                Text(
                    item.category,
                    color = Color.White,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(10.dp)
                        .background(Color.Black.copy(alpha = .45f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        Text(
            item.name,
            fontSize = 16.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.Medium,
            color = primary,
            maxLines = 2,
            softWrap = true,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .textTarget { onClick() }
                .padding(horizontal = 6.dp),
        )
        val sub = buildString {
            if (item.author.isNotBlank()) append(item.author)
            if (item.updateAt > 0L) {
                if (isNotEmpty()) append(" · ")
                append(formatTime(item.updateAt))
            }
        }
        Text(
            sub,
            fontSize = 13.sp,
            color = secondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
        )
    }
}

internal fun formatTime(t: Long): String {
    if (t <= 0L) return ""
    val d = java.util.Date(if (t < 10_000_000_000L) t * 1000L else t)
    return java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault()).format(d)
}

private tailrec fun Context.hostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.hostActivity()
    else -> null
}

private val titleWhitespace = Regex("""[\s\p{Cc}]+""")

internal fun windowName(role: String, detail: String = ""): String {
    val value = detail.replace(titleWhitespace, " ").trim()
    return when {
        value.isEmpty() -> role
        value.codePointCount(0, value.length) <= 64 -> "$role · $value"
        else -> "$role · " + value.substring(0, value.offsetByCodePoints(0, 63)) + "…"
    }
}

@Composable
internal fun WindowName(role: String, detail: String = "") {
    val activity = LocalView.current.context.hostActivity() ?: LocalContext.current.hostActivity() ?: return
    val name = windowName(role, detail)
    LaunchedEffect(activity, name) {
        activity.title = name
        activity.window.setTitle(name)
        activity.setTaskDescription(ActivityManager.TaskDescription.Builder().setLabel(name).build())
    }
}
