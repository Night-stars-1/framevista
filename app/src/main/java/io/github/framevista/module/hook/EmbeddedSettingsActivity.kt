package io.github.framevista.module.hook

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import io.github.framevista.module.ConnectionState
import io.github.framevista.module.DOUYIN_PACKAGE
import io.github.framevista.module.DouyinVersion
import io.github.framevista.module.R
import io.github.framevista.module.SETTINGS_GROUP
import io.github.framevista.module.SettingsContent
import io.github.framevista.module.WorkSnapshot
import io.github.framevista.module.douyinVersion
import io.github.framevista.module.settingsBundle
import io.github.framevista.module.validMediaUrl
import io.github.framevista.module.withHostSettings
import io.github.framevista.module.writeHostSettings
import io.github.nightstars1.hookbridge.activity.ModuleActivity
import java.lang.ref.WeakReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

class EmbeddedSettingsActivity : ComponentActivity(), ModuleActivity {
    private val inDouyin get() = Application.getProcessName() == DOUYIN_PACKAGE
    private var preferences: SharedPreferences? = null
    private var version by mutableStateOf<DouyinVersion?>(null)
    private var compatibilityReport by mutableStateOf<HostEntrypointReport?>(null)
    private val state = MutableStateFlow(ConnectionState())
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { settings, _ ->
        if (settings != null) state.value = state.value.withHostSettings(settings.settingsBundle())
    }

    override val moduleTheme get() = R.style.Theme_FrameVista_Floating

    override fun getClassLoader(): ClassLoader =
        if (inDouyin) delegate.getClassLoader() else super.getClassLoader()

    override fun onCreate(savedInstanceState: Bundle?) {
        if (inDouyin) delegate.onCreate(savedInstanceState)
        super.onCreate(savedInstanceState)
        if (!inDouyin) {
            finish()
            return
        }
        openActivity = WeakReference(this)
        val settings = application.getSharedPreferences(SETTINGS_GROUP, Context.MODE_PRIVATE)
        preferences = settings
        settings.registerOnSharedPreferenceChangeListener(listener)
        state.value = ConnectionState(framework = intent.getStringExtra("backend"), inScope = true)
            .withHostSettings(settings.settingsBundle())
        val work = readWork()
        val openTools = intent.getBooleanExtra("openTools", false)
        setFinishOnTouchOutside(true)
        resizePanel()
        setContent {
            val connection by state.collectAsStateWithLifecycle()
            SettingsContent(
                connection, version, work, openTools,
                compatibilityReport = compatibilityReport,
                onOption = { option, enabled -> save(Bundle().apply { putBoolean(option.key, enabled) }) },
                onSelection = { selection, index -> save(Bundle().apply { putInt(selection.key, index) }) },
                onOpacity = { targets, opacity ->
                    save(Bundle().apply { targets.forEach { putInt(it.key, opacity) } })
                },
            )
        }
        Log.i(TAG, "Opened embedded Settings Activity in Douyin PID ${android.os.Process.myPid()}")
    }

    override fun onResume() {
        super.onResume()
        if (inDouyin) {
            version = douyinVersion()
            compatibilityReport = version?.let { readHostEntrypointReport(this, it) }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        if (inDouyin) delegate.onConfigurationChanged(newConfig)
        super.onConfigurationChanged(newConfig)
        if (inDouyin) resizePanel()
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        if (inDouyin) delegate.onRestoreInstanceState(savedInstanceState)
        super.onRestoreInstanceState(savedInstanceState)
    }

    override fun onDestroy() {
        preferences?.unregisterOnSharedPreferenceChangeListener(listener)
        if (openActivity?.get() === this) openActivity = null
        super.onDestroy()
    }

    private fun resizePanel() {
        val metrics = resources.displayMetrics
        val width = minOf((metrics.widthPixels * 0.92f).roundToInt(), (480 * metrics.density).roundToInt())
        val height = minOf((metrics.heightPixels * 0.74f).roundToInt(), (580 * metrics.density).roundToInt())
        window.setGravity(Gravity.CENTER)
        window.setLayout(width, height)
    }

    private fun readWork(): WorkSnapshot? {
        val id = intent.getStringExtra("workId")?.takeIf { it.matches(Regex("[0-9]{1,24}")) } ?: return null
        return WorkSnapshot(
            id, intent.getStringExtra("caption").orEmpty().take(8000), intent.getStringExtra("city").orEmpty().take(80),
            intent.getStringArrayListExtra("video").orEmpty().filter(::validMediaUrl).take(8),
            intent.getStringArrayListExtra("images").orEmpty().filter(::validMediaUrl).take(36),
        )
    }

    private fun save(changes: Bundle) {
        val settings = preferences ?: return
        if (changes.isEmpty || state.value.saving) return
        state.value = state.value.copy(saving = true, error = null)
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching { settings.edit().apply { writeHostSettings(changes) }.commit() }
                    .onFailure { Log.w(TAG, "Could not save embedded settings", it) }.getOrDefault(false)
            }
            state.value = state.value.withHostSettings(settings.settingsBundle())
                .copy(saving = false, error = if (saved) null else "未能保存设置")
        }
    }

    companion object {
        private var openActivity: WeakReference<EmbeddedSettingsActivity>? = null

        internal fun finishOpenSettings() {
            openActivity?.get()?.finish()
        }
    }
}
