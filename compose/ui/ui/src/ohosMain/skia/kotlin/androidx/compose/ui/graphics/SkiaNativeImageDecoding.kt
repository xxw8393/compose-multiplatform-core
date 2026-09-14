/*
 * Copyright 2025 The Android Open Source Project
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

import org.jetbrains.skia.DirectContext

internal fun registerSkiaNativeImageDecoding() {
    installNativeImageDecoding { bytes: ByteArray, directContext: DirectContext, controllerId: String?, request: NativeImageDecodeRequest ->
        SkiaNativeImageDecoder.decodeToImageBitmap(
            bytes = bytes,
            directContext = directContext,
            controllerId = controllerId,
            desiredWidthPx = request.desiredWidthPx,
            desiredHeightPx = request.desiredHeightPx,
            cropX = request.cropX,
            cropY = request.cropY,
            cropWidth = request.cropWidth,
            cropHeight = request.cropHeight,
        )
    }
    installNativeImageImport { surfaceBuffer, directContext, isYuv ->
        SkiaNativeImageDecoder.importFromDmaSurfaceBuffer(surfaceBuffer, directContext, isYuv)
    }
    installNativeImageDecodePhase { bytes, desiredWidthPx, desiredHeightPx, cropX, cropY, cropWidth, cropHeight ->
        SkiaNativeImageDecoder.decodeNativePhase(
            bytes = bytes,
            desiredWidthPx = desiredWidthPx,
            desiredHeightPx = desiredHeightPx,
            cropX = cropX,
            cropY = cropY,
            cropWidth = cropWidth,
            cropHeight = cropHeight,
        )
    }
    installNativeImageDecodeRawFilePhase { nativeResourceManager, rawFilePath, desiredWidthPx, desiredHeightPx, cropX, cropY, cropWidth, cropHeight ->
        SkiaNativeImageDecoder.decodeNativePhaseFromRawFile(
            nativeResourceManager = nativeResourceManager,
            rawFilePath = rawFilePath,
            desiredWidthPx = desiredWidthPx,
            desiredHeightPx = desiredHeightPx,
            cropX = cropX,
            cropY = cropY,
            cropWidth = cropWidth,
            cropHeight = cropHeight,
        )
    }
    installNativeImageDecodeFilePhase { filePath, desiredWidthPx, desiredHeightPx, cropX, cropY, cropWidth, cropHeight ->
        SkiaNativeImageDecoder.decodeNativePhaseFromFile(
            filePath = filePath,
            desiredWidthPx = desiredWidthPx,
            desiredHeightPx = desiredHeightPx,
            cropX = cropX,
            cropY = cropY,
            cropWidth = cropWidth,
            cropHeight = cropHeight,
        )
    }
    installNativeImagePayloadImport { directContext, payload, controllerId ->
        SkiaNativeImageDecoder.importToImageBitmap(
            directContext = directContext,
            payload = payload,
            controllerId = controllerId,
        )
    }
    installNativeImagePayloadRelease { payload ->
        SkiaNativeImageDecoder.releaseNativeDecodePayload(payload)
    }
}
