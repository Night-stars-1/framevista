package io.github.framevista.module

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager

internal const val DOUYIN_PACKAGE = "com.ss.android.ugc.aweme"
internal const val MODULE_PACKAGE = BuildConfig.APPLICATION_ID
internal const val MODULE_NAME = "帧境"
internal const val SETTINGS_GROUP = "framevista_settings"
internal const val DEBUG_LOGGING = "debug_logging"

internal enum class Option(val key: String, val title: String, val summary: String) {
    HideAds("hide_ads", "过滤信息流广告", "过滤推荐流中的广告和本地生活团购推广卡"),
    HideLive("hide_live", "过滤直播卡片", "浏览信息流时跳过直播卡片"),
    HideAlbums("hide_albums", "过滤图集", "浏览信息流时跳过多图作品"),
    Immersive("immersive", "沉浸浏览", "隐藏首页与作品详情页的系统栏，视频区域延伸至屏幕上下边缘"),
    KeepScreenOn("keep_screen_on", "保持屏幕常亮", "在首页与作品详情页显示期间保持亮屏"),
    SkipSplashAd("skip_splash_ad", "跳过开屏广告页", "自动关闭独立的开屏广告页面"),
    AutoNext("auto_next", "自动下一条", "当前视频播完后滑到下一条"),
    DisableDoubleLike("disable_double_like", "关闭双击点赞", "保留右侧点赞按钮"),
    DisableNativeHoldSpeed("disable_native_hold_speed", "关闭原生长按加速", "长按视频时按分区设置响应，仍可单独开启两侧长按快进"),
    EdgeFastForward("edge_fast_forward", "两侧长按快进", "长按屏幕左右边缘时以 2 倍速播放，松手恢复"),
    EnhancedProgress("enhanced_progress", "进度条增强", "启用新版进度条和长按拖动"),
    Fullscreen("fullscreen", "全屏模式", "隐藏播放界面的控件，保留视频原有的显示尺寸"),
    FullscreenControlsOnPause("fullscreen_controls_on_pause", "暂停时显示控件", "全屏模式下，暂停时显示控件，继续播放时隐藏"),
    FullscreenCaption("fullscreen_caption", "全屏保留文案", "全屏时显示作品标题和作者"),
    FullscreenSidebar("fullscreen_sidebar", "全屏保留侧栏", "全屏时显示右侧操作按钮"),
    HideVisualSearch("hide_visual_search", "隐藏搜同款", "隐藏视频画面上的搜同款和识别画面浮层"),
    HideListenCollection("hide_listen_collection", "隐藏听合集", "隐藏视频右下角的「听合集」按钮，保留底部合集入口"),
    GlobalImmersive("global_immersive", "全局沉浸", "在个人主页、消息、直播和搜索页也隐藏系统栏"),
    MotionGestures("motion_gestures", "重力感应切换长按动作", "手机向一侧倾斜时交换上半屏的左右长按动作"),
    DarkComments("dark_comments", "深色评论区", "在抖音经典背景下使用深色评论样式"),
    TallComments("tall_comments", "加高评论面板", "启用抖音的长评论区样式"),
    CommentPlayback("comment_playback", "评论区播放控制", "启用打开评论区后的视频播放控件"),
    CommentImages("comment_images", "评论发图", "启用抖音客户端的评论发图开关"),
    CommentVideo("comment_video", "评论发视频", "启用抖音客户端的评论发视频开关"),
    HideCoin("hide_coin", "隐藏金币挂件", "隐藏抖音金币任务的悬浮挂件"),
    HideCampaign("hide_campaign", "隐藏活动挂件", "隐藏活动动画挂件"),
    HideLiveCount("hide_live_count", "隐藏关注页直播计数", "隐藏关注页直播入口的数量提示"),
    HighQuality("high_quality", "高画质策略", "启用抖音客户端的高画质播放策略"),
    DirectStartup("direct_startup", "开屏直达首页", "共享链接、通知和登录跳转仍由抖音处理"),
    HideUpdatePrompt("hide_update_prompt", "隐藏更新和内测提示", "关闭抖音首页的版本更新和内测邀请弹窗"),
}

internal enum class HoldAction(val title: String) {
    Native("抖音原菜单"), Settings("模块设置"), Comments("打开评论"), Tools("作品工具"),
}

internal enum class TopTab(val title: String, vararg val routes: String) {
    Hot("推荐", "homepage_hot_container", "homepage_hot"), Follow("关注", "homepage_follow"),
    Explore("探索", "homepage_hangout"), Nearby("同城", "xtab", "homepage_nearby"),
    School("校园", "homepage_school_daily"), Learn("学习", "homepage_learning"),
    Game("游戏", "homepage_pad_game"), Trending("热点", "homepage_pad_hot", "homepage_trending"),
    Live("直播", "homepage_tablive"), Cinema("放映厅", "homepage_pad_cinema"),
    Discover("发现", "homepage_pad_find"), Shop("商城", "homepage_mall", "homepage_ecom_merge");

    companion object {
        val presets = listOf(
            listOf(Hot), listOf(Follow, Hot), listOf(Explore, Hot), listOf(Nearby, Hot, Follow),
            listOf(Nearby, Follow, Hot), listOf(School, Follow, Hot), listOf(Learn, Follow, Hot),
            listOf(Game, Follow, Hot), listOf(Trending, Follow, Hot), listOf(Live, Follow, Hot),
            listOf(Explore, Follow, Hot), listOf(Nearby, School, Follow, Hot),
            listOf(Cinema, Nearby, Follow, Hot), listOf(Explore, Nearby, Follow, Hot),
            listOf(Cinema, Discover, Nearby, Follow, Hot), listOf(Shop, Discover, Nearby, Follow, Hot),
        )
    }
}

internal val scrollDurations = listOf(0, 150, 250, 350, 450, 600, 800, 1000)
internal val idleMinutes = listOf(0, 1, 3, 5, 10, 15, 30, 60)

internal enum class Selection(val key: String, val title: String, val choices: List<String>) {
    Scroll("scroll_duration", "切换视频动画时长", scrollDurations.map { if (it == 0) "抖音默认" else "$it 毫秒" }),
    Tabs("top_tab_preset", "顶部选项卡组合", listOf("抖音默认") + TopTab.presets.map { tabs -> tabs.joinToString(" · ") { it.title } }),
    UpperLeft("hold_upper_left", "左上长按", HoldAction.entries.map(HoldAction::title)),
    UpperRight("hold_upper_right", "右上长按", HoldAction.entries.map(HoldAction::title)),
    LowerLeft("hold_lower_left", "左下长按", HoldAction.entries.map(HoldAction::title)),
    LowerRight("hold_lower_right", "右下长按", HoldAction.entries.map(HoldAction::title)),
    Idle("idle_timeout", "无操作定时退出", idleMinutes.map { if (it == 0) "关闭" else "$it 分钟" }),
    Rotation("feed_rotation", "屏幕旋转", listOf("抖音默认", "跟随传感器", "固定竖屏", "固定横屏")),
}

internal enum class OpacityTarget(val key: String, val title: String, val rightColumn: Boolean = false) {
    TopTabs("alpha_top_tabs", "顶部选项卡"),
    Caption("alpha_caption", "作品文案"),
    BottomTabs("alpha_bottom_tabs", "底部导航栏"),
    Publish("alpha_publish", "底部发布按钮"),
    Record("alpha_record", "唱片和拍同款"),
    BottomLinks("alpha_bottom_links", "底部链接"),
    Fullscreen("alpha_fullscreen", "全屏按钮"),
    Avatar("alpha_avatar", "头像", true),
    Like("alpha_like", "点赞", true),
    Comment("alpha_comment", "评论", true),
    Collect("alpha_collect", "收藏", true),
    Share("alpha_share", "分享", true),
}

internal data class DouyinVersion(val name: String, val code: Long, val lastUpdatedAt: Long) {
    val label: String get() = "$name ($code)"
}

@Suppress("DEPRECATION")
internal fun Context.douyinVersion(): DouyinVersion? {
    val info = try {
        packageManager.getPackageInfo(DOUYIN_PACKAGE, 0)
    } catch (_: PackageManager.NameNotFoundException) {
        return null
    }
    return DouyinVersion(info.versionName.orEmpty(), info.longVersionCode, info.lastUpdateTime)
}

internal fun SharedPreferences.readOptions(): Set<Option> =
    Option.entries.filterTo(mutableSetOf()) { getBoolean(it.key, false) }

internal fun SharedPreferences.readOpacities(): Map<OpacityTarget, Int> =
    OpacityTarget.entries.associateWith { getInt(it.key, 100).coerceIn(0, 100) }

internal fun SharedPreferences.readSelections(): Map<Selection, Int> = Selection.entries.associateWith {
    val default = if (it == Selection.UpperLeft && getBoolean("long_press_settings", false)) {
        HoldAction.Settings.ordinal
    } else {
        0
    }
    getInt(it.key, default).takeIf { index -> index in it.choices.indices } ?: default
}
