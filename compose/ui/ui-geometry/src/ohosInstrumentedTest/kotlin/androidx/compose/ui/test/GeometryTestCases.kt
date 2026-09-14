/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.test

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.MutableRect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.boundingRect
import androidx.compose.ui.geometry.center
import androidx.compose.ui.geometry.isCircle
import androidx.compose.ui.geometry.isEmpty
import androidx.compose.ui.geometry.isEllipse
import androidx.compose.ui.geometry.isFinite
import androidx.compose.ui.geometry.isRect
import androidx.compose.ui.geometry.isSimple
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.geometry.isUnspecified
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.geometry.translate
import androidx.compose.ui.geometry.toRect

/**
 * OHOS instrumented computation tests for [androidx.compose.ui.geometry] data classes.
 *
 * Covers Rect / Offset / Size / MutableRect / RoundRect / CornerRadius construction,
 * accessors, arithmetic, contains / intersect / translate / inflate / lerp boundary cases.
 * Pure Kotlin — no platform rendering involved.
 */
@OptIn(kotlin.experimental.ExperimentalNativeApi::class)
object GeometryTestCases {

    fun registerAll() {
        registerRectTests()
        registerOffsetTests()
        registerSizeTests()
        registerMutableRectTests()
        registerRoundRectTests()
        registerCornerRadiusTests()
    }

    // ---- Rect ----

    private fun registerRectTests() {
        ohosComputationTest("geometry.rect_construct_and_accessors", "GeometryTests") {
            val r = Rect(1f, 2f, 5f, 10f)
            assertFloatEquals(1f, r.left, "left")
            assertFloatEquals(2f, r.top, "top")
            assertFloatEquals(5f, r.right, "right")
            assertFloatEquals(10f, r.bottom, "bottom")
            assertFloatEquals(4f, r.width, "width")
            assertFloatEquals(8f, r.height, "height")
            assertFloatEquals(4f, r.size.width, "size.width")
            assertFloatEquals(8f, r.size.height, "size.height")
            assertFloatEquals(1f, r.topLeft.x, "topLeft.x")
            assertFloatEquals(2f, r.topLeft.y, "topLeft.y")
            assertFloatEquals(5f, r.bottomRight.x, "bottomRight.x")
            assertFloatEquals(10f, r.bottomRight.y, "bottomRight.y")
            assertFloatEquals(3f, r.center.x, "center.x") // 1 + 4/2
            assertFloatEquals(6f, r.center.y, "center.y") // 2 + 8/2
        }

        ohosComputationTest("geometry.rect_construct_from_offset_size", "GeometryTests") {
            val r = Rect(Offset(1f, 2f), Size(3f, 4f))
            assertFloatEquals(1f, r.left, "left")
            assertFloatEquals(2f, r.top, "top")
            assertFloatEquals(4f, r.right, "right") // 1 + 3
            assertFloatEquals(6f, r.bottom, "bottom") // 2 + 4
        }

        ohosComputationTest("geometry.rect_contains", "GeometryTests") {
            val r = Rect(0f, 0f, 10f, 10f)
            assert(r.contains(Offset(0f, 0f))) { "top-left inclusive" }
            assert(r.contains(Offset(9.9f, 9.9f))) { "inside" }
            assert(!r.contains(Offset(10f, 5f))) { "right edge exclusive" }
            assert(!r.contains(Offset(5f, 10f))) { "bottom edge exclusive" }
            assert(!r.contains(Offset(-1f, 5f))) { "outside left" }
        }

        ohosComputationTest("geometry.rect_intersect", "GeometryTests") {
            val a = Rect(0f, 0f, 10f, 10f)
            val b = Rect(5f, 5f, 15f, 15f)
            val inter = a.intersect(b)
            assertFloatEquals(5f, inter.left, "inter.left")
            assertFloatEquals(5f, inter.top, "inter.top")
            assertFloatEquals(10f, inter.right, "inter.right")
            assertFloatEquals(10f, inter.bottom, "inter.bottom")

            // Non-overlapping intersection yields negative width/height
            val c = Rect(0f, 0f, 1f, 1f)
            val d = Rect(5f, 5f, 6f, 6f)
            val empty = c.intersect(d)
            assert(empty.isEmpty) { "non-overlapping intersect should be empty" }
        }

        ohosComputationTest("geometry.rect_translate_inflate_deflate", "GeometryTests") {
            val r = Rect(10f, 10f, 20f, 20f)
            val t = r.translate(Offset(5f, -5f))
            assertFloatEquals(15f, t.left, "translate left")
            assertFloatEquals(5f, t.top, "translate top")
            assertFloatEquals(25f, t.right, "translate right")
            assertFloatEquals(15f, t.bottom, "translate bottom")

            val t2 = r.translate(1f, 2f)
            assertFloatEquals(11f, t2.left, "translate xy left")

            val inflated = r.inflate(2f)
            assertFloatEquals(8f, inflated.left, "inflate left")
            assertFloatEquals(22f, inflated.right, "inflate right")
            assertFloatEquals(8f, inflated.top, "inflate top")
            assertFloatEquals(22f, inflated.bottom, "inflate bottom")

            val deflated = r.deflate(2f)
            assertFloatEquals(12f, deflated.left, "deflate left")
            assertFloatEquals(18f, deflated.right, "deflate right")
        }

        ohosComputationTest("geometry.rect_overlaps", "GeometryTests") {
            val a = Rect(0f, 0f, 10f, 10f)
            assert(a.overlaps(Rect(5f, 5f, 15f, 15f))) { "overlapping" }
            assert(!a.overlaps(Rect(10f, 0f, 20f, 10f))) { "touching right edge — no overlap" }
            assert(!a.overlaps(Rect(20f, 20f, 30f, 30f))) { "far apart" }
        }

        ohosComputationTest("geometry.rect_lerp", "GeometryTests") {
            val start = Rect(0f, 0f, 10f, 10f)
            val stop = Rect(10f, 10f, 20f, 20f)
            val at0 = lerp(start, stop, 0f)
            val at1 = lerp(start, stop, 1f)
            val atHalf = lerp(start, stop, 0.5f)
            assertFloatEquals(0f, at0.left, "lerp 0 left")
            assertFloatEquals(10f, at1.left, "lerp 1 left")
            assertFloatEquals(5f, atHalf.left, "lerp 0.5 left")
            assertFloatEquals(5f, atHalf.top, "lerp 0.5 top")
            assertFloatEquals(15f, atHalf.right, "lerp 0.5 right")
            assertFloatEquals(15f, atHalf.bottom, "lerp 0.5 bottom")
        }

        ohosComputationTest("geometry.rect_zero_empty_finite", "GeometryTests") {
            val z = Rect.Zero
            assert(z.isEmpty) { "Rect.Zero is empty" }
            assertFloatEquals(0f, z.width, "zero width")
            assertFloatEquals(0f, z.height, "zero height")

            val inf = Rect(
                Float.POSITIVE_INFINITY, 0f, 0f, 0f
            )
            assert(inf.isInfinite) { "rect with +inf should be infinite" }
            assert(!inf.isFinite) { "rect with +inf not finite" }

            val finite = Rect(0f, 0f, 1f, 1f)
            assert(finite.isFinite) { "finite rect" }
            assert(!finite.isEmpty) { "non-empty rect" }
        }

        ohosComputationTest("geometry.rect_dimensions", "GeometryTests") {
            val r = Rect(0f, 0f, 3f, 5f)
            assertFloatEquals(3f, r.minDimension, "minDimension")
            assertFloatEquals(5f, r.maxDimension, "maxDimension")

            val neg = Rect(0f, 0f, -3f, -5f)
            assertFloatEquals(3f, neg.minDimension, "neg minDimension (abs)")
            assertFloatEquals(5f, neg.maxDimension, "neg maxDimension (abs)")
        }
    }

    // ---- Offset ----

    private fun registerOffsetTests() {
        ohosComputationTest("geometry.offset_construct_and_accessors", "GeometryTests") {
            val o = Offset(3f, 4f)
            assertFloatEquals(3f, o.x, "x")
            assertFloatEquals(4f, o.y, "y")
            val (x, y) = o
            assertFloatEquals(3f, x, "component1")
            assertFloatEquals(4f, y, "component2")
            val c = o.copy(y = 10f)
            assertFloatEquals(3f, c.x, "copy x")
            assertFloatEquals(10f, c.y, "copy y")
        }

        ohosComputationTest("geometry.offset_arithmetic", "GeometryTests") {
            val a = Offset(1f, 2f)
            val b = Offset(3f, 4f)
            val sum = a + b
            assertFloatEquals(4f, sum.x, "plus x")
            assertFloatEquals(6f, sum.y, "plus y")
            val diff = b - a
            assertFloatEquals(2f, diff.x, "minus x")
            assertFloatEquals(2f, diff.y, "minus y")
            val neg = -a
            assertFloatEquals(-1f, neg.x, "unaryMinus x")
            assertFloatEquals(-2f, neg.y, "unaryMinus y")
            val scaled = a * 2f
            assertFloatEquals(2f, scaled.x, "times x")
            assertFloatEquals(4f, scaled.y, "times y")
            val divided = b / 2f
            assertFloatEquals(1.5f, divided.x, "div x")
            assertFloatEquals(2f, divided.y, "div y")
        }

        ohosComputationTest("geometry.offset_distance", "GeometryTests") {
            val o = Offset(3f, 4f)
            assertFloatEquals(25f, o.getDistanceSquared(), "distance squared")
            assertFloatEquals(5f, o.getDistance(), "distance")
        }

        ohosComputationTest("geometry.offset_lerp", "GeometryTests") {
            val start = Offset(0f, 0f)
            val stop = Offset(10f, 20f)
            val atHalf = lerp(start, stop, 0.5f)
            assertFloatEquals(5f, atHalf.x, "lerp x")
            assertFloatEquals(10f, atHalf.y, "lerp y")
            val at0 = lerp(start, stop, 0f)
            assertFloatEquals(0f, at0.x, "lerp 0 x")
        }

        ohosComputationTest("geometry.offset_zero_infinite_specified", "GeometryTests") {
            val z = Offset.Zero
            assertFloatEquals(0f, z.x, "zero x")
            assertFloatEquals(0f, z.y, "zero y")
            assert(z.isFinite) { "Zero is finite" }
            assert(z.isSpecified) { "Zero is specified" }

            val inf = Offset.Infinite
            assert(!inf.isFinite) { "Infinite not finite" }
            assert(inf.isSpecified) { "Infinite still specified" }

            val unspec = Offset.Unspecified
            assert(unspec.isUnspecified) { "Unspecified isUnspecified" }
            assert(!unspec.isSpecified) { "Unspecified not specified" }
        }

        ohosComputationTest("geometry.offset_isValid", "GeometryTests") {
            assert(Offset(1f, 1f).isValid()) { "finite valid" }
            assert(Offset.Infinite.isValid()) { "infinite valid" }
            // NaN components are not valid
            val nan = Offset(Float.NaN, 0f)
            assert(!nan.isValid()) { "NaN invalid" }
        }
    }

    // ---- Size ----

    private fun registerSizeTests() {
        ohosComputationTest("geometry.size_construct_and_accessors", "GeometryTests") {
            val s = Size(3f, 4f)
            assertFloatEquals(3f, s.width, "width")
            assertFloatEquals(4f, s.height, "height")
            val (w, h) = s
            assertFloatEquals(3f, w, "component1")
            assertFloatEquals(4f, h, "component2")
        }

        ohosComputationTest("geometry.size_arithmetic", "GeometryTests") {
            val s = Size(2f, 4f)
            val scaled = s * 3f
            assertFloatEquals(6f, scaled.width, "times width")
            assertFloatEquals(12f, scaled.height, "times height")
            val divided = s / 2f
            assertFloatEquals(1f, divided.width, "div width")
            assertFloatEquals(2f, divided.height, "div height")
        }

        ohosComputationTest("geometry.size_dimensions", "GeometryTests") {
            val s = Size(3f, 5f)
            assertFloatEquals(3f, s.minDimension, "minDimension")
            assertFloatEquals(5f, s.maxDimension, "maxDimension")
            val neg = Size(-3f, -5f)
            assertFloatEquals(3f, neg.minDimension, "neg minDimension (abs)")
            assertFloatEquals(5f, neg.maxDimension, "neg maxDimension (abs)")
        }

        ohosComputationTest("geometry.size_isempty_center_toRect", "GeometryTests") {
            assert(Size.Zero.isEmpty()) { "Zero is empty" }
            assert(Size(-1f, 1f).isEmpty()) { "negative width empty" }
            assert(!Size(1f, 1f).isEmpty()) { "positive not empty" }

            val s = Size(10f, 20f)
            assertFloatEquals(5f, s.center.x, "center.x")
            assertFloatEquals(10f, s.center.y, "center.y")

            val r = s.toRect()
            assertFloatEquals(0f, r.left, "toRect left")
            assertFloatEquals(0f, r.top, "toRect top")
            assertFloatEquals(10f, r.right, "toRect right")
            assertFloatEquals(20f, r.bottom, "toRect bottom")
        }

        ohosComputationTest("geometry.size_specified", "GeometryTests") {
            assert(Size(1f, 1f).isSpecified) { "normal size specified" }
            assert(!Size.Unspecified.isSpecified) { "Unspecified not specified" }
            assert(Size.Unspecified.isUnspecified) { "Unspecified isUnspecified" }
            assert(Size.Unspecified.isEmpty()) { "Unspecified treated as empty" }
        }

        ohosComputationTest("geometry.size_lerp", "GeometryTests") {
            val start = Size(0f, 0f)
            val stop = Size(10f, 20f)
            val atHalf = lerp(start, stop, 0.5f)
            assertFloatEquals(5f, atHalf.width, "lerp width")
            assertFloatEquals(10f, atHalf.height, "lerp height")
        }
    }

    // ---- MutableRect ----

    private fun registerMutableRectTests() {
        ohosComputationTest("geometry.mutablerect_construct_and_set", "GeometryTests") {
            val r = MutableRect(1f, 2f, 3f, 4f)
            assertFloatEquals(2f, r.width, "width")
            assertFloatEquals(2f, r.height, "height")
            r.set(0f, 0f, 10f, 10f)
            assertFloatEquals(10f, r.width, "set width")
            assertFloatEquals(10f, r.height, "set height")
        }

        ohosComputationTest("geometry.mutablerect_translate_inflate", "GeometryTests") {
            val r = MutableRect(10f, 10f, 20f, 20f)
            r.translate(5f, -5f)
            assertFloatEquals(15f, r.left, "translate left")
            assertFloatEquals(5f, r.top, "translate top")
            assertFloatEquals(25f, r.right, "translate right")
            assertFloatEquals(15f, r.bottom, "translate bottom")

            r.inflate(2f)
            assertFloatEquals(13f, r.left, "inflate left")
            assertFloatEquals(27f, r.right, "inflate right")

            r.deflate(1f)
            assertFloatEquals(14f, r.left, "deflate left")
            assertFloatEquals(26f, r.right, "deflate right")
        }

        ohosComputationTest("geometry.mutablerect_intersect", "GeometryTests") {
            val r = MutableRect(0f, 0f, 10f, 10f)
            r.intersect(5f, 5f, 15f, 15f)
            assertFloatEquals(5f, r.left, "intersect left")
            assertFloatEquals(5f, r.top, "intersect top")
            assertFloatEquals(10f, r.right, "intersect right")
            assertFloatEquals(10f, r.bottom, "intersect bottom")
        }

        ohosComputationTest("geometry.mutablerect_contains_overlaps", "GeometryTests") {
            val r = MutableRect(0f, 0f, 10f, 10f)
            assert(r.contains(Offset(0f, 0f))) { "top-left inclusive" }
            assert(!r.contains(Offset(10f, 10f))) { "bottom-right exclusive" }
            assert(r.overlaps(Rect(5f, 5f, 15f, 15f))) { "overlaps Rect" }
            assert(!r.overlaps(Rect(20f, 20f, 30f, 30f))) { "no overlap" }
            val other = MutableRect(5f, 5f, 15f, 15f)
            assert(r.overlaps(other)) { "overlaps MutableRect" }
        }

        ohosComputationTest("geometry.mutablerect_toRect", "GeometryTests") {
            val mr = MutableRect(1f, 2f, 3f, 4f)
            val r = mr.toRect()
            assertFloatEquals(1f, r.left, "toRect left")
            assertFloatEquals(2f, r.top, "toRect top")
            assertFloatEquals(3f, r.right, "toRect right")
            assertFloatEquals(4f, r.bottom, "toRect bottom")
        }
    }

    // ---- RoundRect ----

    private fun registerRoundRectTests() {
        ohosComputationTest("geometry.roundrect_construct_width_height", "GeometryTests") {
            val rr = RoundRect(0f, 0f, 10f, 10f, CornerRadius(2f, 3f))
            assertFloatEquals(10f, rr.width, "width")
            assertFloatEquals(10f, rr.height, "height")
            assertFloatEquals(2f, rr.topLeftCornerRadius.x, "tl.x")
            assertFloatEquals(3f, rr.topLeftCornerRadius.y, "tl.y")
            assertFloatEquals(2f, rr.topRightCornerRadius.x, "tr.x")
        }

        ohosComputationTest("geometry.roundrect_bounding_rect", "GeometryTests") {
            val rr = RoundRect(0f, 0f, 10f, 10f, CornerRadius(2f, 2f))
            val bb = rr.boundingRect
            assertFloatEquals(0f, bb.left, "bounding left")
            assertFloatEquals(10f, bb.right, "bounding right")
            assertFloatEquals(0f, bb.top, "bounding top")
            assertFloatEquals(10f, bb.bottom, "bounding bottom")
        }

        ohosComputationTest("geometry.roundrect_isRect_isEmpty", "GeometryTests") {
            val plain = RoundRect(0f, 0f, 10f, 10f)
            assert(plain.isRect) { "zero radii isRect" }
            assert(!plain.isEmpty) { "non-empty" }

            val rr = RoundRect(0f, 0f, 10f, 10f, CornerRadius(2f, 2f))
            assert(!rr.isRect) { "with radii not isRect" }

            val empty = RoundRect(5f, 5f, 5f, 5f)
            assert(empty.isEmpty) { "zero-width empty" }
        }

        ohosComputationTest("geometry.roundrect_isCircle_isEllipse_isSimple", "GeometryTests") {
            // Circle: equal width/height and all radii equal & width <= 2*r
            val circle = RoundRect(0f, 0f, 10f, 10f, CornerRadius(5f, 5f))
            assert(circle.isEllipse) { "circle isEllipse" }
            assert(circle.isCircle) { "circle isCircle" }
            assert(circle.isSimple) { "circle isSimple" }

            val rect = RoundRect(0f, 0f, 10f, 10f)
            assert(!rect.isCircle) { "plain rect not circle" }
            assert(rect.isSimple) { "plain rect isSimple (zero radii, circular)" }
        }

        ohosComputationTest("geometry.roundrect_contains", "GeometryTests") {
            val rr = RoundRect(0f, 0f, 10f, 10f, CornerRadius(2f, 2f))
            // Center is inside
            assert(rr.contains(Offset(5f, 5f))) { "center inside" }
            // Outside bounding box
            assert(!rr.contains(Offset(-1f, 5f))) { "outside left" }
            assert(!rr.contains(Offset(5f, 11f))) { "outside bottom" }
            // Top-left inside bounding box but within corner curve — outside the rounded corner
            // depends on scaled radii; just check a clearly-inside point near top-left
            assert(rr.contains(Offset(2.5f, 2.5f))) { "just inside corner curve" }
        }

        ohosComputationTest("geometry.roundrect_translate", "GeometryTests") {
            val rr = RoundRect(0f, 0f, 10f, 10f, CornerRadius(2f, 2f))
            val t = rr.translate(Offset(5f, 5f))
            assertFloatEquals(5f, t.left, "translate left")
            assertFloatEquals(5f, t.top, "translate top")
            assertFloatEquals(15f, t.right, "translate right")
            assertFloatEquals(15f, t.bottom, "translate bottom")
            // Radii preserved
            assertFloatEquals(2f, t.topLeftCornerRadius.x, "translate tl.x")
        }

        ohosComputationTest("geometry.roundrect_lerp", "GeometryTests") {
            val start = RoundRect(0f, 0f, 10f, 10f, CornerRadius(0f, 0f))
            val stop = RoundRect(10f, 10f, 20f, 20f, CornerRadius(4f, 4f))
            val atHalf = lerp(start, stop, 0.5f)
            assertFloatEquals(5f, atHalf.left, "lerp left")
            assertFloatEquals(5f, atHalf.top, "lerp top")
            assertFloatEquals(15f, atHalf.right, "lerp right")
            assertFloatEquals(2f, atHalf.topLeftCornerRadius.x, "lerp tl.x")
        }
    }

    // ---- CornerRadius ----

    private fun registerCornerRadiusTests() {
        ohosComputationTest("geometry.cornerradius_construct", "GeometryTests") {
            val r = CornerRadius(3f, 4f)
            assertFloatEquals(3f, r.x, "x")
            assertFloatEquals(4f, r.y, "y")
            val (x, y) = r
            assertFloatEquals(3f, x, "component1")
            assertFloatEquals(4f, y, "component2")
            val copy = r.copy(x = 10f)
            assertFloatEquals(10f, copy.x, "copy x")
            assertFloatEquals(4f, copy.y, "copy y")
        }

        ohosComputationTest("geometry.cornerradius_isZero_isCircular", "GeometryTests") {
            assert(CornerRadius.Zero.isZero()) { "Zero isZero" }
            assert(!CornerRadius(1f, 1f).isZero()) { "non-zero not isZero" }
            assert(CornerRadius(2f, 2f).isCircular()) { "equal x/y isCircular" }
            assert(!CornerRadius(2f, 3f).isCircular()) { "unequal not isCircular" }
        }

        ohosComputationTest("geometry.cornerradius_arithmetic", "GeometryTests") {
            val a = CornerRadius(1f, 2f)
            val b = CornerRadius(3f, 4f)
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
            assertFloatEquals(4f, scaled.y, "times y")
            val divided = b / 2f
            assertFloatEquals(1.5f, divided.x, "div x")
            assertFloatEquals(2f, divided.y, "div y")
        }

        ohosComputationTest("geometry.cornerradius_lerp", "GeometryTests") {
            val start = CornerRadius(0f, 0f)
            val stop = CornerRadius(10f, 20f)
            val atHalf = lerp(start, stop, 0.5f)
            assertFloatEquals(5f, atHalf.x, "lerp x")
            assertFloatEquals(10f, atHalf.y, "lerp y")
        }
    }

    // ---- Assertion helpers ----

    private fun assertFloatEquals(expected: Float, actual: Float, label: String) {
        // Use strict equality for exact integer-derived values, with a small epsilon for
        // floating-point arithmetic results.
        val eps = 1e-5f
        if (kotlin.math.abs(expected - actual) > eps) {
            throw AssertionError("$label: expected=$expected, actual=$actual")
        }
    }
}
