package com.lbc.liblcat.planetsc.app.i18n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** 语言包与系统 Locale 的匹配优先级测试（纯 JVM，不依赖 Android 运行时）。 */
class LangMatchTest {

    @Test
    fun englishVariantsMatchEnglishPack() {
        assertTrue(Lang.matchScore(Locale.forLanguageTag("en-US"), "en") > 0)
        assertTrue(Lang.matchScore(Locale.forLanguageTag("en-GB"), "en") > 0)
        assertEquals(0, Lang.matchScore(Locale.forLanguageTag("en-US"), "ja"))
    }

    @Test
    fun chineseRegionSelectsCorrectScriptPack() {
        val zhCN = Locale.forLanguageTag("zh-CN")
        val zhTW = Locale.forLanguageTag("zh-TW")
        assertTrue(Lang.matchScore(zhCN, "zh-CN") > Lang.matchScore(zhCN, "zh-TW"))
        assertTrue(Lang.matchScore(zhTW, "zh-TW") > Lang.matchScore(zhTW, "zh-CN"))
        assertTrue(
            Lang.matchScore(Locale.forLanguageTag("zh-Hant-HK"), "zh-TW") >
                Lang.matchScore(Locale.forLanguageTag("zh-Hant-HK"), "zh-CN"),
        )
        assertTrue(
            Lang.matchScore(Locale.forLanguageTag("zh-Hans-SG"), "zh-CN") >
                Lang.matchScore(Locale.forLanguageTag("zh-Hans-SG"), "zh-TW"),
        )
    }

    @Test
    fun japaneseKoreanSpanishMatchByLanguage() {
        assertEquals(1, Lang.matchScore(Locale.forLanguageTag("ja-JP"), "ja"))
        assertEquals(1, Lang.matchScore(Locale.forLanguageTag("ko-KR"), "ko"))
        assertTrue(Lang.matchScore(Locale.forLanguageTag("es-MX"), "es") > 0)
        assertEquals(0, Lang.matchScore(Locale.forLanguageTag("fr-FR"), "es"))
    }

    @Test
    fun regionTieBreakPrefersSameCountry() {
        val enAU = Locale.forLanguageTag("en-AU")
        assertTrue(
            Lang.matchScore(enAU, "en-AU") > Lang.matchScore(enAU, "en-GB"),
        )
    }
}
