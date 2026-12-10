/*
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

package androidx.compose.ui.graphics

import androidx.annotation.RestrictTo

/**
 * Drop native pixel backing when a software draw cache (e.g. vector [ImageBitmap] cache) no longer
 * needs [this]. Android relies on GC; Skia closes the underlying [org.jetbrains.skia.Bitmap] /
 * [org.jetbrains.skia.Image] so jemalloc does not stick across Compose dispose rounds.
 *
 * Safe to call repeatedly. Do not use [this] for drawing after this returns.
 *
 * Library-group only: called from compose-ui vector [androidx.compose.ui.graphics.vector.DrawCache];
 * not a public app API (kept non-`internal` so `ui` can call across the `ui-graphics` module).
 */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
expect fun ImageBitmap.releaseNativeBackingForCacheDrop()
