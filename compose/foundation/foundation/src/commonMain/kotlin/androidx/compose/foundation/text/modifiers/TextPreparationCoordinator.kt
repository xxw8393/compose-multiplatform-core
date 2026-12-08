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
import androidx.compose.ui.text.MultiParagraphIntrinsics
import androidx.compose.ui.util.trace
import kotlin.concurrent.Volatile
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val MAX_RUNNING_TASKS = 4
private const val MAX_QUEUED_TASKS = 32
private const val CACHE_LIMIT = 128
private val PreparedTextIdleTimeout = 60.seconds
private val RetainedTextStringSimpleTimeout = 120.seconds
private const val RETAINED_TEXT_STRING_SIMPLE_LIMIT = 48

internal expect var retainTextStringSimpleForReentry: Boolean
internal expect fun ensureTextStringSimpleRetentionMemoryCallback()

internal inline fun <T> withRetainedTextStringSimple(block: () -> T): T {
    ensureTextStringSimpleRetentionMemoryCallback()
    val previous = retainTextStringSimpleForReentry
    retainTextStringSimpleForReentry = true
    return try {
        block()
    } finally {
        retainTextStringSimpleForReentry = previous
    }
}

internal data class OwnerToken(val id: Long) {
    companion object {
        private val lock = makeSynchronizedObject()
        private var counter = 0L

        fun next(): OwnerToken =
            synchronized(lock) {
                counter++
                OwnerToken(counter)
            }
    }
}

private enum class TaskState {
    Queued,
    Running,
    Ready,
    Failed,
}

private class TaskRecord(
    val key: TextStringSimplePrefetchKey,
    var state: TaskState,
    var generation: Long,
    var layout: PrefetchedParagraphLayout?,
    var producer: (() -> PrefetchedParagraphLayout?)?,
    var owners: MutableSet<OwnerToken>? = null,
    var discardOnComplete: Boolean = false,
)

private val TextStringSimplePrefetchKey.traceLabel: String
    get() = "btm:textHash=${text.hashCode()}"

private val TextAnnotatedStringPrefetchKey.traceLabel: String
    get() = "btm_text_annotated_string:textHash=$textHash"

internal object TextPreparationCoordinator {
    val requests = BtmRequestRegistry()

    private val lock = makeSynchronizedObject()
    private val scope = CoroutineScope(SupervisorJob() + textPrefetchWorkerCoroutineContext())

    private var totalRunning = 0
    private var admissionEpoch = 0L
    @Volatile private var recoveryEpoch = 0L

    // Failed or explicitly invalidated work needs recovery. Ready completions do not invalidate a
    // readiness memo.
    fun currentRecoveryEpoch(): Long = recoveryEpoch

    fun needsTextStringSimpleRecovery(key: TextStringSimplePrefetchKey): Boolean =
        synchronized(lock) { cache[key].let { it == null || it.state == TaskState.Failed } }

    fun needsTextAnnotatedStringRecovery(key: TextAnnotatedStringPrefetchKey): Boolean =
        synchronized(lock) {
            textAnnotatedStringCache[key].let { it == null || it.state == TaskState.Failed }
        }

    fun currentAdmissionEpoch(): Long = synchronized(lock) { admissionEpoch }

    private val pendingQueue = ArrayDeque<PendingEntry>()
    private var lastOwnerRelease = TimeSource.Monotonic.markNow()
    private var idleTrimScheduled = false

    private val cache = LinkedHashMap<TextStringSimplePrefetchKey, TaskRecord>()
    private val retainedTextStringSimpleLayouts =
        LinkedHashMap<TextStringSimplePrefetchKey, TimeMark>()
    private var nextGeneration = 0L

    private val textAnnotatedStringCache =
        LinkedHashMap<TextAnnotatedStringPrefetchKey, TextAnnotatedStringRecord>()
    private var textAnnotatedStringNextGeneration = 0L
    private val textAnnotatedStringOwners =
        HashMap<TextAnnotatedStringPrefetchKey, MutableSet<OwnerToken>>()

    private class TextAnnotatedStringRecord(
        var state: TaskState,
        var generation: Long,
        var producer: (() -> MultiParagraphIntrinsics?)?,
        var intrinsics: MultiParagraphIntrinsics?,
        // Set when the last owner leaves a Running task. If still true when the
        // worker completes, the result is discarded. A new owner arriving
        // before completion clears this flag and re-accepts the running task.
        var discardOnComplete: Boolean = false,
    )

    private sealed class PendingEntry {
        data class TextStringSimple(val key: TextStringSimplePrefetchKey, val generation: Long) :
            PendingEntry()

        data class TextAnnotatedString(
            val key: TextAnnotatedStringPrefetchKey,
            val generation: Long,
        ) : PendingEntry()
    }

    private sealed class LaunchAction {
        data class TextStringSimple(
            val key: TextStringSimplePrefetchKey,
            val generation: Long,
            val producer: () -> PrefetchedParagraphLayout?,
        ) : LaunchAction()

        data class TextAnnotatedString(
            val key: TextAnnotatedStringPrefetchKey,
            val generation: Long,
            val producer: () -> MultiParagraphIntrinsics?,
        ) : LaunchAction()
    }

    /** Register ownership and admit (or reuse) a task atomically. */
    fun scheduleTextStringSimpleIfAbsent(
        owner: OwnerToken,
        key: TextStringSimplePrefetchKey,
        producer: () -> PrefetchedParagraphLayout?,
    ): Boolean {
        if (!btmEnabled) return false
        var accepted = false
        val action =
            synchronized(lock) {
                val existing = cache[key]
                if (
                    existing != null &&
                        (existing.state == TaskState.Queued ||
                            existing.state == TaskState.Running ||
                            existing.state == TaskState.Ready)
                ) {
                    val owners =
                        existing.owners ?: mutableSetOf<OwnerToken>().also { existing.owners = it }
                    owners.add(owner)
                    existing.discardOnComplete = false
                    accepted = true
                    trace(
                        "btm_text_string_simple:reuse:textHash=${key.text.hashCode()}:gen=${existing.generation}:owner=${owner.id}:src=BTM"
                    ) {}
                    return@synchronized null
                }
                pruneStaleEntriesLocked()
                if (!hasQueueSlotLocked()) {
                    trace("btm_text_string_simple:queue_full:textHash=${key.text.hashCode()}") {}
                    return@synchronized null
                }
                if (
                    existing == null && cache.size >= CACHE_LIMIT && !evictEldestNonActiveLocked()
                ) {
                    trace("btm_text_string_simple:cache_full:textHash=${key.text.hashCode()}") {}
                    return@synchronized null
                }
                val generation = nextGeneration++
                val owners = existing?.owners ?: mutableSetOf()
                owners.add(owner)
                val record = TaskRecord(key, TaskState.Queued, generation, null, producer, owners)
                cache[key] = record
                accepted = true
                trace(
                    "btm_text_string_simple:submit:textHash=${key.text.hashCode()}:gen=$generation:owner=${owner.id}:src=BTM"
                ) {}
                if (totalRunning < MAX_RUNNING_TASKS) {
                    record.state = TaskState.Running
                    record.producer = null
                    totalRunning++
                    LaunchAction.TextStringSimple(key, generation, producer)
                } else {
                    pendingQueue.addLast(PendingEntry.TextStringSimple(key, generation))
                    null
                }
            }
        action?.let { executeLaunchAction(it) }
        return accepted
    }

    fun releaseTextStringSimpleOwner(owner: OwnerToken) {
        synchronized(lock) {
            admissionEpoch++
            val iterator = cache.entries.iterator()
            while (iterator.hasNext()) {
                val record = iterator.next().value
                val owners = record.owners ?: continue
                if (!owners.remove(owner) || owners.isNotEmpty()) continue
                when (record.state) {
                    TaskState.Queued -> iterator.remove()
                    TaskState.Running -> record.discardOnComplete = true
                    TaskState.Ready, TaskState.Failed -> scheduleIdleTrimLocked()
                }
            }
            pruneStaleEntriesLocked()
            trimLocked()
        }
    }

    fun tryConsume(key: TextStringSimplePrefetchKey): PrefetchedParagraphLayout? {
        return synchronized(lock) {
            val record = cache[key] ?: return null
            if (record.state == TaskState.Ready) record.layout else null
        }
    }

    fun consumeTextStringSimpleForLayout(
        key: TextStringSimplePrefetchKey
    ): PrefetchedParagraphLayout? =
        synchronized(lock) {
            val record = cache[key] ?: return@synchronized null
            if (record.state != TaskState.Ready || record.layout == null) return@synchronized null
            trace("prep:text_string_simple:candidate:gen=${record.generation}") {}
            record.layout
        }

    fun retainConsumedTextStringSimpleLayout(
        key: TextStringSimplePrefetchKey,
        observed: PrefetchedParagraphLayout,
    ) {
        synchronized(lock) {
            val record = cache[key] ?: return
            if (record.state != TaskState.Ready || record.layout !== observed) return
            retainedTextStringSimpleLayouts.remove(key)
            retainedTextStringSimpleLayouts[key] =
                TimeSource.Monotonic.markNow() + RetainedTextStringSimpleTimeout
            if (retainedTextStringSimpleLayouts.size > RETAINED_TEXT_STRING_SIMPLE_LIMIT) {
                retainedTextStringSimpleLayouts.remove(retainedTextStringSimpleLayouts.keys.first())
            }
        }
    }

    fun clearRetainedTextStringSimpleLayouts() {
        synchronized(lock) {
            val before = cache.size
            for (key in retainedTextStringSimpleLayouts.keys) {
                val record = cache[key] ?: continue
                if (record.state == TaskState.Ready && record.owners.isNullOrEmpty()) cache.remove(key)
            }
            retainedTextStringSimpleLayouts.clear()
            if (before != cache.size) admissionEpoch++
        }
    }

    fun invalidateKey(key: TextStringSimplePrefetchKey, observed: PrefetchedParagraphLayout) {
        synchronized(lock) {
            val record = cache[key] ?: return
            if (record.layout !== observed) return
            // Preserve other live owners when one consumer observes a font change.
            retainedTextStringSimpleLayouts.remove(key)
            record.layout = null
            record.state = TaskState.Failed
            admissionEpoch++
            recoveryEpoch++
        }
    }

    // ── AnnotatedString: atomic schedule + owner registration ─────────────────────

    /**
     * Atomically schedule an AnnotatedString preparation task AND register [owner]'s demand for [key]. Returns true if
     * the task was accepted (new, queued, or reused existing active), false if rejected (queue full
     * or cache full).
     *
     * The Boolean return is decided entirely inside the synchronized block; no post-lock state read
     * is used.
     *
     * For an existing Running/Queued/Ready record: registers [owner] and returns true without
     * starting a duplicate worker. If the Running record had discardOnComplete set (last owner
     * left), clears it to re-accept.
     *
     * For an existing Failed record: keeps the record and its owners until quota checks pass. If
     * accepted, replaces it with a new generation and adds [owner] to the existing owner set. If
     * rejected, both remain unchanged.
     *
     * Same (owner, key) pair is idempotent for active records.
     */
    fun scheduleTextAnnotatedStringIfAbsent(
        owner: OwnerToken,
        key: TextAnnotatedStringPrefetchKey,
        source: String,
        producer: () -> MultiParagraphIntrinsics?,
    ): Boolean {
        // Internal result: accepted decided inside the lock.
        class ScheduleResult(val accepted: Boolean, val action: LaunchAction?)
        val result =
            synchronized(lock) {
                val existing = textAnnotatedStringCache[key]
                if (existing != null) {
                    when (existing.state) {
                        TaskState.Running,
                        TaskState.Queued,
                        TaskState.Ready -> {
                            // Reuse existing active/ready record.
                            val owners = textAnnotatedStringOwners.getOrPut(key) { mutableSetOf() }
                            owners.add(owner)
                            if (existing.state == TaskState.Running && existing.discardOnComplete) {
                                existing.discardOnComplete = false
                                trace(
                                    "btm_text_annotated_string:reaccept:textHash=${key.textHash}:gen=${existing.generation}"
                                ) {}
                            }
                            trace(
                                "btm_text_annotated_string:reuse:textHash=${key.textHash}:gen=${existing.generation}:owner=${owner.id}:src=$source"
                            ) {}
                            return@synchronized ScheduleResult(true, null)
                        }
                        TaskState.Failed -> {
                            // Keep the record and owners until this retry is accepted.
                        }
                    }
                }

                // Check quotas before replacing a failed record.
                if (!hasQueueSlotLocked()) {
                    pruneStaleEntriesLocked()
                    if (!hasQueueSlotLocked()) {
                        trace("btm_text_annotated_string:queue_full:textHash=${key.textHash}") {}
                        return@synchronized ScheduleResult(false, null)
                    }
                }
                if (existing == null && textAnnotatedStringCache.size >= CACHE_LIMIT) {
                    if (!evictEldestNonActiveTextAnnotatedStringLocked()) {
                        trace(
                            "btm_text_annotated_string:cache_full:textHash=${key.textHash}:size=${textAnnotatedStringCache.size}"
                        ) {}
                        return@synchronized ScheduleResult(false, null)
                    }
                }

                val gen = textAnnotatedStringNextGeneration++
                val record = TextAnnotatedStringRecord(TaskState.Queued, gen, producer, null)
                textAnnotatedStringCache[key] = record
                // Preserve existing owners when replacing a failed record.
                textAnnotatedStringOwners.getOrPut(key) { mutableSetOf() }.add(owner)
                trace(
                    "btm_text_annotated_string:submit:textHash=${key.textHash}:gen=$gen:owner=${owner.id}:src=$source"
                ) {}

                if (totalRunning < MAX_RUNNING_TASKS) {
                    record.state = TaskState.Running
                    record.producer = null
                    totalRunning++
                    ScheduleResult(true, LaunchAction.TextAnnotatedString(key, gen, producer))
                } else {
                    pendingQueue.addLast(PendingEntry.TextAnnotatedString(key, gen))
                    trace(
                        "btm_text_annotated_string:queued:textHash=${key.textHash}:pending=${pendingQueue.size}"
                    ) {}
                    ScheduleResult(true, null)
                }
            }
        result.action?.let { executeLaunchAction(it) }
        return result.accepted
    }

    fun tryConsumeTextAnnotatedString(
        key: TextAnnotatedStringPrefetchKey
    ): MultiParagraphIntrinsics? {
        return synchronized(lock) {
            val record = textAnnotatedStringCache[key] ?: return null
            if (record.state == TaskState.Ready && record.intrinsics != null) {
                trace("prep:text_annotated_string:candidate:gen=${record.generation}") {}
                record.intrinsics
            } else {
                null
            }
        }
    }

    fun invalidateTextAnnotatedStringKey(
        key: TextAnnotatedStringPrefetchKey,
        observed: MultiParagraphIntrinsics,
    ) {
        synchronized(lock) {
            val record = textAnnotatedStringCache[key] ?: return
            if (record.intrinsics !== observed) return
            record.intrinsics = null
            record.state = TaskState.Failed
            admissionEpoch++
            recoveryEpoch++
        }
    }

    // ── AnnotatedString: owner-based demand release ───────────────────────────────

    /**
     * Release ALL keys held by [owner]. For each key whose last owner is leaving:
     * - Queued: removed from cache (stale queue entry pruned later).
     * - Running: sets discardOnComplete=true (not generation bump). A new owner arriving before
     *   completion can re-accept.
     * - Ready/Failed: left in cache for trim eviction. Idempotent: calling twice for the same owner
     *   is a no-op.
     */
    fun releaseTextAnnotatedStringOwner(owner: OwnerToken) {
        synchronized(lock) {
            admissionEpoch++
            val keysToRelease = mutableListOf<TextAnnotatedStringPrefetchKey>()
            val iter = textAnnotatedStringOwners.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next()
                if (entry.value.remove(owner)) {
                    if (entry.value.isEmpty()) {
                        keysToRelease.add(entry.key)
                        iter.remove()
                    }
                }
            }
            for (key in keysToRelease) {
                releaseTextAnnotatedStringKeyLocked(key)
            }
            trimTextAnnotatedStringLocked()
        }
    }

    // Keep recently finished results available between items during a scroll, and remove them
    // after the owner stream goes idle. Pending work and results held by live owners stay pinned.
    private fun scheduleIdleTrimLocked() {
        if (!isOhosBtmPlatform) return
        lastOwnerRelease = TimeSource.Monotonic.markNow()
        if (idleTrimScheduled) return
        idleTrimScheduled = true
        scope.launch {
            var wait = PreparedTextIdleTimeout
            do {
                delay(wait)
                wait = synchronized(lock) {
                    val remaining = PreparedTextIdleTimeout - lastOwnerRelease.elapsedNow()
                    if (remaining.isPositive()) {
                        remaining
                    } else {
                        val textStringSimpleCountBeforeTrim = cache.size
                        val textAnnotatedStringCountBeforeTrim = textAnnotatedStringCache.size
                        retainedTextStringSimpleLayouts.entries.removeAll { (key, deadline) ->
                            deadline.hasPassedNow() || cache[key]?.state != TaskState.Ready
                        }
                        cache.entries.removeAll {
                            it.key !in retainedTextStringSimpleLayouts && it.value.owners.isNullOrEmpty() &&
                                (it.value.state == TaskState.Ready || it.value.state == TaskState.Failed)
                        }
                        textAnnotatedStringCache.entries.removeAll {
                            textAnnotatedStringOwners[it.key].isNullOrEmpty() &&
                                (it.value.state == TaskState.Ready || it.value.state == TaskState.Failed)
                        }
                        if (textStringSimpleCountBeforeTrim != cache.size || textAnnotatedStringCountBeforeTrim != textAnnotatedStringCache.size) {
                            admissionEpoch++
                            trace("btm:idle_trim:text_string_simple=${textStringSimpleCountBeforeTrim - cache.size}:text_annotated_string=${textAnnotatedStringCountBeforeTrim - textAnnotatedStringCache.size}") {}
                        }
                        val retainedCount = retainedTextStringSimpleLayouts.size
                        if (retainedCount > 0) {
                            trace("btm:warm_text_string_simple:retained=$retainedCount") {}
                        }
                        val next =
                            retainedTextStringSimpleLayouts.values.minOfOrNull { -it.elapsedNow() }
                                ?.coerceAtLeast(1.milliseconds) ?: Duration.ZERO
                        idleTrimScheduled = next.isPositive()
                        next
                    }
                }
            } while (wait.isPositive())
        }
    }

    private fun releaseTextAnnotatedStringKeyLocked(key: TextAnnotatedStringPrefetchKey) {
        val record = textAnnotatedStringCache[key] ?: return
        when (record.state) {
            TaskState.Queued -> {
                textAnnotatedStringCache.remove(key)
                trace("btm_text_annotated_string:owner_release:textHash=${key.textHash}:state=queued") {}
            }
            TaskState.Running -> {
                record.discardOnComplete = true
                trace(
                    "btm_text_annotated_string:owner_release:textHash=${key.textHash}:state=running:discard=true"
                ) {}
            }
            TaskState.Ready,
            TaskState.Failed -> {
                scheduleIdleTrimLocked()
                trace("btm_text_annotated_string:owner_release:textHash=${key.textHash}:state=${record.state}") {}
            }
        }
    }

    // ── Internal: worker launch ──────────────────────────────────────────────

    private fun launchWorker(
        key: TextStringSimplePrefetchKey,
        generation: Long,
        producer: () -> PrefetchedParagraphLayout?,
    ) {
        trace("compose:text:prefetch:launch_worker") {
            scope.launch(CoroutineName("prefetch-text-layout")) {
                val layout =
                    runCatching {
                            trace(
                                "btm_text_string_simple:worker_execute:textHash=${key.text.hashCode()}:gen=$generation"
                            ) {
                                producer()
                            }
                        }
                        .getOrNull()
                handleCompletion(key, layout, generation)
            }
        }
    }

    private fun launchTextAnnotatedStringWorker(
        key: TextAnnotatedStringPrefetchKey,
        generation: Long,
        producer: () -> MultiParagraphIntrinsics?,
    ) {
        scope.launch(CoroutineName("btm-text-annotated-string-intrinsics")) {
            val intrinsics =
                runCatching {
                        trace("btm_text_annotated_string:worker_start:textHash=${key.textHash}:gen=$generation") {}
                        trace("btm_text_annotated_string:worker_execute:textHash=${key.textHash}:gen=$generation") {
                            producer()
                        }
                    }
                    .getOrNull()
            handleTextAnnotatedStringCompletion(key, intrinsics, generation)
        }
    }

    private fun executeLaunchAction(action: LaunchAction) {
        when (action) {
            is LaunchAction.TextStringSimple ->
                launchWorker(action.key, action.generation, action.producer)
            is LaunchAction.TextAnnotatedString ->
                launchTextAnnotatedStringWorker(action.key, action.generation, action.producer)
        }
    }

    // ── Internal: completion handlers ────────────────────────────────────────

    private fun handleCompletion(
        key: TextStringSimplePrefetchKey,
        layout: PrefetchedParagraphLayout?,
        expectedGeneration: Long,
    ) {
        val action: LaunchAction? =
            synchronized(lock) {
                check(totalRunning > 0) {
                    "Invariant: totalRunning underflow at handleCompletion (key=${key.traceLabel}, gen=$expectedGeneration, totalRunning=$totalRunning)"
                }
                totalRunning--
                val record = cache[key]
                if (record == null) {
                    trace(
                        "compose:text:prep:late_drop:key=${key.traceLabel}:gen=$expectedGeneration:reason=evicted"
                    ) {}
                } else if (record.generation != expectedGeneration) {
                    trace(
                        "compose:text:prep:late_drop:key=${key.traceLabel}:gen=$expectedGeneration:cur=${record.generation}"
                    ) {}
                } else if (record.discardOnComplete) {
                    cache.remove(key)
                    trace(
                        "btm_text_string_simple:discarded:textHash=${key.text.hashCode()}:gen=$expectedGeneration"
                    ) {}
                } else {
                    if (layout != null) {
                        record.layout = layout
                        record.state = TaskState.Ready
                        record.producer = null
                        trace(
                            "compose:text:prep:ready:key=${key.traceLabel}:gen=$expectedGeneration:sync=false"
                        ) {}
                    } else {
                        record.state = TaskState.Failed
                        recoveryEpoch++
                        record.producer = null
                        trace(
                            "compose:text:prep:failed:key=${key.traceLabel}:gen=$expectedGeneration:sync=false"
                        ) {}
                    }
                }
                admissionEpoch++
                trimLocked()
                promoteNextLocked()
            }
        action?.let { executeLaunchAction(it) }
    }

    private fun handleTextAnnotatedStringCompletion(
        key: TextAnnotatedStringPrefetchKey,
        intrinsics: MultiParagraphIntrinsics?,
        expectedGeneration: Long,
    ) {
        val action: LaunchAction? =
            synchronized(lock) {
                check(totalRunning > 0) {
                    "Invariant: totalRunning underflow at handleTextAnnotatedStringCompletion (key=${key.traceLabel}, gen=$expectedGeneration, totalRunning=$totalRunning)"
                }
                totalRunning--
                val record = textAnnotatedStringCache[key]
                if (record == null) {
                    trace(
                        "btm_text_annotated_string:late_drop:textHash=${key.textHash}:gen=$expectedGeneration:reason=evicted"
                    ) {}
                } else if (record.generation != expectedGeneration) {
                    // Content was explicitly invalidated (invalidateTextAnnotatedStringKey bumped
                    // generation).
                    trace(
                        "btm_text_annotated_string:late_drop:textHash=${key.textHash}:gen=$expectedGeneration:cur=${record.generation}"
                    ) {}
                } else if (record.discardOnComplete) {
                    // Last owner left while running, nobody re-claimed before completion.
                    textAnnotatedStringCache.remove(key)
                    textAnnotatedStringOwners.remove(key)
                    trace("btm_text_annotated_string:discarded:textHash=${key.textHash}:gen=$expectedGeneration") {}
                } else {
                    if (intrinsics != null) {
                        record.intrinsics = intrinsics
                        record.state = TaskState.Ready
                        record.producer = null
                        trace(
                            "btm_text_annotated_string:worker_ready:textHash=${key.textHash}:gen=$expectedGeneration"
                        ) {}
                    } else {
                        record.state = TaskState.Failed
                        recoveryEpoch++
                        record.producer = null
                        trace("btm_text_annotated_string:failed:textHash=${key.textHash}:gen=$expectedGeneration") {}
                    }
                }
                admissionEpoch++
                trimTextAnnotatedStringLocked()
                promoteNextLocked()
            }
        action?.let { executeLaunchAction(it) }
    }

    // ── Internal: unified queue promotion ────────────────────────────────────

    private fun promoteNextLocked(): LaunchAction? {
        if (totalRunning >= MAX_RUNNING_TASKS) return null
        while (pendingQueue.isNotEmpty()) {
            val entry = pendingQueue.removeFirst()
            when (entry) {
                is PendingEntry.TextStringSimple -> {
                    val record = cache[entry.key]
                    if (
                        record == null ||
                            record.state != TaskState.Queued ||
                            record.generation != entry.generation
                    ) {
                        continue
                    }
                    val producer = record.producer ?: continue
                    record.state = TaskState.Running
                    record.producer = null
                    val gen = record.generation
                    totalRunning++
                    trace("compose:text:prep:promoted:key=${entry.key.traceLabel}:gen=$gen") {}
                    return LaunchAction.TextStringSimple(entry.key, gen, producer)
                }
                is PendingEntry.TextAnnotatedString -> {
                    val record = textAnnotatedStringCache[entry.key]
                    if (
                        record == null ||
                            record.state != TaskState.Queued ||
                            record.generation != entry.generation
                    ) {
                        continue
                    }
                    val producer = record.producer ?: continue
                    record.state = TaskState.Running
                    record.producer = null
                    val gen = record.generation
                    totalRunning++
                    trace("btm_text_annotated_string:promoted:textHash=${entry.key.textHash}:gen=$gen") {}
                    return LaunchAction.TextAnnotatedString(entry.key, gen, producer)
                }
            }
        }
        return null
    }

    // ── Internal: quota checks (separate from cache capacity) ─────────────────

    private fun hasQueueSlotLocked(): Boolean {
        return pendingQueue.size < MAX_QUEUED_TASKS
    }

    // ── Internal: stale entry pruning ───────────────────────────────────────

    private fun pruneStaleEntriesLocked() {
        if (pendingQueue.isEmpty()) return
        val toRemove = mutableListOf<PendingEntry>()
        for (entry in pendingQueue) {
            when (entry) {
                is PendingEntry.TextStringSimple -> {
                    val record = cache[entry.key]
                    if (
                        record == null ||
                            record.state != TaskState.Queued ||
                            record.generation != entry.generation
                    ) {
                        toRemove.add(entry)
                    }
                }
                is PendingEntry.TextAnnotatedString -> {
                    val record = textAnnotatedStringCache[entry.key]
                    if (
                        record == null ||
                            record.state != TaskState.Queued ||
                            record.generation != entry.generation
                    ) {
                        toRemove.add(entry)
                    }
                }
            }
        }
        if (toRemove.isNotEmpty()) {
            pendingQueue.removeAll(toRemove)
            trace("compose:text:prep:prune_stale:removed=${toRemove.size}") {}
        }
    }

    // ── Internal: cache management ───────────────────────────────────────────

    private fun evictEldestNonActiveLocked(): Boolean {
        val entry =
            cache.entries.firstOrNull {
                it.value.state != TaskState.Running &&
                    it.value.state != TaskState.Queued &&
                    it.value.owners.isNullOrEmpty()
            } ?: return false
        retainedTextStringSimpleLayouts.remove(entry.key)
        cache.remove(entry.key)
        return true
    }

    private fun evictEldestNonActiveTextAnnotatedStringLocked(): Boolean {
        val entry =
            textAnnotatedStringCache.entries.firstOrNull {
                val state = it.value.state
                state != TaskState.Running &&
                    state != TaskState.Queued &&
                    textAnnotatedStringOwners[it.key].isNullOrEmpty()
            } ?: return false
        val key = entry.key
        textAnnotatedStringCache.remove(key)
        textAnnotatedStringOwners.remove(key)
        trace("btm_text_annotated_string:cache_evict:textHash=${key.textHash}") {}
        return true
    }

    private fun trimLocked() {
        val iter = cache.entries.iterator()
        while (iter.hasNext() && cache.size > CACHE_LIMIT) {
            val entry = iter.next()
            if (
                entry.value.state != TaskState.Running &&
                    entry.value.state != TaskState.Queued &&
                    entry.value.owners.isNullOrEmpty()
            ) {
                retainedTextStringSimpleLayouts.remove(entry.key)
                iter.remove()
            }
        }
    }

    private fun trimTextAnnotatedStringLocked() {
        val iter = textAnnotatedStringCache.entries.iterator()
        while (iter.hasNext() && textAnnotatedStringCache.size > CACHE_LIMIT) {
            val entry = iter.next()
            val state = entry.value.state
            if (state != TaskState.Running && state != TaskState.Queued) {
                val key = entry.key
                val owners = textAnnotatedStringOwners[key]
                if (owners.isNullOrEmpty()) {
                    iter.remove()
                    textAnnotatedStringOwners.remove(key)
                    trace("btm_text_annotated_string:cache_evict:textHash=${key.textHash}") {}
                }
            }
        }
        if (textAnnotatedStringCache.size > CACHE_LIMIT) {
            trace("btm_text_annotated_string:cache_over_limit:size=${textAnnotatedStringCache.size}") {}
        }
    }

    // ── Diagnostics ──────────────────────────────────────────────────────────

    fun isTextAnnotatedStringReady(key: TextAnnotatedStringPrefetchKey): Boolean {
        return synchronized(lock) {
            val record = textAnnotatedStringCache[key] ?: return false
            record.state == TaskState.Ready && record.intrinsics != null
        }
    }
}
