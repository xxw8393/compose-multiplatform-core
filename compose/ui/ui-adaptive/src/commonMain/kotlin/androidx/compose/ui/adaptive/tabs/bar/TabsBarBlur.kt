/*
 * Copyright 2026 Eazytec Co., Ltd.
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
/** Tab bar blur styles and effective background color resolution. */

package androidx.compose.ui.adaptive.tabs.bar

import androidx.compose.foundation.background
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Background blur material style. */
enum class BlurStyle {
    COMPONENT_ULTRA_THIN,
    COMPONENT_THIN,
    COMPONENT_REGULAR,
    COMPONENT_THICK,
    COMPONENT_ULTRA_THICK,
}

/** BlurStyle opacity defaults (simulates frosted glass via alpha). */
object TabBarBlurDefaults {
    const val ComponentUltraThinAlpha = 0.3f
    const val ComponentThinAlpha = 0.4f
    const val ComponentRegularAlpha = 0.5f
    const val ComponentThickAlpha = 0.6f
    const val ComponentUltraThickAlpha = 0.7f

    /** Extra alpha attenuation in overlap mode so content shows through the bar. */
    const val OverlapBlurAttenuation = 0.8f

    /** Extra attenuation for non-transparent backgrounds when overlap is on without blur. */
    const val OverlapNormalAttenuation = 0.9f
}

internal fun BlurStyle.materialAlpha(): Float =
    when (this) {
        BlurStyle.COMPONENT_ULTRA_THIN -> TabBarBlurDefaults.ComponentUltraThinAlpha
        BlurStyle.COMPONENT_THIN -> TabBarBlurDefaults.ComponentThinAlpha
        BlurStyle.COMPONENT_REGULAR -> TabBarBlurDefaults.ComponentRegularAlpha
        BlurStyle.COMPONENT_THICK -> TabBarBlurDefaults.ComponentThickAlpha
        BlurStyle.COMPONENT_ULTRA_THICK -> TabBarBlurDefaults.ComponentUltraThickAlpha
    }

internal fun isTransparentBarBackground(color: Color): Boolean =
    color == Color.Unspecified || color == Color.Transparent

/** Merges [barBackgroundColor], [barBackgroundBlurStyle], and [barOverlap] into a single effective bar color. */
fun calculateEffectiveBarBackgroundColor(
    barBackgroundColor: Color,
    barBackgroundBlurStyle: BlurStyle?,
    barOverlap: Boolean,
): Color {
    val userTransparent = isTransparentBarBackground(barBackgroundColor)
    return when {
        barBackgroundBlurStyle != null -> {
            val blurAlpha = barBackgroundBlurStyle.materialAlpha()
            val effectiveAlpha =
                if (barOverlap) {
                    blurAlpha * TabBarBlurDefaults.OverlapBlurAttenuation
                } else {
                    blurAlpha
                }
            if (userTransparent) {
                Color.White.copy(alpha = effectiveAlpha)
            } else {
                val combinedAlpha =
                    if (barOverlap) {
                        minOf(barBackgroundColor.alpha, effectiveAlpha)
                    } else {
                        maxOf(barBackgroundColor.alpha, effectiveAlpha)
                    }
                barBackgroundColor.copy(alpha = combinedAlpha)
            }
        }
        barOverlap && !userTransparent -> {
            barBackgroundColor.copy(
                alpha = barBackgroundColor.alpha * TabBarBlurDefaults.OverlapNormalAttenuation,
            )
        }
        userTransparent -> Color.Unspecified
        else -> barBackgroundColor
    }
}

/** Tab bar background layer: gradient, effective color, and elevation shadow. */
internal fun Modifier.tabStripBarBackground(resolved: ResolvedTabBarParams): Modifier {
    var m = tabBarBackgroundEffect(resolved.barBackgroundEffect)
    if (
        resolved.barBackgroundEffect?.gradient == null &&
        !isTransparentBarBackground(resolved.barBackgroundColor)
    ) {
        m = m.background(resolved.barBackgroundColor)
    }
    if (resolved.barElevation > 0.dp) {
        m = m.shadow(resolved.barElevation)
    }
    return m
}
