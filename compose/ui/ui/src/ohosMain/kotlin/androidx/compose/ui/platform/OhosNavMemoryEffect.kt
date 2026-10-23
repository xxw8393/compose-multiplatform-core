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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.delay

/**
 * Optional manual nav-root effect. Prefer automatic [OhosRouteMemoryObserver] when routes use
 * NavHost or [androidx.compose.ui.semantics.accessibilityRoute].
 */
@Composable
fun OhosNavMemoryEffect(activeRouteKey: String) {
    val controllerId = LocalOhosComposeControllerId.current
    val previousRouteKey = remember { mutableStateOf<String?>(null) }
    LaunchedEffect(activeRouteKey, controllerId) {
        if (!OhosImageMemoryPolicy.proactiveReclaimActive()) return@LaunchedEffect
        val previous = previousRouteKey.value
        previousRouteKey.value = activeRouteKey
        if (previous == null || previous == activeRouteKey) return@LaunchedEffect
        delay(OhosImageMemoryPolicy.NAV_TRANSITION_TRIM_DELAY_MS)
        if (previousRouteKey.value != activeRouteKey) return@LaunchedEffect
        OhosImageMemoryPolicy.trimOnNavTransitionSettled(
            controllerId = controllerId,
            fromRoute = previous,
            toRoute = activeRouteKey,
        )
    }
}
