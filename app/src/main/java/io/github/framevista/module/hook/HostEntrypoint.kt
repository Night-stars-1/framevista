package io.github.framevista.module.hook

import io.github.framevista.module.OpacityTarget
import io.github.framevista.module.Option
import io.github.framevista.module.Selection

internal enum class HostEntrypoint(val title: String, vararg val settingKeys: String) {
    FeedFilter("信息流过滤", Option.HideAds.key, Option.HideLive.key, Option.HideAlbums.key),
    FeedInsert("推荐流插入过滤", Option.HideAds.key, Option.HideLive.key, Option.HideAlbums.key),
    FeedReplace("推荐流替换过滤", Option.HideAds.key, Option.HideLive.key, Option.HideAlbums.key),
    LifeCards("本地生活推荐卡过滤", Option.HideAds.key),
    CurrentWork("当前作品", Option.AutoNext.key, Option.EdgeFastForward.key, Option.CommentPlayback.key,
        Option.FullscreenControlsOnPause.key),
    AutoNext("自动下一条", Option.AutoNext.key),
    PageScroll("切换视频动画", Selection.Scroll.key),
    TopTabs("顶部选项卡", Selection.Tabs.key),
    DoubleTap("关闭双击点赞", Option.DisableDoubleLike.key),
    NativeHoldSpeed("原生长按加速", Option.DisableNativeHoldSpeed.key),
    PlaybackControls("信息流播放控制", Option.EdgeFastForward.key, Option.CommentPlayback.key,
        Option.FullscreenControlsOnPause.key),
    ProgressGesture("进度条增强", Option.EnhancedProgress.key),
    CommentImages("评论发图", Option.CommentImages.key),
    CommentTheme("深色评论区", Option.DarkComments.key),
    HighQuality("高画质策略", Option.HighQuality.key),
    FollowingLiveCount("关注页直播计数", Option.HideLiveCount.key),
    StartupForward("启动页重定向", Option.DirectStartup.key),
    BottomTabs("底部导航透明度", OpacityTarget.BottomTabs.key),
    LongPress(
        "四象限长按", Option.EdgeFastForward.key, Option.MotionGestures.key,
        Selection.UpperLeft.key, Selection.UpperRight.key, Selection.LowerLeft.key, Selection.LowerRight.key,
    ),
    CommentPanel("评论面板", Option.TallComments.key, Option.CommentPlayback.key),
    WorkTools("作品工具"),
}

internal data class HookCompatibilityIssue(val checks: List<HostEntrypointCheck>) {
    val unmatched = checks.any { !it.partial }
    val label get() = if (unmatched) "未匹配" else "部分匹配"
}

internal fun HostEntrypointReport.settingIssues(): Map<String, HookCompatibilityIssue> =
    checks.filter { it.problem != null }
        .flatMap { check -> check.entrypoint.settingKeys.map { key -> key to check } }
        .groupBy({ it.first }, { it.second })
        .mapValues { (_, relatedChecks) -> HookCompatibilityIssue(relatedChecks) }
