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
import androidx.compose.runtime.DisposableEffect

/**
 * Optional manual route scope for explicit [OhosImageMemoryPolicy.trimOnRouteLeave].
 *
 * Framework auto path ([OhosRouteMemoryObserver] + [OhosRouteMemorySemanticsBridge]) already
 * soft-trims on leave (and heavy-trims on Back only when
 * [OhosImageMemoryPolicy.heavyTrimOnRouteLeaveEnabled]) when routes use
 * [androidx.compose.ui.semantics.accessibilityRoute] / NavHost `IsRouteNode`.
 *
 * @param heavyTrim `null` follows [OhosImageMemoryPolicy.heavyTrimOnRouteLeaveEnabled]; `false`
 *   forces FPS-safe soft leave (L2/DMA/layers only); `true` forces text+Skia heavy leave.
 */
@Composable
fun OhosRouteMemoryScope(
    routeKey: String = "route",
    heavyTrim: Boolean? = null,
    content: @Composable () -> Unit,
) {
    val controllerId = LocalOhosComposeControllerId.current
    DisposableEffect(routeKey, controllerId, heavyTrim) {
        onDispose {
            OhosImageMemoryPolicy.trimOnRouteLeave(
                controllerId = controllerId,
                routeKey = routeKey,
                heavyTrim = heavyTrim,
            )
        }
    }
    content()
}
