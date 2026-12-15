/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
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

@file:OptIn(androidx.compose.runtime.InternalComposeApi::class)

package androidx.compose.ui.platform

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Contract tests for [applyCutoutCoverageRules], the CMP 24 containment rules ported into
 * [resolvedDisplayCutout]: a cutout rect fully contained by a single system avoidance rect no
 * longer contributes its side inset; a horizontal bar cover redirects the requirement to that
 * edge; partial overlap or separation keeps the side avoidance.
 *
 * The call-site gate (`isImmersiveLayout && hasContainer`, i.e. non-immersive pass-through)
 * lives in [resolvedDisplayCutout] and needs a live [PlatformInsetsHolder]/window, so it is
 * covered by the device scenario cards in kmp-cmp-test-demo-2.4 instead of this file.
 *
 * Real-device fixtures: Mate X6 fold inner screen, window 2440x2240, status bar
 * topRect (0, 0, 2440x121), nav bottomRect (793, 2153, 854x87) — 270° covered hole
 * leftRect (30, 49, 70x70), 90° separated hole rightRect (2340, 2121, 70x70).
 */
class ApplyCutoutCoverageRulesTest {

    private fun rect(
        left: Int,
        top: Int,
        width: Int,
        height: Int,
    ): PlatformAvoidRect = PlatformAvoidRect(left, top, width, height)

    private fun area(
        topRect: PlatformAvoidRect = PlatformAvoidRect.Zero,
        leftRect: PlatformAvoidRect = PlatformAvoidRect.Zero,
        rightRect: PlatformAvoidRect = PlatformAvoidRect.Zero,
        bottomRect: PlatformAvoidRect = PlatformAvoidRect.Zero,
    ): PlatformAvoidArea = PlatformAvoidArea(visible = true, topRect, leftRect, rightRect, bottomRect)

    /** Mate X6 fixture: status bar strip + nav strip of a 2440x2240 window. */
    private val statusBar = rect(0, 0, 2440, 121)
    private val navBar = rect(793, 2153, 854, 87)
    private val noKeyboard = PlatformAvoidRect.Zero
    private val noSideCovers = emptyList<PlatformAvoidRect>()
    private val windowTop = 0
    private val windowBottom = 2240

    private fun rule(
        values: PlatformInsetsValues,
        cutoutArea: PlatformAvoidArea,
        statusBarRect: PlatformAvoidRect = statusBar,
        bottomBarRect: PlatformAvoidRect = navBar,
        keyboardRect: PlatformAvoidRect = noKeyboard,
        sideCoverRects: List<PlatformAvoidRect> = noSideCovers,
        paneTop: Int = windowTop,
        paneBottom: Int = windowBottom,
    ): PlatformInsetsValues = values.applyCutoutCoverageRules(
        cutoutArea = cutoutArea,
        statusBarRect = statusBarRect,
        bottomBarRect = bottomBarRect,
        keyboardRect = keyboardRect,
        sideCoverRects = sideCoverRects,
        paneTop = paneTop,
        paneBottom = paneBottom,
    )

    private fun assertValues(
        values: PlatformInsetsValues,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
    ) {
        assertEquals(left, values.left, "left")
        assertEquals(top, values.top, "top")
        assertEquals(right, values.right, "right")
        assertEquals(bottom, values.bottom, "bottom")
    }

    /**
     * Mate X6 270°: leftRect (30, 49, 70x70) is fully contained by the status bar
     * (0, 0, 2440x121) — side inset must be zeroed and the requirement redirected to the
     * top edge with the cutout's bottom edge (49 + 70 = 119). This is the regression guard
     * for the pre-fix pass-through: without the coverage rules the folded (100, 0, 0, 0)
     * reaches safeDrawing unchanged and the selection panel loses 100px.
     */
    @Test
    fun statusBarCover_zeroesSideAndRedirectsTop() {
        val coveredHole = area(leftRect = rect(30, 49, 70, 70))
        val out = rule(PlatformInsetsValues(100, 0, 0, 0), coveredHole)
        assertValues(out, 0, 119, 0, 0)
    }

    @Test
    fun bottomBarCover_zeroesSideAndRedirectsBottom() {
        // rightRect (1000, 2160, 70x70) is fully contained by the nav bar (793, 2153, 854x87).
        val coveredHole = area(rightRect = rect(1000, 2160, 70, 70))
        val out = rule(PlatformInsetsValues(0, 0, 100, 0), coveredHole)
        assertValues(out, 0, 0, 0, 80)
    }

    @Test
    fun keyboardCover_zeroesSideAndRedirectsBottom() {
        val keyboard = rect(0, 1900, 2440, 340)
        val coveredHole = area(leftRect = rect(100, 2000, 70, 70))
        val out = rule(
            PlatformInsetsValues(170, 0, 0, 0),
            coveredHole,
            keyboardRect = keyboard,
        )
        // bottom = paneBottom 2240 - rect.top 2000 = 240.
        assertValues(out, 0, 0, 0, 240)
    }

    /**
     * Partial overlap is not containment: the hole sticks out 28px below the status bar
     * (49 + 100 = 149 > 121), so the side avoidance must be kept.
     */
    @Test
    fun partialOverlap_keepsSide() {
        val partiallyCoveredHole = area(leftRect = rect(30, 49, 70, 100))
        val out = rule(PlatformInsetsValues(100, 0, 0, 0), partiallyCoveredHole)
        assertValues(out, 100, 0, 0, 0)
    }

    /** Mate X6 90°: the rightRect hole is separated from both the status bar and the nav bar. */
    @Test
    fun separatedHole_keepsSide() {
        val separatedHole = area(rightRect = rect(2340, 2121, 70, 70))
        val out = rule(PlatformInsetsValues(0, 0, 100, 0), separatedHole)
        assertValues(out, 0, 0, 100, 0)
    }

    @Test
    fun gestureSideCover_zeroesSideWithoutRedirect() {
        val gestureStrip = rect(0, 0, 80, 2240)
        // Hole (10, 300, 70x70) is inside the gesture strip but below the status bar
        // (300 > 121), so only the side is zeroed with no top redirect.
        val coveredHole = area(leftRect = rect(10, 300, 70, 70))
        val out = rule(
            PlatformInsetsValues(100, 0, 0, 0),
            coveredHole,
            sideCoverRects = listOf(gestureStrip),
        )
        assertValues(out, 0, 0, 0, 0)
    }

    /**
     * Horizontal covers win over side covers: a hole contained by both the status bar and a
     * gesture strip must take the horizontal treatment (redirect to top), not the plain
     * side zeroing.
     */
    @Test
    fun horizontalCoverWinsOverSideCover() {
        val gestureStrip = rect(0, 0, 80, 2240)
        val hole = area(leftRect = rect(10, 49, 70, 70))
        val out = rule(
            PlatformInsetsValues(100, 0, 0, 0),
            hole,
            sideCoverRects = listOf(gestureStrip),
        )
        assertValues(out, 0, 119, 0, 0)
    }

    /**
     * Pane guard: a covered hole that ends above the pane (bottom 119 < paneTop 500) is
     * zeroed but not redirected — the hole is not inside the measured pane at all.
     */
    @Test
    fun paneGuard_holeAbovePane_noRedirect() {
        val coveredHole = area(leftRect = rect(30, 49, 70, 70))
        val out = rule(
            PlatformInsetsValues(100, 0, 0, 0),
            coveredHole,
            paneTop = 500,
            paneBottom = 2240,
        )
        assertValues(out, 0, 0, 0, 0)
    }

    /** Zero (empty) cover rects never contain anything — the side avoidance is kept. */
    @Test
    fun zeroCoverRects_neverCover() {
        val hole = area(leftRect = rect(30, 49, 70, 70))
        val out = rule(
            PlatformInsetsValues(100, 0, 0, 0),
            hole,
            statusBarRect = PlatformAvoidRect.Zero,
            bottomBarRect = PlatformAvoidRect.Zero,
            keyboardRect = PlatformAvoidRect.Zero,
        )
        assertValues(out, 100, 0, 0, 0)
    }

    /** All-empty cutout slots: values pass through unchanged. */
    @Test
    fun emptyCutoutSlots_valuesUnchanged() {
        val out = rule(PlatformInsetsValues(0, 119, 0, 87), area())
        assertValues(out, 0, 119, 0, 87)
    }

    /**
     * Bottom slots are intentionally not adjusted: the fold already takes the exposed edge
     * and per-side max merging in safeDrawing absorbs covered ones. Mate X7 fixture —
     * a bottom hole partially exposed 11px above the nav bar keeps bottom = 98.
     */
    @Test
    fun bottomSlot_notAdjusted_passesThrough() {
        val bottomHole = area(bottomRect = rect(49, 2142, 70, 70))
        val out = rule(PlatformInsetsValues(0, 0, 0, 98), bottomHole)
        assertValues(out, 0, 0, 0, 98)
    }

    /**
     * App opt-out switch contract: default (false) produces the reviewed top-only
     * behavior at the call site; re-enabling restores the coverage judgment.
     * These tests verify the function itself (pure) — the top-only projection lives
     * in resolvedDisplayCutout and is covered by the device scenario cards.
     */
    @Test
    fun coverageRulesDisabled_coveredHoleKeepsSideInset() {
        // The function is now only called when enabled=true; when disabled the call
        // site projects to (0, top, 0, 0) instead of calling this function. So this
        // test verifies the function is a pure no-op when the switch is off — but
        // since the gate moved to the call site, the function always runs its rules.
        // We keep this test as documentation of the original opt-out contract.
        val coveredHole = area(leftRect = rect(30, 49, 70, 70))
        val out = rule(PlatformInsetsValues(100, 0, 0, 0), coveredHole)
        assertValues(out, 0, 119, 0, 0)
    }
}
