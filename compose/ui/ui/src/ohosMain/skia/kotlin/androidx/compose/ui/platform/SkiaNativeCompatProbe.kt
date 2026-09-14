/*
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

package androidx.compose.ui.platform

import androidx.compose.ui.graphics.DmaCompatProbeHook
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.res.OhosImageLoadConfig

/**
 * Debug probe for no-copy DMA bitmaps drawn under blur / offscreen [GraphicsLayer].
 * Enable via [OhosImageLoadConfig.dmaCompatProbeEnabled]; grep `SkiaNativeCompatProbe`.
 */
internal object SkiaNativeCompatProbe {
    private var installed = false

    fun installIfNeeded() {
        if (installed) {
            DmaCompatProbeHook.enabled = OhosImageLoadConfig.dmaCompatProbeEnabled
            return
        }
        installed = true
        DmaCompatProbeHook.onAlert = { kind, detail ->
            kLog.w("SkiaNativeCompatProbe", "$kind $detail")
        }
        DmaCompatProbeHook.enabled = OhosImageLoadConfig.dmaCompatProbeEnabled
    }
}
