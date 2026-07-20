/*
 * Tencent is pleased to support the open source community by making ovCompose available.
 * Copyright (C) 2026 Huawei Device Co., Ltd. All rights reserved.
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

package androidx.compose.ui.interop

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toSize
import org.jetbrains.skia.Rect as SkRect
import org.jetbrains.skia.drawRenderNode
import org.jetbrains.skiko.ExternalRenderNode

/**
 * Abstract base painter for interop views backed by an [ExternalRenderNode].
 * Subclasses are responsible for initializing [externalRenderNode] in their init block.
 */
abstract class InteropViewPainter(
    protected val srcOffset: IntOffset = IntOffset.Zero
) : Painter() {

    protected lateinit var externalRenderNode: ExternalRenderNode

    var srcSize: IntSize = IntSize.Zero

    internal var filterQuality: FilterQuality = FilterQuality.Low

    private var alpha: Float = 1.0f

    private var colorFilter: ColorFilter? = null

    override fun DrawScope.onDraw() {
        drawContext.canvas.nativeCanvas.drawRenderNode(
            externalRenderNode,
            SkRect.makeWH(size.width, size.height)
        )
    }

    override val intrinsicSize: Size get() = validateSize(srcOffset, srcSize).toSize()

    override fun applyAlpha(alpha: Float): Boolean {
        this.alpha = alpha
        return true
    }

    override fun applyColorFilter(colorFilter: ColorFilter?): Boolean {
        this.colorFilter = colorFilter
        return true
    }

    protected fun validateSize(srcOffset: IntOffset, srcSize: IntSize): IntSize {
        @Suppress("ExceptionMessage")
        require(
            srcOffset.x >= 0 &&
                srcOffset.y >= 0 &&
                srcSize.width >= 0 &&
                srcSize.height >= 0
        )
        return srcSize
    }

    /**
     * Returns true if [other] has the same [externalRenderNode], [srcOffset], [srcSize], and
     * [filterQuality]. Subclasses should call this after performing their own type check in
     * [equals]. Comparing [externalRenderNode] keeps `equals` consistent with [hashCode], which
     * also incorporates it — without it two painters drawing different RenderNodes would test
     * equal and Compose's `Modifier.paint(painter)` memoization would silently reuse the wrong
     * source.
     */
    protected fun hasSameBaseFields(other: InteropViewPainter): Boolean =
        externalRenderNode == other.externalRenderNode &&
            srcOffset == other.srcOffset &&
            srcSize == other.srcSize &&
            filterQuality == other.filterQuality

    override fun hashCode(): Int {
        var result = externalRenderNode.hashCode()
        result = 31 * result + srcOffset.hashCode()
        result = 31 * result + srcSize.hashCode()
        result = 31 * result + filterQuality.hashCode()
        return result
    }
}
