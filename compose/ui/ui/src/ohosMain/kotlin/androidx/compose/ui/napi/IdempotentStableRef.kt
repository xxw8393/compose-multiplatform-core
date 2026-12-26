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

package androidx.compose.ui.napi

import kotlin.concurrent.AtomicInt
import kotlin.concurrent.AtomicReference
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.StableRef

/**
 * Thread-safe, idempotent wrapper around [StableRef] that prevents double-free across
 * N-API / ArkTS / Kotlin teardown paths and tracks active handle count for leak checks.
 */
@OptIn(ExperimentalForeignApi::class)
internal class IdempotentStableRef<T : Any> private constructor(
    initialRef: StableRef<T>,
    val tag: String
) {
    private val refHolder = AtomicReference<StableRef<T>?>(initialRef)

    val isDisposed: Boolean
        get() = refHolder.value == null

    fun asCPointer(): COpaquePointer? = refHolder.value?.asCPointer()

    fun getOrNull(): T? = refHolder.value?.get()

    /**
     * Releases the underlying [StableRef] at most once. Returns true if this call
     * actually released the handle, false if it had already been disposed.
     */
    fun releaseOnce(): Boolean {
        val ref = refHolder.getAndSet(null) ?: return false
        activeCount.decrementAndGet()
        ref.dispose()
        return true
    }

    companion object {
        private val activeCount = AtomicInt(0)

        /** Current number of live [IdempotentStableRef] instances across the process. */
        val currentActiveCount: Int
            get() = activeCount.value

        fun <T : Any> create(value: T, tag: String = ""): IdempotentStableRef<T> {
            activeCount.incrementAndGet()
            return IdempotentStableRef(StableRef.create(value), tag)
        }
    }
}
