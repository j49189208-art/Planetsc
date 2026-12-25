# Planetsc

Android 屏幕录制工具，专注**内录（系统音频）**与**免弹窗录制**两条在普通录屏应用里走不通的路线。

- 语言：Kotlin + Jetpack Compose（Material 3）
- 最低系统：Android 11（API 30），targetSdk 35，compileSdk 37
- 包名：`com.lbc.liblcat.planetsc.app`
- 开源协议：[GPL-3.0](LICENSE)（衍生作品必须同样开源，不允许闭源分发）

## 截图 / Screenshots

<p align="center">
  <img src="dist/screenshots/home-zh.png" width="240" alt="首页（简体中文）">
  <img src="dist/screenshots/settings-zh.png" width="240" alt="设置（简体中文）">
</p>
<p align="center">
  <img src="dist/screenshots/home-es.png" width="170" alt="Home (Español)">
  <img src="dist/screenshots/home-ja.png" width="170" alt="ホーム（日本語）">
  <img src="dist/screenshots/settings-en.png" width="170" alt="Settings (English)">
</p>

## 下载 / Download

在 [GitHub Releases](https://github.com/j49189208-art/Planetsc/releases) 下载最新 APK。

安装前请确认包名为 `com.lbc.liblcat.planetsc.app`；安装后需要按需授予麦克风、悬浮窗和通知权限。

## 功能

### 录制

- **分辨率**：360p / 480p / 720p / 1080p / 1440p / 原生画质 / 自定义宽高
- **画面比例**：跟随屏幕 / 16:9 / 4:3 / 3:2 / 1:1 / 21:9 / 自定义（可小数）
- **帧率**：20–120，滑块 + 可直接键入
- **码率**：0（自动，按分辨率/帧率/编码公式算出推荐值并标在滑块上）/ 手动
- **编码**：自动 / H.264 / H.265
- **录制方向**：自动 / 竖屏 / 横屏

### 内录（系统音频）

三条可用路径，按本机能力自动回退：

| 路径 | 前提 |
| --- | --- |
| 特权内录 | 刷入「导出特权模块」生成的 Magisk 模块并重启，获得 `CAPTURE_AUDIO_OUTPUT` |
| root 助手 | KernelSU / Magisk / APatch，走 `REMOTE_SUBMIX`（要求 ROM 带 `r_submix` HAL） |
| 系统录屏授权 | 无需 root，但内录能否生效受被录应用策略限制 |

只录麦克风、只录内录、或两者同时录均可；内录时还可以**限定只录哪些应用的声音**（按 UID，带搜索的应用选择器）。

### 免弹窗录制

以 root 调用 `screenrecord`，跳过系统录屏授权弹窗。代价是不能选编码器与精确帧率；若本机缺少 `r_submix`，还只能录麦克风。

### 悬浮控制条

授权悬浮窗后常驻：待机时是一个录制球，录制中变成计时 + 暂停/继续 + 停止条。可拖动、松手自动贴左右边缘，拖进底部圆区可收起本次悬浮条（下次进应用或开始录制仍会自动显示）。

### 录像管理

列表带缩略图，文件名显示成 `2026-12-23 16:14:49` 这样的时间；点条目录像直接跳到系统相册/播放器。

- **删除可撤销**：删除后进入 5 秒倒计时，期间点「撤销」恢复；倒计时结束才真正落盘
- **批量处理**：进入选择模式后可全选、批量分享（`ACTION_SEND_MULTIPLE`）、批量删除（同样可撤销）

### 其他

- **多语言**：内置简体中文、English、繁體中文、日本語、한국어、Español，可跟随系统；语言包是 APK 里的 JSON，加语言不用改代码（见 [LANGUAGE_PACKS.md](LANGUAGE_PACKS.md)）
- **应用内日志**：设置页可查看/复制运行日志，便于排障
- **界面**：顶栏与底栏做高斯模糊，三个页签可左右滑动切换
- **星球主题**：首页录制键与悬浮球使用 Planet.svg 行星矢量（星环缓慢上下浮动、点击时轻晃、录制时渐变为暖黄色）；背景有 22 颗缓慢漂移的发光星点与轨道弧线，卡片为半透明磨砂玻璃
- **悬浮窗**：待机为圆形星球球；录制时平滑展开为胶囊，左侧黄色星球、下方渐显计时、右侧暂停

## 权限说明

| 权限 | 用途 |
| --- | --- |
| `RECORD_AUDIO` | 录制麦克风 |
| `QUERY_ALL_PACKAGES` | 只用于列出可选应用，做「只录哪些应用的声音」的筛选，不用于统计或上报 |
| `CAPTURE_AUDIO_OUTPUT` | 系统签名级权限，仅通过自建 Magisk 模块生效 |
| `SYSTEM_ALERT_WINDOW` | 悬浮控制条 |
| `FOREGROUND_SERVICE_*` | 录制时的前台服务（mediaProjection / microphone / dataSync） |
| `READ_MEDIA_VIDEO` / `READ_EXTERNAL_STORAGE` | 读取本应用录制的录像列表 |

## 构建

工程使用 Gradle + Wrapper（Gradle 9.3.1，AGP 9.1.0，Kotlin 2.4.0，需要 JDK 21）：

```powershell
.\gradlew.bat :app:assembleRelease
```

Linux / macOS：

```sh
./gradlew :app:assembleRelease
```

产物：`app/build/outputs/apk/release/app-release.apk`

构建前需安装 JDK 21、Android SDK Platform 37 与 Build-Tools 36+，并在
`local.properties`（或环境变量 `ANDROID_HOME`）中配置 SDK 路径。

Release 默认产物未签名。要签名构建，在 `gradle.properties` 或
`~/.gradle/gradle.properties` 中提供以下属性后重新构建即可自动启用签名：

```properties
PLANETSC_KEYSTORE=/path/to/release.jks
PLANETSC_KEYSTORE_PASSWORD=******
PLANETSC_KEY_ALIAS=release
PLANETSC_KEY_PASSWORD=******
```

## 项目结构

源码文件的包声明是 `com.lbc.liblcat.planetsc.app`，目录沿用早期路径 `com/example/aurorarec`（Kotlin 不要求目录与包名一致，未做迁移以免产生无谓改动）：

```text
app/src/main/kotlin/com/example/aurorarec/
├── MainActivity.kt          # 入口、状态、删除/分享等操作
├── capture/                 # MediaCodec 录屏、内录音频、纯音频
├── data/                    # 设置持久化
├── i18n/Lang.kt             # 轻量多语言（assets/i18n/*.json）
├── media/                   # 应用清单、相册读写
├── model/                   # RecordingConfig、VideoPlanner（尺寸/帧率/码率计算）
├── root/                    # RootShell、Shizuku、MagiskModule
├── service/                 # RecordService、OverlayControls / OverlayController
├── ui/                      # Compose 界面（MainScreen、SettingsSection、Components…）
└── util/                    # 日志缓冲
```

## English

An Android screen recorder built for internal (system) audio capture and consent-prompt-free
recording on modern Android.

- Tech: Kotlin + Jetpack Compose (Material 3), min Android 11 (API 30), targetSdk 35, compileSdk 37
- Package: `com.lbc.liblcat.planetsc.app`
- License: [GPL-3.0](LICENSE) — derivative works must stay open source

### Features

- **Recording**: resolution (360p–1440p / native / custom), aspect ratio (screen / 16:9 / 4:3 / 3:2 / 1:1 / 21:9 / custom),
  frame rate 20–120, bitrate (auto / manual), codec (auto / H.264 / H.265), orientation (auto / portrait / landscape)
- **Internal audio**: three fallback paths — privileged Magisk module (`CAPTURE_AUDIO_OUTPUT`), root helper (`REMOTE_SUBMIX`),
  or the system screen-capture consent; optional per-app audio capture by UID
- **Consent-prompt-free recording**: invokes `screenrecord` with root
- **Floating controls**: draggable record ball / timer bar with pause, resume and stop
- **Recording library**: thumbnails, undoable deletion (5 s), multi-select share and batch delete
- **6 languages**: Simplified Chinese, English, Traditional Chinese, Japanese, Korean, Spanish; add a language by dropping
  a JSON file into `assets/i18n/` (see [LANGUAGE_PACKS.md](LANGUAGE_PACKS.md))
- **In-app logs** and horizontal swipe between tabs with a blurred top/bottom bar
- **Planet theme**: home record button and floating ball use the Planet.svg glyph (the ring slowly bobs, wobbles on tap, and the whole planet fades to warm yellow while recording); background has 22 slow drifting glowing stars and orbital arcs, and cards use frosted glass
- **Floating window**: a circular planet ball while idle; smoothly expands into a capsule while recording with a yellow planet on the left, a fading-in timer below it, and pause on the right

### Compatibility / known limitations

- Internal audio and consent-prompt bypass depend on device ROM capabilities (`r_submix`, root); the bypass route is not
  fully verified.
- Minimum/target SDK are set to 30/35; test on your device and report issues.

## 🤝 Issues / 反馈

如果遇到问题或有改进建议，请提交 Issue。  
If you encounter any issues or have suggestions, please open an Issue.

---

Copyright (C) 2026 Planetsc contributors (`j49189208-art`). Licensed under GPL-3.0, see [LICENSE](LICENSE).
