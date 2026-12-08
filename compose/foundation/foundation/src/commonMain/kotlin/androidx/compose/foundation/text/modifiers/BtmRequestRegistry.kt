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

import androidx.compose.foundation.platform.makeSynchronizedObject
import androidx.compose.foundation.platform.synchronized
import androidx.compose.ui.util.trace
import kotlin.time.TimeSource

// Scoped to composition. Nested precompose-only children may borrow the measuring parent's owner.
internal expect var currentBtmOwner: OwnerToken?

internal inline fun <T> withBtmOwner(
    owner: OwnerToken?,
    block: () -> T,
): T {
    val previous = currentBtmOwner
    currentBtmOwner = owner
    return try {
        block()
    } finally {
        currentBtmOwner = previous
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

/**
 * Request-side bookkeeping for [TextPreparationCoordinator]. An entry lives from the first
 * measuring prefetch pass until the owning Lazy request completes or is disposed.
 *
 * Different UI threads can own different requests. The map lock only protects lookup and
 * membership. Each request's passes, registration and release are serialized by its Lazy owner;
 * workers only see the existing coordinator task records.
 */
internal class BtmRequestRegistry {
    private val lock = makeSynchronizedObject()
    private val requests = mutableMapOf<OwnerToken, RequestDemands>()

    private class RequestDemands(
        val itemIndex: Int,
        val budget: TextPreparationSubmissionBudget,
        var recoveryEpoch: Long,
    ) {
        val demands = LinkedHashMap<Any, Demand>()
        val pending = linkedSetOf<Any>()
        var budgetDeferred = 0
        var blockedRetryEpoch: Long? = null
        var readyAtEpoch: Long? = null
    }

    private class Demand(
        val submit: () -> Boolean,
        val ready: () -> Boolean,
        val needsRecovery: () -> Boolean,
    ) {
        var accepted = false
        var rejectedAtEpoch: Long? = null
        var recoveryUsed = false
    }

    fun open(
        itemIndex: Int,
        budget: TextPreparationSubmissionBudget = TextPreparationSubmissionBudget(),
    ): OwnerToken {
        val owner = OwnerToken.next()
        val request = RequestDemands(itemIndex, budget, TextPreparationCoordinator.currentRecoveryEpoch())
        synchronized(lock) { requests[owner] = request }
        return owner
    }

    private fun requestFor(owner: OwnerToken): RequestDemands? = synchronized(lock) { requests[owner] }

    fun isActive(owner: OwnerToken): Boolean = requestFor(owner) != null

    fun beginPass(owner: OwnerToken, availableTimeNanos: Long) {
        val request = requestFor(owner) ?: return
        request.budget.begin(availableTimeNanos)
        request.budgetDeferred = 0
    }

    fun endPass(owner: OwnerToken) {
        val request = requestFor(owner) ?: return
        request.budget.end()
        if (request.budgetDeferred != 0) {
            trace("compose:text:prepare:btm_budget:item=${request.itemIndex}:deferred=${request.budgetDeferred}") {}
        }
    }

    fun registerTextStringSimple(
        owner: OwnerToken,
        key: TextStringSimplePrefetchKey,
        producer: () -> PrefetchedParagraphLayout?,
    ): Boolean =
        register(owner, key, "text_string_simple") {
            Demand(
                submit = {
                    TextPreparationCoordinator.scheduleTextStringSimpleIfAbsent(
                        owner,
                        key,
                        producer,
                    )
                },
                ready = { TextPreparationCoordinator.tryConsume(key) != null },
                needsRecovery = { TextPreparationCoordinator.needsTextStringSimpleRecovery(key) },
            )
        }

    fun registerTextAnnotatedString(
        owner: OwnerToken,
        key: TextAnnotatedStringPrefetchKey,
    ): Boolean {
        if (!isTextAnnotatedStringPreparationSupported(key)) return false
        return register(owner, key, "text_annotated_string") { itemIndex ->
            Demand(
                submit = {
                    val accepted = scheduleTextAnnotatedStringPreparation(owner, key, "BTM")
                    trace("btm_text_annotated_string:request:item=$itemIndex:owner=${owner.id}:textHash=${key.textHash}:src=BTM:accepted=$accepted") {}
                    accepted
                },
                ready = { TextPreparationCoordinator.isTextAnnotatedStringReady(key) },
                needsRecovery = { TextPreparationCoordinator.needsTextAnnotatedStringRecovery(key) },
            )
        }
    }

    private inline fun register(
        owner: OwnerToken,
        key: Any,
        kind: String,
        createDemand: (Int) -> Demand,
    ): Boolean {
        if (!btmEnabled) return false
        val request = requestFor(owner) ?: return false
        request.demands[key]?.let { return it.accepted }
        if (request.demands.size >= 256) {
            trace("btm:registration_limit:item=${request.itemIndex}:kind=$kind") {}
            return false
        }
        val demand = createDemand(request.itemIndex)
        request.readyAtEpoch = null
        request.demands[key] = demand
        request.pending.add(key)
        request.blockedRetryEpoch = null
        trace("btm:register:item=${request.itemIndex}:kind=$kind") {}
        attemptAdmission(request, key, demand)
        return demand.accepted
    }

    // False means that the pass ran out of time before asking the coordinator for a slot.
    private fun attemptAdmission(request: RequestDemands, key: Any, demand: Demand): Boolean {
        if (!request.budget.hasTime()) {
            request.budgetDeferred++
            return false
        }
        demand.accepted = request.budget.submit {
            val epoch = TextPreparationCoordinator.currentAdmissionEpoch()
            val accepted = demand.submit()
            demand.rejectedAtEpoch = if (accepted) null else epoch
            accepted
        }
        if (demand.accepted) request.pending.remove(key)
        return true
    }

    private fun requeueTerminalDemands(request: RequestDemands) {
        val epoch = TextPreparationCoordinator.currentRecoveryEpoch()
        if (request.recoveryEpoch == epoch) return
        request.recoveryEpoch = epoch
        var requeued = 0
        for ((key, demand) in request.demands) {
            if (demand.accepted && !demand.recoveryUsed && demand.needsRecovery()) {
                demand.accepted = false
                demand.recoveryUsed = true
                demand.rejectedAtEpoch = null
                request.pending.add(key)
                requeued++
            }
        }
        if (requeued != 0) {
            request.blockedRetryEpoch = null
            trace("btm:requeue_terminal:item=${request.itemIndex}:count=$requeued") {}
        }
    }

    fun retry(owner: OwnerToken, availableTimeNanos: Long) {
        if (!btmEnabled || availableTimeNanos <= 0L) return
        val request = requestFor(owner) ?: return
        requeueTerminalDemands(request)
        if (request.pending.isEmpty()) return
        val epoch = TextPreparationCoordinator.currentAdmissionEpoch()
        if (request.blockedRetryEpoch == epoch) return
        request.budget.begin(availableTimeNanos)
        var exhaustedBudget = false
        try {
            for (key in request.pending.toList()) {
                val demand = request.demands.getValue(key)
                if (demand.rejectedAtEpoch == epoch) continue
                if (!attemptAdmission(request, key, demand)) {
                    exhaustedBudget = true
                    break
                }
            }
        } finally {
            request.budget.end()
        }
        // A capacity rejection waits for a coordinator change. A budget deferral can retry next pass.
        request.blockedRetryEpoch = if (exhaustedBudget) null else epoch
        trace("btm:retry:item=${request.itemIndex}:pending=${request.pending.size}:epoch=$epoch") {}
    }

    fun isReady(owner: OwnerToken): Boolean {
        val request = requestFor(owner) ?: return false
        val epoch = TextPreparationCoordinator.currentRecoveryEpoch()
        if (request.readyAtEpoch == epoch) return true
        val ready = request.pending.isEmpty() && request.demands.values.all { it.accepted && it.ready() }
        if (ready && TextPreparationCoordinator.currentRecoveryEpoch() == epoch) {
            request.readyAtEpoch = epoch
            return true
        }
        return false
    }

    fun release(owner: OwnerToken) {
        synchronized(lock) { requests.remove(owner) } ?: return
        TextPreparationCoordinator.releaseTextStringSimpleOwner(owner)
        TextPreparationCoordinator.releaseTextAnnotatedStringOwner(owner)
    }
}
