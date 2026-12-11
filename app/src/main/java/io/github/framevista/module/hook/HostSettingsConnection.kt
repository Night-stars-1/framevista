package io.github.framevista.module.hook

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.util.Log
import io.github.framevista.module.CONNECT_HOST_SETTINGS
import io.github.framevista.module.HOST_SETTINGS_PERMISSION
import io.github.framevista.module.IHostSettings
import io.github.framevista.module.MODULE_PACKAGE
import io.github.framevista.module.REQUEST_HOST_SETTINGS
import io.github.framevista.module.hostModuleUri
import io.github.framevista.module.settingsBundle
import io.github.framevista.module.writeHostSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

internal fun connectDesktopSettings(host: HostLifecycle, preferences: SharedPreferences, backend: String) {
    val app = host.application
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val endpoint = object : IHostSettings.Stub() {
        private fun verifyCaller() {
            val provider = app.packageManager.resolveContentProvider("$MODULE_PACKAGE.host", 0)
            if (provider?.packageName != MODULE_PACKAGE || Binder.getCallingUid() != provider.applicationInfo.uid) {
                throw SecurityException("Only the module app may access host settings")
            }
            check(host.running)
        }

        override fun snapshot(): Bundle {
            verifyCaller()
            return preferences.settingsBundle()
        }

        override fun update(changes: Bundle): Bundle {
            verifyCaller()
            check(preferences.edit().apply { writeHostSettings(changes) }.commit())
            return preferences.settingsBundle()
        }
    }
    fun announce() {
        scope.launch {
            if (!host.running) return@launch
            runCatching {
                val data = Bundle().apply { putBinder("settings", endpoint) }
                app.contentResolver.call(hostModuleUri, CONNECT_HOST_SETTINGS, backend, data)
            }.onFailure { Log.w(TAG, "Could not connect desktop settings", it) }
        }
    }
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == REQUEST_HOST_SETTINGS) announce()
        }
    }
    val filter = IntentFilter(REQUEST_HOST_SETTINGS)
    if (Build.VERSION.SDK_INT >= 33) {
        app.registerReceiver(receiver, filter, HOST_SETTINGS_PERMISSION, null, Context.RECEIVER_EXPORTED)
    } else {
        @Suppress("UnspecifiedRegisterReceiverFlag")
        app.registerReceiver(receiver, filter, HOST_SETTINGS_PERMISSION, null)
    }
    host.onClose {
        scope.cancel()
        app.unregisterReceiver(receiver)
    }
    announce()
}
