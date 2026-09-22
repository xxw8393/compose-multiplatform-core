package androidx.compose.ui.text.platform

import androidx.compose.ui.text.intl.OhosPlatformLocale
import kotlin.concurrent.Volatile

/**
 * Provides a unified interface for HarmonyOS platform text-related functionality
 * Includes Locale functionality and string localization processing
 * Used to decouple the ui-text module from the ui module through dependency injection
 */
public interface OhosTextPlatformProvider {
    // ========== Locale-related methods ==========

    /**
     * Gets the language code (ISO 639)
     */
    fun getLanguage(): String

    /**
     * Gets the script code (ISO 15924)
     */
    fun getScript(): String

    /**
     * Gets the region code (ISO 3166)
     */
    fun getRegion(): String

    /**
     * Gets the language tag (BCP-47 format)
     */
    fun getLanguageTag(): String

    /**
     * Determines if it is an RTL (right-to-left) language
     */
    fun isRtl(): Boolean

    /**
     * Parses the language tag
     */
    fun parseLanguageTag(languageTag: String): OhosPlatformLocale

    /**
     * Gets the preferred languages list
     */
    fun getPreferredLanguages(): List<OhosPlatformLocale>

    // ========== Display / theme (for Compose resources and system environment) ==========

    /**
     * Compose logical density (e.g. [vp2px](1) on OHOS), not Android dpi bucket.
     */
    fun getDisplayDensity(): Float

    /**
     * Whether the system is in dark theme.
     * When color mode is not set on the host, returns `false` (light).
     */
    fun isSystemDarkTheme(): Boolean

    /**
     * Application-preferred language tag (BCP-47), or empty when following system locale.
     */
    fun getApplicationLanguageTag(): String

    /**
     * Sets application-preferred language. Empty string clears the override.
     */
    fun setApplicationLanguageTag(languageTag: String)

    /**
     * Clears cached locale / density / theme values. Call on configuration update.
     */
    fun invalidatePlatformCaches()

    // ========== String processing related methods ==========

    /**
     * Converts the string to uppercase
     */
    fun toUpperCase(string: String, languageTag: String): String

    /**
     * Converts the string to lowercase
     */
    fun toLowerCase(string: String, languageTag: String): String

    /**
     * Capitalizes the first letter of the string
     */
    fun capitalize(string: String, languageTag: String): String

    /**
     * Decapitalizes the first letter of the string
     */
    fun decapitalize(string: String, languageTag: String): String

    // ========== Date/calendar (aligned with iOS PlatformDateFormat) ==========

    /**
     * First day of week: 1=Monday .. 7=Sunday.
     */
    fun getDateFirstDayOfWeek(localeTag: String): Int

    /**
     * Weekday names Monday..Sunday as (full, short) pairs.
     */
    fun getDateWeekdayNames(localeTag: String): List<Pair<String, String>>

    /**
     * Format UTC time in milliseconds with pattern string.
     */
    fun formatDateWithPattern(utcTimeMillis: Long, pattern: String, localeTag: String): String?

    /**
     * Format UTC time in milliseconds with skeleton (e.g. yMd).
     */
    fun formatDateWithSkeleton(utcTimeMillis: Long, skeleton: String, localeTag: String): String?

    /**
     * Parse date string with pattern; returns UTC milliseconds or null.
     */
    fun parseDate(dateStr: String, pattern: String, localeTag: String): Long?

    /**
     * Short date pattern for the locale (e.g. yyyy-MM-dd, MM/dd/yyyy).
     */
    fun getDateShortDatePattern(localeTag: String): String?

    /**
     * Whether the locale uses 24-hour format.
     */
    fun isDate24HourFormat(localeTag: String): Boolean
}

/**
 * Registry for HarmonyOS text platform provider
 * Provides singleton pattern for registering and retrieving text platform functionality implementations
 */
public object OhosTextPlatformProviderRegistry {
    @Volatile private var textPlatformProvider: OhosTextPlatformProvider? = null

    /**
     * Registers the text platform provider
     */
    fun registerTextPlatformProvider(provider: OhosTextPlatformProvider) {
        textPlatformProvider = provider
    }

    /**
     * Gets the registered text platform provider
     */
    fun getTextPlatformProvider(): OhosTextPlatformProvider? = textPlatformProvider
}
