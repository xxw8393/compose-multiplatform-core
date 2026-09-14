/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.toSize

/**
 * Class for storing outline. Recalculates outline when [size] or [shape] is changed.
 * It' s needed so we don't have to recreate it every time we use it for rendering
 * (it can be expensive to create outline every frame).
 */
internal class OutlineCache(
    density: Density,
    size: IntSize,
    shape: Shape,
    layoutDirection: LayoutDirection
) {
    var density = density
        set(value) {
            if (value != field) {
                field = value
                outline = createOutline()
            }
        }

    var size = size
        set(value) {
            if (value != field) {
                field = value
                outline = createOutline()
            }
        }

    var shape = shape
        set(value) {
            if (value != field) {
                field = value
                outline = createOutline()
            }
        }

    var layoutDirection = layoutDirection
        set(value) {
            if (value != field) {
                field = value
                outline = createOutline()
            }
        }

    var outline: Outline = createOutline()
        private set

    private fun createOutline() =
        shape.createOutline(size.toSize(), layoutDirection, density)
}