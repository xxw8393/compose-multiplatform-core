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

package androidx.compose.foundation.text.modifiers

import androidx.compose.foundation.ComposeFoundationFlags
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.MultiParagraphIntrinsics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.SystemFontFamily
import androidx.compose.ui.text.resolveDefaults
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.util.trace
import kotlin.time.TimeSource

internal expect val isOhosBtmPlatform: Boolean
internal val btmEnabled: Boolean
    get() =
        isOhosBtmPlatform &&
            ComposeFoundationFlags.isBtmTextPreparationEnabled &&
            ComposeFoundationFlags.isTextLayoutOffloadInPrefetchEnabled

// Scoped to composition. Nested precompose-only children may borrow a measuring parent's session.
internal expect var currentRichTextPreparationSession: RichTextPreparationSession?

internal inline fun <T> withRichTextPreparationSession(
    session: RichTextPreparationSession?,
    block: () -> T,
): T {
    val previous = currentRichTextPreparationSession
    currentRichTextPreparationSession = session
    return try {
        block()
    } finally {
        currentRichTextPreparationSession = previous
    }
}

/** Limits UI-thread preparation inside one composition pass, not worker lifetime. */
internal class TextPreparationSubmissionBudget(
    private val now: () -> Long = run {
        val origin = TimeSource.Monotonic.markNow()
        val readTime: () -> Long = { origin.elapsedNow().inWholeNanoseconds }
        readTime
    }
) {
    private var started = 0L
    private var available = 0L
    private var allowance = 0L
    private var spent = 0L

    fun begin(availableTimeNanos: Long) {
        started = now()
        available = availableTimeNanos.coerceAtLeast(0L)
        // Reserve most of this pass for composition and its pause bookkeeping.
        allowance = minOf(1_000_000L, available / 4)
        spent = 0L
    }

    fun hasTime(): Boolean = spent < allowance && now() - started < available

    fun <T> submit(block: () -> T): T {
        val start = now()
        return try {
            block()
        } finally {
            spent += now() - start
        }
    }

    fun end() {
        available = 0L
        allowance = 0L
    }
}

/** One measuring request owns the lifetime of all registered BTM demands. */
internal class RichTextPreparationSession(
    val owner: OwnerToken,
    private val itemIndex: Int,
    private val submissionBudget: TextPreparationSubmissionBudget =
        TextPreparationSubmissionBudget(),
) {
    var isActive = true
        private set

    private var budgetDeferred = 0

    fun beginCompositionPass(availableTimeNanos: Long) {
        submissionBudget.begin(availableTimeNanos)
        budgetDeferred = 0
    }

    fun endCompositionPass() {
        submissionBudget.end()
        if (budgetDeferred != 0) {
            trace("compose:text:prepare:btm_budget:item=$itemIndex:deferred=$budgetDeferred") {}
        }
    }

    // Called on the composition/prefetch thread; the worker captures only key input.
    fun submit(key: RichTextPrefetchKey, source: String): Boolean {
        if (!isActive) return false
        val accepted = scheduleRichTextPreparation(owner, key, source)
        trace(
            "btm_rich:request:item=$itemIndex:owner=${owner.id}:textHash=${key.textHash}:src=$source:accepted=$accepted"
        ) {}
        return accepted
    }

    // Immutable composition inputs only: no traversal or retained LayoutNode/Text node.
    // This is a bounded admission-retry registry, not a second worker queue.
    private class BtmDemand(
        val submit: () -> Boolean,
        val ready: () -> Boolean,
        val needsRecovery: () -> Boolean,
    ) {
        var accepted = false
        var rejectedAtEpoch: Long? = null
        var recoveryUsed = false
    }

    private val btmDemands = LinkedHashMap<Any, BtmDemand>()
    private val unsubmittedBtmKeys = linkedSetOf<Any>()
    private var blockedRetryEpoch: Long? = null
    private var btmReady = false
    private var btmReadyAtEpoch = -1L
    private var seenRecoveryEpoch = TextPreparationCoordinator.currentRecoveryEpoch()

    private fun requeueTerminalBtmDemands() {
        val epoch = TextPreparationCoordinator.currentRecoveryEpoch()
        if (seenRecoveryEpoch == epoch) return
        seenRecoveryEpoch = epoch
        var requeued = 0
        for ((key, demand) in btmDemands) {
            if (demand.accepted && !demand.recoveryUsed && demand.needsRecovery()) {
                demand.accepted = false
                demand.recoveryUsed = true
                demand.rejectedAtEpoch = null
                unsubmittedBtmKeys.add(key)
                requeued++
            }
        }
        if (requeued != 0) {
            blockedRetryEpoch = null
            trace("btm:requeue_terminal:item=$itemIndex:count=$requeued") {}
        }
    }

    internal var btmAdmissionAttempts = 0
        private set

    private fun registerBtmDemand(key: Any, kind: String, demand: BtmDemand): Boolean {
        if (!isActive || !btmEnabled) return false
        btmDemands[key]?.let {
            return it.accepted
        }
        if (btmDemands.size >= 256) {
            trace("btm:registration_limit:item=$itemIndex:kind=$kind") {}
            return false // Foreground always retains the normal synchronous path.
        }
        btmReady = false
        btmDemands[key] = demand
        unsubmittedBtmKeys.add(key)
        blockedRetryEpoch = null
        trace("btm:register:item=$itemIndex:kind=$kind") {}
        return trySubmitBtmDemand(key, demand)
    }

    private fun trySubmitBtmDemand(key: Any, demand: BtmDemand): Boolean {
        if (!isActive || !btmEnabled) return false
        if (!submissionBudget.hasTime()) {
            budgetDeferred++
            return false
        }
        btmAdmissionAttempts++
        demand.accepted =
            submissionBudget.submit {
                val epoch = TextPreparationCoordinator.currentAdmissionEpoch()
                val accepted = demand.submit()
                // Stamp only an actual rejection, never an input omitted by the budget.
                // Keep the start epoch so a concurrent capacity change permits a retry.
                demand.rejectedAtEpoch = if (accepted) null else epoch
                accepted
            }
        if (demand.accepted) unsubmittedBtmKeys.remove(key)
        return demand.accepted
    }

    fun submitBtmPlain(key: BtmPlainKey, producer: () -> PrefetchedParagraphLayout?): Boolean =
        registerBtmDemand(
            key,
            "plain",
            BtmDemand(
                submit = {
                    TextPreparationCoordinator.scheduleBtmPlainIfAbsent(owner, key, producer)
                },
                ready = { TextPreparationCoordinator.tryConsume(key) != null },
                needsRecovery = { TextPreparationCoordinator.needsPlainTextRecovery(key) },
            ),
        )

    fun submitBtmRich(key: RichTextPrefetchKey): Boolean {
        if (!isRichTextPreparationSupported(key)) return false
        return registerBtmDemand(
            key,
            "rich",
            BtmDemand(
                submit = { submit(key, "BTM") },
                ready = { TextPreparationCoordinator.isRichTextReady(key) },
                needsRecovery = { TextPreparationCoordinator.needsRichTextRecovery(key) },
            ),
        )
    }

    /** Retry only inputs already captured by BTM, within the current UI-thread budget. */
    fun retryBtmDemands(availableTimeNanos: Long) {
        if (!isActive || !btmEnabled) return
        if (availableTimeNanos <= 0L) return
        requeueTerminalBtmDemands()
        if (unsubmittedBtmKeys.isEmpty()) return
        val epoch = TextPreparationCoordinator.currentAdmissionEpoch()
        if (blockedRetryEpoch == epoch) return
        submissionBudget.begin(availableTimeNanos)
        var exhaustedBudget = false
        try {
            // One rejected rich key must not block an admissible plain key.
            // Snapshot removal is safe because accepted submissions mutate the set.
            for (key in unsubmittedBtmKeys.toList()) {
                val demand = btmDemands.getValue(key)
                // A rejected prefix must not spend each new pass's budget again.
                if (demand.rejectedAtEpoch == epoch) continue
                if (!submissionBudget.hasTime()) {
                    exhaustedBudget = true
                    break
                }
                val before = btmAdmissionAttempts
                trySubmitBtmDemand(key, demand)
                // Time can expire between the outer budget check and admission.
                if (btmAdmissionAttempts == before) {
                    exhaustedBudget = true
                    break
                }
            }
        } finally {
            submissionBudget.end()
        }
        // Budget-only omissions retry next pass. Capacity rejections wait for a
        // real coordinator change; use the start epoch to avoid losing a race.
        blockedRetryEpoch = if (exhaustedBudget) null else epoch
        trace("btm:retry:item=$itemIndex:pending=${unsubmittedBtmKeys.size}:epoch=$epoch") {}
    }

    fun areBtmDemandsReady(): Boolean {
        if (!isActive) return false
        val epoch = TextPreparationCoordinator.currentRecoveryEpoch()
        // Live owners pin Ready entries. Only explicit invalidation/failure can
        // invalidate this memo; new demands clear it at registration.
        if (btmReady && btmReadyAtEpoch == epoch) return true
        val ready =
            unsubmittedBtmKeys.isEmpty() && btmDemands.values.all { it.accepted && it.ready() }
        btmReady = ready && epoch == TextPreparationCoordinator.currentRecoveryEpoch()
        btmReadyAtEpoch = epoch
        return btmReady
    }

    fun release() {
        if (!isActive) return
        isActive = false
        submissionBudget.end()
        unsubmittedBtmKeys.clear()
        btmDemands.clear()
        TextPreparationCoordinator.releasePlainTextOwner(owner)
        TextPreparationCoordinator.releaseRichTextOwner(owner)
    }
}

/** Canonical input shared by composition-time registration and foreground lookup. */
internal fun buildRichTextPreparationKey(
    text: AnnotatedString,
    style: TextStyle,
    density: Density,
    layoutDirection: LayoutDirection,
    fontFamilyResolver: FontFamily.Resolver,
    softWrap: Boolean,
): RichTextPrefetchKey =
    RichTextPrefetchKey(
        annotatedString = text,
        resolvedStyle = resolveDefaults(style, layoutDirection),
        densityValue = density.density,
        fontScaleValue = density.fontScale,
        layoutDirection = layoutDirection,
        fontFamilyResolver = fontFamilyResolver,
        softWrap = softWrap,
    )

internal fun scheduleRichTextPreparation(
    owner: OwnerToken,
    key: RichTextPrefetchKey,
    source: String,
): Boolean {
    if (!isRichTextPreparationSupported(key)) return false
    return TextPreparationCoordinator.scheduleRichTextIfAbsent(owner, key, source) {
        MultiParagraphIntrinsics(
                annotatedString = key.annotatedString,
                style = key.resolvedStyle,
                density = Density(key.densityValue, key.fontScaleValue),
                fontFamilyResolver = key.fontFamilyResolver,
                placeholders = emptyList(),
                softWrap = key.softWrap,
            )
            .also { it.maxIntrinsicWidth }
    }
}

private fun isRichTextPreparationSupported(key: RichTextPrefetchKey): Boolean {
    // Filter unsupported input before entering the admission retry registry.
    fun isSystemFont(family: FontFamily?) = family == null || family is SystemFontFamily
    return isSystemFont(key.resolvedStyle.fontFamily) &&
        key.annotatedString.spanStyles.all { isSystemFont(it.item.fontFamily) }
}

internal data class RichTextPrefetchKey(
    val softWrap: Boolean,
    val annotatedString: AnnotatedString,
    val resolvedStyle: TextStyle,
    val densityValue: Float,
    val fontScaleValue: Float,
    val layoutDirection: LayoutDirection,
    val fontFamilyResolver: FontFamily.Resolver,
) {
    val textHash: Long = annotatedString.text.hashCode().toLong()

    override fun hashCode(): Int = annotatedString.hashCode() * 31 + resolvedStyle.hashCode()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RichTextPrefetchKey) return false
        // Full AnnotatedString comparison (text + all annotations + paragraph styles)
        if (softWrap != other.softWrap) return false
        if (annotatedString != other.annotatedString) return false
        if (resolvedStyle != other.resolvedStyle) return false
        if (densityValue != other.densityValue) return false
        if (fontScaleValue != other.fontScaleValue) return false
        if (layoutDirection != other.layoutDirection) return false
        // Resolver instance identity: same resolver object, not just same hash
        if (fontFamilyResolver !== other.fontFamilyResolver) return false
        return true
    }
}
