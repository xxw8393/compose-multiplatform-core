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
package androidx.compose.ui.ohos

import androidx.compose.ui.platform.OhosSkiaDirectContextRegistry
import androidx.compose.ui.text.font.OHOSResolveInterceptor
import androidx.compose.ui.text.platform.TextPlatformFontCache

/**
 * Single write path for [Configuration.fontWeightScale] → Compose text stack. Do not assign
 * [OHOSResolveInterceptor.fontWeightScale] from property getters.
 */
internal object OhosFontWeightScaleBridge {
    fun update(scale: Float) {
        val previous = OHOSResolveInterceptor.fontWeightScale
        if (previous != scale) {
            androidx.compose.ui.graphics.kLog.d("FONT_DIAG scale previous=$previous next=$scale")
            TextPlatformFontCache.clearFontLoadCaches()
        }
        OHOSResolveInterceptor.fontWeightScale = scale
    }

    /**
     * Writes scale and, when [refreshTextLayout], bumps this controller's
     * [androidx.compose.ui.platform.ProvideSkiaCompositionLocals] text epoch.
     */
    fun update(controllerId: String, scale: Float, refreshTextLayout: Boolean) {
        update(scale)
        if (refreshTextLayout) {
            androidx.compose.ui.graphics.kLog.d(
                "FONT_DIAG refresh controller=$controllerId scale=$scale"
            )
            OhosSkiaDirectContextRegistry.sessionFor(controllerId)
                .notifyFontWeightConfigurationChanged()
        }
    }
}
