/*
 * Copyright 2026 Eazytec Co., Ltd.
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
package androidx.compose.ui.input.pointer

/**
 * Platform opt-in for multi-input coexistence: a hovering Mouse pointer stays tracked and
 * hit-tested while touch pointers are pressed, and its changes are exempt from out-of-bounds
 * gesture cancellation, so mouse hover and touch gestures do not interfere with each other.
 *
 * `false` (the default) keeps the original upstream behavior on every platform. A platform
 * whose input pipeline omits or merges the hovering mouse into touch streams — OHOS today —
 * enables this once during platform initialization, before the first Compose view receives
 * pointer events; other platforms can opt in the same way if they ever need it.
 *
 * This is not a runtime toggle: like ComposeUiFlags, changing it after pointer input has been
 * dispatched is undefined behavior. Applications override the platform default through the
 * platform-side toggle (on OHOS, `OhosInputCoexistence`) before creating the first view.
 */
internal object PointerInputCoexistenceFlags {

    /**
     * Whether mouse hover and touch gestures coexist. Gates the never-pressed Mouse exemptions
     * in PointerInputEventProcessor (mid-press hit testing), HitPathTracker (hover pointer id
     * survival) and PointerInputChange.isOutOfBounds (no gesture cancellation), plus the
     * OHOS-side "mouse removed" event synthesis. Default: false.
     */
    var isHoverTouchCoexistenceEnabled: Boolean = false
}
