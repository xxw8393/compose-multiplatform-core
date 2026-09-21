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

package androidx.compose.ui.backhandler

/**
 * Pluggable provider for platform back key dispatch. Kept in the low-level navigation-event
 * artifact so both navigationevent-compose and ui-backhandler can use it without a dependency
 * cycle. A platform UI registers an implementation when its Compose root is composed.
 */
public interface PlatformBackHandlerDispatcherProvider {
    /**
     * Registers a callback for the system back key. Returns a function to cancel the registration.
     * @param callback Return `true` if the event was consumed, `false` to let it propagate.
     */
    public fun addOnBackPressedCallback(callback: () -> Boolean): PlatformBackHandlerCancel
}

/** Handle to cancel a previously registered callback. */
public typealias PlatformBackHandlerCancel = () -> Unit

/** Registry populated by the current platform UI root. */
public object PlatformBackHandlerDispatcherProviderRegistry {
    private var provider: PlatformBackHandlerDispatcherProvider? = null

    public fun register(provider: PlatformBackHandlerDispatcherProvider) {
        this.provider = provider
    }

    public fun unregister() {
        provider = null
    }

    public fun getProvider(): PlatformBackHandlerDispatcherProvider? = provider
}
