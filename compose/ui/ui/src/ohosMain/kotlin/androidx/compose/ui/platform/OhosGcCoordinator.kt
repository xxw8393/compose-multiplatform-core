/*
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

import androidx.compose.ui.graphics.kLog
import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi

/**
 * Coordinates explicit Kotlin/Native GC requests so image-memory trimming never fires while a
 * gesture or page-show critical section is active.
 *
 * [androidx.compose.ui.window.ComposeArkUIViewControllerConfiguration.internalStartGCSuppressor] /
 * `internalStopGCSuppressor` call [startSuppress] / [stopSuppress]. Explicit collectors should call
 * [requestCollect] instead of calling `GC.collect()` directly; a request made while suppressed is
 * deferred until the last suppressor is released.
 *
 * Note: reclaim entry points are framework-internal; they are intentionally **not** a public API.
 */
@OptIn(NativeRuntimeApi::class)
internal object OhosGcCoordinator {
    private const val TAG = "OhosGcCoordinator"

    private var suppressDepth: Int = 0
    private var pendingCollectReason: String? = null
    private var lastCollectMs: Long = 0L
    private const val MIN_GC_INTERVAL_MS = 500L

    fun startSuppress() {
        suppressDepth++
    }

    fun stopSuppress() {
        if (suppressDepth > 0) {
            suppressDepth--
        }
        if (suppressDepth == 0) {
            val reason = pendingCollectReason
            if (reason != null) {
                pendingCollectReason = null
                collectNow(reason)
            }
        }
    }

    fun requestCollect(reason: String) {
        if (suppressDepth > 0) {
            if (pendingCollectReason == null) {
                pendingCollectReason = reason
                kLog.d(TAG, "GC deferred while suppressed: $reason")
            }
            return
        }
        collectNow(reason)
    }

    private fun collectNow(reason: String) {
        val now = org.jetbrains.skiko.currentNanoTime() / 1_000_000L
        if (now - lastCollectMs < MIN_GC_INTERVAL_MS) {
            kLog.d(TAG, "GC throttled (interval < ${MIN_GC_INTERVAL_MS}ms): $reason")
            return
        }
        lastCollectMs = now
        runCatching {
            GC.collect()
            kLog.d(TAG, "GC executed: $reason")
        }
    }
}
