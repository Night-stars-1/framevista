package io.github.framevista.module.hook

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.util.AtomicFile
import android.util.Log
import android.view.ContextThemeWrapper
import android.widget.Toast
import io.github.framevista.module.MODULE_PACKAGE
import io.github.framevista.module.R
import io.github.framevista.module.WorkSnapshot
import io.github.framevista.module.hostModuleApkUri
import io.github.nightstars1.hookbridge.activity.ModuleActivities
import io.github.nightstars1.hookbridge.activity.registerModuleAppActivities
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class HostSettingsLauncher(
    private val host: HostLifecycle,
    private val moduleApkPath: String?,
    private val backend: String,
) {
    private val app = host.application
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val proxyActivity by lazy { findProxyActivity(app) }
    private var opening = false
    private var resourcesApk: File? = null

    init {
        ModuleActivities.init(
            ModuleActivities.Config(
                moduleApkPath = { requireNotNull(resourcesApk).absolutePath },
                isResourcesReady = { resources ->
                    runCatching { resources.getResourcePackageName(R.style.Theme_FrameVista_Floating) }.getOrNull() == MODULE_PACKAGE
                },
            ),
        )
        host.onClose {
            scope.cancel()
            EmbeddedSettingsActivity.finishOpenSettings()
        }
    }

    fun open(activity: Activity, work: WorkSnapshot?, openTools: Boolean): Boolean {
        if (!host.running || activity.isFinishing || activity.isDestroyed) return false
        if (opening) return true
        opening = true
        scope.launch {
            try {
                if (resourcesApk == null) {
                    resourcesApk = withContext(Dispatchers.IO) { findResourceApk(app, moduleApkPath) }
                }
                if (!host.running || activity.isFinishing || activity.isDestroyed || !activity.hasWindowFocus()) return@launch
                check(app.registerModuleAppActivities(proxyActivity)) { "Could not register embedded settings" }
                ModuleActivities.installInstrumentation()
                activity.startActivity(Intent(activity, EmbeddedSettingsActivity::class.java).apply {
                    putExtra("backend", backend)
                    putExtra("openTools", openTools)
                    if (work != null) {
                        putExtra("workId", work.id)
                        putExtra("caption", work.caption)
                        putExtra("city", work.city)
                        putStringArrayListExtra("video", ArrayList(work.video))
                        putStringArrayListExtra("images", ArrayList(work.images))
                    }
                })
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "Could not open embedded Settings Activity", error)
                Toast.makeText(activity, "无法打开模块设置", Toast.LENGTH_SHORT).show()
            } finally {
                opening = false
            }
        }
        return true
    }
}

@Suppress("DEPRECATION")
private fun findResourceApk(app: Application, moduleApkPath: String?): File {
    val installed = runCatching { app.packageManager.getApplicationInfo(MODULE_PACKAGE, 0).sourceDir }.getOrNull()
    listOfNotNull(moduleApkPath, installed).map(::File).firstOrNull { it.isFile && it.canRead() }?.let { return it }

    // The companion app can supply its own resources when the Zygisk process cannot read its APK directly.
    val cached = AtomicFile(File(app.codeCacheDir, "framevista-module-resources.apk"))
    val input = requireNotNull(app.contentResolver.openInputStream(hostModuleApkUri))
    input.use {
        val output = cached.startWrite()
        try {
            input.copyTo(output)
            cached.finishWrite(output)
        } catch (error: Exception) {
            cached.failWrite(output)
            throw error
        }
    }
    return cached.baseFile
}

@Suppress("DEPRECATION")
private fun findProxyActivity(app: Application): Class<*>? {
    val activities = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_ACTIVITIES).activities.orEmpty()
    val candidates = activities.filter { info ->
        info.enabled && info.processName == app.packageName && info.launchMode == ActivityInfo.LAUNCH_MULTIPLE &&
            info.targetActivity == null && info.flags and ActivityInfo.FLAG_NO_HISTORY == 0
    }
    val firstFloating = candidates.firstNotNullOfOrNull { info ->
        val theme = ContextThemeWrapper(app, info.themeResource).obtainStyledAttributes(R.styleable.HostProxyWindow)
        val floating = try {
            theme.getBoolean(R.styleable.HostProxyWindow_android_windowIsTranslucent, false) ||
                theme.getBoolean(R.styleable.HostProxyWindow_android_windowIsFloating, false)
        } finally {
            theme.recycle()
        }
        if (floating) loadActivity(app, info) else null
    }
    return firstFloating ?: candidates.firstNotNullOfOrNull { loadActivity(app, it) }
}

private fun loadActivity(app: Application, info: ActivityInfo) =
    runCatching { Class.forName(info.name, false, app.classLoader).asSubclass(Activity::class.java) }.getOrNull()
