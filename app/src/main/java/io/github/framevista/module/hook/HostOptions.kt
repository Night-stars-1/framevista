package io.github.framevista.module.hook

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import io.github.framevista.module.Option
import io.github.framevista.module.TopTab
import io.github.nightstars1.hookbridge.intercept
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.WeakHashMap

internal fun installTopTabs(routes: List<Method>, content: Method?, cachedIds: Field?, preset: () -> Int) {
    for (method in routes) {
        method.intercept tabs@{ chain ->
            val original = chain.proceed() as? List<*> ?: return@tabs null
            val selected = topTabIndices(original, preset()) ?: return@tabs original
            selected.mapTo(ArrayList(selected.size)) { original[it] }
        }
    }

    if (content == null) return
    val triple = content.returnType
    val first = triple.getMethod("getFirst")
    val second = triple.getMethod("getSecond")
    val third = triple.getMethod("getThird")
    val construct = triple.getConstructor(Any::class.java, Any::class.java, Any::class.java)
    content.intercept tabs@{ chain ->
        val original = chain.proceed() ?: return@tabs null
        val configured = preset()
        if (configured == 0) return@tabs original
        val titles = first.invoke(original) as? Array<*> ?: return@tabs original
        val ids = second.invoke(original) as? IntArray ?: return@tabs original
        val routes = third.invoke(original) as? Array<*> ?: return@tabs original
        if (titles.size != ids.size || routes.size != ids.size) return@tabs original
        val selected = topTabIndices(routes.asList(), configured) ?: return@tabs original
        val selectedIds = selected.map { ids[it] }.toIntArray()
        runCatching { cachedIds?.set(null, selectedIds) }.onFailure { Log.w(TAG, "Could not update the host tab index", it) }
        construct.newInstance(
            selected.map { titles[it].toString() }.toTypedArray(),
            selectedIds,
            selected.map { routes[it].toString() }.toTypedArray(),
        )
    }
}

private fun topTabIndices(routes: List<*>, preset: Int): List<Int>? {
    val order = TopTab.presets.getOrNull(preset - 1) ?: return null
    val indices = order.mapNotNull { tab ->
        routes.indexOfFirst { it in tab.routes }.takeIf { it >= 0 }
    }.distinct()
    return indices.takeIf { selected -> selected.any { routes[it] in TopTab.Hot.routes } }
}

internal fun installExperiments(loader: ClassLoader, options: () -> Set<Option>) {
    val manager = loader.loadClass("com.bytedance.ies.abmock.ABManager")
    val int = Int::class.javaPrimitiveType
    val bool = Boolean::class.javaPrimitiveType
    manager.getDeclaredMethod("getIntValue", bool, String::class.java, int, int).intercept { chain ->
        if (chain.arg(1) == "video_comment_publish" && Option.CommentVideo in options()) 1 else chain.proceed()
    }
    manager.getDeclaredMethod("getBooleanValue", bool, String::class.java, int, bool).intercept { chain ->
        val key = chain.arg(1)
        if (Option.EnhancedProgress in options()) {
            when (key) {
                "disable_seek_bar_long_click" -> false
                else -> chain.proceed()
            }
        } else chain.proceed()
    }
}

internal fun installProgressGesture(methods: List<Method>, enabled: () -> Boolean) {
    val (duration, x, y) = methods
    duration.intercept { chain ->
        val original = chain.proceed() as Long
        if (enabled()) original.coerceIn(200L, 300L) else original
    }
    for (method in listOf(x, y)) {
        method.intercept { chain ->
            val original = chain.proceed() as Int
            if (enabled()) maxOf(60, original) else original
        }
    }
}

internal fun installImageCommentOption(methods: List<Method>, enabled: () -> Boolean) {
    methods.forEach { method -> method.intercept { chain -> if (enabled()) true else chain.proceed() } }
}

internal fun installHighQuality(method: Method, enabled: () -> Boolean) {
    method.intercept { chain -> if (enabled()) true else chain.proceed() }
}

internal fun installLiveCount(method: Method, enabled: () -> Boolean) {
    method.intercept { chain -> if (enabled()) 0 else chain.proceed() }
}

internal fun installPendant(
    host: HostLifecycle,
    loader: ClassLoader,
    name: String,
    enabled: () -> Boolean,
): () -> Unit {
    val type = loader.loadClass(name).asSubclass(View::class.java)
    val views = WeakHashMap<View, Int>()

    fun refresh(view: View) {
        if (enabled()) {
            if (view.visibility != View.GONE) {
                views[view] = view.visibility
                view.visibility = View.GONE
            }
        } else {
            val original = views[view] ?: return
            if (view.visibility == View.GONE) view.visibility = original
        }
    }

    type.getDeclaredMethod("onAttachedToWindow").intercept { chain ->
        val result = chain.proceed()
        val view = chain.thisObject as View
        views.putIfAbsent(view, view.visibility)
        refresh(view)
        result
    }
    type.getMethod("setVisibility", Int::class.javaPrimitiveType).intercept { chain ->
        val view = chain.thisObject as? View
        val visibility = chain.arg(0) as Int
        if (view != null && type.isInstance(view) && enabled() && visibility != View.GONE) {
            views[view] = visibility
            chain.proceed(arrayOf(View.GONE))
        } else chain.proceed()
    }
    host.onClose { views.keys.toList().forEach(::refresh) }
    return { views.keys.toList().forEach(::refresh) }
}

internal fun installDirectStartup(forward: Method, enabled: () -> Boolean) {
    val splash = forward.declaringClass.asSubclass(Activity::class.java)
    val jumped = splash.getField("mJumped")
    splash.getDeclaredMethod("onCreate", Bundle::class.java).intercept { chain ->
        val result = chain.proceed()
        val activity = chain.thisObject as Activity
        val intent = activity.intent
        if (enabled() && chain.arg(0) == null && !activity.isFinishing &&
            intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER) &&
            intent.data == null && !jumped.getBoolean(activity)
        ) activity.window.decorView.post {
            if (!activity.isFinishing && !activity.isDestroyed && !jumped.getBoolean(activity)) {
                runCatching { forward.invoke(activity, null) }.onFailure { Log.w(TAG, "Could not redirect launcher startup", it) }
            }
        }
        result
    }
}

internal fun installUpdatePrompt(enabled: () -> Boolean) {
    val titles = setOf("新版本内测邀请", "发现新版本", "版本更新", "抖音版本更新")
    val dismissLabels = setOf("以后再说", "暂不更新", "暂不升级", "稍后再说")
    Dialog::class.java.getDeclaredMethod("show").intercept { chain ->
        val result = chain.proceed()
        val dialog = chain.thisObject as Dialog
        if (enabled()) dialog.window?.decorView?.let { root ->
            root.post {
                if (dialog.isShowing && enabled()) {
                    val labels = root.textViews().toList()
                    val later = labels.firstOrNull { it.text.toString() in dismissLabels }
                    if (later != null && labels.any { it.text.toString() in titles }) {
                        clickParent(later)
                    }
                }
            }
        }
        result
    }
}

private fun clickParent(label: TextView) {
    var view: View = label
    while (!view.isClickable) view = view.parent as? View ?: return
    view.performClick()
}

private fun View.textViews(): Sequence<TextView> = sequence {
    if (this@textViews is TextView) yield(this@textViews)
    if (this@textViews is ViewGroup) {
        for (index in 0 until childCount) yieldAll(getChildAt(index).textViews())
    }
}
