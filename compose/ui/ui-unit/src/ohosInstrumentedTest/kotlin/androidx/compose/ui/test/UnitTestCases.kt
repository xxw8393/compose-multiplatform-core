/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.test

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.center
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.isUnspecified
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.round
import androidx.compose.ui.unit.roundToIntRect
import androidx.compose.ui.unit.roundToIntSize
import androidx.compose.ui.unit.takeOrElse
import androidx.compose.ui.unit.toIntSize
import androidx.compose.ui.unit.toIntRect
import androidx.compose.ui.unit.toOffset
import androidx.compose.ui.unit.toRect
import androidx.compose.ui.unit.toSize

/**
 * OHOS instrumented computation tests for [androidx.compose.ui.unit] data classes.
 *
 * Covers Dp / Density / IntSize / IntOffset / IntRect / DpSize / DpOffset / Velocity
 * construction, conversions, arithmetic, rounding, contains / intersect.
 * Pure Kotlin — no platform rendering involved.
 */
@OptIn(kotlin.experimental.ExperimentalNativeApi::class)
object UnitTestCases {

    fun registerAll() {
        registerDpTests()
        registerDensityTests()
        registerPageDpiRouteTests()
        registerIntSizeTests()
        registerIntOffsetTests()
        registerIntRectTests()
        registerDpOffsetTests()
        registerDpSizeTests()
        registerVelocityTests()
    }

    // ---- Dp ----

    private fun registerDpTests() {
        ohosComputationTest("unit.dp_construction", "UnitTests") {
            val a = 10.dp
            assertFloatEquals(10f, a.value, "Int.dp value")
            val b = 10f.dp
            assertFloatEquals(10f, b.value, "Float.dp value")
            val c = 10.0.dp
            assertFloatEquals(10f, c.value, "Double.dp value")
            val d = Dp(5f)
            assertFloatEquals(5f, d.value, "Dp(value) constructor")
            assert(a.isSpecified) { "normal Dp specified" }
            assert(!a.isUnspecified) { "normal Dp not unspecified" }
        }

        ohosComputationTest("unit.dp_arithmetic", "UnitTests") {
            val a = 10.dp
            val b = 4.dp
            assertFloatEquals(14f, (a + b).value, "plus")
            assertFloatEquals(6f, (a - b).value, "minus")
            assertFloatEquals(-10f, (-a).value, "unaryMinus")
            assertFloatEquals(20f, (a * 2f).value, "times Float")
            assertFloatEquals(20f, (a * 2).value, "times Int")
            assertFloatEquals(5f, (a / 2f).value, "div Float")
            assertFloatEquals(5f, (a / 2).value, "div Int")
            // Dp / Dp yields scalar
            assertFloatEquals(2.5f, a / b, "div Dp")
        }

        ohosComputationTest("unit.dp_compareTo", "UnitTests") {
            val a = 5.dp
            val b = 10.dp
            assert(a < b) { "5 < 10" }
            assert(b > a) { "10 > 5" }
            assert(a <= 5.dp) { "5 <= 5" }
            assert(a == 5.dp) { "5 == 5" }
        }

        ohosComputationTest("unit.dp_special_values", "UnitTests") {
            assertFloatEquals(0f, Dp.Hairline.value, "Hairline")
            assert(Dp.Hairline == 0.dp) { "Hairline equals 0.dp" }
            assert(Dp.Infinity.value.isInfinite()) { "Infinity is infinite" }
            assert(Dp.Unspecified.isUnspecified) { "Unspecified isUnspecified" }
            assert(!Dp.Unspecified.isSpecified) { "Unspecified not specified" }
            // takeOrElse
            val resolved = Dp.Unspecified.takeOrElse { 7.dp }
            assertFloatEquals(7f, resolved.value, "takeOrElse fallback")
            val kept = 3.dp.takeOrElse { 7.dp }
            assertFloatEquals(3f, kept.value, "takeOrElse kept")
        }

        ohosComputationTest("unit.dp_lerp", "UnitTests") {
            val start = 0.dp
            val stop = 10.dp
            assertFloatEquals(0f, lerp(start, stop, 0f).value, "lerp 0")
            assertFloatEquals(10f, lerp(start, stop, 1f).value, "lerp 1")
            assertFloatEquals(5f, lerp(start, stop, 0.5f).value, "lerp 0.5")
        }
    }

    // ---- Density ----

    private fun registerDensityTests() {
        ohosComputationTest("unit.density_toPx_roundToPx", "UnitTests") {
            val density = Density(2f, 1f)
            with(density) {
                val px = 10.dp.toPx()
                assertFloatEquals(20f, px, "toPx 10.dp @ density 2 = 20px")
                val rounded = 10.dp.roundToPx()
                assertEquals(20, rounded, "roundToPx")
                val fromInt = 40.toDp()
                assertFloatEquals(20f, fromInt.value, "Int.toDp 40 @ density 2 = 20.dp")
                val fromFloat = 40f.toDp()
                assertFloatEquals(20f, fromFloat.value, "Float.toDp 40 @ density 2 = 20.dp")
            }
        }

        ohosComputationTest("unit.density_size_conversion", "UnitTests") {
            val density = Density(2f, 1f)
            with(density) {
                val dpSize = DpSize(10.dp, 20.dp)
                val size = dpSize.toSize()
                assertFloatEquals(20f, size.width, "toSize width")
                assertFloatEquals(40f, size.height, "toSize height")
                val back = Size(20f, 40f).toDpSize()
                assertFloatEquals(10f, back.width.value, "toDpSize width")
                assertFloatEquals(20f, back.height.value, "toDpSize height")
            }
        }

        ohosComputationTest("unit.density_unspecified_size", "UnitTests") {
            val density = Density(2f, 1f)
            with(density) {
                assertEquals(
                    Size.Unspecified,
                    DpSize.Unspecified.toSize(),
                    "Unspecified DpSize -> Size.Unspecified"
                )
                assertEquals(
                    DpSize.Unspecified,
                    Size.Unspecified.toDpSize(),
                    "Size.Unspecified -> DpSize.Unspecified"
                )
            }
        }

        ohosComputationTest("unit.density_runtime_ratio_change_px_constant", "UnitTests") {
            // Mirrors OHOS foreground density change: px stays 2560x1600 while vp2px(1) moves 3.0 -> 3.375.
            val heightPx = 1600

            fun heightDp(density: Float): Float = with(Density(density)) { heightPx.toDp().value }

            val heightAt3 = heightDp(3.0f)
            val heightAt3375 = heightDp(3.375f)

            assert(heightAt3 >= 480f) {
                "3.0x density height should meet 480dp split threshold, got $heightAt3"
            }
            assert(heightAt3375 < 480f) {
                "3.375x density height should fall below 480dp split threshold, got $heightAt3375"
            }
        }

        ohosComputationTest("unit.density_vp2px_probe_semantics", "UnitTests") {
            // ArkTS vp2px(1) probes "how many px per 1vp" — equivalent to Compose Density.density.
            val ratio = 3.375f
            val pxPerVp = with(Density(ratio)) { 1.dp.toPx() }
            assertFloatEquals(ratio, pxPerVp, "1dp should equal current density ratio in px")
        }
    }

    // ---- Page DPI route normalization (navigation-compose basePageName) ----

    private fun registerPageDpiRouteTests() {
        ohosComputationTest("unit.pagedpi_basePageName_strips_path_args", "UnitTests") {
            // Mirrors navigation-compose PageDpiObserver.basePageName for legacy NavHost routes.
            fun basePageName(route: String) = route.substringBefore("/{").substringBefore("?")
            assertEquals(
                "com.example.DetailRoute",
                basePageName("com.example.DetailRoute/{id}"),
                "path placeholder"
            )
        }

        ohosComputationTest("unit.pagedpi_basePageName_strips_query_args", "UnitTests") {
            fun basePageName(route: String) = route.substringBefore("/{").substringBefore("?")
            assertEquals("detail", basePageName("detail?arg={arg}"), "query placeholder")
        }
    }

    // ---- IntSize ----

    private fun registerIntSizeTests() {
        ohosComputationTest("unit.intsize_construct_accessors", "UnitTests") {
            val s = IntSize(3, 4)
            assertEquals(3, s.width, "width")
            assertEquals(4, s.height, "height")
            val (w, h) = s
            assertEquals(3, w, "component1")
            assertEquals(4, h, "component2")
            assertEquals(IntSize(0, 0), IntSize.Zero, "Zero equals")
        }

        ohosComputationTest("unit.intsize_arithmetic", "UnitTests") {
            val s = IntSize(2, 4)
            val scaled = s * 3
            assertEquals(6, scaled.width, "times width")
            assertEquals(12, scaled.height, "times height")
            val divided = s / 2
            assertEquals(1, divided.width, "div width")
            assertEquals(2, divided.height, "div height")
        }

        ohosComputationTest("unit.intsize_center_toIntRect_toSize", "UnitTests") {
            val s = IntSize(10, 20)
            val c = s.center
            assertEquals(5, c.x, "center.x")
            assertEquals(10, c.y, "center.y")
            val r = s.toIntRect()
            assertEquals(0, r.left, "toIntRect left")
            assertEquals(10, r.right, "toIntRect right")
            val asSize = s.toSize()
            assertFloatEquals(10f, asSize.width, "toSize width")
            assertFloatEquals(20f, asSize.height, "toSize height")
        }

        ohosComputationTest("unit.intsize_from_size_rounding", "UnitTests") {
            // Size.toIntSize truncates
            val trunc = Size(3.7f, 4.8f).toIntSize() // returns IntSize via toInt() (truncate)
            // toInt() truncates toward zero, so 3.7 -> 3, 4.8 -> 4
            assertEquals(3, trunc.width, "toIntSize width (truncate)")
            assertEquals(4, trunc.height, "toIntSize height (truncate)")
            // roundToIntSize rounds to nearest
            val rounded = Size(3.7f, 4.8f).roundToIntSize()
            assertEquals(4, rounded.width, "roundToIntSize width")
            assertEquals(5, rounded.height, "roundToIntSize height")
        }
    }

    // ---- IntOffset ----

    private fun registerIntOffsetTests() {
        ohosComputationTest("unit.intoffset_construct_accessors", "UnitTests") {
            val o = IntOffset(3, 4)
            assertEquals(3, o.x, "x")
            assertEquals(4, o.y, "y")
            val (x, y) = o
            assertEquals(3, x, "component1")
            assertEquals(4, y, "component2")
            val c = o.copy(y = 10)
            assertEquals(3, c.x, "copy x")
            assertEquals(10, c.y, "copy y")
            assertEquals(IntOffset(0, 0), IntOffset.Zero, "Zero equals")
        }

        ohosComputationTest("unit.intoffset_arithmetic", "UnitTests") {
            val a = IntOffset(1, 2)
            val b = IntOffset(3, 4)
            val sum = a + b
            assertEquals(4, sum.x, "plus x")
            assertEquals(6, sum.y, "plus y")
            val diff = b - a
            assertEquals(2, diff.x, "minus x")
            assertEquals(2, diff.y, "minus y")
            val neg = -a
            assertEquals(-1, neg.x, "unaryMinus x")
            assertEquals(-2, neg.y, "unaryMinus y")
            // times Float rounds to nearest int
            val scaled = IntOffset(3, 4) * 0.5f
            assertEquals(2, scaled.x, "times 0.5 x (round)")
            assertEquals(2, scaled.y, "times 0.5 y (round)")
            val divided = IntOffset(5, 7) / 2f
            // fastRoundToInt rounds positive .5 values up.
            assertEquals(3, divided.x, "div 2 x (round)")
            assertEquals(4, divided.y, "div 2 y (round)")
        }

        ohosComputationTest("unit.intoffset_toOffset_round", "UnitTests") {
            val io = IntOffset(3, 4)
            val o = io.toOffset()
            assertFloatEquals(3f, o.x, "toOffset x")
            assertFloatEquals(4f, o.y, "toOffset y")
            // Offset.round
            val rounded = Offset(3.6f, 4.4f).round()
            assertEquals(4, rounded.x, "round x")
            assertEquals(4, rounded.y, "round y")
        }

        ohosComputationTest("unit.intoffset_lerp", "UnitTests") {
            val start = IntOffset(0, 0)
            val stop = IntOffset(10, 20)
            val atHalf = lerp(start, stop, 0.5f)
            assertEquals(5, atHalf.x, "lerp x")
            assertEquals(10, atHalf.y, "lerp y")
        }
    }

    // ---- IntRect ----

    private fun registerIntRectTests() {
        ohosComputationTest("unit.intrect_construct_accessors", "UnitTests") {
            val r = IntRect(1, 2, 5, 10)
            assertEquals(1, r.left, "left")
            assertEquals(2, r.top, "top")
            assertEquals(5, r.right, "right")
            assertEquals(10, r.bottom, "bottom")
            assertEquals(4, r.width, "width")
            assertEquals(8, r.height, "height")
            assertEquals(IntSize(4, 8), r.size, "size")
            assertEquals(IntOffset(1, 2), r.topLeft, "topLeft")
            assertEquals(IntOffset(5, 10), r.bottomRight, "bottomRight")
            assertEquals(IntRect(0, 0, 0, 0), IntRect.Zero, "Zero equals")
        }

        ohosComputationTest("unit.intrect_translate_inflate", "UnitTests") {
            val r = IntRect(10, 10, 20, 20)
            val t1 = r.translate(IntOffset(5, -5))
            assertEquals(15, t1.left, "translate left")
            assertEquals(5, t1.top, "translate top")
            val t2 = r.translate(1, 2)
            assertEquals(11, t2.left, "translate xy left")
            assertEquals(12, t2.top, "translate xy top")
            val inflated = r.inflate(2)
            assertEquals(8, inflated.left, "inflate left")
            assertEquals(22, inflated.right, "inflate right")
            val deflated = r.deflate(2)
            assertEquals(12, deflated.left, "deflate left")
        }

        ohosComputationTest("unit.intrect_intersect_overlaps", "UnitTests") {
            val a = IntRect(0, 0, 10, 10)
            val b = IntRect(5, 5, 15, 15)
            val inter = a.intersect(b)
            assertEquals(5, inter.left, "inter left")
            assertEquals(5, inter.top, "inter top")
            assertEquals(10, inter.right, "inter right")
            assertEquals(10, inter.bottom, "inter bottom")
            assert(a.overlaps(b)) { "a overlaps b" }
            assert(!a.overlaps(IntRect(20, 20, 30, 30))) { "no overlap far" }
            assert(!a.overlaps(IntRect(10, 0, 20, 10))) { "touching edge — no overlap" }
        }

        ohosComputationTest("unit.intrect_contains", "UnitTests") {
            val r = IntRect(0, 0, 10, 10)
            assert(r.contains(IntOffset(0, 0))) { "top-left inclusive" }
            assert(r.contains(IntOffset(9, 9))) { "inside" }
            assert(!r.contains(IntOffset(10, 5))) { "right edge exclusive" }
            assert(!r.contains(IntOffset(5, 10))) { "bottom edge exclusive" }
        }

        ohosComputationTest("unit.intrect_toRect_lerp", "UnitTests") {
            val ir = IntRect(1, 2, 3, 4)
            val r = ir.toRect()
            assertFloatEquals(1f, r.left, "toRect left")
            assertFloatEquals(2f, r.top, "toRect top")
            assertFloatEquals(3f, r.right, "toRect right")
            assertFloatEquals(4f, r.bottom, "toRect bottom")
            // Rect.roundToIntRect
            val rounded = Rect(1.4f, 2.4f, 3.6f, 4.6f).roundToIntRect()
            assertEquals(1, rounded.left, "roundToIntRect left")
            assertEquals(2, rounded.top, "roundToIntRect top")
            assertEquals(4, rounded.right, "roundToIntRect right")
            assertEquals(5, rounded.bottom, "roundToIntRect bottom")
            // lerp
            val start = IntRect(0, 0, 10, 10)
            val stop = IntRect(10, 10, 20, 20)
            val atHalf = lerp(start, stop, 0.5f)
            assertEquals(5, atHalf.left, "lerp left")
            assertEquals(15, atHalf.right, "lerp right")
        }

        ohosComputationTest("unit.intrect_isempty_dimensions", "UnitTests") {
            assert(IntRect.Zero.isEmpty) { "Zero isEmpty" }
            assert(IntRect(5, 5, 5, 5).isEmpty) { "zero-width empty" }
            assert(!IntRect(0, 0, 1, 1).isEmpty) { "non-empty" }
            val r = IntRect(0, 0, 3, 5)
            assertEquals(3, r.minDimension, "minDimension")
            assertEquals(5, r.maxDimension, "maxDimension")
        }

        ohosComputationTest("unit.upstream_intrect_edges_and_lerp", "UnitTests") {
            val rect = IntRect(100, 10, 200, 300)
            assertEquals(100, rect.left, "left")
            assertEquals(10, rect.top, "top")
            assertEquals(200, rect.right, "right")
            assertEquals(300, rect.bottom, "bottom")
            assertEquals(IntOffset(100, 10), rect.topLeft, "topLeft")
            assertEquals(IntOffset(200, 300), rect.bottomRight, "bottomRight")
            assertEquals(IntSize(100, 290), rect.size, "size")

            val start = IntRect(0, 0, 100, 100)
            val stop = IntRect(50, 50, 200, 200)
            assertEquals(IntRect(25, 25, 150, 150), lerp(start, stop, 0.5f), "lerp half")
            assertEquals(Rect(25f, 25f, 150f, 150f), IntRect(25, 25, 150, 150).toRect(), "toRect")
        }
    }

    // ---- DpOffset ----

    private fun registerDpOffsetTests() {
        ohosComputationTest("unit.dpoffset_construct_accessors", "UnitTests") {
            val o = DpOffset(3.dp, 4.dp)
            assertFloatEquals(3f, o.x.value, "x")
            assertFloatEquals(4f, o.y.value, "y")
            val copy = o.copy(y = 10.dp)
            assertFloatEquals(3f, copy.x.value, "copy x")
            assertFloatEquals(10f, copy.y.value, "copy y")
            assertEquals(DpOffset(0.dp, 0.dp), DpOffset.Zero, "Zero equals")
        }

        ohosComputationTest("unit.dpoffset_arithmetic", "UnitTests") {
            val a = DpOffset(1.dp, 2.dp)
            val b = DpOffset(3.dp, 4.dp)
            val sum = a + b
            assertFloatEquals(4f, sum.x.value, "plus x")
            assertFloatEquals(6f, sum.y.value, "plus y")
            val diff = b - a
            assertFloatEquals(2f, diff.x.value, "minus x")
            assertFloatEquals(2f, diff.y.value, "minus y")
        }

        ohosComputationTest("unit.dpoffset_specified_lerp", "UnitTests") {
            assert(DpOffset(1.dp, 1.dp).isSpecified) { "normal specified" }
            assert(DpOffset.Unspecified.isUnspecified) { "Unspecified" }
            assert(!DpOffset.Unspecified.isSpecified) { "Unspecified not specified" }
            val start = DpOffset(0.dp, 0.dp)
            val stop = DpOffset(10.dp, 20.dp)
            val atHalf = lerp(start, stop, 0.5f)
            assertFloatEquals(5f, atHalf.x.value, "lerp x")
            assertFloatEquals(10f, atHalf.y.value, "lerp y")
        }

        ohosComputationTest("unit.upstream_dpOffset_lerp_takeOrElse_toString", "UnitTests") {
            val a = DpOffset(3.dp, 10.dp)
            val b = DpOffset(5.dp, 8.dp)
            assertEquals(DpOffset(4.dp, 9.dp), lerp(a, b, 0.5f), "lerp half")
            assertEquals(a, lerp(a, b, 0f), "lerp start")
            assertEquals(b, lerp(a, b, 1f), "lerp stop")
            assert(DpOffset(1.dp, 1.dp).takeOrElse { DpOffset.Unspecified }.isSpecified) {
                "Specified value should be kept"
            }
            assert(DpOffset.Unspecified.takeOrElse { DpOffset(1.dp, 1.dp) }.isSpecified) {
                "Unspecified value should use fallback"
            }
            assertEquals("(1.0.dp, 1.0.dp)", DpOffset(1.dp, 1.dp).toString(), "toString specified")
            assertEquals("DpOffset.Unspecified", DpOffset.Unspecified.toString(), "toString unspecified")
        }
    }

    // ---- DpSize ----

    private fun registerDpSizeTests() {
        ohosComputationTest("unit.dpsize_construct_accessors", "UnitTests") {
            val s = DpSize(3.dp, 4.dp)
            assertFloatEquals(3f, s.width.value, "width")
            assertFloatEquals(4f, s.height.value, "height")
            val (w, h) = s
            assertFloatEquals(3f, w.value, "component1")
            assertFloatEquals(4f, h.value, "component2")
            val copy = s.copy(height = 10.dp)
            assertFloatEquals(3f, copy.width.value, "copy width")
            assertFloatEquals(10f, copy.height.value, "copy height")
            assertEquals(DpSize(0.dp, 0.dp), DpSize.Zero, "Zero equals")
        }

        ohosComputationTest("unit.dpsize_arithmetic", "UnitTests") {
            val a = DpSize(2.dp, 4.dp)
            val b = DpSize(3.dp, 1.dp)
            val sum = a + b
            assertFloatEquals(5f, sum.width.value, "plus width")
            assertFloatEquals(5f, sum.height.value, "plus height")
            val diff = a - b
            assertFloatEquals(-1f, diff.width.value, "minus width")
            assertFloatEquals(3f, diff.height.value, "minus height")
            val scaled = a * 3f
            assertFloatEquals(6f, scaled.width.value, "times Float width")
            assertFloatEquals(1f, (a / 2f).width.value, "div Float width")
            val intScaled = a * 3
            assertFloatEquals(6f, intScaled.width.value, "times Int width")
            val intDiv = a / 2
            assertFloatEquals(1f, intDiv.width.value, "div Int width")
        }

        ohosComputationTest("unit.dpsize_center_specified_lerp", "UnitTests") {
            val s = DpSize(10.dp, 20.dp)
            assertFloatEquals(5f, s.center.x.value, "center.x")
            assertFloatEquals(10f, s.center.y.value, "center.y")
            assert(s.isSpecified) { "normal specified" }
            assert(DpSize.Unspecified.isUnspecified) { "Unspecified" }
            val start = DpSize(0.dp, 0.dp)
            val stop = DpSize(10.dp, 20.dp)
            val atHalf = lerp(start, stop, 0.5f)
            assertFloatEquals(5f, atHalf.width.value, "lerp width")
            assertFloatEquals(10f, atHalf.height.value, "lerp height")
        }

        ohosComputationTest("unit.upstream_dpSize_arithmetic_lerp_toString", "UnitTests") {
            assertEquals(DpSize(10.dp, 10.dp), DpSize(2.dp, 2.dp) * 5, "times Int")
            assertEquals(DpSize(10.dp, 10.dp), DpSize(2.dp, 2.dp) * 5f, "times Float")
            assertEquals(DpSize(10.dp, 10.dp), DpSize(40.dp, 40.dp) / 4, "div Int")
            assertEquals(DpSize(10.dp, 10.dp), DpSize(40.dp, 40.dp) / 4f, "div Float")
            assertEquals(DpOffset(5.dp, 10.dp), DpSize(10.dp, 20.dp).center, "center")
            assertEquals(DpSize(0.dp, 0.dp), lerp(DpSize(-10.dp, -5.dp), DpSize(10.dp, 5.dp), 0.5f), "lerp half")
            assert(DpSize.Unspecified.takeOrElse { DpSize(1.dp, 1.dp) }.isSpecified) {
                "Unspecified value should use fallback"
            }
            assertEquals("1.0.dp x 1.0.dp", DpSize(1.dp, 1.dp).toString(), "toString specified")
            assertEquals("DpSize.Unspecified", DpSize.Unspecified.toString(), "toString unspecified")
        }
    }

    // ---- Velocity ----

    private fun registerVelocityTests() {
        ohosComputationTest("unit.velocity_construct_accessors", "UnitTests") {
            val v = Velocity(3f, 4f)
            assertFloatEquals(3f, v.x, "x")
            assertFloatEquals(4f, v.y, "y")
            val (x, y) = v
            assertFloatEquals(3f, x, "component1")
            assertFloatEquals(4f, y, "component2")
            val copy = v.copy(y = 10f)
            assertFloatEquals(3f, copy.x, "copy x")
            assertFloatEquals(10f, copy.y, "copy y")
            assertEquals(Velocity(0f, 0f), Velocity.Zero, "Zero equals")
        }

        ohosComputationTest("unit.velocity_arithmetic", "UnitTests") {
            val a = Velocity(1f, 2f)
            val b = Velocity(3f, 4f)
            val sum = a + b
            assertFloatEquals(4f, sum.x, "plus x")
            assertFloatEquals(6f, sum.y, "plus y")
            val diff = b - a
            assertFloatEquals(2f, diff.x, "minus x")
            assertFloatEquals(2f, diff.y, "minus y")
            val neg = -a
            assertFloatEquals(-1f, neg.x, "unaryMinus x")
            val scaled = a * 2f
            assertFloatEquals(2f, scaled.x, "times x")
            val divided = b / 2f
            assertFloatEquals(1.5f, divided.x, "div x")
            assertFloatEquals(2f, divided.y, "div y")
        }

        ohosComputationTest("unit.upstream_velocity_arithmetic", "UnitTests") {
            val velocity1 = Velocity(3f, -7f)
            val velocity2 = Velocity(5f, 13f)
            assertEquals(Velocity(-3f, 7f), -velocity1, "unary minus")
            assertEquals(Velocity(8f, 6f), velocity2 + velocity1, "plus")
            assertEquals(Velocity(-2f, -20f), velocity1 - velocity2, "minus")
            assertEquals(Velocity(0.3f, -0.7f), velocity1 / 10f, "div")
            assertEquals(Velocity(30f, -70f), velocity1 * 10f, "times")
            assertEquals(Velocity(0f, -1f), velocity1 % 3f, "rem")
        }
    }

    // ---- Assertion helpers ----

    private fun assertEquals(expected: Int, actual: Int, label: String) {
        if (expected != actual) throw AssertionError("$label: expected=$expected, actual=$actual")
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
