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
 * Fixed teardown phases for OHOS container/scene disposal so that render/DirectContext
 * resources are always closed while the native XComponentRender and EGL context are alive.
 */
internal enum class TeardownOrder {
    /** Phase 1: Stop accepting new frames, input events, A11y queries, and async callbacks. */
    STOP_INPUT_AND_CALLBACKS,

    /** Phase 2: Close Render/DirectContext and release GPU resources while EGL is still alive. */
    CLOSE_RENDER_AND_GPU,

    /** Phase 3: Unregister from A11y, Interop, DirectContext, Messenger, and other registries. */
    UNREGISTER_REGISTRIES,

    /** Phase 4: Destroy native handles (EGL, XComponent, JsEnv StableRef). */
    RELEASE_NATIVE_HANDLES
}

/**
 * Scoped ownership contract for OHOS teardown actions.
 * Modules register their cleanup once and declare the phase instead of relying on implicit
 * override ordering across Container/Controller/Mediator subclasses.
 */
internal interface OhosDisposableScope {
    val isDisposingOrDisposed: Boolean

    fun register(
        order: TeardownOrder,
        name: String = "",
        action: () -> Unit
    ): AutoCloseable
}

/**
 * Idempotent, re-entrancy-safe coordinator executing registered cleanup actions strictly
 * in [TeardownOrder]. Exceptions from an individual action are isolated and forwarded to
 * [onError] so subsequent phases still complete.
 */
internal class OhosDisposableCoordinator(
    private val onError: ((phase: TeardownOrder, name: String, error: Throwable) -> Unit)? = null
) : OhosDisposableScope {

    private class Entry(
        val order: TeardownOrder,
        val name: String,
        val action: () -> Unit,
        var active: Boolean = true
    )

    private val entries = mutableListOf<Entry>()
    private var disposing: Boolean = false
    private var disposed: Boolean = false

    override val isDisposingOrDisposed: Boolean
        get() = disposing || disposed

    override fun register(
        order: TeardownOrder,
        name: String,
        action: () -> Unit
    ): AutoCloseable {
        if (isDisposingOrDisposed) {
            runCatching { action() }.onFailure { onError?.invoke(order, name, it) }
            return NoOpCloseable
        }
        val entry = Entry(order = order, name = name, action = action)
        entries.add(entry)
        return object : AutoCloseable {
            override fun close() {
                entry.active = false
                entries.remove(entry)
            }
        }
    }

    /**
     * Executes all active registered actions in ascending [TeardownOrder] phase order.
     * Safe to invoke multiple times or re-entrantly.
     */
    fun dispose() {
        if (disposing || disposed) return
        disposing = true
        try {
            val snapshot = entries.toList()
            entries.clear()
            for (phase in TeardownOrder.values()) {
                for (entry in snapshot) {
                    if (!entry.active || entry.order != phase) continue
                    entry.active = false
                    try {
                        entry.action()
                    } catch (t: Throwable) {
                        onError?.invoke(entry.order, entry.name, t)
                    }
                }
            }
        } finally {
            disposed = true
            disposing = false
        }
    }

    private object NoOpCloseable : AutoCloseable {
        override fun close() = Unit
    }
}
