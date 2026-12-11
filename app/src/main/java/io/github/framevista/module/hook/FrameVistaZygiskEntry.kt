package io.github.framevista.module.hook

import android.app.Application
import android.app.Instrumentation
import android.os.Build
import android.os.Process
import android.util.Log
import com.v7878.zygisk.ZygoteLoader
import io.github.framevista.module.DOUYIN_PACKAGE
import io.github.nightstars1.hookbridge.HookBridge
import io.github.nightstars1.hookbridge.intercept
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

object FrameVistaZygiskEntry {
    private val initialized = AtomicBoolean()
    private var dexKitPreloaded = false
    private var moduleApkPath: String? = null

    @JvmStatic
    fun premain() {
        val dir = ZygoteLoader.getModuleDir()?.takeIf(String::isNotBlank) ?: return
        moduleApkPath = File(dir, "module.apk").absolutePath
        dexKitPreloaded = preload(dir, "libdexkit.so")
        preload(dir, "libandroidx.graphics.path.so")
    }

    @JvmStatic
    fun main() {
        if (ZygoteLoader.getProcessName() != DOUYIN_PACKAGE) return
        HookBridge.installZygisk { packageName, loader ->
            if (packageName == DOUYIN_PACKAGE) {
                installSafely("Zygisk application startup") {
                    Instrumentation::class.java.getDeclaredMethod("callApplicationOnCreate", Application::class.java)
                        .intercept { chain ->
                            val app = chain.arg(0) as Application
                            if (app.packageName == DOUYIN_PACKAGE && initialized.compareAndSet(false, true)) {
                                installSafely("Zygisk initialize") {
                                    initializeHostHooks(
                                        app, loader, zygisk = true, dexKitPreloaded = dexKitPreloaded,
                                        moduleApkPath = moduleApkPath,
                                    )
                                }
                            }
                            chain.proceed()
                        }
                }
            }
        }
    }

    private fun preload(moduleDir: String, name: String): Boolean {
        val abis = if (Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS else Build.SUPPORTED_32_BIT_ABIS
        val library = abis.map { File(moduleDir, "lib/$it/$name") }.firstOrNull(File::isFile) ?: return false
        return runCatching { System.load(library.absolutePath) }
            .onFailure { Log.w(TAG, "Could not preload $name", it) }.isSuccess
    }
}
