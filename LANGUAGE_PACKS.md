# Planetsc 语言包说明

应用不再把语言名单写死在 Kotlin 里。`Lang.init(context)` 每次启动都会从 APK 的
`assets/i18n/` 读取 `packs.json`，再逐个读取名单里的语言文件；设置页的「语言」
选项直接来自这份运行时名单，切换后由 Compose 状态立即重组生效，并写入
`aurora_settings` 的 `language` 偏好。

## 内置语言包

| id | 显示名 | locale | 状态 |
| --- | --- | --- | --- |
| `zh-CN` | 简体中文 | `zh-CN` | 预设，源语言（空词典，缺项即中文原文） |
| `en` | English | `en` | 预设，也是缺项回退语言 |
| `zh-TW` | 繁體中文 | `zh-TW` | 新增 |
| `ja` | 日本語 | `ja` | 新增 |
| `ko` | 한국어 | `ko` | 新增 |
| `es` | Español | `es` | 新增 |

`packs.json` 中的数组顺序就是设置页的显示顺序；第一行之外还会自动加上「跟随系统」。

## APK 内文件格式

```text
assets/i18n/
├── packs.json        # 名单（设置页按此加载）
├── zh-CN.json
├── en.json
├── zh-TW.json
├── ja.json
├── ko.json
└── es.json
```

`packs.json`：

```json
{
  "version": 1,
  "packs": [
    { "id": "en", "name": "English", "locale": "en", "asset": "en.json" }
  ]
}
```

语言文件（`strings` 的 key 是 Kotlin 源码里传给 `Lang.s` / `Lang.f` 的中文原文）：

```json
{
  "id": "en",
  "name": "English",
  "locale": "en",
  "strings": {
    "语言": "Language",
    "已保存到相册：%s": "Saved to gallery: %s"
  }
}
```

## 不改代码添加语言包

1. 在 `app/src/main/assets/i18n/`（构建前）或 APK 解包后的同路径（构建后）放入新语言文件。
2. 在 `packs.json` 的 `packs` 数组登记 `id`、`name`（建议用该语言自己的写法）、`locale`、`asset`。
3. 按源码里实际出现的 key 填 `strings`。`%s` / `%d` 占位符要保留；未填的 key 非中文语言包先回退英文，再回退中文原文。
4. 若直接改 APK，需要重新对齐并签名。界面代码不需要改，设置页会自动出现新选项。

## 从源码维护翻译

- 翻译母本：`tools/i18n/translations_data.py`
- 生成并校验（会同时更新 `assets/i18n/*.json` 与 `tools/i18n/translations.json`）：

```powershell
python tools/i18n/build_language_packs.py
python tools/i18n/build_language_packs.py --check
```

校验内容：源码里所有 `Lang.s` / `Lang.f` 的 key 与母本一一对应、每种语言无空译文、
`%s` / `%d` 占位符序列一致。

## 构建

工程已补全 Gradle 构建脚本（`settings.gradle.kts`、`build.gradle.kts`、`app/build.gradle.kts`
与 Wrapper），使用 JDK 21（`gradle.properties` 指向本机 Android Studio 的 JBR）：

```powershell
.\gradlew.bat :app:assembleRelease
.\gradlew.bat :app:testDebugUnitTest --tests "com.lbc.liblcat.planetsc.app.i18n.LangMatchTest"
```

Release 输出在 `app/build/outputs/apk/release/app-release.apk`。

## 回退与匹配规则

- 手动选择：完全按所选语言包显示。
- 跟随系统：按设备 Locale 的语言、文字（`zh-Hans` / `zh-Hant`）、地区打分匹配；
  例如 `zh-Hant-HK` 优先匹配 `zh-TW`，`zh-Hans-SG` 优先匹配 `zh-CN`。
- 系统语言没有对应包时回退英文包；英文包也缺项时保留中文原文。
- 旧版本保存的 `zh` / `en` 会自动迁移到 `zh-CN` / `en`，设置不丢。
- 名单或某个语言文件损坏时会跳过该文件，设置页仍可用其余语言包。

## 文案精简

常见操作说明、能力详情、空状态和通知提示已压缩为短句，默认用户理解基本操作；
技术诊断信息只保留排障所需内容。
