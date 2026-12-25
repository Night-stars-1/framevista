package io.github.framevista.module.hook

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import dalvik.system.PathClassLoader
import io.github.framevista.module.DOUYIN_PACKAGE
import io.github.framevista.module.DouyinVersion
import io.github.framevista.module.douyinVersion
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.result.ClassData
import org.luckypray.dexkit.result.FieldData
import org.luckypray.dexkit.result.FieldUsingType
import org.luckypray.dexkit.result.MethodData
import java.io.File
import java.lang.reflect.Modifier
import java.util.concurrent.CancellationException

internal data class HostEntrypointCheck(
    val entrypoint: HostEntrypoint,
    val problem: String? = null,
    val partial: Boolean = false,
) {
    val title get() = entrypoint.title
}

internal data class HostEntrypointReport(
    val checks: List<HostEntrypointCheck> = emptyList(),
    val problem: String? = null,
    val fromCache: Boolean = false,
    val targets: Map<FeedHookTarget, String> = emptyMap(),
)

internal data class HostScanProgress(val value: Int, val message: String)

internal const val COMPATIBILITY_CACHE_SCHEMA = 10
internal const val COMPATIBILITY_CACHE_GENERATION = "compatibility_cache_generation"
private const val BASE_FEED_PANEL = "$DOUYIN_PACKAGE.feed.panel.BaseListFragmentPanel"
private const val VIDEO = "$DOUYIN_PACKAGE.feed.model.Video"
private const val STRING = "java.lang.String"
private const val AWEME = "$DOUYIN_PACKAGE.feed.model.Aweme"
private const val CONTEXT = "android.content.Context"
private const val VIEW = "android.view.View"
private const val ACC_ENUM = 0x4000

private data class EntryProbe(
    val entrypoint: HostEntrypoint,
    val find: DexKitBridge.(MutableMap<FeedHookTarget, String>, markMatched: () -> Unit) -> Unit,
) {
    val title get() = entrypoint.title
}

private val probes = listOf(
    EntryProbe(HostEntrypoint.FeedFilter) { targets, markMatched ->
        val merge = type(RECOMMENDATION_HANDLER).methods.filter { candidate ->
            candidate.hasSignature(listOf(FEED_ITEM_LIST, RECOMMENDATION_MODEL), "void") &&
                "data error:" in candidate.usingStrings &&
                candidate.invokes.any { it.className == FEED_ITEM_LIST && it.name == "getItemsP" }
        }.unique("推荐流合并方法")
        markMatched()
        method(FEED_ITEM_LIST, "getItemsP", emptyList(), "java.util.List")
        method(FEED_ITEM_LIST, "setItemsP", listOf("java.util.List"), "void")
        targets[FeedHookTarget.RecommendationMerge] = merge.descriptor
    },
    EntryProbe(HostEntrypoint.FeedInsert) { targets, markMatched ->
        val result = "$DOUYIN_PACKAGE.feed.listener.InsertResult"
        val insert = type(RECOMMENDATION_MODEL).methods.filter {
            it.returnTypeName == result && it.paramCount == 2 && it.paramTypeNames[1] == "boolean" &&
                it.invokes.any { call -> call.name == "addAll" && call.paramTypeNames == listOf("int", "java.util.Collection") }
        }.unique("推荐流插入方法")
        markMatched()
        val request = insert.paramTypeNames.first()
        method(request, "<init>", listOf("java.util.List", "int", "boolean", "int"))
        method(result, "<init>", emptyList())
        // The request has two ints. Only the position is read by the model before addAll.
        val inputs = insert.usingFields.map { it.field }.filter { it.className == request }.distinctBy { it.descriptor }
        val items = inputs.filter { it.typeName == "java.util.List" }.unique("插入列表")
        val position = inputs.filter { it.typeName == "int" }.unique("插入位置")
        val notify = type(request).fields.filter { it.typeName == "boolean" }.unique("插入通知标记")
        val fields = type(result).fields
        val code = fields.filter { it.typeName == "int" }.unique("插入状态码")
        val reason = fields.filter { it.typeName == STRING }.unique("插入状态说明")
        targets[FeedHookTarget.RecommendationInsert] = insert.descriptor
        targets[FeedHookTarget.RecommendationInsertFields] = listOf(items, position, notify, code, reason)
            .joinToString("|") { it.descriptor }
    },
    EntryProbe(HostEntrypoint.FeedReplace) { targets, _ ->
        targets[FeedHookTarget.RecommendationReplace] = type(RECOMMENDATION_MODEL).methods.filter {
            it.returnTypeName == "$DOUYIN_PACKAGE.feed.listener.ReplaceResult" && it.paramCount == 4 &&
                it.paramTypeNames.take(3) == listOf("java.util.List", "int", "int") && "empty list" in it.usingStrings
        }.unique("推荐流替换方法").descriptor
    },
    EntryProbe(HostEntrypoint.LifeCards) { targets, markMatched ->
        val item = type(AWEME)
        val event = item.serializedField("feed_event_card_info")
        markMatched()
        val business = type(event.typeName).serializedField("business_id", STRING)
        targets[FeedHookTarget.LifeCardFields] = "${event.descriptor}|${business.descriptor}"
    },
    EntryProbe(HostEntrypoint.CurrentWork) { targets, markMatched ->
        val resumed = type(BASE_FEED_PANEL).methods.filter { candidate ->
            candidate.hasSignature(emptyList(), "boolean") && candidate.invokes.any { it.name == "getFragment" } &&
                candidate.invokes.any { it.name == "isResumed" && it.className == "androidx.fragment.app.Fragment" } &&
                candidate.usingFields.isEmpty() && candidate.invokes.size == 2
        }.unique("信息流面板激活状态")
        markMatched()
        method(BASE_FEED_PANEL, "getCurrentAweme", emptyList(), AWEME)
        targets[FeedHookTarget.FeedPanelResumed] = resumed.descriptor
    },
    EntryProbe(HostEntrypoint.AutoNext) { targets, markMatched ->
        val complete = method("$DOUYIN_PACKAGE.feed.controller.refactor.impl_pm.PMPlayListenerDispatcherV2",
            "onPlayCompleted", listOf("java.lang.String"), "void")
        val dispatch = complete.invokes.distinctBy { it.descriptor }.filter { candidate ->
            candidate.hasSignature(listOf(PLAYBACK_STATUS), "void") && candidate.invokes.any {
                it.className == "$DOUYIN_PACKAGE.utils.EventBusWrapper" && it.name == "post"
            }
        }.unique("播放完成事件分发方法")
        markMatched()
        val panel = dispatch.invokes.distinctBy { it.descriptor }.filter {
            it.className == dispatch.className && it.hasSignature(emptyList(), FEED_PANEL_INTERFACE)
        }.unique("事件分发器的播放面板方法")
        val feed = type(BASE_FEED_PANEL)
        val pager = feed.fields.filter { it.typeName == VERTICAL_PAGER }.unique("信息流翻页控件")
        val visibility = feed.methods.filter { it.name == "onCommentPanelVisibleEvent" && it.paramCount == 1 }
            .unique("评论面板可见事件")
        val statusField = visibility.usingFields.map { it.field }.distinctBy { it.descriptor }.filter {
            it.className == visibility.paramTypeNames.single() && it.typeName == "int"
        }.unique("评论面板可见状态")
        targets[FeedHookTarget.FeedPager] = pager.descriptor
        targets[FeedHookTarget.CommentVisibility] = statusField.descriptor
        targets[FeedHookTarget.PlaybackDispatch] = dispatch.descriptor
        targets[FeedHookTarget.PlaybackPanel] = panel.descriptor
    },
    EntryProbe(HostEntrypoint.PageScroll) { targets, _ ->
        val dimensions = List(5) { "int" }
        val scroll = type(VERTICAL_PAGER).methods.filter { candidate ->
            candidate.hasSignature(dimensions, "void") && candidate.invokes.any {
                it.className == "android.widget.Scroller" && it.name == "startScroll" && it.hasSignature(dimensions, "void")
            }
        }.unique("翻页动画方法")
        targets[FeedHookTarget.PageScroll] = scroll.descriptor
    },
    EntryProbe(HostEntrypoint.TopTabs) { targets, markMatched ->
        val component = type("$DOUYIN_PACKAGE.homepage.tab.top.MFTopTabComponent")
        val tabItem = "$DOUYIN_PACKAGE.homepage.tab.data.model.HomeTopTabItem"
        val binding = component.methods.filter { candidate ->
            candidate.hasSignature(listOf("android.os.Bundle"), "void") &&
                "bindTabNode tabSwitcher:" in candidate.usingStrings
        }.unique("顶部选项卡绑定方法")
        val provider = binding.invokes.filter { it.hasSignature(listOf(STRING), tabItem) &&
            it.declaredClass?.let { owner -> Modifier.isInterface(owner.modifiers) } == true
        }.distinctBy { it.className }.unique("顶部选项卡提供接口")
        val routes = binding.invokes.filter {
            it.className == provider.className && it.hasSignature(emptyList(), "java.util.List")
        }.distinctBy { it.descriptor }.unique("顶部选项卡列表方法")
        markMatched()
        val providers = findClass { matcher { addInterface(routes.className) } }
        val implementations = providers.flatMap { candidate ->
            candidate.methods.filter {
                it.name == routes.name && it.hasSignature(emptyList(), "java.util.List") &&
                    !Modifier.isAbstract(it.modifiers)
            }
        }
        check(implementations.isNotEmpty()) { "未找到顶部选项卡实现" }
        val content = getClassData("$DOUYIN_PACKAGE.framework.uiframe.HomePageUIFrameServiceImpl")
            ?.methods?.singleOrNull { it.name == "getContentForMainFragment" && it.hasSignature(listOf(CONTEXT), "kotlin.Triple") }
        val cachedIds = content?.usingFields?.filter {
            it.field.typeName == "int[]" && Modifier.isStatic(it.field.modifiers) && it.usingType == FieldUsingType.Write
        }?.map { it.field }?.distinctBy { it.descriptor }?.singleOrNull()
        targets[FeedHookTarget.TopTabRoutes] = implementations.joinToString("|") { it.descriptor }
        content?.let { targets[FeedHookTarget.TopTabContent] = it.descriptor }
        cachedIds?.let { targets[FeedHookTarget.TopTabCachedIds] = it.descriptor }
    },
    EntryProbe(HostEntrypoint.DoubleTap) { targets, _ ->
        targets[FeedHookTarget.FeedDoubleTap] = type(BASE_FEED_PANEL).methods.filter { candidate ->
            candidate.hasSignature(listOf("android.view.MotionEvent"), "void") &&
                candidate.invokes.any { it.name == "disableDoubleClickOnce" && it.hasSignature(listOf(AWEME), "boolean") }
        }.unique("双击点赞分发方法").descriptor
    },
    EntryProbe(HostEntrypoint.PlaybackControls) { targets, markMatched ->
        val feed = type(BASE_FEED_PANEL)
        val pause = feed.methods.filter {
            it.hasSignature(listOf("boolean"), "void") && "pausePlayerWithListener" in it.usingStrings
        }.unique("播放暂停方法")
        markMatched()
        val resume = feed.methods.filter {
            it.hasSignature(listOf(AWEME), "void") && "resumePlay" in it.usingStrings
        }.unique("恢复播放方法")
        val proxy = pause.usingFields.map { it.field }.distinctBy { it.descriptor }.filter { candidate ->
            candidate.className == BASE_FEED_PANEL && resume.usingFields.any { it.field.descriptor == candidate.descriptor }
        }.unique("面板播放代理")
        val player = type("$DOUYIN_PACKAGE.feed.panel.BasePanelProxyOrigin").fields.filter { field ->
            val methods = getClassData(field.typeName)?.methods.orEmpty()
            methods.any { it.name == "getPlayerManager" && it.paramCount == 0 } &&
                methods.any { it.name == "getCurrentSpeed" && it.hasSignature(emptyList(), "float") } &&
                methods.any { it.name == "isPlaying" && it.hasSignature(emptyList(), "boolean") }
        }.unique("面板播放器")
        targets[FeedHookTarget.FeedPlayer] = listOf(proxy, player).joinToString("|") { it.descriptor }
        targets[FeedHookTarget.PlaybackControls] = listOf(pause, resume).joinToString("|") { it.descriptor }
    },
    EntryProbe(HostEntrypoint.NativeHoldSpeed) { targets, markMatched ->
        val gesture = findMethod {
            matcher { usingEqStrings("side_long_press", "middle_long_press") }
        }.filter {
            it.className.startsWith("$DOUYIN_PACKAGE.control.speed.presenter.") &&
                it.hasSignature(listOf("android.view.MotionEvent"), "boolean")
        }.unique("长按加速手势")
        markMatched()
        // The player and the long-press menu both consult this eligibility check.
        targets[FeedHookTarget.NativeHoldSpeed] = gesture.invokes.distinctBy { it.descriptor }.filter {
            Modifier.isStatic(it.modifiers) && it.hasSignature(listOf(AWEME, STRING), "boolean")
        }.unique("长按加速可用性判断").descriptor
    },
    EntryProbe(HostEntrypoint.ProgressGesture) { targets, _ ->
        val config = findClass {
            matcher {
                superClass("com.ss.android.ugc.bytex.kt_intermediate.runtime.CompactDataClassBase")
                addMethod { name("getDuration"); paramCount(0); returnType("long") }
                addMethod { name("getX"); paramCount(0); returnType("int") }
                addMethod { name("getY"); paramCount(0); returnType("int") }
            }
        }.filter { candidate -> candidate.fields.any { it.serializedName() == "long_press_duration" } }
            .unique("长按进度条配置")
        val gestures = listOf(method(config.name, "getDuration", emptyList(), "long"),
            method(config.name, "getX", emptyList(), "int"), method(config.name, "getY", emptyList(), "int"))
        targets[FeedHookTarget.ProgressGesture] = gestures.joinToString("|") { it.descriptor }
    },
    EntryProbe(HostEntrypoint.CommentImages) { targets, _ ->
        val initializer = findMethod {
            matcher { name("<clinit>"); usingEqStrings("comment_image_publish_config") }
        }.unique("评论发图配置")
        val switches = type(initializer.className).methods.filter {
            it.hasSignature(emptyList(), "boolean") && Modifier.isStatic(it.modifiers)
        }
        check(switches.size == 2 && switches.any { candidate ->
            candidate.invokes.any { it.descriptor != candidate.descriptor && it in switches }
        }) { "评论发图开关结构已变化" }
        targets[FeedHookTarget.ImageComments] = switches.joinToString("|") { it.descriptor }
    },
    EntryProbe(HostEntrypoint.CommentTheme) { targets, markMatched ->
        val methods = type("$DOUYIN_PACKAGE.comment.viewmodel.CommentColorViewModel").methods
        val read = methods.filter { it.paramCount == 0 && "getColorMode" in it.usingStrings &&
            it.returnType?.let { color -> (color.modifiers and ACC_ENUM) != 0 } == true
        }.unique("读取评论配色")
        markMatched()
        val apply = methods.filter {
            it.hasSignature(listOf(read.returnTypeName), "void") && "setColorMode" in it.usingStrings
        }.unique("应用评论配色")
        targets[FeedHookTarget.CommentTheme] = listOf(read, apply).joinToString("|") { it.descriptor }
    },
    EntryProbe(HostEntrypoint.HighQuality) { targets, _ ->
        targets[FeedHookTarget.HighQuality] = findMethod {
            matcher { paramCount(0); returnType("boolean"); usingEqStrings("enable_high_quality_video_jx") }
        }.filter { it.className.startsWith("$DOUYIN_PACKAGE.property.bytebench.") }
            .unique("高画质策略开关").descriptor
    },
    EntryProbe(HostEntrypoint.FollowingLiveCount) { targets, _ ->
        val config = type("$DOUYIN_PACKAGE.homepage.api.data.FollowLiveLabelDisplaySettings")
        targets[FeedHookTarget.FollowingLiveCount] = config.methods.filter { candidate ->
            candidate.hasSignature(emptyList(), "java.lang.Integer") &&
                candidate.usingFields.any { it.field.className == config.name && it.field.name == "showLiveLabel" }
        }.unique("关注页直播计数设置").descriptor
    },
    EntryProbe(HostEntrypoint.StartupForward) { targets, _ ->
        val splash = type("$DOUYIN_PACKAGE.splash.SplashActivity")
        targets[FeedHookTarget.StartupForward] = splash.methods.filter {
            it.hasSignature(listOf("android.os.Bundle"), "void") && "extra_splash_data" in it.usingStrings &&
                it.usingFields.any { access -> access.field.name == "mJumped" }
        }.unique("启动页跳转方法").descriptor
    },
    EntryProbe(HostEntrypoint.BottomTabs) { _, _ ->
        method("$DOUYIN_PACKAGE.homepage.tab.ui.bottom.BottomTab", "getCurrentTabId", emptyList(), "java.lang.String")
    },
    EntryProbe(HostEntrypoint.LongPress) { _, markMatched ->
        val layout = "$DOUYIN_PACKAGE.feed.ui.LongPressLayout"
        method(layout, "<init>", listOf(CONTEXT, "android.util.AttributeSet", "int"))
        method(layout, "onTouchEvent", listOf("android.view.MotionEvent"), "boolean")
        markMatched()
        fields(layout, "longPressRunnable")
    },
    EntryProbe(HostEntrypoint.CommentPanel) { targets, markMatched ->
        val page = type("$DOUYIN_PACKAGE.comment.ui.CommentListPageFragment")
        val bind = page.methods.filter { candidate ->
            candidate.hasSignature(listOf(VIEW), "void") && candidate.invokes.any {
                it.name == "addOnPageChangeListener" && it.className == "androidx.viewpager.widget.ViewPager"
            }
        }.unique("评论面板绑定方法")
        markMatched()
        val nested = page.fields.filter { it.typeName == "$DOUYIN_PACKAGE.comment.widget.CommentNestedLayout" }
            .unique("评论面板布局")
        method(nested.typeName, "getPlaceHolderView", emptyList())
        targets[FeedHookTarget.CommentPanel] = bind.descriptor
        targets[FeedHookTarget.CommentPanelLayout] = nested.descriptor
    },
    EntryProbe(HostEntrypoint.WorkTools) { targets, markMatched ->
        val work = method(BASE_FEED_PANEL, "getCurrentAweme", emptyList(), AWEME).returnTypeName
        method(work, "getVideo", emptyList(), VIDEO)
        markMatched()
        fields(work, "desc", "city", "images")
        val video = type(VIDEO)
        targets[FeedHookTarget.WorkVideoUrls] = listOf(video.serializedField("download_addr"), video.serializedField("play_addr"))
            .joinToString("|") { it.descriptor }
    },
)

internal fun inspectHostEntrypoints(
    context: Context,
    version: DouyinVersion,
    force: Boolean,
    debugLogging: Boolean,
    dexKitPreloaded: Boolean,
    progress: (HostScanProgress) -> Unit,
): HostEntrypointReport {
    val paths = try {
        hostDexPaths(context)
    } catch (_: PackageManager.NameNotFoundException) {
        return HostEntrypointReport(problem = "未找到抖音安装包")
    } catch (_: SecurityException) {
        return HostEntrypointReport(problem = "系统限制读取抖音安装包")
    }
    val fingerprint = scanFingerprint(version, paths)
    val cache = context.getSharedPreferences("host_compatibility", Context.MODE_PRIVATE)
    if (!force) cachedReport(cache, fingerprint)?.takeIf { it.problem == null }?.let { return it }

    progress(HostScanProgress(5, "正在打开抖音安装包"))
    val report = try {
        if (!dexKitPreloaded) System.loadLibrary("dexkit")
        val loader = PathClassLoader(paths, ClassLoader.getSystemClassLoader().parent)
        val targets = mutableMapOf<FeedHookTarget, String>()
        val results = DexKitBridge.create(loader, useMemoryDexFile = false).use { dex ->
            probes.mapIndexed { index, probe ->
                progress(HostScanProgress(10 + index * 85 / probes.size, "正在定位${probe.title}"))
                var foundEntry = false
                val problem = try {
                    val matches = mutableMapOf<FeedHookTarget, String>()
                    probe.find(dex, matches) { foundEntry = true }
                    targets.putAll(matches)
                    if (debugLogging) {
                        Log.d(TAG, "DexKit scan · ${probe.title}: " +
                            matches.entries.joinToString { (target, descriptor) -> "${target.name}=$descriptor" }
                                .ifEmpty { "入口匹配" })
                    }
                    null
                } catch (error: CancellationException) {
                    throw error
                } catch (error: IllegalStateException) {
                    error.message ?: "入口签名不匹配"
                } catch (error: Exception) {
                    Log.w(TAG, "Could not resolve ${probe.title} with DexKit", error)
                    "入口读取失败"
                }
                HostEntrypointCheck(probe.entrypoint, problem, partial = problem != null && foundEntry).also {
                    if (problem != null) Log.w(TAG, "${it.title} · $problem")
                }
            }
        }
        HostEntrypointReport(results, targets = targets)
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Log.w(TAG, "Could not scan the installed Douyin APK with DexKit", error)
        HostEntrypointReport(problem = "无法扫描抖音安装包")
    } catch (error: LinkageError) {
        Log.w(TAG, "Could not load DexKit", error)
        HostEntrypointReport(problem = "DexKit 加载失败")
    }
    val editor = cache.edit().clear().putString("package", fingerprint).putString("problem", report.problem)
    report.checks.forEach { check ->
        if (check.problem != null) {
            editor.putString("problem_${check.title}", check.problem)
            editor.putBoolean("partial_${check.title}", check.partial)
        }
    }
    report.targets.forEach { (target, descriptor) -> editor.putString(target.key, descriptor) }
    editor.apply()
    return report
}

internal fun readHostEntrypointReport(context: Context, version: DouyinVersion): HostEntrypointReport? {
    val fingerprint = runCatching { scanFingerprint(version, hostDexPaths(context)) }.getOrNull() ?: return null
    return cachedReport(context.getSharedPreferences("host_compatibility", Context.MODE_PRIVATE), fingerprint)
}

internal fun HostEntrypointReport.coverageBundle(version: DouyinVersion): Bundle = Bundle().apply {
    putString("version", version.label)
    putLong("lastUpdatedAt", version.lastUpdatedAt)
    putString("problem", problem)
    checks.forEach { check ->
        putString("problem_${check.title}", check.problem)
        putBoolean("partial_${check.title}", check.partial)
    }
}

internal fun Bundle.readHostScanResult(): HostEntrypointReport {
    val problem = getString("problem")
    val checks = if (problem != null) emptyList() else probes.map { probe ->
        HostEntrypointCheck(probe.entrypoint, getString("problem_${probe.title}"), getBoolean("partial_${probe.title}"))
    }
    val targets = FeedHookTarget.entries.mapNotNull { target ->
        getString(target.key)?.let { target to it }
    }.toMap()
    return HostEntrypointReport(checks, problem, targets = targets)
}

internal fun Context.saveHostCoverage(data: Bundle): Boolean {
    val version = douyinVersion() ?: return false
    if (data.getString("version") != version.label || data.getLong("lastUpdatedAt") != version.lastUpdatedAt) return false
    val problem = data.getString("problem")?.take(256)
    if (problem == null && probes.any { !data.containsKey("partial_${it.title}") }) return false
    val fingerprint = scanFingerprint(version, hostDexPaths(this))
    val editor = getSharedPreferences("host_compatibility", Context.MODE_PRIVATE).edit().clear()
        .putString("package", fingerprint).putString("problem", problem)
    probes.forEach { probe ->
        data.getString("problem_${probe.title}")?.let { reason ->
            editor.putString("problem_${probe.title}", reason.take(256))
            editor.putBoolean("partial_${probe.title}", data.getBoolean("partial_${probe.title}"))
        }
    }
    return editor.commit()
}

private fun cachedReport(cache: SharedPreferences, fingerprint: String): HostEntrypointReport? {
    if (cache.getString("package", null) != fingerprint) return null
    val problem = cache.getString("problem", null)
    val checks = if (problem != null) emptyList() else probes.map { probe ->
        HostEntrypointCheck(
            probe.entrypoint,
            cache.getString("problem_${probe.title}", null),
            partial = cache.getBoolean("partial_${probe.title}", false),
        )
    }
    return HostEntrypointReport(checks, problem, fromCache = true, targets = readTargets(cache))
}

private fun readTargets(cache: SharedPreferences): Map<FeedHookTarget, String> =
    FeedHookTarget.entries.mapNotNull { target -> cache.getString(target.key, null)?.let { target to it } }.toMap()

private fun MethodData.hasSignature(args: List<String>, returns: String): Boolean =
    paramTypeNames == args && returnTypeName == returns

private fun <T> List<T>.unique(label: String): T =
    singleOrNull() ?: error("$label 匹配到 $size 个入口")

private fun hostDexPaths(context: Context): String {
    val host = context.packageManager.getApplicationInfo(DOUYIN_PACKAGE, 0)
    return (listOf(host.sourceDir) + host.splitSourceDirs.orEmpty()).joinToString(File.pathSeparator)
}

private fun scanFingerprint(version: DouyinVersion, paths: String): String =
    "$COMPATIBILITY_CACHE_SCHEMA|${version.label}|${version.lastUpdatedAt}|$paths"

private fun DexKitBridge.type(owner: String): ClassData = getClassData(owner) ?: error("未找到 $owner")

private fun DexKitBridge.method(owner: String, name: String, args: List<String>, returns: String? = null): MethodData {
    var type: ClassData? = type(owner)
    while (type != null) {
        val matches = type.methods.filter { it.name == name && it.paramTypeNames == args &&
            (returns == null || it.returnTypeName == returns) }
        if (matches.isNotEmpty()) return matches.singleOrNull() ?: error("入口签名不唯一：$name")
        type = type.superClass
    }
    error("未找到 $name 的匹配签名")
}

private fun DexKitBridge.fields(owner: String, vararg names: String) {
    val declared = type(owner).fields.map { it.name }
    check(names.all { it in declared }) { "缺少字段 ${names.filterNot { it in declared }.joinToString()}" }
}

private fun ClassData.serializedField(name: String, fieldType: String? = null): FieldData =
    fields.filter { (fieldType == null || it.typeName == fieldType) && it.serializedName() == name }.unique(name)

private fun FieldData.serializedName(): String? =
    annotations.firstOrNull { it.typeName == "com.google.gson.annotations.SerializedName" }
        ?.elements?.firstOrNull { it.name == "value" }?.value?.stringValue()
