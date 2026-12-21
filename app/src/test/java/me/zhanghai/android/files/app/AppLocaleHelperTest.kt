/*
 * Copyright (c) 2026 Haoke Community Optimization (based on Material Files by Hai Zhang)
 * All Rights Reserved.
 */

package me.zhanghai.android.files.app

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class AppLocaleHelperTest {
    @Test
    fun primaryChineseVariantsResolveToSimplifiedChinese() {
        val chineseLocales = listOf(
            Locale.forLanguageTag("zh"),
            Locale.forLanguageTag("zh-CN"),
            Locale.forLanguageTag("zh-SG"),
            Locale.forLanguageTag("zh-TW"),
            Locale.forLanguageTag("zh-HK"),
            Locale.forLanguageTag("zh-MO"),
            Locale.forLanguageTag("zh-Hans"),
            Locale.forLanguageTag("zh-Hans-CN"),
            Locale.forLanguageTag("zh-Hant"),
            Locale.forLanguageTag("zh-Hant-TW"),
            Locale.forLanguageTag("zh-Hant-HK")
        )
        for (locale in chineseLocales) {
            assertEquals(
                "Expected Simplified Chinese for ${locale.toLanguageTag()}",
                Locale.SIMPLIFIED_CHINESE,
                AppLocaleHelper.resolveTargetLocale(locale)
            )
        }
    }

    @Test
    fun primaryNonChineseLocalesResolveToEnglishEvenWhenChineseFollows() {
        assertEquals(
            Locale.ENGLISH,
            AppLocaleHelper.resolvePrimaryLocaleFromList(
                listOf(Locale.US, Locale.SIMPLIFIED_CHINESE)
            )
        )
        assertEquals(
            Locale.ENGLISH,
            AppLocaleHelper.resolvePrimaryLocaleFromList(
                listOf(Locale.JAPAN, Locale.TRADITIONAL_CHINESE)
            )
        )
        assertEquals(
            Locale.ENGLISH,
            AppLocaleHelper.resolvePrimaryLocaleFromList(
                listOf(Locale.GERMANY, Locale.SIMPLIFIED_CHINESE)
            )
        )
        assertEquals(
            Locale.ENGLISH,
            AppLocaleHelper.resolveTargetLocale(null)
        )
    }

    @Test
    fun primaryChinesePrecedingEnglishResolvesToSimplifiedChinese() {
        assertEquals(
            Locale.SIMPLIFIED_CHINESE,
            AppLocaleHelper.resolvePrimaryLocaleFromList(
                listOf(Locale.TRADITIONAL_CHINESE, Locale.US)
            )
        )
    }
}
