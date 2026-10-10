/*
 * Copyright 2026 The Android Open Source Project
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

package androidx.compose.ui.platform

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.util.trace
import kotlin.time.TimeSource

/** Controls the additional lazy-prefetch profiling events. */
@InternalComposeUiApi
enum class LazyPrefetchTraceLevel {
    Off,
    Core,
    Full,
}

/** Correlation identity shared by the lazy-prefetch producer and consumer paths. */
@InternalComposeUiApi
data class LazyPrefetchTraceContext(
    val ownerId: Long,
    val requestId: Long,
    val precomposeId: Long,
    val itemIndex: Int,
    val itemKeyId: Long,
) {
    internal var terminalState: LazyPrefetchTraceTerminalState =
        LazyPrefetchTraceTerminalState.Pending

    internal var expectedTextNodes: Int = 0
}

internal enum class LazyPrefetchTraceTerminalState {
    Pending,
    Claimed,
    Consumed,
    Cancelled,
    Discarded,
}

/** Correlation identity for one placeable premeasure attempt. */
@InternalComposeUiApi
data class LazyPrefetchPremeasureTraceContext(
    val ownerId: Long,
    val precomposeId: Long,
    val placeableIndex: Int,
    val premeasureAttemptId: Long,
)

/** Correlation identity for the first formal measurement of one prefetched item. */
@InternalComposeUiApi
data class LazyPrefetchItemMeasureTraceContext(
    val ownerId: Long,
    val precomposeId: Long,
    val itemMeasureAttemptId: Long,
    val criticalFrameId: Long,
)

/**
 * Emits optional profiling events without changing the existing prefetch control flow.
 *
 * Configure this once during process startup. Enabling it after prefetch objects already exist can
 * produce left-censored lifecycles in the captured trace.
 */
@InternalComposeUiApi
object LazyPrefetchTrace {
    @PublishedApi internal const val Prefix = "compose:lazy:prefetch:"

    @PublishedApi internal var activeContext: LazyPrefetchTraceContext? = null
    @PublishedApi internal var activePremeasureContext: LazyPrefetchPremeasureTraceContext? = null
    @PublishedApi internal var activeItemMeasureContext: LazyPrefetchItemMeasureTraceContext? = null
    @PublishedApi internal var activeFrameId = 0L
    @PublishedApi internal val nextIdentity = AtomicInt(0)
    @PublishedApi internal val timestampOrigin = TimeSource.Monotonic.markNow()

    /** The additional event level. It is [LazyPrefetchTraceLevel.Off] by default. */
    var level: LazyPrefetchTraceLevel = LazyPrefetchTraceLevel.Off

    fun isEnabled(requiredLevel: LazyPrefetchTraceLevel): Boolean =
        level.ordinal >= requiredLevel.ordinal

    fun nextId(): Long = nextIdentity.addAndGet(1).toLong()

    fun shortId(value: Any?): Long = value?.hashCode()?.toUInt()?.toLong() ?: 0L

    fun currentContext(): LazyPrefetchTraceContext? = activeContext

    fun currentPremeasureContext(): LazyPrefetchPremeasureTraceContext? = activePremeasureContext

    fun currentItemMeasureContext(): LazyPrefetchItemMeasureTraceContext? = activeItemMeasureContext

    fun currentFrameId(): Long = activeFrameId

    fun timestampNanos(): Long = timestampOrigin.elapsedNow().inWholeNanoseconds

    fun markCancelled(context: LazyPrefetchTraceContext?) {
        if (context?.terminalState == LazyPrefetchTraceTerminalState.Pending) {
            context.terminalState = LazyPrefetchTraceTerminalState.Cancelled
        }
    }

    fun recordExpectedTextNodes(context: LazyPrefetchTraceContext?, count: Int) {
        if (context != null) context.expectedTextNodes = count
    }

    inline fun point(
        event: String,
        requiredLevel: LazyPrefetchTraceLevel = LazyPrefetchTraceLevel.Core,
        fields: () -> String = { "" },
    ) {
        if (!isEnabled(requiredLevel)) return
        val suffix = fields()
        trace(if (suffix.isEmpty()) Prefix + event else Prefix + event + "|" + suffix) {}
    }

    // issue#364: keep the hot measurement path free of inlined trace closures.
    // The old inline version duplicated the caller's block lambda into two
    // copies (one for the early-return path, one inside trace{}), which in
    // un-optimized builds gave MeasurePassDelegate.remeasure a ~68 KB stack
    // frame and overflowed the ArkJS stack during deep measurement passes.
    // Callers in remeasure now go through the non-inline sectionNoInline;
    // this inline variant is kept for call sites outside the measure hot path.
    inline fun <T> section(
        event: String,
        requiredLevel: LazyPrefetchTraceLevel = LazyPrefetchTraceLevel.Core,
        noinline fields: () -> String = { "" },
        noinline block: () -> T,
    ): T {
        if (!isEnabled(requiredLevel)) return block()
        return sectionNoInline(event, requiredLevel, fields, block)
    }

    @PublishedApi
    internal fun <T> sectionNoInline(
        event: String,
        requiredLevel: LazyPrefetchTraceLevel,
        fields: () -> String,
        block: () -> T,
    ): T {
        if (!isEnabled(requiredLevel)) return block()
        val suffix = fields()
        return trace(if (suffix.isEmpty()) Prefix + event else Prefix + event + "|" + suffix) {
            block()
        }
    }

    inline fun textPoint(event: String, fields: () -> String = { "" }) {
        if (!isEnabled(LazyPrefetchTraceLevel.Full)) return
        val suffix = fields()
        trace(
            if (suffix.isEmpty()) "compose:text:prefetch:$event"
            else "compose:text:prefetch:$event|$suffix"
        ) {}
    }

    inline fun <T> textSection(event: String, fields: () -> String = { "" }, block: () -> T): T {
        if (!isEnabled(LazyPrefetchTraceLevel.Full)) return block()
        val suffix = fields()
        return trace(
            if (suffix.isEmpty()) "compose:text:prefetch:$event"
            else "compose:text:prefetch:$event|$suffix"
        ) {
            block()
        }
    }

    inline fun <T> withContext(context: LazyPrefetchTraceContext, block: () -> T): T {
        if (level == LazyPrefetchTraceLevel.Off) return block()
        val previous = activeContext
        activeContext = context
        return try {
            block()
        } finally {
            activeContext = previous
        }
    }

    inline fun <T> withPremeasureContext(
        context: LazyPrefetchPremeasureTraceContext,
        block: () -> T,
    ): T {
        if (level == LazyPrefetchTraceLevel.Off) return block()
        val previous = activePremeasureContext
        activePremeasureContext = context
        return try {
            block()
        } finally {
            activePremeasureContext = previous
        }
    }

    // issue#364: non-inline variant used by the measure hot path (see section comment).
    inline fun <T> withItemMeasureContext(
        context: LazyPrefetchItemMeasureTraceContext,
        noinline block: () -> T,
    ): T {
        if (level == LazyPrefetchTraceLevel.Off) return block()
        return withItemMeasureContextNoInline(context, block)
    }

    @PublishedApi
    internal fun <T> withItemMeasureContextNoInline(
        context: LazyPrefetchItemMeasureTraceContext,
        block: () -> T,
    ): T {
        if (level == LazyPrefetchTraceLevel.Off) return block()
        val previous = activeItemMeasureContext
        activeItemMeasureContext = context
        return try {
            block()
        } finally {
            activeItemMeasureContext = previous
        }
    }

    inline fun <T> withFrame(frameId: Long, block: () -> T): T {
        if (level == LazyPrefetchTraceLevel.Off) return block()
        val previous = activeFrameId
        activeFrameId = frameId
        return try {
            block()
        } finally {
            activeFrameId = previous
        }
    }
}
