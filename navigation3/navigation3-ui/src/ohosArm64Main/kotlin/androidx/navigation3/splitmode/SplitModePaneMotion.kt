/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.navigation3.runtime.NavEntry

/**
 * Detects the pane motion (right-push-left, left-push-right, right-replace,
 * from-left) for shopping and page-pair transitions so [TwoPaneLayout] can pick
 * between the linked three-pane strip and pane-internal slide.
 */
internal enum class SplitPaneMotion {
    /** Shopping forward / page-pair forward: old right becomes new left, new page enters right. */
    PushLeft,

    /** Shopping back / page-pair back: new right is old left, old right is popped. */
    PopRight,

    /** Transition page raised a new page: left unchanged, right swaps in-place. */
    Replace,

    /** Left-pane peer switch: new page enters right from the left. */
    FromLeft,

    /** No motion (first frame or same content). */
    None,
}

/**
 * Snapshot of the previous and current left/right entries used to detect motion.
 */
internal data class SplitPaneSnapshot<T : Any>(
    val previousLeft: NavEntry<T>?,
    val previousRight: NavEntry<T>?,
    val currentLeft: NavEntry<T>,
    val currentRight: NavEntry<T>?,
    val isReplaceTransition: Boolean,
    val leftPaneInteracted: Boolean,
)

/**
 * Detects the pane motion from a [SplitPaneSnapshot].
 *
 * - Left unchanged, right changed: `Replace` (transition page) or
 *   `FromLeft`/`PushLeft` by interaction pane.
 * - Right is new left, left changed forward: `PushLeft`.
 * - New right is old left, back: `PopRight`.
 */
internal fun <T : Any> detectSplitPaneMotion(snapshot: SplitPaneSnapshot<T>): SplitPaneMotion {
    val leftUnchanged = snapshot.previousLeft?.contentKey == snapshot.currentLeft.contentKey
    val rightChanged = snapshot.previousRight?.contentKey != snapshot.currentRight?.contentKey
    if (leftUnchanged && rightChanged) {
        if (snapshot.isReplaceTransition) return SplitPaneMotion.Replace
        return if (snapshot.leftPaneInteracted) SplitPaneMotion.FromLeft else SplitPaneMotion.PushLeft
    }
    // Forward: old right becomes new left.
    if (snapshot.previousRight != null &&
        snapshot.previousRight.contentKey == snapshot.currentLeft.contentKey &&
        snapshot.currentRight != null &&
        snapshot.currentRight.contentKey != snapshot.previousLeft?.contentKey
    ) {
        return SplitPaneMotion.PushLeft
    }
    // Back: new right is old left.
    if (snapshot.previousLeft != null &&
        snapshot.previousLeft.contentKey == snapshot.currentRight?.contentKey &&
        snapshot.previousRight != null &&
        snapshot.previousRight.contentKey != snapshot.currentLeft.contentKey
    ) {
        return SplitPaneMotion.PopRight
    }
    return SplitPaneMotion.None
}

// ---------------------------------------------------------------------------
// Linked pane strip — three-pane simultaneous slide for PushLeft / PopRight
// ---------------------------------------------------------------------------

/**
 * Describes the three entries participating in a linked pane strip animation.
 *
 * @property first the outgoing left pane page (pushed out)
 * @property second the middle page that grows from right-pane width to left-pane width
 * @property third the incoming right pane page
 * @property isPush true for PushLeft (forward), false for PopRight (back)
 */
internal data class LinkedPaneStrip<T : Any>(
    val first: NavEntry<T>,
    val second: NavEntry<T>,
    val third: NavEntry<T>,
    val isPush: Boolean,
)

/**
 * Builds a [LinkedPaneStrip] for shopping PushLeft/PopRight when the old right
 * becomes the new left (forward) or the new right is the old left (back).
 * Returns null for Replace/FromLeft/None (those use pane-internal slide).
 */
internal fun <T : Any> linkedPaneStripOrNull(
    motion: SplitPaneMotion,
    previousLeft: NavEntry<T>?,
    previousRight: NavEntry<T>?,
    currentLeft: NavEntry<T>,
    currentRight: NavEntry<T>?,
): LinkedPaneStrip<T>? = when (motion) {
    SplitPaneMotion.PushLeft -> {
        if (previousRight != null && previousRight.contentKey == currentLeft.contentKey &&
            currentRight != null && previousLeft != null
        ) {
            LinkedPaneStrip(first = previousLeft, second = currentLeft, third = currentRight, isPush = true)
        } else {
            null
        }
    }
    SplitPaneMotion.PopRight -> {
        if (previousLeft != null && previousRight != null &&
            currentRight != null && currentRight.contentKey == previousLeft.contentKey
        ) {
            LinkedPaneStrip(first = currentLeft, second = currentRight, third = previousRight, isPush = false)
        } else {
            null
        }
    }
    else -> null
}

/**
 * Computes the placement (x-offset and width) of the three strip panes at a given
 * animation progress `t` (0 = old pair, 1 = new pair).
 *
 * @param progress animation progress in [0, 1]
 * @param homeWidth left-pane width in pixels
 * @param detailWidth right-pane width in pixels
 * @param dividerWidth divider width in pixels
 */
internal data class LinkedPaneStripPlacement(
    val firstOffset: Int,
    val firstWidth: Int,
    val secondOffset: Int,
    val secondWidth: Int,
    val thirdOffset: Int,
    val thirdWidth: Int,
)

internal fun linkedPaneStripPlacement(
    progress: Float,
    homeWidth: Int,
    detailWidth: Int,
    dividerWidth: Int,
    isPush: Boolean,
): LinkedPaneStripPlacement {
    val t = progress.coerceIn(0f, 1f)
    // The middle page grows from detailWidth to homeWidth (push) or shrinks back (pop).
    val secondWidth = lerp(detailWidth, homeWidth, if (isPush) t else 1f - t)
    val secondOffset = if (isPush) {
        // Push: middle moves from (homeWidth + divider) to 0.
        lerp(homeWidth + dividerWidth, 0, t)
    } else {
        // Pop: middle moves from 0 back to (homeWidth + divider).
        lerp(0, homeWidth + dividerWidth, t)
    }
    val firstWidth = lerp(homeWidth, 0, if (isPush) t else 1f - t)
    val firstOffset = if (isPush) lerp(0, -(homeWidth + dividerWidth), t) else lerp(-(homeWidth + dividerWidth), 0, t)
    val thirdWidth = detailWidth
    val thirdOffset = if (isPush) {
        lerp(homeWidth + dividerWidth + detailWidth, homeWidth + dividerWidth, t)
    } else {
        lerp(homeWidth + dividerWidth, homeWidth + dividerWidth + detailWidth, t)
    }
    return LinkedPaneStripPlacement(
        firstOffset = firstOffset,
        firstWidth = firstWidth,
        secondOffset = secondOffset,
        secondWidth = secondWidth,
        thirdOffset = thirdOffset,
        thirdWidth = thirdWidth,
    )
}

/**
 * Page-pair motion baseline: when entering/leaving a page-pair from single-pane,
 * a conceptual left pane is synthesized so the linked strip can render three pages.
 *
 * - Forward (single from -> from|to): baseline previous = X|from, current = from|to.
 * - Back (single C -> from|to): baseline previous = to|C, current = from|to.
 * - Leave pair forward (from|to -> single C): baseline previous = from|to, current = to|C.
 * - Already A|B -> B|C: returns null (no synthesis needed).
 */
internal data class PagePairMotionBaseline<T : Any>(
    val previousLeft: NavEntry<T>?,
    val previousRight: NavEntry<T>?,
    val currentLeft: NavEntry<T>,
    val currentRight: NavEntry<T>?,
)

/**
 * Resolves a [PagePairMotionBaseline] for page-pair transitions between single
 * and double pane. Returns null when both panes already have entries in both
 * frames (no synthesis needed).
 */
internal fun <T : Any> resolvePagePairMotionBaseline(
    previousLeft: NavEntry<T>?,
    previousRight: NavEntry<T>?,
    currentLeft: NavEntry<T>,
    currentRight: NavEntry<T>?,
    backStack: List<NavEntry<T>>,
    pairs: List<SplitModePagePair>,
): PagePairMotionBaseline<T>? {
    // Case 1: Entering pair from single pane
    // Previous: single (previousLeft == null, previousRight != null)
    // Current: pair (currentRight != null, matches a pair)
    if (currentRight != null && previousLeft == null && previousRight != null) {
        if (matchesPagePair(currentLeft, currentRight, pairs)) {
            // Forward: previousRight == currentLeft (from), synthesize X
            if (previousRight.contentKey == currentLeft.contentKey) {
                val fromIndex = backStack.indexOfLast { it.contentKey == currentLeft.contentKey }
                val xEntry = if (fromIndex > 0) backStack[fromIndex - 1] else null
                return PagePairMotionBaseline(
                    previousLeft = xEntry,
                    previousRight = previousRight,
                    currentLeft = currentLeft,
                    currentRight = currentRight,
                )
            }
            // Back: previousRight is the popped page (C), synthesize previousLeft = to
            return PagePairMotionBaseline(
                previousLeft = currentRight,
                previousRight = previousRight,
                currentLeft = currentLeft,
                currentRight = currentRight,
            )
        }
    }

    // Case 2: Leaving pair to single pane
    // Previous: pair (previousLeft != null, previousRight != null, matched)
    // Current: single (currentRight == null, currentLeft is new page)
    if (currentRight == null && previousLeft != null && previousRight != null) {
        if (matchesPagePair(previousLeft, previousRight, pairs)) {
            // Leaving forward: synthesize currentLeft = to, currentRight = new page
            return PagePairMotionBaseline(
                previousLeft = previousLeft,
                previousRight = previousRight,
                currentLeft = previousRight,
                currentRight = currentLeft,
            )
        }
    }

    // Already A|B -> B|C or no transition: no synthesis needed
    return null
}

/**
 * Builds a [LinkedPaneStrip] for page-pair transitions by first synthesizing a
 * motion baseline (if needed) and then reusing the shopping [linkedPaneStripOrNull].
 */
internal fun <T : Any> linkedPaneStripForPagePairsOrNull(
    previousLeft: NavEntry<T>?,
    previousRight: NavEntry<T>?,
    currentLeft: NavEntry<T>,
    currentRight: NavEntry<T>?,
    backStack: List<NavEntry<T>>,
    pairs: List<SplitModePagePair>,
): LinkedPaneStrip<T>? {
    val baseline = resolvePagePairMotionBaseline(
        previousLeft = previousLeft,
        previousRight = previousRight,
        currentLeft = currentLeft,
        currentRight = currentRight,
        backStack = backStack,
        pairs = pairs,
    ) ?: return null

    val snapshot = SplitPaneSnapshot(
        previousLeft = baseline.previousLeft,
        previousRight = baseline.previousRight,
        currentLeft = baseline.currentLeft,
        currentRight = baseline.currentRight,
        isReplaceTransition = false,
        leftPaneInteracted = false,
    )
    val motion = detectSplitPaneMotion(snapshot)
    return linkedPaneStripOrNull(
        motion = motion,
        previousLeft = baseline.previousLeft,
        previousRight = baseline.previousRight,
        currentLeft = baseline.currentLeft,
        currentRight = baseline.currentRight,
    )
}

// ---------------------------------------------------------------------------
// Helpers
// ---------------------------------------------------------------------------

private fun lerp(start: Int, end: Int, t: Float): Int = (start + (end - start) * t).toInt()

private fun lerp(start: Float, end: Float, t: Float): Float = start + (end - start) * t
