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
 * GPU session identity stamped on no-copy [ImageBitmap] instances (OHOS DMA / Skia [Image] wrap).
 * Used at draw time to reject stale textures after `@gen` bump or EGL loss.
 */
data class GpuImageBitmapSessionBinding(
    val controllerId: String?,
    val generation: Int,
)

/** Session binding when [this] is a no-copy Skia [Image] wrap; null for CPU bitmaps or untagged wraps. */
expect fun ImageBitmap.gpuSessionBinding(): GpuImageBitmapSessionBinding?
