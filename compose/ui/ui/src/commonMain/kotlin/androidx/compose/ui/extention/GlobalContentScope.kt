/*
 * Copyright 2025 The Android Open Source Project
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

package androidx.compose.ui.extention

import androidx.compose.runtime.Composable
import kotlin.jvm.JvmStatic

// region Tencent Code
// Define the delegate function type.
@DelicateComposeApi
typealias GlobalContent = @Composable ((content: @Composable () -> Unit) -> Unit)

/**
 * Delegate registered around every entry Composable.
 * It wraps the content so callers can intercept composition at those entries.
 */
@DelicateComposeApi
object GlobalContentScope {

    internal var content: GlobalContent = @Composable { content -> content() }
    // Whether [initialize] has already run.
    private var isInitialized = false

    /**
     * Install the global Composable delegate.
     * @param content delegate to install
     * @throws IllegalStateException if [initialize] has already run
     */
    @DelicateComposeApi
    @JvmStatic
    fun initialize(content: GlobalContent) {
        if (isInitialized) {
            throw IllegalStateException("GlobalComposableRootScope has already been initialized. Initialization can only be performed once.")
        }
        isInitialized = true
        this.content = content
    }
}
// endregion
