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

/**
 * Per-[SkiaGraphicsContext] GfxLayer pool. Release builds set [ENABLED] to false for DCE.
 *
 * Benefits P0-1 dense layers, [Modifier.graphicsLayer], drag/Lazy animations — FPS neutral,
 * lowers allocation churn and peak RSS when layers are released and re-acquired.
 */
internal object GraphicsLayerPoolConfig {
    const val ENABLE_GRAPHICS_LAYER_POOL = true

    /** Idle layers retained per graphics context; does not cap concurrently active layers. */
    const val MAX_POOL_SIZE_PER_CONTEXT = 64
}
