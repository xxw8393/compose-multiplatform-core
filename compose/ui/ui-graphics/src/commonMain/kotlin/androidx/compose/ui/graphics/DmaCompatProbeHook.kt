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

package androidx.compose.ui.graphics

import kotlin.concurrent.Volatile

/**
 * Optional draw-time probe for no-copy (DMA) [ImageBitmap] combined with effect/offscreen layers.
 * OHOS wires [onAlert] from [androidx.compose.ui.platform.OhosDmaCompatProbe]; default is no-op.
 */
object DmaCompatProbeHook {
    @Volatile
    var enabled: Boolean = false

    @Volatile
    var onAlert: ((kind: String, detail: String) -> Unit)? = null

    private var drawScopeDepth: Int = 0
    private var noCopyDrawnInScope: Boolean = false

    fun beginEffectLayerDrawScope() {
        if (!enabled) return
        drawScopeDepth++
    }

    fun recordNoCopyDraw() {
        if (!enabled) return
        if (drawScopeDepth > 0) {
            noCopyDrawnInScope = true
        }
    }

    fun endEffectLayerDrawScope(hasRenderEffect: Boolean, usesOffscreenSnapshot: Boolean): Boolean {
        if (!enabled) return false
        if (drawScopeDepth <= 0) return false
        drawScopeDepth--
        val noCopyInLayer = noCopyDrawnInScope
        if (drawScopeDepth == 0) {
            noCopyDrawnInScope = false
        }
        val suspicious = noCopyInLayer && (hasRenderEffect || usesOffscreenSnapshot)
        if (suspicious) {
            val detail = buildString {
                append("no_copy_in_layer")
                if (hasRenderEffect) append(" renderEffect")
                if (usesOffscreenSnapshot) append(" offscreen")
            }
            onAlert?.invoke("no_copy_with_effect_layer", detail)
        }
        return suspicious
    }
}
