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

package androidx.compose.ui.platform

interface FrameCallback {
    /** Whether this callback is a prefetch callback (dispatched after frame draw, not on vsync). */
    val isPrefetch: Boolean get() = false

    // region ohos
    /** Whether this callback represents a caller suspended on a platform frame clock. */
    val isFrameClockAwaiter: Boolean get() = false
    // endregion

    fun doFrame(frameTimeNanos: Long)
}
