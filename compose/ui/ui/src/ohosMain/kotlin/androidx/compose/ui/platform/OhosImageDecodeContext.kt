/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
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

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.ExperimentalComposeUiApi
import org.jetbrains.skia.DirectContext

/**
 * Optional renderer context for OHOS native DMA image decoding.
 *
 * Fusion Renderer does not need this value. Skia Renderer provides it after its EGL and
 * [DirectContext] session is ready. External image loaders can pass the value to the native DMA
 * decode APIs without depending on Skia classes or branching on the active renderer.
 *
 * [memoryCacheKey] changes when the Skia GPU session changes. Include it in an external loader's
 * memory-cache key when this context is non-null.
 */
class OhosImageDecodeContext internal constructor(
    internal val controllerId: String,
    internal val directContextGeneration: Int,
) {
    val memoryCacheKey: String = "$controllerId@$directContextGeneration"
}

/**
 * The current OHOS image decode context.
 *
 * The value is null in Fusion Renderer and while a Skia Renderer GPU session is unavailable.
 */
@ExperimentalComposeUiApi
val LocalOhosImageDecodeContext = compositionLocalOf<OhosImageDecodeContext?> { null }

internal fun OhosImageDecodeContext.resolveDirectContext(): DirectContext? {
    val session = OhosSkiaDirectContextRegistry.peekSession(controllerId) ?: return null
    if (!session.isEglReady || !session.isDirectContextValid) return null
    if (session.currentGeneration() != directContextGeneration) return null
    return session.directContextState.value
}
