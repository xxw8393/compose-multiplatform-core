/*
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

import androidx.compose.runtime.mutableStateOf
import org.jetbrains.skia.DirectContext

/**
 * Holds the [DirectContext] from [androidx.compose.ui.scene.ComposeSceneRender] so composables
 * (e.g. [androidx.compose.ui.res.loadImageBitmap]) can align GPU import with the active GL context.
 *
 * **Multi-window**: last [update] wins; replace with a keyed registry if multiple Skia surfaces are used.
 */
internal object OhosSkiaDirectContextRegistry {
    internal val directContextState = mutableStateOf<DirectContext?>(null)

    internal fun update(context: DirectContext?) {
        directContextState.value = context
    }
}
