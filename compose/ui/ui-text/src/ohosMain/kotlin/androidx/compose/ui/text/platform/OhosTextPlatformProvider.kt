package androidx.compose.ui.text.platform

import androidx.compose.ui.text.intl.OhosPlatformLocale
import kotlin.concurrent.Volatile

/**
 * Provides a unified interface for HarmonyOS platform text-related functionality.
 */
public interface OhosTextPlatformProvider {
    fun getLanguage(): String

    fun getScript(): String

    fun getRegion(): String

    fun getLanguageTag(): String

    fun isRtl(): Boolean

    fun parseLanguageTag(languageTag: String): OhosPlatformLocale

    fun getPreferredLanguages(): List<OhosPlatformLocale>

    fun getDisplayDensity(): Float

    fun isSystemDarkTheme(): Boolean

    fun invalidatePlatformCaches()

    fun toUpperCase(string: String, languageTag: String): String

    fun toLowerCase(string: String, languageTag: String): String

    fun capitalize(string: String, languageTag: String): String

    fun decapitalize(string: String, languageTag: String): String

    fun getDateFirstDayOfWeek(localeTag: String): Int

    fun getDateWeekdayNames(localeTag: String): List<Pair<String, String>>

    fun formatDateWithPattern(utcTimeMillis: Long, pattern: String, localeTag: String): String?

    fun formatDateWithSkeleton(utcTimeMillis: Long, skeleton: String, localeTag: String): String?

    fun parseDate(dateStr: String, pattern: String, localeTag: String): Long?

    fun getDateShortDatePattern(localeTag: String): String?

    fun isDate24HourFormat(localeTag: String): Boolean
}

public object OhosTextPlatformProviderRegistry {
    @Volatile private var textPlatformProvider: OhosTextPlatformProvider? = null

    fun registerTextPlatformProvider(provider: OhosTextPlatformProvider) {
        textPlatformProvider = provider
    }

    fun getTextPlatformProvider(): OhosTextPlatformProvider? = textPlatformProvider
}
