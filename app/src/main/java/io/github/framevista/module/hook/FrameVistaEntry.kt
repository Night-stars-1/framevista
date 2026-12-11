package io.github.framevista.module.hook

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import io.github.framevista.module.DEBUG_LOGGING
import io.github.framevista.module.DOUYIN_PACKAGE
import io.github.framevista.module.HoldAction
import io.github.framevista.module.MODULE_PACKAGE
import io.github.framevista.module.OpacityTarget
import io.github.framevista.module.Option
import io.github.framevista.module.SETTINGS_GROUP
import io.github.framevista.module.Selection
import io.github.framevista.module.douyinVersion
import io.github.framevista.module.readOpacities
import io.github.framevista.module.readOptions
import io.github.framevista.module.readSelections
import io.github.framevista.module.scrollDurations
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import io.github.nightstars1.hookbridge.HookBridgeXposedModule
import io.github.nightstars1.hookbridge.XposedHookBridge
import io.github.nightstars1.hookbridge.intercept
import java.util.concurrent.atomic.AtomicBoolean

internal const val TAG = "FrameVista"
internal const val MAIN_ACTIVITY = "$DOUYIN_PACKAGE.main.MainActivity"
internal const val DETAIL_ACTIVITY = "$DOUYIN_PACKAGE.detail.ui.DetailActivity"

class FrameVistaEntry : HookBridgeXposedModule() {
    private val registered = AtomicBoolean(false)
    private val initialized = AtomicBoolean(false)
    @Volatile
    private var lifecycle: HostLifecycle? = null

    override fun onPackageReady(param: PackageReadyParam) {
        if (param.packageName != DOUYIN_PACKAGE || !param.isFirstPackage ||
            Application.getProcessName() != DOUYIN_PACKAGE || !registered.compareAndSet(false, true)
        ) return

        installSafely("application startup") {
            val loader = param.classLoader
            val host = Class.forName(param.applicationInfo.className, false, loader).asSubclass(Application::class.java)
            host.getDeclaredMethod("onCreate").intercept { chain ->
                val application = chain.thisObject as? Application
                if (application?.packageName == DOUYIN_PACKAGE && initialized.compareAndSet(false, true)) {
                    installSafely("initialize") { initialize(application, loader) }
                }
                chain.proceed()
            }
        }
    }

    override fun onHotReloading(param: HotReloadingParam): Boolean {
        val host = lifecycle ?: return false
        return onHostMainThread {
            param.setSavedInstanceState(host.reloadState())
            host.close()
            lifecycle = null
            true
        }
    }

    override fun onHotReloaded(param: HotReloadedParam) {
        check(param.processName == DOUYIN_PACKAGE)
        val state = requireNotNull(param.savedInstanceState as? Array<*>)
        val app = requireNotNull(state.getOrNull(0) as? Application)
        val started = (state.getOrNull(1) as? Array<*>)?.filterIsInstance<Activity>().orEmpty()
        val resumed = (state.getOrNull(2) as? Array<*>)?.filterIsInstance<Activity>().orEmpty()
        onHostMainThread {
            XposedHookBridge.attach(this)
            param.oldHookHandles.forEach { it.unhook() }
            registered.set(true)
            initialized.set(true)
            initialize(app, app.classLoader, started, resumed)
            checkNotNull(lifecycle)
            Log.i(TAG, "Hot reloaded in PID ${android.os.Process.myPid()} (retired ${param.oldHookHandles.size} hooks)")
        }
    }

    private fun initialize(
        application: Application,
        loader: ClassLoader,
        started: List<Activity> = emptyList(),
        resumed: List<Activity> = emptyList(),
    ) {
        lifecycle = initializeHostHooks(
            application, loader, moduleApkPath = moduleApplicationInfo.sourceDir,
            started = started, resumed = resumed,
        )
    }
}

internal fun initializeHostHooks(
    application: Application,
    loader: ClassLoader,
    zygisk: Boolean = false,
    dexKitPreloaded: Boolean = false,
    moduleApkPath: String? = null,
    started: List<Activity> = emptyList(),
    resumed: List<Activity> = emptyList(),
): HostLifecycle? {
    val version = application.douyinVersion() ?: return null
    val backendKey = "$MODULE_PACKAGE.active"
    val owner = if (zygisk) "Zygisk" else "LSPosed"
    val process = System.getProperties()
    synchronized(process) {
        if (process.containsKey(backendKey)) {
            Log.i(TAG, "Ignoring $owner because ${process.getProperty(backendKey)} is already active")
            return null
        }
        process.setProperty(backendKey, owner)
    }
    val host = HostLifecycle(application, started, resumed)
    host.onClose { synchronized(process) { process.remove(backendKey) } }
    val preferences = application.getSharedPreferences(SETTINGS_GROUP, Context.MODE_PRIVATE)
    if (!preferences.contains(Selection.UpperLeft.key)) {
        preferences.edit().putInt(Selection.UpperLeft.key, HoldAction.Settings.ordinal).apply()
    }
    val settings = LiveSettings(preferences)
    val settingsLauncher = HostSettingsLauncher(host, moduleApkPath, owner)
    installSafely("desktop settings connection") { connectDesktopSettings(host, preferences, owner) }
    val options = { if (host.running) settings.current.options else emptySet() }
    val selections = { settings.current.selections }
    val installed = mutableSetOf<FeedHookTarget>()
    var feed: FeedActions? = null
    var updateFullscreenVideo: (() -> Unit)? = null
    val policy = FeedActivityPolicy(host, options, selections)
    installSafely("compatibility launch") {
        HostCompatibilityLaunch(host, version, preferences, zygisk, dexKitPreloaded) { targets ->
            val members = ResolvedFeedTargets(loader, targets)
            fun install(target: FeedHookTarget, vararg required: FeedHookTarget, action: () -> Unit) {
                val descriptor = targets[target] ?: return
                if (required.all { it in members }) {
                    installDiscovered(installed, target, descriptor, settings.current.debugLogging, action)
                }
            }
            install(FeedHookTarget.FeedPanelResumed) {
                feed = FeedActions(loader, members.method(FeedHookTarget.FeedPanelResumed)).also {
                    it.installCurrentWork(host, options)
                }
            }
            install(FeedHookTarget.RecommendationMerge) {
                installRecommendFilter(loader, members.method(FeedHookTarget.RecommendationMerge), options)
            }
            install(FeedHookTarget.PageScroll) {
                installScrollDuration(members.method(FeedHookTarget.PageScroll)) {
                    scrollDurations[selections()[Selection.Scroll] ?: 0]
                }
            }
            feed?.let { actions ->
                install(FeedHookTarget.PlaybackDispatch, FeedHookTarget.PlaybackPanel, FeedHookTarget.FeedPager,
                    FeedHookTarget.CommentVisibility) {
                    actions.installAutoNext(members.method(FeedHookTarget.PlaybackDispatch),
                        members.method(FeedHookTarget.PlaybackPanel), members.field(FeedHookTarget.FeedPager),
                        members.field(FeedHookTarget.CommentVisibility), options)
                }
                install(FeedHookTarget.FeedPlayer) { actions.setPlayer(members.fields(FeedHookTarget.FeedPlayer)) }
                install(FeedHookTarget.PlaybackControls) {
                    actions.setPlaybackControls(members.methods(FeedHookTarget.PlaybackControls))
                }
                install(FeedHookTarget.WorkVideoUrls) { actions.setVideoUrls(members.fields(FeedHookTarget.WorkVideoUrls)) }
            }
            install(FeedHookTarget.FeedDoubleTap) {
                installDoubleTap(members.method(FeedHookTarget.FeedDoubleTap), options)
            }
            install(FeedHookTarget.TopTabRoutes) {
                installTopTabs(members.methods(FeedHookTarget.TopTabRoutes),
                    if (FeedHookTarget.TopTabContent in members) members.method(FeedHookTarget.TopTabContent) else null,
                    if (FeedHookTarget.TopTabCachedIds in members) members.field(FeedHookTarget.TopTabCachedIds) else null,
                ) { selections()[Selection.Tabs] ?: 0 }
            }
            install(FeedHookTarget.ProgressGesture) {
                installProgressGesture(members.methods(FeedHookTarget.ProgressGesture)) { Option.EnhancedProgress in options() }
            }
            install(FeedHookTarget.ImageComments) {
                installImageCommentOption(members.methods(FeedHookTarget.ImageComments)) { Option.CommentImages in options() }
            }
            install(FeedHookTarget.CommentTheme) {
                installCommentTheme(members.methods(FeedHookTarget.CommentTheme)) { Option.DarkComments in options() }
            }
            install(FeedHookTarget.CommentPanel, FeedHookTarget.CommentPanelLayout) {
                installCommentPanel(members.method(FeedHookTarget.CommentPanel),
                    members.field(FeedHookTarget.CommentPanelLayout), { feed }, host, options)
            }
            install(FeedHookTarget.HighQuality) {
                installHighQuality(members.method(FeedHookTarget.HighQuality)) { Option.HighQuality in options() }
            }
            install(FeedHookTarget.FollowingLiveCount) {
                installLiveCount(members.method(FeedHookTarget.FollowingLiveCount)) { Option.HideLiveCount in options() }
            }
            install(FeedHookTarget.StartupForward) {
                installDirectStartup(members.method(FeedHookTarget.StartupForward)) { Option.DirectStartup in options() }
            }
            install(FeedHookTarget.FullscreenResize, FeedHookTarget.FullscreenDimensions) {
                updateFullscreenVideo = installFullscreenVideo(loader, members.methods(FeedHookTarget.FullscreenResize),
                    members.fields(FeedHookTarget.FullscreenDimensions), host) { Option.Fullscreen in options() }
            }
        }
    }
    Log.i(TAG, "Loaded host ${version.label} (${settings.current.options.size} settings enabled)")

    installSafely("host experiments") { installExperiments(loader, options) }
    installSafely("update prompts") { installUpdatePrompt { Option.HideUpdatePrompt in options() } }
    val updateCoin = installSafely("coin pendant") {
        installPendant(host, loader, "com.ss.android.ugc.campaign.coin.pendant.CoinPendantView") { Option.HideCoin in options() }
    }
    val updateCampaign = installSafely("campaign pendant") {
        installPendant(host, loader, "$DOUYIN_PACKAGE.specact.pendant.view.OptimizedLottieAnimationView") { Option.HideCampaign in options() }
    }

    val updateViewing = installSafely("viewing preferences") {
        installViewingPreferences(host, settings.current.options)
    }
    val updateOpacity = installSafely("interface opacity") {
        installOpacity(host, settings.current.visibleOpacities, Option.Fullscreen in options())
    }
    installSafely("long press") {
        installLongPress(loader, host, { feed }, options, selections, policy::tilted, settingsLauncher::open)
    }
    installSafely("splash page") {
        val splash = Class.forName(
            "com.bytedance.ies.ugc.aweme.commercialize.splash.show.SplashAdActivity", false, loader,
        ).asSubclass(Activity::class.java)
        splash.getDeclaredMethod("onCreate", Bundle::class.java).intercept { chain ->
            val result = chain.proceed()
            val activity = chain.thisObject as Activity
            if (Option.SkipSplashAd in options() && !activity.isFinishing) {
                activity.finish()
                Log.i(TAG, "Closed splash ad page")
            }
            result
        }
    }

    val main = Handler(Looper.getMainLooper())
    val refresh = Runnable {
        if (!host.running) return@Runnable
        val before = settings.current
        val after = try {
            settings.reload()
        } catch (error: Exception) {
            Log.w(TAG, "Could not read updated settings", error)
            return@Runnable
        }
        val fullscreen = Option.Fullscreen in after.options
        val fullscreenChanged = (Option.Fullscreen in before.options) != fullscreen
        if (before.visibleOpacities != after.visibleOpacities || fullscreenChanged) {
            updateOpacity?.invoke(after.visibleOpacities, fullscreen)
        }
        if (before.viewingOptions != after.viewingOptions) updateViewing?.invoke(after.options)
        if (fullscreenChanged) updateFullscreenVideo?.invoke()
        if (before.options != after.options) {
            updateCoin?.invoke()
            updateCampaign?.invoke()
            Log.i(TAG, "Updated options: ${after.options.joinToString { it.key }}")
        }
        if (before.options != after.options || before.selections != after.selections) policy.refresh()
    }
    val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        main.removeCallbacks(refresh)
        main.post(refresh)
    }
    preferences.registerOnSharedPreferenceChangeListener(listener)
    host.onClose {
        preferences.unregisterOnSharedPreferenceChangeListener(listener)
        main.removeCallbacks(refresh)
    }
    main.post(refresh)
    return host
}

private inline fun installDiscovered(
    installed: MutableSet<FeedHookTarget>,
    target: FeedHookTarget,
    descriptor: String,
    debugLogging: Boolean,
    install: () -> Unit,
) {
    if (target in installed) return
    if (installSafely("${target.name} from DexKit", install) != null) {
        installed += target
        if (debugLogging) Log.d(TAG, "DexKit hook · ${target.name}: $descriptor")
    }
}

private data class SettingsSnapshot(
    val options: Set<Option>,
    val opacities: Map<OpacityTarget, Int>,
    val selections: Map<Selection, Int>,
    val debugLogging: Boolean,
) {
    val viewingOptions = options.filterTo(mutableSetOf()) {
        it == Option.Immersive || it == Option.KeepScreenOn || it == Option.Fullscreen || it == Option.GlobalImmersive
    }

    val visibleOpacities = if (Option.Fullscreen !in options) opacities else buildMap {
        for (target in OpacityTarget.entries) {
            val keepCaption = target == OpacityTarget.Caption && Option.FullscreenCaption in options
            val keepSidebar = (target.rightColumn || target == OpacityTarget.Record) && Option.FullscreenSidebar in options
            if (!keepCaption && !keepSidebar) put(target, 0)
        }
    }
}

private class LiveSettings(private val preferences: SharedPreferences) {
    @Volatile
    var current = read()
        private set

    fun reload(): SettingsSnapshot = read().also { current = it }

    private fun read() = SettingsSnapshot(
        preferences.readOptions(), preferences.readOpacities().filterValues { it < 100 }, preferences.readSelections(),
        debugLogging = preferences.getBoolean(DEBUG_LOGGING, false),
    )
}

internal inline fun <T> installSafely(feature: String, install: () -> T): T? {
    return try {
        val installed = install()
        Log.i(TAG, "Ready: $feature")
        installed
    } catch (error: Exception) {
        Log.w(TAG, "Unavailable: $feature", error)
        null
    } catch (error: LinkageError) {
        Log.w(TAG, "Incompatible host classes: $feature", error)
        null
    }
}

