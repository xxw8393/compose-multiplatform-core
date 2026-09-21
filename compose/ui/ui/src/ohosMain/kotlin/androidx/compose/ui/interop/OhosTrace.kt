/*
 * Tencent is pleased to support the open source community by making ovCompose available.
 * Copyright (C) 2025 Tencent. All rights reserved.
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

package androidx.compose.ui.interop

import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.InternalComposeTracingApi
import androidx.compose.ui.util.Trace as UiTrace

/**
 * Tracing utility for core functions within CMC and the 18255 project.
 * Optimized for thread safety and supports disabling in Release builds to reduce performance overhead.
 */
object OhosTrace {
    var traceImpl: SyncTraceInterface?
        get() = UiTrace.traceImpl
        set(value) {
            UiTrace.traceImpl = value
        }

    inline val globalVsyncId: Long
        get() = UiTrace.globalVsyncId

    inline fun increaseVsyncId(): Long {
        return UiTrace.increaseVsyncId()
    }

    /**
     * Shared runtime switch delegated to ui-util Trace.
     */
    var isEnabled: Boolean
        get() = UiTrace.isEnabled
        set(value) {
            UiTrace.isEnabled = value
        }

    fun isTraceOutputEnabled(): Boolean = UiTrace.isTraceOutputEnabled()

    inline fun <T> traceSync(sectionName: String, block: () -> T): T {
        return UiTrace.traceSync(sectionName, block)
    }

    inline fun <T> traceSync(module: String, subsystem: String, event: String, block: () -> T): T {
        return UiTrace.traceSync(module, subsystem, event, block)
    }

    fun formatTraceName(module: String, subsystem: String, event: String): String {
        return UiTrace.formatTraceName(module, subsystem, event)
    }

    fun formatCounterName(module: String, subsystem: String, metric: String, unit: String? = null): String {
        return UiTrace.formatCounterName(module, subsystem, metric, unit)
    }

    fun nextAsyncTaskId(): Int = UiTrace.nextAsyncTaskId()

    fun startAsyncTrace(sectionName: String, taskId: Int) {
        UiTrace.startAsyncTrace(sectionName, taskId)
    }

    fun startAsyncTrace(sectionName: String): Int = UiTrace.startAsyncTrace(sectionName)

    fun startAsyncTrace(module: String, subsystem: String, event: String): Pair<String, Int> {
        return UiTrace.startAsyncTrace(module, subsystem, event)
    }

    fun endAsyncTrace(sectionName: String, taskId: Int) {
        UiTrace.endAsyncTrace(sectionName, taskId)
    }

    inline fun <T> traceAsync(sectionName: String, taskId: Int, block: () -> T): T {
        return UiTrace.traceAsync(sectionName, taskId, block)
    }

    inline fun <T> traceAsync(sectionName: String, block: () -> T): T {
        return UiTrace.traceAsync(sectionName, block)
    }

    inline fun <T> traceAsync(module: String, subsystem: String, event: String, block: () -> T): T {
        return UiTrace.traceAsync(module, subsystem, event, block)
    }

    fun traceValue(tag: String, value: Long) {
        UiTrace.traceValue(tag, value)
    }

    fun traceValue(module: String, subsystem: String, metric: String, value: Long, unit: String? = null) {
        UiTrace.traceValue(module, subsystem, metric, value, unit)
    }

    fun beginChain(sectionName: String): TraceChainToken {
        return UiTrace.beginChain(sectionName)
    }

    @Deprecated("Use beginChain(sectionName) with a JetBrains-style section name")
    fun beginChain(module: String, subsystem: String, event: String): TraceChainToken {
        return UiTrace.beginChain(module, subsystem, event)
    }

    fun endChain(token: TraceChainToken) {
        UiTrace.endChain(token)
    }

    inline fun <T> withChain(sectionName: String, block: (TraceChainToken) -> T): T {
        return UiTrace.withChain(sectionName, block)
    }

    @Deprecated("Use withChain(sectionName) with a JetBrains-style section name")
    inline fun <T> withChain(module: String, subsystem: String, event: String, block: (TraceChainToken) -> T): T {
        return UiTrace.withChain(module, subsystem, event, block)
    }

    fun tracePoint(sectionName: String, value: Long? = null) {
        UiTrace.tracePoint(sectionName, value)
    }

    @Deprecated("Use tracePoint(sectionName) with a JetBrains-style section name")
    fun tracePoint(module: String, subsystem: String, event: String, value: Long? = null, unit: String? = null) {
        UiTrace.tracePoint(module, subsystem, event, value, unit)
    }

    /**
     * Allow external owner to fully takeover runtime composition tracing implementation.
     * Passing null restores the default OhOS HiTrace tracer.
     */
    @OptIn(InternalComposeTracingApi::class)
    fun setRuntimeCompositionTracer(tracer: CompositionTracer?) {
        if (tracer == null) {
            OhosComposeRuntimeTracerInstaller.clearExternalTracer()
        } else {
            OhosComposeRuntimeTracerInstaller.setExternalTracer(tracer)
        }
    }

    @OptIn(InternalComposeTracingApi::class)
    fun resetRuntimeCompositionTracer() {
        OhosComposeRuntimeTracerInstaller.clearExternalTracer()
    }
}

typealias SyncTraceInterface = androidx.compose.ui.util.SyncTraceInterface
typealias TraceChainToken = androidx.compose.ui.util.TraceChainToken

