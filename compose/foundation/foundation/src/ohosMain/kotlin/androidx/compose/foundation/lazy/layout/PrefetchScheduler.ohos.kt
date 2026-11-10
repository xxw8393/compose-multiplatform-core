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

@file:OptIn(ExperimentalFoundationApi::class, InternalComposeUiApi::class)
@file:Suppress("DEPRECATION") // b/420551535

package androidx.compose.foundation.lazy.layout

import androidx.compose.foundation.ComposeFoundationFlags
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.LocalPlatformPrefetchScheduler
import androidx.compose.ui.platform.OhosMemoryBudget
import androidx.compose.ui.platform.OhosPlatformPrefetchRequest
import androidx.compose.ui.platform.PlatformPrefetchRequestScope
import androidx.compose.ui.platform.PlatformPrefetchScheduler

internal object NoOpPrefetchScheduler : PrefetchScheduler, PriorityPrefetchScheduler {
    override fun scheduleLowPriorityPrefetch(prefetchRequest: PrefetchRequest) {
        prefetchRequest.cancelIfSupported()
    }

    override fun scheduleHighPriorityPrefetch(prefetchRequest: PrefetchRequest) {
        prefetchRequest.cancelIfSupported()
    }
}

@Composable
internal actual fun rememberDefaultPrefetchScheduler(): PrefetchScheduler {
    val openPrefetch = LocalOpenPrefetch.current
    val platformScheduler = LocalPlatformPrefetchScheduler.current
    val scheduler =
        remember(platformScheduler, openPrefetch) {
            if (openPrefetch && OhosMemoryBudget.isHealthy()) {
                OhosPrefetchScheduler(platformScheduler)
            } else {
                NoOpPrefetchScheduler
            }
        }
    DisposableEffect(scheduler) { onDispose { (scheduler as? OhosPrefetchScheduler)?.dispose() } }
    return scheduler
}

/** Adapts foundation requests to the scheduler owned by this Compose scene. */
internal class OhosPrefetchScheduler(private val platformScheduler: PlatformPrefetchScheduler) :
    PrefetchScheduler, PriorityPrefetchScheduler {
    private val pendingRequests = mutableSetOf<RequestAdapter>()
    private var isDisposed = false

    private companion object {
        init {
            // isPausableCompositionInPrefetchEnabled deliberately left untouched here: its
            // upstream default is already true, and forcing it at class load would silently
            // override an app-side write made before the first Lazy layout. Text prelayout in
            // prefetch defaults to false, so OHOS opts in explicitly below.
            ComposeFoundationFlags.isTextLayoutOffloadInPrefetchEnabled = true
        }
    }

    override fun scheduleLowPriorityPrefetch(prefetchRequest: PrefetchRequest) {
        schedule(prefetchRequest, highPriority = false)
    }

    override fun scheduleHighPriorityPrefetch(prefetchRequest: PrefetchRequest) {
        schedule(prefetchRequest, highPriority = true)
    }

    private fun schedule(prefetchRequest: PrefetchRequest, highPriority: Boolean) {
        if (isDisposed || !ComposeFoundationFlags.isLazyLayoutPrefetchEnabled) {
            prefetchRequest.cancelIfSupported()
            return
        }
        // Memory pressure: drop new prefetch work instead of queueing it. Dropped rather than
        // cancelled, matching the ui-side gate which also returns early on an unhealthy budget.
        if (!OhosMemoryBudget.isHealthy()) return
        val request = RequestAdapter(prefetchRequest)
        pendingRequests.add(request)
        if (highPriority) {
            platformScheduler.scheduleHighPriorityPrefetch(request)
        } else {
            platformScheduler.scheduleLowPriorityPrefetch(request)
        }
    }

    fun dispose() {
        if (isDisposed) return
        isDisposed = true
        // Each cancellation removes itself from pendingRequests.
        pendingRequests.toList().forEach { it.cancel() }
    }

    private inner class RequestAdapter(private val request: PrefetchRequest) :
        OhosPlatformPrefetchRequest {
        private var isFinished = false

        override val isValid: Boolean
            get() =
                !isFinished &&
                    !isDisposed &&
                    ComposeFoundationFlags.isLazyLayoutPrefetchEnabled &&
                    // Pressure arriving mid-flight invalidates queued work, so execute() cancels it.
                    OhosMemoryBudget.isHealthy()

        override fun onFrame(frameId: Long) {
            OhosPrefetchFrameState.onFrame(frameId)
        }

        override fun cancel() {
            if (isFinished) return
            isFinished = true
            pendingRequests.remove(this)
            request.cancelIfSupported()
        }

        override fun PlatformPrefetchRequestScope.execute(): Boolean {
            if (!isValid) {
                cancel()
                return false
            }
            val scope = FoundationPrefetchRequestScope(this)
            val hasMoreWork = with(request) { scope.execute() }
            if (!isValid) {
                cancel()
                return false
            }
            if (!hasMoreWork) {
                isFinished = true
                pendingRequests.remove(this@RequestAdapter)
            }
            return hasMoreWork
        }
    }
}

/** The UI scheduler shares one frame identity across every scene owner and priority queue. */
private object OhosPrefetchFrameState {
    private var lastFrameId = Long.MIN_VALUE

    fun onFrame(frameId: Long) {
        if (lastFrameId != frameId) {
            lastFrameId = frameId
            LazyLayoutPrefetchFrameState.reset()
        }
    }
}

private class FoundationPrefetchRequestScope(
    private val platformScope: PlatformPrefetchRequestScope
) : PrefetchRequestScope {
    override fun availableTimeNanos(): Long = platformScope.availableTimeNanos()
}

private fun PrefetchRequest.cancelIfSupported() {
    (this as? LazyLayoutPrefetchState.PrefetchHandle)?.cancel()
}
