/*
 * Copyright 2026 Eazytec Co., Ltd.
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

import androidx.compose.ui.graphics.GpuImageBitmapSessionBinding
import androidx.compose.ui.platform.OhosGlImportSession
import androidx.compose.ui.platform.OhosSkiaDirectContextRegistry
import cnames.structs.NativeResourceManager
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.Image
import org.jetbrains.skia.drainOhosSurfaceBufferReleases
import org.jetbrains.skia.makeFromOhosSurfaceBuffer

/**
 * HarmonyOS native DMA decode plus Skiko `Image.makeFromOhosSurfaceBuffer`.
 * Shared by `loadImageBitmap` and app-level loaders such as a custom Coil `Decoder`.
 *
 * **Threading** (prefer the asynchronous path):
 * 1. [decodeNativePhase] runs `DecodeToPixelmapNative` on any thread, typically `Default`.
 * 2. [importToImageBitmap] runs `makeFromOhosSurfaceBuffer` and drain on the main / EGL thread.
 *
 * [decodeToImageBitmap] still runs both phases on the calling thread. Use it when
 * `decodeOnBackgroundThread` is false, or for a simple integration.
 *
 * **Switch**: this object does not read `OhosImageLoadConfig`.
 * `loadImageBitmap` checks `useNativeDmaDecodeWhenAvailable` itself.
 * Third-party loaders turn the path on or off at their own integration point.
 */
internal object SkiaNativeImageDecoder {
    private const val DMA_LOG_ENABLED = false
    private const val DMA_DIAGNOSTICS_ON_IMPORT_FAIL = true
    // Follows -Pandroidx.kLogLevel=DEBUG → KLogConfig.MIN_LOG_LEVEL allows DEBUG.
    private val yuvDmaDiagnosticsEnabled: Boolean =
        KLogConfig.MIN_LOG_LEVEL <= KLogLevel.DEBUG.value

    private enum class DmaSkipReason {
        GlNotCurrent,
        NoGlImportSession,
        EglNotReady,
        GenerationDrift,
        ContextMismatch,
        SessionIdMismatch,
    }

    private inline fun logDmaSkip(reason: DmaSkipReason, detail: () -> String) {
        if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.WARN_LEVEL) {
            kLog.w("SkiaNativeImageDecoder, DMA_SKIP reason=${reason.name} ${detail()}")
        }
    }

    private inline fun logDma(stage: String, message: () -> String) {
        if (DMA_LOG_ENABLED) {
            if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.DEBUG_LEVEL) {
                kLog.d("SkiaNativeImageDecoder, [$stage] ${message()}")
            }
        }
    }

    private inline fun logYuvDmaDiag(message: () -> String) {
        if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.DEBUG_LEVEL) {
            kLog.d("ImageDecodeDiag:, ${message()}")
        }
    }

    private inline fun logImageDecodeContract(message: () -> String) {
        if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.DEBUG_LEVEL) {
            kLog.d("ImageDecodeContract:, ${message()}")
        }
    }

    /**
     * Phase 1: native decode only. Safe on [kotlinx.coroutines.Dispatchers.Default].
     */
    fun decodeNativePhase(
        bytes: ByteArray,
        desiredWidthPx: Int = 0,
        desiredHeightPx: Int = 0,
        cropX: Int = 0,
        cropY: Int = 0,
        cropWidth: Int = 0,
        cropHeight: Int = 0,
    ): OhosDmaNativeDecodePayload? {
        if (bytes.isEmpty()) return null
        logDma("DMA_NATIVE_START") {
            "bytes=${bytes.size} desired=${desiredWidthPx}x$desiredHeightPx crop=$cropX,$cropY ${cropWidth}x$cropHeight"
        }
        val decodeHandle = decodeEncodedImageToNativeBufferHandle(
            encoded = bytes,
            desiredWidthPx = desiredWidthPx,
            desiredHeightPx = desiredHeightPx,
            cropX = cropX,
            cropY = cropY,
            cropWidth = cropWidth,
            cropHeight = cropHeight,
        )
        if (decodeHandle != null) {
            logDma("DMA_NATIVE_OK") { "path=decodeBufferHandle" }
            return NativeImageDecodePayload.DecodeHandle(decodeHandle)
        }
        val surfaceBuffer = decodeEncodedImageToNativeSurfaceBuffer(
            encoded = bytes,
            desiredWidthPx = desiredWidthPx,
            desiredHeightPx = desiredHeightPx,
            cropX = cropX,
            cropY = cropY,
            cropWidth = cropWidth,
            cropHeight = cropHeight,
        )
        if (surfaceBuffer != null) {
            logDma("DMA_NATIVE_OK") { "path=surfaceBuffer" }
            return NativeImageDecodePayload.SurfaceBuffer(surfaceBuffer)
        }
        logDma("DMA_NATIVE_FAIL") { "native decode returned null" }
        return null
    }

    /**
     * Phase 1 via [OH_ImageSourceNative_CreateFromRawFile] — no full-file [ByteArray] copy.
     */
    @OptIn(ExperimentalForeignApi::class)
    fun decodeNativePhaseFromRawFile(
        nativeResourceManager: CPointer<NativeResourceManager>,
        rawFilePath: String,
        desiredWidthPx: Int = 0,
        desiredHeightPx: Int = 0,
        cropX: Int = 0,
        cropY: Int = 0,
        cropWidth: Int = 0,
        cropHeight: Int = 0,
    ): OhosDmaNativeDecodePayload? {
        if (rawFilePath.isEmpty()) return null
        logDma("DMA_NATIVE_START") {
            "rawFile=$rawFilePath desired=${desiredWidthPx}x$desiredHeightPx crop=$cropX,$cropY ${cropWidth}x$cropHeight"
        }
        val decodeHandle = decodeEncodedImageToNativeBufferHandleFromRawFile(
            nativeResourceManager = nativeResourceManager,
            rawFilePath = rawFilePath,
            desiredWidthPx = desiredWidthPx,
            desiredHeightPx = desiredHeightPx,
            cropX = cropX,
            cropY = cropY,
            cropWidth = cropWidth,
            cropHeight = cropHeight,
        )
        if (decodeHandle != null) {
            logDma("DMA_NATIVE_OK") { "path=rawFileDecodeBufferHandle" }
            return NativeImageDecodePayload.DecodeHandle(decodeHandle)
        }
        val surfaceBuffer = decodeEncodedImageToNativeSurfaceBufferFromRawFile(
            nativeResourceManager = nativeResourceManager,
            rawFilePath = rawFilePath,
            desiredWidthPx = desiredWidthPx,
            desiredHeightPx = desiredHeightPx,
            cropX = cropX,
            cropY = cropY,
            cropWidth = cropWidth,
            cropHeight = cropHeight,
        )
        if (surfaceBuffer != null) {
            logDma("DMA_NATIVE_OK") { "path=rawFileSurfaceBuffer" }
            return NativeImageDecodePayload.SurfaceBuffer(surfaceBuffer)
        }
        logDma("DMA_NATIVE_FAIL") { "rawFile native decode returned null" }
        return null
    }

    /**
     * Phase 1 via [OH_ImageSourceNative_CreateFromFd] — sandbox/disk fd, no full-file [ByteArray] copy.
     * Caller must keep [fileDescriptor] valid for the duration of this call.
     */
    fun decodeNativePhaseFromFd(
        fileDescriptor: Int,
        desiredWidthPx: Int = 0,
        desiredHeightPx: Int = 0,
        cropX: Int = 0,
        cropY: Int = 0,
        cropWidth: Int = 0,
        cropHeight: Int = 0,
    ): OhosDmaNativeDecodePayload? {
        if (fileDescriptor < 0) return null
        logDma("DMA_NATIVE_START") {
            "fd=$fileDescriptor desired=${desiredWidthPx}x$desiredHeightPx crop=$cropX,$cropY ${cropWidth}x$cropHeight"
        }
        val decodeHandle = decodeEncodedImageToNativeBufferHandleFromFd(
            fileDescriptor = fileDescriptor,
            desiredWidthPx = desiredWidthPx,
            desiredHeightPx = desiredHeightPx,
            cropX = cropX,
            cropY = cropY,
            cropWidth = cropWidth,
            cropHeight = cropHeight,
        )
        if (decodeHandle != null) {
            logDma("DMA_NATIVE_OK") { "path=fdDecodeBufferHandle" }
            return NativeImageDecodePayload.DecodeHandle(decodeHandle)
        }
        val surfaceBuffer = decodeEncodedImageToNativeSurfaceBufferFromFd(
            fileDescriptor = fileDescriptor,
            desiredWidthPx = desiredWidthPx,
            desiredHeightPx = desiredHeightPx,
            cropX = cropX,
            cropY = cropY,
            cropWidth = cropWidth,
            cropHeight = cropHeight,
        )
        if (surfaceBuffer != null) {
            logDma("DMA_NATIVE_OK") { "path=fdSurfaceBuffer" }
            return NativeImageDecodePayload.SurfaceBuffer(surfaceBuffer)
        }
        logDma("DMA_NATIVE_FAIL") { "fd native decode returned null" }
        return null
    }

    /**
     * Phase 1 via [OH_ImageSourceNative_CreateFromFd] on an absolute sandbox file path.
     */
    fun decodeNativePhaseFromFile(
        filePath: String,
        desiredWidthPx: Int = 0,
        desiredHeightPx: Int = 0,
        cropX: Int = 0,
        cropY: Int = 0,
        cropWidth: Int = 0,
        cropHeight: Int = 0,
    ): OhosDmaNativeDecodePayload? {
        if (filePath.isEmpty()) return null
        logDma("DMA_NATIVE_START") {
            "file=$filePath desired=${desiredWidthPx}x$desiredHeightPx crop=$cropX,$cropY ${cropWidth}x$cropHeight"
        }
        val decodeHandle = decodeEncodedImageToNativeBufferHandleFromFile(
            filePath = filePath,
            desiredWidthPx = desiredWidthPx,
            desiredHeightPx = desiredHeightPx,
            cropX = cropX,
            cropY = cropY,
            cropWidth = cropWidth,
            cropHeight = cropHeight,
        )
        if (decodeHandle != null) {
            logDma("DMA_NATIVE_OK") { "path=fileDecodeBufferHandle" }
            return NativeImageDecodePayload.DecodeHandle(decodeHandle)
        }
        val surfaceBuffer = decodeEncodedImageToNativeSurfaceBufferFromFile(
            filePath = filePath,
            desiredWidthPx = desiredWidthPx,
            desiredHeightPx = desiredHeightPx,
            cropX = cropX,
            cropY = cropY,
            cropWidth = cropWidth,
            cropHeight = cropHeight,
        )
        if (surfaceBuffer != null) {
            logDma("DMA_NATIVE_OK") { "path=fileSurfaceBuffer" }
            return NativeImageDecodePayload.SurfaceBuffer(surfaceBuffer)
        }
        logDma("DMA_NATIVE_FAIL") { "file native decode returned null" }
        return null
    }

    /**
     * Phase 2: Skia EGL import. Must run on the GL thread with EGL current for [directContext].
     * When GL is not ready, returns null and releases [payload] so callers can Skia-fallback
     * without dispatching to Main.
     */
    fun importToImageBitmap(
        directContext: DirectContext,
        payload: OhosDmaNativeDecodePayload,
        controllerId: String? = null,
    ): ImageBitmap? {
        val importSession = OhosSkiaDirectContextRegistry.glImportSessionFor(directContext, controllerId)
            ?: run {
                logDmaSkip(DmaSkipReason.NoGlImportSession) {
                    "callerId=${controllerId ?: "none"}"
                }
                releasePayload(payload)
                return null
            }
        if (!importSession.ensureReadyForImport()) {
            logDmaSkip(DmaSkipReason.GlNotCurrent) {
                "controllerId=${importSession.controllerId} callerId=${controllerId ?: "none"}"
            }
            releasePayload(payload)
            return null
        }
        if (!validateSessionForImport(importSession, directContext)) {
            releasePayload(payload)
            return null
        }
        logDma("DMA_IMPORT_START") { "controllerId=${importSession.controllerId}" }
        return importPayloadWithContext(directContext, payload, importSession)
    }

    private fun importPayloadWithContext(
        directContext: DirectContext,
        payload: OhosDmaNativeDecodePayload,
        importSession: OhosGlImportSession,
    ): ImageBitmap? = when (payload) {
            is NativeImageDecodePayload.DecodeHandle -> {
                try {
                    val nativeBuffer = getNativeBufferFromDecodeBufferHandle(payload.handle) ?: run {
                        if (DMA_DIAGNOSTICS_ON_IMPORT_FAIL) {
                            logDecodeBufferHandleDiagnostics(payload.handle)
                        }
                        logDma("DMA_FAIL") { "getNativeBufferFromDecodeBufferHandle returned null" }
                        ImageDecodeTraceHook.onStage("dma_fail")
                        return null
                    }
                    importSkiaImage(
                        directContext = directContext,
                        bufferPtr = nativeBuffer,
                        pathLabel = "handle",
                        decodeHandleForDiagnostics = payload.handle,
                        importSession = importSession,
                    )
                } finally {
                    releaseDecodeBufferHandle(payload.handle)
                    logDma("DMA_RELEASE") { "decode handle" }
                    ImageDecodeTraceHook.onStage("dma_release")
                }
            }
            is NativeImageDecodePayload.SurfaceBuffer -> {
                try {
                    importSkiaImage(
                        directContext = directContext,
                        bufferPtr = payload.buffer,
                        pathLabel = "surfaceBuffer",
                        importSession = importSession,
                    )
                } finally {
                    releaseNativeSurfaceBuffer(payload.buffer)
                    logDma("DMA_RELEASE") { "surface buffer" }
                    ImageDecodeTraceHook.onStage("dma_release")
                }
            }
        }

    /** Sync convenience: native decode + import on the current thread (import requires GL current). */
    fun decodeToImageBitmap(
        bytes: ByteArray,
        directContext: DirectContext,
        controllerId: String? = null,
        desiredWidthPx: Int = 0,
        desiredHeightPx: Int = 0,
        cropX: Int = 0,
        cropY: Int = 0,
        cropWidth: Int = 0,
        cropHeight: Int = 0,
    ): ImageBitmap? {
        if (bytes.isEmpty()) return null
        val importSession = OhosSkiaDirectContextRegistry.glImportSessionFor(directContext, controllerId)
            ?: run {
                logDmaSkip(DmaSkipReason.NoGlImportSession) {
                    "callerId=${controllerId ?: "none"}"
                }
                return null
            }
        if (!importSession.ensureReadyForImport() ||
            !validateSessionForImport(importSession, directContext)
        ) {
            return null
        }
        logDma("DMA_START") {
            "bytes=${bytes.size} controllerId=${controllerId ?: OhosSkiaDirectContextRegistry.findControllerIdForContext(directContext) ?: "none"} " +
                "desired=${desiredWidthPx}x$desiredHeightPx crop=$cropX,$cropY ${cropWidth}x$cropHeight"
        }
        ImageDecodeTraceHook.onStage("dma_start")
        val payload = decodeNativePhase(
            bytes = bytes,
            desiredWidthPx = desiredWidthPx,
            desiredHeightPx = desiredHeightPx,
            cropX = cropX,
            cropY = cropY,
            cropWidth = cropWidth,
            cropHeight = cropHeight,
        ) ?: run {
            ImageDecodeTraceHook.onStage("dma_fail")
            return null
        }
        return importToImageBitmap(
            directContext = directContext,
            payload = payload,
            controllerId = controllerId,
        )
    }

    private fun validateSessionForImport(
        importSession: OhosGlImportSession,
        directContext: DirectContext,
    ): Boolean {
        val registrySession = OhosSkiaDirectContextRegistry.sessionFor(importSession.controllerId)
        if (!registrySession.isEglReady || !registrySession.isDirectContextValid) {
            logDmaSkip(DmaSkipReason.EglNotReady) {
                "controllerId=${importSession.controllerId} eglReady=${registrySession.isEglReady} " +
                    "contextValid=${registrySession.isDirectContextValid}"
            }
            return false
        }
        if (registrySession.currentGeneration() != importSession.generation) {
            logDmaSkip(DmaSkipReason.GenerationDrift) {
                "controllerId=${importSession.controllerId}"
            }
            return false
        }
        val registryContext = registrySession.directContextState.value
        if (registryContext != null && registryContext !== directContext) {
            logDmaSkip(DmaSkipReason.ContextMismatch) {
                "controllerId=${importSession.controllerId}"
            }
            return false
        }
        return true
    }

    /**
     * Release a native payload that was not consumed by [importToImageBitmap] (e.g. coroutine cancel
     * between [decodeNativePhase] and import).
     */
    @OptIn(ExperimentalForeignApi::class)
    fun releaseNativeDecodePayload(payload: OhosDmaNativeDecodePayload) {
        releasePayload(payload)
    }

    /**
     * GPU-import a referenced [OH_NativeBuffer] from native YUV/RGBA decode.
     */
    @OptIn(ExperimentalForeignApi::class)
    fun importFromDmaSurfaceBuffer(
        surfaceBuffer: COpaquePointer,
        directContext: DirectContext,
        isYuv: Boolean,
    ): ImageBitmap? {
        logDma(if (isYuv) "YUV_IMPORT_START" else "DMA_START") { "buffer=$surfaceBuffer yuv=$isYuv" }
        ImageDecodeTraceHook.onStage(if (isYuv) "yuv" else "dma_start")
        val importMode = if (isYuv) "yuv_native_buffer" else "rgba8888_premul"
        logImageDecodeContract {
            "phase=skia_import isYuv=$isYuv importMode=$importMode " +
                "colorType=${if (isYuv) "RGBA8888_OPAQUE(sampled)" else "RGBA8888_PREMUL"} " +
                "buffer=$surfaceBuffer"
        }
        logYuvDmaDiag {
            "import_start yuv=$isYuv mode=$importMode buffer=$surfaceBuffer " +
                "controller=${OhosSkiaDirectContextRegistry.findControllerIdForContext(directContext) ?: "unknown"}"
        }
        return try {
            var importError: Throwable? = null
            if (isYuv && yuvDmaDiagnosticsEnabled) {
                // Print native buffer format/usage on success path to diagnose NV21/NV12 mismatch.
                runCatching { logNativeBufferDiagnostics(surfaceBuffer) }
            }
            val skiaImage =
                try {
                    if (isYuv) {
                        // Native side auto-detects YUV buffer format and forces opaque RGB sampling.
                        Image.makeFromOhosSurfaceBuffer(
                            context = directContext,
                            surfaceBufferPtr = surfaceBuffer.rawValue,
                            colorType = ColorType.RGBA_8888,
                            alphaType = ColorAlphaType.OPAQUE,
                        )
                    } else {
                        Image.makeFromOhosSurfaceBuffer(
                            context = directContext,
                            surfaceBufferPtr = surfaceBuffer.rawValue,
                            colorType = ColorType.RGBA_8888,
                            alphaType = ColorAlphaType.PREMUL,
                        )
                    }
                } catch (t: Throwable) {
                    importError = t
                    if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.WARN_LEVEL) {
                        kLog.w("SkiaNativeImageDecoder: DMA import failed: ${t.message}")
                    }
                    null
                }
            if (skiaImage == null || skiaImage.width <= 0 || skiaImage.height <= 0) {
                logDma("DMA_FAIL") { "skia import failed yuv=$isYuv" }
                logImageDecodeContract {
                    "phase=skia_import_fail isYuv=$isYuv importMode=$importMode " +
                        "error=${importError?.message ?: "invalid_image"}"
                }
                logYuvDmaDiag {
                    "import_failed yuv=$isYuv mode=$importMode buffer=$surfaceBuffer " +
                        "error=${importError?.message ?: "unknown"}"
                }
                ImageDecodeTraceHook.onStage("dma_fail")
                return null
            }
            runCatching { drainOhosSurfaceBufferReleases() }
            logDma("DMA_SUCCESS") { "w=${skiaImage.width} h=${skiaImage.height} yuv=$isYuv" }
            logImageDecodeContract {
                "phase=skia_import_ok isYuv=$isYuv importMode=$importMode " +
                    "size=${skiaImage.width}x${skiaImage.height}"
            }
            logYuvDmaDiag {
                "import_success yuv=$isYuv mode=$importMode size=${skiaImage.width}x${skiaImage.height} buffer=$surfaceBuffer"
            }
            ImageDecodeTraceHook.onStage(if (isYuv) "yuv_success" else "dma_success")
            skiaImage.toComposeImageBitmapNoCopy()
        } finally {
            logDma("DMA_RELEASE") { "import done" }
            logYuvDmaDiag { "import_release yuv=$isYuv buffer=$surfaceBuffer" }
            ImageDecodeTraceHook.onStage("dma_release")
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun releasePayload(payload: OhosDmaNativeDecodePayload) {
        when (payload) {
            is NativeImageDecodePayload.DecodeHandle -> releaseDecodeBufferHandle(payload.handle)
            is NativeImageDecodePayload.SurfaceBuffer -> releaseNativeSurfaceBuffer(payload.buffer)
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun importSkiaImage(
        directContext: DirectContext,
        bufferPtr: COpaquePointer,
        pathLabel: String,
        decodeHandleForDiagnostics: COpaquePointer? = null,
        importSession: OhosGlImportSession? = null,
    ): ImageBitmap? {
        val skiaImage =
            try {
                Image.makeFromOhosSurfaceBuffer(
                    context = directContext,
                    surfaceBufferPtr = bufferPtr.rawValue,
                )
            } catch (t: Throwable) {
                if (KLogConfig.MIN_LOG_LEVEL <= KLogLevel.WARN_LEVEL) {
                    kLog.w("SkiaNativeImageDecoder: DMA import ($pathLabel) failed: ${t.message}")
                }
                null
            }
        if (skiaImage == null || skiaImage.width <= 0 || skiaImage.height <= 0) {
            if (DMA_DIAGNOSTICS_ON_IMPORT_FAIL) {
                if (decodeHandleForDiagnostics != null) {
                    logDecodeBufferHandleDiagnostics(decodeHandleForDiagnostics)
                } else {
                    logNativeBufferDiagnostics(bufferPtr)
                }
            }
            logDma("DMA_FAIL") { "skiaImage invalid ($pathLabel)" }
            ImageDecodeTraceHook.onStage("dma_fail")
            return null
        }
        logDma("DMA_SUCCESS") { "$pathLabel w=${skiaImage.width} h=${skiaImage.height}" }
        ImageDecodeTraceHook.onStage("dma_success")
        val binding = importSession?.let {
            GpuImageBitmapSessionBinding(
                controllerId = it.controllerId,
                generation = it.generation,
            )
        }
        return skiaImage.toComposeImageBitmapNoCopy(binding)
    }
}
