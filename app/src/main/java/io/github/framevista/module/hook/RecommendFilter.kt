package io.github.framevista.module.hook

import android.util.Log
import io.github.framevista.module.DOUYIN_PACKAGE
import io.github.framevista.module.Option
import io.github.nightstars1.hookbridge.intercept
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean

internal class RecommendFilter(loader: ClassLoader, private val options: () -> Set<Option>, members: ResolvedFeedTargets) {
    private val item = loader.loadClass("$DOUYIN_PACKAGE.feed.model.Aweme")
    private val isAd = item.getMethod("getIsAdAweme")
    private val isLive = item.getMethod("isLive")
    private val isAlbum = item.getMethod("isMultiImage")
    private val hardAd = installSafely("hard ad marker") {
        item.getMethod("getAwemeRawAd") to loader.loadClass("$DOUYIN_PACKAGE.feed.model.AwemeRawAd").getMethod("isHardAd")
    }
    private val nearbyAd = installSafely("nearby ad card") { item.getMethod("isAdNearbyCard") }
    private val awemeType = installSafely("feed item type") { item.getField("awemeType") }
    private val eventCard = if (FeedHookTarget.LifeCardFields in members) {
        installSafely("life service card") {
            val (event, business) = members.fields(FeedHookTarget.LifeCardFields)
            event to business
        }
    } else null
    private val photoCard = installSafely("life service photo card") {
        val image = item.getField("specialImageInfo")
        image to image.type.getField("imageType")
    }
    private val loggedFailure = AtomicBoolean(false)
    private val loggedFirstRemoval = AtomicBoolean(false)

    fun installMerge(merge: Method) {
        val feed = merge.parameterTypes[0]
        val getItems = feed.getMethod("getItemsP")
        val setItems = feed.getMethod("setItemsP", List::class.java)
        merge.intercept { chain ->
            val response = chain.arg(0)
            if (response != null) guarded {
                val filtered = filter(getItems.invoke(response) as? List<*>)
                // Even an all-ad page must go through the host's cursor and hasMore updates.
                if (filtered != null) setItems.invoke(response, filtered)
            }
            chain.proceed()
        }
    }

    fun installInsert(insert: Method, fields: List<Field>) {
        val (items, position, notify, code, reason) = fields
        val request = insert.parameterTypes[0].getConstructor(
            List::class.java, Integer.TYPE, java.lang.Boolean.TYPE, Integer.TYPE,
        )
        val result = insert.returnType.getConstructor()
        insert.intercept hook@{ chain ->
            val original = chain.arg(0) ?: return@hook chain.proceed()
            val updated = guarded {
                val filtered = filter(items.get(original) as? List<*>) ?: return@guarded null
                if (filtered.isEmpty()) {
                    // Match the host's intercepted InsertResult without notifying the adapter of a phantom row.
                    return@hook result.newInstance().also {
                        code.setInt(it, 2)
                        reason.set(it, "intercept")
                    }
                }
                request.newInstance(filtered, position.getInt(original), notify.getBoolean(original), filtered.size)
            }
            if (updated == null) chain.proceed() else chain.proceed(arrayOf(updated, chain.arg(1)))
        }
    }

    fun installReplace(replace: Method) {
        replace.intercept { chain ->
            val filtered = guarded { filter(chain.arg(0) as? List<*>) }
            // The host rejects an empty replacement before removing the original range.
            if (filtered == null) chain.proceed()
            else chain.proceed(arrayOf(filtered, chain.arg(1), chain.arg(2), chain.arg(3)))
        }
    }

    private fun filter(items: List<*>?): List<*>? {
        if (items.isNullOrEmpty()) return null
        val enabled = options()
        val ads = Option.HideAds in enabled
        val live = Option.HideLive in enabled
        val albums = Option.HideAlbums in enabled
        if (!ads && !live && !albums) return null

        var kept: ArrayList<Any?>? = null
        for ((index, entry) in items.withIndex()) {
            val hide = item.isInstance(entry) && (
                ads && (isAd.invoke(entry) == true || guarded { isPromotionCard(entry) || isHardAd(entry) } == true) ||
                    live && isLive.invoke(entry) == true ||
                    albums && isAlbum.invoke(entry) == true
            )
            if (!hide) {
                kept?.add(entry)
            } else if (kept == null) {
                kept = ArrayList(items.size - 1)
                for (i in 0 until index) kept.add(items[i])
            }
        }
        if (kept != null && loggedFirstRemoval.compareAndSet(false, true)) {
            Log.i(TAG, "Removed ${items.size - kept.size} items from the recommendation feed")
        }
        return kept
    }

    private fun isPromotionCard(entry: Any?): Boolean {
        if (nearbyAd?.invoke(entry) == true) return true
        return when (awemeType?.getInt(entry)) {
            // These are standalone mall, shop and local-life DCard rows, not video POI anchors.
            123, 130, 140 -> true
            145 -> {
                // Other event cards (e.g. friend recommendations) share this type.
                val (event, business) = eventCard ?: return false
                val card = event.get(entry) ?: return false
                when (business.get(card)) {
                    "poi", "poi_shop_card", "poi_mall_card" -> true
                    else -> false
                }
            }
            68 -> {
                val (image, type) = photoCard ?: return false
                val special = image.get(entry) ?: return false
                type.getInt(special) == 5
            }
            else -> false
        }
    }

    private fun isHardAd(entry: Any?): Boolean {
        val (getRaw, isHard) = hardAd ?: return false
        val raw = getRaw.invoke(entry) ?: return false
        return isHard.declaringClass.isInstance(raw) && isHard.invoke(raw) == true
    }

    private inline fun <T> guarded(action: () -> T): T? = try {
        action()
    } catch (error: ReflectiveOperationException) {
        if (loggedFailure.compareAndSet(false, true)) Log.w(TAG, "Could not filter recommendation feed", error)
        null
    }
}
