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

@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    org.jetbrains.skiko.ExperimentalSkikoApi::class,
)
@file:Suppress("DEPRECATION", "unused")

package androidx.compose.ui.platform

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.Image
import org.jetbrains.skia.OhosImageDecodeFailureReason
import org.jetbrains.skia.OhosImageDecodeRequest
import org.jetbrains.skia.OhosImageDecodeResult
import org.jetbrains.skia.OhosImageDecoder
import org.jetbrains.skia.OhosImageImportResult
import org.jetbrains.skia.OhosImageInteropCapability
import org.jetbrains.skia.OhosImageInteropSession
import org.jetbrains.skia.drainOhosSurfaceBufferReleases
import org.jetbrains.skia.impl.Native
import org.jetbrains.skia.impl.NativePointer
import org.jetbrains.skia.makeFromOhosSurfaceBuffer

class OhosImageInteropContractTest {
    @Test
    fun invalidDecodeRequestHasTypedFailure() {
        val result =
            OhosImageDecoder.decode(
                OhosImageDecodeRequest.EncodedTargetSize(
                    bytes = ByteArray(0),
                    desiredWidthPx = 100,
                    desiredHeightPx = 100,
                )
            )

        val failure = assertIs<OhosImageDecodeResult.Failure>(result)
        assertEquals(OhosImageDecodeFailureReason.INVALID_INPUT, failure.reason)
    }

    @Test
    fun unsupportedSessionReportsCapabilityWithoutRendererBranch() {
        val session = OhosImageInteropSession.Unsupported

        assertFalse(session.supports(OhosImageInteropCapability.SURFACE_BUFFER_ZERO_COPY))
        val result = session.importSurfaceBuffer(surfaceBufferPtr = Native.NullPointer)
        val unsupported = assertIs<OhosImageImportResult.Unsupported>(result)
        assertEquals(OhosImageInteropCapability.SURFACE_BUFFER_ZERO_COPY, unsupported.capability)
    }

    @Test
    fun rawFileWithNullManagerIsInvalidInput() {
        val result =
            OhosImageDecoder.decode(
                OhosImageDecodeRequest.RawFile(
                    nativeResourceManager = null,
                    path = "resources/rawfile/image.png",
                    contentScaleMode = 0,
                    decodeSizeBucketPx = 0,
                )
            )

        val failure = assertIs<OhosImageDecodeResult.Failure>(result)
        assertEquals(OhosImageDecodeFailureReason.INVALID_INPUT, failure.reason)
    }

    @Test
    fun mediaResourceWithNullManagerIsInvalidInput() {
        val result =
            OhosImageDecoder.decode(
                OhosImageDecodeRequest.MediaResource(
                    nativeResourceManager = null,
                    resourceId = 1,
                    contentScaleMode = 0,
                    decodeSizeBucketPx = 0,
                )
            )

        val failure = assertIs<OhosImageDecodeResult.Failure>(result)
        assertEquals(OhosImageDecodeFailureReason.INVALID_INPUT, failure.reason)
    }
}

/**
 * Compile-time contract for source compatibility with the legacy Skiko OHOS image API.
 *
 * Only the already-released `Image.makeFromOhosSurfaceBuffer` remains available (Deprecated); the
 * unreleased legacy decode extensions (makeFromEncodedOhosTargetSize / makeFromRawFileOhos /
 * makeFromMediaOhos) were removed from both artifacts without Deprecated wrappers.
 *
 * This file is compiled once against the Skia artifact and once against the Fusion artifact.
 */
private object LegacyOhosImageApiCompileContract {
    fun importSurfaceBuffer(context: DirectContext, surfaceBufferPtr: NativePointer): Image =
        Image.makeFromOhosSurfaceBuffer(context, surfaceBufferPtr)

    fun drainReleases() = drainOhosSurfaceBufferReleases()
}
