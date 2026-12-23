package io.github.framevista.module

import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import io.github.framevista.module.hook.COMPATIBILITY_CACHE_GENERATION
import io.github.framevista.module.hook.TAG
import io.github.libxposed.service.HotReloadResult
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val ZYGISK_PACKAGE = "zygisk_package"

internal data class ConnectionState(
    val framework: String? = null,
    val useZygiskPackage: Boolean = false,
    val frameworkApi: Int = 0,
    val hostProcesses: List<String>? = null,
    val inScope: Boolean = false,
    val settingsAvailable: Boolean = false,
    val symbolCacheGeneration: Long = 0L,
    val debugLogging: Boolean = false,
    val options: Set<Option> = emptySet(),
    val opacities: Map<OpacityTarget, Int> = emptyMap(),
    val selections: Map<Selection, Int> = emptyMap(),
    val saving: Boolean = false,
    val reloading: Boolean = false,
    val error: String? = null,
)

class FrameVistaApplication : Application(), XposedServiceHelper.OnServiceListener {
    private val worker = Executors.newSingleThreadExecutor()
    private val mutableConnection = MutableStateFlow(ConnectionState())
    internal val connection = mutableConnection.asStateFlow()

    private var service: XposedService? = null
    private data class SettingsSession(
        val endpoint: IHostSettings,
        val backend: String,
        val deathRecipient: IBinder.DeathRecipient,
    )

    private var settingsSession: SettingsSession? = null
    private val desktopSettings by lazy { getSharedPreferences(SETTINGS_GROUP, MODE_PRIVATE) }

    override fun onCreate() {
        super.onCreate()
        // The desktop APK also serves Zygisk. Restore the last confirmed backend before reconnecting.
        worker.execute {
            if (desktopSettings.getBoolean(ZYGISK_PACKAGE, false)) {
                mutableConnection.value = mutableConnection.value.copy(useZygiskPackage = true)
            }
        }
        XposedServiceHelper.registerListener(this)
    }

    override fun onServiceBind(service: XposedService) {
        worker.execute {
            this.service = service
            refreshFramework()
        }
    }

    override fun onServiceDied(service: XposedService) {
        worker.execute {
            if (this.service === service) {
                this.service = null
                mutableConnection.value = mutableConnection.value.copy(reloading = false)
                refreshFramework()
            }
        }
    }

    internal fun refreshScope() {
        worker.execute {
            val session = settingsSession
            if (session == null || !refreshSettings(session)) {
                sendBroadcast(Intent(REQUEST_HOST_SETTINGS).setPackage(DOUYIN_PACKAGE))
            }
            refreshFramework()
        }
    }

    internal fun connectHostSettings(binder: IBinder, backend: String) {
        worker.execute {
            val current = settingsSession
            if (current?.endpoint?.asBinder() == binder) {
                refreshSettings(current)
                return@execute
            }
            val endpoint = IHostSettings.Stub.asInterface(binder)
            val deathRecipient = IBinder.DeathRecipient {
                worker.execute { if (settingsSession?.endpoint?.asBinder() == binder) disconnectSettings() }
            }
            runCatching {
                val snapshot = endpoint.snapshot()
                binder.linkToDeath(deathRecipient, 0)
                current?.let { it.endpoint.asBinder().unlinkToDeath(it.deathRecipient, 0) }
                settingsSession = SettingsSession(endpoint, backend, deathRecipient)
                val zygisk = backend == "Zygisk"
                if (mutableConnection.value.useZygiskPackage != zygisk) {
                    desktopSettings.edit().putBoolean(ZYGISK_PACKAGE, zygisk).apply()
                }
                mutableConnection.value = mutableConnection.value.withHostSettings(snapshot)
                    .copy(error = null, useZygiskPackage = zygisk)
                refreshFramework()
            }.onFailure { Log.w(TAG, "Cannot connect to Douyin settings", it) }
        }
    }

    private fun refreshSettings(session: SettingsSession): Boolean {
        return runCatching {
            mutableConnection.value = mutableConnection.value.withHostSettings(session.endpoint.snapshot())
        }.onFailure {
            Log.w(TAG, "Cannot read Douyin settings", it)
            disconnectSettings()
        }.isSuccess
    }

    private fun disconnectSettings() {
        settingsSession?.let { session ->
            session.endpoint.asBinder().unlinkToDeath(session.deathRecipient, 0)
        }
        settingsSession = null
        mutableConnection.value = mutableConnection.value.copy(settingsAvailable = false)
        refreshFramework()
    }

    private fun refreshFramework() {
        val before = mutableConnection.value
        val backend = settingsSession?.backend
        val activeService = service
        mutableConnection.value = when {
            backend == "Zygisk" -> before.copy(
                framework = "Zygisk · HookBridge", frameworkApi = 0, inScope = true,
                hostProcesses = listOf(DOUYIN_PACKAGE),
            )
            activeService != null -> runCatching {
                before.copy(
                    framework = listOf(activeService.frameworkName, runCatching { activeService.frameworkVersion }.getOrDefault(""))
                        .filter(String::isNotBlank).joinToString(" "),
                    frameworkApi = activeService.apiVersion,
                    hostProcesses = activeService.runningDouyinProcesses(),
                    inScope = backend == "LSPosed" || DOUYIN_PACKAGE in activeService.scope,
                )
            }.getOrElse {
                Log.w(TAG, "Cannot read framework status", it)
                before
            }
            else -> before.copy(
                framework = backend, frameworkApi = 0, inScope = backend != null,
                hostProcesses = if (backend != null) listOf(DOUYIN_PACKAGE) else null,
            )
        }
    }

    internal fun updateOption(option: Option, enabled: Boolean) = save {
        putBoolean(option.key, enabled)
    }

    internal fun updateOpacities(targets: Collection<OpacityTarget>, opacity: Int) = save {
        targets.forEach { putInt(it.key, opacity.coerceIn(0, 100)) }
    }

    internal fun updateSelection(selection: Selection, index: Int) = save {
        if (index in selection.choices.indices) putInt(selection.key, index)
    }

    internal fun rebuildSymbolCache() = save {
        putLong(COMPATIBILITY_CACHE_GENERATION, mutableConnection.value.symbolCacheGeneration + 1L)
    }

    internal fun updateDebugLogging(enabled: Boolean) = save {
        putBoolean(DEBUG_LOGGING, enabled)
    }

    internal fun hotReloadDouyin(onResult: (String) -> Unit) {
        worker.execute {
            if (mutableConnection.value.reloading) return@execute

            fun finish(message: String) {
                mutableConnection.value = mutableConnection.value.copy(reloading = false)
                mainExecutor.execute { onResult(message) }
            }

            val activeService = service
            if (activeService == null) {
                finish("请先连接 LSPosed")
                return@execute
            }
            try {
                if (activeService.apiVersion < XposedService.API_102) {
                    finish("热重载需要 libxposed API 102")
                    return@execute
                }
                val target = activeService.runningTargets.firstOrNull { it.processName == DOUYIN_PACKAGE }
                if (target == null) {
                    finish("请先打开抖音")
                    return@execute
                }
                if (target.loadedVersionCode in 1L..32L) {
                    finish("请先重启一次抖音，加载支持热重载的模块版本")
                    return@execute
                }
                mutableConnection.value = mutableConnection.value.copy(reloading = true)
                activeService.hotReloadModule(target, null) { process, result ->
                    worker.execute {
                        if (service !== activeService) return@execute
                        val reason = result.message()?.takeIf(String::isNotBlank)
                        val message = when (result.status()) {
                            HotReloadResult.Status.SUCCEEDED -> "热重载完成"
                            HotReloadResult.Status.IN_PROGRESS -> "抖音正在热重载"
                            HotReloadResult.Status.PROCESS_DIED -> "抖音进程已退出"
                            HotReloadResult.Status.UNSUPPORTED -> reason ?: "当前框架不支持此进程热重载"
                            HotReloadResult.Status.FAILED -> reason ?: "热重载失败"
                        }
                        Log.i(TAG, "Hot reload ${process.processName} PID ${process.pid}: ${result.status()}")
                        finish(message)
                        refreshScope()
                    }
                }
            } catch (error: Exception) {
                Log.w(TAG, "Could not reload Douyin", error)
                finish("未能请求热重载")
            }
        }
    }

    private fun save(edit: Bundle.() -> Unit) {
        worker.execute {
            val session = settingsSession ?: return@execute
            val before = mutableConnection.value
            mutableConnection.value = before.copy(saving = true, error = null)
            runCatching { session.endpoint.update(Bundle().apply(edit)) }.onSuccess { snapshot ->
                mutableConnection.value = before.withHostSettings(snapshot).copy(error = null)
            }.onFailure { error ->
                Log.w(TAG, "Cannot save Douyin settings", error)
                mutableConnection.value = before.copy(error = "未能保存，请打开抖音后再试")
                refreshSettings(session)
            }
        }
    }

}

private fun XposedService.runningDouyinProcesses(): List<String>? {
    return runCatching {
        if (apiVersion < XposedService.API_102) return null
        runningTargets.map { it.processName }.filter {
            it == DOUYIN_PACKAGE || it.startsWith("$DOUYIN_PACKAGE:")
        }.distinct()
    }.getOrNull()
}
