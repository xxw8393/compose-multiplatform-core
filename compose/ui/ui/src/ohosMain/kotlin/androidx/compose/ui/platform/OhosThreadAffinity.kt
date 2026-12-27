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

import androidx.compose.ui.internal.getCurrentThreadId

/**
 * Explicit thread-affinity guard for OHOS cross-language boundaries (G4):
 * - N-API owner thread
 * - Render / EGL / Skia context thread
 *
 * Replacing ad-hoc volatile flags with explicit boundary checks surfaces mis-dispatched
 * callbacks immediately in debug builds instead of failing later as random crashes.
 */
internal class OhosThreadAffinityGuard(
    val laneName: String,
    private val expectedThreadId: Long = getCurrentThreadId(),
    private val onViolation: ((laneName: String, expected: Long, actual: Long, op: String) -> Unit)? = null
) {
    fun isOnExpectedThread(): Boolean = getCurrentThreadId() == expectedThreadId

    fun check(operation: String): Boolean {
        val actual = getCurrentThreadId()
        if (actual != expectedThreadId) {
            onViolation?.invoke(laneName, expectedThreadId, actual, operation)
            return false
        }
        return true
    }
}
