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
            if (openPrefetch) OhosPrefetchScheduler(platformScheduler) else NoOpPrefetchScheduler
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
            // Pausable precomposition in prefetch breaks the SubcomposeLayout slot-reuse
            // invariant: while a paused precomposition is pending across frames, the claimed
            // node's slotId has already been rewritten, yet the previous item key's
            // saveable-state registration is still alive. Recomposing that key inside this
            // window registers it twice and trips the require() in SaveableStateHolder
            // ("Key ... was used multiple times"), aborting the process. Confirmed on both
            // emulator and real device; the underlying defect is tracked upstream as
            // b/455589928 (open).
            //
            // Until the upstream fix lands, OHOS defaults to the non-pausable path: each
            // prefetch request composes and applies synchronously in a single execution, so
            // the window cannot exist. Prefetch itself stays enabled
            // (isLazyLayoutPrefetchEnabled), and text prelayout is governed by its own flag
            // below. No OHOS-side feature depends on pausable mode. Restore to true once
            // upstream ships the fix.
            //
            // Note: this init runs once at class load (the first Lazy layout in the process)
            // and overrides earlier app-side writes of these flags; apps may still change
            // them afterwards.
            ComposeFoundationFlags.isPausableCompositionInPrefetchEnabled = false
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
            get() = !isFinished && !isDisposed && ComposeFoundationFlags.isLazyLayoutPrefetchEnabled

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
