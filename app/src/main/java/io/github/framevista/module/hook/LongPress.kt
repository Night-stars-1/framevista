package io.github.framevista.module.hook

import android.app.Activity
import android.content.Context
import android.util.AttributeSet
import android.util.Log
import android.view.MotionEvent
import android.view.View
import io.github.framevista.module.DOUYIN_PACKAGE
import io.github.framevista.module.HoldAction
import io.github.framevista.module.Option
import io.github.framevista.module.Selection
import io.github.framevista.module.WorkSnapshot
import io.github.nightstars1.hookbridge.intercept
import java.lang.ref.WeakReference
import java.util.WeakHashMap

internal fun installLongPress(
    loader: ClassLoader,
    host: HostLifecycle,
    actions: () -> FeedActions?,
    options: () -> Set<Option>,
    selections: () -> Map<Selection, Int>,
    tilted: () -> Boolean,
    openSettings: (Activity, WorkSnapshot?, Boolean) -> Boolean,
) {
    val gestureView = loader.loadClass("$DOUYIN_PACKAGE.feed.ui.LongPressLayout").asSubclass(View::class.java)
    val runnableField = gestureView.getField("longPressRunnable")
    check(runnableField.type == Runnable::class.java)
    val x = gestureView.getField("lastX")
    val y = gestureView.getField("lastY")
    val rawX = gestureView.getField("lastRawX")
    val enabled = gestureView.getField("longPressEnable")
    val canClick = gestureView.getField("enableLongClick")
    val discardUp = gestureView.getField("discardCurrentEvent")
    val owners = WeakHashMap<Runnable, WeakReference<View>>()
    val installed = HashSet<Class<*>>()
    val fastForward = WeakHashMap<View, FastForwardSession>()

    fun bind(view: View) {
        val task = runnableField.get(view) as? Runnable ?: return
        synchronized(owners) {
            owners[task] = WeakReference(view)
            if (task.javaClass !in installed) {
                task.javaClass.getDeclaredMethod("run").intercept longPress@{ run ->
                    if (!host.running) return@longPress run.proceed()
                    val owner = synchronized(owners) { owners[run.thisObject as? Runnable]?.get() }
                    if (owner == null || !owner.isShown || !canClick.getBoolean(owner) ||
                        owner.width == 0 || owner.height == 0
                    ) return@longPress run.proceed()
                    val activity = owner.context.feedActivity() ?: return@longPress run.proceed()
                    if (!activity.hasWindowFocus() || activity.isFinishing || activity.isDestroyed) return@longPress run.proceed()
                    val horizontal = x.getFloat(owner) / owner.width
                    val vertical = y.getFloat(owner) / owner.height
                    if (horizontal !in 0f..1f || vertical !in 0f..1f) return@longPress run.proceed()
                    val settings = options()
                    val edge = rawX.getFloat(owner) / activity.window.decorView.width.coerceAtLeast(1)
                    if (Option.EdgeFastForward in settings && (edge in 0f..0.14f || edge in 0.86f..1f)) {
                        val reset = runCatching { actions()?.holdFastForward(activity) }
                            .onFailure { Log.w(TAG, "Could not start the edge hold", it) }.getOrNull()
                        if (reset != null) {
                            val session = FastForwardSession(reset)
                            fastForward[owner] = session
                            owner.addOnAttachStateChangeListener(session)
                            owner.parent?.requestDisallowInterceptTouchEvent(true)
                            return@longPress null
                        }
                    }
                    if (!enabled.getBoolean(owner)) return@longPress run.proceed()
                    val upper = vertical <= 0.5f
                    var left = horizontal <= 0.5f
                    if (upper && Option.MotionGestures in settings && tilted()) left = !left
                    val quadrant = when {
                        upper -> if (left) Selection.UpperLeft else Selection.UpperRight
                        left -> Selection.LowerLeft
                        else -> Selection.LowerRight
                    }
                    val action = HoldAction.entries[selections()[quadrant] ?: 0]
                    val handled = when (action) {
                        HoldAction.Native -> false
                        HoldAction.Settings, HoldAction.Tools -> {
                            val work = runCatching { actions()?.snapshot(activity) }.getOrNull()
                            openSettings(activity, work, action == HoldAction.Tools)
                        }
                        HoldAction.Comments -> openFeedComments(activity)
                    }
                    if (handled) null else run.proceed()
                }
                installed.add(task.javaClass)
            }
        }
    }

    gestureView.getDeclaredMethod("onTouchEvent", MotionEvent::class.java).intercept { chain ->
        val view = chain.thisObject as? View
        val action = (chain.arg(0) as MotionEvent).actionMasked
        if (view != null && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_DOWN)) {
            if (host.running && action == MotionEvent.ACTION_DOWN) bind(view)
            fastForward.remove(view)?.let { session ->
                session.finish(view)
                if (action == MotionEvent.ACTION_UP) discardUp.setBoolean(view, true)
            }
        }
        chain.proceed()
    }

    gestureView.getDeclaredConstructor(Context::class.java, AttributeSet::class.java, Int::class.javaPrimitiveType)
        .intercept { chain ->
            val result = chain.proceed()
            if (host.running) (chain.thisObject as? View)?.let(::bind)
            result
        }

    host.onClose {
        fastForward.forEach { (view, session) -> session.finish(view) }
        fastForward.clear()
        synchronized(owners) { owners.clear() }
    }
}

private class FastForwardSession(private val reset: () -> Unit) : View.OnAttachStateChangeListener {
    private var active = true

    fun finish(view: View) {
        if (!active) return
        active = false
        view.removeOnAttachStateChangeListener(this)
        runCatching(reset).onFailure { Log.w(TAG, "Could not restore playback speed", it) }
    }

    override fun onViewAttachedToWindow(view: View) = Unit
    override fun onViewDetachedFromWindow(view: View) = finish(view)
}

