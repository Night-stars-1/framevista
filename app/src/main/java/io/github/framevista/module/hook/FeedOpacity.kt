package io.github.framevista.module.hook

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.TextView
import io.github.framevista.module.DOUYIN_PACKAGE
import io.github.framevista.module.OpacityTarget
import io.github.framevista.module.Option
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
    initialOptions: Set<Option>,
    isPlaybackPaused: (Activity) -> Boolean,
): (Map<OpacityTarget, Int>, Set<Option>) -> Unit {
    var levels = initialLevels
    var options = initialOptions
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
            val observer = FeedOpacityObserver(root, levels, options, reported, bottomTabId) {
                isPlaybackPaused(activity)
            }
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
    return { updated, updatedOptions ->
        reported.keys.retainAll(updated.keys)
        levels = updated
        options = updatedOptions
        observers.values.forEach { it.update(updated, updatedOptions) }
    }
}

private data class MaskedAlpha(val original: Float, val imposed: Float, var visited: Boolean = true)

private class FeedOpacityObserver(
    private val root: View,
    private var levels: Map<OpacityTarget, Int>,
    private var options: Set<Option>,
    private val reported: MutableMap<OpacityTarget, Int>,
    private val bottomTabId: Method?,
    private val isPlaybackPaused: () -> Boolean,
) : ViewTreeObserver.OnGlobalLayoutListener {
    // These are resource entry names from the 41.5.0 host, resolved against its own resources.
    @SuppressLint("DiscouragedApi")
    private fun id(name: String) = root.resources.getIdentifier(name, "id", DOUYIN_PACKAGE)

    private val publishId = id("1iu")
    private val feedPageId = id("6g2")
    private val bottomSpaceId = id("bottom_space")
    private val bottomNavigationId = id("cte")
    private val visualSearchOverlayId = id("i-q")
    private val visualSearchContainerId = id("i-o")
    private val listenButtonId = id("pz+")
    private val listenLabelId = id("p0i")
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
    private var paused = false
    private val hideControls: Boolean get() = Option.Fullscreen in options && !paused
    private val immersive: Boolean get() = Option.Immersive in options || Option.GlobalImmersive in options
    private val hideVisualSearch: Boolean get() = Option.HideVisualSearch in options &&
        visualSearchOverlayId != 0 && visualSearchContainerId != 0
    private val hideListenCollection: Boolean get() = Option.HideListenCollection in options &&
        listenButtonId != 0 && listenLabelId != 0
    private val needsTraversal: Boolean get() = levels.isNotEmpty() || hideControls || hideVisualSearch || hideListenCollection
    private val checkPlayback = object : Runnable {
        override fun run() {
            val nowPaused = isPlaybackPaused()
            if (paused != nowPaused) {
                paused = nowPaused
                onGlobalLayout()
            }
            root.postDelayed(this, 200L)
        }
    }
    private val refresh = Runnable {
        val keepHidden = mutableSetOf<View>()
        updateFeedChrome(keepHidden)
        if (needsTraversal) visit(root, keepHidden)
        restoreVisibility(keepHidden)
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
        updatePlaybackObservation()
        onGlobalLayout()
    }

    fun stop() {
        root.viewTreeObserver.removeOnGlobalLayoutListener(this)
        root.removeCallbacks(checkPlayback)
        root.removeCallbacks(refresh)
        masked.forEach { (view, state) -> if (view.alpha == state.imposed) view.alpha = state.original }
        masked.clear()
        restoreVisibility(emptySet())
    }

    fun update(levels: Map<OpacityTarget, Int>, options: Set<Option>) {
        this.levels = levels
        this.options = options
        updatePlaybackObservation()
        onGlobalLayout()
    }

    private fun updatePlaybackObservation() {
        root.removeCallbacks(checkPlayback)
        if (Option.Fullscreen in options && Option.FullscreenControlsOnPause in options) {
            checkPlayback.run()
        } else {
            paused = false
        }
    }

    override fun onGlobalLayout() {
        if (!needsTraversal && !immersive && masked.isEmpty() && hidden.isEmpty()) return
        root.removeCallbacks(refresh)
        root.postOnAnimation(refresh)
    }

    private fun updateFeedChrome(keepHidden: MutableSet<View>) {
        val page = if ((hideControls || immersive) && feedPageId != 0) root.findViewById<View>(feedPageId) else null
        if (page?.isShown != true) return
        val navigation = if (bottomNavigationId != 0) {
            root.findViewById<View>(bottomNavigationId)
        } else null
        // A pause may restore the bottom tabs in this pass. Keep the host's space for them.
        val showNavigation = !hideControls && navigation != null &&
            (navigation.isShown || hidden[navigation]?.first == View.VISIBLE)
        val spacer = if (immersive && !showNavigation && bottomSpaceId != 0) {
            page.findViewById<View>(bottomSpaceId)
        } else null
        if (hideControls && navigation != null) {
            if (navigation.visibility == View.VISIBLE) setVisibility(navigation, View.INVISIBLE)
            keepHidden.add(navigation)
        }
        if (spacer != null) {
            setVisibility(spacer, View.GONE)
            keepHidden.add(spacer)
        }
    }

    private fun setVisibility(view: View, visibility: Int) {
        if (view.visibility == visibility) return
        hidden[view] = view.visibility to visibility
        view.visibility = visibility
    }

    private fun restoreVisibility(keep: Set<View>) {
        val entries = hidden.entries.iterator()
        while (entries.hasNext()) {
            val (view, state) = entries.next()
            if (view in keep) continue
            if (view.visibility == state.second) view.visibility = state.first
            entries.remove()
        }
    }

    private fun shouldHideOverlay(view: View): Boolean = when (view.id) {
        visualSearchOverlayId -> hideVisualSearch && (view.parent as? View)?.id == visualSearchContainerId
        listenButtonId -> hideListenCollection &&
            (view.findViewById<View>(listenLabelId) as? TextView)?.text?.toString() == "听合集"
        else -> false
    }

    private fun visit(view: View, keepHidden: MutableSet<View>) {
        if (shouldHideOverlay(view)) {
            if (view.visibility == View.VISIBLE) setVisibility(view, View.INVISIBLE)
            keepHidden.add(view)
            return
        }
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
        } else if ((hideControls || OpacityTarget.Fullscreen in levels) && view.javaClass.name == CLEAN_MODE_BUTTON) {
            applyOpacity(view, OpacityTarget.Fullscreen)
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) visit(view.getChildAt(index), keepHidden)
        }
    }

    private fun applyOpacity(view: View, target: OpacityTarget) {
        val keepCaption = target == OpacityTarget.Caption && Option.FullscreenCaption in options
        val keepSidebar = (target.rightColumn || target == OpacityTarget.Record) && Option.FullscreenSidebar in options
        val level = if (hideControls && !keepCaption && !keepSidebar) 0 else levels[target] ?: return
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
