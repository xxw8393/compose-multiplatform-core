/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.test

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StampedPathEffectStyle
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.VertexMode
import androidx.compose.ui.graphics.colorspace.RenderIntent
import androidx.compose.ui.graphics.shadow.Shadow as ShadowParams
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp

/**
 * OHOS instrumented computation tests for low-risk [androidx.compose.ui.graphics] APIs.
 *
 * These tests intentionally cover pure value objects and enum-like classes only. They do not
 * create native render effects, image bitmaps, shaders, paths, or platform color spaces.
 */
@OptIn(kotlin.experimental.ExperimentalNativeApi::class)
object GraphicsTestCases {

    fun registerAll() {
        registerEnumLikeValueTests()
        registerColorMatrixTests()
        registerShadowTests()
    }

    private fun registerEnumLikeValueTests() {
        ohosComputationTest("graphics.blendMode_toString", "GraphicsTests") {
            assertEquals("Clear", BlendMode.Clear.toString(), "BlendMode.Clear")
            assertEquals("Src", BlendMode.Src.toString(), "BlendMode.Src")
            assertEquals("Dst", BlendMode.Dst.toString(), "BlendMode.Dst")
            assertEquals("SrcOver", BlendMode.SrcOver.toString(), "BlendMode.SrcOver")
            assertEquals("DstOver", BlendMode.DstOver.toString(), "BlendMode.DstOver")
            assertEquals("SrcIn", BlendMode.SrcIn.toString(), "BlendMode.SrcIn")
            assertEquals("DstIn", BlendMode.DstIn.toString(), "BlendMode.DstIn")
            assertEquals("SrcOut", BlendMode.SrcOut.toString(), "BlendMode.SrcOut")
            assertEquals("DstOut", BlendMode.DstOut.toString(), "BlendMode.DstOut")
            assertEquals("SrcAtop", BlendMode.SrcAtop.toString(), "BlendMode.SrcAtop")
            assertEquals("DstAtop", BlendMode.DstAtop.toString(), "BlendMode.DstAtop")
            assertEquals("Xor", BlendMode.Xor.toString(), "BlendMode.Xor")
            assertEquals("Plus", BlendMode.Plus.toString(), "BlendMode.Plus")
            assertEquals("Modulate", BlendMode.Modulate.toString(), "BlendMode.Modulate")
            assertEquals("Screen", BlendMode.Screen.toString(), "BlendMode.Screen")
            assertEquals("Overlay", BlendMode.Overlay.toString(), "BlendMode.Overlay")
            assertEquals("Darken", BlendMode.Darken.toString(), "BlendMode.Darken")
            assertEquals("Lighten", BlendMode.Lighten.toString(), "BlendMode.Lighten")
            assertEquals("ColorDodge", BlendMode.ColorDodge.toString(), "BlendMode.ColorDodge")
            assertEquals("ColorBurn", BlendMode.ColorBurn.toString(), "BlendMode.ColorBurn")
            assertEquals("HardLight", BlendMode.Hardlight.toString(), "BlendMode.Hardlight")
            assertEquals("Softlight", BlendMode.Softlight.toString(), "BlendMode.Softlight")
            assertEquals("Difference", BlendMode.Difference.toString(), "BlendMode.Difference")
            assertEquals("Exclusion", BlendMode.Exclusion.toString(), "BlendMode.Exclusion")
            assertEquals("Multiply", BlendMode.Multiply.toString(), "BlendMode.Multiply")
            assertEquals("Hue", BlendMode.Hue.toString(), "BlendMode.Hue")
            assertEquals("Saturation", BlendMode.Saturation.toString(), "BlendMode.Saturation")
            assertEquals("Color", BlendMode.Color.toString(), "BlendMode.Color")
            assertEquals("Luminosity", BlendMode.Luminosity.toString(), "BlendMode.Luminosity")
        }

        ohosComputationTest("graphics.stroke_toString", "GraphicsTests") {
            assertEquals("Butt", StrokeCap.Butt.toString(), "StrokeCap.Butt")
            assertEquals("Round", StrokeCap.Round.toString(), "StrokeCap.Round")
            assertEquals("Square", StrokeCap.Square.toString(), "StrokeCap.Square")
            assertEquals("Miter", StrokeJoin.Miter.toString(), "StrokeJoin.Miter")
            assertEquals("Round", StrokeJoin.Round.toString(), "StrokeJoin.Round")
            assertEquals("Bevel", StrokeJoin.Bevel.toString(), "StrokeJoin.Bevel")
        }

        ohosComputationTest("graphics.clip_path_point_tile_vertex_toString", "GraphicsTests") {
            assertEquals("Difference", ClipOp.Difference.toString(), "ClipOp.Difference")
            assertEquals("Intersect", ClipOp.Intersect.toString(), "ClipOp.Intersect")
            assertEquals("NonZero", PathFillType.NonZero.toString(), "PathFillType.NonZero")
            assertEquals("EvenOdd", PathFillType.EvenOdd.toString(), "PathFillType.EvenOdd")
            assertEquals("Difference", PathOperation.Difference.toString(), "PathOperation.Difference")
            assertEquals("Intersect", PathOperation.Intersect.toString(), "PathOperation.Intersect")
            assertEquals("Union", PathOperation.Union.toString(), "PathOperation.Union")
            assertEquals("Xor", PathOperation.Xor.toString(), "PathOperation.Xor")
            assertEquals("ReverseDifference", PathOperation.ReverseDifference.toString(), "PathOperation.ReverseDifference")
            assertEquals("Points", PointMode.Points.toString(), "PointMode.Points")
            assertEquals("Lines", PointMode.Lines.toString(), "PointMode.Lines")
            assertEquals("Polygon", PointMode.Polygon.toString(), "PointMode.Polygon")
            assertEquals("Clamp", TileMode.Clamp.toString(), "TileMode.Clamp")
            assertEquals("Repeated", TileMode.Repeated.toString(), "TileMode.Repeated")
            assertEquals("Mirror", TileMode.Mirror.toString(), "TileMode.Mirror")
            assertEquals("Decal", TileMode.Decal.toString(), "TileMode.Decal")
            assertEquals("Triangles", VertexMode.Triangles.toString(), "VertexMode.Triangles")
            assertEquals("TriangleStrip", VertexMode.TriangleStrip.toString(), "VertexMode.TriangleStrip")
            assertEquals("TriangleFan", VertexMode.TriangleFan.toString(), "VertexMode.TriangleFan")
        }

        ohosComputationTest("graphics.painting_filter_renderIntent_toString", "GraphicsTests") {
            assertEquals("Fill", PaintingStyle.Fill.toString(), "PaintingStyle.Fill")
            assertEquals("Stroke", PaintingStyle.Stroke.toString(), "PaintingStyle.Stroke")
            assertEquals("None", FilterQuality.None.toString(), "FilterQuality.None")
            assertEquals("Low", FilterQuality.Low.toString(), "FilterQuality.Low")
            assertEquals("Medium", FilterQuality.Medium.toString(), "FilterQuality.Medium")
            assertEquals("High", FilterQuality.High.toString(), "FilterQuality.High")
            assertEquals("Perceptual", RenderIntent.Perceptual.toString(), "RenderIntent.Perceptual")
            assertEquals("Relative", RenderIntent.Relative.toString(), "RenderIntent.Relative")
            assertEquals("Saturation", RenderIntent.Saturation.toString(), "RenderIntent.Saturation")
            assertEquals("Absolute", RenderIntent.Absolute.toString(), "RenderIntent.Absolute")
        }

        ohosComputationTest("graphics.stampedPathEffectStyle_toString", "GraphicsTests") {
            assertEquals("Translate", StampedPathEffectStyle.Translate.toString(), "Translate")
            assertEquals("Rotate", StampedPathEffectStyle.Rotate.toString(), "Rotate")
            assertEquals("Morph", StampedPathEffectStyle.Morph.toString(), "Morph")
        }
    }

    private fun registerColorMatrixTests() {
        ohosComputationTest("graphics.colorMatrix_get_set", "GraphicsTests") {
            val values = FloatArray(20) { it.toFloat() }
            val matrix = ColorMatrix(values.copyOf())
            var expected = 0f
            for (row in 0 until 4) {
                for (column in 0 until 5) {
                    assertFloatEquals(expected, matrix[row, column], "matrix[$row,$column]")
                    matrix[row, column] = expected + 100f
                    assertFloatEquals(expected + 100f, matrix[row, column], "updated matrix[$row,$column]")
                    expected += 1f
                }
            }
        }

        ohosComputationTest("graphics.colorMatrix_reset", "GraphicsTests") {
            val matrix = ColorMatrix(FloatArray(20) { 2f })
            matrix.reset()
            for (row in 0 until 4) {
                for (column in 0 until 5) {
                    val expected = if (row == column) 1f else 0f
                    assertFloatEquals(expected, matrix[row, column], "identity matrix[$row,$column]")
                }
            }
        }

        ohosComputationTest("graphics.colorMatrix_set_copy", "GraphicsTests") {
            val source = ColorMatrix(FloatArray(20) { it.toFloat() })
            val target = ColorMatrix()
            target.set(source)
            for (row in 0 until 4) {
                for (column in 0 until 5) {
                    assertFloatEquals(source[row, column], target[row, column], "copied matrix[$row,$column]")
                }
            }
        }
    }

    private fun registerShadowTests() {
        ohosComputationTest("graphics.shadow_copy_equals", "GraphicsTests") {
            val shadow = Shadow(color = Color.Red, offset = Offset(1f, 2f), blurRadius = 3f)
            val same = Shadow(color = Color.Red, offset = Offset(1f, 2f), blurRadius = 3f)
            val changed = shadow.copy(blurRadius = 5f)
            assertEquals(same, shadow, "shadow equality")
            assert(shadow != changed) { "changed shadow should not equal original" }
            assertEquals(Color.Red, changed.color, "copy keeps color")
            assertFloatEquals(5f, changed.blurRadius, "copy blurRadius")
        }

        ohosComputationTest("graphics.shadowParams_withColor", "GraphicsTests") {
            val shadow = ShadowParams(1.dp, Color.Cyan, 2.dp, DpOffset(3.dp, 4.dp), 0.5f, BlendMode.Dst)
            assertEquals(1.dp, shadow.radius, "radius")
            assertEquals(2.dp, shadow.spread, "spread")
            assertEquals(Color.Cyan, shadow.color, "color")
            assertEquals(null, shadow.brush, "brush")
            assertEquals(DpOffset(3.dp, 4.dp), shadow.offset, "offset")
            assertFloatEquals(0.5f, shadow.alpha, "alpha")
            assertEquals(BlendMode.Dst, shadow.blendMode, "blendMode")
        }

        ohosComputationTest("graphics.shadowParams_withGradient", "GraphicsTests") {
            val gradient = Brush.linearGradient(listOf(Color.Red, Color.Blue))
            val shadow = ShadowParams(1.dp, gradient, 2.dp, DpOffset(3.dp, 4.dp), 0.5f, BlendMode.Dst)
            assertEquals(1.dp, shadow.radius, "radius")
            assertEquals(2.dp, shadow.spread, "spread")
            assertEquals(Color.Black, shadow.color, "color fallback")
            assertEquals(gradient, shadow.brush, "brush")
            assertEquals(DpOffset(3.dp, 4.dp), shadow.offset, "offset")
            assertFloatEquals(0.5f, shadow.alpha, "alpha")
            assertEquals(BlendMode.Dst, shadow.blendMode, "blendMode")
        }

        ohosComputationTest("graphics.shadowParams_withSolidColorBrush", "GraphicsTests") {
            val solidColor = SolidColor(Color.Magenta)
            val shadow = ShadowParams(1.dp, solidColor, 2.dp, DpOffset(3.dp, 4.dp), 0.5f, BlendMode.Dst)
            assertEquals(1.dp, shadow.radius, "radius")
            assertEquals(2.dp, shadow.spread, "spread")
            assertEquals(Color.Magenta, shadow.color, "solid color brush is consumed as color")
            assertEquals(null, shadow.brush, "brush")
            assertEquals(DpOffset(3.dp, 4.dp), shadow.offset, "offset")
            assertFloatEquals(0.5f, shadow.alpha, "alpha")
            assertEquals(BlendMode.Dst, shadow.blendMode, "blendMode")
        }

        ohosComputationTest("graphics.shadowParams_equals", "GraphicsTests") {
            val shadow1 = ShadowParams(1.dp, Color.Cyan, 2.dp, DpOffset(5.dp, 6.dp), 0.5f, BlendMode.Dst)
            val shadow2 = ShadowParams(1.dp, Color.Cyan, 2.dp, DpOffset(5.dp, 6.dp), 0.5f, BlendMode.Dst)
            val shadow3 = ShadowParams(1.dp, SolidColor(Color.Cyan), 2.dp, DpOffset(5.dp, 6.dp), 0.5f, BlendMode.Dst)
            assertEquals(shadow1, shadow2, "same color shadow")
            assertEquals(shadow2, shadow3, "solid color brush equals color shadow")

            assert(shadow1 != ShadowParams(2.dp, Color.Cyan, 2.dp, DpOffset(5.dp, 6.dp), 0.5f, BlendMode.Dst)) {
                "radius change should affect equality"
            }
            assert(shadow2 != ShadowParams(1.dp, Color.Cyan, 3.dp, DpOffset(5.dp, 6.dp), 0.5f, BlendMode.Dst)) {
                "spread change should affect equality"
            }
            assert(shadow3 != ShadowParams(1.dp, Color.Yellow, 2.dp, DpOffset(5.dp, 6.dp), 0.5f, BlendMode.Dst)) {
                "color change should affect equality"
            }
            assert(shadow1 != ShadowParams(1.dp, Color.Cyan, 2.dp, DpOffset(5.dp, 6.dp), 0.6f, BlendMode.Dst)) {
                "alpha change should affect equality"
            }
            assert(shadow1 != ShadowParams(1.dp, Color.Cyan, 2.dp, DpOffset(5.dp, 6.dp), 0.5f, BlendMode.Src)) {
                "blendMode change should affect equality"
            }
            assert(shadow2 != ShadowParams(1.dp, Color.Cyan, 2.dp, DpOffset(6.dp, 7.dp), 0.5f, BlendMode.Dst)) {
                "offset change should affect equality"
            }
        }

        ohosComputationTest("graphics.shadowParams_hashCode", "GraphicsTests") {
            val shadow1 = ShadowParams(1.dp, Color.Cyan, 2.dp, DpOffset(3.dp, 4.dp), 0.5f, BlendMode.Dst)
            val shadow2 = ShadowParams(1.dp, Color.Cyan, 2.dp, DpOffset(3.dp, 4.dp), 0.5f, BlendMode.Dst)
            assertEquals(shadow1.hashCode(), shadow2.hashCode(), "equal shadows should share hashCode")
        }

        ohosComputationTest("graphics.shadowParams_toString", "GraphicsTests") {
            val shadow1 = ShadowParams(1.dp, Color.Cyan, 2.dp, DpOffset(3.dp, 4.dp), 0.5f, BlendMode.Dst)
            val shadow2 = ShadowParams(1.dp, Color.Cyan, 2.dp, DpOffset(3.dp, 4.dp), 0.5f, BlendMode.Dst)
            assertEquals(shadow1.toString(), shadow2.toString(), "equal shadows should share toString")
        }
    }

    private fun <T> assertEquals(expected: T, actual: T, label: String) {
        if (expected != actual) throw AssertionError("$label: expected=$expected, actual=$actual")
    }

    private fun assertFloatEquals(expected: Float, actual: Float, label: String) {
        val eps = 1e-5f
        if (kotlin.math.abs(expected - actual) > eps) {
            throw AssertionError("$label: expected=$expected, actual=$actual")
        }
    }
}
