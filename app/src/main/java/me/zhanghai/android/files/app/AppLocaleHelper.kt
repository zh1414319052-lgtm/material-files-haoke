/*
 * Copyright (c) 2026 Haoke Community Optimization (based on Material Files by Hai Zhang)
 * All Rights Reserved.
 */

package me.zhanghai.android.files.app

import android.app.Application
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import androidx.core.app.LocaleManagerCompat
import java.util.Locale

object AppLocaleHelper {
    private var isCallbacksRegistered = false

    fun isChineseLanguage(locale: Locale?): Boolean {
        if (locale == null) {
            return false
        }
        val language = locale.language.trim().lowercase(Locale.ROOT)
        if (language == "zh") {
            return true
        }
        val normalizedTag = locale.toLanguageTag().trim().replace('_', '-').lowercase(Locale.ROOT)
        val primarySubtag = normalizedTag.substringBefore('-')
        return primarySubtag == "zh"
    }

    fun resolveTargetLocale(
        primarySystemLocale: Locale?,
        explicitAppLocale: Locale? = null
    ): Locale {
        val candidate = explicitAppLocale ?: primarySystemLocale
        return if (isChineseLanguage(candidate)) {
            Locale.SIMPLIFIED_CHINESE
        } else {
            Locale.ENGLISH
        }
    }

    fun resolvePrimarySystemLocale(configuration: Configuration): Locale? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            configuration.locales.takeIf { !it.isEmpty }?.get(0)
        } else {
            @Suppress("DEPRECATION")
            configuration.locale
        }

    fun resolvePrimaryLocaleFromList(locales: List<Locale>): Locale =
        resolveTargetLocale(locales.firstOrNull(), null)

    fun getPrimarySystemLocale(): Locale? =
        resolvePrimarySystemLocale(Resources.getSystem().configuration)

    fun getExplicitAppLocale(context: Context): Locale? =
        try {
            val locales = LocaleManagerCompat.getApplicationLocales(context)
            if (!locales.isEmpty) locales.get(0) else null
        } catch (_: Exception) {
            null
        }

    fun resolveCurrentLocale(context: Context): Locale =
        resolveTargetLocale(getPrimarySystemLocale(), getExplicitAppLocale(context))

    fun applyLocaleToConfiguration(configuration: Configuration, locale: Locale) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            configuration.setLocales(LocaleList(locale))
        } else {
            @Suppress("DEPRECATION")
            configuration.setLocale(locale)
        }
        configuration.setLayoutDirection(locale)
    }

    fun wrapContext(base: Context): Context {
        val targetLocale = resolveCurrentLocale(base)
        Locale.setDefault(targetLocale)
        // Use a fresh empty Configuration so only locale/layoutDirection are overridden
        // and AppCompat night mode (uiMode) changes are never frozen.
        val configuration = Configuration()
        applyLocaleToConfiguration(configuration, targetLocale)
        return base.createConfigurationContext(configuration)
    }

    fun applyToApplication(application: Application) {
        val targetLocale = resolveCurrentLocale(application)
        Locale.setDefault(targetLocale)
        val resources = application.resources
        val configuration = Configuration(resources.configuration)
        applyLocaleToConfiguration(configuration, targetLocale)
        @Suppress("DEPRECATION")
        resources.updateConfiguration(configuration, resources.displayMetrics)
    }

    fun initialize(application: Application, onLocaleUpdated: () -> Unit) {
        applyToApplication(application)
        if (!isCallbacksRegistered) {
            isCallbacksRegistered = true
            application.registerComponentCallbacks(object : ComponentCallbacks {
                override fun onConfigurationChanged(newConfig: Configuration) {
                    applyToApplication(application)
                    onLocaleUpdated()
                }

                @Deprecated("Deprecated in Java")
                override fun onLowMemory() {}
            })
        }
    }
}
