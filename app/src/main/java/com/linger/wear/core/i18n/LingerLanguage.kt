package com.linger.wear.core.i18n

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import androidx.annotation.StringRes
import com.linger.wear.LingerApp
import java.util.Locale

enum class LingerLanguage(val tag: String, val nativeName: String) {
    SYSTEM("system", ""),
    SIMPLIFIED_CHINESE("zh-Hans-CN", "简体中文"),
    HONG_KONG_CHINESE("zh-Hant-HK", "繁體中文（港澳）"),
    TAIWAN_CHINESE("zh-Hant-TW", "繁體中文（台灣）"),
    JAPANESE("ja", "日本語"),
    ENGLISH("en", "English"),
    GERMAN("de", "Deutsch"),
    FRENCH("fr", "Français"),
    RUSSIAN("ru", "Русский"),
    PORTUGUESE("pt", "Português"),
    SPANISH("es", "Español"),
    BENGALI("bn", "বাংলা"),
    HINDI("hi", "हिन्दी"),
    INDONESIAN("id", "Bahasa Indonesia");

    private val locale = Locale.forLanguageTag(tag)

    fun resolve(systemLocale: Locale): Locale {
        if (this != SYSTEM) return locale
        return when (systemLocale.language) {
            "zh" -> {
                val variant = when {
                    systemLocale.script == "Hans" -> SIMPLIFIED_CHINESE
                    systemLocale.country == "HK" || systemLocale.country == "MO" -> HONG_KONG_CHINESE
                    systemLocale.script == "Hant" || systemLocale.country == "TW" -> TAIWAN_CHINESE
                    else -> SIMPLIFIED_CHINESE
                }
                variant.locale
            }
            "ja", "en", "de", "fr", "ru", "pt", "es", "bn", "hi", "id", "in" -> systemLocale
            else -> ENGLISH.locale
        }
    }

    companion object {
        fun fromTag(tag: String?): LingerLanguage = entries.firstOrNull { it.tag == tag } ?: SYSTEM

        internal fun fromResolvedLocale(locale: Locale): LingerLanguage = entries.firstOrNull {
            it != SYSTEM && it.locale.language == locale.language &&
                (locale.language != "zh" || it.locale == locale)
        } ?: ENGLISH
    }
}

private fun Configuration.primaryLocale(): Locale = locales[0] ?: Locale.ENGLISH

internal fun Context.resourcesFor(configuration: Configuration, locale: Locale): Resources {
    if (configuration.locales.size() == 1 && configuration.primaryLocale() == locale) return resources
    val localized = Configuration(configuration).apply { setLocales(LocaleList(locale)) }
    return createConfigurationContext(localized).resources
}

private data class LocalizedResources(
    val baseConfiguration: Configuration,
    val locale: Locale,
    val resources: Resources,
)

@Volatile
private var cachedResources: LocalizedResources? = null

fun Context.lingerResources(): Resources {
    val app = applicationContext
    val configuration = app.resources.configuration
    val language = (app as? LingerApp)?.interfaceLanguage ?: LingerLanguage.SYSTEM
    val locale = language.resolve(configuration.primaryLocale())
    cachedResources?.let { cached ->
        if (cached.locale == locale && cached.baseConfiguration == configuration) return cached.resources
    }
    return app.resourcesFor(configuration, locale).also {
        cachedResources = LocalizedResources(Configuration(configuration), locale, it)
    }
}

fun Context.lingerString(@StringRes id: Int): String = lingerResources().getString(id)

fun Context.lingerString(@StringRes id: Int, vararg args: Any): String = lingerResources().getString(id, *args)
