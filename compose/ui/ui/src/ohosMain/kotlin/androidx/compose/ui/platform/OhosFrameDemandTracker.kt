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
 * Tracks whether a frame actually has dirty content before requesting/submitting VSync (#21),
 * and optionally accumulates a coarse dirty bounding box for partial redraw (#24).
 */
internal class OhosFrameDemandTracker {
    var hasPendingFrame: Boolean = false
        private set

    var isVisible: Boolean = true
        set(value) {
            field = value
            if (!value) {
                hasPendingFrame = false
            }
        }

    var suppressedFrameCount: Long = 0L
        private set

    fun markDirty() {
        if (isVisible) {
            hasPendingFrame = true
        }
    }

    /** Returns true if a frame should be rendered, clearing the pending flag. */
    fun consumeFrameRequest(): Boolean {
        if (!isVisible || !hasPendingFrame) {
            suppressedFrameCount++
            return false
        }
        hasPendingFrame = false
        return true
    }
}
