/*
 * Copyright 2025 The Android Open Source Project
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

package androidx.compose.ui.res

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.util.fastRoundToInt

internal class OhosAutoTargetPainter(
    val decodeTarget: OhosImageDecodeTarget,
    private val bitmap: ImageBitmap?,
    private val intrinsicHint: Size? = null,
    private val preferIntrinsicHintAfterDecode: Boolean = false,
) : Painter() {
    private var localAlpha = 1f
    private var localColorFilter: ColorFilter? = null

    override val intrinsicSize: Size
        get() {
            val validIntrinsicHint = intrinsicHint?.takeIf { it.width > 0f && it.height > 0f }
            if (preferIntrinsicHintAfterDecode && validIntrinsicHint != null) {
                return validIntrinsicHint
            }
            return bitmap?.let { Size(it.width.toFloat(), it.height.toFloat()) }
                ?: validIntrinsicHint
                ?: Size.Unspecified
        }

    override fun applyAlpha(alpha: Float): Boolean {
        localAlpha = alpha
        return true
    }

    override fun applyColorFilter(colorFilter: ColorFilter?): Boolean {
        localColorFilter = colorFilter
        return true
    }

    override fun DrawScope.onDraw() {
        if (!decodeTarget.layoutReported) {
            decodeTarget.updateDecodeTargetSize(
                widthPx = size.width.fastRoundToInt(),
                heightPx = size.height.fastRoundToInt(),
                fromLayout = false,
            )
        }
        val image = bitmap ?: return
        drawImage(
            image = image,
            dstSize = IntSize(size.width.fastRoundToInt(), size.height.fastRoundToInt()),
            alpha = localAlpha,
            colorFilter = localColorFilter,
        )
    }
}
