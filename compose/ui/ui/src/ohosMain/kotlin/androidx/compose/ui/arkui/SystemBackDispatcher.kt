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

package androidx.compose.ui.arkui

/**
 * Dispatches a system Back in visual-stack order: IME, Compose overlay, then page navigation.
 *
 * Dialog and Popup are registered with the NavigationEvent dispatcher. The legacy dispatcher is
 * the fallback page callback supplied by the ArkTS host, so invoking it first would skip overlays.
 */
internal inline fun dispatchSystemBack(
    consumeImeBack: () -> Boolean,
    navigationEventInputAttached: Boolean,
    dispatchNavigationEvent: () -> Boolean,
    dispatchLegacyBack: () -> Boolean,
): Boolean {
    if (consumeImeBack()) return true
    return if (navigationEventInputAttached) {
        dispatchNavigationEvent()
    } else {
        dispatchLegacyBack()
    }
}
