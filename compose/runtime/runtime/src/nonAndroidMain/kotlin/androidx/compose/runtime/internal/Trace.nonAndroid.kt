/*
 * Copyright 2024 The Android Open Source Project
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

package androidx.compose.runtime.internal

import androidx.compose.runtime.isTraceInProgress
import androidx.compose.runtime.traceEventEnd
import androidx.compose.runtime.traceEventStart

internal actual object Trace {
    actual fun beginSection(name: String): Any? {
        if (!isTraceInProgress()) return null
        // Non-Android hosts can install a CompositionTracer that bridges runtime sections to the
        // platform trace implementation.
        traceEventStart(name.hashCode(), -1, -1, name)
        return Unit
    }

    actual fun endSection(token: Any?) {
        if (token != null) {
            traceEventEnd()
        }
    }
}
