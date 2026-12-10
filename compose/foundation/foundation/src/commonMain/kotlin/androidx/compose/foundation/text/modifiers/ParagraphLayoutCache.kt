/*
 * Copyright 2023 The Android Open Source Project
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

@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)

package androidx.compose.foundation.text.modifiers

import androidx.compose.foundation.platform.synchronized
import androidx.compose.foundation.platform.makeSynchronizedObject
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.CurrentPlatform
import androidx.compose.runtime.PlatformType
import androidx.compose.foundation.text.DefaultMinLines
import androidx.compose.foundation.text.ceilToIntPx
import androidx.compose.ui.platform.LazyPrefetchTrace
import androidx.compose.ui.platform.LazyPrefetchTraceLevel
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.MultiParagraph
import androidx.compose.ui.text.MultiParagraphIntrinsics
import androidx.compose.ui.text.Paragraph
import androidx.compose.ui.text.ParagraphIntrinsics
import androidx.compose.ui.text.TextLayoutInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.releaseNativeResources
import androidx.compose.ui.text.resolveDefaults
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrain
import androidx.compose.ui.util.trace
import kotlin.jvm.JvmInline
import kotlin.math.min

/**
 * Performs text layout using [Paragraph].
 *
 * Results are cached whenever possible, for example when only constraints change in a way that
 * cannot reflow text.
 *
 * All measurements are cached.
 */
internal class ParagraphLayoutCache(
    private var text: String,
    private var style: TextStyle,
    private var fontFamilyResolver: FontFamily.Resolver,
    private var overflow: TextOverflow = TextOverflow.Clip,
    private var softWrap: Boolean = true,
    private var maxLines: Int = Int.MAX_VALUE,
    private var minLines: Int = DefaultMinLines,
) {

    /**
     * Density is an interface which makes it behave like a provider, rather than a final class.
     * Whenever Density changes, the object itself may remain the same, making the below density
     * variable mutate internally. This value holds the last seen density whenever Compose sends us
     * a Density may have changed notification via layout or draw phase.
     */
    private var lastDensity: InlineDensity = InlineDensity.Unspecified

    /** Density that text layout is performed in */
    internal var density: Density? = null
        set(value) {
            val localField = field
            val newDensity = value?.let { InlineDensity(it) } ?: InlineDensity.Unspecified
            if (localField == null) {
                field = if (CurrentPlatform == PlatformType.HARMONY && value != null) {
                    Density(newDensity.density, newDensity.fontScale)
                } else {
                    value
                }
                lastDensity = newDensity
                return
            }

            if (value == null || lastDensity != newDensity) {
                field = if (CurrentPlatform == PlatformType.HARMONY && value != null) {
                    Density(newDensity.density, newDensity.fontScale)
                } else {
                    value
                }
                lastDensity = newDensity
                recordHistory(LayoutCacheOperation.MarkDirtyDensity)
                markDirty()
            }
        }

    /** Read to set up a snapshot observer observe changes to fonts. */
    internal val observeFontChanges: Unit
        get() {
            paragraphIntrinsics?.hasStaleResolvedFonts
        }

    private var _paragraph: Paragraph? = null
    private var retainedBtmLayout: RetainedTextStringSimpleLayout? = null

    /** The last computed paragraph; may be null after LRU eviction until [ensureParagraph]. */
    internal var paragraph: Paragraph?
        get() {
            val current = _paragraph
            if (current != null) {
                ParagraphLayoutCacheRegistry.markUsed(this)
            }
            return current
        }
        set(value) {
            replaceParagraph(value, null)
        }

    private fun replaceParagraph(value: Paragraph?, retained: RetainedTextStringSimpleLayout?) {
        val old = _paragraph
        if (old !== value) {
            val previous = retainedBtmLayout
            _paragraph = value
            retainedBtmLayout = retained
            if (previous != null) previous.release() else old?.releaseNativeResources()
        }
        if (value != null) {
            ParagraphLayoutCacheRegistry.markUsed(this)
        } else {
            ParagraphLayoutCacheRegistry.unregister(this)
        }
    }

    /**
     * Returns a laid-out [Paragraph], reconstructing from [prevConstraints] if LRU evicted the cache.
     * Call from measure/draw instead of relying on the [paragraph] getter for side effects.
     */
    internal fun ensureParagraph(): Paragraph? {
        _paragraph?.let {
            ParagraphLayoutCacheRegistry.markUsed(this)
            return it
        }
        val localLayoutDirection = intrinsicsLayoutDirection ?: return null
        if (density == null) return null
        val reconstructed = layoutText(prevConstraints, localLayoutDirection)
        _paragraph = reconstructed
        ParagraphLayoutCacheRegistry.markUsed(this)
        return reconstructed
    }

    /** The text did overflow */
    internal var didOverflow: Boolean = false

    /** The last computed layout size (as would have been reported in TextLayoutResult) */
    internal var layoutSize: IntSize = IntSize(0, 0)

    /** Convert min max lines into actual constraints */
    private var mMinLinesConstrainer: MinLinesConstrainer? = null

    /** [ParagraphIntrinsics] will be initialized lazily */
    private var paragraphIntrinsics: ParagraphIntrinsics? = null

    /** [LayoutDirection] used to compute [ParagraphIntrinsics] */
    private var intrinsicsLayoutDirection: LayoutDirection? = null

    /** Constraints passed to last layout. */
    private var prevConstraints: Constraints = Constraints.fixed(0, 0)

    /** Input width for the last call to [intrinsicHeight] */
    private var cachedIntrinsicHeightInputWidth: Int = -1

    /** Output height for last call to [intrinsicHeight] at [cachedIntrinsicHeightInputWidth] */
    private var cachedIntrinsicHeight: Int = -1
    private var paragraphPrefetchResultId: Long? = null
    private var intrinsicsPrefetchResultId: Long? = null

    /**
     * A 64-bit flag that records the history of `markDirty`, `markStyleDirty`, and
     * `layoutWithConstraints` operations. Each 2-bit segment represents a distinct operation.
     * Consequently, this flag maintains a record of the last 32 operations performed on this cache.
     *
     * Bit representation:
     * ```
     *   | Operation                | Bits |
     *   | :----------------------- | :--- |
     *   | markStyleDirty           | 00   |
     *   | markDirtyDensity         | 01   |
     *   | markDirtyNodeUpdate      | 10   |
     *   | layoutWithConstraints    | 11   |
     * ```
     *
     * With the operations encoded in 2 bit segments and read from right to left. For example:
     * ```
     *   01111000 would represent that the last 4 operations performed were
     *   1. markStyleDirty (00)
     *   2. markDirtyNodeUpdate (10)
     *   3. layoutWithConstraints (11)
     *   4. markDirtyDensity (01)
     * ```
     *
     * This history can be used to debug or print as a log of what operations have been performed on
     * this [MultiParagraphLayoutCache].
     */
    @VisibleForTesting internal var historyFlag: Long = 0L

    private fun recordHistory(op: LayoutCacheOperation) {
        historyFlag = (historyFlag shl 2) or op.flag
    }

    /**
     * Update layout constraints for this text
     *
     * @return true if constraints caused a text layout invalidation
     */
    fun layoutWithConstraints(constraints: Constraints, layoutDirection: LayoutDirection): Boolean {
        val itemMeasureContext = LazyPrefetchTrace.currentItemMeasureContext()
        if (
            LazyPrefetchTrace.isEnabled(LazyPrefetchTraceLevel.Full) &&
                !TextPrefetchMeasureContext.isActive() &&
                itemMeasureContext != null
        ) {
            val attemptId = LazyPrefetchTrace.nextId()
            val nodeId = LazyPrefetchTrace.shortId(this)
            return LazyPrefetchTrace.textSection(
                "text_visible_measure",
                fields = {
                    "o=${itemMeasureContext.ownerId}|p=${itemMeasureContext.precomposeId}|" +
                        "im=${itemMeasureContext.itemMeasureAttemptId}|tm=$attemptId|n=$nodeId|" +
                        "frame=${itemMeasureContext.criticalFrameId}"
                },
            ) {
                layoutWithConstraintsImpl(constraints, layoutDirection, attemptId, nodeId)
            }
        }
        return layoutWithConstraintsImpl(constraints, layoutDirection, 0L, 0L)
    }

    private fun layoutWithConstraintsImpl(
        constraints: Constraints,
        layoutDirection: LayoutDirection,
        textMeasureAttemptId: Long,
        nodeId: Long,
    ): Boolean {
        recordHistory(LayoutCacheOperation.LayoutWithConstraints)
        val finalConstraints =
            if (minLines > 1) {
                useMinLinesConstrainer(constraints, layoutDirection)
            } else {
                constraints
            }

        val localDensity = density
        val useBtm = btmEnabled
        if (useBtm && paragraph == null && localDensity != null &&
            applyBtmLayout(finalConstraints, layoutDirection, localDensity)) {
            trace("compose:text:prefetch:fast_path") { observeFontChanges }
            traceTextMeasureOutcome(textMeasureAttemptId, nodeId, "paragraph_reused")
            return true
        }
        val prefetchedKey = if (useBtm) null else
            buildPrefetchKeyOrNull(
                text = text,
                style = style,
                density = localDensity,
                layoutDirection = layoutDirection,
                fontFamilyResolver = fontFamilyResolver,
                overflow = overflow,
                softWrap = softWrap,
                maxLines = maxLines,
                minLines = minLines,
                constraints = finalConstraints,
            )
        if (prefetchedKey != null) {
            val didUseFastPath =
                tryApplyPrefetchedParagraph(
                    prefetchedKey,
                    finalConstraints,
                    layoutDirection,
                    textMeasureAttemptId,
                    nodeId,
                )
            if (didUseFastPath) {
                 trace("compose:text:prefetch:fast_path") {
                observeFontChanges
                 }
                traceTextMeasureOutcome(textMeasureAttemptId, nodeId, "paragraph_reused")
                return true
            }
        }
        if (localDensity != null) {
            maybeSchedulePrefetchedParagraph(
                text = text,
                style = style,
                density = localDensity,
                layoutDirection = layoutDirection,
                fontFamilyResolver = fontFamilyResolver,
                overflow = overflow,
                softWrap = softWrap,
                maxLines = maxLines,
                minLines = minLines,
                constraints = finalConstraints,
            )
        }

        if (!newLayoutWillBeDifferent(finalConstraints, layoutDirection)) {
            if (finalConstraints != prevConstraints) {
                // ensure size and overflow is still accurate
                val localParagraph = ensureParagraph()!!
                val layoutWidth = min(localParagraph.maxIntrinsicWidth, localParagraph.width)
                val localSize =
                    finalConstraints.constrain(
                        IntSize(layoutWidth.ceilToIntPx(), localParagraph.height.ceilToIntPx())
                    )
                layoutSize = localSize
                didOverflow =
                    overflow != TextOverflow.Visible &&
                        (localSize.width < localParagraph.width ||
                            localSize.height < localParagraph.height)
                prevConstraints = finalConstraints
            }
            traceTextMeasureOutcome(
                textMeasureAttemptId,
                nodeId,
                if (intrinsicsPrefetchResultId != null) "intrinsics_reused"
                else "fallback_no_prefetch",
            )
            return false
        }

        paragraph =
            trace("compose:text:prefetch:fast_path_not") {
                LazyPrefetchTrace.textSection(
                    "text_visible_fallback_layout",
                    fields = {
                        textMeasureIdentityFields(textMeasureAttemptId, nodeId) +
                            "|" +
                            "reason=${if (intrinsicsPrefetchResultId != null) "paragraph_only" else "no_prefetch"}"
                    },
                ) {
                    layoutText(finalConstraints, layoutDirection)
                }
            }.also {
                prevConstraints = finalConstraints
                val localSize =
                    finalConstraints.constrain(
                        IntSize(it.width.ceilToIntPx(), it.height.ceilToIntPx())
                    )
                layoutSize = localSize
                didOverflow =
                    overflow != TextOverflow.Visible &&
                        (localSize.width < it.width || localSize.height < it.height)
            }
        traceTextMeasureOutcome(
            textMeasureAttemptId,
            nodeId,
            if (intrinsicsPrefetchResultId != null) "intrinsics_reused" else "fallback_no_prefetch",
        )
        return true
    }

    private fun applyBtmLayout(
        constraints: Constraints, direction: LayoutDirection, density: Density,
    ): Boolean {
        val key =
            buildTextStringSimplePreparationKey(
                text,
                style,
                density,
                direction,
                fontFamilyResolver,
                overflow,
                softWrap,
                maxLines,
                minLines,
            )
        val retained =
            TextPreparationCoordinator.acquireTextStringSimpleForLayout(key) ?: return false
        var adopted = false
        try {
            val prepared = retained.result
            val intrinsics = prepared.paragraphIntrinsics
            if (intrinsics.hasStaleResolvedFonts) {
                TextPreparationCoordinator.invalidateKey(key, prepared)
                return false
            }
            paragraphIntrinsics = intrinsics
            intrinsicsLayoutDirection = direction
            intrinsicsPrefetchResultId = if (LazyPrefetchTrace.isEnabled(LazyPrefetchTraceLevel.Full)) {
                LazyPrefetchTrace.shortId(prepared.paragraph)
            } else 0L
            val result = prepared.paragraph
            val target = finalConstraints(constraints, softWrap, overflow, intrinsics.maxIntrinsicWidth)
            if (!canReuseBtmParagraph(result.width.ceilToIntPx(), result.height.ceilToIntPx(), target)) {
                trace("btm_text_string_simple:intrinsics_only:textHash=${text.hashCode()}") {}
                return false
            }
            adopted = true
            replaceParagraph(result, retained)
            paragraphPrefetchResultId = intrinsicsPrefetchResultId
            prevConstraints = constraints
            layoutSize = constraints.constrain(IntSize(result.width.ceilToIntPx(), result.height.ceilToIntPx()))
            didOverflow = overflow != TextOverflow.Visible &&
                (layoutSize.width < result.width || layoutSize.height < result.height)
            if (retainTextStringSimpleForReentry) {
                TextPreparationCoordinator.retainConsumedTextStringSimpleLayout(key, prepared)
            }
            return true
        } finally {
            if (!adopted) retained.release()
        }
    }

    private fun useMinLinesConstrainer(
        constraints: Constraints,
        layoutDirection: LayoutDirection,
        style: TextStyle = this.style,
    ): Constraints {
        val localMin =
            MinLinesConstrainer.from(
                    mMinLinesConstrainer,
                    layoutDirection,
                    style,
                    density!!,
                    fontFamilyResolver,
                )
                .also { mMinLinesConstrainer = it }
        return localMin.coerceMinLines(inConstraints = constraints, minLines = minLines)
    }

    /** The natural height of text at [width] in [layoutDirection] */
    fun intrinsicHeight(width: Int, layoutDirection: LayoutDirection): Int {
        val localWidth = cachedIntrinsicHeightInputWidth
        val localHeght = cachedIntrinsicHeight
        if (width == localWidth && localWidth != -1) return localHeght
        val constraints = Constraints(0, width, 0, Constraints.Infinity)
        val finalConstraints =
            if (minLines > 1) {
                useMinLinesConstrainer(constraints, layoutDirection)
            } else {
                constraints
            }
        val laidOut = layoutText(finalConstraints, layoutDirection)
        val result =
            laidOut.height
                .ceilToIntPx()
                .coerceAtLeast(finalConstraints.minHeight)
        // Ephemeral intrinsic measure — not stored in [paragraph]; close on caller thread.
        if (laidOut !== _paragraph) {
            laidOut.releaseNativeResources()
        }

        cachedIntrinsicHeightInputWidth = width
        cachedIntrinsicHeight = result
        return result
    }

    /** Call when any parameters change, invalidation is a result of calling this method. */
    fun update(
        text: String,
        style: TextStyle,
        fontFamilyResolver: FontFamily.Resolver,
        overflow: TextOverflow,
        softWrap: Boolean,
        maxLines: Int,
        minLines: Int,
    ) {
        this.text = text
        this.style = style
        this.fontFamilyResolver = fontFamilyResolver
        this.overflow = overflow
        this.softWrap = softWrap
        this.maxLines = maxLines
        this.minLines = minLines
        recordHistory(LayoutCacheOperation.MarkDirtyNode)
        markDirty()
    }

    /**
     * Minimum information required to compute [MultiParagraphIntrinsics].
     *
     * After calling paragraphIntrinsics is cached.
     */
    private fun setLayoutDirection(layoutDirection: LayoutDirection): ParagraphIntrinsics {
        val localIntrinsics = paragraphIntrinsics
        val intrinsics =
            if (
                localIntrinsics == null ||
                    layoutDirection != intrinsicsLayoutDirection ||
                    localIntrinsics.hasStaleResolvedFonts
            ) {
                intrinsicsLayoutDirection = layoutDirection
                trace("compose:text:layout:create_intrinsics") {
                    ParagraphIntrinsics(
                        text = text,
                        style = resolveDefaults(style, layoutDirection),
                        annotations = listOf(),
                        density = density!!,
                        fontFamilyResolver = fontFamilyResolver,
                        placeholders = listOf(),
                        softWrap = softWrap,
                    )
                }
            } else {
                localIntrinsics
            }
        paragraphIntrinsics = intrinsics
        return intrinsics
    }

    /**
     * Computes the visual position of the glyphs for painting the text.
     *
     * The text will layout with a width that's as close to its max intrinsic width as possible
     * while still being greater than or equal to `minWidth` and less than or equal to `maxWidth`.
     */
    internal fun layoutText(constraints: Constraints, layoutDirection: LayoutDirection): Paragraph {
        val localParagraphIntrinsics = setLayoutDirection(layoutDirection)

        return trace("compose:text:layout:create_paragraph") {
            Paragraph(
                paragraphIntrinsics = localParagraphIntrinsics,
                constraints =
                    finalConstraints(
                        constraints,
                        softWrap,
                        overflow,
                        localParagraphIntrinsics.maxIntrinsicWidth,
                    ),
                maxLines = finalMaxLines(softWrap, overflow, maxLines),
                overflow = overflow,
            )
        }
    }

    /**
     * Attempt to compute if the new layout will be the same for the given constraints and
     * layoutDirection.
     */
    private fun newLayoutWillBeDifferent(
        constraints: Constraints,
        layoutDirection: LayoutDirection,
    ): Boolean {
        // paragraph and paragraphIntrinsics are from previous run
        val localParagraph = _paragraph ?: return true
        val localParagraphIntrinsics = paragraphIntrinsics ?: return true
        // no layout yet

        // async typeface changes
        if (localParagraphIntrinsics.hasStaleResolvedFonts) return true

        // layout direction changed
        if (layoutDirection != intrinsicsLayoutDirection) return true

        // if we were passed identical constraints just skip more work
        if (constraints == prevConstraints) return false

        if (constraints.maxWidth != prevConstraints.maxWidth) return true
        if (constraints.minWidth != prevConstraints.minWidth) return true

        // if we get here width won't change, height may be clipped
        if (constraints.maxHeight < localParagraph.height || localParagraph.didExceedMaxLines) {
            // vertical clip changes
            return true
        }

        // breaks can't change, height can't change
        return false
    }

    private fun markDirty() {
        paragraph = null
        paragraphIntrinsics = null
        intrinsicsLayoutDirection = null
        cachedIntrinsicHeightInputWidth = -1
        cachedIntrinsicHeight = -1
        prevConstraints = Constraints.fixed(0, 0)
        layoutSize = IntSize(0, 0)
        didOverflow = false
        paragraphPrefetchResultId = null
        intrinsicsPrefetchResultId = null
    }

    internal fun tryApplyPrefetchedParagraph(
        key: TextPrefetchKey,
        constraints: Constraints,
        layoutDirection: LayoutDirection,
        textMeasureAttemptId: Long = 0L,
        nodeId: Long = 0L,
    ): Boolean {
        val resolvedNodeId =
            if (nodeId != 0L) nodeId
            else if (LazyPrefetchTrace.isEnabled(LazyPrefetchTraceLevel.Full)) {
                LazyPrefetchTrace.shortId(this)
            } else {
                0L
            }
        val isFullTrace = LazyPrefetchTrace.isEnabled(LazyPrefetchTraceLevel.Full)
        val textKeyId = if (isFullTrace) LazyPrefetchTrace.shortId(key) else 0L
        val queryId = if (isFullTrace) LazyPrefetchTrace.nextId() else 0L
        val premeasureContext = LazyPrefetchTrace.currentPremeasureContext()
        val ownerContext = LazyPrefetchTrace.currentContext()
        val itemMeasureContext = LazyPrefetchTrace.currentItemMeasureContext()
        val ownerId =
            ownerContext?.ownerId ?: premeasureContext?.ownerId ?: itemMeasureContext?.ownerId ?: 0L
        val precomposeId =
            ownerContext?.precomposeId
                ?: premeasureContext?.precomposeId
                ?: itemMeasureContext?.precomposeId
                ?: 0L
        val consumptionContext =
            if (TextPrefetchMeasureContext.isActive()) "prefetch_measure" else "visible_measure"
        LazyPrefetchTrace.textPoint("text_global_query") {
            "o=$ownerId|p=$precomposeId|" +
                "k=$textKeyId|q=$queryId|n=$resolvedNodeId|ctx=$consumptionContext|" +
                "m=${premeasureContext?.premeasureAttemptId ?: 0}|tm=$textMeasureAttemptId"
        }
        // Ownership transfer: tryConsume removes Ready. Full-trace query is classification-only;
        // never install a layout that remains shared with TextPrefetchSupport (UAF after releaseNative).
        val prefetchedLayout: PrefetchedParagraphLayout
        val prefetchedResultId: Long
        if (isFullTrace) {
            val queryResult = TextPrefetchSupport.query(key)
            val ready = queryResult as? TextPrefetchQueryResult.Ready
            if (ready == null) {
                val event =
                    when (queryResult) {
                        is TextPrefetchQueryResult.Pending -> "text_global_miss_pending"
                        is TextPrefetchQueryResult.Rejected -> "text_global_miss_rejected"
                        TextPrefetchQueryResult.Evicted -> "text_global_miss_evicted"
                        TextPrefetchQueryResult.Absent -> "text_global_miss_absent"
                        is TextPrefetchQueryResult.Ready -> error("handled above")
                    }
                LazyPrefetchTrace.textPoint(event) {
                    "o=$ownerId|p=$precomposeId|" +
                        "k=$textKeyId|result=${queryResult.resultIdOrZero()}|q=$queryId|" +
                        "n=$resolvedNodeId|ctx=$consumptionContext"
                }
                return false
            }
            prefetchedLayout = TextPrefetchSupport.tryConsume(key) ?: return false
            prefetchedResultId = ready.resultId
        } else {
            prefetchedLayout = TextPrefetchSupport.tryConsume(key) ?: return false
            prefetchedResultId = 0L
        }
        if (prefetchedLayout.layoutDirection != layoutDirection) {
            trace("compose:text:prefetch:fast_path_miss:layout_direction") {}
            // Consumed but not installed — close native on this thread.
            prefetchedLayout.paragraph.releaseNativeResources()
            return false
        }
        val effectiveMaxWidth = constraints.maxWidth
        val prefetchedParagraphWidth = prefetchedLayout.paragraph.width.ceilToIntPx()
        if (
            effectiveMaxWidth != Constraints.Infinity &&
                effectiveMaxWidth < prefetchedParagraphWidth
        ) {
            trace("compose:text:prefetch:fast_path_miss:width reason=width prefetchedWidth=$prefetchedParagraphWidth currentMaxWidth=$effectiveMaxWidth") {}
            paragraphIntrinsics = prefetchedLayout.paragraphIntrinsics
            intrinsicsLayoutDirection = layoutDirection
            intrinsicsPrefetchResultId = prefetchedResultId
            paragraphPrefetchResultId = null
            // Intrinsics-only install: paragraph was consumed, release unused native.
            prefetchedLayout.paragraph.releaseNativeResources()
            LazyPrefetchTrace.textPoint("text_global_install_intrinsics_only_width") {
                "o=$ownerId|p=$precomposeId|" +
                    "result=$prefetchedResultId|q=$queryId|n=$resolvedNodeId|ctx=$consumptionContext"
            }
            return false
        }
        if (constraints.minWidth > prefetchedParagraphWidth) {
            trace("compose:text:prefetch:fast_path_miss:minWidth reason=minWidth prefetchedWidth=$prefetchedParagraphWidth currentMinWidth=${constraints.minWidth}") {}
            paragraphIntrinsics = prefetchedLayout.paragraphIntrinsics
            intrinsicsLayoutDirection = layoutDirection
            intrinsicsPrefetchResultId = prefetchedResultId
            paragraphPrefetchResultId = null
            prefetchedLayout.paragraph.releaseNativeResources()
            LazyPrefetchTrace.textPoint("text_global_install_intrinsics_only_min_width") {
                "o=$ownerId|p=$precomposeId|" +
                    "result=$prefetchedResultId|q=$queryId|n=$resolvedNodeId|ctx=$consumptionContext"
            }
            return false
        }
        paragraphIntrinsics = prefetchedLayout.paragraphIntrinsics
        intrinsicsLayoutDirection = layoutDirection
        val localParagraph = prefetchedLayout.paragraph
        paragraph = localParagraph
        paragraphPrefetchResultId = prefetchedResultId
        intrinsicsPrefetchResultId = prefetchedResultId
        prevConstraints = constraints
        val localSize =
            constraints.constrain(
                IntSize(localParagraph.width.ceilToIntPx(), localParagraph.height.ceilToIntPx())
            )
        layoutSize = localSize
        didOverflow =
            overflow != TextOverflow.Visible &&
                (localSize.width < localParagraph.width || localSize.height < localParagraph.height)
        LazyPrefetchTrace.textPoint("text_global_install_full") {
            "o=$ownerId|p=$precomposeId|" +
                "result=$prefetchedResultId|q=$queryId|n=$resolvedNodeId|ctx=$consumptionContext"
        }
        return true
    }

    private fun traceTextMeasureOutcome(attemptId: Long, nodeId: Long, outcome: String) {
        if (attemptId == 0L) return
        LazyPrefetchTrace.textPoint("text_visible_measure_outcome") {
            textMeasureIdentityFields(attemptId, nodeId) +
                "|" +
                "result=${paragraphPrefetchResultId ?: intrinsicsPrefetchResultId ?: 0}|" +
                "outcome=$outcome"
        }
    }

    private fun textMeasureIdentityFields(attemptId: Long, nodeId: Long): String {
        val context = LazyPrefetchTrace.currentItemMeasureContext()
        return "o=${context?.ownerId ?: 0}|p=${context?.precomposeId ?: 0}|" +
            "im=${context?.itemMeasureAttemptId ?: 0}|tm=$attemptId|n=$nodeId|" +
            "frame=${context?.criticalFrameId ?: 0}"
    }

    /**
     * Compute a [TextLayoutResult] for the current Layout values.
     *
     * This does an entire Text layout to produce the result, it is slow.
     *
     * Exposed for semantics GetTextLayoutResult
     */
    fun slowCreateTextLayoutResultOrNull(style: TextStyle): TextLayoutResult? {
        // make sure we're in a valid place
        val localLayoutDirection = intrinsicsLayoutDirection ?: return null
        val localDensity = density ?: return null
        val annotatedString = AnnotatedString(text)
        _paragraph ?: return null
        paragraphIntrinsics ?: return null
        val finalConstraints = prevConstraints.copyMaxDimensions()

        // and redo layout with MultiParagraph
        return TextLayoutResult(
            TextLayoutInput(
                annotatedString,
                style,
                emptyList(),
                maxLines,
                softWrap,
                overflow,
                localDensity,
                localLayoutDirection,
                fontFamilyResolver,
                finalConstraints,
            ),
            MultiParagraph(
                MultiParagraphIntrinsics(
                    annotatedString = annotatedString,
                    style = style,
                    placeholders = emptyList(),
                    density = localDensity,
                    fontFamilyResolver = fontFamilyResolver,
                    softWrap = softWrap,
                ),
                finalConstraints,
                maxLines,
                overflow,
            ),
            layoutSize,
        )
    }

    /** The width for text if all soft wrap opportunities were taken. */
    fun minIntrinsicWidth(layoutDirection: LayoutDirection): Int {
        return setLayoutDirection(layoutDirection).minIntrinsicWidth.ceilToIntPx()
    }

    /** The width at which increasing the width of the text no lonfger decreases the height. */
    fun maxIntrinsicWidth(layoutDirection: LayoutDirection): Int {
        return setLayoutDirection(layoutDirection).maxIntrinsicWidth.ceilToIntPx()
    }

    override fun toString(): String =
        "ParagraphLayoutCache(paragraph=${if (paragraph != null) "<paragraph>" else "null"}, " +
            "lastDensity=$lastDensity, history=$historyFlag, constraints=$)"

    internal fun clearParagraph() {
        // Go through the setter so the previous SkParagraph is closed on this thread.
        paragraph = null
        paragraphIntrinsics = null
    }
}

internal object ParagraphLayoutCacheRegistry {
    private val lock = makeSynchronizedObject()
    private val lruCache = LinkedHashMap<ParagraphLayoutCache, Boolean>()

    fun markUsed(cache: ParagraphLayoutCache) = synchronized(lock) {
        lruCache.remove(cache)
        lruCache[cache] = true
        if (lruCache.size > 300) {
            val oldest = lruCache.keys.firstOrNull()
            if (oldest != null) {
                lruCache.remove(oldest)
                oldest.clearParagraph()
            }
        }
    }

    fun unregister(cache: ParagraphLayoutCache) = synchronized(lock) {
        lruCache.remove(cache)
    }
}

private fun TextPrefetchQueryResult.resultIdOrZero(): Long =
    when (this) {
        is TextPrefetchQueryResult.Pending -> resultId
        is TextPrefetchQueryResult.Ready -> resultId
        is TextPrefetchQueryResult.Rejected -> resultId
        TextPrefetchQueryResult.Absent,
        TextPrefetchQueryResult.Evicted -> 0L
    }

@JvmInline
internal value class LayoutCacheOperation private constructor(val flag: Long) {
    companion object {
        val MarkDirtyStyle = LayoutCacheOperation(0b00)
        val MarkDirtyDensity = LayoutCacheOperation(0b01)
        val MarkDirtyNode = LayoutCacheOperation(0b10)
        val LayoutWithConstraints = LayoutCacheOperation(0b11)
    }
}
