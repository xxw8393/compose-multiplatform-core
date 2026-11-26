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

package androidx.compose.ui.napi

import kotlinx.atomicfu.atomic

/**
 * Holds a reference that [dispose] releases.
 *
 * Used where Kotlin meets HarmonyOS JS. JS objects are not always collected promptly,
 * so some paths must drop the JS reference to the Kotlin object explicitly.
 *
 * @author gavinbaoliu
 * @since 2024/11/25
 */
internal class DisposableRef<out T : Any>(value: T) {

    private val value = atomic<T?>(value)
    private val lateAccessLogged = atomic(false)

    fun get(): T? = value.value.also {
        if (it == null) {
            if (lateAccessLogged.compareAndSet(expect = false, update = true)) {
                try {
                    androidx.compose.ui.graphics.kLog.w("DisposableRef is disposed!")
                } catch (_: Throwable) {
                    // A diagnostic failure must not escape a Kotlin/Native callback boundary.
                }
            }
        }
    }

    fun dispose() {
        if (value.getAndSet(null) == null) return
        try {
            androidx.compose.ui.graphics.kLog.d("DisposableRef is disposed.")
        } catch (_: Throwable) {
            // The reference is already cleared; logging must not make disposal fail.
        }
    }
}
