/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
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

package androidx.compose.ui.interop

import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.InternalComposeTracingApi
import androidx.compose.runtime.platformLockObject
import androidx.compose.runtime.synchronized
import platform.PerformanceAnalysisKit.Hitrace.OH_HiTrace_FinishTrace
import platform.PerformanceAnalysisKit.Hitrace.OH_HiTrace_StartTrace
import kotlin.concurrent.Volatile

@OptIn(InternalComposeTracingApi::class)
internal object OhosComposeRuntimeTracerInstaller {
    private val lock = platformLockObject()

    @Volatile
    private var installed: Boolean = false

    @Volatile
    private var externalTracer: CompositionTracer? = null

    fun ensureInstalled() {
        if (installed) return
        synchronized(lock) {
            if (!installed) {
                Composer.setTracer(DelegatingCompositionTracer)
                installed = true
            }
        }
    }

    fun setExternalTracer(tracer: CompositionTracer?) {
        externalTracer = tracer
        ensureInstalled()
    }

    fun clearExternalTracer() {
        externalTracer = null
        ensureInstalled()
    }

    private object DelegatingCompositionTracer : CompositionTracer {
        private fun activeTracer(): CompositionTracer = externalTracer ?: OhosCompositionTracer

        override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) {
            activeTracer().traceEventStart(key, dirty1, dirty2, info)
        }

        override fun traceEventEnd() {
            activeTracer().traceEventEnd()
        }

        override fun isTraceInProgress(): Boolean = activeTracer().isTraceInProgress()
    }

    private object OhosCompositionTracer : CompositionTracer {
        override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) {
            if (!isTraceInProgress()) return
            val currentVsyncId = OhosTrace.globalVsyncId
            OH_HiTrace_StartTrace("Compose:$info[VsyncId:$currentVsyncId]")
        }

        override fun traceEventEnd() {
            if (!isTraceInProgress()) return
            OH_HiTrace_FinishTrace()
        }

        override fun isTraceInProgress(): Boolean {
            return OhosTrace.isTraceOutputEnabled()
        }
    }
}
