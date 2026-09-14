/*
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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocal
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState

/**
 * Optional screen / route label for OHOS scroll-jank reporting (`OTHER_SCROLL_JANK` → `pageName`).
 *
 * Provide near the root of each logical screen, then call [TrackOhosScrollJankPageName] **inside** the same
 * subtree so the value is mirrored into [ScrollJankPageNameRegistry] (composition locals do not propagate upward).
 *
 * Example:
 * ```
 * CompositionLocalProvider(LocalOhosScrollJankPageName provides "OrderDetail") {
 *   TrackOhosScrollJankPageName()
 *   ScreenContent()
 * }
 * ```
 */
val LocalOhosScrollJankPageName: CompositionLocal<String> = compositionLocalOf { "" }

/**
 * Mirrors [LocalOhosScrollJankPageName] into [ScrollJankPageNameRegistry]; place **inside** your
 * `CompositionLocalProvider(LocalOhosScrollJankPageName provides …)`.
 */
@Composable
fun TrackOhosScrollJankPageName() {
    val name = LocalOhosScrollJankPageName.current
    SideEffect {
        ScrollJankPageNameRegistry.userPageName = name
    }
}

/**
 * One-line helper when you only have a string route (no CompositionLocal).
 */
@Composable
fun RememberOhosScrollJankPageName(name: String) {
    val n by rememberUpdatedState(name)
    SideEffect {
        ScrollJankPageNameRegistry.userPageName = n
    }
}
