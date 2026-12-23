# Planetsc

<<<<<<< HEAD
Android 屏幕录制工具，专注**内录（系统音频）**与**免弹窗录制**两条在普通录屏应用里走不通的路线。

- 语言：Kotlin + Jetpack Compose（Material 3）
- 最低系统：Android 11（API 30），targetSdk 35，compileSdk 36
- 包名：`com.planetsc.app`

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

工程使用 Gradle + Wrapper，JDK 21：

```powershell
.\gradlew.bat :app:assembleRelease
```

产物：`app/build/outputs/apk/release/app-release.apk`

也可以在 CodeAssist 里直接构建（`app/module.toml` 为模块配置，注意 `languageLevel = "JAVA_17"` —— haze 依赖编译到 JVM 11 以上）。

## 项目结构

```text
app/src/main/kotlin/com/planetsc/app/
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

## 许可证

尚未声明（作者保留所有权利）。如需开源协议请先补充 LICENSE 文件。
=======
一款结合高版本 Android 录屏特性的手机录屏软件，由 DeepSeek 辅助开发。  
An Android screen recorder leveraging modern Android screen-capture features, built with DeepSeek AI assistance.

## 中文说明

### ✨ 特性
- **旋转屏幕像素重排**：屏幕旋转时重新排列像素，避免录制画面过小、黑边或比例异常（需开启自动录制方向）。
- **单独录制 App 声音**：支持仅录制指定 App 的内部音频（需要 Android 10 / API 29 及以上）。
- **更稳定**：相比部分老项目，整体稳定性更好。

### 📱 兼容性
- 基础录屏功能基于 Android 高版本录屏特性开发。
- “单独录制 App 声音”需要 **Android 10 (API 29)+**。
- 具体最低/目标 Android 版本尚未完全确认，欢迎测试后反馈。

### ⚠️ 已知不足
- 目前仅支持两种语言：**简体中文** 和 **English**。
- **免录屏弹窗授权**尚未经过充分检验，可能无法正常工作。
- 欢迎提交 Issue 反馈问题或建议。

---

## English

### ✨ Features
- **Pixel re-layout on rotation**: Re-arranges pixels when the screen rotates to avoid undersized recordings, black bars, or wrong aspect ratio (requires automatic orientation recording to be enabled).
- **Per-app audio capture**: Record internal audio from selected apps only (requires Android 10 / API 29 or above).
- **Improved stability**: More stable compared to some older projects.

### 📱 Compatibility
- Core recording features are based on modern Android screen-capture capabilities.
- Per-app audio capture requires **Android 10 (API 29)+**.
- The exact minimum/target Android version is not fully confirmed yet; testing feedback is welcome.

### ⚠️ Known Limitations
- Currently supports only two languages: **Simplified Chinese** and **English**.
- The **screen-recording consent-prompt bypass** is unverified and may not work as expected.
- Issues and suggestions are welcome.

---

## 🤝 Issues / 反馈

如果遇到问题或有改进建议，请提交 Issue。  
If you encounter any issues or have suggestions, please open an Issue.
>>>>>>> branch 'main' of https://github.com/j49189208-art/Planetsc.git
