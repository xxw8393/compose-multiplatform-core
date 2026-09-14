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
package androidx.compose.ui.adaptive.tabs

import androidx.compose.ui.adaptive.tabs.bar.BlurStyle
import androidx.compose.ui.adaptive.tabs.bar.TabBarBlurDefaults
import androidx.compose.ui.adaptive.tabs.bar.TabBarOverlapDefaultEffectiveAlpha
import androidx.compose.ui.adaptive.tabs.bar.calculateEffectiveBarBackgroundColor
import androidx.compose.ui.adaptive.tabs.bar.materialAlpha
import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TabsBarBlurTest {

    @Test
    fun overlap_defaultThick_usesSemiTransparentWhite() {
        val c =
            calculateEffectiveBarBackgroundColor(
                barBackgroundColor = Color.Unspecified,
                barBackgroundBlurStyle = BlurStyle.COMPONENT_THICK,
                barOverlap = true,
            )
        assertEquals(TabBarOverlapDefaultEffectiveAlpha, c.alpha, 0.001f)
        assertEquals(1f, c.red, 0.001f)
    }

    @Test
    fun overlap_thin_isMoreTransparentThanThick() {
        val thick =
            calculateEffectiveBarBackgroundColor(
                barBackgroundColor = Color.Unspecified,
                barBackgroundBlurStyle = BlurStyle.COMPONENT_THICK,
                barOverlap = true,
            )
        val thin =
            calculateEffectiveBarBackgroundColor(
                barBackgroundColor = Color.Unspecified,
                barBackgroundBlurStyle = BlurStyle.COMPONENT_THIN,
                barOverlap = true,
            )
        assertTrue(thin.alpha < thick.alpha)
        assertEquals(
            BlurStyle.COMPONENT_THIN.materialAlpha() * TabBarBlurDefaults.OverlapBlurAttenuation,
            thin.alpha,
            0.001f,
        )
    }

    @Test
    fun noOverlap_noBlur_keepsUnspecified() {
        val c =
            calculateEffectiveBarBackgroundColor(
                barBackgroundColor = Color.Unspecified,
                barBackgroundBlurStyle = null,
                barOverlap = false,
            )
        assertEquals(Color.Unspecified, c)
    }
}
