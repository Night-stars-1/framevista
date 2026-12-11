# 帧境 · FrameVista

## 简介

帧境是 Android 版抖音的增强模块，支持 LSPosed 和 Zygisk。需要 Android 9 或更高版本，以抖音 41.5.0 为适配基准。设置可从抖音内的浮窗或桌面应用打开。

## 功能

- 过滤推荐流广告、直播和图集，跳过开屏广告。
- 支持自动播放下一条、长按倍速、进度条增强和沉浸浏览，可自定义顶栏和控件透明度。
- 可自定义长按区域，切换深色评论区和调整评论面板高度。
- 下载视频和图集、导出音频、复制文案、查看发布城市。

| 设置首页 | 播放设置 | 界面设置 |
| --- | --- | --- |
| ![帧境设置首页](docs/screenshots/settings.png) | ![播放设置](docs/screenshots/playback.png) | ![界面设置](docs/screenshots/appearance.png) |

## 构建

使用 JDK 21 或更高版本和 Android SDK Platform 37.2，并设置 `JAVA_HOME` 和 `ANDROID_HOME`。

```sh
./gradlew :app:assembleRelease
```

Windows 使用 `.\gradlew.bat :app:assembleRelease`。

- APK 输出到 `app/build/outputs/apk/release/`
- Zygisk ZIP 输出到 `app/build/outputs/magisk/release/FrameVista-Zygisk.zip`

Release 签名配置默认读取 `~/.android/framevista-signing/signing.properties`，也可通过 `FRAMEVISTA_SIGNING_PROPERTIES` 指定。未配置时会生成未签名 APK。

发布 GitHub Release 后，[工作流](.github/workflows/release.yml) 会自动构建并上传签名 APK 和 Zygisk ZIP。首次发布前，在仓库的 Actions secrets 中配置以下两项。

- `FRAMEVISTA_KEYSTORE_BASE64` 为原发布密钥库（PKCS#12）的 Base64 内容。
- `FRAMEVISTA_SIGNING_CONFIG` 为原签名配置文件的内容，将其中的 `storeFile` 改为 `release.p12`。
