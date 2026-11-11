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

import kotlin.concurrent.Volatile
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CloseableCoroutineDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable

/**
 * Wrapper around the parallel render-thread dispatcher that **never throws** from [dispatch] after
 * the underlying owner is closed.
 *
 * K/N + OHOS FFRT: `MultiWorkerDispatcher` ISE on a closed schedule is often delivered as an
 * **uncaught** exception (process SIGABRT) instead of a catchable failure around `withContext`.
 * [androidx.compose.ui.platform.OhosSkiaDirectContextRegistry.withGlOwnerForDmaImport] therefore
 * hops to this dispatcher, and once a closed-schedule failure is observed the hop is redirected to
 * [Dispatchers.Default] — the hop body is best-effort (it soft-fails when the owner is gone).
 */
internal class OhosSoftCloseRenderDispatcher(
    private val name: String,
    private val inner: CloseableCoroutineDispatcher,
) : CoroutineDispatcher() {

    @Volatile
    private var closed: Boolean = false

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        if (closed) {
            Dispatchers.Default.dispatch(context, block)
            return
        }
        try {
            inner.dispatch(context, block)
        } catch (e: IllegalStateException) {
            if (OhosSkiaDirectContextRegistry.isClosedOwnerScheduleFailure(e)) {
                closed = true
                Dispatchers.Default.dispatch(context, block)
            } else {
                throw e
            }
        }
    }

    override fun toString(): String = name
}
