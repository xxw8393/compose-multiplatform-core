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
 * Optional draw-time hooks for session-bound no-copy [ImageBitmap] (installed on **OHOS** only).
 *
 * Hooks default to null: on Desktop/iOS/Web/Android skiko targets [mayDrawNoCopy] is always true and
 * [resolveForDraw] is identity — **no behavior change** when uninstalled.
 *
 * Upstream merge note: [SkiaBackedCanvas] calls [resolveForNoCopyDrawOrNull] and
 * [notifyBeforeNoCopyDraw]; keep hooks null-safe.
 */
object GpuImageBitmapDrawGate {
    @Volatile
    var validateBeforeDraw: ((ImageBitmap) -> Boolean)? = null

    /** OHOS: unwrap session-bound wrappers to inner no-copy bitmap; must not sync-decode or schedule reload. */
    @Volatile
    var resolveForDraw: ((ImageBitmap) -> ImageBitmap)? = null

    /**
     * When set (OHOS), single-shot validate+unwrap replaces separate [validateBeforeDraw] +
     * [resolveForDraw] for that hook's handled images.
     */
    @Volatile
    var resolveForNoCopyDrawAtomically: ((ImageBitmap) -> ImageBitmap?)? = null

    /**
     * OHOS: called from [androidx.compose.ui.graphics.SkiaBackedCanvas] before no-copy draw with the
     * destination size in px. Used to seed auto-target decode for direct [Canvas.drawImage] (which
     * never goes through a Painter). Must stay cheap — no sync decode / reload.
     */
    @Volatile
    var notifyBeforeNoCopyDraw: ((ImageBitmap, dstWidthPx: Int, dstHeightPx: Int) -> Unit)? = null

    internal fun imageForNoCopyDraw(image: ImageBitmap): ImageBitmap =
        resolveForDraw?.invoke(image) ?: image

    internal fun mayDrawNoCopy(image: ImageBitmap): Boolean =
        validateBeforeDraw?.invoke(image) ?: true

    /**
     * Validate then unwrap once per draw (validate must not call [resolveForDraw]).
     * @return resolved bitmap, or null when the frame should skip no-copy draw.
     */
    internal fun resolveForNoCopyDrawOrNull(image: ImageBitmap): ImageBitmap? {
        resolveForNoCopyDrawAtomically?.let { return it(image) }
        if (!mayDrawNoCopy(image)) return null
        return imageForNoCopyDraw(image)
    }
}
