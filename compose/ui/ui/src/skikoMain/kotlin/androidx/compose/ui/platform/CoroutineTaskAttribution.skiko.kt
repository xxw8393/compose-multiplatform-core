/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package androidx.compose.ui.platform

import androidx.compose.ui.internal.getCurrentThreadId
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable

/**
 * A dispatched task with stable diagnostic identity and its original coroutine context.
 *
 * The source labels below are execution boundaries, not an attribution of root cause.
 */
internal class CoroutineDispatcherTask(
    val source: String,
    val coroutineContext: CoroutineContext,
    private val block: Runnable,
) {
    val taskId = nextTaskId.incrementAndGet()

    fun run() {
        val activeThreadId = ActiveCoroutineDispatcherTasks.enter(this)
        try {
            block.run()
        } catch (throwable: Throwable) {
            throwable.attachCoroutineTaskAttribution(coroutineContext)
            throw throwable
        } finally {
            ActiveCoroutineDispatcherTasks.exit(activeThreadId, this)
        }
    }

    private companion object {
        val nextTaskId = atomic(0L)
    }
}

/**
 * Adds dispatcher attribution before preserving the existing exception handling contract.
 */
internal class CoroutineTaskAttributionExceptionHandler(
    private val source: String,
    private val delegate: CoroutineExceptionHandler?,
) : AbstractCoroutineContextElement(CoroutineExceptionHandler), CoroutineExceptionHandler {
    override fun handleException(context: CoroutineContext, exception: Throwable) {
        exception.attachCoroutineTaskAttribution(context, source)
        delegate?.handleException(context, exception) ?: throw exception
    }
}

/**
 * Diagnostic-only suppressed exception. [sourceBoundaries] identify scheduling boundaries, not
 * the owner of the original failure.
 */
internal class DiagnosticCoroutineTaskException(
    val taskId: Long?,
    val taskIdentity: String,
    val coroutineName: String?,
    val sourceBoundaries: List<String>,
    val coroutineContextDescription: String,
) : RuntimeException(
        buildString {
            append("Compose coroutine task attribution: taskId=")
            append(taskId ?: "unavailable")
            append(", task=")
            append(taskIdentity)
            append(", coroutineName=")
            append(coroutineName ?: "unnamed")
            append(", sources=")
            append(sourceBoundaries.joinToString(" -> "))
            append(", context=")
            append(coroutineContextDescription)
        }
    )

private object ActiveCoroutineDispatcherTasks {
    private val lock = makeSynchronizedObject()
    private val tasksByThread = mutableMapOf<Long, ArrayDeque<CoroutineDispatcherTask>>()

    fun enter(task: CoroutineDispatcherTask): Long {
        val threadId = getCurrentThreadId()
        synchronized(lock) {
            tasksByThread.getOrPut(threadId) { ArrayDeque() }.addLast(task)
        }
        return threadId
    }

    fun exit(threadId: Long, task: CoroutineDispatcherTask) {
        synchronized(lock) {
            val tasks = tasksByThread[threadId] ?: return
            if (tasks.lastOrNull() === task) {
                tasks.removeLast()
            } else {
                tasks.remove(task)
            }
            if (tasks.isEmpty()) tasksByThread.remove(threadId)
        }
    }

    fun snapshot(): List<CoroutineDispatcherTask> = synchronized(lock) {
        tasksByThread[getCurrentThreadId()]?.toList().orEmpty()
    }
}

private fun Throwable.attachCoroutineTaskAttribution(
    context: CoroutineContext,
    ownerSource: String? = null,
) {
    try {
        val attribution = attachCoroutineTaskAttributionImpl(context, ownerSource) ?: return
        reportCoroutineTaskFailure(attribution)
    } catch (diagnosticFailure: Throwable) {
        // Attribution must never replace the original application failure.
        if (diagnosticFailure !== this) {
            try {
                addSuppressed(diagnosticFailure)
            } catch (_: Throwable) {
                // Match coroutine fallback handling: always preserve delivery of the original.
            }
        }
    }
}

private fun Throwable.attachCoroutineTaskAttributionImpl(
    context: CoroutineContext,
    ownerSource: String?,
): DiagnosticCoroutineTaskException? {
    if (suppressedExceptions.any { it is DiagnosticCoroutineTaskException }) return null

    val activeTasks = ActiveCoroutineDispatcherTasks.snapshot()
    val contextJob = context[Job]
    val currentTask =
        activeTasks.lastOrNull { task -> task.coroutineContext[Job] === contextJob }
            ?: activeTasks.lastOrNull()
    val sources = buildList {
        if (ownerSource != null) add(ownerSource)
        activeTasks.forEach { task ->
            if (task.source !in this) add(task.source)
        }
    }
    val taskIdentity = buildString {
        currentTask?.let {
            append("dispatcher-task-")
            append(it.taskId)
        }
        contextJob?.let {
            if (isNotEmpty()) append('/')
            append(it)
        }
        if (isEmpty()) append("unidentified")
    }
    val attribution =
        DiagnosticCoroutineTaskException(
            taskId = currentTask?.taskId,
            taskIdentity = taskIdentity,
            coroutineName = context[CoroutineName]?.name,
            sourceBoundaries = sources,
            coroutineContextDescription = context.toString(),
        )
    addSuppressed(attribution)
    return attribution
}

private fun Throwable.reportCoroutineTaskFailure(attribution: DiagnosticCoroutineTaskException) {
    try {
        println(formatCoroutineTaskFailure(this, attribution))
    } catch (_: Throwable) {
        // Diagnostics must never replace or delay delivery of the original failure.
    }
}

internal fun formatCoroutineTaskFailure(
    throwable: Throwable,
    attribution: DiagnosticCoroutineTaskException,
): String =
    "zcstag ComposeCoroutineFailure attribution=${attribution.message} " +
        "original=$throwable\n${throwable.stackTraceToString()}"
