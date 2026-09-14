/*
 * Copyright 2021 The Android Open Source Project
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
import androidx.compose.ui.text.font.FontLoadingStrategy

actual sealed class PlatformFont : Font {
    actual abstract val identity: String
    actual abstract val variationSettings: FontVariation.Settings
    
    // Android default implementation
    override val loadingStrategy: FontLoadingStrategy get() = FontLoadingStrategy.Blocking

    internal actual open val cacheKey: String
        get() = "PlatformFont|$identity|weight=${weight.weight}|style=$style|variationSettings=${variationSettings.settings}"
}

@ExperimentalTextApi
actual class SystemFont actual constructor(
    actual override val identity: String,
    actual override val weight: FontWeight,
    actual override val style: FontStyle,
    actual override val variationSettings: FontVariation.Settings
) : PlatformFont() {
    actual constructor(
        identity: String,
        weight: FontWeight,
        style: FontStyle
    ) : this(identity, weight, style, FontVariation.Settings())

    internal override val cacheKey: String
        get() = "SystemFont|$identity|weight=${weight.weight}|style=$style|variationSettings=${variationSettings.settings}"

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SystemFont) return false
        if (identity != other.identity) return false
        if (weight != other.weight) return false
        if (style != other.style) return false
        return variationSettings.settings == other.variationSettings.settings
    }

    override fun hashCode(): Int {
        var result = identity.hashCode()
        result = 31 * result + weight.hashCode()
        result = 31 * result + style.hashCode()
        result = 31 * result + variationSettings.settings.hashCode()
        return result
    }

    override fun toString(): String {
        return "SystemFont(identity='$identity', weight=$weight, style=$style, variationSettings=${variationSettings.settings})"
    }
}

internal actual class LoadedFont actual constructor(
    actual override val identity: String,
    actual val getData: () -> ByteArray,
    actual override val weight: FontWeight,
    actual override val style: FontStyle,
    actual override val variationSettings: FontVariation.Settings
) : PlatformFont() {
    internal override val cacheKey: String
        get() = "LoadedFont|$identity|weight=${weight.weight}|style=$style|variationSettings=${variationSettings.settings}"

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LoadedFont) return false
        if (identity != other.identity) return false
        if (weight != other.weight) return false
        if (style != other.style) return false
        return variationSettings.settings == other.variationSettings.settings
    }

    override fun hashCode(): Int {
        var result = identity.hashCode()
        result = 31 * result + weight.hashCode()
        result = 31 * result + style.hashCode()
        result = 31 * result + variationSettings.settings.hashCode()
        return result
    }

    override fun toString(): String {
        return "LoadedFont(identity='$identity', weight=$weight, style=$style, variationSettings=${variationSettings.settings})"
    }
}
