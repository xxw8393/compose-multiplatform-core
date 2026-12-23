/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package androidx.compose.ui.platform

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.arkui.InternalArkUIViewController
import androidx.compose.ui.arkui.extra.Key
import androidx.compose.ui.arkui.extra.getOrPut
import androidx.compose.ui.arkui.extra.key

private val surfaceKey: Key<ImageSurfaceVisibility> by key()

internal val InternalArkUIViewController.imageSurfaceVisibility
    get() = extras.getOrPut(surfaceKey) { ImageSurfaceVisibility(this) }

/**
 * An ArkUI surface can be partly exposed while its host still considers the page stopped.
 * Listen once per surface, including when multiple owners share its messenger. This signal
 * only controls pixel protection and redraw. It must never advance the host lifecycle.
 */
@OptIn(InternalComposeUiApi::class)
internal class ImageSurfaceVisibility(
    controller: InternalArkUIViewController,
) {
    private val observers = mutableSetOf<() -> Unit>()
    var partiallyVisible = false
        private set
    var outside = false
        private set

    init {
        controller.messenger.onReceive("compose.ui:ImageSurface.visibility") { state ->
            partiallyVisible = state == "partial"
            outside = state == "outside"
            observers.toList().forEach { it() }
            ""
        }
    }

    fun observe(observer: () -> Unit): () -> Unit {
        observers.add(observer)
        return { observers.remove(observer) }
    }
}
