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
import org.jetbrains.skia.OhosImageInteropSession
import org.jetbrains.skiko.ExperimentalSkikoApi

/**
 * Renderer-scoped OHOS native image interop.
 *
 * The value has the same type in Skia and Fusion Renderer modes. Callers should inspect the
 * returned import result instead of branching on the renderer backend. Do not retain the session
 * beyond the composition lifecycle that supplied it.
 */
@ExperimentalComposeUiApi
@ExperimentalSkikoApi
val LocalOhosImageInteropSession = compositionLocalOf<OhosImageInteropSession> {
    OhosImageInteropSession.Unsupported
}
