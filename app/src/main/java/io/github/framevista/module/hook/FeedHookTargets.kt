package io.github.framevista.module.hook

import io.github.framevista.module.DOUYIN_PACKAGE
import org.luckypray.dexkit.wrap.DexField
import org.luckypray.dexkit.wrap.DexMethod
import java.lang.reflect.Field
import java.lang.reflect.Method

internal const val RECOMMENDATION_HANDLER = "$DOUYIN_PACKAGE.feed.presenter.msghandler.HandlerQueryTypeHandler"
internal const val FEED_ITEM_LIST = "$DOUYIN_PACKAGE.feed.model.FeedItemList"
internal const val RECOMMENDATION_MODEL = "$DOUYIN_PACKAGE.feed.presenter.RecommendFeedFetchModelV2"
internal const val VERTICAL_PAGER = "$DOUYIN_PACKAGE.common.widget.VerticalViewPager"
internal const val PLAYBACK_STATUS = "$DOUYIN_PACKAGE.shortvideo.event.VideoPlayerStatus"
internal const val FEED_PANEL_INTERFACE = "$DOUYIN_PACKAGE.feed.panel.IBaseListFragmentPanel"

internal enum class FeedHookTarget {
    RecommendationMerge, RecommendationInsert, RecommendationInsertFields, RecommendationReplace, LifeCardFields,
    PlaybackDispatch, PlaybackPanel, PageScroll,
    TopTabRoutes, TopTabContent, TopTabCachedIds,
    FeedPanelResumed, FeedDoubleTap, FeedPager, CommentVisibility, FeedPlayer, PlaybackControls,
    NativeHoldSpeed, ProgressGesture, ImageComments, CommentTheme, CommentPanel, CommentPanelLayout,
    HighQuality, FollowingLiveCount, StartupForward, WorkVideoUrls;

    val key: String get() = "feed_hook_$name"
}

internal class ResolvedFeedTargets(
    private val loader: ClassLoader,
    private val targets: Map<FeedHookTarget, String>,
) {
    operator fun contains(target: FeedHookTarget): Boolean = target in targets
    fun methods(target: FeedHookTarget): List<Method> = descriptors(target).map {
        DexMethod(it).getMethodInstance(loader).apply { isAccessible = true }
    }
    fun method(target: FeedHookTarget): Method = methods(target).single()
    fun fields(target: FeedHookTarget): List<Field> = descriptors(target).map {
        DexField(it).getFieldInstance(loader).apply { isAccessible = true }
    }
    fun field(target: FeedHookTarget): Field = fields(target).single()

    private fun descriptors(target: FeedHookTarget): List<String> = targets.getValue(target).split('|')
}

