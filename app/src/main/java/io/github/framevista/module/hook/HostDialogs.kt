package io.github.framevista.module.hook

import android.app.Activity
import android.content.ContextWrapper
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentDialog
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import io.github.framevista.module.MODULE_PACKAGE
import kotlin.math.roundToInt

internal fun showHostProgressDialog(
    activity: Activity,
    content: @Composable () -> Unit,
): ComponentDialog {
    val resources = runCatching { activity.createPackageContext(MODULE_PACKAGE, 0).resources }
        .getOrDefault(activity.resources)
    val themed = object : ContextWrapper(activity) {
        override fun getResources() = resources
        override fun getAssets() = resources.assets
    }
    val dialog = ComponentDialog(activity, android.R.style.Theme_Material_Dialog_NoActionBar)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    dialog.setCancelable(false)
    dialog.setContentView(ComposeView(themed).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent(content)
    })
    val window = requireNotNull(dialog.window)
    window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
    window.setDimAmount(0.35f)
    window.setGravity(Gravity.CENTER)
    val metrics = activity.resources.displayMetrics
    val width = activity.window.decorView.width.takeIf { it > 0 } ?: metrics.widthPixels
    val panelWidth = minOf((width * 0.92f).roundToInt(), (480 * metrics.density).roundToInt())
    window.setLayout(panelWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
    dialog.show()
    return dialog
}
