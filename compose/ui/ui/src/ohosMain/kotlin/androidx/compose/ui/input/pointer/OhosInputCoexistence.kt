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
 * OHOS-side default for the multi-input coexistence behavior (mouse hover alive during touch
 * gestures, no cross-cancellation between the two input kinds).
 *
 * It is enabled by default on OHOS because the ArkUI input pipeline omits or merges the
 * hovering mouse into touch streams. Applications that need the original upstream behavior
 * back can set [isHoverTouchCoexistenceEnabled] to `false` before creating the first Compose
 * view; changing it afterwards is undefined behavior.
 */
object OhosInputCoexistence {

    /**
     * Whether mouse hover and touch gestures coexist on OHOS. Copied into the framework-side
     * flag once per Compose view container initialization, before any pointer events.
     * Default: `true`.
     */
    var isHoverTouchCoexistenceEnabled: Boolean = true
}
