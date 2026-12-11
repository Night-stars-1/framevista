package io.github.framevista.module.hook

import android.util.Log
import io.github.framevista.module.DOUYIN_PACKAGE
import io.github.framevista.module.Option
import io.github.nightstars1.hookbridge.intercept
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean

internal fun installRecommendFilter(loader: ClassLoader, mergePage: Method, options: () -> Set<Option>) {
    val item = Class.forName("$DOUYIN_PACKAGE.feed.model.Aweme", false, loader)
    val feed = mergePage.parameterTypes[0]
    val getItems = feed.getMethod("getItemsP")
    val setItems = feed.getMethod("setItemsP", List::class.java)
    check(getItems.returnType == List::class.java && setItems.returnType == Void.TYPE)

    val predicates = mapOf(
        Option.HideAds to item.getMethod("getIsAdAweme"),
        Option.HideLive to item.getMethod("isLive"),
        Option.HideAlbums to item.getMethod("isMultiImage"),
    )
    check(predicates.values.all { it.returnType == Boolean::class.javaPrimitiveType })
    val loggedFailure = AtomicBoolean(false)
    val loggedFirstPage = AtomicBoolean(false)
    val loggedFirstFilteredPage = AtomicBoolean(false)

    mergePage.intercept { chain ->
        val response = chain.arg(0)
        val enabled = options()
        val active = predicates.mapNotNull { (option, predicate) -> predicate.takeIf { option in enabled } }
        if (response != null && active.isNotEmpty()) {
            try {
                val items = getItems.invoke(response) as? List<*>
                if (!items.isNullOrEmpty()) {
                    val filtered = ArrayList<Any?>(items.size)
                    for (entry in items) {
                        val shouldHide = item.isInstance(entry) && active.any { it.invoke(entry) == true }
                        if (!shouldHide) filtered.add(entry)
                    }
                    // Preserve a fully filtered page so the host can continue pagination normally.
                    if (loggedFirstPage.compareAndSet(false, true)) Log.i(TAG, "Reached recommendation page filter")
                    val removed = items.size - filtered.size
                    if (removed > 0 && filtered.isNotEmpty()) {
                        setItems.invoke(response, filtered)
                        if (loggedFirstFilteredPage.compareAndSet(false, true)) {
                            Log.i(TAG, "Removed $removed items from a recommendation page")
                        }
                    }
                }
            } catch (error: Exception) {
                if (loggedFailure.compareAndSet(false, true)) Log.w(TAG, "Could not filter feed page", error)
            }
        }
        chain.proceed()
    }
}
