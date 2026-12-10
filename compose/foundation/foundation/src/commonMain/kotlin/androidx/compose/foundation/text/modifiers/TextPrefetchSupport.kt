/*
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

import androidx.compose.foundation.ComposeFoundationFlags
import androidx.compose.foundation.platform.makeSynchronizedObject
import androidx.compose.foundation.platform.synchronized
import androidx.compose.foundation.text.ceilToIntPx
import androidx.compose.ui.platform.LazyPrefetchTrace
import androidx.compose.ui.platform.LazyPrefetchTraceLevel
import androidx.compose.ui.text.Paragraph
import androidx.compose.ui.text.ParagraphIntrinsics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.node.TraversableNode
import androidx.compose.ui.text.releaseNativeResources
import androidx.compose.ui.text.resolveDefaults
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrain
import androidx.compose.ui.util.trace
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

private const val DEFAULT_PREFETCH_TEXT_WIDTH_PX = 1080
private const val PREFETCH_TEXT_CACHE_LIMIT = 128
private const val PREFETCH_TEXT_EVICTED_KEYS_LIMIT = 256

internal const val TraversablePrefetchTextNodeKey = "compose:text:prefetch:simple_text_node"

internal data class TextPrefetchCandidateHint(
    val priority: Int,
)

internal interface PrefetchTextNode : TraversableNode {
    fun collectPrefetchCandidateHint(): TextPrefetchCandidateHint?

    fun schedulePrefetchLayout(constraints: Constraints): TextPrefetchKey?

    fun capturePrefetchContext(): Pair<Density, LayoutDirection>?

    fun prefetchLayout(
        key: TextPrefetchKey,
        constraints: Constraints,
        density: Density,
        layoutDirection: LayoutDirection,
    )

    fun buildTextPrefetchKey(constraints: Constraints): TextPrefetchKey?
}

private fun isSimpleTextPrefetchEligible(
    text: String,
    maxLines: Int,
): Boolean {
    if (maxLines != 1 && maxLines != Int.MAX_VALUE) return false
    if (text.isEmpty()) return false
    return text.indexOf('\n') < 0 && text.indexOf('\r') < 0
}

internal object TextPrefetchMeasureContext {
    private var depth = 0
    private var fallbackWidthPx = DEFAULT_PREFETCH_TEXT_WIDTH_PX

    inline fun <T> withPrefetchMeasure(constraints: Constraints, block: () -> T): T {
        val previousDepth = depth
        val previousFallbackWidthPx = fallbackWidthPx
        depth = previousDepth + 1
        fallbackWidthPx = resolveFallbackWidth(constraints, previousFallbackWidthPx)
        return try {
            block()
        } finally {
            depth = previousDepth
            fallbackWidthPx = previousFallbackWidthPx
        }
    }

    fun isActive(): Boolean = depth > 0

    fun currentFallbackWidthPx(): Int = fallbackWidthPx

    private fun resolveFallbackWidth(constraints: Constraints, previousWidthPx: Int): Int {
        val maxWidth = constraints.maxWidth
        return when {
            maxWidth > 0 && maxWidth != Constraints.Infinity -> maxWidth
            constraints.minWidth > 0 -> constraints.minWidth
            previousWidthPx > 0 -> previousWidthPx
            else -> DEFAULT_PREFETCH_TEXT_WIDTH_PX
        }
    }
}

internal data class PrefetchedParagraphLayout(
    val key: TextPrefetchKey,
    val paragraphIntrinsics: ParagraphIntrinsics,
    val paragraph: Paragraph,
    val constraints: Constraints,
    val layoutSize: IntSize,
    val didOverflow: Boolean,
    val layoutDirection: LayoutDirection,
)

internal data class TextPrefetchKey(
    val text: String,
    val styleHash: Int,
    val densityBits: Int,
    val fontScaleBits: Int,
    val layoutDirectionOrdinal: Int,
    val resolverHash: Int,
    val overflowOrdinal: Int,
    val softWrap: Boolean,
    val maxLines: Int,
    val minLines: Int,
    val maxWidth: Int,
    val maxHeight: Int,
)

internal object TextPrefetchSupport {
    private val lock = makeSynchronizedObject()
    private val scope = CoroutineScope(SupervisorJob() + textPrefetchWorkerCoroutineContext())
    private val cache = LinkedHashMap<TextPrefetchKey, CacheEntry>()
    private val recentlyEvictedKeys = LinkedHashSet<TextPrefetchKey>()

    private var memoStyleRef: TextStyle? = null
    private var memoStyleHash: Int = 0
    private var memoResolverRef: FontFamily.Resolver? = null
    private var memoResolverHash: Int = 0

    private fun styleHashOf(style: TextStyle): Int {
        if (memoStyleRef === style) return memoStyleHash
        val h = style.hashCode()
        memoStyleRef = style
        memoStyleHash = h
        return h
    }

    private fun resolverHashOf(resolver: FontFamily.Resolver): Int {
        if (memoResolverRef === resolver) return memoResolverHash
        val h = resolver.hashCode()
        memoResolverRef = resolver
        memoResolverHash = h
        return h
    }

    fun buildTextPrefetchKey(
        text: String,
        style: TextStyle,
        density: Density,
        layoutDirection: LayoutDirection,
        fontFamilyResolver: FontFamily.Resolver,
        overflow: TextOverflow,
        softWrap: Boolean,
        maxLines: Int,
        minLines: Int,
        constraints: Constraints,
    ): TextPrefetchKey = TextPrefetchKey(
        text = text,
        styleHash = styleHashOf(style),
        densityBits = density.density.toRawBits(),
        fontScaleBits = density.fontScale.toRawBits(),
        layoutDirectionOrdinal = layoutDirection.ordinal,
        resolverHash = resolverHashOf(fontFamilyResolver),
        overflowOrdinal = overflow.hashCode(),
        softWrap = softWrap,
        maxLines = maxLines,
        minLines = minLines,
        maxWidth = normalizeMaxWidth(constraints),
        maxHeight = normalizeMaxHeight(constraints),
    )

    fun query(key: TextPrefetchKey): TextPrefetchQueryResult {
        return synchronized(lock) {
            when (val entry = cache[key]) {
                is CacheEntry.Ready -> {
                    cache.remove(key)
                    cache[key] = entry
                    TextPrefetchQueryResult.Ready(entry.layout, entry.resultId)
                }
                is CacheEntry.Rejected,
                is CacheEntry.TracedRejected -> TextPrefetchQueryResult.Rejected(entry.resultId)
                is CacheEntry.Pending,
                is CacheEntry.TracedPending -> TextPrefetchQueryResult.Pending(entry.resultId)
                null ->
                    if (recentlyEvictedKeys.remove(key)) TextPrefetchQueryResult.Evicted
                    else TextPrefetchQueryResult.Absent
            }
        }
    }

    /**
     * Transfer ownership of a Ready prefetch entry to the caller.
     *
     * Must **remove** the entry (not LRU-touch). Leaving the same [Paragraph] in the cache while
     * [ParagraphLayoutCache] installs it and later calls [Paragraph.releaseNativeResources]
     * causes SIGSEGV in `Paragraph.nGetHeight` on the next fast-path install (closed `_ptr`).
     */
    fun tryConsume(key: TextPrefetchKey): PrefetchedParagraphLayout? {
        return synchronized(lock) {
            when (val entry = cache[key]) {
                is CacheEntry.Ready -> {
                    cache.remove(key)
                    entry.layout
                }
                is CacheEntry.Rejected,
                is CacheEntry.TracedRejected -> {
                    null
                }
                is CacheEntry.Pending,
                is CacheEntry.TracedPending -> {
                    null
                }
                null -> {
                    recentlyEvictedKeys.remove(key)
                    null
                }
            }
        }
    }

    /**
     * Drop all prefetch entries and eagerly close Ready [Paragraph] natives on the caller thread.
     * Paired with [androidx.compose.ui.text.platform.TextPlatformLayoutCache.clear] / low-memory trim.
     */
    fun clear() {
        synchronized(lock) {
            for (entry in cache.values) {
                releaseReadyNativeLocked(entry)
            }
            cache.clear()
            recentlyEvictedKeys.clear()
            memoStyleRef = null
            memoStyleHash = 0
            memoResolverRef = null
            memoResolverHash = 0
        }
    }

    fun areReady(keys: List<TextPrefetchKey>): Boolean =
        synchronized(lock) {
            keys.all { cache[it] is CacheEntry.Ready }
        }

    fun runTextPrefetchIfAbsent(
        key: TextPrefetchKey,
        text: String,
        resolvedStyle: TextStyle,
        density: Density,
        layoutDirection: LayoutDirection,
        fontFamilyResolver: FontFamily.Resolver,
        overflow: TextOverflow,
        softWrap: Boolean,
        maxLines: Int,
        minLines: Int,
        constraints: Constraints
    ) {
        val taskId = traceIdIfFull()
        val resultId = traceIdIfFull()
        val keyId = traceKeyId(key)
        LazyPrefetchTrace.textPoint("text_task_scheduled") { textIdentityFields(taskId, keyId) }
        val shouldRun =
            synchronized(lock) {
                when (cache[key]) {
                    is CacheEntry.Pending,
                    is CacheEntry.TracedPending,
                    is CacheEntry.Ready,
                    is CacheEntry.Rejected,
                    is CacheEntry.TracedRejected -> {
                        LazyPrefetchTrace.textPoint("text_task_rejected") {
                            "t=$taskId|k=$keyId|reason=already_cached"
                        }
                        false
                    }
                    null -> {
                        recentlyEvictedKeys.remove(key)
                        cache[key] = pendingEntry(taskId, resultId, keyId)
                        LazyPrefetchTrace.textPoint("text_result_pending") {
                            "t=$taskId|result=$resultId|k=$keyId"
                        }
                        trimLocked()
                        true
                    }
                }
            }
        if (!shouldRun) return

        val layout =
            runCatching {
                createPrefetchedParagraphLayout(
                    key = key,
                    text = text,
                    resolvedStyle = resolvedStyle,
                    density = density,
                    layoutDirection = layoutDirection,
                    fontFamilyResolver = fontFamilyResolver,
                    overflow = overflow,
                    softWrap = softWrap,
                    maxLines = maxLines,
                    minLines = minLines,
                    constraints = constraints
                )
            }.getOrNull()
        synchronized(lock) {
            val pending = cache[key]
            if (layout != null) {
                recentlyEvictedKeys.remove(key)
                cache[key] =
                    CacheEntry.Ready(
                        layout,
                        pending?.resultId ?: traceIdIfFull(),
                        pending?.keyId ?: traceKeyId(key),
                    )
                LazyPrefetchTrace.textPoint("text_result_ready") {
                    "t=${pending?.taskId ?: 0}|result=${pending?.resultId ?: 0}|" +
                        "k=${pending?.keyId ?: traceKeyId(key)}"
                }
            } else {
                recentlyEvictedKeys.remove(key)
                cache[key] =
                    rejectedEntry(
                        pending?.taskId ?: 0L,
                        pending?.resultId ?: traceIdIfFull(),
                        pending?.keyId ?: traceKeyId(key),
                    )
                LazyPrefetchTrace.textPoint("text_result_rejected") {
                    "t=${pending?.taskId ?: 0}|result=${pending?.resultId ?: 0}|" +
                        "k=${pending?.keyId ?: traceKeyId(key)}|reason=producer_failed"
                }
            }
            trimLocked()
        }
    }

    fun scheduleIfAbsent(
        key: TextPrefetchKey,
        producer: () -> PrefetchedParagraphLayout?,
    ) {
        if (!ComposeFoundationFlags.isTextLayoutOffloadInPrefetchEnabled) return
        val taskId = traceIdIfFull()
        val resultId = traceIdIfFull()
        val keyId = traceKeyId(key)
        LazyPrefetchTrace.textPoint("text_task_scheduled") { textIdentityFields(taskId, keyId) }
        val shouldLaunch =
            synchronized(lock) {
                when (cache[key]) {
                    is CacheEntry.Pending,
                    is CacheEntry.TracedPending,
                    is CacheEntry.Ready,
                    is CacheEntry.Rejected,
                    is CacheEntry.TracedRejected -> {
                        LazyPrefetchTrace.textPoint("text_task_rejected") {
                            "t=$taskId|k=$keyId|reason=already_cached"
                        }
                        false
                    }
                    null -> {
                        recentlyEvictedKeys.remove(key)
                        cache[key] = pendingEntry(taskId, resultId, keyId)
                        LazyPrefetchTrace.textPoint("text_result_pending") {
                            "t=$taskId|result=$resultId|k=$keyId"
                        }
                        trimLocked()
                        true
                    }
                }
            }
        if (!shouldLaunch) return

        LazyPrefetchTrace.textSection("launch_worker", fields = { "t=$taskId|result=$resultId" }) {
            scope.launch(CoroutineName("prefetch-text-layout")) {
                val layout =
                    runCatching(producer).getOrNull()
                synchronized(lock) {
                    if (layout != null) {
                        recentlyEvictedKeys.remove(key)
                        cache[key] = CacheEntry.Ready(layout, resultId, keyId)
                        LazyPrefetchTrace.textPoint("text_result_ready") {
                            "t=$taskId|result=$resultId|k=$keyId"
                        }
                    } else {
                        recentlyEvictedKeys.remove(key)
                        cache[key] = rejectedEntry(taskId, resultId, keyId)
                        LazyPrefetchTrace.textPoint("text_result_rejected") {
                            "t=$taskId|result=$resultId|k=$keyId|reason=producer_failed"
                        }
                    }
                    trimLocked()
                }
            }
        }
    }

    private fun trimLocked() {
        while (cache.size > PREFETCH_TEXT_CACHE_LIMIT) {
            val eldest = cache.entries.firstOrNull() ?: return
            val eldestKey = eldest.key
            val eldestEntry = eldest.value
            cache.remove(eldestKey)
            markEvictedLocked(eldestKey)
            releaseReadyNativeLocked(eldestEntry)
            val resultId = eldestEntry.resultId
            if (resultId != 0L) {
                LazyPrefetchTrace.textPoint("text_result_evicted") {
                    "result=$resultId|k=${eldestEntry.keyId}|reason=lru"
                }
            }
        }
    }

    private fun releaseReadyNativeLocked(entry: CacheEntry) {
        if (entry is CacheEntry.Ready) {
            entry.layout.paragraph.releaseNativeResources()
        }
    }

    private fun markEvictedLocked(key: TextPrefetchKey) {
        recentlyEvictedKeys.remove(key)
        recentlyEvictedKeys.add(key)
        while (recentlyEvictedKeys.size > PREFETCH_TEXT_EVICTED_KEYS_LIMIT) {
            val eldestKey = recentlyEvictedKeys.firstOrNull() ?: return
            recentlyEvictedKeys.remove(eldestKey)
        }
    }

    private fun normalizeMaxWidth(constraints: Constraints): Int {
        // Width is intentionally excluded from the cache key. The item-level constraints available
        // after apply are often wider than the nested Text constraints used when the item becomes
        // visible. We validate width safety when consuming the cache instead.
        return Constraints.Infinity
    }

    private fun normalizeMaxHeight(constraints: Constraints): Int {
        // For simple text Paragraph layout, line breaking is driven by width/maxLines rather than
        // parent clipping height. Keeping height out of the key avoids false misses between the
        // item-level prefetch constraints and the nested Text measure constraints.
        return Constraints.Infinity
    }

    sealed interface CacheEntry {
        val taskId: Long
        val resultId: Long
        val keyId: Long

        data object Pending : CacheEntry {
            override val taskId = 0L
            override val resultId = 0L
            override val keyId = 0L
        }

        data class TracedPending(
            override val taskId: Long,
            override val resultId: Long,
            override val keyId: Long,
        ) : CacheEntry

        data object Rejected : CacheEntry {
            override val taskId = 0L
            override val resultId = 0L
            override val keyId = 0L
        }

        data class TracedRejected(
            override val taskId: Long,
            override val resultId: Long,
            override val keyId: Long,
        ) : CacheEntry

        data class Ready(
            val layout: PrefetchedParagraphLayout,
            override val resultId: Long,
            override val keyId: Long,
        ) : CacheEntry {
            override val taskId = 0L
        }
    }

    fun schedulePrefetchLayoutBatch(
        nodes: List<PrefetchTextNode>,
        constraints: Constraints,
    ): List<TextPrefetchKey> {
        if (!ComposeFoundationFlags.isTextLayoutOffloadInPrefetchEnabled) {
            return emptyList()
        }
        if (nodes.isEmpty()) {
            return emptyList()
        }

        val context = nodes.firstNotNullOfOrNull { it.capturePrefetchContext() }
            ?: return emptyList()
        val density = context.first
        val layoutDirection = context.second

        val nodesToPrefetch = ArrayList<PrefetchTextNode>(nodes.size)
        val keys = ArrayList<TextPrefetchKey>(nodes.size)
        nodes.forEach { node ->
            val key = node.buildTextPrefetchKey(constraints)
            if (key != null) {
                nodesToPrefetch.add(node)
                keys.add(key)
                val context = LazyPrefetchTrace.currentContext()
                LazyPrefetchTrace.textPoint("text_node_collected") {
                    "o=${context?.ownerId ?: 0}|p=${context?.precomposeId ?: 0}|" +
                        "n=${LazyPrefetchTrace.shortId(node)}|k=${traceKeyId(key)}"
                }
            }
        }
        if (keys.isEmpty()) {
            return emptyList()
        }

        trace("compose:text:prefetch:batch:launch_worker") {
            scope.launch(CoroutineName("prefetch-text-layout-batch")) {
                for (index in keys.indices) {
                    trace("compose:text:prefetch:batch:worker_execute_node") {
                        runCatching {
                            nodesToPrefetch[index].prefetchLayout(
                                keys[index], constraints, density, layoutDirection
                            )
                        }
                    }
                }
            }
        }
        return keys
    }
}

private fun pendingEntry(
    taskId: Long,
    resultId: Long,
    keyId: Long,
): TextPrefetchSupport.CacheEntry =
    if (resultId == 0L) {
        TextPrefetchSupport.CacheEntry.Pending
    } else {
        TextPrefetchSupport.CacheEntry.TracedPending(taskId, resultId, keyId)
    }

private fun rejectedEntry(
    taskId: Long,
    resultId: Long,
    keyId: Long,
): TextPrefetchSupport.CacheEntry =
    if (resultId == 0L) {
        TextPrefetchSupport.CacheEntry.Rejected
    } else {
        TextPrefetchSupport.CacheEntry.TracedRejected(taskId, resultId, keyId)
    }

internal sealed interface TextPrefetchQueryResult {
    data class Ready(val layout: PrefetchedParagraphLayout, val resultId: Long) :
        TextPrefetchQueryResult

    data class Pending(val resultId: Long) : TextPrefetchQueryResult

    data class Rejected(val resultId: Long) : TextPrefetchQueryResult

    data object Evicted : TextPrefetchQueryResult

    data object Absent : TextPrefetchQueryResult
}

private fun traceIdIfFull(): Long =
    if (LazyPrefetchTrace.isEnabled(LazyPrefetchTraceLevel.Full)) LazyPrefetchTrace.nextId() else 0L

private fun traceKeyId(key: TextPrefetchKey): Long =
    if (LazyPrefetchTrace.isEnabled(LazyPrefetchTraceLevel.Full)) {
        LazyPrefetchTrace.shortId(key)
    } else {
        0L
    }

private fun textIdentityFields(taskId: Long, keyId: Long): String {
    val context = LazyPrefetchTrace.currentContext()
    return "t=$taskId|k=$keyId|o=${context?.ownerId ?: 0}|" + "p=${context?.precomposeId ?: 0}"
}

internal fun ParagraphLayoutCache.maybeSchedulePrefetchedParagraph(
    text: String,
    style: TextStyle,
    density: Density,
    layoutDirection: LayoutDirection,
    fontFamilyResolver: FontFamily.Resolver,
    overflow: TextOverflow,
    softWrap: Boolean,
    maxLines: Int,
    minLines: Int,
    constraints: Constraints,
) {
    if (!ComposeFoundationFlags.isTextLayoutOffloadInPrefetchEnabled) return
    if (btmEnabled || !TextPrefetchMeasureContext.isActive()) return
    if (!isSimpleTextPrefetchEligible(text, maxLines)) return

    val key =
        TextPrefetchSupport.buildTextPrefetchKey(
            text = text,
            style = style,
            density = density,
            layoutDirection = layoutDirection,
            fontFamilyResolver = fontFamilyResolver,
            overflow = overflow,
            softWrap = softWrap,
            maxLines = maxLines,
            minLines = minLines,
            constraints = constraints,
        )

    TextPrefetchSupport.scheduleIfAbsent(key) {
        createPrefetchedParagraphLayout(
            key = key,
            text = text,
            resolvedStyle = resolveDefaults(style, layoutDirection),
            density = density,
            layoutDirection = layoutDirection,
            fontFamilyResolver = fontFamilyResolver,
            overflow = overflow,
            softWrap = softWrap,
            maxLines = maxLines,
            minLines = minLines,
            constraints = constraints,
        )
    }
}

internal fun scheduleTextPrefetchNow(
    text: String,
    style: TextStyle,
    density: Density,
    layoutDirection: LayoutDirection,
    fontFamilyResolver: FontFamily.Resolver,
    overflow: TextOverflow,
    softWrap: Boolean,
    maxLines: Int,
    minLines: Int,
    constraints: Constraints,
): TextPrefetchKey? {
    if (!ComposeFoundationFlags.isTextLayoutOffloadInPrefetchEnabled) return null
    if (!isSimpleTextPrefetchEligible(text, maxLines)) return null

    val key =
        TextPrefetchSupport.buildTextPrefetchKey(
            text = text,
            style = style,
            density = density,
            layoutDirection = layoutDirection,
            fontFamilyResolver = fontFamilyResolver,
            overflow = overflow,
            softWrap = softWrap,
            maxLines = maxLines,
            minLines = minLines,
            constraints = constraints,
        )
    TextPrefetchSupport.scheduleIfAbsent(key) {
        createPrefetchedParagraphLayout(
            key = key,
            text = text,
            resolvedStyle = resolveDefaults(style, layoutDirection),
            density = density,
            layoutDirection = layoutDirection,
            fontFamilyResolver = fontFamilyResolver,
            overflow = overflow,
            softWrap = softWrap,
            maxLines = maxLines,
            minLines = minLines,
            constraints = constraints,
        )
    }
    return key
}

internal fun ParagraphLayoutCache.buildPrefetchKeyOrNull(
    text: String,
    style: TextStyle,
    density: Density?,
    layoutDirection: LayoutDirection,
    fontFamilyResolver: FontFamily.Resolver,
    overflow: TextOverflow,
    softWrap: Boolean,
    maxLines: Int,
    minLines: Int,
    constraints: Constraints,
): TextPrefetchKey? {
    if (!ComposeFoundationFlags.isTextLayoutOffloadInPrefetchEnabled) return null
    if (density == null || !isSimpleTextPrefetchEligible(text, maxLines)) {
        return null
    }
    return TextPrefetchSupport.buildTextPrefetchKey(
        text = text,
        style = style,
        density = density,
        layoutDirection = layoutDirection,
        fontFamilyResolver = fontFamilyResolver,
        overflow = overflow,
        softWrap = softWrap,
        maxLines = maxLines,
        minLines = minLines,
        constraints = constraints,
    )
}

internal fun createPrefetchedParagraphLayout(
    key: TextPrefetchKey,
    text: String,
    resolvedStyle: TextStyle,
    density: Density,
    layoutDirection: LayoutDirection,
    fontFamilyResolver: FontFamily.Resolver,
    overflow: TextOverflow,
    softWrap: Boolean,
    maxLines: Int,
    minLines: Int,
    constraints: Constraints,
    btmPreparation: Boolean = false,
): PrefetchedParagraphLayout? {
    val normalizedConstraints =
        Constraints(
            minWidth = 0,
            maxWidth = key.maxWidth,
            minHeight = 0,
            maxHeight = key.maxHeight,
        )
    val paragraphIntrinsics =
        ParagraphIntrinsics(
            text = text,
            style = resolvedStyle,
            annotations = listOf(),
            density = density,
            fontFamilyResolver = fontFamilyResolver,
            placeholders = listOf(),
            softWrap = if (btmPreparation) softWrap else true,
        )
    val paragraph =
        Paragraph(
            paragraphIntrinsics = paragraphIntrinsics,
            constraints =
                finalConstraints(
                    normalizedConstraints,
                    softWrap,
                    overflow,
                    paragraphIntrinsics.maxIntrinsicWidth,
                ),
            maxLines = finalMaxLines(softWrap, overflow, maxLines),
            overflow = overflow,
        )

    if (!btmPreparation && paragraph.lineCount != 1) {
        return null
    }
    val layoutSize =
        normalizedConstraints.constrain(
            IntSize(paragraph.width.ceilToIntPx(), paragraph.height.ceilToIntPx())
        )
    val didOverflow =
        overflow != TextOverflow.Visible &&
            (layoutSize.width < paragraph.width || layoutSize.height < paragraph.height)
    return PrefetchedParagraphLayout(
        key = key,
        paragraphIntrinsics = paragraphIntrinsics,
        paragraph = paragraph,
        constraints = normalizedConstraints,
        layoutSize = layoutSize,
        didOverflow = didOverflow,
        layoutDirection = layoutDirection,
    )
}
