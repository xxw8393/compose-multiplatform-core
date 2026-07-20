package androidx.compose.ui.text.platform

import androidx.annotation.RestrictTo

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Font rasterization settings used by Skiko rendering.
 * These settings reflect system-wide accessibility settings like bold text and font weight scale.
 */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
public class FontRastrSettings(
    boldTextEnabled: Boolean = false,
    fontWeightScale: Float = 1.0f
) {
    public var boldTextEnabled: Boolean = boldTextEnabled
    public var fontWeightScale: Float = fontWeightScale

    public fun copy(): FontRastrSettings = FontRastrSettings(boldTextEnabled, fontWeightScale)

    public fun updateFrom(other: FontRastrSettings) {
        this.boldTextEnabled = other.boldTextEnabled
        this.fontWeightScale = other.fontWeightScale
    }

    override fun toString(): String = "FontRastrSettings(boldTextEnabled=$boldTextEnabled, fontWeightScale=$fontWeightScale)"
}

/**
 * CompositionLocal for [FontRastrSettings].
 */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
public val LocalFontRastrSettings: androidx.compose.runtime.ProvidableCompositionLocal<FontRastrSettings> =
    staticCompositionLocalOf { FontRastrSettings() }

/**
 * Global default instance for non-composition contexts.
 */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
public val GlobalFontRastrSettings: FontRastrSettings = FontRastrSettings()
