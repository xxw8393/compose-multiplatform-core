/*
 * Copyright (c) 2026 Eazytec. All rights reserved.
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

package androidx.compose.ui.res

import androidx.compose.ui.arkui.utils.OhosDmaDecodeOutput
import androidx.compose.ui.arkui.utils.OhosImageDecodeParams
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_decodeRawFileToDmaSurfaceBuffer
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_decodeToDmaSurfaceBuffer
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_peekImageSizeFromData
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_peekImageSizeFromRawFile
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_releaseSurfaceBuffer
import cnames.structs.NativeResourceManager
import kotlinx.cinterop.COpaque
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.COpaquePointerVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value

@OptIn(ExperimentalForeignApi::class)
internal object OhosNativeImageDecoder {
    data class DmaDecodeResult(
        val surfaceBuffer: COpaquePointer,
        val width: Int,
        val height: Int,
        val isYuv: Boolean,
    )

    fun peekDimensionsFromBytes(bytes: ByteArray): Pair<Int, Int>? = memScoped {
        if (bytes.isEmpty()) return null
        val outW = alloc<UIntVar>()
        val outH = alloc<UIntVar>()
        val ok = bytes.usePinned { pinned ->
            androidx_compose_ui_arkui_utils_peekImageSizeFromData(
                pinned.addressOf(0).reinterpret<UByteVar>(),
                bytes.size.toULong(),
                outW.ptr,
                outH.ptr,
            )
        }
        if (ok == 0) return null
        val w = outW.value.toInt()
        val h = outH.value.toInt()
        if (w <= 0 || h <= 0) null else w to h
    }

    fun peekDimensionsFromRawFile(
        nativeResourceManager: CPointer<NativeResourceManager>,
        path: String,
    ): Pair<Int, Int>? = memScoped {
        val outW = alloc<UIntVar>()
        val outH = alloc<UIntVar>()
        val ok = androidx_compose_ui_arkui_utils_peekImageSizeFromRawFile(
            nativeResourceManager.reinterpret<COpaque>(),
            path,
            outW.ptr,
            outH.ptr,
        )
        if (ok == 0) return null
        val w = outW.value.toInt()
        val h = outH.value.toInt()
        if (w <= 0 || h <= 0) null else w to h
    }

    fun decodeToDmaSurfaceBuffer(
        bytes: ByteArray,
        desiredWidth: Int,
        desiredHeight: Int,
        useNv21: Boolean,
    ): DmaDecodeResult? = memScoped {
        if (bytes.isEmpty()) return null
        val params = alloc<OhosImageDecodeParams>().also { p ->
            p.desiredWidth = desiredWidth.coerceAtLeast(0).toUInt()
            p.desiredHeight = desiredHeight.coerceAtLeast(0).toUInt()
            p.useNv21 = if (useNv21) 1 else 0
        }
        val outW = alloc<UIntVar>()
        val outH = alloc<UIntVar>()
        val isYuvSlot = alloc<IntVar>()
        val outBuffer = alloc<COpaquePointerVar>()
        val output = alloc<OhosDmaDecodeOutput>().apply {
            outWidth = outW.ptr
            outHeight = outH.ptr
            outIsYuv = isYuvSlot.ptr
            outSurfaceBuffer = outBuffer.ptr
        }
        val ok = bytes.usePinned { pinned ->
            androidx_compose_ui_arkui_utils_decodeToDmaSurfaceBuffer(
                pinned.addressOf(0).reinterpret<UByteVar>(),
                bytes.size.toULong(),
                params.ptr,
                output.ptr,
            )
        }
        if (ok == 0) return null
        val buffer = outBuffer.value ?: return null
        return DmaDecodeResult(
            surfaceBuffer = buffer,
            width = outW.value.toInt(),
            height = outH.value.toInt(),
            isYuv = isYuvSlot.value != 0,
        )
    }

    fun decodeRawFileToDmaSurfaceBuffer(
        nativeResourceManager: CPointer<NativeResourceManager>,
        path: String,
        desiredWidth: Int,
        desiredHeight: Int,
        useNv21: Boolean,
    ): DmaDecodeResult? = memScoped {
        val params = alloc<OhosImageDecodeParams>().also { p ->
            p.desiredWidth = desiredWidth.coerceAtLeast(0).toUInt()
            p.desiredHeight = desiredHeight.coerceAtLeast(0).toUInt()
            p.useNv21 = if (useNv21) 1 else 0
        }
        val outW = alloc<UIntVar>()
        val outH = alloc<UIntVar>()
        val isYuvSlot = alloc<IntVar>()
        val outBuffer = alloc<COpaquePointerVar>()
        val output = alloc<OhosDmaDecodeOutput>().apply {
            outWidth = outW.ptr
            outHeight = outH.ptr
            outIsYuv = isYuvSlot.ptr
            outSurfaceBuffer = outBuffer.ptr
        }
        val ok = androidx_compose_ui_arkui_utils_decodeRawFileToDmaSurfaceBuffer(
            nativeResourceManager.reinterpret<COpaque>(),
            path,
            params.ptr,
            output.ptr,
        )
        if (ok == 0) return null
        val buffer = outBuffer.value ?: return null
        return DmaDecodeResult(
            surfaceBuffer = buffer,
            width = outW.value.toInt(),
            height = outH.value.toInt(),
            isYuv = isYuvSlot.value != 0,
        )
    }

    fun releaseSurfaceBuffer(surfaceBuffer: COpaquePointer?) {
        androidx_compose_ui_arkui_utils_releaseSurfaceBuffer(surfaceBuffer)
    }
}
