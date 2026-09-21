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

import kotlin.concurrent.Volatile

/**
 * Neutral hook for frame-render-timing events produced by render pipelines
 * (e.g. the Skia pipeline-parallel dispatcher) and consumed by prefetch / metrics
 * (e.g. [ChoreographerManager] prefetch budget).
 *
 * Producers call [mainThreadRenderWorkFinished] / [renderFinished]; consumers register
 * listeners via [setMainThreadRenderWorkFinishedListener] / [setRenderFinishedListener].
 * This keeps pipeline-parallel rendering decoupled from the prefetch budget system:
 * neither side imports the other, and a missing listener degrades gracefully to a no-op.
 *
 * Listeners receive only the frame id and a monotonic-nanosecond timestamp; the source
 * (e.g. [FrameDrawSource.Skia]) is supplied by the registering consumer, since the hook
 * itself is source-set neutral and must not depend on target-specific enums.
 */
internal object FrameRenderTimingHook {

    @Volatile
    private var mainThreadRenderWorkFinishedListener: ((frameId: Long, finishedNs: Long) -> Unit)? = null

    @Volatile
    private var renderFinishedListener: ((frameId: Long, renderFinishedNs: Long) -> Unit)? = null

    fun mainThreadRenderWorkFinished(frameId: Long, finishedNs: Long) {
        mainThreadRenderWorkFinishedListener?.invoke(frameId, finishedNs)
    }

    fun renderFinished(frameId: Long, renderFinishedNs: Long) {
        renderFinishedListener?.invoke(frameId, renderFinishedNs)
    }

    fun setMainThreadRenderWorkFinishedListener(listener: ((frameId: Long, finishedNs: Long) -> Unit)?) {
        mainThreadRenderWorkFinishedListener = listener
    }

    fun setRenderFinishedListener(listener: ((frameId: Long, renderFinishedNs: Long) -> Unit)?) {
        renderFinishedListener = listener
    }
}
