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

import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorSpace
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.OhosImageImportResult
import org.jetbrains.skia.OhosImageInteropCapability
import org.jetbrains.skia.OhosImageInteropSession
import org.jetbrains.skia.OhosImageTransferMode
import org.jetbrains.skia.drainOhosSurfaceBufferReleases
import org.jetbrains.skia.impl.Native
import org.jetbrains.skia.impl.NativePointer
import org.jetbrains.skia.makeFromOhosSurfaceBuffer
import org.jetbrains.skiko.ExperimentalSkikoApi

@OptIn(ExperimentalSkikoApi::class)
internal class SkiaOhosImageInteropSession(private val decodeContext: OhosImageDecodeContext) :
    OhosImageInteropSession {
    override fun supports(capability: OhosImageInteropCapability): Boolean =
        capability == OhosImageInteropCapability.SURFACE_BUFFER_ZERO_COPY &&
            decodeContext.resolveDirectContext() != null

    @Suppress("DEPRECATION")
    override fun importSurfaceBuffer(
        surfaceBufferPtr: NativePointer,
        colorType: ColorType,
        alphaType: ColorAlphaType,
        colorSpace: ColorSpace,
    ): OhosImageImportResult {
        if (surfaceBufferPtr == Native.NullPointer) {
            return OhosImageImportResult.Failure("Cannot import a null OHOS SurfaceBuffer")
        }
        val directContext =
            decodeContext.resolveDirectContext()
                ?: return OhosImageImportResult.Failure(
                    "The Skia image interop session is no longer active"
                )
        val image: org.jetbrains.skia.Image =
            try {
                Image.makeFromOhosSurfaceBuffer(
                    context = directContext,
                    surfaceBufferPtr = surfaceBufferPtr,
                    colorType = colorType,
                    alphaType = alphaType,
                    colorSpace = colorSpace,
                )
            } catch (error: Exception) {
                return OhosImageImportResult.Failure(
                    message = "Skia failed to import the OHOS SurfaceBuffer",
                    cause = error,
                )
            }
        // The caller owns a successful image; close it once if result construction fails.
        // Recoverable release-queue failures do not discard a successfully imported image.
        return try {
            try {
                drainOhosSurfaceBufferReleases()
            } catch (error: Error) {
                throw error
            } catch (_: Exception) {}
            OhosImageImportResult.Success(
                image = image,
                transferMode = OhosImageTransferMode.ZERO_COPY,
            )
        } catch (error: Error) {
            runCatching { image.close() }
            throw error
        } catch (error: Exception) {
            runCatching { image.close() }
            OhosImageImportResult.Failure(
                message = "Skia failed to import the OHOS SurfaceBuffer",
                cause = error,
            )
        }
    }
}
