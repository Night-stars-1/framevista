package io.github.framevista.module.hook

import android.os.Looper
import android.util.Log
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import io.github.framevista.module.DOUYIN_PACKAGE
import io.github.nightstars1.hookbridge.intercept
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.WeakHashMap

internal fun installFullscreenVideo(
    loader: ClassLoader,
    resizeMethods: List<Method>,
    dimensions: List<Field>,
    host: HostLifecycle,
    enabled: () -> Boolean,
): () -> Unit {
    val work = loader.loadClass("$DOUYIN_PACKAGE.feed.model.Aweme")
    val getVideo = work.getMethod("getVideo")
    val imagePost = work.getMethod("isMultiImage")
    val live = work.getMethod("isLive")
    val vr = work.getField("isVr")
    val (width, height) = dimensions
    val surfaces = WeakHashMap<View, FullscreenSurface>()
    var reported = false
    resizeMethods.forEach { method ->
        method.intercept resize@{ chain ->
            val result = chain.proceed()
            if (!host.running) return@resize result
            val view = chain.arg(2) as? View ?: return@resize result
            if ((view !is SurfaceView && view !is TextureView) || view.context.feedActivity() == null ||
                Looper.myLooper() != Looper.getMainLooper()
            ) return@resize result
            val item = chain.arg(1) ?: return@resize result
            val model = getVideo.invoke(item)
            if (model == null || imagePost.invoke(item) == true || live.invoke(item) == true || vr.getBoolean(item)) {
                surfaces.remove(view)?.stop(view)
                return@resize result
            }
            val videoWidth = width.getInt(model)
            val videoHeight = height.getInt(model)
            val state = surfaces.getOrPut(view) {
                FullscreenSurface(enabled) { parentWidth, parentHeight, videoBounds ->
                    if (!reported) {
                        reported = true
                        Log.i(TAG, "Filled video viewport ${parentWidth}×$parentHeight (video $videoBounds)")
                    }
                }
            }
            state.bind(view, videoWidth, videoHeight)
            result
        }
    }
    host.onClose {
        surfaces.forEach { (view, state) -> state.stop(view) }
        surfaces.clear()
    }
    return {
        if (!enabled()) reported = false
        surfaces.entries.toList().forEach { (view, state) -> state.update(view) }
    }
}

private data class VideoTransform(val widthScale: Float, val heightScale: Float, val x: Float, val y: Float) {
    fun applyTo(view: View) {
        if (view.scaleX != widthScale) view.scaleX = widthScale
        if (view.scaleY != heightScale) view.scaleY = heightScale
        if (view.translationX != x) view.translationX = x
        if (view.translationY != y) view.translationY = y
    }
}

private class FullscreenSurface(
    private val enabled: () -> Boolean,
    private val report: (Int, Int, String) -> Unit,
) : View.OnAttachStateChangeListener {
    private var videoWidth = 0
    private var videoHeight = 0
    private var listener: ViewTreeObserver.OnGlobalLayoutListener? = null
    private var original: VideoTransform? = null
    private var applied: VideoTransform? = null

    fun bind(view: View, width: Int, height: Int) {
        videoWidth = width
        videoHeight = height
        view.removeOnAttachStateChangeListener(this)
        view.addOnAttachStateChangeListener(this)
        update(view)
    }

    fun update(view: View) {
        if (enabled() && view.isAttachedToWindow && videoWidth > 0 && videoHeight > 0) {
            if (listener == null) {
                listener = ViewTreeObserver.OnGlobalLayoutListener { fill(view) }.also {
                    view.viewTreeObserver.addOnGlobalLayoutListener(it)
                }
            }
            fill(view)
        } else {
            unobserve(view)
            restore(view)
        }
    }

    private fun fill(view: View) {
        val parent = view.parent as? ViewGroup ?: return
        val width = parent.width - parent.paddingLeft - parent.paddingRight
        val height = parent.height - parent.paddingTop - parent.paddingBottom
        if (width <= 0 || height <= 0 || view.width <= 0 || view.height <= 0) return
        val activity = view.context.feedActivity()
        if (activity == null || activity.isInPictureInPictureMode || (width > height) != (videoWidth > videoHeight)) {
            restore(view)
            return
        }
        val current = VideoTransform(view.scaleX, view.scaleY, view.translationX, view.translationY)
        val previous = applied
        val base = original
        original = if (previous == null || base == null) current else VideoTransform(
            if (current.widthScale == previous.widthScale) base.widthScale else current.widthScale,
            if (current.heightScale == previous.heightScale) base.heightScale else current.heightScale,
            if (current.x == previous.x) base.x else current.x,
            if (current.y == previous.y) base.y else current.y,
        )
        val factor = maxOf(width.toFloat() / view.width, height.toFloat() / view.height)
        val centerX = parent.paddingLeft + width / 2f
        val centerY = parent.paddingTop + height / 2f
        val resized = VideoTransform(
            factor,
            factor,
            centerX - (view.left + view.pivotX + (view.width / 2f - view.pivotX) * factor),
            centerY - (view.top + view.pivotY + (view.height / 2f - view.pivotY) * factor),
        )
        applied = resized
        resized.applyTo(view)
        report(width, height, "${view.width}×${view.height}")
    }

    private fun restore(view: View) {
        val base = original ?: return
        val imposed = applied ?: return
        if (view.scaleX == imposed.widthScale) view.scaleX = base.widthScale
        if (view.scaleY == imposed.heightScale) view.scaleY = base.heightScale
        if (view.translationX == imposed.x) view.translationX = base.x
        if (view.translationY == imposed.y) view.translationY = base.y
        original = null
        applied = null
    }

    private fun unobserve(view: View) {
        listener?.let { view.viewTreeObserver.removeOnGlobalLayoutListener(it) }
        listener = null
    }

    fun stop(view: View) {
        view.removeOnAttachStateChangeListener(this)
        onViewDetachedFromWindow(view)
    }

    override fun onViewAttachedToWindow(view: View) = update(view)

    override fun onViewDetachedFromWindow(view: View) {
        unobserve(view)
        restore(view)
    }
}
