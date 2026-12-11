package io.github.framevista.module.hook

import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import io.github.framevista.module.DOUYIN_PACKAGE
import io.github.framevista.module.Option
import java.util.WeakHashMap

private val additionalImmersiveActivities = setOf(
    "$DOUYIN_PACKAGE.profile.ui.UserProfileActivity",
    "$DOUYIN_PACKAGE.im.sdk.messagepageactivity.MessagePageActivity",
    "$DOUYIN_PACKAGE.search.activity.SearchResultActivity",
    "$DOUYIN_PACKAGE.live.LivePlayActivity",
)

internal fun installViewingPreferences(
    host: HostLifecycle,
    initialOptions: Set<Option>,
): (Set<Option>) -> Unit {
    var options = initialOptions
    val windows = WeakHashMap<Activity, ViewingState>()

    fun apply(activity: Activity) {
        if (!host.running || activity.isFinishing || activity.isInPictureInPictureMode) return
        val window = activity.window ?: return
        val feed = activity.feedActivity() != null
        val immersive = Option.GlobalImmersive in options || (feed && Option.Immersive in options)
        windows[activity]?.applyTo(
            window,
            keepScreenOn = feed && Option.KeepScreenOn in options,
            immersive = immersive,
            extendIntoSystemBars = feed && immersive,
        )
    }

    fun stop(activity: Activity) {
        val state = windows.remove(activity) ?: return
        activity.window?.let { state.applyTo(it, keepScreenOn = false, immersive = false, extendIntoSystemBars = false) }
    }

    host.register(object : Application.ActivityLifecycleCallbacks {
        override fun onActivityStarted(activity: Activity) {
            if (activity.feedActivity() != null || activity.javaClass.name in additionalImmersiveActivities) {
                windows.putIfAbsent(activity, ViewingState())
            }
        }

        override fun onActivityResumed(activity: Activity) {
            if (Build.VERSION.SDK_INT < 29) activity.window?.decorView?.post { apply(activity) }
        }

        override fun onActivityPostResumed(activity: Activity) = apply(activity)
        override fun onActivityStopped(activity: Activity) = stop(activity)
        override fun onActivityDestroyed(activity: Activity) = stop(activity)
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    })
    host.onClose { windows.keys.toList().forEach(::stop) }
    return { updated ->
        options = updated
        windows.keys.forEach(::apply)
    }
}

private data class SystemBars(val visible: Int, val behavior: Int)

private class ViewingState {
    private var addedKeepScreenOn = false
    private var addedLayoutFlags = 0
    private var savedBars: SystemBars? = null
    private var savedCutoutMode: Int? = null

    fun applyTo(window: Window, keepScreenOn: Boolean, immersive: Boolean, extendIntoSystemBars: Boolean) {
        val keepFlag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        if (keepScreenOn) {
            if (window.attributes.flags and keepFlag == 0) {
                window.addFlags(keepFlag)
                addedKeepScreenOn = true
            }
        } else if (addedKeepScreenOn) {
            window.clearFlags(keepFlag)
            addedKeepScreenOn = false
        }

        updateLayoutFlags(window.decorView, extendIntoSystemBars)
        val attrs = window.attributes
        if (extendIntoSystemBars) {
            if (savedCutoutMode == null) savedCutoutMode = attrs.layoutInDisplayCutoutMode
            if (attrs.layoutInDisplayCutoutMode == WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT ||
                attrs.layoutInDisplayCutoutMode == WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
            ) {
                attrs.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                window.attributes = attrs
            }
        } else {
            savedCutoutMode?.let { original ->
                if (attrs.layoutInDisplayCutoutMode == WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES) {
                    attrs.layoutInDisplayCutoutMode = original
                    window.attributes = attrs
                }
            }
            savedCutoutMode = null
        }

        if (immersive) {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            val systemBars = WindowInsetsCompat.Type.systemBars()
            if (savedBars == null) {
                val insets = ViewCompat.getRootWindowInsets(window.decorView)
                var visible = 0
                for (type in listOf(
                    WindowInsetsCompat.Type.statusBars(),
                    WindowInsetsCompat.Type.navigationBars(),
                    WindowInsetsCompat.Type.captionBar(),
                )) {
                    if (insets?.isVisible(type) != false) visible = visible or type
                }
                savedBars = SystemBars(visible, controller.systemBarsBehavior)
                Log.i(TAG, "Enabled immersive viewing")
            }
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(systemBars)
        } else {
            val before = savedBars ?: return
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.systemBarsBehavior = before.behavior
            controller.show(before.visible)
            savedBars = null
            Log.i(TAG, "Restored system bars")
        }
    }

    @Suppress("DEPRECATION")
    private fun updateLayoutFlags(decor: View, extendIntoSystemBars: Boolean) {
        val current = decor.systemUiVisibility
        val updated = if (extendIntoSystemBars) {
            val layoutFlags = View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            addedLayoutFlags = addedLayoutFlags or (layoutFlags and current.inv())
            current or layoutFlags
        } else {
            (current and addedLayoutFlags.inv()).also { addedLayoutFlags = 0 }
        }
        if (updated != current) {
            decor.systemUiVisibility = updated
            ViewCompat.requestApplyInsets(decor)
        }
    }
}
