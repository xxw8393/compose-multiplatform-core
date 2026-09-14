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

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import org.jetbrains.skia.ExternalSymbolName

@OptIn(ExperimentalForeignApi::class)
@ExternalSymbolName("skikobridge_napi_open_uri")
private external fun skikobridge_napi_open_uri(uri: CPointer<ByteVar>)

@OptIn(ExperimentalForeignApi::class)
private object OhosUriHandler : UriHandler {
    override fun openUri(uri: String) {
        memScoped { skikobridge_napi_open_uri(uri.cstr.ptr) }
    }
}

internal actual fun createPlatformUriHandler(): UriHandler = OhosUriHandler
