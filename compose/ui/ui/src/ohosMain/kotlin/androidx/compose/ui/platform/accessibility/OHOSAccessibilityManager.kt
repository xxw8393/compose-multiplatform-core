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

package androidx.compose.ui.platform.accessibility

import androidx.compose.ui.platform.AccessibilityManager

/**
 * OHOS implementation of [AccessibilityManager].
 *
 * Provides bridge to system accessibility settings such as recommended timeouts.
 */
internal class OHOSAccessibilityManager : AccessibilityManager {

    /**
     * Whether a screen reader (e.g., ScreenCurtain or generic screen reader) is currently active.
     */
    var isScreenReaderEnabled: Boolean = false
        internal set

    /**
     * Whether the system setting for reducing animations is enabled.
     */
    var isAnimationReduceEnabled: Boolean = false
        internal set

    /**
     * The current system touch mode (0: default, etc.).
     */
    var touchMode: Int = 0
        internal set

    /**
     * Whether the system senior mode (large fonts/simple UI) is enabled.
     */
    var isSeniorModeEnabled: Boolean = false
        internal set

    override fun calculateRecommendedTimeoutMillis(
        originalTimeoutMillis: Long,
        containsIcons: Boolean,
        containsText: Boolean,
        containsControls: Boolean
    ): Long {
        // OHOS NDK currently doesn't expose a direct API for recommended timeout.
        // For now, we return the original value to maintain default behavior.
        // In the future, this can be bridged to OHOS system settings via NAPI if available.
        return originalTimeoutMillis
    }
}
