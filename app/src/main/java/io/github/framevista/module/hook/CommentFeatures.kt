package io.github.framevista.module.hook

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.doOnLayout
import io.github.framevista.module.Option
import io.github.nightstars1.hookbridge.intercept
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.WeakHashMap
import kotlin.math.roundToInt

internal fun installCommentTheme(methods: List<Method>, enabled: () -> Boolean) {
    val (read, apply) = methods
    val dark = requireNotNull(read.returnType.enumConstants).single { (it as Enum<*>).name == "MODE_DARK" }
    read.intercept { chain -> if (enabled()) dark else chain.proceed() }
    apply.intercept { chain -> if (enabled()) chain.proceed(arrayOf(dark)) else chain.proceed() }
}

internal fun installCommentPanel(method: Method, nestedField: Field, actions: () -> FeedActions?, host: HostLifecycle, options: () -> Set<Option>) {
    val placeholderMethod = nestedField.type.getMethod("getPlaceHolderView")
    val buttons = WeakHashMap<View, Unit>()
    val heights = WeakHashMap<View, Pair<Int, Int>>()
    host.onClose {
        buttons.keys.forEach { button ->
            button.setOnClickListener(null)
            (button.parent as? LinearLayout)?.removeView(button)
        }
        heights.forEach { (view, sizes) ->
            val params = view.layoutParams ?: return@forEach
            if (params.height == sizes.second) {
                params.height = sizes.first
                view.layoutParams = params
            }
        }
    }
    method.intercept panel@{ chain ->
        val result = chain.proceed()
        val enabled = options()
        if (Option.TallComments !in enabled && Option.CommentPlayback !in enabled) return@panel result
        val nested = nestedField.get(chain.thisObject) as? LinearLayout ?: return@panel result
        if (nested.orientation != LinearLayout.VERTICAL) return@panel result
        val placeholder = placeholderMethod.invoke(nested) as? View ?: return@panel result
        val index = nested.indexOfChild(placeholder)
        if (index < 0) return@panel result

        if (Option.TallComments in enabled) {
            placeholder.doOnLayout {
                val height = it.height
                if (host.running && height > 0 && !heights.containsKey(it)) {
                    val target = (height * 0.50).roundToInt()
                    if (it.layoutParams.height != target) {
                        heights[it] = it.layoutParams.height to target
                        it.layoutParams = it.layoutParams.apply { this.height = target }
                    }
                }
            }
        }

        val feed = actions()?.takeIf { it.canTogglePlayback }
        if (Option.CommentPlayback in enabled && feed != null && nested.findViewWithTag<View>(PLAYBACK_TAG) == null) {
            val activity = nested.context.feedActivity() ?: return@panel result
            val density = nested.resources.displayMetrics.density
            val button = TextView(nested.context).apply {
                tag = PLAYBACK_TAG
                text = "播放 / 暂停"
                textSize = 14f
                gravity = Gravity.CENTER
                val dark = Option.DarkComments in enabled
                setTextColor(if (dark) Color.WHITE else 0xff222222.toInt())
                background = GradientDrawable().apply {
                    setColor(if (dark) 0xff303030.toInt() else 0xffefeff1.toInt())
                    cornerRadius = 14 * density
                }
                setOnClickListener {
                    runCatching { feed.togglePlayback(activity) }.onFailure { Log.w(TAG, "Could not control feed playback", it) }
                }
            }
            buttons[button] = Unit
            nested.addView(button, index + 1, LinearLayout.LayoutParams((116 * density).roundToInt(), (48 * density).roundToInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = (6 * density).roundToInt()
            })
        }
        result
    }
}

private const val PLAYBACK_TAG = "framevista_comment_playback"
