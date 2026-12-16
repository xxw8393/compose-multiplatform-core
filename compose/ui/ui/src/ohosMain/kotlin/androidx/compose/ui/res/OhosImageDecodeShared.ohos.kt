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

package androidx.compose.ui.res

import androidx.compose.ui.platform.MainDispatcherFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.coroutineContext

internal suspend fun <T> runOnDecodeDefault(block: suspend () -> T): T {
    if (!OhosImageLoadConfig.parallelDecodeEnabled) {
        return runOnDecodeMain(block)
    }
    val current = coroutineContext[ContinuationInterceptor]
    return if (current == Dispatchers.Default) {
        block()
    } else {
        withContext(Dispatchers.Default) { block() }
    }
}

internal suspend fun <T> runOnDecodeMain(block: suspend () -> T): T {
    val main = MainDispatcherFactory.getDispatcher()
    val current = coroutineContext[ContinuationInterceptor]
    return if (current == main) {
        block()
    } else {
        withContext(main) { block() }
    }
}
