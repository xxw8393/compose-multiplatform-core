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

package androidx.compose.ui.graphics

import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_peekImageSizeFromRawFile
import cnames.structs.NativeResourceManager
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value

/** Reads encoded-image dimensions without decoding pixel content or selecting a renderer. */
@OptIn(ExperimentalForeignApi::class)
internal fun peekEncodedImageDimensionsFromRawFile(
    nativeResourceManager: CPointer<NativeResourceManager>,
    rawFilePath: String,
): Pair<Int, Int>? {
    if (rawFilePath.isEmpty()) return null
    return memScoped {
        val width = alloc<UIntVar>()
        val height = alloc<UIntVar>()
        val ok = androidx_compose_ui_arkui_utils_peekImageSizeFromRawFile(
            nativeResourceManager = nativeResourceManager,
            path = rawFilePath,
            outWidth = width.ptr,
            outHeight = height.ptr,
        )
        if (ok == 0) {
            null
        } else {
            val resolvedWidth = width.value.toInt()
            val resolvedHeight = height.value.toInt()
            if (resolvedWidth <= 0 || resolvedHeight <= 0) {
                null
            } else {
                resolvedWidth to resolvedHeight
            }
        }
    }
}
