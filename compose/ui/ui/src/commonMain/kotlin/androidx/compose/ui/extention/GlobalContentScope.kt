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
// Define proxy function types
@DelicateComposeApi
typealias GlobalContent = @Composable ((content: @Composable () -> Unit) -> Unit)

/**
 * Proxy function to register custom Composable functions in Compose
 * Mainly used to add custom interceptions to all entry Composable methods
 */
@DelicateComposeApi
object GlobalContentScope {

    internal var content: GlobalContent = @Composable { content -> content() }
    // Is the tag initialized
    private var isInitialized = false

    /**
     * Initialize Global Composable Agent
     * @param content Composable agent to set up
     * @throws IllegalStateException If it's already initialized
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
