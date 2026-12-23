package io.github.framevista.module

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.icon.symbol.SearchBoxClear
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal data class SettingsSearchResult(
    val page: SettingsPage,
    val title: String,
    val path: String,
    val settingKey: String? = null,
    val keywords: String = "",
) {
    val searchableText = listOf(title, path, keywords, settingKey.orEmpty()).joinToString(" ")
}

internal val updateSearchResult = SettingsSearchResult(
    SettingsPage.Home, "检查更新", "帧境 · 模块更新",
    keywords = "版本 升级 更新说明 下载 GitHub Release APK LSPosed Zygisk",
)

private val settingsIndex = buildList {
    for (page in SettingsPage.entries) {
        if (page == SettingsPage.Home || page == SettingsPage.Search) continue
        when (page) {
            SettingsPage.Compatibility -> add(SettingsSearchResult(
                page, page.title, "模块状态 · 诊断",
                keywords = "适配检测 方法匹配覆盖率 调试日志 重建符号缓存 热重载",
            ))
            SettingsPage.Tools -> add(SettingsSearchResult(
                page, page.title, "作品工具 · 作品信息与下载",
                keywords = "下载视频 下载图集 下载音频 复制文案 发布城市",
            ))
            SettingsPage.Opacity -> add(SettingsSearchResult(page, page.title, "界面 · 界面控件"))
            else -> Unit
        }
        for (section in page.sections) {
            val sectionPath = "${page.title} · ${section.title}"
            for (option in section.switches) {
                add(SettingsSearchResult(page, option.title, sectionPath, option.key, option.summary))
            }
            for (selection in section.selections) {
                add(SettingsSearchResult(page, selection.title, sectionPath, selection.key, selection.choices.joinToString(" ")))
            }
        }
    }
    add(updateSearchResult)
    val opacityPath = "${SettingsPage.Appearance.title} · ${SettingsPage.Opacity.title}"
    for (target in OpacityTarget.entries) {
        add(SettingsSearchResult(SettingsPage.Opacity, target.title, opacityPath, target.key))
    }
}

private val wordSeparator = Regex("\\s+")

private fun searchSettings(query: String, desktop: Boolean): List<SettingsSearchResult> {
    val trimmed = query.trim()
    val words = trimmed.split(wordSeparator)
    return settingsIndex.filter { result ->
        (desktop || (result.page != SettingsPage.Compatibility && result !== updateSearchResult)) &&
            words.all { result.searchableText.contains(it, ignoreCase = true) }
    }.sortedBy { result ->
        when {
            result.title.equals(trimmed, ignoreCase = true) -> 0
            result.title.startsWith(trimmed, ignoreCase = true) -> 1
            words.all { result.title.contains(it, ignoreCase = true) } -> 2
            else -> 3
        }
    }
}

private fun ConnectionState.searchValues(): Map<String, String> {
    if (!settingsAvailable) return emptyMap()
    return buildMap {
        Option.entries.forEach { option -> put(option.key, if (option in options) "已开启" else "未开启") }
        Selection.entries.forEach { selection ->
            selection.choices.getOrNull(selections[selection] ?: 0)?.let { put(selection.key, it) }
        }
        opacities.forEach { (target, opacity) -> put(target.key, "$opacity%") }
    }
}

@Composable
internal fun SettingsSearchScreen(
    input: TextFieldState,
    connection: ConnectionState,
    compact: Boolean,
    onBack: () -> Unit,
    onResult: (SettingsSearchResult) -> Unit,
) {
    val query = input.text.toString()
    val results = remember(query, compact) { searchSettings(query, desktop = !compact) }
    val values = remember(connection) { connection.searchValues() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    SettingsList("搜索", onBack, compact) {
        item(key = "search-input") {
            TextField(
                state = input,
                label = "搜索功能并跳转设置页",
                useLabelAsPlaceholder = true,
                lineLimits = TextFieldLineLimits.SingleLine,
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                leadingIcon = {
                    Icon(
                        rememberSymbolPainter(MiuixIcons.Symbol.Search),
                        contentDescription = null,
                        modifier = Modifier.padding(start = 12.dp, end = 6.dp).size(18.dp),
                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(
                            onClick = { input.edit { replace(0, length, "") } },
                            modifier = Modifier.padding(end = 4.dp),
                        ) {
                            Icon(
                                rememberSymbolPainter(MiuixIcons.Symbol.SearchBoxClear),
                                contentDescription = "清空",
                                modifier = Modifier.size(18.dp),
                                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                },
            )
        }
        if (results.isNotEmpty()) {
            item(key = "search-results") {
                Card(Modifier.fillMaxWidth()) {
                    results.forEach { result ->
                        ArrowPreference(
                            title = result.title,
                            summary = result.path,
                            endActions = {
                                values[result.settingKey]?.let { value ->
                                    Text(value, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantActions)
                                }
                            },
                            onClick = {
                                focusManager.clearFocus()
                                keyboard?.hide()
                                onResult(result)
                            },
                        )
                    }
                }
            }
        } else {
            item(key = "no-results") {
                Box(Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
                    Text("无匹配结果", style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                }
            }
        }
    }
}

@Composable
internal fun SearchResultHighlight(selected: Boolean, content: @Composable () -> Unit) {
    if (!selected) {
        content()
        return
    }
    val requester = remember { BringIntoViewRequester() }
    var placed by remember { mutableStateOf(false) }
    Box(
        Modifier.fillMaxWidth()
            .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.10f), RoundedCornerShape(10.dp))
            .bringIntoViewRequester(requester)
            .onGloballyPositioned { placed = true },
    ) {
        content()
    }
    LaunchedEffect(placed) {
        if (placed) requester.bringIntoView()
    }
}
