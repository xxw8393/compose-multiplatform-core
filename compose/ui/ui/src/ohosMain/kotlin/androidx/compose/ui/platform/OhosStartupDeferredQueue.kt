/*
 * Copyright 2026 The Android Open Source Project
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

package androidx.compose.ui.platform

/**
 * Defers non-critical initialization (non-first-screen fonts, lazy A11y tree, inactive interop
 * registries, prewarm caches) until after the first frame is presented (#28).
 */
internal class OhosStartupDeferredQueue {
    private val tasks = ArrayDeque<Pair<String, () -> Unit>>()
    private var firstFrameCompleted: Boolean = false

    fun enqueueOrRun(name: String, task: () -> Unit) {
        if (firstFrameCompleted) {
            task()
        } else {
            tasks.addLast(name to task)
        }
    }

    fun onFirstFrameRendered(onError: ((String, Throwable) -> Unit)? = null) {
        if (firstFrameCompleted) return
        firstFrameCompleted = true
        while (tasks.isNotEmpty()) {
            val (name, task) = tasks.removeFirst()
            try {
                task()
            } catch (t: Throwable) {
                onError?.invoke(name, t)
            }
        }
    }

    fun clear() {
        tasks.clear()
    }
}
