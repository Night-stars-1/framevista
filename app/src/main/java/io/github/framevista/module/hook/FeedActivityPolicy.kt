package io.github.framevista.module.hook

import android.app.Activity
import android.app.Application
import android.content.pm.ActivityInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.MotionEvent
import android.view.Window
import io.github.framevista.module.Option
import io.github.framevista.module.Selection
import io.github.framevista.module.idleMinutes
import java.lang.ref.WeakReference
import java.util.WeakHashMap

internal class FeedActivityPolicy(
    host: HostLifecycle,
    private val options: () -> Set<Option>,
    private val selections: () -> Map<Selection, Int>,
) : Application.ActivityLifecycleCallbacks, SensorEventListener {
    private val main = Handler(Looper.getMainLooper())
    private val sensors = host.application.getSystemService(SensorManager::class.java)
    private val accelerometer = sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val originalOrientation = WeakHashMap<Activity, Int>()
    private var observing = false
    private var flipSides = false
    private var active: WeakReference<Activity>? = null
    private var touchCallback: Window.Callback? = null

    private val exitFeed = Runnable {
        val activity = active?.get() ?: return@Runnable
        if (!activity.isFinishing && activity.hasWindowFocus()) {
            runCatching { activity.finishAffinity() }.onFailure { activity.moveTaskToBack(true) }
        }
    }

    init {
        host.register(this)
        host.onClose {
            active?.get()?.let(::onActivityPaused)
            originalOrientation.forEach { (activity, orientation) ->
                if (!activity.isDestroyed) activity.requestedOrientation = orientation
            }
            originalOrientation.clear()
        }
    }

    fun tilted(): Boolean = flipSides

    fun refresh() {
        val activity = active?.get()
        if (activity != null) {
            applyOrientation(activity)
            putTouchListener(activity)
            scheduleExit()
        }

        val wantSensor = activity != null && Option.MotionGestures in options() && accelerometer != null
        if (wantSensor == observing) return
        if (wantSensor) {
            observing = sensors?.registerListener(this, accelerometer, SensorManager.SENSOR_DELAY_UI) == true
        } else {
            sensors?.unregisterListener(this)
            observing = false
            flipSides = false
        }
    }

    private fun applyOrientation(activity: Activity) {
        val selection = selections()[Selection.Rotation] ?: 0
        val requested = when (selection) {
            1 -> ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
            2 -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            3 -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            else -> originalOrientation.remove(activity) ?: return
        }
        if (selection != 0) {
            originalOrientation.putIfAbsent(activity, activity.requestedOrientation)
        }
        if (activity.requestedOrientation != requested) {
            runCatching { activity.requestedOrientation = requested }.onFailure { Log.w(TAG, "Could not set feed orientation", it) }
        }
    }

    private fun scheduleExit() {
        main.removeCallbacks(exitFeed)
        val minutes = idleMinutes[selections()[Selection.Idle] ?: 0]
        if (minutes > 0 && active?.get() != null) main.postDelayed(exitFeed, minutes * 60_000L)
    }

    private fun putTouchListener(activity: Activity) {
        val timeoutEnabled = (selections()[Selection.Idle] ?: 0) != 0
        val window = activity.window
        val original = window.callback
        val wrapper = touchCallback as? TouchCallback
        if (wrapper != null && original === wrapper) {
            if (!timeoutEnabled) {
                window.callback = wrapper.original
                touchCallback = null
            }
            return
        }
        if (timeoutEnabled && original != null) {
            touchCallback = TouchCallback(original).also { window.callback = it }
        }
    }

    private inner class TouchCallback(val original: Window.Callback) : Window.Callback by original {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> main.removeCallbacks(exitFeed)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> scheduleExit()
            }
            return original.dispatchTouchEvent(event)
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.values[0] > 2f) flipSides = true
        if (event.values[0] < -1f) flipSides = false
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onActivityResumed(activity: Activity) {
        if (activity.feedActivity() == null) return
        active = WeakReference(activity)
        refresh()
    }

    override fun onActivityPaused(activity: Activity) {
        if (active?.get() !== activity) return
        val wrapper = touchCallback as? TouchCallback
        if (wrapper != null && activity.window.callback === wrapper) activity.window.callback = wrapper.original
        touchCallback = null
        active = null
        main.removeCallbacks(exitFeed)
        refresh()
    }

    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) { originalOrientation.remove(activity) }
}
