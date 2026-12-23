package io.github.framevista.module

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.framevista.module.hook.HostEntrypointReport
import io.github.framevista.module.hook.HookCompatibilityIssue
import io.github.framevista.module.hook.readHostEntrypointReport
import io.github.framevista.module.hook.settingIssues
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.basic.rememberTopAppBarState
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

internal data class SettingsSection(
    val title: String,
    val switches: List<Option> = emptyList(),
    val selections: List<Selection> = emptyList(),
    val opacityLink: Boolean = false,
)

internal enum class SettingsPage(val title: String, vararg val sections: SettingsSection) {
    Home(MODULE_NAME),
    Search("搜索设置"),
    Compatibility("模块状态"),
    Feed("信息流", SettingsSection("内容过滤", listOf(Option.HideAds, Option.HideLive, Option.HideAlbums))),
    Playback(
        "播放",
        SettingsSection("播放控制", listOf(Option.AutoNext, Option.EnhancedProgress), listOf(Selection.Scroll)),
        SettingsSection("播放手势", listOf(Option.DisableDoubleLike, Option.DisableNativeHoldSpeed, Option.EdgeFastForward)),
    ),
    Appearance(
        "界面",
        SettingsSection("沉浸浏览", listOf(Option.Immersive, Option.GlobalImmersive, Option.KeepScreenOn)),
        SettingsSection(
            "全屏显示",
            listOf(Option.Fullscreen, Option.FullscreenControlsOnPause, Option.FullscreenCaption, Option.FullscreenSidebar),
        ),
        SettingsSection(
            "界面控件", listOf(Option.HideVisualSearch, Option.HideListenCollection),
            selections = listOf(Selection.Tabs), opacityLink = true,
        ),
    ),
    Gestures(
        "长按",
        SettingsSection("分区动作", selections = listOf(Selection.UpperLeft, Selection.UpperRight, Selection.LowerLeft, Selection.LowerRight)),
        SettingsSection("传感器", listOf(Option.MotionGestures)),
    ),
    Comments(
        "评论",
        SettingsSection("评论面板", listOf(Option.DarkComments, Option.TallComments, Option.CommentPlayback)),
        SettingsSection("发表评论", listOf(Option.CommentImages, Option.CommentVideo)),
    ),
    Tools("作品工具"),
    Other(
        "其他",
        SettingsSection("浏览", listOf(Option.HighQuality), listOf(Selection.Idle, Selection.Rotation)),
        SettingsSection("挂件与提示", listOf(Option.HideCoin, Option.HideCampaign, Option.HideLiveCount)),
        SettingsSection("启动与更新", listOf(Option.SkipSplashAd, Option.DirectStartup, Option.HideUpdatePrompt)),
    ),
    Opacity("界面透明度");

    val parent: SettingsPage get() = if (this == Opacity) Appearance else Home
}

open class SettingsActivity : ComponentActivity() {
    private var installedVersion by mutableStateOf<DouyinVersion?>(null)
    private var compatibilityReport by mutableStateOf<HostEntrypointReport?>(null)
    private val moduleApp get() = application as FrameVistaApplication
    private val updates by viewModels<ModuleUpdates>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val connection by moduleApp.connection.collectAsStateWithLifecycle()
            SettingsContent(
                connection, installedVersion, work = null, openTools = false,
                compatibilityReport = compatibilityReport,
                onOption = moduleApp::updateOption, onSelection = moduleApp::updateSelection,
                onOpacity = moduleApp::updateOpacities,
                onOpenHost = ::openDouyin,
                updates = updates,
                moduleStatus = { back ->
                    CompatibilityScreen(
                        connection, installedVersion, compatibilityReport, onBack = back,
                        onRefresh = ::refreshStatus, onHotReload = ::hotReloadDouyin,
                        onRebuildCache = moduleApp::rebuildSymbolCache,
                        onDebugLoggingChange = moduleApp::updateDebugLogging,
                    )
                },
            )
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun refreshStatus() {
        installedVersion = douyinVersion()
        compatibilityReport = installedVersion?.let { readHostEntrypointReport(this, it) }
        moduleApp.refreshScope()
    }

    private fun openDouyin() {
        packageManager.getLaunchIntentForPackage(DOUYIN_PACKAGE)?.let(::startActivity)
    }

    private fun hotReloadDouyin() {
        moduleApp.hotReloadDouyin { message ->
            if (!isFinishing && !isDestroyed) {
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
            }
        }
    }

}

@Composable
internal fun SettingsContent(
    connection: ConnectionState,
    version: DouyinVersion?,
    work: WorkSnapshot?,
    openTools: Boolean,
    compatibilityReport: HostEntrypointReport?,
    onOption: (Option, Boolean) -> Unit,
    onSelection: (Selection, Int) -> Unit,
    onOpacity: (Collection<OpacityTarget>, Int) -> Unit,
    onOpenHost: (() -> Unit)? = null,
    updates: ModuleUpdates? = null,
    moduleStatus: (@Composable (() -> Unit) -> Unit)? = null,
) {
    val theme = remember { ThemeController(ColorSchemeMode.System) }
    val issues = remember(compatibilityReport) { compatibilityReport?.settingIssues().orEmpty() }
    val compact = moduleStatus == null
    var page by rememberSaveable { mutableStateOf(if (openTools) SettingsPage.Tools else SettingsPage.Home) }
    val searchInput = rememberTextFieldState()
    var searchTargetPage by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    var searchTargetKey by rememberSaveable { mutableStateOf<String?>(null) }
    val goBack: () -> Unit = {
        if (page == searchTargetPage) {
            page = SettingsPage.Search
            searchTargetPage = null
            searchTargetKey = null
        } else {
            if (page == SettingsPage.Search) searchInput.edit { replace(0, length, "") }
            page = page.parent
        }
    }
    val open: (SettingsPage) -> Unit = { page = it }
    val highlightedKey = searchTargetKey.takeIf { page == searchTargetPage }
    BackHandler(enabled = page != SettingsPage.Home, onBack = goBack)
    MiuixTheme(controller = theme) {
        val panel = if (compact) Modifier.clip(RoundedCornerShape(24.dp)) else Modifier
        Box(Modifier.fillMaxSize().then(panel)) {
            when (page) {
                SettingsPage.Home -> SettingsScreen(connection, version, !compact, onOpenHost, updates, open)
                SettingsPage.Search -> SettingsSearchScreen(searchInput, connection, compact, goBack) { result ->
                    if (result === updateSearchResult) {
                        updates?.check(connection.useZygiskPackage)
                    } else {
                        searchTargetPage = result.page
                        searchTargetKey = result.settingKey
                        page = result.page
                    }
                }
                SettingsPage.Compatibility -> moduleStatus?.invoke(goBack)
                SettingsPage.Opacity -> OpacityScreen(
                    connection, compact, goBack, onOpacity, issues, version, highlightedKey,
                )
                SettingsPage.Tools -> WorkToolsScreen(work, compact, goBack)
                else -> FeatureSettingsScreen(
                    page, connection, compact, onOption, onSelection, goBack, open, issues, version, highlightedKey,
                )
            }
        }
        updates?.available?.let { release ->
            UpdateDialog(updates, release, connection.useZygiskPackage)
        }
    }
}

@Composable
private fun SettingsScreen(
    connection: ConnectionState,
    version: DouyinVersion?,
    showStatus: Boolean,
    onOpenHost: (() -> Unit)?,
    updates: ModuleUpdates?,
    onOpen: (SettingsPage) -> Unit,
) {
    SettingsList(SettingsPage.Home.title, compact = !showStatus, actions = {
        IconButton(onClick = { onOpen(SettingsPage.Search) }, modifier = Modifier.padding(end = 12.dp)) {
            Icon(rememberSymbolPainter(MiuixIcons.Symbol.Search), contentDescription = "搜索设置")
        }
    }) {
        if (showStatus) {
            item {
                ModuleStatusCard(connection, version) { onOpen(SettingsPage.Compatibility) }
            }
        }
        item {
            SettingsSectionCard("功能设置") {
                if (onOpenHost != null && version != null && !connection.settingsAvailable) {
                    ArrowPreference(title = "打开抖音", summary = "在抖音运行时可从这里修改配置", onClick = onOpenHost)
                }
                SettingsPage.entries.filter {
                    it != SettingsPage.Home && it != SettingsPage.Search &&
                        it != SettingsPage.Compatibility && it.parent == SettingsPage.Home
                }.forEach { page ->
                    ArrowPreference(title = page.title, onClick = { onOpen(page) })
                }
            }
        }
        if (updates != null) {
            item("check-update") {
                TextButton(
                    text = if (updates.checking) "正在检查更新…" else "检查更新",
                    onClick = { updates.check(connection.useZygiskPackage) },
                    enabled = !updates.checking,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun ModuleStatusCard(connection: ConnectionState, version: DouyinVersion?, onOpen: () -> Unit) {
    val issue = when {
        version == null -> "未安装抖音"
        connection.framework == null -> "等待模块连接"
        !connection.inScope -> "抖音未加入作用域"
        else -> null
    }
    val ready = issue == null
    val dark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    val background = if (ready) {
        if (dark) Color(0xFF19392A) else Color(0xFFDFFAE4)
    } else {
        if (dark) Color(0xFF3D2B1C) else Color(0xFFFFEFDB)
    }
    val foreground = if (dark) MiuixTheme.colorScheme.onSurface else Color.Black
    val accent = if (ready) Color(0xFF36D167) else if (dark) Color(0xFFFFBA66) else Color(0xFFD78227)
    Card(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 16.dp,
        insideMargin = PaddingValues(0.dp),
        colors = CardDefaults.defaultColors(color = background),
        onClick = onOpen,
    ) {
        Box(Modifier.fillMaxWidth()) {
            Canvas(Modifier.align(Alignment.BottomEnd).offset(x = 17.dp, y = 20.dp).size(90.dp)) {
                val stroke = size.width * 0.096f
                drawCircle(accent, radius = size.width * 0.45f, style = Stroke(stroke))
                if (ready) {
                    val check = Path().apply {
                        moveTo(size.width * 0.28f, size.height * 0.56f)
                        lineTo(size.width * 0.41f, size.height * 0.69f)
                        lineTo(size.width * 0.75f, size.height * 0.35f)
                    }
                    drawPath(check, accent, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
                } else {
                    drawLine(
                        accent, Offset(center.x, size.height * 0.30f), Offset(center.x, size.height * 0.52f),
                        stroke, StrokeCap.Round,
                    )
                    drawCircle(accent, radius = stroke / 2f, center = Offset(center.x, size.height * 0.69f))
                }
            }
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, top = 14.dp, end = 78.dp, bottom = 12.dp)) {
                Text(
                    text = issue ?: "已就绪",
                    style = MiuixTheme.textStyles.title3.copy(fontSize = 23.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold),
                    color = foreground,
                )
                val detailStyle = MiuixTheme.textStyles.body2.copy(fontSize = 15.sp, lineHeight = 20.sp)
                if (version != null) {
                    val badge = if (dark) Color(0xFF28563C) else Color(0xFFB8E8C5)
                    val badgeText = if (dark) Color(0xFFB6EDC7) else Color(0xFF164A29)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                        Text("抖音 ${version.name}", style = detailStyle, color = foreground)
                        Text(
                            version.code.toString(),
                            modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(badge)
                                .padding(horizontal = 5.dp, vertical = 2.dp),
                            style = detailStyle.copy(fontSize = 11.sp, lineHeight = 13.sp, fontWeight = FontWeight.SemiBold),
                            color = badgeText,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                val framework = when {
                    connection.framework == null -> "启用模块后打开抖音"
                    !connection.inScope -> "在 LSPosed 中勾选抖音"
                    connection.frameworkApi > 0 -> "${connection.framework} · API ${connection.frameworkApi}"
                    else -> connection.framework
                }
                Text(framework, style = detailStyle.copy(fontWeight = FontWeight.SemiBold), color = foreground)
                connection.error?.let { Text(it, style = detailStyle, color = foreground) }
            }
        }
    }
}

@Composable
private fun FeatureSettingsScreen(
    page: SettingsPage,
    state: ConnectionState,
    compact: Boolean,
    onOption: (Option, Boolean) -> Unit,
    onSelection: (Selection, Int) -> Unit,
    onBack: () -> Unit,
    onOpen: (SettingsPage) -> Unit,
    issues: Map<String, HookCompatibilityIssue>,
    version: DouyinVersion?,
    highlightedKey: String?,
) {
    val enabled = state.settingsAvailable && !state.saving
    val sectionIndex = page.sections.indexOfFirst { section ->
        section.switches.any { it.key == highlightedKey } || section.selections.any { it.key == highlightedKey }
    }
    val noticeCount = listOf(!state.settingsAvailable, state.error != null).count { it }
    val listState = rememberLazyListState(if (sectionIndex < 0) 0 else noticeCount + sectionIndex)
    SettingsList(page.title, onBack, compact, listState = listState) {
        if (!state.settingsAvailable) item(key = "connection") { SettingsConnectionCard(version != null) }
        state.error?.let { error -> item { StatusText(error) } }
        page.sections.forEach { section ->
            item(key = section.title) {
                SettingsSectionCard(section.title) {
                    if (section.opacityLink) {
                        ArrowPreference(title = SettingsPage.Opacity.title, onClick = { onOpen(SettingsPage.Opacity) })
                    }
                    section.switches.forEach { option ->
                        SearchResultHighlight(option.key == highlightedKey) {
                            FeatureSwitchPreference(
                                option, option in state.options, enabled, issues[option.key], version,
                            ) { onOption(option, it) }
                        }
                    }
                    section.selections.forEach { selection ->
                        SearchResultHighlight(selection.key == highlightedKey) {
                            FeatureDropdownPreference(
                                selection, state.selections[selection] ?: 0, enabled, issues[selection.key], version,
                            ) { onSelection(selection, it) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SettingsList(
    title: String,
    onBack: (() -> Unit)? = null,
    compact: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    content: LazyListScope.() -> Unit,
) {
    val scroll = MiuixScrollBehavior(rememberTopAppBarState())
    val direction = LocalLayoutDirection.current
    val navigationIcon: @Composable () -> Unit = {
        if (onBack != null) {
            IconButton(onClick = onBack, modifier = Modifier.padding(start = 12.dp)) {
                Icon(rememberSymbolPainter(MiuixIcons.Symbol.Back), contentDescription = "返回")
            }
        }
    }
    Scaffold(topBar = {
        if (compact) SmallTopAppBar(title = title, navigationIcon = navigationIcon, actions = actions)
        else TopAppBar(title = title, scrollBehavior = scroll, navigationIcon = navigationIcon, actions = actions)
    }) { insets ->
        LazyColumn(
            state = listState,
            modifier = if (compact) Modifier.fillMaxSize() else Modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection),
            contentPadding = PaddingValues(
                start = insets.calculateStartPadding(direction) + 12.dp,
                top = insets.calculateTopPadding() + 8.dp,
                end = insets.calculateEndPadding(direction) + 12.dp,
                bottom = insets.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

@Composable
internal fun SettingsSectionCard(title: String, content: @Composable () -> Unit) {
    Column {
        SmallTitle(text = title)
        Card(modifier = Modifier.fillMaxWidth(), content = { content() })
    }
}

@Composable
internal fun StatusText(text: String) {
    Text(
        text = text,
        modifier = Modifier.padding(horizontal = 16.dp),
        style = MiuixTheme.textStyles.body2,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
    )
}
