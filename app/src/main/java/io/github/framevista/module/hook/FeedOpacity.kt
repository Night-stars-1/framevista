package io.github.framevista.module.hook

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import io.github.framevista.module.DOUYIN_PACKAGE
import io.github.framevista.module.OpacityTarget
import java.lang.reflect.Method
import java.util.WeakHashMap

private const val CLEAN_MODE_BUTTON = "$DOUYIN_PACKAGE.detail.ultra.ui.view.CleanModeButton"

private data class OpacityRule(val target: OpacityTarget, val viewId: String, val containerId: String)

private val opacityRules = listOf(
    OpacityRule(OpacityTarget.TopTabs, "17a", "ucl"),
    OpacityRule(OpacityTarget.Caption, "b3o", "i8+"),
    OpacityRule(OpacityTarget.BottomTabs, "cef", "cte"),
    OpacityRule(OpacityTarget.BottomTabs, "rkf", "cte"),
    OpacityRule(OpacityTarget.BottomTabs, "1ix", "cte"),
    OpacityRule(OpacityTarget.Publish, "1iu", "cte"),
    OpacityRule(OpacityTarget.Record, "swu", "5-w"),
    OpacityRule(OpacityTarget.Record, "s-w", "5-w"),
    OpacityRule(OpacityTarget.BottomLinks, "clo", "6dl"),
    OpacityRule(OpacityTarget.Avatar, "bz8", "xx+"),
    OpacityRule(OpacityTarget.Like, "gt8", "xx+"),
    OpacityRule(OpacityTarget.Comment, "e59", "xx+"),
    OpacityRule(OpacityTarget.Collect, "d_b", "xx+"),
    OpacityRule(OpacityTarget.Share, "zu6", "xx+"),
)

private data class ResolvedOpacityRule(
    val target: OpacityTarget,
    val containerId: Int,
    val excludesPublish: Boolean,
)

internal fun installOpacity(
    host: HostLifecycle,
    initialLevels: Map<OpacityTarget, Int>,
    initialFullscreen: Boolean,
): (Map<OpacityTarget, Int>, Boolean) -> Unit {
    var levels = initialLevels
    var fullscreen = initialFullscreen
    val observers = WeakHashMap<Activity, FeedOpacityObserver>()
    val reported = mutableMapOf<OpacityTarget, Int>()
    val bottomTabId = runCatching {
        host.application.classLoader.loadClass("$DOUYIN_PACKAGE.homepage.tab.ui.bottom.BottomTab")
            .getMethod("getCurrentTabId")
    }.getOrNull()
    host.register(object : Application.ActivityLifecycleCallbacks {
        override fun onActivityStarted(activity: Activity) {
            if (activity.javaClass.name != MAIN_ACTIVITY && activity.javaClass.name != DETAIL_ACTIVITY) return
            val root = activity.window?.decorView ?: return
            observers.remove(activity)?.stop()
            val observer = FeedOpacityObserver(root, levels, fullscreen, reported, bottomTabId)
            observers[activity] = observer
            observer.start()
        }

        override fun onActivityStopped(activity: Activity) { observers.remove(activity)?.stop() }
        override fun onActivityDestroyed(activity: Activity) { observers.remove(activity)?.stop() }
        override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    })
    host.onClose {
        observers.values.forEach(FeedOpacityObserver::stop)
        observers.clear()
    }
    return { updated, expanded ->
        reported.keys.retainAll(updated.keys)
        levels = updated
        fullscreen = expanded
        observers.values.forEach { it.update(updated, expanded) }
    }
}

private data class MaskedAlpha(val original: Float, val imposed: Float, var visited: Boolean = true)

private class FeedOpacityObserver(
    private val root: View,
    private var levels: Map<OpacityTarget, Int>,
    private var fullscreen: Boolean,
    private val reported: MutableMap<OpacityTarget, Int>,
    private val bottomTabId: Method?,
) : ViewTreeObserver.OnGlobalLayoutListener {
    // These are resource entry names from the 41.5.0 host, resolved against its own resources.
    @SuppressLint("DiscouragedApi")
    private fun id(name: String) = root.resources.getIdentifier(name, "id", DOUYIN_PACKAGE)

    private val publishId = id("1iu")
    private val feedPageId = id("6g2")
    private val bottomSpaceId = id("bottom_space")
    private val bottomNavigationId = id("cte")
    private val resolved = buildMap {
        opacityRules.forEach { rule ->
            val viewId = id(rule.viewId)
            val containerId = id(rule.containerId)
            if (viewId != 0 && containerId != 0) {
                put(viewId, ResolvedOpacityRule(rule.target, containerId, rule.viewId == "1ix"))
            }
        }
    }

    private val masked = WeakHashMap<View, MaskedAlpha>()
    private val hidden = WeakHashMap<View, Pair<Int, Int>>()
    private val refresh = Runnable {
        updateFullscreenChrome()
        if (levels.isNotEmpty()) visit(root)
        // Views may move out of a feed container when the host recycles them.
        val entries = masked.entries.iterator()
        while (entries.hasNext()) {
            val (view, state) = entries.next()
            if (state.visited) {
                state.visited = false
            } else {
                if (view.alpha == state.imposed) view.alpha = state.original
                entries.remove()
            }
        }
    }

    fun start() {
        root.viewTreeObserver.addOnGlobalLayoutListener(this)
        onGlobalLayout()
    }

    fun stop() {
        root.viewTreeObserver.removeOnGlobalLayoutListener(this)
        root.removeCallbacks(refresh)
        masked.forEach { (view, state) -> if (view.alpha == state.imposed) view.alpha = state.original }
        masked.clear()
        restoreFullscreenChrome(emptySet())
    }

    fun update(levels: Map<OpacityTarget, Int>, fullscreen: Boolean) {
        this.levels = levels
        this.fullscreen = fullscreen
        onGlobalLayout()
    }

    override fun onGlobalLayout() {
        if (levels.isEmpty() && masked.isEmpty() && !fullscreen && hidden.isEmpty()) return
        root.removeCallbacks(refresh)
        root.postOnAnimation(refresh)
    }

    private fun updateFullscreenChrome() {
        val page = if (fullscreen && feedPageId != 0) root.findViewById<View>(feedPageId) else null
        val spacer = if (page?.isShown == true && bottomSpaceId != 0) page.findViewById<View>(bottomSpaceId) else null
        if (spacer == null) {
            restoreFullscreenChrome(emptySet())
            return
        }
        val navigation = if (bottomNavigationId != 0) root.findViewById<View>(bottomNavigationId) else null
        hideForFullscreen(spacer, View.GONE)
        if (navigation != null) hideForFullscreen(navigation, View.INVISIBLE)
        restoreFullscreenChrome(setOfNotNull(spacer, navigation))
    }

    private fun hideForFullscreen(view: View, visibility: Int) {
        if (view.visibility == visibility) return
        hidden[view] = view.visibility to visibility
        view.visibility = visibility
    }

    private fun restoreFullscreenChrome(keep: Set<View>) {
        val iterator = hidden.entries.iterator()
        while (iterator.hasNext()) {
            val (view, state) = iterator.next()
            if (view in keep) continue
            if (view.visibility == state.second) view.visibility = state.first
            iterator.remove()
        }
    }

    private fun visit(view: View) {
        val tab = bottomTabId?.takeIf {
            bottomNavigationId != 0 && it.declaringClass.isInstance(view) && view.hasAncestor(bottomNavigationId)
        }
        if (tab != null) {
            val route = runCatching { tab.invoke(view) as? String }.getOrNull()
            if (!route.isNullOrEmpty()) {
                applyOpacity(view, if (route == "homepage_publish") OpacityTarget.Publish else OpacityTarget.BottomTabs)
                return
            }
        }
        val rule = resolved[view.id]
        if (rule != null && view.hasAncestor(rule.containerId) &&
            (!rule.excludesPublish || publishId == 0 || view.findViewById<View>(publishId) == null)
        ) {
            applyOpacity(view, rule.target)
        } else if (OpacityTarget.Fullscreen in levels && view.javaClass.name == CLEAN_MODE_BUTTON) {
            applyOpacity(view, OpacityTarget.Fullscreen)
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) visit(view.getChildAt(index))
        }
    }

    private fun applyOpacity(view: View, target: OpacityTarget) {
        val level = levels[target] ?: return
        val previous = masked[view]
        val alpha = view.alpha
        // If the host changed alpha since the last pass, respect its new value.
        val original = if (previous != null && alpha == previous.imposed) previous.original else alpha
        val imposed = minOf(original, level / 100f)
        if (alpha != imposed) view.alpha = imposed
        if (original == imposed) {
            masked.remove(view)
        } else if (previous?.original == original && previous.imposed == imposed) {
            previous.visited = true
        } else {
            masked[view] = MaskedAlpha(original, imposed)
        }
        if (view.isShown && reported.put(target, level) != level) Log.i(TAG, "Applied ${target.key} at $level%")
    }
}

private fun View.hasAncestor(id: Int): Boolean {
    var ancestor = parent as? View
    while (ancestor != null) {
        if (ancestor.id == id) return true
        ancestor = ancestor.parent as? View
    }
    return false
}
