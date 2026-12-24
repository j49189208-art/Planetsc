package com.lbc.liblcat.planetsc.app.i18n

import android.content.Context
import android.content.res.AssetManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import java.util.Locale

/**
 * APK 内置语言包中的一套语言。
 *
 * [name] 使用该语言自己的写法（例如「日本語」「한국어」），这样即使用户把界面
 * 切到看不懂的语言，也能在设置里认出自己的母语。
 */
data class LanguagePack(
    val id: String,
    val name: String,
    val localeTag: String,
    val strings: Map<String, String>,
)

/**
 * 轻量多语言支持：界面源码继续写中文原文，运行时从 APK 的
 * `assets/i18n/packs.json` 读取语言包名单，再逐个读取对应的 JSON 词典。
 *
 * 这样做的原因：
 * - 界面文字全部写在 Kotlin 里（Compose 与 Service 共用，很多还要带参数），
 *   改成 `res/values-xx/strings.xml` 要动上百处调用与大量 XML，代价太大；
 * - 语言包作为普通资源打进 APK，想加语言只需在 `assets/i18n/` 里放入新的
 *   JSON，并在 `packs.json` 名单里登记，不必改代码或重新编译语言列表。
 *
 * 查找规则：
 * - 当前语言包有译文就用它；
 * - 中文系语言包缺译文时保留中文原文（中文原文本身就是简体中文预设）；
 * - 其它语言包缺译文时先回退到英文包，再没有才保留中文原文；
 * - 「跟随系统」按设备 Locale 精确匹配语言/文字/地区，匹配不到的语言回退英文。
 */
object Lang {

    /** 设置里「跟随系统」的持久化值。 */
    const val SYSTEM_ID = "system"

    private const val PREFS = "aurora_settings"
    private const val KEY = "language"
    private const val ASSET_DIR = "i18n"
    private const val INDEX_FILE = "packs.json"
    private const val FALLBACK_LOCALE = "en"

    /** 当前 APK 内可用的语言包，顺序与 `packs.json` 中的名单一致。 */
    var packs by mutableStateOf<List<LanguagePack>>(emptyList())
        private set

    /** 用户在设置里选中的值：`system` 或某个语言包 id。 */
    var selectedId by mutableStateOf(SYSTEM_ID)
        private set

    /** 解析后的当前语言包；读取它会订阅 Compose 重组。 */
    var activePack by mutableStateOf<LanguagePack?>(null)
        private set

    /** 在 Activity 启动时调用一次：读取 APK 中的语言包并按保存的设置解析。 */
    fun init(context: Context) {
        val app = context.applicationContext
        val loaded = loadPacks(app.assets)
        packs = loaded
        val saved = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, SYSTEM_ID) ?: SYSTEM_ID
        selectedId = normalizeSelection(saved, loaded)
        activePack = resolveActive(app, loaded, selectedId)
    }

    /** 切换语言并持久化。传入的 id 不在当前名单里时退回「跟随系统」。 */
    fun setSelection(context: Context, id: String) {
        val app = context.applicationContext
        val loaded = packs.ifEmpty { loadPacks(app.assets).also { packs = it } }
        val normalized = normalizeSelection(id, loaded)
        selectedId = normalized
        activePack = resolveActive(app, loaded, normalized)
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, normalized)
            .apply()
    }

    /**
     * 取当前语言的文本。[zh] 是源码里的中文原文，同时用作词典 key。
     * 任何一层都查不到时原样返回中文，避免显示空白或 key。
     */
    fun s(zh: String): String {
        if (zh.isEmpty()) return zh
        val active = activePack ?: return zh
        active.strings[zh]?.let { return it }
        // 简体中文包故意可以只写差异项；中文系语言包缺项时保留中文原文，
        // 不要把中文界面反向回退成英文。
        if (isChineseLocale(active.localeTag)) return zh
        return englishPack()?.strings?.get(zh) ?: zh
    }

    /**
     * 带参数的文本。[zh] 用 `%s` / `%d` 占位，例如 `f("已保存到相册：%s", name)`。
     * 译文占位符写错时退回未格式化的模板，不让界面崩掉。
     */
    fun f(zh: String, vararg args: Any?): String {
        val tpl = s(zh)
        return runCatching { String.format(Locale.ROOT, tpl, *args) }.getOrElse { tpl }
    }

    /** 设置里「跟随系统」这一项按当前语言显示。 */
    fun systemLabel(): String = s("跟随系统")

    // ------------------------------------------------------------ 加载与解析

    private fun loadPacks(assets: AssetManager): List<LanguagePack> {
        val indexText = readAsset(assets, "$ASSET_DIR/$INDEX_FILE") ?: return emptyList()
        val entries = runCatching { JSONObject(indexText).optJSONArray("packs") }.getOrNull()
            ?: return emptyList()
        val out = ArrayList<LanguagePack>(entries.length())
        val seen = HashSet<String>()
        for (i in 0 until entries.length()) {
            val meta = entries.optJSONObject(i) ?: continue
            val declaredId = meta.optString("id").trim()
            val asset = meta.optString("asset").trim().ifEmpty {
                if (declaredId.isEmpty()) "" else "$declaredId.json"
            }
            if (asset.isEmpty()) continue
            val body = readAsset(assets, "$ASSET_DIR/$asset") ?: continue
            val pack = runCatching { parsePack(body, meta, declaredId) }.getOrNull() ?: continue
            if (pack.id == SYSTEM_ID || !seen.add(pack.id)) continue
            out += pack
        }
        return out
    }

    private fun parsePack(body: String, meta: JSONObject, declaredId: String): LanguagePack? {
        val obj = JSONObject(body)
        val id = declaredId.ifEmpty { obj.optString("id").trim() }
        if (id.isEmpty()) return null
        val name = meta.optString("name").trim().ifEmpty {
            obj.optString("name").trim().ifEmpty { id }
        }
        val locale = meta.optString("locale").trim().ifEmpty {
            obj.optString("locale").trim().ifEmpty { id }
        }.replace('_', '-')
        val stringsJson = obj.optJSONObject("strings")
        val strings = LinkedHashMap<String, String>()
        if (stringsJson != null) {
            val keys = stringsJson.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (stringsJson.isNull(key)) continue
                val value = stringsJson.optString(key)
                if (value.isNotEmpty()) strings[key] = value
            }
        }
        return LanguagePack(id = id, name = name, localeTag = locale, strings = strings)
    }

    private fun readAsset(assets: AssetManager, path: String): String? = runCatching {
        assets.open(path).bufferedReader(Charsets.UTF_8).use { it.readText() }
    }.getOrNull()

    // ------------------------------------------------------------ 语言解析

    private fun normalizeSelection(raw: String?, packs: List<LanguagePack>): String {
        val value = raw?.trim().orEmpty()
        // 兼容旧版本保存的 zh / en：旧版只有三种模式，升级后语言设置不丢。
        val migrated = when (value.lowercase(Locale.ROOT)) {
            "zh" -> "zh-CN"
            "zh-cn", "zh_cn" -> "zh-CN"
            "zh-tw", "zh_tw" -> "zh-TW"
            else -> value
        }
        if (migrated == SYSTEM_ID) return SYSTEM_ID
        return if (packs.any { it.id == migrated }) migrated else SYSTEM_ID
    }

    private fun resolveActive(
        context: Context,
        packs: List<LanguagePack>,
        selection: String,
    ): LanguagePack? {
        if (packs.isEmpty()) return null
        if (selection != SYSTEM_ID) {
            packs.firstOrNull { it.id == selection }?.let { return it }
        }
        return bestMatchFor(deviceLocale(context), packs)
            ?: packs.firstOrNull { Locale.forLanguageTag(it.localeTag).language == FALLBACK_LOCALE }
            ?: packs.firstOrNull()
    }

    private fun englishPack(): LanguagePack? = packs.firstOrNull {
        Locale.forLanguageTag(it.localeTag).language.equals(FALLBACK_LOCALE, ignoreCase = true)
    }

    private fun isChineseLocale(tag: String): Boolean =
        tag.startsWith("zh", ignoreCase = true)

    private fun deviceLocale(context: Context): Locale = runCatching {
        context.resources.configuration.locales[0]
    }.getOrElse { Locale.getDefault() }

    /**
     * 给每个语言包打匹配分：
     * - 语言相同：1 分（不同语言直接淘汰）；
     * - 文字相同（zh-Hans / zh-Hant）：+2 分；
     * - 地区相同：+1 分。
     * 分数相同取名单里靠前的语言包。
     */
    private fun bestMatchFor(locale: Locale, packs: List<LanguagePack>): LanguagePack? {
        var best: LanguagePack? = null
        var bestScore = 0
        for (pack in packs) {
            val score = matchScore(locale, pack.localeTag)
            if (score > bestScore) {
                best = pack
                bestScore = score
            }
        }
        return best
    }

    internal fun matchScore(device: Locale, packLocaleTag: String): Int {
        val packLocale = runCatching { Locale.forLanguageTag(packLocaleTag) }.getOrNull()
            ?: return 0
        if (device.language.isBlank() ||
            !device.language.equals(packLocale.language, ignoreCase = true)
        ) {
            return 0
        }
        var score = 1
        val deviceScript = scriptOf(device)
        val packScript = scriptOf(packLocale)
        if (deviceScript.isNotEmpty() && packScript.isNotEmpty()) {
            if (deviceScript.equals(packScript, ignoreCase = true)) score += 2
        }
        if (device.country.isNotEmpty() &&
            device.country.equals(packLocale.country, ignoreCase = true)
        ) {
            score += 1
        }
        return score
    }

    /** 中文按地区推断简繁，其它语言不强行推断文字，避免误配。 */
    private fun scriptOf(locale: Locale): String {
        if (locale.script.isNotEmpty()) return locale.script
        if (!locale.language.equals("zh", ignoreCase = true)) return ""
        return when (locale.country.uppercase(Locale.ROOT)) {
            "TW", "HK", "MO" -> "Hant"
            else -> "Hans"
        }
    }
}
