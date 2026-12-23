package io.github.framevista.module

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog

@Composable
internal fun UpdateDialog(updates: ModuleUpdates, release: ModuleRelease, zygisk: Boolean) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val asset = release.asset(zygisk)
    var preparing by remember(asset) { mutableStateOf(false) }
    LaunchedEffect(asset) { updates.observe(asset) }
    val state = updates.download
    WindowDialog(show = true, title = "发现新版本 v${release.version}", onDismissRequest = updates::dismiss) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (release.notes.isNotEmpty()) ReleaseNotes(release.notes, Modifier.weight(1f, fill = false))
            when (state) {
                is UpdateDownload.Progress -> DownloadProgress(state.bytes, state.total, paused = state.paused)
                is UpdateDownload.Ready -> DownloadProgress(state.bytes, state.bytes, completed = true)
                UpdateDownload.Failed -> Text(
                    text = "下载失败，请重试", style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                else -> Unit
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextButton(text = "稍后", onClick = updates::dismiss, modifier = Modifier.weight(1f))
                TextButton(
                    text = when {
                        asset == null -> "查看发布页"
                        state is UpdateDownload.Progress -> "下载中"
                        preparing -> if (zygisk) "正在打开" else "准备安装"
                        state is UpdateDownload.Ready -> if (zygisk) "安装模块" else "安装"
                        state == UpdateDownload.Failed -> "重新下载"
                        else -> "下载更新"
                    },
                    enabled = !preparing && state != UpdateDownload.LookingUp && state !is UpdateDownload.Progress,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = {
                        if (asset == null) {
                            try {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.pageUrl))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                updates.dismiss()
                            } catch (_: ActivityNotFoundException) {
                                Toast.makeText(context, "未找到可打开链接的浏览器", Toast.LENGTH_SHORT).show()
                            } catch (_: SecurityException) {
                                Toast.makeText(context, "系统限制打开外部链接", Toast.LENGTH_SHORT).show()
                            }
                        } else if (state is UpdateDownload.Ready) {
                            preparing = true
                            scope.launch {
                                try {
                                    openUpdate(context, state.id, asset.fileName, asset.zygisk)
                                } finally {
                                    preparing = false
                                }
                            }
                        } else updates.observe(asset, start = true)
                    },
                )
            }
        }
    }
}

@Composable
private fun DownloadProgress(bytes: Long, total: Long, paused: Boolean = false, completed: Boolean = false) {
    val context = LocalContext.current
    val fraction = when {
        completed -> 1f
        total > 0 -> (bytes.toFloat() / total).coerceIn(0f, 1f)
        else -> null
    }
    val percent = fraction?.let { "${(it * 100).toInt()}%" }
    val label = when {
        paused -> if (percent == null) "等待下载" else "等待下载 · $percent"
        else -> percent ?: "下载进度"
    }
    val size = Formatter.formatShortFileSize(context, bytes)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MiuixTheme.textStyles.body2, fontWeight = FontWeight.SemiBold)
            Text(
                text = if (completed || total <= 0) size else "$size / ${Formatter.formatShortFileSize(context, total)}",
                style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        val bar = Modifier.fillMaxWidth().height(6.dp)
        if (fraction == null) LinearProgressIndicator(modifier = bar)
        else LinearProgressIndicator(progress = { fraction }, modifier = bar)
    }
}

@Composable
private fun ReleaseNotes(notes: String, modifier: Modifier) {
    val formatted = remember(notes) {
        val heading = Regex("^#{1,6}[ \\t]+")
        val bullet = Regex("^([ \\t]*)[-+*][ \\t]+")
        val bold = Regex("\\*\\*([^*]+)\\*\\*")
        val strong = SpanStyle(fontWeight = FontWeight.Bold)
        val lines = notes.lineSequence().dropWhile { it.isBlank() || heading.replaceFirst(it.trim(), "") == "更新内容" }
        buildAnnotatedString {
            lines.forEachIndexed { index, line ->
                if (index > 0) append('\n')
                val start = length
                val prefix = heading.find(line)
                val content = if (prefix == null) line.replaceFirst(bullet, "$1• ") else line.drop(prefix.value.length)
                var offset = 0
                for (match in bold.findAll(content)) {
                    append(content.substring(offset, match.range.first))
                    withStyle(strong) { append(match.groupValues[1]) }
                    offset = match.range.last + 1
                }
                append(content.substring(offset))
                if (prefix != null) addStyle(strong, start, length)
            }
        }
    }
    if (formatted.isEmpty()) return
    val color = MiuixTheme.colorScheme.onSurface
    val scroll = rememberScrollState()
    val alpha by animateFloatAsState(
        targetValue = if (scroll.isScrollInProgress) 1f else 0f,
        animationSpec = tween(durationMillis = 180, delayMillis = if (scroll.isScrollInProgress) 0 else 450),
    )
    Text(
        text = formatted,
        modifier = modifier.fillMaxWidth().heightIn(max = 240.dp)
            .background(color.copy(alpha = 0.08f), RoundedCornerShape(12.dp))
            .padding(vertical = 12.dp)
            .drawWithContent {
                drawContent()
                val range = scroll.maxValue
                if (alpha <= 0f || range !in 1 until Int.MAX_VALUE) return@drawWithContent
                val height = size.height
                val width = 3.dp.toPx()
                val left = size.width - 6.dp.toPx() - width
                val radius = CornerRadius(width / 2)
                val thumb = (height * height / (height + range)).coerceIn(minOf(18.dp.toPx(), height), height)
                val top = (height - thumb) * scroll.value / range
                drawRoundRect(color.copy(alpha = 0.10f * alpha), Offset(left, 0f), Size(width, height), radius)
                drawRoundRect(color.copy(alpha = 0.34f * alpha), Offset(left, top), Size(width, thumb), radius)
            }
            .padding(horizontal = 12.dp).verticalScroll(scroll),
        style = MiuixTheme.textStyles.body2,
        color = color,
    )
}
