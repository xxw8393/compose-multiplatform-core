/*
 * Copyright 2026
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package androidx.compose.ui.text.platform

import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight

/**
 * Platform font representation for Compose Multiplatform.
 *
 * This class provides access to platform-specific font features such as system fonts
 * and variable font settings.
 */
expect sealed class PlatformFont : Font {
    /**
     * Unique identity for a font. Used internally to distinguish fonts.
     */
    abstract val identity: String

    /**
     * Font variation settings (e.g., weight, width, slant) for variable fonts.
     */
    abstract val variationSettings: FontVariation.Settings

    internal open val cacheKey: String
}

/**
 * A Font that's already installed in the system.
 *
 * **Note for Android:** On Android, this will attempt to load a system typeface using
 * [android.graphics.Typeface.create]. If the font is not found, it will fallback to the
 * default system font.
 *
 * @param identity Unique identity/name of the system font (e.g., "sans-serif", "HarmonyOS Sans").
 * @param weight The weight of the font.
 * @param style The style of the font, normal or italic.
 * @param variationSettings Settings for variable fonts.
 */
@ExperimentalTextApi
expect class SystemFont(
    identity: String,
    weight: FontWeight = FontWeight.Normal,
    style: FontStyle = FontStyle.Normal,
    variationSettings: FontVariation.Settings = FontVariation.Settings()
) : PlatformFont {
    override val identity: String
    override val weight: FontWeight
    override val style: FontStyle
    override val variationSettings: FontVariation.Settings

    constructor(
        identity: String,
        weight: FontWeight = FontWeight.Normal,
        style: FontStyle = FontStyle.Normal
    )
}

/**
 * Defines a [Font] using a byte array with loaded font data.
 *
 * This is the recommended way to load custom .ttf or .otf files from platform-specific
 * resource managers (like HarmonyOS rawfile or iOS bundle).
 *
 * @param identity Unique identity for the font.
 * @param getData A lambda that returns the font data as a [ByteArray].
 * @param weight The weight of the font.
 * @param style The style of the font.
 * @param variationSettings Settings for variable fonts.
 */
fun Font(
    identity: String,
    getData: () -> ByteArray,
    weight: FontWeight = FontWeight.Normal,
    style: FontStyle = FontStyle.Normal,
    variationSettings: FontVariation.Settings = FontVariation.Settings()
): Font = LoadedFont(identity, getData, weight, style, variationSettings)

/**
 * Defines a [Font] using a byte array with loaded font data.
 *
 * @param identity Unique identity for the font.
 * @param data Byte array with loaded font data.
 * @param weight The weight of the font.
 * @param style The style of the font.
 * @param variationSettings Settings for variable fonts.
 */
fun Font(
    identity: String,
    data: ByteArray,
    weight: FontWeight = FontWeight.Normal,
    style: FontStyle = FontStyle.Normal,
    variationSettings: FontVariation.Settings = FontVariation.Settings()
): Font = Font(identity, { data }, weight, style, variationSettings)

/**
 * Internal representation of a font loaded from data.
 */
internal expect class LoadedFont internal constructor(
    identity: String,
    getData: () -> ByteArray,
    weight: FontWeight,
    style: FontStyle,
    variationSettings: FontVariation.Settings
) : PlatformFont {
    override val identity: String
    override val weight: FontWeight
    override val style: FontStyle
    override val variationSettings: FontVariation.Settings

    val getData: () -> ByteArray
}
