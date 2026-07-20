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

package androidx.compose.ui.platform

import androidx.compose.runtime.InternalComposeApi
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.arkui.ArkUIViewController
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelStoreOwner
import org.jetbrains.skia.DirectContext
import platform.ArkTS.ArkTS_Napi_NativeModule.napi_env

/**
 * The CompositionLocal containing the current [napi_env].
 */
val LocalNapiEnv = staticCompositionLocalOf<napi_env> {
    noLocalProvidedFor("LocalNapiEnv")
}

/**
 * The CompositionLocal containing the current [Context].
 */
val LocalContext = staticCompositionLocalOf<Context> {
    noLocalProvidedFor("LocalContext")
}

/**
 * Skia [DirectContext] for the active OHOS self-render surface, when available.
 * Also mirrored into [OhosSkiaDirectContextRegistry] for non-composable callers.
 */
val LocalOhosSkiaDirectContext = compositionLocalOf<DirectContext?> { null }

/**
 * The CompositionLocal containing the current [UIContext].
 */
val LocalUIContext = staticCompositionLocalOf<UIContext> {
    noLocalProvidedFor("LocalUIContext")
}

/**
 * The CompositionLocal containing the current [ArkUIViewController].
 */
val LocalArkUIViewController = staticCompositionLocalOf<ArkUIViewController> {
    noLocalProvidedFor("LocalArkUIViewController")
}

/**
 * The CompositionLocal containing the current [SemanticsOwner].
 */
val LocalSemanticsOwner = staticCompositionLocalOf<SemanticsOwner?> { null }

/**
 * The CompositionLocal containing the current [LifecycleOwner].
 */

//val LocalLifecycleOwner = staticCompositionLocalOf<LifecycleOwner> {
//    noLocalProvidedFor("LocalLifecycleOwner")
//}

/**
 * The CompositionLocal containing the current [ViewModelStoreOwner].
 */
val LocalViewModelStoreOwner = staticCompositionLocalOf<ViewModelStoreOwner> {
    noLocalProvidedFor("LocalViewModelStoreOwner")
}


/**
 * The CompositionLocal containing the current [LocalInterfaceOrientation].
 */
@InternalComposeApi
val LocalInterfaceOrientation = staticCompositionLocalOf { InterfaceOrientation.Portrait }

val LocalApiVersion = staticCompositionLocalOf<Int> {
    error("CompositionLocal LocalApiVersion not provided")
}

private fun noLocalProvidedFor(name: String): Nothing {
    error("CompositionLocal $name not present")
}
