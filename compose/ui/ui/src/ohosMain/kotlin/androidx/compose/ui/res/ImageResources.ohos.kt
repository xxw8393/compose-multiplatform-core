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

package androidx.compose.ui.res

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.platformLockObject
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.synchronized
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.arkui.BasicArkUIViewController
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.GpuImageBitmapSessionBinding
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.OhosDmaNativeDecodePayload
import androidx.compose.ui.graphics.OhosNativeDmaDecodeRequest
import androidx.compose.ui.graphics.OhosResourceImageDecodeRequest
import androidx.compose.ui.graphics.OhosResourceImageSource
import androidx.compose.ui.graphics.OhosTargetSizeContentScaleMode
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.asSkiaImageOrNull
import androidx.compose.ui.graphics.decodeImageBitmapWithNativeDma
import androidx.compose.ui.graphics.decodeImageBitmapWithTargetSizeDma
import androidx.compose.ui.graphics.decodeNativeImagePhase
import androidx.compose.ui.graphics.decodeNativeImagePhaseFromFile
import androidx.compose.ui.graphics.decodeNativeImagePhaseFromRawFile
import androidx.compose.ui.graphics.decodeResourceImage
import androidx.compose.ui.graphics.importNativeImagePayloadToBitmap
import androidx.compose.ui.graphics.isOhosResourceImageDecodeInstalled
import androidx.compose.ui.graphics.isOhosTargetSizeDmaDecodeInstalled
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.peekEncodedImageDimensionsFromData
import androidx.compose.ui.graphics.peekEncodedImageDimensionsFromFile
import androidx.compose.ui.graphics.peekEncodedImageDimensionsFromRawFile
import androidx.compose.ui.graphics.releaseNativeImageDecodePayload
import androidx.compose.ui.graphics.releaseSkiaBackingIfHeld
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmapNoCopy
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalOhosComposeControllerId
import androidx.compose.ui.platform.LocalOhosSkiaDirectContext
import androidx.compose.ui.platform.LocalOhosSkiaDirectContextGeneration
import androidx.compose.ui.platform.LowMemoryLevel
import androidx.compose.ui.platform.LowMemoryMonitor
import androidx.compose.ui.platform.MainDispatcherFactory
import androidx.compose.ui.platform.OhosImageDecodeContext
import androidx.compose.ui.platform.OhosImageDecodeSessionKey
import androidx.compose.ui.platform.OhosImageMemoryPolicy
import androidx.compose.ui.platform.OhosSkiaDirectContextRegistry
import androidx.compose.ui.platform.OnLowMemoryCallback
import androidx.compose.ui.platform.isOhosImageDecodeSessionCacheable
import androidx.compose.ui.platform.resolveOhosImageDecodeSessionKey
import androidx.compose.ui.platform.shouldHonorCurrentReclaimDispatch
import androidx.compose.ui.res.internal.OhosAssetReader
import kotlin.concurrent.Volatile
import kotlin.math.roundToInt
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.Data
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Paint as SkPaint
import org.jetbrains.skia.Rect as SkRect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface
import org.jetbrains.skiko.currentNanoTime

internal fun canUseNativeRawFileImageSource(
    rawFilePath: String?,
    controllerId: String?,
    decodeConfig: OhosImageDecodeConfigSnapshot? = null,
): Boolean =
    (decodeConfig?.nativeRawFileEnabled ?: OhosImageLoadConfig.useNativeRawFileImageSourceWhenAvailable) &&
        !rawFilePath.isNullOrEmpty() &&
        !controllerId.isNullOrEmpty()

internal fun canUseNativeFileImageSource(filePath: String?): Boolean =
    OhosImageLoadConfig.useNativeFileImageSourceWhenAvailable &&
        !filePath.isNullOrEmpty() &&
        OhosAssetReader.normalizeLocalFilePath(filePath).startsWith("/")

@OptIn(ExperimentalForeignApi::class)
private fun peekEncodedDimensionsFromRawFile(
    rawFilePath: String,
    controllerId: String,
): Pair<Int, Int>? =
    runCatching {
        peekEncodedImageDimensionsFromRawFile(
            OhosAssetReader.nativeResourceManager(controllerId),
            rawFilePath,
        )
    }.getOrNull()

private fun peekEncodedDimensionsFromFile(filePath: String): Pair<Int, Int>? =
    runCatching { peekEncodedImageDimensionsFromFile(filePath) }.getOrNull()

private fun resolveEncodedBytesForSkiaFallback(
    encodedBytes: ByteArray,
    rawFilePath: String?,
    controllerId: String,
    mediaResId: Int? = null,
    sourceKey: String = "",
    expectedManagerGeneration: Long? = null,
): ByteArray {
    if (encodedBytes.isNotEmpty()) return encodedBytes
    if (!rawFilePath.isNullOrEmpty()) {
        return OhosAssetReader.read(rawFilePath, controllerId, expectedManagerGeneration)
    }
    if (mediaResId != null) {
        val mark = kotlin.time.TimeSource.Monotonic.markNow()
        val result = OhosAssetReader.readMediaContent(mediaResId, controllerId, expectedManagerGeneration)
        val elapsed = mark.elapsedNow().inWholeMilliseconds
        if (elapsed > 16L) {
            // Debug-level only: main-thread NAPI media read is expected; avoid warn spam in
            // production.
            kLog.d(
                "OhosImageDecode: mediaResId IO on main thread took ${elapsed}ms [key=$sourceKey resId=$mediaResId]"
            )
        }
        return result
    }
    return encodedBytes
}

/** Intrinsic size from encoded headers without allocating full decode pixels. */
private fun peekEncodedDimensionsSkia(bytes: ByteArray): Pair<Int, Int>? {
    if (bytes.isEmpty()) return null
    val data = try {
        Data.makeFromBytes(bytes)
    } catch (_: Throwable) {
        return null
    }
    val codec = try {
        Codec.makeFromData(data)
    } catch (_: Throwable) {
        data.close()
        return null
    }
    return try {
        val w = codec.size.x
        val h = codec.size.y
        if (w <= 0 || h <= 0) null else w to h
    } finally {
        codec.close()
        data.close()
    }
}

private fun peekEncodedDimensions(
    bytes: ByteArray,
    decodeConfig: OhosImageDecodeConfigSnapshot? = null,
): Pair<Int, Int>? {
    if (bytes.isEmpty()) return null
    if ((decodeConfig?.nativeImageInfoPeekEnabled ?: OhosImageLoadConfig.useNativeImageInfoPeekWhenAvailable)) {
        runCatching { peekEncodedImageDimensionsFromData(bytes) }.getOrNull()?.let { return it }
    }
    return peekEncodedDimensionsSkia(bytes)
}

/** Header peek for painter-bundle measure; rawfile first, then non-empty encoded bytes. */
private fun peekOhosResourceEncodedSizeForMeasure(
    rawFilePath: String?,
    encodedBytes: ByteArray,
    controllerId: String,
): Pair<Int, Int>? {
    val path = rawFilePath?.takeIf { it.isNotEmpty() }
    if (path != null && controllerId.isNotBlank()) {
        peekEncodedDimensionsFromRawFile(path, controllerId)?.let { return it }
    }
    if (encodedBytes.isNotEmpty()) {
        return peekEncodedDimensions(encodedBytes)
    }
    return null
}

internal val EmptyEncodedBytes = ByteArray(0)

/**
 * OHOS Resource Image Loading Strategy ([painterResource] / [loadImageBitmap] , etc.).
 *
 * Resource bytes usually come from [OhosAssetReader], matching the host-side rawfile `ResourceReader`.
 */
object OhosImageLoadConfig {
    /**
     * When true, import encoded bytes with `Image.makeFromEncoded` and [toComposeImageBitmapNoCopy],
     * skipping the full `toBitmap()` copy. If that decode fails, fall back to [ByteArray.decodeToImageBitmap].
     */
    var useSkiaEncodedNoCopy: Boolean = true

    /**
     * Enables OHOS native DMA decoding. CMP selects the active renderer implementation internally.
     */
    var useNativeDmaDecodeWhenAvailable: Boolean = true

    /** Enables the static-bitmap bridge used by Compose Resources painterResource on OHOS. */
    var useComposeResourcePainterFastPath: Boolean = true

    /**
     * When native DMA decode is enabled:
     * - true: prefer NV21 (native may still skip SetPixelFormat for alpha sources)
     * - false: do not SetPixelFormat (decoder default, typically RGBA)
     *
     * Actual output may still differ; Skia import follows the real NativeBuffer format.
     */
    var useYuvDecodeWhenAvailable: Boolean = true

    /**
     * When true (default), [loadImageBitmap] performs target-size decode when positive
     * [targetWidthPx]/[targetHeightPx] are supplied. Set false to force full-intrinsic decode.
     */
    var enableTargetSizeDecodeExperimental: Boolean = true

    /**
     * Controls CMP Composable auto layout-target (no explicit [targetWidthPx]/[targetHeightPx]):
     * - **true:** decode **once** at the layout or draw size. Header size is used for measure
     *   only. Non-layout callers (e.g. [Canvas.drawImage]) seed a single decode target from
     *   SkiaBackedCanvas via GpuImageBitmapDrawGate.notifyBeforeNoCopyDraw (dst size when larger
     *   than the 1×1 placeholder, else capped [autoTargetIntrinsicCapPx]). Image(bitmap) waits for
     *   layout only — prepareToDraw must not seed a capped size ahead of the layout consumer.
     * - **false (default):** skip the auto layout target and decode the **full encoded intrinsic**
     *   as soon as the session is ready (earlier first frame, higher memory).
     *
     * Explicit targets still follow [enableTargetSizeDecodeExperimental]. Imperative
     * external-loader APIs ([loadImageBitmapWithNativeDma], non-Composable [loadImageBitmap], …)
     * never read this flag.
     */
    var enableAutoLayoutTargetDecode: Boolean = false

    /**
     * Max long-edge (px) for the **no-layout fallback** decode when auto layout-target is on but no
     * layout consumer attaches (e.g. fixed-size [Canvas.drawImage]). Measure for unsized
     * [androidx.compose.foundation.Image] is capped by [autoTargetMaxMeasureHintPx] (not this cap).
     * `0` = use full encoded size for that fallback.
     */
    var autoTargetIntrinsicCapPx: Int = 256

    /**
     * Max long-edge (px) for unconstrained / wrap_content [androidx.compose.foundation.Image]
     * measure. Prevents multi-megapixel camera photos (e.g. 4000×3000) from blowing up
     * unconstrained parents while preserving their native aspect ratio. `0` = unconstrained (full
     * encoded size).
     */
    var autoTargetMaxMeasureHintPx: Int = 2048

    /**
     * When true (default), use [OH_ImageSourceNative_GetImageInfo] for intrinsic / decode-plan peek
     * instead of Skia [Codec] when possible (rawfile + encoded bytes).
     */
    var useNativeImageInfoPeekWhenAvailable: Boolean = true

    /**
     * When true (default), absolute sandbox/disk paths use [OH_ImageSourceNative_CreateFromFd] for
     * native DMA decode ([loadImageBitmapFromFile]).
     */
    var useNativeFileImageSourceWhenAvailable: Boolean = true

    /**
     * When true (default), rawfile paths use [OH_ImageSourceNative_CreateFromRawFile] for native
     * DMA decode and [OH_ImageSourceNative_GetImageInfo] peek — avoids reading full file into
     * [ByteArray].
     */
    var useNativeRawFileImageSourceWhenAvailable: Boolean = true

    /**
     * Keep this value small enough to avoid visible quality mismatch, and large enough to avoid
     * cache fragmentation.
     */
    var decodeSizeBucketPx: Int = 16

    /**
     * When true (default), [rememberOhosResourcePainterBundle] decodes Skia paths on
     * [kotlinx.coroutines.Dispatchers.Default]. DMA: native decode on Default, Skia EGL import on
     * Main only ([loadImageBitmapDmaPhase]).
     */
    var decodeOnBackgroundThread: Boolean = true

    /**
     * Global default for [rememberOhosPainterResource] visibility gating.
     * [rememberOhosLazyListImage] always enables per-instance visibility gate.
     */
    var decodeOnlyWhenVisibleDefault: Boolean = false

    /**
     * When true, logs draw-time alerts when a no-copy DMA
     * [androidx.compose.ui.graphics.ImageBitmap] is recorded under blur / offscreen
     * [androidx.compose.ui.graphics.layer.GraphicsLayer]. For device verification only; keep false
     * in production unless diagnosing compat issues.
     */
    var dmaCompatProbeEnabled: Boolean = false

    /**
     * When true, skip native DMA when both intrinsic dimensions are below [minNativeDmaDimensionPx]
     * (platform allocator often fails on tiny icons). Default **false** — all images attempt DMA.
     */
    var skipNativeDmaForSmallIntrinsic: Boolean = false

    /** Used only when [skipNativeDmaForSmallIntrinsic] is true. Default 64px. */
    var minNativeDmaDimensionPx: Int = 64

    /**
     * Skia-only: skip native YUV DMA when target is much smaller than source (prefer Skia Codec
     * subsampled decode first).
     */
    var dmaSkipFirstWhenTargetToSrcMaxAxisRatio: Float = 0.2f

    /**
     * When true, [rememberOhosResourcePainterBundle] evicts its L2 entry when the composable leaves
     * the tree. Default false (LazyList recent-window path). Framework-internal only — immediate
     * evict tends to thrash under scroll; not a product toggle.
     */
    internal var evictL2OnPainterDispose: Boolean = false
}

/** Immutable decode configuration captured when one image request is created. */
internal data class OhosImageDecodeConfigSnapshot(
    val targetSizeDecodeEnabled: Boolean,
    val nativeDmaEnabled: Boolean,
    val skiaEncodedNoCopyEnabled: Boolean,
    val decodeOnBackgroundThread: Boolean,
    val dmaSkipFirstWhenTargetToSrcMaxAxisRatio: Float,
    val decodeSizeBucketPx: Int,
    val nativeRawFileEnabled: Boolean = true,
    val nativeImageInfoPeekEnabled: Boolean = true,
    val yuvDecodeEnabled: Boolean = true,
    val skipNativeDmaForSmallIntrinsic: Boolean = false,
    val minNativeDmaDimensionPx: Int = 64,
    val autoLayoutTargetDecodeEnabled: Boolean = false,
)

internal fun OhosImageLoadConfig.snapshot(): OhosImageDecodeConfigSnapshot =
    OhosImageDecodeConfigSnapshot(
        targetSizeDecodeEnabled = enableTargetSizeDecodeExperimental,
        nativeDmaEnabled = useNativeDmaDecodeWhenAvailable,
        skiaEncodedNoCopyEnabled = useSkiaEncodedNoCopy,
        decodeOnBackgroundThread = decodeOnBackgroundThread,
        dmaSkipFirstWhenTargetToSrcMaxAxisRatio = dmaSkipFirstWhenTargetToSrcMaxAxisRatio,
        decodeSizeBucketPx = decodeSizeBucketPx,
        nativeRawFileEnabled = useNativeRawFileImageSourceWhenAvailable,
        nativeImageInfoPeekEnabled = useNativeImageInfoPeekWhenAvailable,
        yuvDecodeEnabled = useYuvDecodeWhenAvailable,
        skipNativeDmaForSmallIntrinsic = skipNativeDmaForSmallIntrinsic,
        minNativeDmaDimensionPx = minNativeDmaDimensionPx,
        autoLayoutTargetDecodeEnabled = enableAutoLayoutTargetDecode,
    )

/** Exposed route classification for instrumented verification of native decode policy. */
enum class OhosDecodeStorageRoute {
    SKIA_RGBA,
    RGBA_DMA,
    YUV_NV21_DMA,
}

/**
 * Test-facing **Kotlin Policy** probe for encoded-byte routing (not the runtime hot path).
 *
 * Runtime NV21 gating lives in C++ `DetectSourceHasAlpha`; use
 * [probeOhosNativeDmaRuntimeForTesting] / [loadOhosImageDecodePipelineFromBytesForTesting] to
 * exercise ImageKit DMA + optional Skia import.
 * - SKIA_RGBA: do not use native decode
 * - RGBA_DMA: native decode in RGBA
 * - YUV_NV21_DMA: native decode in YUV
 */
fun resolveOhosDecodeStorageRouteForTesting(
    encodedBytes: ByteArray,
    nativeDecodeEnabled: Boolean = OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable,
    preferYuv: Boolean = OhosImageLoadConfig.useYuvDecodeWhenAvailable,
): OhosDecodeStorageRoute {
    return when (
        OhosImageDecodePolicy.resolveStorageTarget(
            bytes = encodedBytes,
            nativeDecodeEnabled = nativeDecodeEnabled,
            preferYuv = preferYuv,
        )
    ) {
        OhosPixelStorageTarget.SKIA_RGBA -> OhosDecodeStorageRoute.SKIA_RGBA
        OhosPixelStorageTarget.RGBA_DMA -> OhosDecodeStorageRoute.RGBA_DMA
        OhosPixelStorageTarget.YUV_NV21_DMA -> OhosDecodeStorageRoute.YUV_NV21_DMA
    }
}

internal fun canUseComposeResourcePainterFastPath(
    enabled: Boolean,
    path: String,
    resourceDensityDpi: Int,
    targetDensityDpi: Int,
    decodeOnlyWhenVisible: Boolean,
): Boolean =
    enabled &&
        !decodeOnlyWhenVisible &&
        path.isNotEmpty() &&
        resourceDensityDpi > 0 &&
        targetDensityDpi > 0

internal fun resolveComposeResourceIntrinsicHint(
    encodedWidth: Int,
    encodedHeight: Int,
    resourceDensityDpi: Int,
    targetDensityDpi: Int,
): Size? {
    if (
        encodedWidth <= 0 ||
            encodedHeight <= 0 ||
            resourceDensityDpi <= 0 ||
            targetDensityDpi <= 0
    ) {
        return null
    }
    val scale =
        if (resourceDensityDpi > targetDensityDpi) {
            targetDensityDpi.toFloat() / resourceDensityDpi
        } else {
            1f
        }
    val width = (encodedWidth * scale).toInt()
    val height = (encodedHeight * scale).toInt()
    return if (width > 0 && height > 0) Size(width.toFloat(), height.toFloat()) else null
}

internal data class ImageDecodeRequest(
    val sourceKey: String,
    val encodedBytes: ByteArray,
    val targetWidthPx: Int?,
    val targetHeightPx: Int?,
    val contentScale: ContentScale?,
    val preferDma: Boolean,
    val allowUpscale: Boolean = false,
)

internal enum class TargetSizeState {
    UNSPECIFIED,
    PENDING_LAYOUT,
    READY,
}

internal data class SizeBucket(val bucketWidth: Int, val bucketHeight: Int)

internal data class DecodePlan(
    val outWidth: Int,
    val outHeight: Int,
    val sampleSize: Int,
    val mode: String,
    val reason: String,
)

internal fun resolveTargetSizeState(targetWidthPx: Int?, targetHeightPx: Int?): TargetSizeState =
    if (targetWidthPx != null && targetHeightPx != null && targetWidthPx > 0 && targetHeightPx > 0) {
        TargetSizeState.READY
    } else {
        TargetSizeState.UNSPECIFIED
    }

internal fun shouldStartOhosResourceDecode(
    useAutoLayoutTarget: Boolean,
    targetReady: Boolean,
    visibilityTarget: OhosImageDecodeTarget?,
): Boolean =
    when {
        useAutoLayoutTarget && !targetReady -> false
        visibilityTarget != null &&
            !visibilityTarget.shouldStartDecode(
                targetReady = if (useAutoLayoutTarget) targetReady else true
            ) -> false
        else -> true
    }

/**
 * Auto-target size bookkeeping: [measureHint] is capped for layout; [encodedSize] is the raw
 * header peek so Canvas no-layout decode can apply [OhosImageLoadConfig.autoTargetIntrinsicCapPx]
 * independently (must not reuse the measure cap).
 */
internal data class AutoTargetSizeHints(
    val measureHint: Size?,
    val encodedSize: Pair<Int, Int>?,
)

/**
 * Measure size shared by session auto-target and [rememberOhosResourcePainterBundle].
 *
 * [stableIntrinsicHint] wins when valid. Otherwise use capped encoded header peek so unsized
 * [androidx.compose.foundation.Image] / LazyColumn items are not stuck at 0 height (layout never
 * reports a decode target; draw cannot seed either).
 */
internal fun resolveAutoTargetMeasureHint(
    stableIntrinsicHint: Size?,
    peekedEncodedSize: Pair<Int, Int>?,
    maxMeasureHintPx: Int,
): Size? {
    stableIntrinsicHint?.takeIf { it.width > 0f && it.height > 0f }?.let { return it }
    val (w, h) = peekedEncodedSize ?: return null
    val capped = capEncodedIntrinsicHint(w, h, maxMeasureHintPx)
    return capped.takeIf { it.width > 0f && it.height > 0f }
}

internal fun resolveAutoTargetSizeHints(
    stableIntrinsicHint: Size?,
    peekedEncodedSize: Pair<Int, Int>?,
    maxMeasureHintPx: Int,
): AutoTargetSizeHints {
    val encoded =
        peekedEncodedSize?.takeIf { it.first > 0 && it.second > 0 }
    return AutoTargetSizeHints(
        measureHint = resolveAutoTargetMeasureHint(
            stableIntrinsicHint = stableIntrinsicHint,
            peekedEncodedSize = peekedEncodedSize,
            maxMeasureHintPx = maxMeasureHintPx,
        ),
        encodedSize = encoded,
    )
}

/**
 * Shared auto-target size hints: sync header peek, one deferred retry if ResourceManager is late.
 * Session [rememberSessionAwareOhosImageBitmap] and painter bundle both call this.
 */
@Composable
internal fun rememberAutoTargetSizeHints(
    enabled: Boolean,
    peekKey: Any?,
    peekEncodedSize: () -> Pair<Int, Int>?,
    stableIntrinsicHint: Size? = null,
    maxMeasureHintPx: Int = OhosImageLoadConfig.autoTargetMaxMeasureHintPx,
): AutoTargetSizeHints {
    val latestPeek by rememberUpdatedState(peekEncodedSize)
    var peeked by remember(peekKey, enabled, stableIntrinsicHint) {
        mutableStateOf(
            if (enabled && stableIntrinsicHint == null) peekEncodedSize() else null,
        )
    }
    LaunchedEffect(peekKey, enabled, stableIntrinsicHint) {
        if (!enabled || stableIntrinsicHint != null || peeked != null) return@LaunchedEffect
        withFrameNanos { }
        if (peeked == null) {
            peeked = latestPeek()
        }
    }
    return remember(stableIntrinsicHint, peeked, maxMeasureHintPx) {
        resolveAutoTargetSizeHints(
            stableIntrinsicHint = stableIntrinsicHint,
            peekedEncodedSize = peeked,
            maxMeasureHintPx = maxMeasureHintPx,
        )
    }
}

/** Measure-only convenience over [rememberAutoTargetSizeHints]. */
@Composable
internal fun rememberAutoTargetMeasureHint(
    enabled: Boolean,
    peekKey: Any?,
    peekEncodedSize: () -> Pair<Int, Int>?,
    stableIntrinsicHint: Size? = null,
    maxMeasureHintPx: Int = OhosImageLoadConfig.autoTargetMaxMeasureHintPx,
): Size? =
    rememberAutoTargetSizeHints(
        enabled = enabled,
        peekKey = peekKey,
        peekEncodedSize = peekEncodedSize,
        stableIntrinsicHint = stableIntrinsicHint,
        maxMeasureHintPx = maxMeasureHintPx,
    ).measureHint

internal fun buildDecodedBitmapCacheKey(
    sourceKey: String,
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    contentScale: ContentScale?,
    bucketStepPx: Int = OhosImageLoadConfig.decodeSizeBucketPx,
    decodeConfig: OhosImageDecodeConfigSnapshot? = null,
): String {
    // Scheduling does not affect the cached pixels. Decoder/storage choices do.
    val source = if (decodeConfig == null) sourceKey else
        "$sourceKey@target=${decodeConfig.targetSizeDecodeEnabled}" +
            "@dma=${decodeConfig.nativeDmaEnabled}@noCopy=${decodeConfig.skiaEncodedNoCopyEnabled}" +
            "@ratio=${decodeConfig.dmaSkipFirstWhenTargetToSrcMaxAxisRatio}" +
            "@raw=${decodeConfig.nativeRawFileEnabled}@yuv=${decodeConfig.yuvDecodeEnabled}" +
            "@small=${decodeConfig.skipNativeDmaForSmallIntrinsic}:${decodeConfig.minNativeDmaDimensionPx}"
    if (resolveTargetSizeState(targetWidthPx, targetHeightPx) != TargetSizeState.READY) {
        return source
    }
    val safeStep = if (bucketStepPx > 0) bucketStepPx else 16
    // Crop / FillBounds decode to the exact requested output; bucketing their cache key would
    // return a wrongly-sized bitmap for a nearby request. Other scales tolerate the bucket.
    val forceExactTargetOutput =
        contentScale == ContentScale.Crop || contentScale == ContentScale.FillBounds
    val keyWidth = if (forceExactTargetOutput) {
        targetWidthPx!!
    } else {
        ceilToBucket(targetWidthPx!!, safeStep)
    }
    val keyHeight = if (forceExactTargetOutput) {
        targetHeightPx!!
    } else {
        ceilToBucket(targetHeightPx!!, safeStep)
    }
    return "$source@w${keyWidth}h${keyHeight}@cs${contentScaleCacheKey(contentScale)}"
}

/**
 * Session-aware L2 cache key: includes generation and controller / context owner so hide / dispose
 * cannot return GPU-bound no-copy bitmaps from a prior EGL session (§21.5, §23).
 *
 * [cacheOwnerKey] is a bare [controllerId], or `@ctx{identityHash}@` from
 * [resolveOhosImageDecodeSessionKey].
 */
internal fun buildSessionAwareDecodedBitmapCacheKey(
    sourceKey: String,
    cacheOwnerKey: String?,
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    contentScale: ContentScale?,
    targetSizeDecodeEnabled: Boolean? = null,
    directContextGeneration: Int = 0,
    bucketStepPx: Int = OhosImageLoadConfig.decodeSizeBucketPx,
    decodeConfig: OhosImageDecodeConfigSnapshot? = null,
): String {
    val base = buildDecodedBitmapCacheKey(
        sourceKey = sourceKey,
        targetWidthPx = targetWidthPx,
        targetHeightPx = targetHeightPx,
        contentScale = contentScale,
        bucketStepPx = bucketStepPx,
        decodeConfig = decodeConfig,
    )
    val targetDecodePart = targetSizeDecodeEnabled?.let { "@targetDecode$it" }.orEmpty()
    val ctrlPart = when {
        cacheOwnerKey == null -> ""
        cacheOwnerKey.startsWith("@ctx") -> cacheOwnerKey.removeSuffix("@")
        else -> "@ctrl$cacheOwnerKey"
    }
    return "$base$targetDecodePart$ctrlPart@gen$directContextGeneration"
}

private fun buildTargetSizeDmaCacheKey(
    sourceKey: String,
    decodeSession: OhosImageDecodeSessionKey,
    targetWidthPx: Int,
    targetHeightPx: Int,
    contentScale: ContentScale?,
): String? {
    if (!canBuildTargetSizeDmaKey(sourceKey)) return null
    return buildSessionAwareDecodedBitmapCacheKey(
        sourceKey = "target-size-dma:$sourceKey",
        cacheOwnerKey = decodeSession.cacheOwnerKey,
        targetWidthPx = targetWidthPx,
        targetHeightPx = targetHeightPx,
        contentScale = contentScale,
        directContextGeneration = decodeSession.generation,
        bucketStepPx = 1,
    )
}

private fun canBuildTargetSizeDmaKey(sourceKey: String): Boolean =
    sourceKey.isNotBlank() && sourceKey != "unknown"

internal fun parseGenerationFromDecodedBitmapCacheKey(key: String): Int? {
    val marker = "@gen"
    val idx = key.lastIndexOf(marker)
    if (idx < 0) return null
    return key.substring(idx + marker.length).toIntOrNull()
}

internal enum class OhosImageCacheSessionPolicy {
    RequireActiveGraphicsSession,
    SessionIndependent,
    InferFromBitmap,
}

internal fun requiresActiveGraphicsSessionForCache(
    policy: OhosImageCacheSessionPolicy,
    isSessionBoundBitmap: Boolean,
): Boolean = when (policy) {
    OhosImageCacheSessionPolicy.RequireActiveGraphicsSession -> true
    OhosImageCacheSessionPolicy.SessionIndependent -> false
    OhosImageCacheSessionPolicy.InferFromBitmap -> isSessionBoundBitmap
}

private fun maybeGetCachedNoCopyImageBitmap(
    cacheKey: String?,
    decodeSession: OhosImageDecodeSessionKey,
    directContext: DirectContext?,
    sessionBinding: GpuImageBitmapSessionBinding? = null,
    reloadContext: OhosImageReloadContext? = null,
    sessionPolicy: OhosImageCacheSessionPolicy =
        OhosImageCacheSessionPolicy.RequireActiveGraphicsSession,
): ImageBitmap? {
    if (cacheKey == null || !OhosImageCache.isEnabled) return null
    if (sessionPolicy == OhosImageCacheSessionPolicy.RequireActiveGraphicsSession &&
        !isOhosImageDecodeSessionCacheable(decodeSession, directContext)
    ) return null
    val cached = OhosImageCache.getValidated(cacheKey, decodeSession) ?: return null
    // Gate on the cached bitmap's lifetime, not on the caller's renderer: a session-bound bitmap
    // is unsafe outside an active graphics session, a CPU bitmap is safe anywhere.
    if (requiresActiveGraphicsSessionForCache(
            policy = sessionPolicy,
            isSessionBoundBitmap = cached is OhosSessionBoundImageBitmap,
        ) && !isOhosImageDecodeSessionCacheable(decodeSession, directContext)
    ) return null
    if (reloadContext != null &&
        cached !is OhosSessionBoundImageBitmap &&
        isOhosImageDecodeSessionCacheable(decodeSession, directContext)
    ) {
        return wrapSessionBoundIfNeeded(cached, sessionBinding, reloadContext)
    }
    return cached
}

/**
 * Only no-copy image-backed or session-managed results enter L2; CPU [Bitmap] decodes are excluded.
 */
private fun maybePutNoCopyImageBitmapInCache(
    cacheKey: String?,
    bitmap: ImageBitmap,
    decodeSession: OhosImageDecodeSessionKey? = null,
    directContext: DirectContext? = null,
    sessionPolicy: OhosImageCacheSessionPolicy =
        OhosImageCacheSessionPolicy.RequireActiveGraphicsSession,
    expectedCacheEpoch: Long? = null,
) {
    if (cacheKey == null || !OhosImageCache.isEnabled) return
    if (bitmap !is OhosSessionBoundImageBitmap && bitmap.asSkiaImageOrNull() == null) {
        return
    }
    if (requiresActiveGraphicsSessionForCache(
            policy = sessionPolicy,
            isSessionBoundBitmap = bitmap is OhosSessionBoundImageBitmap,
        ) && decodeSession != null &&
        !isOhosImageDecodeSessionCacheable(decodeSession, directContext)
    ) {
        return
    }
    if (expectedCacheEpoch == null) {
        OhosImageCache.put(cacheKey, bitmap)
    } else {
        OhosImageCache.putIfCurrentEpoch(cacheKey, bitmap, expectedCacheEpoch)
    }
}

private fun cacheAndReturn(
    cacheKey: String?,
    bitmap: ImageBitmap,
    decodeSession: OhosImageDecodeSessionKey? = null,
    directContext: DirectContext? = null,
    sessionPolicy: OhosImageCacheSessionPolicy =
        OhosImageCacheSessionPolicy.RequireActiveGraphicsSession,
): ImageBitmap {
    maybePutNoCopyImageBitmapInCache(cacheKey, bitmap, decodeSession, directContext, sessionPolicy)
    return bitmap
}

private fun gpuSessionBindingForDecodeSession(
    decodeSession: OhosImageDecodeSessionKey
): GpuImageBitmapSessionBinding? {
    val ownerKey = decodeSession.cacheOwnerKey ?: return null
    if (ownerKey.startsWith("@ctx")) return null
    return GpuImageBitmapSessionBinding(
        controllerId = ownerKey,
        generation = decodeSession.generation,
    )
}

/**
 * When the EGL session is not cacheable, prefer a CPU [Bitmap] copy so the result is safe to hold
 * across generation / DirectContext changes; otherwise wrap as no-copy for L2 GPU reuse.
 */
private fun wrapSkiaImageForDecodeSession(
    image: Image,
    decodeSession: OhosImageDecodeSessionKey,
    directContext: DirectContext?,
): ImageBitmap =
    if (isOhosImageDecodeSessionCacheable(decodeSession, directContext)) {
        image.toComposeImageBitmapNoCopy(gpuSessionBindingForDecodeSession(decodeSession))
    } else {
        image.toComposeImageBitmap()
    }

private fun shouldSkipNativeDmaForSmallIntrinsic(
    bytes: ByteArray,
    rawFilePath: String?,
    controllerId: String?,
    useRawFile: Boolean,
    sourceKey: String,
    scaleKey: String,
    targetReady: Boolean,
    decodeConfig: OhosImageDecodeConfigSnapshot? = null,
): Boolean {
    if (!(decodeConfig?.skipNativeDmaForSmallIntrinsic ?: OhosImageLoadConfig.skipNativeDmaForSmallIntrinsic)) return false
    val minPx = (decodeConfig?.minNativeDmaDimensionPx ?: OhosImageLoadConfig.minNativeDmaDimensionPx)
    if (minPx <= 0) return false
    val dims = when {
        useRawFile && !rawFilePath.isNullOrEmpty() && !controllerId.isNullOrEmpty() ->
            peekEncodedDimensionsFromRawFile(rawFilePath, controllerId)
        else -> peekEncodedDimensions(bytes, decodeConfig = decodeConfig)
    } ?: return false
    val w = dims.first
    val h = dims.second
    if (w > 0 && h > 0 && w < minPx && h < minPx) {
        if (targetReady) {
            kLog.d(
                "ImageDecode:",
                "dma_skip source=$sourceKey reason=intrinsic_below_min minPx=$minPx intrinsic=${w}x$h scale=$scaleKey",
            )
        }
        return true
    }
    return false
}

private fun logDmaDecodeSuccess(
    sourceKey: String,
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    dmaRequest: OhosNativeDmaDecodeRequest,
    scaleKey: String,
) {
    kLog.d(
        "ImageDecode:",
        "path=dma source=$sourceKey target=${targetWidthPx ?: -1}x${targetHeightPx ?: -1} " +
            "nativeDesired=${dmaRequest.desiredWidthPx}x${dmaRequest.desiredHeightPx} " +
            "crop=${dmaRequest.cropX},${dmaRequest.cropY} " +
            "${dmaRequest.cropWidth}x${dmaRequest.cropHeight} scale=$scaleKey",
    )
}

private fun ceilToBucket(value: Int, step: Int): Int {
    if (value <= 0) return 0
    return ((value + step - 1) / step) * step
}

internal fun buildDecodePlan(
    srcWidth: Int,
    srcHeight: Int,
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    contentScale: ContentScale? = null,
    allowUpscale: Boolean = false,
    decodeConfig: OhosImageDecodeConfigSnapshot? = null,
): DecodePlan {
    if (srcWidth <= 0 || srcHeight <= 0) {
        return DecodePlan(srcWidth, srcHeight, 1, "full_decode_fallback", "invalid_source_size")
    }
    if (targetWidthPx == null || targetHeightPx == null || targetWidthPx <= 0 || targetHeightPx <= 0) {
        return DecodePlan(srcWidth, srcHeight, 1, "full_decode_fallback", "target_unspecified")
    }

    val requested = resolveRequestedDecodeSize(
        srcWidth = srcWidth,
        srcHeight = srcHeight,
        targetWidthPx = targetWidthPx,
        targetHeightPx = targetHeightPx,
        contentScale = contentScale,
    )
    val requestedWidth = if (allowUpscale) requested.first else minOf(requested.first, srcWidth)
    val requestedHeight = if (allowUpscale) requested.second else minOf(requested.second, srcHeight)
    var sampleSize = 1
    while ((srcWidth / (sampleSize * 2)) >= requestedWidth && (srcHeight / (sampleSize * 2)) >= requestedHeight) {
        sampleSize *= 2
    }
    val sampledWidth = maxOf(1, srcWidth / sampleSize)
    val sampledHeight = maxOf(1, srcHeight / sampleSize)
    val forceExactTargetOutput = contentScale == ContentScale.Crop || contentScale == ContentScale.FillBounds
    val bucketStep = if ((decodeConfig?.decodeSizeBucketPx ?: OhosImageLoadConfig.decodeSizeBucketPx) > 0) {
        (decodeConfig?.decodeSizeBucketPx ?: OhosImageLoadConfig.decodeSizeBucketPx)
    } else {
        16
    }
    val bucketW = ceilToBucket(targetWidthPx, bucketStep)
    val bucketH = ceilToBucket(targetHeightPx, bucketStep)
    val outWidth = if (forceExactTargetOutput) {
        targetWidthPx
    } else {
        minOf(sampledWidth, bucketW).coerceAtMost(srcWidth)
    }
    val outHeight = if (forceExactTargetOutput) {
        targetHeightPx
    } else {
        minOf(sampledHeight, bucketH).coerceAtMost(srcHeight)
    }
    if (outWidth >= srcWidth && outHeight >= srcHeight) {
        return DecodePlan(srcWidth, srcHeight, 1, "full_decode_fallback", "no_downscale_needed")
    }
    return DecodePlan(outWidth, outHeight, sampleSize, "target_decode", "ok")
}

internal fun resolveRequestedDecodeSize(
    srcWidth: Int,
    srcHeight: Int,
    targetWidthPx: Int,
    targetHeightPx: Int,
    contentScale: ContentScale?,
): Pair<Int, Int> {
    if (contentScale == null) return targetWidthPx to targetHeightPx
    return try {
        val srcSize = Size(srcWidth.toFloat(), srcHeight.toFloat())
        val dstSize = Size(targetWidthPx.toFloat(), targetHeightPx.toFloat())
        val factor = contentScale.computeScaleFactor(srcSize, dstSize)
        val reqW = maxOf(1, kotlin.math.ceil(srcWidth * factor.scaleX).toInt())
        val reqH = maxOf(1, kotlin.math.ceil(srcHeight * factor.scaleY).toInt())
        reqW to reqH
    } catch (_: Throwable) {
        targetWidthPx to targetHeightPx
    }
}

internal fun resolveTargetSizeDecodeEnabled(
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    override: Boolean?,
): Boolean {
    val targetReady = resolveTargetSizeState(targetWidthPx, targetHeightPx) == TargetSizeState.READY
    return targetReady && (override ?: OhosImageLoadConfig.enableTargetSizeDecodeExperimental)
}

private fun canUseTargetSizeDmaDecode(
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    enableTargetSizeDecodeOverride: Boolean?,
    decodeConfig: OhosImageDecodeConfigSnapshot? = null,
): Boolean =
    // Common resource code depends on installed capabilities, never on renderer identity.
    (decodeConfig?.nativeDmaEnabled ?: OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable) &&
        isOhosTargetSizeDmaDecodeInstalled() &&
        resolveTargetSizeDecodeEnabled(
            targetWidthPx,
            targetHeightPx,
            enableTargetSizeDecodeOverride ?: decodeConfig?.targetSizeDecodeEnabled,
        )

private fun canUseResourceImageDecode(decodeConfig: OhosImageDecodeConfigSnapshot? = null): Boolean =
    // Fusion / Skia source sets own hook registration and fallback behavior; the common path only
    // checks whether the native resource decode capability is enabled and installed.
    (decodeConfig?.nativeDmaEnabled ?: OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable) &&
        isOhosResourceImageDecodeInstalled()

private class OhosDecodeFlight<T> {
    val result = CompletableDeferred<T>()
    var users = 0
}

private class OhosDecodeFlightRetryException : Exception()

internal class OhosDecodeFlightRegistry<K : Any, T> {
    private val guard = platformLockObject()
    private val flights = mutableMapOf<K, OhosDecodeFlight<T>>()

    /**
     * Shares one result only among callers that overlap in time; this is not a persistent cache.
     */
    suspend fun decodeOnce(key: K?, block: suspend () -> T): T {
        if (key == null) return block()
        while (true) {
            var isProducer = false
            val entry = synchronized(guard) {
                flights[key]?.also { it.users++ }
                    ?: OhosDecodeFlight<T>().also {
                        it.users = 1
                        flights[key] = it
                        isProducer = true
                    }
            }
            try {
                if (isProducer) {
                    // Producer fast path: compute result directly, complete the Deferred so
                    // any follower that arrived during block() can resume, then return
                    // the value without a self-await. Followers independently await the
                    // already-completed Deferred.
                    try {
                        val value = block()
                        entry.result.complete(value)
                        return value
                    } catch (error: CancellationException) {
                        synchronized(guard) {
                            if (flights[key] === entry) flights.remove(key)
                        }
                        entry.result.completeExceptionally(OhosDecodeFlightRetryException())
                        throw error
                    } catch (error: Throwable) {
                        // Must catch Throwable (including Error/OOM) so that followers do not
                        // hang on an uncompleted Deferred. The error is re-thrown to the
                        // producer's caller; followers receive it via await().
                        entry.result.completeExceptionally(error)
                        throw error
                    }
                }
                // Follower: wait for the producer's result.
                return entry.result.await()
            } catch (_: OhosDecodeFlightRetryException) {
                // The cancelled producer's callers elect a new producer.
            } finally {
                synchronized(guard) {
                    entry.users--
                    if (entry.users == 0 && flights[key] === entry) {
                        flights.remove(key)
                    }
                }
            }
        }
    }
}

private val NativeDmaDecodeFlightRegistry =
    OhosDecodeFlightRegistry<String, ImageBitmap?>()

/**
 * Overlap-only decode identity for [rememberOhosResourcePainterBundle]. Two callers share one
 * in-flight decode only when every output-affecting input matches; the renderer backend is never
 * part of the key (a process compiles exactly one backend).
 */
internal data class OhosPainterDecodeFlightKey(
    val sourceKey: String,
    val sourceKind: String,
    val cacheOwnerKey: String?,
    val directContextGeneration: Int,
    val hasDirectContext: Boolean,
    val targetWidthPx: Int?,
    val targetHeightPx: Int?,
    val contentScaleKey: String,
    val targetSizeDecodeEnabled: Boolean,
    val nativeDmaEnabled: Boolean,
    val skiaEncodedNoCopyEnabled: Boolean,
    val nativeRawFileEnabled: Boolean,
    val skipNativeDmaForSmallIntrinsic: Boolean,
    val minNativeDmaDimensionPx: Int,
    val dmaSkipFirstWhenTargetToSrcMaxAxisRatio: Float,
    val decodeSizeBucketPx: Int,
    val cacheEpoch: Long? = null,
    val decodeConfig: OhosImageDecodeConfigSnapshot? = null,
)

private val OhosPainterDecodeFlightRegistry =
    OhosDecodeFlightRegistry<OhosPainterDecodeFlightKey, ImageBitmap?>()

private class ResourceImageDecodeLock {
    val mutex = Mutex()
    var users = 0
}

private object ResourceImageDecodeLockRegistry {
    private val guard = platformLockObject()
    private val locks = mutableMapOf<String, ResourceImageDecodeLock>()

    suspend fun <T> withLock(key: String?, block: () -> T): T {
        if (key == null) return block()
        val entry = synchronized(guard) {
            locks.getOrPut(key) { ResourceImageDecodeLock() }.also { it.users++ }
        }
        return try {
            entry.mutex.withLock { block() }
        } finally {
            synchronized(guard) {
                entry.users--
                if (entry.users == 0 && locks[key] === entry) {
                    locks.remove(key)
                }
            }
        }
    }
}

private fun buildExternalNativeDmaFlightKey(
    sourceKind: String,
    sourceKey: String,
    decodeContext: OhosImageDecodeContext?,
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    contentScale: ContentScale?,
    enableTargetSizeDecodeOverride: Boolean?,
): String? {
    if (!canBuildTargetSizeDmaKey(sourceKey)) return null
    val targetSizeDecodeEnabled = resolveTargetSizeDecodeEnabled(
        targetWidthPx,
        targetHeightPx,
        enableTargetSizeDecodeOverride,
    )
    return "external-native-dma:$sourceKind:$sourceKey" +
        "@w${targetWidthPx ?: 0}h${targetHeightPx ?: 0}" +
        "@cs${contentScaleCacheKey(contentScale)}" +
        "@targetDecode$targetSizeDecodeEnabled" +
        "@ctx${decodeContext?.memoryCacheKey ?: "none"}"
}

private fun buildExternalFileSourceIdentity(sourceKey: String, filePath: String): String =
    "${sourceKey.length}:$sourceKey$filePath"

private fun resolveExternalNativeDmaTargetSize(
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    enableTargetSizeDecodeOverride: Boolean?,
): Pair<Int?, Int?> {
    if (
        !resolveTargetSizeDecodeEnabled(
            targetWidthPx,
            targetHeightPx,
            enableTargetSizeDecodeOverride,
        )
    ) {
        return null to null
    }
    return bucketDecodeTargetSize(targetWidthPx!!, targetHeightPx!!)
}

private const val RAW_FILE_RESOURCE_DECODE_PARALLELISM = 6
private const val MEDIA_RESOURCE_DECODE_PARALLELISM = 4

private enum class PackagedResourceSource {
    RawFile,
    MediaResource,
}

private object PackagedResourceDecodeLimiter {
    private val rawFileSemaphore = Semaphore(RAW_FILE_RESOURCE_DECODE_PARALLELISM)
    private val mediaResourceSemaphore = Semaphore(MEDIA_RESOURCE_DECODE_PARALLELISM)

    suspend fun <T> withPermitIfNeeded(source: PackagedResourceSource?, block: suspend () -> T): T {
        val semaphore =
            when (source) {
                PackagedResourceSource.RawFile -> rawFileSemaphore
                PackagedResourceSource.MediaResource -> mediaResourceSemaphore
                null -> return block()
            }
        var acquired = false
        return try {
            semaphore.acquire()
            acquired = true
            block()
        } finally {
            // Release only when the permit was acquired; a cancelled acquire must not release a
            // permit it never held.
            if (acquired) semaphore.release()
        }
    }
}

private fun decodeTargetSizeDmaImage(
    bytes: ByteArray,
    request: OhosNativeDmaDecodeRequest,
    sourceKey: String,
): ImageBitmap? {
    val bitmap =
        try {
            decodeImageBitmapWithTargetSizeDma(bytes, request)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // Catch only Exception, not Error/OOM/LinkageError — CancellationException is rethrown
            // above.
            kLog.e("Target-size DMA decode failed for $sourceKey: ${error.message}")
            null
        }
    return bitmap?.also {
        kLog.d(
            "ImageDecode:",
            "path=target_size_dma source=$sourceKey decoded=${request.desiredWidthPx}x${request.desiredHeightPx} " +
                "crop=${request.cropX},${request.cropY} ${request.cropWidth}x${request.cropHeight}",
        )
    }
}

private fun decodePackagedResourceImage(
    source: OhosResourceImageSource,
    request: OhosResourceImageDecodeRequest,
    sourceKey: String,
): ImageBitmap? {
    val bitmap =
        try {
            decodeResourceImage(source, request)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // Catch only Exception, not Error/OOM/LinkageError — CancellationException is rethrown
            // above.
            kLog.e("Resource image decode failed for $sourceKey: ${error.message}")
            null
        }
    return bitmap?.also {
        kLog.d(
            "ImageDecode:",
            "path=resource_handle source=$sourceKey decoded=${it.width}x${it.height}",
        )
    }
}

private fun resolveTargetSizeContentScaleMode(
    contentScale: ContentScale?
): OhosTargetSizeContentScaleMode? =
    when (contentScale) {
        null -> OhosTargetSizeContentScaleMode.Default
        ContentScale.Crop -> OhosTargetSizeContentScaleMode.Crop
        ContentScale.Fit -> OhosTargetSizeContentScaleMode.Fit
        ContentScale.Inside -> OhosTargetSizeContentScaleMode.Inside
        ContentScale.FillBounds -> OhosTargetSizeContentScaleMode.FillBounds
        ContentScale.FillWidth -> OhosTargetSizeContentScaleMode.FillWidth
        ContentScale.FillHeight -> OhosTargetSizeContentScaleMode.FillHeight
        ContentScale.None -> OhosTargetSizeContentScaleMode.None
        else -> null
    }

private fun contentScaleCacheKey(contentScale: ContentScale?): String = when (contentScale) {
    null -> "default"
    ContentScale.Crop -> "crop"
    ContentScale.Fit -> "fit"
    ContentScale.Inside -> "inside"
    ContentScale.FillBounds -> "fill_bounds"
    ContentScale.FillWidth -> "fill_width"
    ContentScale.FillHeight -> "fill_height"
    ContentScale.None -> "none"
    else -> contentScale.toString()
}

private class LruCache<K : Any, V : Any>(
    maxSizeBytes: Long,
    private val sizeOf: (V) -> Long,
    private val onEvicted: (V) -> Unit = {},
) {
    private val map = LinkedHashMap<K, V>()
    private var currentSize: Long = 0
    private var maxSizeBytes: Long = maxSizeBytes
    private val lock = platformLockObject()

    fun get(key: K): V? =
        synchronized(lock) {
            val value = map.remove(key)
            if (value != null) {
                map[key] = value // Move to end (MRU)
            }
            return value
        }

    fun update(key: K, update: (V) -> Unit) = synchronized(lock) {
        map[key]?.let(update)
    }

    /** Evicts entries matching [predicate]. Used by recent-window cache trimming. */
    fun removeMatching(predicate: (K, V) -> Boolean): Int =
        synchronized(lock) {
            val evicted = mutableListOf<V>()
            val iterator = map.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (predicate(entry.key, entry.value)) {
                    val value = entry.value
                    currentSize -= sizeOf(value)
                    iterator.remove()
                    evicted.add(value)
                }
            }
            evicted.forEach(onEvicted)
            evicted.size
        }

    fun remove(key: K): V? = synchronized(lock) {
        val previous = map.remove(key) ?: return@synchronized null
        currentSize -= sizeOf(previous)
        onEvicted(previous)
        previous
    }

    /**
     * @param onStored invoked while the cache lock is held, after [value] is inserted (and after
     *   any same-key [onEvicted]), so callers can pin before a concurrent [get] observes the entry.
     * @return false when [value] alone exceeds the budget (not stored, no `onEvicted`/`onStored`).
     */
    fun put(key: K, value: V, onStored: ((V) -> Unit)? = null): Boolean = synchronized(lock) {
        val size = sizeOf(value)
        if (size > maxSizeBytes) return@synchronized false

            val previous = map.remove(key)
            if (previous != null) {
                currentSize -= sizeOf(previous)
                onEvicted(previous)
            }

            map[key] = value
            currentSize += size
            onStored?.invoke(value)

            evictLruDownToMaxLocked()
            true
        }

    fun clear() =
        synchronized(lock) {
            val values = map.values.toList()
            map.clear()
            currentSize = 0
            values.forEach(onEvicted)
        }

    fun removeKeysMatching(predicate: (K) -> Boolean) =
        synchronized(lock) {
            val evicted = mutableListOf<V>()
            val iterator = map.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (predicate(entry.key)) {
                    val value = entry.value
                    currentSize -= sizeOf(value)
                    iterator.remove()
                    evicted.add(value)
                }
            }
            evicted.forEach(onEvicted)
        }

    /** Entry count, for memory-reclaim diagnostics only. */
    fun entryCount(): Int = synchronized(lock) { map.size }

    /** Currently retained bytes, for memory-reclaim diagnostics only. */
    fun sizeBytes(): Long = synchronized(lock) { currentSize }

    /**
     * Shrinks the byte budget and evicts LRU entries down to it.
     *
     * Used by the low-memory L2 shrink: unlike rebuilding the cache, this keeps every surviving
     * entry (and its key) intact, so visible content does not have to reload.
     */
    fun trimToMaxSize(newMaxSizeBytes: Long) = synchronized(lock) {
        maxSizeBytes = newMaxSizeBytes.coerceAtLeast(0L)
        evictLruDownToMaxLocked()
    }

    /** Caller must hold [lock]. */
    private fun evictLruDownToMaxLocked() {
        while (currentSize > maxSizeBytes && map.isNotEmpty()) {
            val iterator = map.entries.iterator()
            if (iterator.hasNext()) {
                val entry = iterator.next()
                val value = entry.value
                currentSize -= sizeOf(value)
                iterator.remove()
                onEvicted(value)
            }
        }
    }
}

internal data class OhosImageCacheSnapshot(
    val maxSizeBytes: Long,
    val epoch: Long,
    val configurationGeneration: Long = 0L,
) {
    val isEnabled: Boolean
        get() = maxSizeBytes > 0L
}

internal sealed interface OhosImageCachePutResult {
    data object Stored : OhosImageCachePutResult

    data object Disabled : OhosImageCachePutResult

    data object RejectedTooLarge : OhosImageCachePutResult

    data object RejectedStaleEpoch : OhosImageCachePutResult
    data object RejectedPinFailure : OhosImageCachePutResult
}

object OhosImageCache {
    /** Default off. Set via [setMaxSize] to enable, e.g. 32 MiB for list-heavy pages. */
    private const val DEFAULT_MAX_SIZE = 0L

    /**
     * Compile-time debug switch for cache hit/miss/eviction logging. Kept as `const val` so the
     * compiler can eliminate the guarded blocks when disabled.
     */
    private const val CACHE_DEBUG_LOGGING = false

    /**
     * When true and [OhosImageLoadConfig.evictL2OnPainterDispose] is false, a disposed painter does
     * NOT immediately evict its L2 entry; the entry is marked as recently-disposed and is evicted
     * after [recentWindowMs] by the scroll-settle trim. Set false to fall back to pure LRU behavior
     * with no recent-window trimming. Ignored when evictL2OnPainterDispose is true.
     */
    @Volatile
    var recentWindowEvictionEnabled: Boolean = true

    /** How long a disposed L2 entry may stay cached when [recentWindowEvictionEnabled] is true. */
    @Volatile
    var recentWindowMs: Long = 8_000L

    private var baselineMaxSizeBytes: Long = DEFAULT_MAX_SIZE
    private var maxSizeBytes: Long = DEFAULT_MAX_SIZE

    private data class CacheEntry(
        val bitmap: ImageBitmap,
        @Volatile var lastDisposedAtNanos: Long = 0L,
        val purgeableEntry: OhosPurgeableImageCache.Entry? = null,
    )

    private var cache = createCache(DEFAULT_MAX_SIZE)
    private var epoch = 0L
    private val configurationGeneration = mutableStateOf(0L)
    private val lock = platformLockObject()

    /**
     * Aligned with Android ImageVectorCache: reclaim L2 on low memory without always nuking sibling
     * instances.
     */
    private val lowMemoryCallback = OnLowMemoryCallback { level, foreground ->
        if (!OhosImageMemoryPolicy.shouldHonorCurrentReclaimDispatch()) return@OnLowMemoryCallback
        kLog.i(
            "LowMemory: OhosImageCache reclaim level=${level.name} foreground=$foreground enabled=$isEnabled"
        )
        if (!isEnabled) return@OnLowMemoryCallback
        when (level) {
            LowMemoryLevel.Critical -> clear()
            LowMemoryLevel.Low, LowMemoryLevel.Moderate -> {
                OhosSkiaDirectContextRegistry.clearImageCacheForInactiveSessions()
                if (!foreground) {
                    clearForOrphanContextEntries()
                    OhosSkiaDirectContextRegistry.registeredControllerIds().forEach { id ->
                        val c = BasicArkUIViewController.getController(id)
                        if (c == null || !c.isActive()) OhosImageCache.clearForController(id)
                    }
                }
            }
        }
    }

    init {
        LowMemoryMonitor.addCallback(lowMemoryCallback)
    }

    private fun createCache(size: Long) =
        LruCache<String, CacheEntry>(
            maxSizeBytes = size,
            sizeOf = { entry -> entry.bitmap.width.toLong() * entry.bitmap.height.toLong() * 4L },
            onEvicted = { entry ->
                entry.purgeableEntry?.let { OhosPurgeableImageCache.releaseCache(it) }
                // Same pin key as composition/painter (Skia delegate), not the SessionBound
                // wrapper.
                OhosNoCopyImageBitmapPins.unpinDisplayBitmap(entry.bitmap)
                if (!OhosNoCopyImageBitmapPins.isPinned(entry.bitmap)) {
                    entry.bitmap.releaseSkiaBackingIfHeld()
                }
            },
        )

    /** Whether the cache is enabled. */
    val isEnabled: Boolean
        get() = synchronized(lock) { maxSizeBytes > 0L }

    internal fun snapshot(): OhosImageCacheSnapshot =
        synchronized(lock) {
            OhosImageCacheSnapshot(maxSizeBytes, epoch, configurationGeneration.value)
        }

    /**
     * Only explicit cache configuration changes invalidate composition; trimming is not a reload.
     */
    @Composable
    internal fun snapshotForComposition(): OhosImageCacheSnapshot {
        configurationGeneration.value
        return snapshot()
    }

    /** Configure the maximum size of the image cache in bytes. Set to 0 to disable caching. */
    fun setMaxSize(sizeBytes: Long) {
        synchronized(lock) {
            androidx.compose.ui.graphics.kLog.d("OhosImageCache: Setting max size to ${sizeBytes / 1024 / 1024} MB")
            val safeSizeBytes = sizeBytes.coerceAtLeast(0L)
            epoch++
            baselineMaxSizeBytes = safeSizeBytes
            maxSizeBytes = safeSizeBytes
            cache.clear()
            cache = createCache(safeSizeBytes)
            configurationGeneration.value++
        }
    }

    /**
     * Low-memory L2 shrink: drop the effective budget to `baseline * [retainRatio]` and evict LRU
     * entries down to it.
     *
     * Deliberately does **not** bump `epoch` / `configurationGeneration`: trimming is not a reload,
     * and bumping the generation while a screen stays composed makes visible bitmaps flash. Caller
     * must already have passed the reclaim gates ([OhosImageMemoryPolicy.handleForegroundLowMemory]
     * does).
     */
    fun shrinkMaxSizeByRatio(retainRatio: Float) {
        synchronized(lock) {
            // Read the field directly instead of `isEnabled` to avoid nesting this same lock.
            if (maxSizeBytes <= 0L) return@synchronized
            val ratio = retainRatio.coerceIn(0f, 1f)
            if (ratio >= 1f) return@synchronized
            val newMax = (baselineMaxSizeBytes * ratio).toLong().coerceAtLeast(0L)
            maxSizeBytes = newMax
            if (newMax <= 0L) {
                cache.clear()
            } else {
                cache.trimToMaxSize(newMax)
            }
            kLog.i(
                "LowMemory: OhosImageCache shrink retainRatio=$ratio baseline=$baselineMaxSizeBytes newMax=$newMax"
            )
        }
    }

    /** Compact L2 summary for reclaim logging / GPU-pressure A/B. */
    fun diagnosticSummary(): String = synchronized(lock) {
        "l2Entries=${cache.entryCount()} l2Bytes=${cache.sizeBytes()} l2Max=$maxSizeBytes"
    }

    fun get(key: String): ImageBitmap? = synchronized(lock) {
        val entry = cache.get(key)
        if (entry != null) {
            if (!OhosPurgeableImageCache.borrowUnmanaged(entry.bitmap)) {
                return null
            }
            if (recentWindowEvictionEnabled && entry.lastDisposedAtNanos != 0L) {
                entry.lastDisposedAtNanos = 0L
            }
            if (CACHE_DEBUG_LOGGING) {
                androidx.compose.ui.graphics.kLog.d("OhosImageCache: Hit for key: $key")
            }
            return entry.bitmap
        }
        return null
    }

    /**
     * L2 hit with an extra generation check against [decodeSession] to reject stale no-copy entries
     * under multi-instance / DirectContext dispose races.
     */
    internal fun getValidated(key: String, decodeSession: OhosImageDecodeSessionKey): ImageBitmap? {
        val keyGeneration = parseGenerationFromDecodedBitmapCacheKey(key)
        if (keyGeneration != null && keyGeneration != decodeSession.generation) {
            evict(key)
            return null
        }
        val cached = get(key) ?: return null
        val skiaImage = cached.asSkiaImageOrNull()
        if (skiaImage != null && skiaImage.isClosed) {
            evict(key)
            return null
        }
        return cached
    }

    /** Removes a single L2 entry (e.g. stale generation key). */
    fun evict(key: String) {
        synchronized(lock) {
            if (cache.remove(key) != null) {
                if (CACHE_DEBUG_LOGGING) {
                    kLog.d("OhosImageCache: Evicted key: $key")
                }
            }
        }
    }

    /**
     * Marks an L2 entry as recently disposed instead of evicting it immediately. Only meaningful
     * when [recentWindowEvictionEnabled] is true; otherwise this is a no-op.
     */
    fun markDisposed(key: String, disposedAtNanos: Long = currentNanoTime()) {
        if (!recentWindowEvictionEnabled) return
        synchronized(lock) {
            cache.update(key) { entry -> entry.lastDisposedAtNanos = disposedAtNanos }
        }
        if (CACHE_DEBUG_LOGGING) {
            kLog.d("OhosImageCache: mark_disposed key=$key")
        }
    }

    /** Evicts recently-disposed entries whose recent window has expired. */
    fun evictStaleRecent(nowNanos: Long = currentNanoTime()) {
        if (!recentWindowEvictionEnabled) return
        val windowNanos = recentWindowMs * 1_000_000L
        synchronized(lock) {
            cache.removeMatching { _, entry ->
                entry.lastDisposedAtNanos != 0L &&
                    nowNanos - entry.lastDisposedAtNanos >= windowNanos
            }
        }
        if (CACHE_DEBUG_LOGGING) {
            kLog.d("OhosImageCache: recent_trim windowMs=$recentWindowMs")
        }
    }

    /**
     * Immediately drops every L2 entry stamped by [markDisposed], without waiting for
     * [recentWindowMs]. Used on route Back so pin refs from leaving painters unlock before the soft
     * GPU purge — otherwise a foreground soak can keep GLES textures locked for the whole recent
     * window between navigations.
     *
     * Does **not** touch entries that are still in active use (`lastDisposedAtNanos == 0`).
     *
     * @return number of entries removed
     */
    fun evictAllDisposedEntries(): Int {
        val removed =
            synchronized(lock) {
                if (maxSizeBytes <= 0L) return@synchronized 0
                // Nested lock: LruCache.removeMatching also takes its own lock (separate object).
                cache.removeMatching { _, entry -> entry.lastDisposedAtNanos != 0L }
            }
        if (CACHE_DEBUG_LOGGING) {
            kLog.d("OhosImageCache: evict_all_disposed removed=$removed")
        }
        return removed
    }

    fun put(key: String, bitmap: ImageBitmap) {
        putIfCurrentEpoch(key, bitmap, snapshot().epoch)
    }

    /**
     * Transfers an unused image to the cache for explicit-use management. The caller must stop
     * using the image and obtain [acquire] leases for every subsequent use. Existing raw cache
     * entries are not upgraded. Ordinary [put]/[get] callers retain their existing behavior.
     */
    fun putManaged(key: String, bitmap: ImageBitmap): Boolean = synchronized(lock) {
        if (OhosPurgeableImageMemory.backend?.identity?.invoke(bitmap) == null) return false
        val existing = cache.get(key)
        if (existing != null) {
            return existing.bitmap === bitmap && existing.purgeableEntry != null
        }
        putIfCurrentEpoch(key, bitmap, epoch, managed = true) == OhosImageCachePutResult.Stored
    }

    /**
     * Pins before returning a use of a managed cache entry. Returns null on a miss, an unmanaged
     * entry or pin failure. Keep the lease until every derived use of its bitmap has ended.
     */
    fun acquire(key: String): OhosCachedImageLease? = synchronized(lock) {
        val entry = cache.get(key) ?: return null
        val managed = entry.purgeableEntry ?: return null
        OhosPurgeableImageCache.acquire(managed)
    }

    internal fun putIfCurrentEpoch(
        key: String,
        bitmap: ImageBitmap,
        expectedEpoch: Long,
        managed: Boolean = false,
    ): OhosImageCachePutResult {
        val sizeBytes = bitmap.width.toLong() * bitmap.height.toLong() * 4L
        val result =
            synchronized(lock) {
                when {
                    expectedEpoch != epoch -> return OhosImageCachePutResult.RejectedStaleEpoch
                    maxSizeBytes <= 0L -> return OhosImageCachePutResult.Disabled
                    sizeBytes > maxSizeBytes -> return OhosImageCachePutResult.RejectedTooLarge
                }
                if (!managed && !OhosPurgeableImageCache.borrowUnmanaged(bitmap)) {
                    return OhosImageCachePutResult.RejectedPinFailure
                }
                val existing = cache.get(key)
                // Overlapping requests can receive the same ImageBitmap. Replacing the entry drops
                // the cache's reference and can close the bitmap before the callers draw it.
                if (existing != null && existing.bitmap === bitmap) {
                    existing.lastDisposedAtNanos = 0L
                    return OhosImageCachePutResult.Stored
                }
                // A caller could still be using the current image even if a decode returned a new
                // one.
                if (
                    existing != null &&
                        OhosNoCopyImageBitmapPins.isPinned(existing.bitmap) &&
                        existing.bitmap.asSkiaImageOrNull() != null
                ) {
                    return OhosImageCachePutResult.Stored
                }
                // Pin the Skia delegate (not SessionBound wrapper) so L2 shares refcount with
                // composition.
                val purgeableEntry = if (managed) OhosPurgeableImageCache.retain(bitmap) else null
                val retainedBitmap = purgeableEntry?.bitmap ?: bitmap
                val accepted =
                    cache.put(key, CacheEntry(retainedBitmap, purgeableEntry = purgeableEntry)) {
                        entry ->
                        OhosNoCopyImageBitmapPins.pinDisplayBitmap(entry.bitmap)
                    }
                if (accepted) {
                    purgeableEntry?.let { OhosPurgeableImageCache.allowIdleReclamation(it) }
                } else {
                    purgeableEntry?.let { OhosPurgeableImageCache.releaseCache(it) }
                }
                if (accepted) {
                    OhosImageCachePutResult.Stored
                } else {
                    OhosImageCachePutResult.RejectedTooLarge
                }
            }
        if (result == OhosImageCachePutResult.Stored && CACHE_DEBUG_LOGGING) {
            kLog.d(
                "OhosImageCache: Putting bitmap into cache for key: $key, size: ${sizeBytes / 1024L} KB"
            )
        }
        return result
    }

    fun clear() {
        synchronized(lock) {
            epoch++
            cache.clear()
        }
        OhosEncodedImageMetadataCache.clear()
    }

    /** Clears L2 entries for one Compose controller. */
    fun clearForController(controllerId: String) {
        val marker = "@ctrl$controllerId@"
        synchronized(lock) {
            epoch++
            cache.removeKeysMatching { it.contains(marker) }
        }
    }

    fun clearForAllRegisteredControllers() {
        OhosSkiaDirectContextRegistry.registeredControllerIds().forEach { clearForController(it) }
    }

    /** External callers using `@ctx{identityHash}@` cache keys (no registry controllerId). */
    fun clearForOrphanContextIdentity(contextIdentityHash: Int) {
        val marker = "@ctx$contextIdentityHash@"
        synchronized(lock) {
            epoch++
            cache.removeKeysMatching { it.contains(marker) }
        }
    }

    fun clearForOrphanContextEntries() {
        synchronized(lock) {
            epoch++
            cache.removeKeysMatching { it.contains("@ctx") }
        }
    }
}

/**
 * Closes Skia / DMA backing from an **open** imperative decode ([loadImageBitmap],
 * [loadImageBitmapFromFile]).
 *
 * Same effect as [releaseSkiaBackingIfHeld] (which unwraps [DelegatingImageBitmap]); safe to call
 * multiple times. Do **not** call on bitmaps still owned by Composable [loadImageBitmap] /
 * [rememberOhosSessionImageBitmap] / painters.
 */
fun ImageBitmap.releaseDecodedImageBitmap() {
    releaseSkiaBackingIfHeld()
}

private fun ImageBitmap.reportDecodeSuccess(sourceKey: String, usedDma: Boolean): ImageBitmap {
    OhosImageDecodeTrace.decodeSuccess(sourceKey, width, height, usedDma)
    return this
}

/**
 * Load and decode [ImageBitmap] from the given [ByteArray].
 *
 * Low-level API for advanced loaders (e.g. Coil). **UI composables should prefer**
 * [ohosPainterResource] / composable [loadImageBitmap], which bind EGL session and `@gen`.
 *
 * This overload returns a **single-decode snapshot**; after route trim / EGL loss callers must
 * decode again with a fresh session. Composable [loadImageBitmap] reloads automatically.
 *
 * ## Obtaining [directContext] and [controllerId]
 *
 * **Inside `@Composable`** — use [loadImageBitmap] without session parameters, or read:
 * - [androidx.compose.ui.platform.LocalOhosSkiaDirectContext] — must be non-null after surface EGL
 *   is ready (same frame as [androidx.compose.ui.arkui.ArkUIViewController.isEglReady]).
 * - [androidx.compose.ui.platform.LocalOhosComposeControllerId] — stable id for the active
 *   container.
 *
 * **Outside composition** (background worker tied to one Ability page): pass the [DirectContext]
 * and controller id obtained from that page's Compose scope; never reuse across Abilities or after
 * [androidx.compose.ui.platform.OhosSkiaDirectContextRegistry] session dispose without re-resolving
 * both values.
 *
 * **DMA import thread contract:** native decode may run on any thread; GPU import requires the
 * controller's GL import session with EGL current ([importNativeImagePayloadToBitmap]).
 * Wrong-thread import is rejected (`DMA_SKIP reason=GlNotCurrent`) and this API falls back to Skia.
 *
 * @param bytes encoded image data (e.g. [OhosAssetReader.read] / `getMediaContentSync`)
 * @param directContext active Skia GL [DirectContext] for this container
 * @param controllerId [LocalOhosComposeControllerId] for L2 cache and memory trim scope
 * @throws IllegalStateException when decode fails (empty bytes, corrupt image, IO error)
 *
 * **Strict / imperative API** — use from Coil, workers, or other non-Composable callers that need
 * fail-fast semantics. Composable UI should use the overload without [directContext]
 * (session-aware, 1×1 placeholder while EGL is not ready; see its KDoc).
 */
fun loadImageBitmap(
    bytes: ByteArray,
    directContext: DirectContext,
    controllerId: String,
    targetWidthPx: Int? = null,
    targetHeightPx: Int? = null,
    sourceKey: String = "unknown",
    contentScale: ContentScale? = null,
    enableTargetSizeDecodeOverride: Boolean? = null,
): ImageBitmap {
    return runCatching {
            OhosImageDecodeBackendProvider.decodeBytes(
                OhosBytesDecodeRequest(
                    bytes = bytes,
                    directContext = directContext,
                    controllerId = controllerId,
                    targetWidthPx = targetWidthPx,
                    targetHeightPx = targetHeightPx,
                    sourceKey = sourceKey,
                    contentScale = contentScale,
                    enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
                )
            )
        }
        .getOrElse { throwIllegalImageDecodeFailure(sourceKey) }
}

/**
 * Attempts to decode encoded image [bytes] into native DMA memory.
 *
 * The active renderer is selected by CMP. Fusion Renderer attempts DMA decoding and does not
 * require [decodeContext]. Skia Renderer currently returns null so the external loader continues
 * with its normal decoder.
 *
 * This function also returns null when native DMA decoding is disabled, the renderer session is not
 * ready, or the image is unsupported. [enableTargetSizeDecodeOverride] keeps the same semantics as
 * [loadImageBitmap]. A non-default [sourceKey] must uniquely identify the encoded content version;
 * `unknown` disables overlapping-request sharing.
 */
@ExperimentalComposeUiApi
suspend fun loadImageBitmapWithNativeDma(
    bytes: ByteArray,
    decodeContext: OhosImageDecodeContext? = null,
    targetWidthPx: Int? = null,
    targetHeightPx: Int? = null,
    sourceKey: String = "unknown",
    contentScale: ContentScale? = null,
    enableTargetSizeDecodeOverride: Boolean? = null,
): ImageBitmap? {
    if (bytes.isEmpty()) return null
    val (decodeTargetWidthPx, decodeTargetHeightPx) = resolveExternalNativeDmaTargetSize(
        targetWidthPx,
        targetHeightPx,
        enableTargetSizeDecodeOverride,
    )
    return try {
        NativeDmaDecodeFlightRegistry.decodeOnce(
            buildExternalNativeDmaFlightKey(
                sourceKind = "bytes",
                sourceKey = sourceKey,
                decodeContext = decodeContext,
                targetWidthPx = decodeTargetWidthPx,
                targetHeightPx = decodeTargetHeightPx,
                contentScale = contentScale,
                enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
            )
        ) {
            OhosImageDecodeBackendProvider.decodeExternalBytesWithNativeDma(
                OhosExternalBytesDecodeRequest(
                    bytes = bytes,
                    decodeContext = decodeContext,
                    targetWidthPx = decodeTargetWidthPx,
                    targetHeightPx = decodeTargetHeightPx,
                    sourceKey = sourceKey,
                    contentScale = contentScale,
                    enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
                )
            )
        }
    } catch (error: CancellationException) {
        throw error
    } catch (_: Throwable) {
        null
    }
}

/**
 * [loadImageBitmap] reading [LocalOhosSkiaDirectContext] and [LocalOhosComposeControllerId] from
 * composition.
 *
 * **Session-aware Composable contract** (differs from the non-Composable [loadImageBitmap]
 * overload):
 * - While EGL / [DirectContext] is not ready, or [controllerId] is blank: returns a **1×1
 *   placeholder** ([ImageBitmap]) and **does not throw**; [LaunchedEffect] retries when the session
 *   becomes ready.
 * - After EGL is ready, decode runs asynchronously; on failure the placeholder is kept (no throw
 *   into composition). Callers that need fail-fast or exception-driven fallback (e.g. Coil) must
 *   use [loadImageBitmap] with explicit [directContext] and [controllerId].
 * - Reloads automatically when Skia `@gen` bumps or EGL becomes inactive again (safe for
 *   [androidx.compose.foundation.Image] without manual `key(skiaGeneration)`).
 *
 * For bundle assets prefer [rememberOhosSessionImageBitmap] / [rememberOhosResourcePainterBundle]
 * with [rawFilePath] so reload recipes do not pin encoded [bytes] across `@gen` recovery.
 */
@Composable
fun loadImageBitmap(
    bytes: ByteArray,
    targetWidthPx: Int? = null,
    targetHeightPx: Int? = null,
    sourceKey: String = "unknown",
    contentScale: ContentScale? = null,
    enableTargetSizeDecodeOverride: Boolean? = null,
): ImageBitmap {
    // Content hash only when [bytes] changes (Compose [remember] uses ByteArray structural
    // equality),
    // not on every recomposition — avoids O(n) scan on MB-scale payloads each frame.
    val bytesReloadKey = remember(bytes) { bytes.contentHashCode() }
    return rememberSessionAwareOhosImageBitmap(
        sourceKey = sourceKey,
        targetWidthPx = targetWidthPx,
        targetHeightPx = targetHeightPx,
        contentScale = contentScale,
        enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
        reloadKey = bytesReloadKey,
        intrinsicSizeHint = { peekEncodedDimensions(bytes) },
    ) { ctx, controllerId, decodeWidthPx, decodeHeightPx ->
        loadImageBitmap(
            bytes = bytes,
            directContext = ctx,
            controllerId = controllerId,
            targetWidthPx = decodeWidthPx,
            targetHeightPx = decodeHeightPx,
            sourceKey = sourceKey,
            contentScale = contentScale,
            enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
        )
    }
}

/**
 * [loadImageBitmapFromFile] reading session parameters from composition locals.
 *
 * Same **session-aware Composable contract** as [loadImageBitmap] (1×1 placeholder while
 * EGL/session unavailable; no throw; async retry). For strict / fail-fast decode use
 * [loadImageBitmapFromFile] with explicit [DirectContext] and [controllerId].
 */
@Composable
fun loadImageBitmapFromFile(
    filePath: String,
    targetWidthPx: Int? = null,
    targetHeightPx: Int? = null,
    sourceKey: String = filePath,
    contentScale: ContentScale? = null,
    enableTargetSizeDecodeOverride: Boolean? = null,
): ImageBitmap {
    val resolvedPath = OhosAssetReader.normalizeLocalFilePath(filePath)
    return rememberSessionAwareOhosImageBitmap(
        sourceKey = sourceKey,
        targetWidthPx = targetWidthPx,
        targetHeightPx = targetHeightPx,
        contentScale = contentScale,
        enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
        reloadKey = resolvedPath,
        intrinsicSizeHint = { peekEncodedDimensionsFromFile(resolvedPath) },
    ) { ctx, controllerId, decodeWidthPx, decodeHeightPx ->
        loadImageBitmapFromFile(
            filePath = resolvedPath,
            directContext = ctx,
            controllerId = controllerId,
            targetWidthPx = decodeWidthPx,
            targetHeightPx = decodeHeightPx,
            sourceKey = sourceKey,
            contentScale = contentScale,
            enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
        )
    }
}

/**
 * Session-aware [ImageBitmap] for [androidx.compose.foundation.Image] with a custom bytes loader.
 *
 * Composable contract: 1×1 placeholder while EGL/session unavailable; async reload on `@gen` bump
 * (see [rememberSessionAwareOhosImageBitmap]). Prefer [rawFilePath] (bundle rawfile) so
 * [OhosSessionBoundImageBitmap] reload recipes do not pin encoded bytes; [encodedBytesLoader]
 * remains for non-rawfile sources.
 */
@Composable
fun rememberOhosSessionImageBitmap(
    sourceKey: String,
    rawFilePath: String? = null,
    encodedBytesLoader: suspend () -> ByteArray? = { null },
    targetWidthPx: Int? = null,
    targetHeightPx: Int? = null,
    contentScale: ContentScale? = null,
    enableTargetSizeDecodeOverride: Boolean? = null,
): ImageBitmap {
    val hintControllerId = LocalOhosComposeControllerId.current
    return rememberSessionAwareOhosImageBitmap(
        sourceKey = sourceKey,
        targetWidthPx = targetWidthPx,
        targetHeightPx = targetHeightPx,
        contentScale = contentScale,
        enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
        reloadKey = rawFilePath ?: sourceKey,
        intrinsicSizeHint = {
            val path = rawFilePath?.takeIf { it.isNotEmpty() }
            if (path != null && hintControllerId.isNotBlank()) {
                peekEncodedDimensionsFromRawFile(path, hintControllerId)
            } else {
                null
            }
        },
    ) { ctx, controllerId, decodeWidthPx, decodeHeightPx ->
        val path = rawFilePath?.takeIf { it.isNotEmpty() }
        val useRawFilePath = path != null && controllerId.isNotBlank()
        if (useRawFilePath) {
            loadImageBitmapFromFile(
                filePath = path,
                directContext = ctx,
                controllerId = controllerId,
                targetWidthPx = decodeWidthPx,
                targetHeightPx = decodeHeightPx,
                sourceKey = sourceKey,
                contentScale = contentScale,
                enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
            )
        } else {
            val bytes = encodedBytesLoader()?.takeIf { it.isNotEmpty() }
                ?: return@rememberSessionAwareOhosImageBitmap null
            loadImageBitmap(
                bytes = bytes,
                directContext = ctx,
                controllerId = controllerId,
                targetWidthPx = decodeWidthPx,
                targetHeightPx = decodeHeightPx,
                sourceKey = sourceKey,
                contentScale = contentScale,
                enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
            )
        }
    }
}

/**
 * Decode size for [rememberSessionAwareOhosImageBitmap] auto target.
 *
 * Priority: layout/draw-reported size (bucketed) → `null`/`null` (wait). Explicit targets are
 * returned untouched. Encoded-header [Size] is **measure-only** and must not be passed here — a
 * capped no-layout fallback is seeded asynchronously so Image paths decode once at layout size.
 */
internal fun resolveSessionAutoDecodeTarget(
    useAutoLayoutTarget: Boolean,
    explicitWidthPx: Int?,
    explicitHeightPx: Int?,
    layoutWidthPx: Int?,
    layoutHeightPx: Int?,
): Pair<Int?, Int?> {
    if (!useAutoLayoutTarget) return explicitWidthPx to explicitHeightPx
    if (layoutWidthPx != null && layoutWidthPx > 0 && layoutHeightPx != null && layoutHeightPx > 0) {
        return bucketDecodeTargetSize(layoutWidthPx, layoutHeightPx)
    }
    return null to null
}

/**
 * Bucketed decode size when layout/draw never reports (Canvas / non-Image bitmap consumers).
 *
 * [encodedIntrinsic] must be the **raw** header size (not [autoTargetMaxMeasureHintPx]-capped
 * measure hint). Cap here uses only [OhosImageLoadConfig.autoTargetIntrinsicCapPx] (`0` = full).
 */
internal fun resolveSessionNoLayoutFallbackDecodeTarget(encodedIntrinsic: Size?): Pair<Int, Int>? {
    val hint = encodedIntrinsic ?: return null
    // Reject Unspecified / zero / non-finite before roundToInt — NaN throws on KN.
    if (!(hint.width > 0f && hint.height > 0f) ||
        !hint.width.isFinite() ||
        !hint.height.isFinite()
    ) {
        return null
    }
    val capped = capEncodedIntrinsicHint(
        hint.width.roundToInt(),
        hint.height.roundToInt(),
        OhosImageLoadConfig.autoTargetIntrinsicCapPx,
    )
    if (!(capped.width > 0f && capped.height > 0f) ||
        !capped.width.isFinite() ||
        !capped.height.isFinite()
    ) {
        return null
    }
    val widthPx = capped.width.roundToInt()
    val heightPx = capped.height.roundToInt()
    if (widthPx <= 0 || heightPx <= 0) return null
    return bucketDecodeTargetSize(widthPx, heightPx)
}

/**
 * Shared implementation for session-aware Composable image load.
 *
 * Returns [placeholder] (1×1) until [eglReadyForDecode] and [skiaDirectContext] are valid; never
 * throws into composition for timing or decode failure.
 *
 * Skia `@gen` recovery is handled by [OhosSessionBoundImageBitmap] async reload — do not key
 * [remember] / [LaunchedEffect] on [LocalOhosSkiaDirectContextGeneration] here (avoids double
 * decode).
 *
 * Auto layout target: when no explicit target is passed and
 * [OhosImageLoadConfig.enableAutoLayoutTargetDecode] is on, decode **once** at layout/draw size.
 * Encoded header size is kept only for measure ([OhosSessionAutoTargetImageBitmap.intrinsicHint])
 * so unsized Image / Lazy items are not stuck at zero height. If no layout consumer attaches
 * (Canvas.drawImage without Image's auto-decode modifier), the direct-draw gate seeds dst size or a
 * capped fallback once. When the flag is off, decode uses full encoded intrinsic ASAP.
 */
@Composable
private fun rememberSessionAwareOhosImageBitmap(
    sourceKey: String,
    targetWidthPx: Int? = null,
    targetHeightPx: Int? = null,
    contentScale: ContentScale? = null,
    enableTargetSizeDecodeOverride: Boolean? = null,
    reloadKey: Any,
    intrinsicSizeHint: (() -> Pair<Int, Int>?)? = null,
    decodeOnce: suspend (DirectContext, String, Int?, Int?) -> ImageBitmap?,
): ImageBitmap {
    val skiaDirectContext = LocalOhosSkiaDirectContext.current
    val controllerId = LocalOhosComposeControllerId.current
    val skiaSession = remember(controllerId) {
        OhosSkiaDirectContextRegistry.sessionFor(controllerId)
    }
    val eglReadyForDecode by skiaSession.eglReadyState
    val useAutoLayoutTarget =
        targetWidthPx == null &&
            targetHeightPx == null &&
            OhosImageLoadConfig.enableAutoLayoutTargetDecode
    val autoTarget = if (useAutoLayoutTarget) rememberOhosImageDecodeTarget() else null
    // Measure (maxMeasureHint) vs raw encoded (Canvas decode cap) — must stay separate.
    val latestIntrinsicSizeHint by rememberUpdatedState(intrinsicSizeHint)
    val sizeHints = rememberAutoTargetSizeHints(
        enabled = useAutoLayoutTarget,
        peekKey = Triple(sourceKey, reloadKey, controllerId),
        peekEncodedSize = { latestIntrinsicSizeHint?.invoke() },
    )
    val intrinsicHint = sizeHints.measureHint
    val encodedIntrinsicSize = sizeHints.encodedSize?.let { (w, h) ->
        Size(w.toFloat(), h.toFloat())
    }
    // Auto layout target: wait for consumer layout or draw size; no frame-guessing races.
    val layoutWidthPx = targetWidthPx ?: autoTarget?.widthPx
    val layoutHeightPx = targetHeightPx ?: autoTarget?.heightPx
    val (decodeWidthPx, decodeHeightPx) = resolveSessionAutoDecodeTarget(
        useAutoLayoutTarget = useAutoLayoutTarget,
        explicitWidthPx = targetWidthPx,
        explicitHeightPx = targetHeightPx,
        layoutWidthPx = layoutWidthPx,
        layoutHeightPx = layoutHeightPx,
    )
    // L2 put (inside decodeOnce) and composition leave (markDisposed/evict) must share the same
    // targetDecode bit as the actual decode path: [enableTargetSizeDecodeOverride] → global
    // [OhosImageLoadConfig.enableTargetSizeDecodeExperimental]. Do **not** synthesize
    // override=true just because auto-layout supplied sizes — that wrote @targetDecodetrue on
    // leave while decode still put @targetDecodefalse when the legacy flag is off.
    val targetSizeDecodeEnabledForL2 = resolveTargetSizeDecodeEnabled(
        decodeWidthPx,
        decodeHeightPx,
        enableTargetSizeDecodeOverride,
    )
    val shouldDecode =
        !useAutoLayoutTarget ||
            resolveTargetSizeState(decodeWidthPx, decodeHeightPx) == TargetSizeState.READY
    val decodeSession = remember(controllerId, skiaDirectContext) {
        resolveOhosImageDecodeSessionKey(controllerId, skiaDirectContext)
    }
    val l2CacheKey = remember(
        sourceKey,
        reloadKey,
        decodeSession,
        decodeWidthPx,
        decodeHeightPx,
        contentScale,
        targetSizeDecodeEnabledForL2,
        eglReadyForDecode,
    ) {
        if (!eglReadyForDecode || skiaDirectContext == null || controllerId.isBlank()) return@remember null
        if (!OhosImageCache.isEnabled) return@remember null
        if (!isOhosImageDecodeSessionCacheable(decodeSession, skiaDirectContext)) return@remember null
        buildSessionAwareDecodedBitmapCacheKey(
            sourceKey = sourceKey,
            cacheOwnerKey = decodeSession.cacheOwnerKey,
            targetWidthPx = decodeWidthPx,
            targetHeightPx = decodeHeightPx,
            contentScale = contentScale,
            targetSizeDecodeEnabled = targetSizeDecodeEnabledForL2,
            directContextGeneration = decodeSession.generation,
        )
    }
    // Track the latest l2CacheKey without restarting the DisposableEffect on every @gen change.
    // onDispose reads the ref to evict whichever key was active when the Composable left.
    val latestL2CacheKey by rememberUpdatedState(l2CacheKey)
    var imageBitmap by remember(sourceKey, reloadKey) { mutableStateOf<ImageBitmap?>(null) }
    /** Composition-owned display slot; balanced by adopt/release below. */
    val ownedDisplayBitmap = remember(sourceKey, reloadKey) { arrayOfNulls<ImageBitmap>(1) }
    val placeholder = remember(sourceKey) { ImageBitmap(1, 1) }

    DisposableEffect(sourceKey, reloadKey) {
        val slot = ownedDisplayBitmap
        onDispose {
            if (OhosImageLoadConfig.evictL2OnPainterDispose) {
                latestL2CacheKey?.let { OhosImageCache.evict(it) }
            } else {
                latestL2CacheKey?.let { OhosImageCache.markDisposed(it) }
            }
            releaseDecodedImageBitmapFromComposition(slot[0])
            slot[0] = null
            imageBitmap = null
        }
    }

    LaunchedEffect(
        sourceKey,
        reloadKey,
        skiaDirectContext,
        controllerId,
        eglReadyForDecode,
        decodeWidthPx,
        decodeHeightPx,
        contentScale,
        enableTargetSizeDecodeOverride,
        targetSizeDecodeEnabledForL2,
    ) {
        val ctx = skiaDirectContext
        if (!eglReadyForDecode || ctx == null || controllerId.isBlank()) {
            val prev = ownedDisplayBitmap[0]
            ownedDisplayBitmap[0] = null
            releaseDecodedImageBitmapFromComposition(prev)
            imageBitmap = null
            return@LaunchedEffect
        }
        if (!shouldDecode) return@LaunchedEffect
        var decoded: ImageBitmap? = null
        try {
            decoded = decodeOnce(ctx, controllerId, decodeWidthPx, decodeHeightPx)
            ensureActive()
            val prev = ownedDisplayBitmap[0]
            ownedDisplayBitmap[0] = decoded
            adoptDecodedImageBitmapForComposition(decoded)
            if (prev != null && prev !== decoded) {
                releaseDecodedImageBitmapFromComposition(prev)
            }
            imageBitmap = decoded
        } catch (e: CancellationException) {
            if (decoded != null && ownedDisplayBitmap[0] === decoded) {
                ownedDisplayBitmap[0] = null
                releaseDecodedImageBitmapFromComposition(decoded)
            } else {
                abandonUnconsumedDecodedImageBitmap(decoded)
            }
            val stuck = imageBitmap
            if (stuck is OhosSessionBoundImageBitmap && stuck.isReleasedFromComposition()) {
                imageBitmap = null
            }
            throw e
        } catch (_: Throwable) {
            if (decoded != null && ownedDisplayBitmap[0] === decoded) {
                ownedDisplayBitmap[0] = null
                releaseDecodedImageBitmapFromComposition(decoded)
            } else {
                abandonUnconsumedDecodedImageBitmap(decoded)
            }
            imageBitmap = null
        }
    }
    val displayBitmap = imageBitmap ?: placeholder
    val layoutTarget = autoTarget ?: return displayBitmap
    // Expose a proxy (not the raw bitmap) so `Image(bitmap = …)` carries the layout modifier and the
    // painter resolves this host through ImageBitmapComposeBridge for lazy re-decode at target size.
    val layoutModifier = remember(layoutTarget) {
        Modifier.ohosImageBitmapAutoDecode(layoutTarget)
    }
    val host = remember(sourceKey, reloadKey, layoutTarget) {
        OhosSessionAutoTargetImageBitmap(
            decodeTarget = layoutTarget,
            layoutModifier = layoutModifier,
            intrinsicHint = intrinsicHint,
            encodedIntrinsicSize = encodedIntrinsicSize,
            initialDisplay = placeholder,
        )
    }
    SideEffect {
        host.updateLayoutModifier(layoutModifier)
        host.updateIntrinsicHint(intrinsicHint)
        host.updateEncodedIntrinsicSize(encodedIntrinsicSize)
        host.updateDisplay(displayBitmap)
    }
    return host
}

/**
 * Load and decode [ImageBitmap] from an absolute sandbox/disk file path (JPEG/PNG/WebP etc.).
 *
 * Session requirements and parameter sourcing are the same as [loadImageBitmap]. Uses
 * [OH_ImageSourceNative_CreateFromFd] for native DMA when enabled; Skia fallback reads the file
 * into [ByteArray] only on DMA miss.
 *
 * @throws IllegalStateException when decode fails (missing file, empty path, corrupt image)
 *
 * **Strict / imperative API** — see non-Composable [loadImageBitmap] KDoc; Composable overload is
 * session-aware with 1×1 placeholder while EGL is not ready.
 */
fun loadImageBitmapFromFile(
    filePath: String,
    directContext: DirectContext,
    controllerId: String,
    targetWidthPx: Int? = null,
    targetHeightPx: Int? = null,
    sourceKey: String = filePath,
    contentScale: ContentScale? = null,
    enableTargetSizeDecodeOverride: Boolean? = null,
): ImageBitmap {
    val resolvedPath = OhosAssetReader.normalizeLocalFilePath(filePath)
    if (!resolvedPath.startsWith("/")) {
        val backendDecoded = runCatching {
            OhosImageDecodeBackendProvider.decodeRawFile(
                OhosRawFileDecodeRequest(
                    path = resolvedPath,
                    controllerId = controllerId,
                    skiaDirectContext = directContext,
                    targetWidthPx = targetWidthPx,
                    targetHeightPx = targetHeightPx,
                    contentScale = contentScale,
                    sourceKey = sourceKey,
                    enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
                ),
            )
        }.getOrNull()
        if (backendDecoded != null) return backendDecoded
    }
    return loadImageBitmapFromFileInternal(
        filePath = resolvedPath,
        directContext = directContext,
        targetWidthPx = targetWidthPx,
        targetHeightPx = targetHeightPx,
        sourceKey = sourceKey,
        contentScale = contentScale,
        enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
        controllerId = controllerId,
        tryNativeDma = true,
        trySkia = true,
    ) ?: throwIllegalImageDecodeFailure(sourceKey)
}

/**
 * Attempts to decode an encoded image file into native DMA memory.
 *
 * The renderer and optional [decodeContext] behavior match [loadImageBitmapWithNativeDma]. Returns
 * null so an external loader can continue with its normal decoder. [sourceKey] should identify the
 * file content version; [filePath] is always part of the overlapping-request identity.
 */
@ExperimentalComposeUiApi
suspend fun loadImageBitmapFromFileWithNativeDma(
    filePath: String,
    decodeContext: OhosImageDecodeContext? = null,
    targetWidthPx: Int? = null,
    targetHeightPx: Int? = null,
    sourceKey: String = filePath,
    contentScale: ContentScale? = null,
    enableTargetSizeDecodeOverride: Boolean? = null,
): ImageBitmap? {
    val resolvedPath = OhosAssetReader.normalizeLocalFilePath(filePath)
    if (resolvedPath.isEmpty()) return null
    val decodeSourceKey = buildExternalFileSourceIdentity(sourceKey, resolvedPath)
    val (decodeTargetWidthPx, decodeTargetHeightPx) = resolveExternalNativeDmaTargetSize(
        targetWidthPx,
        targetHeightPx,
        enableTargetSizeDecodeOverride,
    )
    return try {
        NativeDmaDecodeFlightRegistry.decodeOnce(
            buildExternalNativeDmaFlightKey(
                sourceKind = "file",
                sourceKey = decodeSourceKey,
                decodeContext = decodeContext,
                targetWidthPx = decodeTargetWidthPx,
                targetHeightPx = decodeTargetHeightPx,
                contentScale = contentScale,
                enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
            )
        ) {
            OhosImageDecodeBackendProvider.decodeExternalFileWithNativeDma(
                OhosExternalFileDecodeRequest(
                    path = resolvedPath,
                    decodeContext = decodeContext,
                    targetWidthPx = decodeTargetWidthPx,
                    targetHeightPx = decodeTargetHeightPx,
                    sourceKey = decodeSourceKey,
                    contentScale = contentScale,
                    enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
                )
            )
        }
    } catch (error: CancellationException) {
        throw error
    } catch (_: Throwable) {
        null
    }
}

private fun throwIllegalImageDecodeFailure(sourceKey: String): Nothing =
    error("Failed to decode image sourceKey=$sourceKey")

internal fun loadImageBitmapFromFileInternal(
    filePath: String,
    directContext: DirectContext? = null,
    targetWidthPx: Int? = null,
    targetHeightPx: Int? = null,
    sourceKey: String = filePath,
    contentScale: ContentScale? = null,
    enableTargetSizeDecodeOverride: Boolean? = null,
    controllerId: String? = null,
    tryNativeDma: Boolean = true,
    trySkia: Boolean = true,
    skipSessionWrap: Boolean = false,
): ImageBitmap? {
    val resolvedPath = OhosAssetReader.normalizeLocalFilePath(filePath)
    if (resolvedPath.isEmpty()) return null
    val decodeSession = resolveOhosImageDecodeSessionKey(controllerId, directContext)
    val sessionBinding = gpuSessionBindingForDecodeSession(decodeSession)
    val reloadContext = if (skipSessionWrap) {
        null
    } else {
        buildOhosImageReloadContext(
            sourceKey = sourceKey,
            targetWidthPx = targetWidthPx,
            targetHeightPx = targetHeightPx,
            contentScale = contentScale,
            enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
            tryNativeDma = tryNativeDma,
            trySkia = trySkia,
            controllerId = controllerId,
            filePath = resolvedPath,
        )
    }
    fun wrap(result: ImageBitmap?): ImageBitmap? =
        finishLoadWithSessionWrap(
            result,
            sessionBinding,
            reloadContext,
            skipSessionWrap || directContext == null,
        )
    val targetSizeDecodeEnabled =
        resolveTargetSizeDecodeEnabled(
            targetWidthPx,
            targetHeightPx,
            enableTargetSizeDecodeOverride,
        )
    val cacheKey =
        if (OhosImageCache.isEnabled) {
            buildSessionAwareDecodedBitmapCacheKey(
                sourceKey = sourceKey,
                cacheOwnerKey = decodeSession.cacheOwnerKey,
                targetWidthPx = targetWidthPx,
                targetHeightPx = targetHeightPx,
                contentScale = contentScale,
                targetSizeDecodeEnabled = targetSizeDecodeEnabled,
                directContextGeneration = decodeSession.generation,
            )
        } else {
            null
        }
    maybeGetCachedNoCopyImageBitmap(
        cacheKey,
        decodeSession,
        directContext,
        sessionBinding,
        reloadContext,
    )?.let { return wrap(it) }

    val scaleKey = contentScaleCacheKey(contentScale)
    val nativeDmaRequest = if (
        canUseNativeFileImageSource(resolvedPath) &&
        targetSizeDecodeEnabled
    ) {
        resolveNativeDmaDecodeRequestFromFile(
            filePath = resolvedPath,
            targetWidthPx = targetWidthPx,
            targetHeightPx = targetHeightPx,
            contentScale = contentScale,
        )
    } else {
        OhosNativeDmaDecodeRequest()
    }
    if (tryNativeDma && canUseNativeFileImageSource(resolvedPath)) {
        tryLoadImageBitmapWithNativeDmaFromFile(
            filePath = resolvedPath,
            directContext = directContext,
            controllerId = controllerId,
            sourceKey = sourceKey,
            targetWidthPx = targetWidthPx,
            targetHeightPx = targetHeightPx,
            scaleKey = scaleKey,
            dmaRequest = nativeDmaRequest,
            cacheKey = cacheKey,
        )?.let { return wrap(it) }
    }
    if (!trySkia) return null
    val bytes = runCatching {
        if (resolvedPath.startsWith("/")) {
            OhosAssetReader.readSandboxFile(resolvedPath)
        } else if (!controllerId.isNullOrEmpty()) {
            OhosAssetReader.read(resolvedPath, controllerId)
        } else {
            OhosAssetReader.readWithImplicitController(resolvedPath)
        }
    }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return null
    return wrap(
        loadImageBitmapInternal(
            bytes = bytes,
            directContext = directContext,
            targetWidthPx = targetWidthPx,
            targetHeightPx = targetHeightPx,
            sourceKey = sourceKey,
            contentScale = contentScale,
            enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
            controllerId = controllerId,
            tryNativeDma = false,
            trySkia = true,
            skipSessionWrap = true,
        )
    )
}

/**
 * @param tryNativeDma when false, skip native DMA try (Skia-only phase).
 * @param trySkia when false, return null after DMA miss (DMA-only phase; async Main hop).
 * @return decoded bitmap, or null when [trySkia] is false and DMA did not produce a result.
 */
internal fun loadImageBitmapInternal(
    bytes: ByteArray,
    directContext: DirectContext? = null,
    rawFilePath: String? = null,
    targetWidthPx: Int? = null,
    targetHeightPx: Int? = null,
    sourceKey: String = "unknown",
    contentScale: ContentScale? = null,
    enableTargetSizeDecodeOverride: Boolean? = null,
    controllerId: String? = null,
    tryNativeDma: Boolean = true,
    trySkia: Boolean = true,
    skipSessionWrap: Boolean = false,
    decodeConfig: OhosImageDecodeConfigSnapshot? = null,
    publishToCache: Boolean = true,
    allowCpuFallbackWithoutContext: Boolean = false,
): ImageBitmap? {

    val decodeSession = resolveOhosImageDecodeSessionKey(controllerId, directContext)
    val sessionBinding = gpuSessionBindingForDecodeSession(decodeSession)
    val reloadContext = if (skipSessionWrap) {
        null
    } else {
        buildOhosImageReloadContext(
            sourceKey = sourceKey,
            targetWidthPx = targetWidthPx,
            targetHeightPx = targetHeightPx,
            contentScale = contentScale,
            enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
            tryNativeDma = tryNativeDma,
            trySkia = trySkia,
            controllerId = controllerId,
            rawFilePath = rawFilePath,
            bytes = if (rawFilePath.isNullOrEmpty()) bytes else null,
        )
    }
    fun wrap(result: ImageBitmap?): ImageBitmap? =
        finishLoadWithSessionWrap(
            result,
            sessionBinding,
            reloadContext,
            skipSessionWrap || directContext == null,
        )

    fun skiaEncodedBytes(): ByteArray =
        resolveEncodedBytesForSkiaFallback(
            encodedBytes = bytes,
            rawFilePath = rawFilePath,
            controllerId = controllerId.orEmpty(),
        )

    val targetSizeDecodeEnabled =
        resolveTargetSizeDecodeEnabled(
            targetWidthPx = targetWidthPx,
            targetHeightPx = targetHeightPx,
            override = enableTargetSizeDecodeOverride ?: decodeConfig?.targetSizeDecodeEnabled,
        )
    val cacheKey =
        if (publishToCache && OhosImageCache.isEnabled) {
            buildSessionAwareDecodedBitmapCacheKey(
                sourceKey = sourceKey,
                cacheOwnerKey = decodeSession.cacheOwnerKey,
                targetWidthPx = targetWidthPx,
                targetHeightPx = targetHeightPx,
                contentScale = contentScale,
                targetSizeDecodeEnabled = targetSizeDecodeEnabled,
                directContextGeneration = decodeSession.generation,
                decodeConfig = decodeConfig,
            )
        } else {
            null
        }
    maybeGetCachedNoCopyImageBitmap(
        cacheKey,
        decodeSession,
        directContext,
        sessionBinding,
        reloadContext,
    )?.let { return wrap(it) }

    val targetReady = resolveTargetSizeState(targetWidthPx, targetHeightPx) == TargetSizeState.READY
    val scaleKey = contentScaleCacheKey(contentScale)
    val useTargetSizeDma =
        tryNativeDma &&
            canUseTargetSizeDmaDecode(
                targetWidthPx,
                targetHeightPx,
                enableTargetSizeDecodeOverride ?: decodeConfig?.targetSizeDecodeEnabled,
                decodeConfig = decodeConfig,
            )
    val targetSizeDmaCacheKey =
        if (publishToCache && useTargetSizeDma) {
            buildTargetSizeDmaCacheKey(
                sourceKey = sourceKey,
                decodeSession = decodeSession,
                targetWidthPx = targetWidthPx!!,
                targetHeightPx = targetHeightPx!!,
                contentScale = contentScale,
            )
        } else {
            null
        }
    maybeGetCachedNoCopyImageBitmap(
            cacheKey = targetSizeDmaCacheKey,
            decodeSession = decodeSession,
            directContext = directContext,
            sessionBinding = sessionBinding,
            reloadContext = reloadContext,
            sessionPolicy = OhosImageCacheSessionPolicy.SessionIndependent,
        )
        ?.let {
            return wrap(it)
        }
    val targetSizeDmaRequest =
        if (useTargetSizeDma) {
            resolveNativeDmaDecodeRequest(
                bytes = bytes,
                targetWidthPx = targetWidthPx,
                targetHeightPx = targetHeightPx,
                contentScale = contentScale,
                allowFullDecode = true,
                decodeConfig = decodeConfig,
            )
        } else {
            OhosNativeDmaDecodeRequest()
        }
    if (
        useTargetSizeDma &&
            targetSizeDmaRequest.desiredWidthPx > 0 &&
            targetSizeDmaRequest.desiredHeightPx > 0
    ) {
        decodeTargetSizeDmaImage(bytes, targetSizeDmaRequest, sourceKey)?.let { bitmap ->
            return wrap(
                cacheAndReturn(
                    targetSizeDmaCacheKey,
                    bitmap,
                    decodeSession,
                    directContext,
                    sessionPolicy = OhosImageCacheSessionPolicy.SessionIndependent,
                )
            )
        }
    }
    if (tryNativeDma) {
        val nativeDmaRequest = if (targetSizeDecodeEnabled) {
            resolveNativeDmaDecodeRequest(
                bytes = bytes,
                targetWidthPx = targetWidthPx,
                targetHeightPx = targetHeightPx,
                contentScale = contentScale,
                decodeConfig = decodeConfig,
            )
        } else {
            OhosNativeDmaDecodeRequest()
        }
        val skipDmaFirstForStrongDownscale =
            targetSizeDecodeEnabled &&
                (decodeConfig?.skiaEncodedNoCopyEnabled ?: OhosImageLoadConfig.useSkiaEncodedNoCopy) &&
                targetReady &&
                (decodeConfig?.dmaSkipFirstWhenTargetToSrcMaxAxisRatio ?: OhosImageLoadConfig.dmaSkipFirstWhenTargetToSrcMaxAxisRatio) > 0f &&
                shouldSkipDmaFirstForStrongDownscale(
                    bytes = bytes,
                    targetWidthPx = targetWidthPx!!,
                    targetHeightPx = targetHeightPx!!,
                    maxAxisRatio = (decodeConfig?.dmaSkipFirstWhenTargetToSrcMaxAxisRatio ?: OhosImageLoadConfig.dmaSkipFirstWhenTargetToSrcMaxAxisRatio),
                    decodeConfig = decodeConfig,
                )
        if (!skipDmaFirstForStrongDownscale) {
            directContext?.let { ctx ->
                OhosImageDecodeYuvBridge.loadFromBytes
                    ?.invoke(
                        bytes,
                        ctx,
                        targetWidthPx.takeIf { targetSizeDecodeEnabled },
                        targetHeightPx.takeIf { targetSizeDecodeEnabled },
                        contentScale,
                        sourceKey,
                        false,
                        decodeConfig,
                    )
                    ?.let {
                        if (targetReady) {
                            kLog.d(
                                "ImageDecode:",
                                "path=yuv_dma source=$sourceKey target=${targetWidthPx ?: -1}x${targetHeightPx ?: -1} scale=$scaleKey",
                            )
                        }
                        return it
                    }
            }
        }
        tryLoadImageBitmapWithNativeDma(
                bytes = bytes,
                directContext = directContext,
                controllerId = controllerId,
                sourceKey = sourceKey,
                targetWidthPx = targetWidthPx,
                targetHeightPx = targetHeightPx,
                scaleKey = scaleKey,
                dmaRequest = nativeDmaRequest,
                cacheKey = cacheKey,
                rawFilePath = rawFilePath,
                decodeConfig = decodeConfig,
            )
            ?.let {
                logDmaDecodeSuccess(
                    sourceKey = sourceKey,
                    targetWidthPx = targetWidthPx,
                    targetHeightPx = targetHeightPx,
                    dmaRequest = nativeDmaRequest,
                    scaleKey = scaleKey,
                )
                return wrap(it)
            }
    }
    if (!trySkia) {
        return null
    }
    trySkiaEncodedTargetSizedDecode(
        bytes = skiaEncodedBytes(),
        targetWidthPx = targetWidthPx,
        targetHeightPx = targetHeightPx,
        contentScale = contentScale,
        sourceKey = sourceKey,
        scaleKey = scaleKey,
        targetSizeDecodeEnabled = targetSizeDecodeEnabled,
        cacheKey = cacheKey,
        decodeSession = decodeSession,
        directContext = directContext,
        decodeConfig = decodeConfig,
    )?.let { return wrap(it) }
    if (decodeConfig != null && (directContext != null || allowCpuFallbackWithoutContext)) {
        return wrap(
            decodeBytesToImageBitmapWithTargetFallback(
                bytes = skiaEncodedBytes(),
                targetWidthPx = targetWidthPx,
                targetHeightPx = targetHeightPx,
                contentScale = contentScale,
                sourceKey = sourceKey,
                scaleKey = scaleKey,
                targetSizeDecodeEnabled = targetSizeDecodeEnabled,
                cacheKey = cacheKey,
                directContext = directContext,
                controllerId = controllerId.orEmpty(),
                decodeConfig = decodeConfig,
            )
        )
    }
    val sessionContext = directContext ?: return null
    val sessionControllerId = controllerId ?: return null
    return wrap(
        decodeBytesToImageBitmapWithTargetFallback(
            bytes = skiaEncodedBytes(),
            targetWidthPx = targetWidthPx,
            targetHeightPx = targetHeightPx,
            contentScale = contentScale,
            sourceKey = sourceKey,
            scaleKey = scaleKey,
            targetSizeDecodeEnabled = targetSizeDecodeEnabled,
            cacheKey = cacheKey,
            directContext = sessionContext,
            controllerId = sessionControllerId,
            decodeConfig = decodeConfig,
        )
    )
}

/**
 * Native DMA decode options: [OH_DecodingOptions_SetDesiredSize] and optional
 * [OH_DecodingOptions_SetCropRegion].
 */
internal fun resolveNativeDmaDecodeRequest(
    bytes: ByteArray,
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    contentScale: ContentScale?,
    allowFullDecode: Boolean = false,
    cropAtDecode: Boolean = true,
    decodeConfig: OhosImageDecodeConfigSnapshot? = null,
): OhosNativeDmaDecodeRequest {
    if (resolveTargetSizeState(targetWidthPx, targetHeightPx) != TargetSizeState.READY) {
        return OhosNativeDmaDecodeRequest()
    }
    val targetW = targetWidthPx!!
    val targetH = targetHeightPx!!
    val (srcW, srcH) = peekEncodedDimensions(bytes, decodeConfig = decodeConfig) ?: return OhosNativeDmaDecodeRequest()
    if (srcW <= 0 || srcH <= 0) return OhosNativeDmaDecodeRequest()

    val preserveCropCoverSize = contentScale == ContentScale.Crop && !cropAtDecode
    val decodeTarget =
        if (preserveCropCoverSize) {
            resolveRequestedDecodeSize(
                srcWidth = srcW,
                srcHeight = srcH,
                targetWidthPx = targetW,
                targetHeightPx = targetH,
                contentScale = contentScale,
            )
        } else {
            targetW to targetH
        }
    val plan =
        buildDecodePlan(
            srcWidth = srcW,
            srcHeight = srcH,
            targetWidthPx = decodeTarget.first,
            targetHeightPx = decodeTarget.second,
            contentScale = contentScale.takeUnless { preserveCropCoverSize },
            allowUpscale = false,
            decodeConfig = decodeConfig,
        )
    if (!allowFullDecode && plan.mode != "target_decode") return OhosNativeDmaDecodeRequest()

    val desiredWidth = if (preserveCropCoverSize) {
        (srcW + plan.sampleSize - 1) / plan.sampleSize
    } else {
        plan.outWidth
    }
    val desiredHeight = if (preserveCropCoverSize) {
        (srcH + plan.sampleSize - 1) / plan.sampleSize
    } else {
        plan.outHeight
    }
    if (contentScale == ContentScale.Crop && cropAtDecode) {
        centerCropSourceRegionPx(srcW, srcH, plan.outWidth, plan.outHeight)?.let { (x, y, w, h) ->
            return OhosNativeDmaDecodeRequest(
                desiredWidthPx = desiredWidth,
                desiredHeightPx = desiredHeight,
                cropX = x,
                cropY = y,
                cropWidth = w,
                cropHeight = h,
            )
        }
    }
    return OhosNativeDmaDecodeRequest(
        desiredWidthPx = desiredWidth,
        desiredHeightPx = desiredHeight,
    )
}

private fun shouldSkipDmaFirstForStrongDownscale(
    bytes: ByteArray,
    targetWidthPx: Int,
    targetHeightPx: Int,
    maxAxisRatio: Float,
    decodeConfig: OhosImageDecodeConfigSnapshot? = null,
): Boolean {
    val (srcW, srcH) = peekEncodedDimensions(bytes, decodeConfig = decodeConfig) ?: return false
    if (targetWidthPx <= 0 || targetHeightPx <= 0) return false
    if (targetWidthPx >= srcW && targetHeightPx >= srcH) return false
    val rw = targetWidthPx.toFloat() / srcW.toFloat()
    val rh = targetHeightPx.toFloat() / srcH.toFloat()
    return rw <= maxAxisRatio && rh <= maxAxisRatio
}

internal fun resolveNativeDmaDecodeRequestFromRawFile(
    rawFilePath: String,
    controllerId: String,
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    contentScale: ContentScale?,
    decodeConfig: OhosImageDecodeConfigSnapshot? = null,
): OhosNativeDmaDecodeRequest {
    if (resolveTargetSizeState(targetWidthPx, targetHeightPx) != TargetSizeState.READY) {
        return OhosNativeDmaDecodeRequest()
    }
    val targetW = targetWidthPx!!
    val targetH = targetHeightPx!!
    val (srcW, srcH) = peekEncodedDimensionsFromRawFile(rawFilePath, controllerId)
        ?: return OhosNativeDmaDecodeRequest()
    if (srcW <= 0 || srcH <= 0) return OhosNativeDmaDecodeRequest()

    val plan = buildDecodePlan(
        srcWidth = srcW,
        srcHeight = srcH,
        targetWidthPx = targetW,
        targetHeightPx = targetH,
        contentScale = contentScale,
        allowUpscale = false,
        decodeConfig = decodeConfig,
    )
    if (plan.mode != "target_decode") return OhosNativeDmaDecodeRequest()

    if (contentScale == ContentScale.Crop) {
        centerCropSourceRegionPx(srcW, srcH, plan.outWidth, plan.outHeight)?.let { (x, y, w, h) ->
            return OhosNativeDmaDecodeRequest(
                desiredWidthPx = plan.outWidth,
                desiredHeightPx = plan.outHeight,
                cropX = x,
                cropY = y,
                cropWidth = w,
                cropHeight = h,
            )
        }
    }
    return OhosNativeDmaDecodeRequest(
        desiredWidthPx = plan.outWidth,
        desiredHeightPx = plan.outHeight,
    )
}

internal fun resolveNativeDmaDecodeRequestFromFile(
    filePath: String,
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    contentScale: ContentScale?,
): OhosNativeDmaDecodeRequest {
    if (resolveTargetSizeState(targetWidthPx, targetHeightPx) != TargetSizeState.READY) {
        return OhosNativeDmaDecodeRequest()
    }
    val targetW = targetWidthPx!!
    val targetH = targetHeightPx!!
    val (srcW, srcH) = peekEncodedDimensionsFromFile(filePath) ?: return OhosNativeDmaDecodeRequest()
    if (srcW <= 0 || srcH <= 0) return OhosNativeDmaDecodeRequest()

    val plan = buildDecodePlan(
        srcWidth = srcW,
        srcHeight = srcH,
        targetWidthPx = targetW,
        targetHeightPx = targetH,
        contentScale = contentScale,
        allowUpscale = false,
    )
    if (plan.mode != "target_decode") return OhosNativeDmaDecodeRequest()

    if (contentScale == ContentScale.Crop) {
        centerCropSourceRegionPx(srcW, srcH, plan.outWidth, plan.outHeight)?.let { (x, y, w, h) ->
            return OhosNativeDmaDecodeRequest(
                desiredWidthPx = plan.outWidth,
                desiredHeightPx = plan.outHeight,
                cropX = x,
                cropY = y,
                cropWidth = w,
                cropHeight = h,
            )
        }
    }
    return OhosNativeDmaDecodeRequest(
        desiredWidthPx = plan.outWidth,
        desiredHeightPx = plan.outHeight,
    )
}

private fun trySkiaEncodedTargetSizedDecode(
    bytes: ByteArray,
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    contentScale: ContentScale?,
    sourceKey: String,
    scaleKey: String,
    targetSizeDecodeEnabled: Boolean,
    cacheKey: String?,
    decodeSession: OhosImageDecodeSessionKey,
    directContext: DirectContext?,
    decodeConfig: OhosImageDecodeConfigSnapshot? = null,
): ImageBitmap? {
    if (!(decodeConfig?.skiaEncodedNoCopyEnabled ?: OhosImageLoadConfig.useSkiaEncodedNoCopy)) return null
    return try {
        if (targetSizeDecodeEnabled &&
            resolveTargetSizeState(targetWidthPx, targetHeightPx) == TargetSizeState.READY
        ) {
            tryDecodeImageBitmapWithSkiaCodec(
                bytes = bytes,
                targetWidthPx = targetWidthPx!!,
                targetHeightPx = targetHeightPx!!,
                contentScale = contentScale,
                sourceKey = sourceKey,
                scaleKey = scaleKey,
                decodeSession = decodeSession,
                directContext = directContext,
                decodeConfig = decodeConfig,
            )?.let { return cacheAndReturn(cacheKey, it, decodeSession, directContext) }
        }
        val image = Image.makeFromEncoded(bytes)
        if (image.width <= 0 || image.height <= 0) return null
        var outputImage = image
        if (targetSizeDecodeEnabled) {
            val plan = buildDecodePlan(
                srcWidth = image.width,
                srcHeight = image.height,
                targetWidthPx = targetWidthPx,
                targetHeightPx = targetHeightPx,
                contentScale = contentScale,
                allowUpscale = false,
                decodeConfig = decodeConfig,
            )
            kLog.d(
                "ImageDecode:",
                "plan source=$sourceKey target=${targetWidthPx ?: -1}x${targetHeightPx ?: -1} scale=$scaleKey out=${plan.outWidth}x${plan.outHeight} sample=${plan.sampleSize}",
            )
            outputImage =
                tryBuildTargetSizedImage(
                    sourceImage = image,
                    plan = plan,
                    sourceKey = sourceKey,
                    contentScale = contentScale,
                ) ?: image
            val actualPath =
                if (outputImage === image) {
                    "skia_makeFromEncoded_no_copy"
                } else {
                    "skia_makeFromEncoded_scaled_no_copy"
                }
            kLog.d(
                "ImageDecode:",
                "path=$actualPath source=$sourceKey target=${targetWidthPx ?: -1}x${targetHeightPx ?: -1} scale=$scaleKey",
            )
        } else {
            kLog.d(
                "ImageDecode:",
                "path=skia_makeFromEncoded_no_copy source=$sourceKey scale=$scaleKey",
            )
        }
        cacheAndReturn(
            cacheKey,
            wrapSkiaImageForDecodeSession(outputImage, decodeSession, directContext),
            decodeSession,
            directContext,
        )
    } catch (t: Throwable) {
        kLog.d(
            "ImageDecode:",
            "path=skia_encoded_skip source=$sourceKey target=${targetWidthPx ?: -1}x${targetHeightPx ?: -1} scale=$scaleKey reason=${t.message}",
        )
        null
    }
}

private fun decodeBytesToImageBitmapWithTargetFallback(
    bytes: ByteArray,
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    contentScale: ContentScale?,
    sourceKey: String,
    scaleKey: String,
    targetSizeDecodeEnabled: Boolean,
    cacheKey: String?,
    directContext: DirectContext?,
    controllerId: String,
    decodeConfig: OhosImageDecodeConfigSnapshot? = null,
): ImageBitmap {
    val decodeSession = resolveOhosImageDecodeSessionKey(controllerId, directContext)
    if (targetSizeDecodeEnabled &&
        resolveTargetSizeState(targetWidthPx, targetHeightPx) == TargetSizeState.READY
    ) {
        tryDecodeImageBitmapWithSkiaCodec(
            bytes = bytes,
            targetWidthPx = targetWidthPx!!,
            targetHeightPx = targetHeightPx!!,
            contentScale = contentScale,
            sourceKey = sourceKey,
            scaleKey = scaleKey,
            decodeSession = decodeSession,
            directContext = directContext,
            decodeConfig = decodeConfig,
        )?.let { return cacheAndReturn(cacheKey, it, decodeSession, directContext) }
        try {
            val image = Image.makeFromEncoded(bytes)
            if (image.width > 0 && image.height > 0) {
                val plan = buildDecodePlan(
                    srcWidth = image.width,
                    srcHeight = image.height,
                    targetWidthPx = targetWidthPx,
                    targetHeightPx = targetHeightPx,
                    contentScale = contentScale,
                    allowUpscale = false,
                    decodeConfig = decodeConfig,
                )
                tryBuildTargetSizedImage(
                        sourceImage = image,
                        plan = plan,
                        sourceKey = sourceKey,
                        contentScale = contentScale,
                    )
                    ?.let { scaled ->
                        kLog.d(
                            "ImageDecode:",
                            "path=skia_fallback_raster source=$sourceKey target=${targetWidthPx}x${targetHeightPx} scale=$scaleKey",
                        )
                        return cacheAndReturn(
                            cacheKey,
                            wrapSkiaImageForDecodeSession(scaled, decodeSession, directContext),
                            decodeSession,
                            directContext,
                        )
                    }
            }
        } catch (t: Throwable) {
            kLog.d(
                "ImageDecode:",
                "path=skia_fallback_raster_skip source=$sourceKey target=${targetWidthPx}x${targetHeightPx} scale=$scaleKey reason=${t.message}",
            )
        }
        kLog.w(
            "ImageDecode:",
            "path=decodeToImageBitmap_full_intrinsic source=$sourceKey target=${targetWidthPx}x${targetHeightPx} scale=$scaleKey reason=target_sized_paths_exhausted",
        )
    }
    // Target-sized paths are exhausted: finish on the CPU only. Never route back through
    // loadImageBitmap / SkiaImageDecodeBackend from here — decodeBytes() re-enters
    // loadImageBitmapInternal, which lands in this same fallback again, so the chain recursed
    // until the stack overflowed (SIGSEGV_ACCERR@0x7fb8c2ffa0, 4 cppcrash dumps on device).
    return runCatching {
            val image = Image.makeFromEncoded(bytes)
            try {
                Bitmap.makeFromImage(image).asComposeImageBitmap()
            } finally {
                image.close()
            }
        }
        .getOrElse {
            kLog.w(
                "ImageDecode:",
                "path=cpu_fulldecode_failed source=$sourceKey reason=${it.message}",
            )
            throwIllegalImageDecodeFailure(sourceKey)
        }
}

/**
 * OHOS extension: decode with optional target dimensions (uses [loadImageBitmap] pipeline).
 *
 * @param directContext see [loadImageBitmap]
 * @param controllerId see [loadImageBitmap]
 */
fun ByteArray.decodeToImageBitmap(
    directContext: DirectContext,
    controllerId: String,
    targetWidthPx: Int? = null,
    targetHeightPx: Int? = null,
    contentScale: ContentScale? = null,
    sourceKey: String = "decode",
): ImageBitmap = loadImageBitmap(
    bytes = this,
    directContext = directContext,
    controllerId = controllerId,
    targetWidthPx = targetWidthPx,
    targetHeightPx = targetHeightPx,
    sourceKey = sourceKey,
    contentScale = contentScale,
)

/** Returns null so [loadImageBitmap] falls back when disabled or context is null. */
private fun tryLoadImageBitmapWithNativeDma(
    bytes: ByteArray,
    directContext: DirectContext?,
    controllerId: String?,
    sourceKey: String,
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    scaleKey: String,
    dmaRequest: OhosNativeDmaDecodeRequest,
    cacheKey: String?,
    rawFilePath: String? = null,
    decodeConfig: OhosImageDecodeConfigSnapshot? = null,
): ImageBitmap? {
    val targetReady = resolveTargetSizeState(targetWidthPx, targetHeightPx) == TargetSizeState.READY
    if (!(decodeConfig?.nativeDmaEnabled ?: OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable) || directContext == null) {
        if (targetReady) {
            kLog.d(
                "ImageDecode:",
                "dma_skip source=$sourceKey reason=${if (!(decodeConfig?.nativeDmaEnabled ?: OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable)) "dma_disabled" else "null_direct_context"} target=${targetWidthPx ?: -1}x${targetHeightPx ?: -1} scale=$scaleKey",
            )
        }
        return null
    }
    val decodeSession = resolveOhosImageDecodeSessionKey(controllerId, directContext)
    val useRawFile = canUseNativeRawFileImageSource(rawFilePath, controllerId, decodeConfig = decodeConfig)
    if (shouldSkipNativeDmaForSmallIntrinsic(
            bytes = bytes,
            rawFilePath = rawFilePath,
            controllerId = controllerId,
            useRawFile = useRawFile,
            sourceKey = sourceKey,
            scaleKey = scaleKey,
            targetReady = targetReady,
            decodeConfig = decodeConfig,
        )
    ) {
        return null
    }
    val result = if (useRawFile) {
        OhosAssetReader.withAcquiredNativeResourceManager(controllerId!!) { nativeMgr ->
            decodeNativeImagePhaseFromRawFile(
                nativeResourceManager = nativeMgr,
                rawFilePath = rawFilePath!!,
                desiredWidthPx = dmaRequest.desiredWidthPx,
                desiredHeightPx = dmaRequest.desiredHeightPx,
                cropX = dmaRequest.cropX,
                cropY = dmaRequest.cropY,
                cropWidth = dmaRequest.cropWidth,
                cropHeight = dmaRequest.cropHeight,
            )
        }?.let { payload ->
            importNativeImagePayloadToBitmap(
                directContext = directContext,
                payload = payload,
                controllerId = controllerId,
            )
        }
    } else {
        decodeImageBitmapWithNativeDma(
            bytes = bytes,
            directContext = directContext,
            controllerId = controllerId,
            request = dmaRequest,
        )
    }?.let { cacheAndReturn(cacheKey, it, decodeSession, directContext) }
    if (targetReady && result == null) {
        kLog.w(
            "ImageDecode:",
            "dma_fallback source=$sourceKey reason=dma_decode_failed target=${targetWidthPx ?: -1}x${targetHeightPx ?: -1} scale=$scaleKey",
        )
    }
    return result
}

private fun tryLoadImageBitmapWithNativeDmaFromFile(
    filePath: String,
    directContext: DirectContext?,
    controllerId: String?,
    sourceKey: String,
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    scaleKey: String,
    dmaRequest: OhosNativeDmaDecodeRequest,
    cacheKey: String?,
): ImageBitmap? {
    val targetReady = resolveTargetSizeState(targetWidthPx, targetHeightPx) == TargetSizeState.READY
    if (!OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable || directContext == null) {
        if (targetReady) {
            kLog.d(
                "ImageDecode:",
                "dma_skip source=$sourceKey reason=${if (!OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable) "dma_disabled" else "null_direct_context"} target=${targetWidthPx ?: -1}x${targetHeightPx ?: -1} scale=$scaleKey",
            )
        }
        return null
    }
    val decodeSession = resolveOhosImageDecodeSessionKey(controllerId, directContext)
    val result = decodeNativeImagePhaseFromFile(
        filePath = filePath,
        desiredWidthPx = dmaRequest.desiredWidthPx,
        desiredHeightPx = dmaRequest.desiredHeightPx,
        cropX = dmaRequest.cropX,
        cropY = dmaRequest.cropY,
        cropWidth = dmaRequest.cropWidth,
        cropHeight = dmaRequest.cropHeight,
    )?.let { payload ->
        importNativeImagePayloadToBitmap(
            directContext = directContext,
            payload = payload,
            controllerId = controllerId,
        )
    }?.let { cacheAndReturn(cacheKey, it, decodeSession, directContext) }
    if (targetReady && result == null) {
        kLog.w(
            "ImageDecode:",
            "dma_fallback source=$sourceKey reason=dma_file_decode_failed target=${targetWidthPx ?: -1}x${targetHeightPx ?: -1} scale=$scaleKey",
        )
    }
    return result
}

internal suspend fun loadResourceImagePhase(
    directContext: DirectContext?,
    controllerId: String?,
    sourceKey: String,
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    contentScale: ContentScale?,
    cacheKey: String?,
    rawFilePath: String? = null,
    mediaResId: Int? = null,
    enableTargetSizeDecodeOverride: Boolean? = null,
    decodeConfig: OhosImageDecodeConfigSnapshot? = null,
    publishToCache: Boolean = true,
    expectedManagerGeneration: Long? = null,
): ImageBitmap? {
    val cacheWriteKey = cacheKey.takeIf { publishToCache }
    if (!canUseResourceImageDecode(decodeConfig = decodeConfig) || controllerId.isNullOrEmpty()) return null
    if (mediaResId == null && rawFilePath.isNullOrEmpty()) return null
    val targetSizeDecodeEnabled = resolveTargetSizeDecodeEnabled(
        targetWidthPx,
        targetHeightPx,
        enableTargetSizeDecodeOverride ?: decodeConfig?.targetSizeDecodeEnabled,
    )
    val decodeSession = resolveOhosImageDecodeSessionKey(controllerId, directContext)
    maybeGetCachedNoCopyImageBitmap(
            cacheKey = cacheKey,
            decodeSession = decodeSession,
            directContext = directContext,
            sessionPolicy =
                if (publishToCache) {
                    OhosImageCacheSessionPolicy.SessionIndependent
                } else {
                    OhosImageCacheSessionPolicy.InferFromBitmap
                },
        )
        ?.let {
            return it
        }
    val sourceKind =
        if (mediaResId != null) {
            PackagedResourceSource.MediaResource
        } else {
            PackagedResourceSource.RawFile
        }
    val contentScaleMode = resolveTargetSizeContentScaleMode(contentScale)
    val useTargetSize = targetSizeDecodeEnabled && contentScaleMode != null
    val request = OhosResourceImageDecodeRequest(
        targetWidthPx = targetWidthPx.takeIf { useTargetSize },
        targetHeightPx = targetHeightPx.takeIf { useTargetSize },
        contentScaleMode = contentScaleMode ?: OhosTargetSizeContentScaleMode.Default,
        decodeSizeBucketPx = (decodeConfig?.decodeSizeBucketPx ?: OhosImageLoadConfig.decodeSizeBucketPx),
    )
    return withContext(Dispatchers.Default) {
        PackagedResourceDecodeLimiter.withPermitIfNeeded(sourceKind) {
            ResourceImageDecodeLockRegistry.withLock(cacheKey) {
                maybeGetCachedNoCopyImageBitmap(
                    cacheKey = cacheKey,
                    decodeSession = decodeSession,
                    directContext = directContext,
                    sessionPolicy =
                        if (publishToCache) {
                            OhosImageCacheSessionPolicy.SessionIndependent
                        } else {
                            OhosImageCacheSessionPolicy.InferFromBitmap
                        },
                )
                    ?: OhosAssetReader.withAcquiredNativeResourceManagerLease(
                        controllerId = controllerId
                    ) { lease ->
                        OhosAssetReader.checkGeneration(lease, expectedManagerGeneration)
                        val nativeManager = lease.manager
                        val source =
                            if (mediaResId != null) {
                                OhosResourceImageSource.MediaResource(
                                    nativeResourceManager = nativeManager,
                                    resId = mediaResId,
                                )
                            } else {
                                OhosResourceImageSource.RawFile(
                                    nativeResourceManager = nativeManager,
                                    path = OhosAssetReader.normalizeRawFilePath(rawFilePath!!),
                                )
                            }
                        decodePackagedResourceImage(
                                source = source,
                                request = request,
                                sourceKey = sourceKey,
                            )
                            ?.let { bitmap ->
                                cacheAndReturn(
                                    cacheWriteKey,
                                    bitmap,
                                    decodeSession,
                                    directContext,
                                    sessionPolicy = OhosImageCacheSessionPolicy.SessionIndependent,
                                )
                            }
                    }
            }
        }
    }
}

/**
 * DMA async path when [OhosImageLoadConfig.decodeOnBackgroundThread] is true: Phase 1 native decode
 * on [Dispatchers.Default]; Phase 2 import on the caller's coroutine dispatcher (typically Main
 * from [LaunchedEffect]). Import is rejected unless EGL is current
 * ([importNativeImagePayloadToBitmap] GL gate) — no [Dispatchers.Main.immediate] hop.
 */
internal suspend fun loadImageBitmapDmaPhase(
    bytes: ByteArray,
    directContext: DirectContext?,
    controllerId: String?,
    sourceKey: String,
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    contentScale: ContentScale?,
    cacheKey: String?,
    rawFilePath: String? = null,
    enableTargetSizeDecodeOverride: Boolean? = null,
    cropAtDecode: Boolean = true,
    dispatchTargetSizeDecode: Boolean = true,
    targetSizeDecodeBucketPx: Int = 1,
    decodeConfig: OhosImageDecodeConfigSnapshot? = null,
    publishToCache: Boolean = true,
    expectedManagerGeneration: Long? = null,
    cacheEpoch: Long? = null,
): ImageBitmap? {
    if (expectedManagerGeneration != null && !rawFilePath.isNullOrEmpty() && !controllerId.isNullOrEmpty()) {
        return OhosAssetReader.withAcquiredNativeResourceManagerLeaseSuspend(controllerId) { lease ->
            OhosAssetReader.checkGeneration(lease, expectedManagerGeneration)
            loadImageBitmapDmaPhase(
                bytes = bytes,
                directContext = directContext,
                controllerId = controllerId,
                sourceKey = sourceKey,
                targetWidthPx = targetWidthPx,
                targetHeightPx = targetHeightPx,
                contentScale = contentScale,
                cacheKey = cacheKey,
                rawFilePath = rawFilePath,
                enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
                cropAtDecode = cropAtDecode,
                dispatchTargetSizeDecode = dispatchTargetSizeDecode,
                targetSizeDecodeBucketPx = targetSizeDecodeBucketPx,
                decodeConfig = decodeConfig,
                publishToCache = publishToCache,
                cacheEpoch = cacheEpoch,
            )
        }
    }
    val cacheWriteKey = cacheKey.takeIf { publishToCache }
    if (!(decodeConfig?.nativeDmaEnabled ?: OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable)) return null
    val targetSizeDecodeEnabled = resolveTargetSizeDecodeEnabled(
        targetWidthPx,
        targetHeightPx,
        enableTargetSizeDecodeOverride ?: decodeConfig?.targetSizeDecodeEnabled,
    )
    val useTargetSizeDma = canUseTargetSizeDmaDecode(
        targetWidthPx,
        targetHeightPx,
        enableTargetSizeDecodeOverride ?: decodeConfig?.targetSizeDecodeEnabled,
        decodeConfig = decodeConfig,
    )
    if (!useTargetSizeDma && directContext == null) return null
    val decodeSession = resolveOhosImageDecodeSessionKey(controllerId, directContext)
    val useRawFile = canUseNativeRawFileImageSource(rawFilePath, controllerId, decodeConfig = decodeConfig)
    val scaleKey = contentScaleCacheKey(contentScale)
    if (useTargetSizeDma) {
        val targetSizeBucket = targetSizeDecodeBucketPx.coerceAtLeast(1)
        val decodeTargetWidthPx = ceilToBucket(targetWidthPx!!, targetSizeBucket)
        val decodeTargetHeightPx = ceilToBucket(targetHeightPx!!, targetSizeBucket)
        val targetSizeDmaFlightKey = buildTargetSizeDmaCacheKey(
            sourceKey = sourceKey,
            decodeSession = decodeSession,
            targetWidthPx = decodeTargetWidthPx,
            targetHeightPx = decodeTargetHeightPx,
            contentScale = contentScale,
        )?.let { key ->
            if (publishToCache) key else "$key@epoch=$cacheEpoch@config=$decodeConfig"
        }
        // Use the caller's canonical cache key when available so one physical buffer is stored
        // once in L2; the target-size identity stays the overlap-only flight key.
        val targetSizeDmaCacheKey = cacheKey ?: targetSizeDmaFlightKey
        maybeGetCachedNoCopyImageBitmap(
            cacheKey = targetSizeDmaCacheKey,
            decodeSession = decodeSession,
            directContext = directContext,
            sessionPolicy = if (publishToCache) {
                OhosImageCacheSessionPolicy.SessionIndependent
            } else {
                OhosImageCacheSessionPolicy.InferFromBitmap
            },
        )?.let { return it }
        suspend fun decodeTargetSizeDma(): ImageBitmap? {
            return NativeDmaDecodeFlightRegistry.decodeOnce(targetSizeDmaFlightKey) {
                maybeGetCachedNoCopyImageBitmap(
                    cacheKey = targetSizeDmaCacheKey,
                    decodeSession = decodeSession,
                    directContext = directContext,
                    sessionPolicy =
                        if (publishToCache) {
                            OhosImageCacheSessionPolicy.SessionIndependent
                        } else {
                            OhosImageCacheSessionPolicy.InferFromBitmap
                        },
                )
                    ?: run {
                        val targetSizeDmaBytes =
                            resolveEncodedBytesForSkiaFallback(
                                encodedBytes = bytes,
                                rawFilePath = rawFilePath,
                                controllerId = controllerId.orEmpty(),
                            )
                        val targetSizeDmaRequest =
                            resolveNativeDmaDecodeRequest(
                                bytes = targetSizeDmaBytes,
                                targetWidthPx = decodeTargetWidthPx,
                                targetHeightPx = decodeTargetHeightPx,
                                contentScale = contentScale,
                                allowFullDecode = true,
                                cropAtDecode = cropAtDecode,
                                decodeConfig = decodeConfig,
                            )
                        if (
                            targetSizeDmaRequest.desiredWidthPx <= 0 ||
                                targetSizeDmaRequest.desiredHeightPx <= 0
                        ) {
                            return@run null
                        }
                        decodeTargetSizeDmaImage(
                                targetSizeDmaBytes,
                                targetSizeDmaRequest,
                                sourceKey,
                            )
                            ?.let { bitmap ->
                                cacheAndReturn(
                                    targetSizeDmaCacheKey.takeIf { publishToCache },
                                    bitmap,
                                    decodeSession,
                                    directContext,
                                    sessionPolicy = OhosImageCacheSessionPolicy.SessionIndependent,
                                )
                            }
                    }
            }
        }
        val targetSizeDmaBitmap = if (dispatchTargetSizeDecode) {
            withContext(Dispatchers.Default) { decodeTargetSizeDma() }
        } else {
            decodeTargetSizeDma()
        }
        if (targetSizeDmaBitmap != null) {
            return targetSizeDmaBitmap
        }
    }
    if (directContext == null) return null
    val dmaRequest = if (!targetSizeDecodeEnabled) {
        OhosNativeDmaDecodeRequest()
    } else if (useRawFile) {
        resolveNativeDmaDecodeRequestFromRawFile(
            rawFilePath = rawFilePath!!,
            controllerId = controllerId!!,
            targetWidthPx = targetWidthPx,
            targetHeightPx = targetHeightPx,
            contentScale = contentScale,
            decodeConfig = decodeConfig,
        )
    } else {
        resolveNativeDmaDecodeRequest(
            bytes = bytes,
            targetWidthPx = targetWidthPx,
            targetHeightPx = targetHeightPx,
            contentScale = contentScale,
            decodeConfig = decodeConfig,
        )
    }
    if (!(decodeConfig?.decodeOnBackgroundThread ?: OhosImageLoadConfig.decodeOnBackgroundThread)) {
        return tryLoadImageBitmapWithNativeDma(
            bytes = bytes,
            directContext = directContext,
            controllerId = controllerId,
            sourceKey = sourceKey,
            targetWidthPx = targetWidthPx,
            targetHeightPx = targetHeightPx,
            scaleKey = scaleKey,
            dmaRequest = dmaRequest,
            cacheKey = cacheWriteKey,
            rawFilePath = rawFilePath,
            decodeConfig = decodeConfig,
        )
    }
    val targetReady = targetSizeDecodeEnabled
    if (shouldSkipNativeDmaForSmallIntrinsic(
            bytes = bytes,
            rawFilePath = rawFilePath,
            controllerId = controllerId,
            useRawFile = useRawFile,
            sourceKey = sourceKey,
            scaleKey = scaleKey,
            targetReady = targetReady,
            decodeConfig = decodeConfig,
        )
    ) {
        return null
    }

    // Backend-agnostic entry. Correction (2026-10): in `both` builds the skia bridge *is*
    // registered
    // here too; what actually keeps fusion safe is that this whole DMA path is unreachable under
    // fusion (`tryLoadImageBitmapWithNativeDma` short-circuits on `directContext == null`), and
    // since
    // the P3 fix the skia registration itself is gated on the active backend (see
    // `registerSkiaStrategies`), so the bridge really is null under fusion-renderer.
    if ((decodeConfig?.nativeDmaEnabled ?: OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable)) {
        kLog.w(
            "ImageDecodeDiag:",
            "yuv_bridge_try source=$sourceKey mode=${if (useRawFile) "rawFile" else "bytes"} " +
                "yuvSwitch=${(decodeConfig?.yuvDecodeEnabled ?: OhosImageLoadConfig.useYuvDecodeWhenAvailable)} " +
                "bridgeBytes=${OhosImageDecodeYuvBridge.loadFromBytes != null} " +
                "bridgeRaw=${OhosImageDecodeYuvBridge.loadFromRawFilePath != null}",
        )
        val yuvBitmap =
            if (useRawFile) {
                // Prefer rawfile even when target size is not ready (full intrinsic decode).
                // Never feed EmptyEncodedBytes into kind/format sniffing.
                OhosImageDecodeYuvBridge.loadFromRawFilePath?.invoke(
                    rawFilePath!!,
                    controllerId!!,
                    directContext,
                    targetWidthPx,
                    targetHeightPx,
                    contentScale,
                    sourceKey,
                    decodeConfig,
                )
            } else if (bytes.isNotEmpty()) {
                OhosImageDecodeYuvBridge.loadFromBytes?.invoke(
                    bytes,
                    directContext,
                    targetWidthPx,
                    targetHeightPx,
                    contentScale,
                    sourceKey,
                    false,
                    decodeConfig,
                )
            } else {
                null
            }
        if (yuvBitmap != null) {
            kLog.w(
                "ImageDecodeDiag:",
                "yuv_bridge_hit source=$sourceKey size=${yuvBitmap.width}x${yuvBitmap.height}",
            )
            return cacheAndReturn(cacheWriteKey, yuvBitmap, decodeSession, directContext)
        }
        kLog.w("ImageDecodeDiag:", "yuv_bridge_miss source=$sourceKey")
    }

    var payload: OhosDmaNativeDecodePayload? = null
    return try {
        // Acquire ref-count *before* suspending into Dispatchers.Default so a concurrent
        // removeContext cannot release nativeMgr while the background decode is in flight.
        payload =
            if (useRawFile) {
                OhosAssetReader.withAcquiredNativeResourceManagerLeaseSuspend(controllerId!!) {
                    lease ->
                    OhosAssetReader.checkGeneration(lease, expectedManagerGeneration)
                    val nativeMgr = lease.manager
                    withContext(Dispatchers.Default) {
                        decodeNativeImagePhaseFromRawFile(
                            nativeResourceManager = nativeMgr,
                            rawFilePath = rawFilePath!!,
                            desiredWidthPx = dmaRequest.desiredWidthPx,
                            desiredHeightPx = dmaRequest.desiredHeightPx,
                            cropX = dmaRequest.cropX,
                            cropY = dmaRequest.cropY,
                            cropWidth = dmaRequest.cropWidth,
                            cropHeight = dmaRequest.cropHeight,
                        )
                    }
                }
            } else {
                withContext(Dispatchers.Default) {
                    decodeNativeImagePhase(
                        bytes = bytes,
                        desiredWidthPx = dmaRequest.desiredWidthPx,
                        desiredHeightPx = dmaRequest.desiredHeightPx,
                        cropX = dmaRequest.cropX,
                        cropY = dmaRequest.cropY,
                        cropWidth = dmaRequest.cropWidth,
                        cropHeight = dmaRequest.cropHeight,
                    )
                }
            }
                ?: run {
                    kLog.w("ImageDecodeDiag:", "dma_native_decode_null source=$sourceKey")
                    if (targetReady) {
                        kLog.w(
                            "ImageDecode:",
                            "dma_fallback source=$sourceKey reason=dma_native_decode_failed target=${targetWidthPx ?: -1}x${targetHeightPx ?: -1} scale=$scaleKey",
                        )
                    }
                    return null
                }
        val result =
            importNativeImagePayloadToBitmap(
                    directContext = directContext,
                    payload = payload,
                    controllerId = controllerId,
                )
                ?.let { cacheAndReturn(cacheWriteKey, it, decodeSession, directContext) }
        kLog.w(
            "ImageDecodeDiag:",
            "dma_payload_import_result source=$sourceKey success=${result != null} " +
                "size=${result?.width ?: -1}x${result?.height ?: -1}",
        )
        payload = null
        if (result != null) {
            logDmaDecodeSuccess(
                sourceKey = sourceKey,
                targetWidthPx = targetWidthPx,
                targetHeightPx = targetHeightPx,
                dmaRequest = dmaRequest,
                scaleKey = scaleKey,
            )
        } else if (targetReady) {
            kLog.w(
                "ImageDecode:",
                "dma_fallback source=$sourceKey reason=dma_import_failed target=${targetWidthPx ?: -1}x${targetHeightPx ?: -1} scale=$scaleKey",
            )
        }
        result
    } catch (e: CancellationException) {
        payload?.let { releaseNativeImageDecodePayload(it) }
        throw e
    }
}

/**
 * Decode via Skia [Codec] directly into a small [Bitmap] (JPEG-friendly subsampled decode).
 * [ContentScale.Crop] uses subsampled full-frame decode + center-crop raster (not full intrinsic).
 */
private fun tryDecodeImageBitmapWithSkiaCodec(
    bytes: ByteArray,
    targetWidthPx: Int,
    targetHeightPx: Int,
    contentScale: ContentScale?,
    sourceKey: String,
    scaleKey: String,
    decodeSession: OhosImageDecodeSessionKey,
    directContext: DirectContext?,
    decodeConfig: OhosImageDecodeConfigSnapshot? = null,
): ImageBitmap? {
    if (bytes.isEmpty()) return null
    // The OHOS codec can crash when sampling PNGs. Fusion also reports a codec format
    // outside Skiko's enum, so inspect the PNG signature before entering either codec.
    if (OhosImageDecodePolicy.isPng(bytes)) {
        kLog.d(
            "ImageDecode:",
            "path=png_codec_skip source=$sourceKey target=${targetWidthPx}x${targetHeightPx} reason=ohos_extplugin_png_unsafe",
        )
        return null
    }
    val data = try {
        Data.makeFromBytes(bytes)
    } catch (_: Throwable) {
        return null
    }
    val codec = try {
        Codec.makeFromData(data)
    } catch (_: Throwable) {
        data.close()
        return null
    }
    try {
        val srcW = codec.size.x
        val srcH = codec.size.y
        if (srcW <= 0 || srcH <= 0) return null
        val plan = buildDecodePlan(
            srcWidth = srcW,
            srcHeight = srcH,
            targetWidthPx = targetWidthPx,
            targetHeightPx = targetHeightPx,
            contentScale = contentScale,
            allowUpscale = false,
            decodeConfig = decodeConfig,
        )
        if (plan.mode != "target_decode") return null
        if (contentScale == ContentScale.Crop) {
            return tryDecodeCropWithSkiaCodecSubsample(
                codec = codec,
                srcW = srcW,
                srcH = srcH,
                targetWidthPx = targetWidthPx,
                targetHeightPx = targetHeightPx,
                plan = plan,
                sourceKey = sourceKey,
                scaleKey = scaleKey,
                decodeSession = decodeSession,
                directContext = directContext,
            )
        }
        val bitmap = decodeCodecWithSamplePlan(
            codec = codec,
            srcW = srcW,
            srcH = srcH,
            plan = plan,
            sourceKey = sourceKey,
            postSubsampleOut = plan.outWidth to plan.outHeight,
        ) ?: return null
        return try {
            kLog.d(
                "ImageDecode:",
                "path=skia_codec_scaled source=$sourceKey target=${targetWidthPx}x${targetHeightPx} scale=$scaleKey src=${srcW}x${srcH} out=${plan.outWidth}x${plan.outHeight} sample=${plan.sampleSize}",
            )
            // The Compose wrapper holds the same Bitmap. Keep it open for the caller to draw.
            bitmap.asComposeImageBitmap().reportDecodeSuccess(sourceKey, usedDma = false)
        } catch (error: Throwable) {
            // The caller did not receive the Bitmap, so release it here before rethrowing.
            bitmap.close()
            throw error
        }
    } finally {
        codec.close()
        data.close()
    }
}

private fun decodeCodecWithSamplePlan(
    codec: Codec,
    srcW: Int,
    srcH: Int,
    plan: DecodePlan,
    sourceKey: String,
    postSubsampleOut: Pair<Int, Int>?,
): Bitmap? {
    val sampleSize = plan.sampleSize.coerceAtLeast(1)
    val sampledW = maxOf(1, srcW / sampleSize)
    val sampledH = maxOf(1, srcH / sampleSize)
    val outW = postSubsampleOut?.first ?: sampledW
    val outH = postSubsampleOut?.second ?: sampledH

    fun readBitmap(width: Int, height: Int): Bitmap {
        val bitmap = Bitmap()
        try {
            bitmap.allocPixels(ImageInfo.makeN32(width, height, ColorAlphaType.PREMUL))
            codec.readPixels(bitmap)
            bitmap.setImmutable()
            return bitmap
        } catch (t: Throwable) {
            bitmap.close()
            throw t
        }
    }

    return try {
        when {
            sampleSize == 1 -> readBitmap(outW, outH)
            else -> {
                val intermediate = readBitmap(sampledW, sampledH)
                if (sampledW == outW && sampledH == outH) {
                    intermediate
                } else {
                    val output = Bitmap()
                    output.allocPixels(ImageInfo.makeN32(outW, outH, ColorAlphaType.PREMUL))
                    val intermediateImage = Image.makeFromBitmap(intermediate)
                    try {
                        val dstPixmap = output.peekPixels()
                            ?: run {
                                output.close()
                                return null
                            }
                        intermediateImage.scalePixels(dstPixmap, SamplingMode.LINEAR, true)
                        output.setImmutable()
                        output
                    } finally {
                        intermediateImage.close()
                        intermediate.close()
                    }
                }
            }
        }
    } catch (t: Throwable) {
        kLog.d(
            "ImageDecode:",
            "codec_sample_skip source=$sourceKey sample=$sampleSize sampled=${sampledW}x${sampledH} out=${outW}x${outH} reason=${t.message}",
        )
        null
    }
}

private fun tryDecodeCropWithSkiaCodecSubsample(
    codec: Codec,
    srcW: Int,
    srcH: Int,
    targetWidthPx: Int,
    targetHeightPx: Int,
    plan: DecodePlan,
    sourceKey: String,
    scaleKey: String,
    decodeSession: OhosImageDecodeSessionKey,
    directContext: DirectContext?,
): ImageBitmap? {
    val intermediate = decodeCodecWithSamplePlan(
        codec = codec,
        srcW = srcW,
        srcH = srcH,
        plan = plan,
        sourceKey = sourceKey,
        postSubsampleOut = null,
    ) ?: return null
    return try {
        val intermediateImage = Image.makeFromBitmap(intermediate)
        try {
            val cropped = tryBuildTargetSizedImage(
                sourceImage = intermediateImage,
                plan = plan,
                sourceKey = sourceKey,
                contentScale = ContentScale.Crop,
            ) ?: return null
            kLog.d(
                "ImageDecode:",
                "path=skia_codec_crop_scaled source=$sourceKey target=${targetWidthPx}x${targetHeightPx} scale=$scaleKey " +
                    "src=${srcW}x${srcH} intermediate=${intermediate.width}x${intermediate.height} out=${plan.outWidth}x${plan.outHeight} sample=${plan.sampleSize}",
            )
            wrapSkiaImageForDecodeSession(cropped, decodeSession, directContext)
        } finally {
            intermediateImage.close()
        }
    } catch (t: Throwable) {
        kLog.d("ImageDecode:", "codec_crop_skip source=$sourceKey reason=${t.message}")
        null
    } finally {
        intermediate.close()
    }
}

private fun tryBuildTargetSizedImage(
    sourceImage: Image,
    plan: DecodePlan,
    sourceKey: String,
    contentScale: ContentScale?,
): Image? {
    if (plan.mode != "target_decode") return null
    if (plan.outWidth <= 0 || plan.outHeight <= 0) return null
    return try {
        val surface = Surface.makeRasterN32Premul(plan.outWidth, plan.outHeight)
        try {
            val srcRect =
                when (contentScale) {
                    ContentScale.Crop ->
                        buildCenterCropSrcRect(
                            srcWidth = sourceImage.width,
                            srcHeight = sourceImage.height,
                            dstWidth = plan.outWidth,
                            dstHeight = plan.outHeight,
                        )
                    else ->
                        SkRect.makeXYWH(
                            0f,
                            0f,
                            sourceImage.width.toFloat(),
                            sourceImage.height.toFloat(),
                        )
                }
            val dstRect = SkRect.makeXYWH(0f, 0f, plan.outWidth.toFloat(), plan.outHeight.toFloat())
            surface.canvas.drawImageRect(sourceImage, srcRect, dstRect, SkPaint(), true)
            surface.makeImageSnapshot()
        } finally {
            surface.close()
        }
    } catch (t: Throwable) {
        kLog.w("ImageDecode:", "target_scale_fallback source=$sourceKey reason=${t.message}")
        null
    }
}

private fun buildCenterCropSrcRect(
    srcWidth: Int,
    srcHeight: Int,
    dstWidth: Int,
    dstHeight: Int,
): SkRect {
    if (srcWidth <= 0 || srcHeight <= 0 || dstWidth <= 0 || dstHeight <= 0) {
        return SkRect.makeXYWH(0f, 0f, srcWidth.toFloat(), srcHeight.toFloat())
    }
    val srcRatio = srcWidth.toFloat() / srcHeight.toFloat()
    val dstRatio = dstWidth.toFloat() / dstHeight.toFloat()
    return if (srcRatio > dstRatio) {
        val cropWidth = srcHeight * dstRatio
        val left = (srcWidth - cropWidth) / 2f
        SkRect.makeXYWH(left, 0f, cropWidth, srcHeight.toFloat())
    } else {
        val cropHeight = srcWidth / dstRatio
        val top = (srcHeight - cropHeight) / 2f
        SkRect.makeXYWH(0f, top, srcWidth.toFloat(), cropHeight)
    }
}

/** Center-crop source region in intrinsic pixel coordinates for native [SetCropRegion]. */
internal fun centerCropSourceRegionPx(
    srcWidth: Int,
    srcHeight: Int,
    dstWidth: Int,
    dstHeight: Int,
): IntArray? {
    if (srcWidth <= 0 || srcHeight <= 0 || dstWidth <= 0 || dstHeight <= 0) return null
    val rect = buildCenterCropSrcRect(srcWidth, srcHeight, dstWidth, dstHeight)
    val left = rect.left.toInt().coerceIn(0, srcWidth - 1)
    val top = rect.top.toInt().coerceIn(0, srcHeight - 1)
    val right = kotlin.math.ceil(rect.right).toInt().coerceIn(left + 1, srcWidth)
    val bottom = kotlin.math.ceil(rect.bottom).toInt().coerceIn(top + 1, srcHeight)
    return intArrayOf(left, top, right - left, bottom - top)
}

/**
 * Load a [Painter] from a HarmonyOS resource ID.
 *
 * @param resId The resource ID (e.g. $r('app.media.icon').id)
 * @return [Painter] used for drawing the loaded resource
 */
@Composable
fun painterResource(resId: Int): Painter = ohosPainterResource(resId)

@Composable
fun painterResource(
    resId: Int,
    targetWidthPx: Int? = null,
    targetHeightPx: Int? = null,
    contentScale: ContentScale? = null,
): Painter = ohosPainterResource(resId, targetWidthPx, targetHeightPx, contentScale)

/**
 * Load a [Painter] from a HarmonyOS resource path.
 *
 * @param path The path to the resource (e.g. "rawfile/image.png")
 * @return [Painter] used for drawing the loaded resource
 */
@Composable
fun painterResource(path: String): Painter = ohosPainterResource(path)

@Composable
fun painterResource(
    path: String,
    targetWidthPx: Int? = null,
    targetHeightPx: Int? = null,
    contentScale: ContentScale? = null,
): Painter = ohosPainterResource(path, targetWidthPx, targetHeightPx, contentScale)

/**
 * Load a [Painter] from a HarmonyOS resource ID.
 *
 * @param resId The resource ID (e.g. $r('app.media.icon').id)
 * @return [Painter] used for drawing the loaded resource
 */
@Composable
fun ohosPainterResource(resId: Int): Painter {
    return ohosPainterResource(
        resId = resId,
        targetWidthPx = null,
        targetHeightPx = null,
        contentScale = null,
    )
}

@Composable
fun ohosPainterResource(
    resId: Int,
    targetWidthPx: Int? = null,
    targetHeightPx: Int? = null,
    contentScale: ContentScale? = null,
): Painter {
    val skiaDirectContext = LocalOhosSkiaDirectContext.current
    val controllerId = LocalOhosComposeControllerId.current
    val skiaGeneration = LocalOhosSkiaDirectContextGeneration.current
    return rememberOhosResourcePainterBundle(
        cacheKey = "resId_$resId",
        explicitTargetWidthPx = targetWidthPx,
        explicitTargetHeightPx = targetHeightPx,
        contentScale = contentScale,
        skiaDirectContext = skiaDirectContext,
        skiaGeneration = skiaGeneration,
        controllerId = controllerId,
        encodedBytes = EmptyEncodedBytes,
        decodeOnlyWhenVisible = OhosImageLoadConfig.decodeOnlyWhenVisibleDefault,
        sourceKey = "resId_$resId",
        mediaResId = resId,
    ).painter
}

/**
 * Load a [Painter] from a HarmonyOS resource path. Supports raster image formats (e.g. PNG, JPEG).
 * For SVG, use the Compose resources library and [DrawableResource].
 *
 * @param path The path to the resource (e.g. "rawfile/image.png")
 * @return [Painter] used for drawing the loaded resource
 */
@Composable
fun ohosPainterResource(path: String): Painter {
    return rememberBitmapResource(path, null, null, null)
}

@Composable
fun ohosPainterResource(
    path: String,
    targetWidthPx: Int? = null,
    targetHeightPx: Int? = null,
    contentScale: ContentScale? = null,
): Painter {
    return rememberBitmapResource(path, targetWidthPx, targetHeightPx, contentScale)
}

@Composable
private fun rememberBitmapResource(
    path: String,
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    contentScale: ContentScale?,
): Painter {
    val skiaDirectContext = LocalOhosSkiaDirectContext.current
    val controllerId = LocalOhosComposeControllerId.current
    val skiaGeneration = LocalOhosSkiaDirectContextGeneration.current

    return rememberOhosResourcePainterBundle(
        cacheKey = "path_$path",
        explicitTargetWidthPx = targetWidthPx,
        explicitTargetHeightPx = targetHeightPx,
        contentScale = contentScale,
        skiaDirectContext = skiaDirectContext,
        skiaGeneration = skiaGeneration,
        controllerId = controllerId,
        encodedBytes = EmptyEncodedBytes,
        rawFilePath = path,
        decodeOnlyWhenVisible = OhosImageLoadConfig.decodeOnlyWhenVisibleDefault,
        sourceKey = "path_$path",
    ).painter
}

private class LoadToken { var value: Long = 0L }

@Composable
internal fun rememberOhosResourcePainterBundle(
    cacheKey: String,
    explicitTargetWidthPx: Int?,
    explicitTargetHeightPx: Int?,
    contentScale: ContentScale?,
    skiaDirectContext: DirectContext?,
    skiaGeneration: Int,
    controllerId: String,
    encodedBytes: ByteArray,
    sourceKey: String,
    rawFilePath: String? = null,
    mediaResId: Int? = null,
    decodeOnlyWhenVisible: Boolean = false,
    stableIntrinsicHint: Size? = null,
): OhosPainterResource {
    val decodeConfig = OhosImageLoadConfig.snapshot()
    val cacheSnapshot = OhosImageCache.snapshotForComposition()
    val managerGeneration = if (rawFilePath != null || mediaResId != null) {
        OhosAssetReader.generationForComposition(controllerId)
    } else 0L
    val resourceSourceKey = if (managerGeneration == 0L) sourceKey else "$sourceKey@rm$managerGeneration"
    val useAutoLayoutTarget =
        explicitTargetWidthPx == null &&
            explicitTargetHeightPx == null &&
            decodeConfig.autoLayoutTargetDecodeEnabled
    val decodeTarget = if (useAutoLayoutTarget || decodeOnlyWhenVisible) {
        rememberOhosImageDecodeTarget(decodeOnlyWhenVisible = decodeOnlyWhenVisible)
    } else {
        null
    }
    val autoTarget = decodeTarget.takeIf { useAutoLayoutTarget }
    val visibilityTarget = decodeTarget.takeIf { decodeOnlyWhenVisible }

    var cachedMediaBytesState by remember(mediaResId, controllerId, managerGeneration) {
        mutableStateOf<ByteArray?>(null)
    }
    // Header measure (capped) + deferred peek — same helper as session auto-target.
    val latestRawFilePath by rememberUpdatedState(rawFilePath)
    val latestEncodedBytes by rememberUpdatedState(encodedBytes)
    val intrinsicHint = rememberAutoTargetMeasureHint(
        enabled = useAutoLayoutTarget,
        peekKey = Triple(resourceSourceKey, controllerId, managerGeneration),
        stableIntrinsicHint = stableIntrinsicHint,
        peekEncodedSize = {
            peekOhosResourceEncodedSizeForMeasure(
                rawFilePath = latestRawFilePath,
                encodedBytes = latestEncodedBytes,
                controllerId = controllerId,
            )
        },
    )
    // Auto path: decode only after layout reports.
    val resolvedWidthPx = explicitTargetWidthPx ?: autoTarget?.widthPx
    val resolvedHeightPx = explicitTargetHeightPx ?: autoTarget?.heightPx
    val decodeWidthPx = if (useAutoLayoutTarget && resolvedWidthPx != null && resolvedWidthPx > 0) {
        bucketDecodeTargetPx(resolvedWidthPx, decodeConfig.decodeSizeBucketPx)
    } else {
        resolvedWidthPx
    }
    val decodeHeightPx = if (useAutoLayoutTarget && resolvedHeightPx != null && resolvedHeightPx > 0) {
        bucketDecodeTargetPx(resolvedHeightPx, decodeConfig.decodeSizeBucketPx)
    } else {
        resolvedHeightPx
    }
    val targetReady =
        resolveTargetSizeState(decodeWidthPx, decodeHeightPx) == TargetSizeState.READY
    val skiaSession = remember(controllerId) {
        OhosSkiaDirectContextRegistry.sessionFor(controllerId)
    }
    val eglReadyForDecode by skiaSession.eglReadyState

    // Session-bound wrapper handles `@gen` drift via draw gate + async reload (no remember reset
    // here).
    var imageBitmap by remember(cacheKey) { mutableStateOf<ImageBitmap?>(null) }

    var isLoading by remember(cacheKey) { mutableStateOf(false) }
    val loadToken = remember(cacheKey) { LoadToken() }
    val shouldDecode = shouldStartOhosResourceDecode(
        useAutoLayoutTarget = useAutoLayoutTarget,
        targetReady = targetReady,
        visibilityTarget = visibilityTarget,
    )

    // Function-level copy of the decode L2 key so the DisposableEffect below can evict the entry
    // the
    // decode published (same inputs as the in-effect decodedCacheKey).
    val l2DecodeSession = remember(controllerId, skiaDirectContext) {
        resolveOhosImageDecodeSessionKey(controllerId, skiaDirectContext)
    }
    val l2CacheEnabled = cacheSnapshot.isEnabled
    val l2CacheKey = remember(
        resourceSourceKey,
        l2DecodeSession,
        decodeWidthPx,
        decodeHeightPx,
        contentScale,
        decodeConfig,
        l2CacheEnabled,
    ) {
        if (!l2CacheEnabled) return@remember null
        buildSessionAwareDecodedBitmapCacheKey(
            sourceKey = resourceSourceKey,
            cacheOwnerKey = l2DecodeSession.cacheOwnerKey,
            targetWidthPx = decodeWidthPx,
            targetHeightPx = decodeHeightPx,
            contentScale = contentScale,
            targetSizeDecodeEnabled = resolveTargetSizeDecodeEnabled(
                decodeWidthPx,
                decodeHeightPx,
                decodeConfig.targetSizeDecodeEnabled,
            ),
            directContextGeneration = l2DecodeSession.generation,
            decodeConfig = decodeConfig,
            bucketStepPx = decodeConfig.decodeSizeBucketPx,
        )
    }
    // Track the latest key without restarting the DisposableEffect on every @gen / target change.
    val latestL2CacheKey by rememberUpdatedState(l2CacheKey)
    val ownedPainterDisplayBitmap = remember(cacheKey) { arrayOfNulls<ImageBitmap>(1) }

    DisposableEffect(cacheKey) {
        val slot = ownedPainterDisplayBitmap
        onDispose {
            if (OhosImageLoadConfig.evictL2OnPainterDispose) {
                latestL2CacheKey?.let { OhosImageCache.evict(it) }
            } else {
                latestL2CacheKey?.let { OhosImageCache.markDisposed(it) }
            }
            releaseDecodedImageBitmapFromComposition(slot[0])
            slot[0] = null
        }
    }

    LaunchedEffect(
        cacheKey,
        skiaDirectContext,
        controllerId,
        eglReadyForDecode,
        decodeWidthPx,
        decodeHeightPx,
        contentScale,
        shouldDecode,
        visibilityTarget?.visibleForDecode,
        skiaGeneration,
        managerGeneration,
        decodeConfig,
        cacheSnapshot.configurationGeneration,
    ) {
        val myToken = ++loadToken.value
        if (!shouldDecode) {
            val prev = ownedPainterDisplayBitmap[0]
            ownedPainterDisplayBitmap[0] = null
            releaseDecodedImageBitmapFromComposition(prev)
            imageBitmap = null
            if (loadToken.value == myToken) {
                isLoading = false
            }
            return@LaunchedEffect
        }
        isLoading = true
        try {
            val decodedBitmap =
                try {
                    val decodeSession =
                        resolveOhosImageDecodeSessionKey(controllerId, skiaDirectContext)
                    val sessionBinding = gpuSessionBindingForDecodeSession(decodeSession)
                    // Prefer path/id reload recipes; only pin non-empty bytes as last resort.
                    val reloadBytes =
                        encodedBytes.takeIf {
                            rawFilePath == null && mediaResId == null && it.isNotEmpty()
                        }
                    val reloadContext =
                        buildOhosImageReloadContext(
                            sourceKey = resourceSourceKey,
                            targetWidthPx = decodeWidthPx,
                            targetHeightPx = decodeHeightPx,
                            contentScale = contentScale,
                            enableTargetSizeDecodeOverride = decodeConfig.targetSizeDecodeEnabled,
                            tryNativeDma = true,
                            trySkia = true,
                            controllerId = controllerId,
                            rawFilePath = rawFilePath,
                            mediaResId = mediaResId,
                            bytes = reloadBytes,
                        )
                    val targetSizeDecodeEnabled =
                        resolveTargetSizeDecodeEnabled(
                            decodeWidthPx,
                            decodeHeightPx,
                            decodeConfig.targetSizeDecodeEnabled,
                        )
                    val decodedCacheKey =
                        if (cacheSnapshot.isEnabled) {
                            buildSessionAwareDecodedBitmapCacheKey(
                                sourceKey = resourceSourceKey,
                                cacheOwnerKey = decodeSession.cacheOwnerKey,
                                targetWidthPx = decodeWidthPx,
                                targetHeightPx = decodeHeightPx,
                                contentScale = contentScale,
                                targetSizeDecodeEnabled = targetSizeDecodeEnabled,
                                // Bind the key to the resolved session generation (not the
                                // Composition
                                // snapshot) so it matches what the decode phases use.
                                directContextGeneration = decodeSession.generation,
                                decodeConfig = decodeConfig,
                                bucketStepPx = decodeConfig.decodeSizeBucketPx,
                            )
                        } else {
                            null
                        }
                    // Merge overlapping decodes for the same fully-resolved output. Only the
                    // elected
                    // producer materializes bytes and runs the decode pipeline; concurrent callers
                    // await the shared result instead of decoding again.
                    val flightKey =
                        OhosPainterDecodeFlightKey(
                            sourceKey = resourceSourceKey,
                            sourceKind =
                                when {
                                    rawFilePath != null -> "raw_file"
                                    mediaResId != null -> "media_resource"
                                    else -> "encoded_bytes"
                                },
                            cacheOwnerKey = decodeSession.cacheOwnerKey,
                            directContextGeneration = decodeSession.generation,
                            hasDirectContext = skiaDirectContext != null,
                            targetWidthPx = decodeWidthPx,
                            targetHeightPx = decodeHeightPx,
                            contentScaleKey = contentScaleCacheKey(contentScale),
                            targetSizeDecodeEnabled = targetSizeDecodeEnabled,
                            nativeDmaEnabled = decodeConfig.nativeDmaEnabled,
                            skiaEncodedNoCopyEnabled = decodeConfig.skiaEncodedNoCopyEnabled,
                            nativeRawFileEnabled = decodeConfig.nativeRawFileEnabled,
                            skipNativeDmaForSmallIntrinsic =
                                decodeConfig.skipNativeDmaForSmallIntrinsic,
                            minNativeDmaDimensionPx = decodeConfig.minNativeDmaDimensionPx,
                            dmaSkipFirstWhenTargetToSrcMaxAxisRatio =
                                decodeConfig.dmaSkipFirstWhenTargetToSrcMaxAxisRatio,
                            decodeSizeBucketPx = decodeConfig.decodeSizeBucketPx,
                            cacheEpoch = cacheSnapshot.epoch,
                            decodeConfig = decodeConfig,
                        )
                    OhosPainterDecodeFlightRegistry.decodeOnce(flightKey) {
                        maybeGetCachedNoCopyImageBitmap(
                                cacheKey = decodedCacheKey,
                                decodeSession = decodeSession,
                                directContext = skiaDirectContext,
                                sessionBinding = sessionBinding,
                                reloadContext = reloadContext,
                                sessionPolicy = OhosImageCacheSessionPolicy.InferFromBitmap,
                            )
                            ?.let {
                                return@decodeOnce it
                            }

                        // Preserve packaged resources as handles when the active renderer supports
                        // them; materialize compatibility bytes only inside the elected producer.
                        val preparedBytes =
                            when {
                                encodedBytes.isNotEmpty() -> encodedBytes
                                !rawFilePath.isNullOrEmpty() &&
                                    canUseResourceImageDecode(decodeConfig = decodeConfig) &&
                                    controllerId.isNotEmpty() -> EmptyEncodedBytes
                                !rawFilePath.isNullOrEmpty() &&
                                    canUseNativeRawFileImageSource(
                                        rawFilePath,
                                        controllerId,
                                        decodeConfig = decodeConfig,
                                    ) &&
                                    decodeConfig.nativeDmaEnabled -> EmptyEncodedBytes
                                !rawFilePath.isNullOrEmpty() ->
                                    withContext(Dispatchers.Default) {
                                        OhosAssetReader.read(
                                            rawFilePath,
                                            controllerId,
                                            managerGeneration,
                                        )
                                    }
                                mediaResId != null &&
                                    canUseResourceImageDecode(decodeConfig = decodeConfig) &&
                                    controllerId.isNotEmpty() -> EmptyEncodedBytes
                                mediaResId != null -> {
                                    val cached = cachedMediaBytesState
                                    if (cached != null) {
                                        cached
                                    } else {
                                        resolveEncodedBytesForSkiaFallback(
                                                encodedBytes = encodedBytes,
                                                rawFilePath = rawFilePath,
                                                controllerId = controllerId,
                                                mediaResId = mediaResId,
                                                sourceKey = resourceSourceKey,
                                                expectedManagerGeneration =
                                                    managerGeneration.takeIf { it != 0L },
                                            )
                                            .also { cachedMediaBytesState = it }
                                    }
                                }
                                else ->
                                    resolveEncodedBytesForSkiaFallback(
                                        encodedBytes = encodedBytes,
                                        rawFilePath = rawFilePath,
                                        controllerId = controllerId,
                                        mediaResId = mediaResId,
                                        sourceKey = resourceSourceKey,
                                        expectedManagerGeneration =
                                            managerGeneration.takeIf { it != 0L },
                                    )
                            }
                        var mediaFallbackBytes: ByteArray? = null
                        suspend fun resolveMediaFallbackBytes(): ByteArray {
                            mediaFallbackBytes?.let {
                                return it
                            }
                            return withContext(MainDispatcherFactory.getDispatcher()) {
                                    resolveEncodedBytesForSkiaFallback(
                                        encodedBytes = preparedBytes,
                                        rawFilePath = rawFilePath,
                                        controllerId = controllerId,
                                        mediaResId = mediaResId,
                                        sourceKey = resourceSourceKey,
                                        expectedManagerGeneration =
                                            managerGeneration.takeIf { it != 0L },
                                    )
                                }
                                .also {
                                    mediaFallbackBytes = it
                                    cachedMediaBytesState = it
                                }
                        }
                        val decoded =
                            runOhosImageDecodeLoad(
                                directContext = skiaDirectContext,
                                sourceKey = resourceSourceKey,
                                loadResource = {
                                    loadResourceImagePhase(
                                        directContext = skiaDirectContext,
                                        controllerId = controllerId,
                                        sourceKey = resourceSourceKey,
                                        targetWidthPx = decodeWidthPx,
                                        targetHeightPx = decodeHeightPx,
                                        contentScale = contentScale,
                                        cacheKey = decodedCacheKey,
                                        rawFilePath = rawFilePath,
                                        mediaResId = mediaResId,
                                        decodeConfig = decodeConfig,
                                        expectedManagerGeneration =
                                            managerGeneration.takeIf { it != 0L },
                                    )
                                },
                                loadDma = {
                                    loadImageBitmapDmaPhase(
                                        bytes =
                                            if (preparedBytes.isEmpty() && mediaResId != null) {
                                                resolveMediaFallbackBytes()
                                            } else {
                                                preparedBytes
                                            },
                                        directContext = skiaDirectContext,
                                        controllerId = controllerId,
                                        sourceKey = resourceSourceKey,
                                        targetWidthPx = decodeWidthPx,
                                        targetHeightPx = decodeHeightPx,
                                        contentScale = contentScale,
                                        cacheKey = decodedCacheKey,
                                        rawFilePath = rawFilePath,
                                        decodeConfig = decodeConfig,
                                        expectedManagerGeneration =
                                            managerGeneration.takeIf { it != 0L },
                                        cacheEpoch = cacheSnapshot.epoch,
                                    )
                                },
                                loadSkia = {
                                    val finalBytes =
                                        if (preparedBytes.isEmpty() && mediaResId != null) {
                                            resolveMediaFallbackBytes()
                                        } else if (preparedBytes.isEmpty()) {
                                            resolveEncodedBytesForSkiaFallback(
                                                encodedBytes = preparedBytes,
                                                rawFilePath = rawFilePath,
                                                controllerId = controllerId,
                                                mediaResId = mediaResId,
                                                sourceKey = resourceSourceKey,
                                                expectedManagerGeneration =
                                                    managerGeneration.takeIf { it != 0L },
                                            )
                                        } else {
                                            preparedBytes
                                        }
                                    if (finalBytes.isEmpty()) {
                                        kLog.e(
                                            "OhosImageDecode: Skia fallback missing input source [key=$sourceKey]"
                                        )
                                        throw IllegalStateException(
                                            "Skia fallback missing input source"
                                        )
                                    }
                                    loadImageBitmapInternal(
                                        bytes = finalBytes, // Avoid repeated readings
                                        rawFilePath = rawFilePath,
                                        directContext = skiaDirectContext,
                                        targetWidthPx = decodeWidthPx,
                                        targetHeightPx = decodeHeightPx,
                                        sourceKey = resourceSourceKey,
                                        contentScale = contentScale,
                                        controllerId = controllerId,
                                        tryNativeDma = false,
                                        trySkia = true,
                                        skipSessionWrap = true,
                                        decodeConfig = decodeConfig,
                                        allowCpuFallbackWithoutContext = true,
                                    )
                                },
                                decodeConfig = decodeConfig,
                            )
                        val wrapped =
                            finishLoadWithSessionWrap(
                                decoded,
                                sessionBinding,
                                reloadContext,
                                skipSessionWrap = skiaDirectContext == null,
                            )
                        if (wrapped != null) {
                            ensureActive()
                        }
                        wrapped
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    androidx.compose.ui.graphics.kLog.e(
                        "Failed to load ohos resource $cacheKey: ${e.message}"
                    )
                    ImageBitmap(1, 1)
                }
            try {
                ensureActive()
            } catch (e: CancellationException) {
                abandonUnconsumedDecodedImageBitmap(decodedBitmap)
                throw e
            }
            if (loadToken.value != myToken) {
                abandonUnconsumedDecodedImageBitmap(decodedBitmap)
                return@LaunchedEffect
            }
            val prev = ownedPainterDisplayBitmap[0]
            // Plain no-copy pins are counted: re-adopting the same L2 instance would never unpin.
            if (prev !== decodedBitmap) {
                ownedPainterDisplayBitmap[0] = decodedBitmap
                adoptDecodedImageBitmapForComposition(decodedBitmap)
                releaseDecodedImageBitmapFromComposition(prev)
            }
            imageBitmap = decodedBitmap
        } finally {
            // Always clear loading flag only if this coroutine owns the current loadToken,
            // preventing race conditions on restart/cancel.
            if (loadToken.value == myToken) {
                isLoading = false
            }
        }
    }

    val emptyPlaceholder = remember(cacheKey) { ImageBitmap(1, 1) }
    val painter = if (autoTarget != null) {
        remember(cacheKey, imageBitmap, autoTarget, intrinsicHint, isLoading) {
            OhosAutoTargetPainter(
                decodeTarget = autoTarget,
                bitmap = imageBitmap,
                intrinsicHint = intrinsicHint,
                // Keep measure aspect stable after decode (header or caller hint).
                preferIntrinsicHintAfterDecode = intrinsicHint != null,
            )
        }
    } else {
        remember(cacheKey, imageBitmap) {
            BitmapPainter(imageBitmap ?: emptyPlaceholder)
        }
    }

    val modifier =
        remember(painter, decodeOnlyWhenVisible, visibilityTarget, useAutoLayoutTarget) {
            when {
                useAutoLayoutTarget -> buildOhosAutoDecodeModifier(painter, decodeOnlyWhenVisible)
                // Explicit target + visibility gate (e.g. rememberOhosLazyListImage): report
                // visibility
                // through the same target even when there is no auto layout target.
                visibilityTarget != null -> Modifier.ohosDecodeWhenVisible(visibilityTarget)
                else -> Modifier
            }
        }
    return OhosPainterResource(painter = painter, modifier = modifier, isLoading = isLoading)
}

/** Validated cache read used by the stable Compose-resource painter. */
internal fun getCachedOhosComposeResourceImage(
    cacheKey: String,
    decodeSession: OhosImageDecodeSessionKey,
    directContext: DirectContext?,
): ImageBitmap? = maybeGetCachedNoCopyImageBitmap(
    cacheKey = cacheKey,
    decodeSession = decodeSession,
    directContext = directContext,
    sessionPolicy = OhosImageCacheSessionPolicy.InferFromBitmap,
)

/**
 * Decode only: the call-site producer owns cancellation checking and epoch-aware publication. Keep
 * packaged-resource/native/Skia routing, limiter placement and GPU import dispatch unchanged.
 */
internal suspend fun loadOhosComposeResourceImage(
    path: String,
    controllerId: String,
    expectedManagerGeneration: Long,
    decodeConfig: OhosImageDecodeConfigSnapshot,
    cacheKey: String,
    sourceKey: String,
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    contentScale: ContentScale?,
    directContext: DirectContext?,
    decodeSession: OhosImageDecodeSessionKey,
    cacheEpoch: Long,
): ImageBitmap =
    OhosAssetReader.withAcquiredNativeResourceManagerLeaseSuspend(controllerId) { lease ->
        OhosAssetReader.checkGeneration(lease, expectedManagerGeneration)
        val flightKey =
            OhosPainterDecodeFlightKey(
                sourceKey = cacheKey,
                sourceKind = "compose_resource",
                cacheOwnerKey = decodeSession.cacheOwnerKey,
                directContextGeneration = decodeSession.generation,
                hasDirectContext = directContext != null,
                targetWidthPx = targetWidthPx,
                targetHeightPx = targetHeightPx,
                contentScaleKey = contentScaleCacheKey(contentScale),
                targetSizeDecodeEnabled = decodeConfig.targetSizeDecodeEnabled,
                nativeDmaEnabled = decodeConfig.nativeDmaEnabled,
                skiaEncodedNoCopyEnabled = decodeConfig.skiaEncodedNoCopyEnabled,
                nativeRawFileEnabled = decodeConfig.nativeRawFileEnabled,
                skipNativeDmaForSmallIntrinsic = decodeConfig.skipNativeDmaForSmallIntrinsic,
                minNativeDmaDimensionPx = decodeConfig.minNativeDmaDimensionPx,
                dmaSkipFirstWhenTargetToSrcMaxAxisRatio =
                    decodeConfig.dmaSkipFirstWhenTargetToSrcMaxAxisRatio,
                decodeSizeBucketPx = decodeConfig.decodeSizeBucketPx,
                cacheEpoch = cacheEpoch,
                decodeConfig = decodeConfig,
            )
        OhosPainterDecodeFlightRegistry.decodeOnce(flightKey) {
            getCachedOhosComposeResourceImage(cacheKey, decodeSession, directContext)?.let {
                return@decodeOnce it
            }
            var encodedBytes: ByteArray? = null
            fun bytes(): ByteArray =
                encodedBytes
                    ?: OhosAssetReader.read(path, controllerId, expectedManagerGeneration).also {
                        encodedBytes = it
                    }
            val decoded =
                runOhosImageDecodeLoad(
                    directContext = directContext,
                    sourceKey = sourceKey,
                    decodeConfig = decodeConfig,
                    loadResource = {
                        loadResourceImagePhase(
                            directContext = directContext,
                            controllerId = controllerId,
                            sourceKey = sourceKey,
                            targetWidthPx = targetWidthPx,
                            targetHeightPx = targetHeightPx,
                            contentScale = contentScale,
                            cacheKey = cacheKey,
                            rawFilePath = path,
                            decodeConfig = decodeConfig,
                            publishToCache = false,
                            expectedManagerGeneration = expectedManagerGeneration,
                        )
                    },
                    loadDma = {
                        loadImageBitmapDmaPhase(
                            bytes =
                                if (decodeConfig.nativeRawFileEnabled) EmptyEncodedBytes
                                else bytes(),
                            directContext = directContext,
                            controllerId = controllerId,
                            sourceKey = cacheKey,
                            targetWidthPx = targetWidthPx,
                            targetHeightPx = targetHeightPx,
                            contentScale = contentScale,
                            cacheKey = cacheKey,
                            rawFilePath = path,
                            decodeConfig = decodeConfig,
                            publishToCache = false,
                            expectedManagerGeneration = expectedManagerGeneration,
                            cacheEpoch = cacheEpoch,
                        )
                    },
                    loadSkia = {
                        loadImageBitmapInternal(
                            bytes = bytes(),
                            directContext = directContext,
                            targetWidthPx = targetWidthPx,
                            targetHeightPx = targetHeightPx,
                            sourceKey = sourceKey,
                            contentScale = contentScale,
                            controllerId = controllerId,
                            tryNativeDma = false,
                            skipSessionWrap = true,
                            decodeConfig = decodeConfig,
                            publishToCache = false,
                            allowCpuFallbackWithoutContext = true,
                        ) ?: throwIllegalImageDecodeFailure(sourceKey)
                    },
                )
            if (resolveOhosImageDecodeSessionKey(controllerId, directContext) != decodeSession) {
                throw CancellationException("Image decode graphics session changed")
            }
            finishLoadWithSessionWrap(
                decoded,
                gpuSessionBindingForDecodeSession(decodeSession),
                buildOhosImageReloadContext(
                    sourceKey = sourceKey,
                    targetWidthPx = targetWidthPx,
                    targetHeightPx = targetHeightPx,
                    contentScale = contentScale,
                    enableTargetSizeDecodeOverride = decodeConfig.targetSizeDecodeEnabled,
                    tryNativeDma = decodeConfig.nativeDmaEnabled,
                    trySkia = true,
                    controllerId = controllerId,
                    rawFilePath = path,
                ),
                skipSessionWrap = directContext == null,
            )
        } ?: throwIllegalImageDecodeFailure(sourceKey)
    }

/** Source pressure fallback: decode through presentation has no coroutine suspension point. */
internal fun loadOhosComposeResourceImageSync(
    path: String,
    controllerId: String,
    expectedManagerGeneration: Long,
    decodeConfig: OhosImageDecodeConfigSnapshot,
    cacheKey: String,
    sourceKey: String,
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    contentScale: ContentScale?,
    directContext: DirectContext?,
    decodeSession: OhosImageDecodeSessionKey,
): ImageBitmap =
    OhosAssetReader.withAcquiredNativeResourceManagerLease(controllerId) { lease ->
        OhosAssetReader.checkGeneration(lease, expectedManagerGeneration)
        getCachedOhosComposeResourceImage(cacheKey, decodeSession, directContext)?.let {
            return@withAcquiredNativeResourceManagerLease it
        }
        val contentScaleMode = resolveTargetSizeContentScaleMode(contentScale)
        val targetReady =
            decodeConfig.targetSizeDecodeEnabled &&
                resolveTargetSizeState(targetWidthPx, targetHeightPx) == TargetSizeState.READY
        val resourceBitmap =
            if (canUseResourceImageDecode(decodeConfig)) {
                decodePackagedResourceImage(
                    source =
                        OhosResourceImageSource.RawFile(
                            lease.manager,
                            OhosAssetReader.normalizeRawFilePath(path),
                        ),
                    request =
                        OhosResourceImageDecodeRequest(
                            targetWidthPx =
                                targetWidthPx.takeIf { targetReady && contentScaleMode != null },
                            targetHeightPx =
                                targetHeightPx.takeIf { targetReady && contentScaleMode != null },
                            contentScaleMode =
                                contentScaleMode ?: OhosTargetSizeContentScaleMode.Default,
                            decodeSizeBucketPx = decodeConfig.decodeSizeBucketPx,
                        ),
                    sourceKey = sourceKey,
                )
            } else null
        // The source synchronous fallback deliberately supplies no GPU context: CPU decode cannot
        // depend on a Main/Default hop, and the returned bitmap is independent of EGL lifetime.
        resourceBitmap
            ?: loadImageBitmapInternal(
                bytes = OhosAssetReader.read(path, controllerId, expectedManagerGeneration),
                directContext = null,
                targetWidthPx = targetWidthPx,
                targetHeightPx = targetHeightPx,
                sourceKey = sourceKey,
                contentScale = contentScale,
                controllerId = controllerId,
                tryNativeDma = decodeConfig.nativeDmaEnabled,
                skipSessionWrap = true,
                decodeConfig = decodeConfig,
                publishToCache = false,
                allowCpuFallbackWithoutContext = true,
            )
            ?: throwIllegalImageDecodeFailure(sourceKey)
    }

internal suspend fun runOhosImageDecodeLoad(
    directContext: DirectContext?,
    loadDma: suspend () -> ImageBitmap?,
    loadSkia: suspend () -> ImageBitmap?,
    sourceKey: String = "",
    loadResource: (suspend () -> ImageBitmap?)? = null,
    decodeConfig: OhosImageDecodeConfigSnapshot? = null,
): ImageBitmap {
    val resourceResult = loadResource?.let { load ->
        withContext(MainDispatcherFactory.getDispatcher()) { load() }
    }
    if (resourceResult != null) return resourceResult
    // DMA EGL import must run on Main; Skia CPU decode can run on Default even when
    // [decodeOnBackgroundThread] is false (session-bound reload batches must not block Main).
    val dmaResult = withContext(MainDispatcherFactory.getDispatcher()) { loadDma() }
    if (dmaResult != null) return dmaResult
    val dmaExpected =
        (decodeConfig?.nativeDmaEnabled ?: OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable) &&
            directContext != null
    if (dmaExpected) {
        kLog.d(
            "OhosImageDecode: DMA phase returned null (skipped or fallback), using Skia CPU decode [key=$sourceKey]"
        )
    }
    return withContext(Dispatchers.Default) { loadSkia() } ?: ImageBitmap(1, 1)
}
