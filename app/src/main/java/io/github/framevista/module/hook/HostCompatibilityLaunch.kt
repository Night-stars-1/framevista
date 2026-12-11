package io.github.framevista.module.hook

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Parcel
import android.os.ResultReceiver
import android.util.Log
import androidx.activity.ComponentDialog
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.framevista.module.CompatibilityProgressCard
import io.github.framevista.module.DEBUG_LOGGING
import io.github.framevista.module.DouyinVersion
import io.github.framevista.module.REPORT_HOST_COVERAGE
import io.github.framevista.module.SCAN_HOST_ENTRYPOINTS
import io.github.framevista.module.hostModuleUri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

internal class HostCompatibilityLaunch(
    private val host: HostLifecycle,
    private val version: DouyinVersion,
    private val preferences: SharedPreferences,
    private val zygisk: Boolean,
    private val dexKitPreloaded: Boolean,
    private val onTargets: (Map<FeedHookTarget, String>) -> Unit,
) : Application.ActivityLifecycleCallbacks {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val cache = host.application.getSharedPreferences("framevista_compatibility", Context.MODE_PRIVATE)
    private val packageKey = "$COMPATIBILITY_CACHE_SCHEMA|${version.label}|${version.lastUpdatedAt}"
    private val cacheGeneration = preferences.getLong(COMPATIBILITY_CACHE_GENERATION, 0L)
    private val progress = MutableStateFlow(HostScanProgress(0, "正在检测 Hook 入口"))
    private var attempted = false
    private var scanning = false
    private var dialog: ComponentDialog? = null
    private var owner: Activity? = null

    init {
        if (cache.getString("targets_package", null) == packageKey && !requiresRebuild()) {
            onTargets(FeedHookTarget.entries.mapNotNull { target ->
                cache.getString(target.key, null)?.let { target to it }
            }.toMap())
        }
        host.onClose {
            scope.cancel()
            dismissDialog()
        }
        host.register(this)
    }

    override fun onActivityResumed(activity: Activity) {
        if (activity.javaClass.name != MAIN_ACTIVITY && activity.javaClass.name != DETAIL_ACTIVITY) return
        activity.window.decorView.post {
            if (!host.running || activity.isFinishing || activity.isDestroyed ||
                activity.isInPictureInPictureMode || !activity.window.decorView.isAttachedToWindow
            ) return@post
            if (scanning) {
                showProgress(activity)
            } else if (!attempted && (requiresRebuild() || cache.getString("completed", null) != packageKey)) {
                attempted = true
                scanning = true
                showProgress(activity)
                scope.launch { scan() }
            }
        }
    }

    private suspend fun scan() {
        val report = withContext(Dispatchers.IO) {
            if (!zygisk) {
                val result = scanWithModuleApp()
                runCatching { host.application.saveHostCoverage(result.coverageBundle(version)) }
                    .onFailure { Log.w(TAG, "Could not record compatibility in Douyin", it) }
                return@withContext result
            }
            val scanContext = currentCoroutineContext()
            val application = host.application
            val result = inspectHostEntrypoints(
                application, version, requiresRebuild(), preferences.getBoolean(DEBUG_LOGGING, false), dexKitPreloaded,
            ) {
                scanContext.ensureActive()
                progress.value = it
            }
            runCatching {
                application.contentResolver.call(hostModuleUri, REPORT_HOST_COVERAGE, null, result.coverageBundle(version))
            }.onFailure { Log.w(TAG, "Could not share compatibility coverage", it) }
            result
        }
        if (report.problem == null) {
            val editor = cache.edit().putString("targets_package", packageKey).putString("completed", packageKey)
                .putLong(COMPATIBILITY_CACHE_GENERATION, cacheGeneration)
            FeedHookTarget.entries.forEach { editor.remove(it.key) }
            report.targets.forEach { (target, descriptor) -> editor.putString(target.key, descriptor) }
            editor.apply()
            onTargets(report.targets)
        }
        scanning = false
        progress.value = HostScanProgress(100, "适配检测结束")
        report.problem?.let { Log.w(TAG, it) }
        Log.i(TAG, "Recorded the compatibility check for ${version.label}")
        delay(650)
        dismissDialog()
    }

    private fun scanWithModuleApp(): HostEntrypointReport {
        val receiver = object : ResultReceiver(null) {
            override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                val message = resultData?.getString("message") ?: return
                progress.update { current ->
                    if (current.value >= resultCode) current else HostScanProgress(resultCode, message)
                }
            }
        }
        val parcel = Parcel.obtain()
        val progressReceiver = try {
            receiver.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            ResultReceiver.CREATOR.createFromParcel(parcel)
        } finally {
            parcel.recycle()
        }
        val args = Bundle().apply {
            putBoolean("force", requiresRebuild())
            putBoolean(DEBUG_LOGGING, preferences.getBoolean(DEBUG_LOGGING, false))
            putParcelable("progress", progressReceiver)
        }
        val result = runCatching {
            host.application.contentResolver.call(hostModuleUri, SCAN_HOST_ENTRYPOINTS, null, args)?.readHostScanResult()
        }.onFailure { Log.w(TAG, "Could not scan DexKit symbols through the module app", it) }.getOrNull()
        return result ?: HostEntrypointReport(problem = "无法连接模块进行检测")
    }

    private fun requiresRebuild() = cache.getLong(COMPATIBILITY_CACHE_GENERATION, 0L) != cacheGeneration

    private fun showProgress(activity: Activity) {
        if (owner === activity && dialog?.isShowing == true) return
        dismissDialog()
        runCatching {
            val popup = showHostProgressDialog(activity) {
                val state by progress.collectAsStateWithLifecycle()
                val theme = remember { ThemeController(ColorSchemeMode.System) }
                MiuixTheme(controller = theme) { CompatibilityProgressCard(state) }
            }
            owner = activity
            dialog = popup
            Log.i(TAG, "Opened the compatibility check inside Douyin PID ${android.os.Process.myPid()}")
        }.onFailure { Log.w(TAG, "Could not show the embedded compatibility check", it) }
    }

    private fun dismissDialog() {
        dialog?.dismiss()
        dialog = null
        owner = null
    }

    override fun onActivityStopped(activity: Activity) {
        if (owner === activity) dismissDialog()
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = onActivityStopped(activity)
}
