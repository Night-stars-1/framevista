package io.github.framevista.module

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import io.github.framevista.module.hook.HostEntrypointReport
import io.github.framevista.module.hook.HostScanProgress
import java.text.NumberFormat
import io.github.libxposed.service.XposedService
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun CompatibilityScreen(
    connection: ConnectionState,
    version: DouyinVersion?,
    report: HostEntrypointReport?,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onHotReload: () -> Unit,
    onRebuildCache: () -> Unit,
    onDebugLoggingChange: (Boolean) -> Unit,
) {
    val connected = connection.framework != null
    val dark = MiuixTheme.colorScheme.background.luminance() < 0.5f
    val matchedColor = if (dark) Color(0xFF72CBAB) else Color(0xFF167C5D)
    val partialColor = if (dark) Color(0xFFF2C45F) else Color(0xFF9C610C)
    val unmatchedColor = if (dark) Color(0xFFF1A5AC) else Color(0xFFC13C4B)
    val checks = report?.checks.orEmpty()

    SettingsList("模块状态", onBack) {
        item("framework") {
            Card(Modifier.fillMaxWidth()) {
                ModuleStatusRow("状态", if (connected) "已激活" else "未激活", color = if (connected) matchedColor else partialColor)
                ModuleStatusRow("运行模式", "独立设置")
                ModuleStatusRow("框架", connection.framework ?: "未连接")
                if (connection.frameworkApi > 0) ModuleStatusRow("接口", "libxposed API ${connection.frameworkApi}")
                if (connected) ModuleStatusRow("配置存储", "抖音内管理")
                ModuleStatusRow(
                    "作用域",
                    if (connection.inScope) "已配置" else "未配置",
                    summary = DOUYIN_PACKAGE.takeIf { connection.inScope },
                )
                connection.hostProcesses?.let { processes ->
                    ModuleStatusRow(
                        "宿主进程",
                        if (processes.isEmpty()) "未运行" else "${processes.size} 个运行中",
                        summary = processes.takeIf { it.isNotEmpty() }?.joinToString("\n"),
                    )
                }
                ModuleStatusRow("抖音", version?.label ?: "未安装", summary = DOUYIN_PACKAGE.takeIf { version != null })
            }
        }
        if (version != null && checks.isNotEmpty()) {
            item("coverage") {
                val matched = checks.count { it.problem == null }
                val partial = checks.count { it.partial }
                MatchCoverageCard(version.name, matched, partial, checks.size - matched - partial,
                    matchedColor, partialColor, unmatchedColor)
            }
        }
        item("actions") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextButton(text = "刷新状态", onClick = onRefresh, modifier = Modifier.weight(1f))
                if (connection.inScope && connection.frameworkApi >= XposedService.API_102) {
                    TextButton(
                        text = if (connection.reloading) "热重载中…" else "热重载",
                        onClick = onHotReload,
                        enabled = !connection.reloading,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                    )
                }
            }
        }
        item("diagnostics") {
            val editable = connection.settingsAvailable && !connection.saving
            SettingsSectionCard("诊断") {
                ArrowPreference(
                    title = "重建符号缓存",
                    summary = "下次重启抖音时重新定位 Hook 入口",
                    enabled = editable,
                    onClick = onRebuildCache,
                    endActions = {
                        Text(
                            "#${connection.symbolCacheGeneration}",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                        )
                    },
                )
                SwitchPreference(
                    title = "调试日志",
                    checked = connection.debugLogging,
                    enabled = editable,
                    onCheckedChange = onDebugLoggingChange,
                )
                connection.error?.let { BasicComponent(title = "框架连接", summary = it) }
            }
        }
    }
}

@Composable
private fun ModuleStatusRow(label: String, value: String, summary: String? = null, color: Color? = null) {
    BasicComponent(
        title = label,
        summary = summary,
        endActions = {
            Text(
                text = value,
                color = color ?: MiuixTheme.colorScheme.onSurfaceVariantActions,
                style = MiuixTheme.textStyles.body2,
            )
        },
    )
}

@Composable
private fun MatchCoverageCard(
    version: String,
    matched: Int,
    partial: Int,
    unmatched: Int,
    matchedColor: Color,
    partialColor: Color,
    unmatchedColor: Color,
) {
    val total = matched + partial + unmatched
    val fullCoverage = matched.toDouble() / total
    val rate = NumberFormat.getPercentInstance().apply {
        minimumFractionDigits = 1
        maximumFractionDigits = 1
    }.format(fullCoverage)
    val rateColor = when {
        fullCoverage >= 0.9 -> matchedColor
        fullCoverage >= 0.7 -> partialColor
        else -> unmatchedColor
    }
    val segments = listOf(
        Triple("完全匹配", matched, matchedColor),
        Triple("部分匹配", partial, partialColor),
        Triple("未匹配", unmatched, unmatchedColor),
    )
    Column {
        SmallTitle(text = "方法匹配覆盖率")
        Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("抖音 $version", style = MiuixTheme.textStyles.headline1)
                        Text(
                            "已检测 $total 项 Hook 入口",
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            style = MiuixTheme.textStyles.body2,
                        )
                    }
                    Text(rate, color = rateColor, style = MiuixTheme.textStyles.title3)
                }
                Row(
                    modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    for ((_, count, color) in segments) {
                        if (count > 0) {
                            Box(Modifier.weight(count.toFloat()).fillMaxHeight().background(color))
                        }
                    }
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    for ((label, count, color) in segments) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Box(Modifier.size(7.dp).clip(CircleShape).background(color))
                            Text(
                                "$label $count",
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                style = MiuixTheme.textStyles.footnote1,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun CompatibilityProgressCard(progress: HostScanProgress) {
    Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(24.dp), cornerRadius = 26.dp) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(MODULE_NAME, style = MiuixTheme.textStyles.headline1)
            Text(
                progress.message,
                style = MiuixTheme.textStyles.body1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            LinearProgressIndicator(progress = { progress.value / 100f }, modifier = Modifier.fillMaxWidth())
        }
    }
}
