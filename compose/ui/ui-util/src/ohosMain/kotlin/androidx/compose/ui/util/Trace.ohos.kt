/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.util

import kotlin.concurrent.AtomicLong
import platform.PerformanceAnalysisKit.Hitrace.OH_HiTrace_FinishTrace
import platform.PerformanceAnalysisKit.Hitrace.OH_HiTrace_FinishAsyncTrace
import platform.PerformanceAnalysisKit.Hitrace.OH_HiTrace_StartTrace
import platform.PerformanceAnalysisKit.Hitrace.OH_HiTrace_StartAsyncTrace
import platform.PerformanceAnalysisKit.Hitrace.OH_HiTrace_CountTrace


interface SyncTraceInterface {
    fun startTrace(scene: String)
    fun endTrace()
}

data class TraceChainToken(
    val sectionName: String,
    val taskId: Int,
)

object Trace {
    private val asyncTaskIdGenerator = AtomicLong(0)

    private val DefaultTrace = object : SyncTraceInterface {
        override fun startTrace(scene: String) { OH_HiTrace_StartTrace(scene) }
        override fun endTrace() { OH_HiTrace_FinishTrace() }
    }

    var traceImpl: SyncTraceInterface? = DefaultTrace

    /**
     * Runtime switch for OhOS trace.
     * Defaults to the compile-time generated flag.
     */
    var isEnabled: Boolean = OhosTraceConfig.IS_ENABLED

    var _vsyncId = 0L
    val globalVsyncId: Long get() = _vsyncId
    fun isTraceOutputEnabled(): Boolean {
        return OhosTraceConfig.IS_ENABLED && isEnabled && traceImpl != null
    }

    /**
     * Legacy a/b/c helper: compose:&lt;subsystem&gt;:&lt;event&gt;.
     * Prefer passing the final JetBrains-style section name to [traceSync]/[tracePoint].
     */
    @Deprecated("Use JetBrains-style section names directly, e.g. compose:scroll:drag_start")
    fun formatTraceName(module: String, subsystem: String, event: String): String {
        return "compose:$subsystem:$event"
    }

    /** Legacy a/b/c counter helper. Prefer [traceValue] with the final counter tag. */
    @Deprecated("Use JetBrains-style counter tags directly, e.g. compose:scroll:drag_position_x")
    fun formatCounterName(module: String, subsystem: String, metric: String, unit: String? = null): String {
        return if (unit.isNullOrBlank()) {
            "compose:$subsystem:$metric"
        } else {
            "compose:$subsystem:${metric}_$unit"
        }
    }

    /**
     * Monotonic async task id allocator for CMP async traces.
     */
    fun nextAsyncTaskId(): Int {
        val next = asyncTaskIdGenerator.addAndGet(1)
        return (next and 0x7fff_ffffL).toInt()
    }

    fun increaseVsyncId(): Long {
        if (isTraceOutputEnabled()) _vsyncId++
        return _vsyncId
    }

    inline fun <T> traceSync(sectionName: String, block: () -> T): T {
        if (isTraceOutputEnabled()) {
            traceImpl?.startTrace("$sectionName[VsyncId:$globalVsyncId]")
            return try { block() } finally { traceImpl?.endTrace() }
        }
        return block()
    }

    inline fun <T> traceSync(module: String, subsystem: String, event: String, block: () -> T): T {
        return traceSync(formatTraceName(module, subsystem, event), block)
    }

    fun startAsyncTrace(sectionName: String, taskId: Int) {
        if (!isTraceOutputEnabled()) return
        OH_HiTrace_StartAsyncTrace(sectionName, taskId)
    }

    fun startAsyncTrace(sectionName: String): Int {
        val taskId = nextAsyncTaskId()
        startAsyncTrace(sectionName, taskId)
        return taskId
    }

    fun startAsyncTrace(module: String, subsystem: String, event: String): Pair<String, Int> {
        val sectionName = formatTraceName(module, subsystem, event)
        val taskId = startAsyncTrace(sectionName)
        return sectionName to taskId
    }

    fun endAsyncTrace(sectionName: String, taskId: Int) {
        if (!isTraceOutputEnabled()) return
        OH_HiTrace_FinishAsyncTrace(sectionName, taskId)
    }

    inline fun <T> traceAsync(sectionName: String, taskId: Int, block: () -> T): T {
        if (!isTraceOutputEnabled()) return block()
        OH_HiTrace_StartAsyncTrace(sectionName, taskId)
        return try { block() } finally { OH_HiTrace_FinishAsyncTrace(sectionName, taskId) }
    }

    inline fun <T> traceAsync(sectionName: String, block: () -> T): T {
        val taskId = nextAsyncTaskId()
        return traceAsync(sectionName, taskId, block)
    }

    inline fun <T> traceAsync(module: String, subsystem: String, event: String, block: () -> T): T {
        return traceAsync(formatTraceName(module, subsystem, event), block)
    }

    fun traceValue(tag: String, value: Long) {
        if (isTraceOutputEnabled()) {
            OH_HiTrace_CountTrace(tag, value)
        }
    }

    fun traceValue(module: String, subsystem: String, metric: String, value: Long, unit: String? = null) {
        traceValue(formatCounterName(module, subsystem, metric, unit), value)
    }

    /**
     * P2 fallback chain API backed by async trace.
     * Use this to correlate cross-callback lifecycle before native chain APIs are available.
     */
    fun beginChain(sectionName: String): TraceChainToken {
        val taskId = startAsyncTrace(sectionName)
        return TraceChainToken(sectionName, taskId)
    }

    @Deprecated("Use beginChain(sectionName) with a JetBrains-style section name")
    fun beginChain(module: String, subsystem: String, event: String): TraceChainToken {
        return beginChain(formatTraceName(module, subsystem, event))
    }

    fun endChain(token: TraceChainToken) {
        endAsyncTrace(token.sectionName, token.taskId)
    }

    inline fun <T> withChain(sectionName: String, block: (TraceChainToken) -> T): T {
        val token = beginChain(sectionName)
        return try {
            block(token)
        } finally {
            endChain(token)
        }
    }

    @Deprecated("Use withChain(sectionName) with a JetBrains-style section name")
    inline fun <T> withChain(module: String, subsystem: String, event: String, block: (TraceChainToken) -> T): T {
        return withChain(formatTraceName(module, subsystem, event), block)
    }

    /**
     * Instant trace point: async begin/end pair with optional counter on the same section name.
     */
    fun tracePoint(sectionName: String, value: Long? = null) {
        val taskId = startAsyncTrace(sectionName)
        endAsyncTrace(sectionName, taskId)
        if (value != null) {
            traceValue(sectionName, value)
        }
    }

    @Deprecated("Use tracePoint(sectionName) with a JetBrains-style section name")
    fun tracePoint(module: String, subsystem: String, event: String, value: Long? = null, unit: String? = null) {
        tracePoint(formatTraceName(module, subsystem, event), value)
        if (value != null && unit != null) {
            traceValue(formatCounterName(module, subsystem, event, unit), value)
        }
    }
}

actual inline fun <T> trace(sectionName: String, block: () -> T): T {
    return Trace.traceSync(sectionName, block)
}

actual fun traceValue(tag: String, value: Long) {
    Trace.traceValue(tag, value)
}
