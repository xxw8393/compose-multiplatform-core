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
 * Render layering mode for OHOS hosts (#31):
 * - [SINGLE_LAYER]: Default fast path for pure Compose pages (no extra transparent overlay,
 *   no sandwich clipping, lower memory and overdraw).
 * - [SANDWICH_INTEROP]: Activated on demand when at least one native ArkUI interop view is mounted.
 */
internal enum class OhosLayerMode {
    SINGLE_LAYER,
    SANDWICH_INTEROP
}

/**
 * Reference-counted controller that upgrades a container to [OhosLayerMode.SANDWICH_INTEROP]
 * on the first mounted interop view and downgrades back to [OhosLayerMode.SINGLE_LAYER] once
 * all interop views are removed.
 */
internal class OhosSandwichModeController(
    private val onModeChanged: ((OhosLayerMode) -> Unit)? = null
) {
    private var activeInteropCount: Int = 0

    var currentMode: OhosLayerMode = OhosLayerMode.SINGLE_LAYER
        private set

    /** Whether the host XComponent needs full-screen alpha blending (#32). */
    val requiresTransparentSurface: Boolean
        get() = currentMode == OhosLayerMode.SANDWICH_INTEROP

    fun onInteropMounted() {
        activeInteropCount++
        updateMode()
    }

    fun onInteropUnmounted() {
        if (activeInteropCount > 0) {
            activeInteropCount--
        }
        updateMode()
    }

    private fun updateMode() {
        val next = if (activeInteropCount > 0) {
            OhosLayerMode.SANDWICH_INTEROP
        } else {
            OhosLayerMode.SINGLE_LAYER
        }
        if (next != currentMode) {
            currentMode = next
            onModeChanged?.invoke(next)
        }
    }
}
