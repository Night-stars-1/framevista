package io.github.framevista.module.hook

import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

internal class HostLifecycle(
    val application: Application,
    startedActivities: List<Activity> = emptyList(),
    resumedActivities: List<Activity> = emptyList(),
) : Application.ActivityLifecycleCallbacks {
    private val started = startedActivities.filterNot { it.isDestroyed || it.isFinishing }.toMutableSet()
    private val resumed = resumedActivities.filter { it in started }.toMutableSet()
    private val cleanup = mutableListOf<() -> Unit>()

    @Volatile
    var running = true
        private set

    init {
        application.registerActivityLifecycleCallbacks(this)
    }

    fun register(callback: Application.ActivityLifecycleCallbacks) {
        application.registerActivityLifecycleCallbacks(callback)
        onClose { application.unregisterActivityLifecycleCallbacks(callback) }
        started.forEach(callback::onActivityStarted)
        resumed.forEach { activity ->
            callback.onActivityResumed(activity)
            if (Build.VERSION.SDK_INT >= 29) callback.onActivityPostResumed(activity)
        }
    }

    fun onClose(action: () -> Unit) {
        cleanup += action
    }

    // The framework passes this state to a different module class loader in the same process.
    fun reloadState(): Array<Any> = arrayOf(application, started.toTypedArray(), resumed.toTypedArray())

    fun close() {
        if (!running) return
        running = false
        application.unregisterActivityLifecycleCallbacks(this)
        cleanup.asReversed().forEach { action ->
            runCatching(action).onFailure { Log.w(TAG, "Could not release a host callback", it) }
        }
        cleanup.clear()
        started.clear()
        resumed.clear()
    }

    override fun onActivityStarted(activity: Activity) { started += activity }
    override fun onActivityResumed(activity: Activity) { resumed += activity }
    override fun onActivityPaused(activity: Activity) { resumed -= activity }
    override fun onActivityStopped(activity: Activity) {
        started -= activity
        resumed -= activity
    }

    override fun onActivityDestroyed(activity: Activity) = onActivityStopped(activity)
    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
}

internal fun <T> onHostMainThread(action: () -> T): T {
    if (Looper.myLooper() == Looper.getMainLooper()) return action()
    val task = FutureTask(action)
    check(Handler(Looper.getMainLooper()).post(task))
    return try {
        task.get(8, TimeUnit.SECONDS)
    } finally {
        task.cancel(false)
    }
}
