package androidx.compose.material3

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.text.platform.OhosTextPlatformProviderRegistry

/**
 * OHOS implementation of [CalendarLocale].
 * Holds BCP 47 language and region; defaultLocale() uses system locale via [OhosTextPlatformProviderRegistry].
 */
actual data class CalendarLocale(
    val language: String,
    val region: String = ""
) {
    /** BCP 47 language tag (e.g. "en-US"). */
    fun toLanguageTag(): String = if (region.isEmpty()) language else "$language-$region"

    /** Locale identifier for cache keys; aligned with darwin NSLocale.localeIdentifier. */
    val localeIdentifier: String get() = toLanguageTag()
}

@Composable
@ReadOnlyComposable
internal actual fun defaultLocale(): CalendarLocale {
    val provider = OhosTextPlatformProviderRegistry.getTextPlatformProvider()
    return if (provider != null) {
        CalendarLocale(
            language = provider.getLanguage(),
            region = provider.getRegion()
        )
    } else {
        CalendarLocale("zh", "CN")
    }
}
