package io.github.framevista.module

import android.content.ContentProvider
import android.content.ContentValues
import android.content.SharedPreferences
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.ResultReceiver
import io.github.framevista.module.hook.coverageBundle
import io.github.framevista.module.hook.COMPATIBILITY_CACHE_GENERATION
import io.github.framevista.module.hook.inspectHostEntrypoints
import io.github.framevista.module.hook.saveHostCoverage
import java.io.File
import java.io.FileNotFoundException

internal val hostModuleUri = Uri.parse("content://$MODULE_PACKAGE.host")
internal val hostModuleApkUri = hostModuleUri.buildUpon().appendPath("module.apk").build()
internal const val CONNECT_HOST_SETTINGS = "connectSettings"
internal const val REQUEST_HOST_SETTINGS = "$MODULE_PACKAGE.REQUEST_HOST_SETTINGS"
internal const val HOST_SETTINGS_PERMISSION = "$MODULE_PACKAGE.permission.HOST_SETTINGS"
internal const val REPORT_HOST_COVERAGE = "report"
internal const val SCAN_HOST_ENTRYPOINTS = "scan"

class HostModuleProvider : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (callingPackage != DOUYIN_PACKAGE) throw SecurityException("Only Douyin may call this provider")
        if (uri != hostModuleApkUri || mode != "r") throw FileNotFoundException(uri.toString())
        return ParcelFileDescriptor.open(
            File(requireNotNull(context).applicationInfo.sourceDir), ParcelFileDescriptor.MODE_READ_ONLY,
        )
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        if (callingPackage != DOUYIN_PACKAGE) throw SecurityException("Only Douyin may call this provider")
        val app = requireNotNull(context).applicationContext as FrameVistaApplication
        val data = requireNotNull(extras)
        if (method == SCAN_HOST_ENTRYPOINTS) return scan(app, data)
        val ok = when (method) {
            CONNECT_HOST_SETTINGS -> {
                val backend = requireNotNull(arg).also { require(it == "LSPosed" || it == "Zygisk") }
                app.connectHostSettings(requireNotNull(data.getBinder("settings")), backend)
                true
            }
            REPORT_HOST_COVERAGE -> app.saveHostCoverage(data)
            else -> throw IllegalArgumentException("Unknown host method")
        }
        return Bundle().apply { putBoolean("ok", ok) }
    }

    @Suppress("DEPRECATION")
    @Synchronized
    private fun scan(app: FrameVistaApplication, data: Bundle): Bundle {
        val version = app.douyinVersion() ?: return Bundle().apply { putString("problem", "未找到抖音安装包") }
        val receiver = data.getParcelable<ResultReceiver>("progress")
        val report = inspectHostEntrypoints(
            app, version, data.getBoolean("force"), data.getBoolean(DEBUG_LOGGING), dexKitPreloaded = false,
        ) { update ->
            receiver?.send(update.value, Bundle().apply { putString("message", update.message) })
        }
        return report.coverageBundle(version).apply {
            report.targets.forEach { (target, descriptor) -> putString(target.key, descriptor) }
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
}

@Suppress("DEPRECATION")
internal fun SharedPreferences.Editor.writeHostSettings(changes: Bundle) {
    val options = Option.entries.associateBy(Option::key)
    val selections = Selection.entries.associateBy(Selection::key)
    val opacityTargets = OpacityTarget.entries.mapTo(mutableSetOf(), OpacityTarget::key)
    require(changes.size() in 1..(options.size + selections.size + opacityTargets.size + 2))
    for (key in changes.keySet()) {
        val value = changes.get(key)
        val selection = selections[key]
        when {
            key in options && value is Boolean -> putBoolean(key, value)
            selection != null && value is Int && value in selection.choices.indices -> putInt(key, value)
            key in opacityTargets && value is Int && value in 0..100 -> putInt(key, value)
            key == DEBUG_LOGGING && value is Boolean -> putBoolean(key, value)
            key == COMPATIBILITY_CACHE_GENERATION && value is Long && value >= 0L -> putLong(key, value)
            else -> throw IllegalArgumentException("Invalid host setting")
        }
    }
}

internal fun SharedPreferences.settingsBundle() = Bundle().apply {
    val options = readOptions()
    Option.entries.forEach { putBoolean(it.key, it in options) }
    readSelections().forEach { (selection, value) -> putInt(selection.key, value) }
    readOpacities().forEach { (target, opacity) -> putInt(target.key, opacity) }
    putBoolean(DEBUG_LOGGING, this@settingsBundle.getBoolean(DEBUG_LOGGING, false))
    putLong(COMPATIBILITY_CACHE_GENERATION, this@settingsBundle.getLong(COMPATIBILITY_CACHE_GENERATION, 0L))
}

internal fun ConnectionState.withHostSettings(settings: Bundle) = copy(
    settingsAvailable = true,
    options = Option.entries.filterTo(mutableSetOf()) { settings.getBoolean(it.key) },
    selections = Selection.entries.associateWith { settings.getInt(it.key) },
    opacities = OpacityTarget.entries.associateWith { settings.getInt(it.key, 100) },
    debugLogging = settings.getBoolean(DEBUG_LOGGING),
    symbolCacheGeneration = settings.getLong(COMPATIBILITY_CACHE_GENERATION),
)
