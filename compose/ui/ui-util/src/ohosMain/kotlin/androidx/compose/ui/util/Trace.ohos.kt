/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.util

import kotlin.concurrent.AtomicInt
import kotlin.concurrent.AtomicLong
import kotlin.concurrent.Volatile
import platform.PerformanceAnalysisKit.Hitrace.OH_HiTrace_CountTrace
import platform.PerformanceAnalysisKit.Hitrace.OH_HiTrace_FinishAsyncTrace
import platform.PerformanceAnalysisKit.Hitrace.OH_HiTrace_FinishTrace
import platform.PerformanceAnalysisKit.Hitrace.OH_HiTrace_StartAsyncTrace
import platform.PerformanceAnalysisKit.Hitrace.OH_HiTrace_StartTrace

interface SyncTraceInterface {
    fun startTrace(scene: String)
    fun endTrace()
}

data class TraceChainToken(
    val sectionName: String,
    val taskId: Int,
)

object Trace {
    private const val CmpTracePrefix = "CMP"
    private val asyncTaskId = AtomicInt(0)

    private val DefaultTrace = object : SyncTraceInterface {
        override fun startTrace(scene: String) {
            OH_HiTrace_StartTrace(scene)
        }

        override fun endTrace() {
            OH_HiTrace_FinishTrace()
        }
    }

    @Volatile
    var traceImpl: SyncTraceInterface? = DefaultTrace

    @Volatile
    var isEnabled: Boolean = true

    private val vsyncId = AtomicLong(0L)
    val globalVsyncId: Long get() = vsyncId.value

    fun isTraceOutputEnabled(): Boolean = isEnabled && traceImpl != null

    fun formatTraceName(module: String, subsystem: String, event: String): String {
        return "$CmpTracePrefix:$module:$subsystem:$event"
    }

    fun formatCounterName(module: String, subsystem: String, metric: String, unit: String? = null): String {
        return if (unit.isNullOrBlank()) {
            "$CmpTracePrefix:$module:$subsystem:$metric"
        } else {
            "$CmpTracePrefix:$module:$subsystem:$metric:$unit"
        }
    }

    fun nextAsyncTaskId(): Int {
        return asyncTaskId.addAndGet(1) and Int.MAX_VALUE
    }

    fun increaseVsyncId(): Long {
        return if (isTraceOutputEnabled()) {
            vsyncId.addAndGet(1L)
        } else {
            vsyncId.value
        }
    }

    inline fun <T> traceSync(sectionName: String, block: () -> T): T {
        if (!isTraceOutputEnabled()) return block()
        traceImpl?.startTrace("$sectionName[VsyncId:$globalVsyncId]")
        return try {
            block()
        } finally {
            traceImpl?.endTrace()
        }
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
        return sectionName to startAsyncTrace(sectionName)
    }

    fun endAsyncTrace(sectionName: String, taskId: Int) {
        if (!isTraceOutputEnabled()) return
        OH_HiTrace_FinishAsyncTrace(sectionName, taskId)
    }

    inline fun <T> traceAsync(sectionName: String, taskId: Int, block: () -> T): T {
        startAsyncTrace(sectionName, taskId)
        return try {
            block()
        } finally {
            endAsyncTrace(sectionName, taskId)
        }
    }

    inline fun <T> traceAsync(sectionName: String, block: () -> T): T {
        val taskId = nextAsyncTaskId()
        return traceAsync(sectionName, taskId, block)
    }

    inline fun <T> traceAsync(module: String, subsystem: String, event: String, block: () -> T): T {
        return traceAsync(formatTraceName(module, subsystem, event), block)
    }

    fun traceValue(tag: String, value: Long) {
        if (!isTraceOutputEnabled()) return
        OH_HiTrace_CountTrace(tag, value)
    }

    fun traceValue(module: String, subsystem: String, metric: String, value: Long, unit: String? = null) {
        traceValue(formatCounterName(module, subsystem, metric, unit), value)
    }

    fun beginChain(module: String, subsystem: String, event: String): TraceChainToken {
        val sectionName = formatTraceName(module, subsystem, event)
        return TraceChainToken(sectionName, startAsyncTrace(sectionName))
    }

    fun endChain(token: TraceChainToken) {
        endAsyncTrace(token.sectionName, token.taskId)
    }

    inline fun <T> withChain(module: String, subsystem: String, event: String, block: (TraceChainToken) -> T): T {
        val token = beginChain(module, subsystem, event)
        return try {
            block(token)
        } finally {
            endChain(token)
        }
    }

    fun tracePoint(module: String, subsystem: String, event: String, value: Long? = null, unit: String? = null) {
        if (!isTraceOutputEnabled()) return
        val sectionName = buildString {
            append(formatTraceName(module, subsystem, event))
            if (value != null) {
                append(':')
                append(value)
                if (!unit.isNullOrBlank()) append(unit)
            }
        }
        traceImpl?.startTrace("$sectionName[VsyncId:$globalVsyncId]")
        traceImpl?.endTrace()
    }
}

actual inline fun <T> trace(sectionName: String, block: () -> T): T {
    return Trace.traceSync(sectionName, block)
}

actual fun traceValue(tag: String, value: Long) {
    Trace.traceValue(tag, value)
}
