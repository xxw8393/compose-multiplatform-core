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

import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter

/**
 * Platform hook so session-aware bitmaps can route
 * `androidx.compose.foundation.Image` `(bitmap=…)` through auto-target painters
 * without putting platform symbols in foundation/commonMain.
 *
 * Default behavior matches historical [BitmapPainter]. Layout-modifier hooks live in
 * `ImageBitmapAutoDecodeModifierBridge` (ui module).
 */
object ImageBitmapComposeBridge {
    var contentKey: (ImageBitmap) -> Any? = { null }

    var createPainter: (ImageBitmap, FilterQuality) -> Painter =
        { bitmap, filterQuality -> BitmapPainter(bitmap, filterQuality = filterQuality) }
}

/**
 * ImageBitmap that forwards pixels to another instance (e.g. session auto-target host).
 * [unwrapImageBitmap] walks this chain before Skia/no-copy lookups.
 */
interface DelegatingImageBitmap {
    val underlyingImageBitmap: ImageBitmap
}

/** Unwrap [DelegatingImageBitmap] layers to the concrete pixel owner. */
fun ImageBitmap.unwrapImageBitmap(): ImageBitmap {
    var current = this
    while (current is DelegatingImageBitmap) {
        current = current.underlyingImageBitmap
    }
    return current
}
