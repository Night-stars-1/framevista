package io.github.framevista.module.hook

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Rect
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import io.github.framevista.module.DOUYIN_PACKAGE
import io.github.framevista.module.Option
import io.github.framevista.module.WorkSnapshot
import io.github.framevista.module.validMediaUrl
import io.github.nightstars1.hookbridge.intercept
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.WeakHashMap

internal fun Context.feedActivity(): Activity? {
    var context = this
    while (context is ContextWrapper && context !is Activity) {
        val base = context.baseContext ?: return null
        if (base === context) return null
        context = base
    }
    return (context as? Activity)?.takeIf { it.javaClass.name == MAIN_ACTIVITY || it.javaClass.name == DETAIL_ACTIVITY }
}

internal class FeedActions(loader: ClassLoader, private val panelResumed: Method) {
    private val panel = loader.loadClass("$DOUYIN_PACKAGE.feed.panel.BaseListFragmentPanel")
    private val getActivity = panel.getMethod("getActivityP")
    private val currentAweme = panel.getMethod("getCurrentAweme")
    private val getAid = currentAweme.returnType.getMethod("getAid")
    private val panels = WeakHashMap<Activity, WeakReference<Any>>()
    private val comments = WeakHashMap<Activity, Boolean>()
    private val pendingPages = WeakHashMap<View, Int>()
    private val progressDefaults = WeakHashMap<Any, Int>()

    private var playerFields: List<Field>? = null
    private var playerIsPaused: Method? = null
    private var controls: List<Method>? = null
    private var videoUrlFields: List<Field> = emptyList()

    val canTogglePlayback: Boolean get() = playerFields != null && controls != null

    fun setPlayer(fields: List<Field>) {
        playerFields = fields
        playerIsPaused = runCatching { fields[1].type.getMethod("isPaused") }.getOrNull()
    }
    fun setPlaybackControls(methods: List<Method>) { controls = methods }
    fun setVideoUrls(fields: List<Field>) { videoUrlFields = fields }

    fun installCurrentWork(host: HostLifecycle, options: () -> Set<Option>) {
        val videoControl = currentAweme.returnType.getField("videoControl")
        val progress = videoControl.type.getField("showProgressBar")
        host.onClose {
            progressDefaults.forEach { (control, original) ->
                if (progress.getInt(control) == 1) progress.setInt(control, original)
            }
            progressDefaults.clear()
        }
        currentAweme.intercept { chain ->
            val result = chain.proceed()
            val owner = chain.thisObject
            if (host.running && result != null && owner != null && Looper.myLooper() == Looper.getMainLooper()) {
                activeActivity(owner)?.let {
                    if (panels[it]?.get() !== owner) panels[it] = WeakReference(owner)
                    val control = videoControl.get(result)
                    if (control != null && Option.EnhancedProgress in options() && progress.getInt(control) == 0) {
                        progressDefaults.putIfAbsent(control, 0)
                        progress.setInt(control, 1)
                    } else if (control != null && Option.EnhancedProgress !in options()) {
                        progressDefaults.remove(control)?.let { original -> progress.setInt(control, original) }
                    }
                }
            }
            result
        }
    }

    fun installAutoNext(
        dispatch: Method,
        getPanel: Method,
        pagerField: Field,
        visibleField: Field,
        options: () -> Set<Option>,
    ) {
        check(getPanel.declaringClass == dispatch.declaringClass)
        val status = dispatch.parameterTypes.single()
        val getStatus = status.getMethod("getStatus")
        val eventAid = status.getMethod("getAwemeId")
        val pagerClass = pagerField.type
        val currentItem = pagerClass.getMethod("getCurrentItem")
        val adapter = pagerClass.getMethod("getAdapter")
        val adapterCount = adapter.returnType.getMethod("getCount")
        val goTo = pagerClass.getMethod("setCurrentItem", Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
        val visibleEvent = panel.declaredMethods.single { it.name == "onCommentPanelVisibleEvent" && it.parameterCount == 1 }

        visibleEvent.intercept { chain ->
            val result = chain.proceed()
            val owner = chain.thisObject
            val event = chain.arg(0)
            if (owner != null && event != null && Looper.myLooper() == Looper.getMainLooper()) {
                activeActivity(owner)?.let { comments[it] = visibleField.getInt(event) == 1 }
            }
            result
        }
        dispatch.intercept next@{ chain ->
            val result = chain.proceed()
            if (Option.AutoNext !in options()) return@next result
            val event = chain.arg(0) ?: return@next result
            val owner = chain.thisObject ?: return@next result
            if (getStatus.invoke(event) != 7) return@next result
            val aid = eventAid.invoke(event) as? String ?: return@next result
            val feed = getPanel.invoke(owner) ?: return@next result
            val pager = pagerField.get(feed) as? View ?: return@next result
            pager.post {
                val activity = activeActivity(feed) ?: return@post
                if (!activity.canAutoAdvance(pager) || comments[activity] == true || Option.AutoNext !in options()) return@post
                val playing = currentAweme.invoke(feed) ?: return@post
                if (getAid.invoke(playing) != aid) return@post
                val index = currentItem.invoke(pager) as Int
                val count = adapter.invoke(pager)?.let { adapterCount.invoke(it) as Int } ?: return@post
                val old = pendingPages[pager]
                if (old == index || index + 1 >= count) return@post
                pendingPages[pager] = index
                runCatching { goTo.invoke(pager, index + 1, true) }
                    .onSuccess {
                        Log.i(TAG, "Advanced to the next feed video")
                        pager.postDelayed({ if (pendingPages[pager] == index) pendingPages.remove(pager) }, 1000L)
                    }
                    .onFailure {
                        pendingPages.remove(pager)
                        Log.w(TAG, "Could not advance to the next feed video", it)
                    }
            }
            result
        }
    }

    private fun Activity.canAutoAdvance(pager: View): Boolean {
        if (hasWindowFocus()) return true
        // A visible multi-window feed can keep playing while another app has input focus.
        return isInMultiWindowMode && !isInPictureInPictureMode &&
            pager.windowVisibility == View.VISIBLE && pager.isShown && pager.getGlobalVisibleRect(Rect())
    }

    fun snapshot(activity: Activity): WorkSnapshot? {
        val owner = panels[activity]?.get() ?: return null
        val item = currentAweme.invoke(owner) ?: return null
        val aid = (getAid.invoke(item) as? String)?.takeIf { it.matches(Regex("[0-9]{1,24}")) } ?: return null
        val type = item.javaClass
        val caption = type.getField("desc").get(item) as? String ?: ""
        val city = type.getField("city").get(item) as? String ?: ""
        val images = (type.getField("images").get(item) as? List<*>).orEmpty().take(36).mapNotNull { entry ->
            entry ?: return@mapNotNull null
            urls(entry.javaClass.getField("urlList").get(entry)).firstOrNull()
        }
        val video = type.getMethod("getVideo").invoke(item)
        val videoUrls = if (video == null || images.isNotEmpty()) emptyList() else {
            videoUrlFields.flatMap { urls(it.get(video)) }.distinct().take(8)
        }
        return WorkSnapshot(aid, caption.take(8000), city.take(80), videoUrls, images)
    }

    fun holdFastForward(activity: Activity): (() -> Unit)? {
        val player = feedPlayer(activity) ?: return null
        val type = player.javaClass
        if (type.getMethod("isPlaying").invoke(player) != true) return null
        val previous = type.getMethod("getCurrentSpeed").invoke(player) as Float
        val getManager = type.getMethod("getPlayerManager")
        val manager = getManager.invoke(player) ?: return null
        val setSpeed = getManager.returnType.getMethod("setSpeed", Float::class.javaPrimitiveType)
        setSpeed.invoke(manager, 2f)
        Log.i(TAG, "Started edge hold at 2× speed")
        return {
            setSpeed.invoke(manager, previous.takeIf { it > 0f } ?: 1f)
            Log.i(TAG, "Restored playback speed after edge hold")
        }
    }

    fun togglePlayback(activity: Activity): Boolean {
        val (pause, resume) = controls ?: return false
        val owner = panels[activity]?.get() ?: return false
        val player = feedPlayer(activity) ?: return false
        if (player.javaClass.getMethod("isPlaying").invoke(player) == true) {
            pause.invoke(owner, true)
            Log.i(TAG, "Paused feed playback from comments")
        } else {
            val work = currentAweme.invoke(owner) ?: return false
            resume.invoke(owner, work)
            Log.i(TAG, "Resumed feed playback from comments")
        }
        return true
    }

    fun isPlaybackPaused(activity: Activity): Boolean {
        val isPaused = playerIsPaused ?: return false
        val owner = panels[activity]?.get() ?: return false
        return runCatching {
            val player = feedPlayer(activity) ?: return false
            activeActivity(owner) === activity && isPaused.invoke(player) == true
        }.getOrDefault(false)
    }

    private fun feedPlayer(activity: Activity): Any? {
        val owner = panels[activity]?.get() ?: return null
        val (proxyField, playerField) = playerFields ?: return null
        val proxy = proxyField.get(owner) ?: return null
        return if (playerField.declaringClass.isInstance(proxy)) playerField.get(proxy) else null
    }

    private fun urls(model: Any?): List<String> {
        val value = when (model) {
            null -> emptyList<Any>()
            is List<*> -> model
            else -> model.javaClass.getMethod("getUrlList").invoke(model) as? List<*> ?: emptyList<Any>()
        }
        return value.filterIsInstance<String>().filter(::validMediaUrl)
    }

    private fun activeActivity(owner: Any): Activity? {
        val activity = getActivity.invoke(owner) as? Activity ?: return null
        return activity.feedActivity()?.takeIf { !it.isFinishing && !it.isDestroyed && panelResumed.invoke(owner) == true }
    }
}

internal fun installDoubleTap(method: Method, options: () -> Set<Option>) {
    method.intercept { chain -> if (Option.DisableDoubleLike in options()) null else chain.proceed() }
}

internal fun installScrollDuration(scroll: Method, duration: () -> Int) {
    scroll.intercept { chain ->
        val view = chain.thisObject as? View
        val time = duration()
        if (time > 0 && view?.context?.feedActivity() != null) {
            chain.proceed(arrayOf(chain.arg(0), chain.arg(1), chain.arg(2), chain.arg(3), time))
        } else chain.proceed()
    }
}

@SuppressLint("DiscouragedApi")
internal fun openFeedComments(activity: Activity): Boolean {
    val id = activity.resources.getIdentifier("e59", "id", DOUYIN_PACKAGE)
    if (id == 0) return false
    var target = findVisibleView(activity.window.decorView, id)
    repeat(3) {
        val view = target ?: return false
        if (view.isShown && view.isEnabled && view.isClickable) return view.performClick()
        target = view.parent as? View
    }
    return false
}

private fun findVisibleView(root: View, id: Int): View? {
    if (!root.isShown) return null
    if (root.id == id && root.getGlobalVisibleRect(Rect())) return root
    if (root is ViewGroup) {
        for (index in 0 until root.childCount) findVisibleView(root.getChildAt(index), id)?.let { return it }
    }
    return null
}
