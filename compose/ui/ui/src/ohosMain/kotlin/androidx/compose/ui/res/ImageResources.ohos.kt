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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.platformLockObject
import androidx.compose.runtime.synchronized
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.OhosNativeDmaDecodeRequest
import androidx.compose.ui.graphics.OhosResourceImageDecodeRequest
import androidx.compose.ui.graphics.OhosResourceImageSource
import androidx.compose.ui.graphics.OhosTargetSizeContentScaleMode
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.decodeImageBitmapWithNativeDma
import androidx.compose.ui.graphics.decodeImageBitmapWithTargetSizeDma
import androidx.compose.ui.graphics.decodeResourceImage
import androidx.compose.ui.graphics.decodeToImageBitmap
import androidx.compose.ui.graphics.isOhosResourceImageDecodeInstalled
import androidx.compose.ui.graphics.isOhosTargetSizeDmaDecodeInstalled
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmapNoCopy
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.napi.JsEnv
import androidx.compose.ui.napi.JsObject
import androidx.compose.ui.platform.LowMemoryMonitor
import androidx.compose.ui.platform.OnLowMemoryCallback
import androidx.compose.ui.res.internal.OhosAssetReader
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.Data
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Paint as SkPaint
import org.jetbrains.skia.Rect as SkRect
import org.jetbrains.skia.Surface

/**
 * OHOS 资源图片加载策略（[painterResource] / [loadImageBitmap] 等）。
 *
 * 资源字节通常来自 [OhosAssetReader]（rawfile 等），与 Compose Multiplatform 的 `ResourceReader` 宿主侧用法对齐。
 */
object OhosImageLoadConfig {
    /** 若为 true，栅格图优先走 `Image.makeFromEncoded` 解码路径； 解码失败时回退到 [ByteArray.decodeToImageBitmap]。 */
    var useSkiaEncodedNoCopy: Boolean = true

    /**
     * 若为 true，且 [loadImageBitmap] 传入非空的 [DirectContext]（通常来自 [LocalOhosSkiaDirectContext]），
     * 则尝试「OH DMA 解码 + `Image.makeFromOhosSurfaceBuffer`」；失败时回退到 Skia 软解路径。
     */
    var useNativeDmaDecodeWhenAvailable: Boolean = true

    /**
     * Enables the static-bitmap bridge used by Compose Resources painterResource on OHOS.
     * Unsupported requests continue through the existing byte-read path.
     */
    var useComposeResourcePainterFastPath: Boolean = true

    /**
     * Size bucket step (px) for decoded bitmap cache key. Keep this value small enough to avoid
     * visible quality mismatch, and large enough to avoid cache fragmentation.
     */
    var decodeSizeBucketPx: Int = 16

    /**
     * Global default for [rememberOhosPainterResource] visibility gating.
     * [rememberOhosLazyListImage] always enables visibility gating for each item.
     */
    var decodeOnlyWhenVisibleDefault: Boolean = false

    /** Decode resource images away from the UI thread when the selected path is thread-safe. */
    var decodeOnBackgroundThread: Boolean = true

    /**
     * When true and [loadImageBitmap] receives positive target sizes, prefer Skia [Codec] scaled
     * decode (subsampling-style decode to a small [Bitmap]) when possible; otherwise fall back to
     * [Image.makeFromEncoded] plus raster scale. [ContentScale.Crop] still uses the raster path for
     * correct center-crop.
     */
    var enableTargetSizeDecodeExperimental: Boolean = true

    /**
     * When [enableTargetSizeDecodeExperimental] is on, target px are known, and [useSkiaEncodedNoCopy]
     * is true, [loadImageBitmap] peeks intrinsic size via [Codec]. If **both**
     * `targetWidthPx <= srcW * ratio` and `targetHeightPx <= srcH * ratio`, DMA is **skipped first**
     * so a tiny view does not pay for a full native buffer decode; Skia Codec / raster downscale runs
     * instead. If **both** `targetWidthPx >= srcW` and `targetHeightPx >= srcH`, DMA is still tried
     * first (shared-buffer / no-copy path). Middle cases keep **DMA first** when enabled.
     * Set to `0f` or less to disable this branch (always attempt DMA first like before).
     */
    var dmaSkipFirstWhenTargetToSrcMaxAxisRatio: Float = 0.2f
}

/** Immutable decode configuration captured when one image request is created. */
internal data class OhosImageDecodeConfigSnapshot(
    val targetSizeDecodeEnabled: Boolean,
    val nativeDmaEnabled: Boolean,
    val skiaEncodedNoCopyEnabled: Boolean,
    val decodeOnBackgroundThread: Boolean,
    val dmaSkipFirstWhenTargetToSrcMaxAxisRatio: Float,
    val decodeSizeBucketPx: Int,
)

internal fun OhosImageLoadConfig.snapshot(): OhosImageDecodeConfigSnapshot =
    OhosImageDecodeConfigSnapshot(
        targetSizeDecodeEnabled = enableTargetSizeDecodeExperimental,
        nativeDmaEnabled = useNativeDmaDecodeWhenAvailable,
        skiaEncodedNoCopyEnabled = useSkiaEncodedNoCopy,
        decodeOnBackgroundThread = decodeOnBackgroundThread,
        dmaSkipFirstWhenTargetToSrcMaxAxisRatio = dmaSkipFirstWhenTargetToSrcMaxAxisRatio,
        decodeSizeBucketPx = decodeSizeBucketPx,
    )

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

internal data class SizeBucket(
    val bucketWidth: Int,
    val bucketHeight: Int,
)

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

internal fun buildDecodedBitmapCacheKey(
    sourceKey: String,
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    contentScale: ContentScale?,
    bucketStepPx: Int = OhosImageLoadConfig.decodeSizeBucketPx,
    decodeConfig: OhosImageDecodeConfigSnapshot? = null,
): String {
    // Scheduling does not affect the cached pixels. Decoder/storage choices do.
    val source =
        if (decodeConfig == null) sourceKey
        else
            "$sourceKey@target=${decodeConfig.targetSizeDecodeEnabled}" +
                "@dma=${decodeConfig.nativeDmaEnabled}@noCopy=${decodeConfig.skiaEncodedNoCopyEnabled}" +
                "@ratio=${decodeConfig.dmaSkipFirstWhenTargetToSrcMaxAxisRatio}"
    if (resolveTargetSizeState(targetWidthPx, targetHeightPx) != TargetSizeState.READY) {
        return source
    }
    val safeStep = if (bucketStepPx > 0) bucketStepPx else 16
    val bucket = SizeBucket(
        bucketWidth = ceilToBucket(targetWidthPx!!, safeStep),
        bucketHeight = ceilToBucket(targetHeightPx!!, safeStep),
    )
    return "$source@w${bucket.bucketWidth}h${bucket.bucketHeight}@cs${contentScaleCacheKey(contentScale)}"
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
    val outWidth = if (forceExactTargetOutput) targetWidthPx else sampledWidth
    val outHeight = if (forceExactTargetOutput) targetHeightPx else sampledHeight
    return DecodePlan(outWidth, outHeight, sampleSize, "target_decode", "ok")
}

private fun resolveRequestedDecodeSize(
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
    private val maxSizeBytes: Long,
    private val sizeOf: (V) -> Long
) {
    private val map = LinkedHashMap<K, V>()
    private var currentSize: Long = 0
    private val lock = platformLockObject()

    fun get(key: K): V? = synchronized(lock) {
        val value = map.remove(key)
        if (value != null) {
            map[key] = value // Move to end (MRU)
        }
        return value
    }

    fun put(key: K, value: V): Boolean = synchronized(lock) {
        val size = sizeOf(value)
        if (size > maxSizeBytes) return@synchronized false

            val previous = map.remove(key)
        if (previous != null) {
            currentSize -= sizeOf(previous)
        }

        map[key] = value
        currentSize += size

        while (currentSize > maxSizeBytes && map.isNotEmpty()) {
            val iterator = map.entries.iterator()
            if (iterator.hasNext()) {
                val entry = iterator.next()
                currentSize -= sizeOf(entry.value)
                iterator.remove()
            }
        }
            true
        }

    fun clear() = synchronized(lock) {
        map.clear()
        currentSize = 0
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
}

object OhosImageCache {
    /**
     * Cache is disabled by default (0MB).
     * Developers can enable it by calling [setMaxSize] with a positive value.
     */
    private const val DEFAULT_MAX_SIZE = 0L

    private var maxSizeBytes: Long = DEFAULT_MAX_SIZE
    private var cache = createCache(DEFAULT_MAX_SIZE)
    private var epoch = 0L
    private val configurationGeneration = mutableStateOf(0L)
    private val lock = platformLockObject()

    /** Aligned with Android ImageVectorCache/ResourceIdCache: clear decode cache on low memory. */
    private val lowMemoryCallback = OnLowMemoryCallback { level, foreground ->
        kLog.i(
            "LowMemory:",
            "OhosImageCache clear on low memory level=${level.name} foreground=$foreground enabled=$isEnabled"
        )
        clear()
    }

    init {
        LowMemoryMonitor.addCallback(lowMemoryCallback)
    }

    private fun createCache(size: Long) = LruCache<String, ImageBitmap>(size) { bitmap ->
            bitmap.width.toLong() * bitmap.height.toLong() * 4L
        }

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
            val safeSizeBytes = sizeBytes.coerceAtLeast(0L)
            androidx.compose.ui.graphics.kLog.d(
                "OhosImageCache: Setting max size to ${safeSizeBytes / 1024 / 1024} MB"
            )
            epoch++
            maxSizeBytes = safeSizeBytes
            cache.clear()
            cache = createCache(safeSizeBytes)
            configurationGeneration.value++
        }
    }

    fun get(key: String): ImageBitmap? {
        val bitmap = synchronized(lock) { cache.get(key) }
        if (bitmap != null) {
            androidx.compose.ui.graphics.kLog.d("OhosImageCache: Hit for key: $key")
        }
        return bitmap
    }

    fun put(key: String, bitmap: ImageBitmap) {
        val currentEpoch = snapshot().epoch
        putIfCurrentEpoch(key = key, bitmap = bitmap, expectedEpoch = currentEpoch)
    }

    internal fun putIfCurrentEpoch(
        key: String,
        bitmap: ImageBitmap,
        expectedEpoch: Long,
    ): OhosImageCachePutResult {
        val sizeBytes = bitmap.width.toLong() * bitmap.height.toLong() * 4L
        val result =
            synchronized(lock) {
                when {
                    expectedEpoch != epoch -> OhosImageCachePutResult.RejectedStaleEpoch
                    maxSizeBytes <= 0L -> OhosImageCachePutResult.Disabled
                    sizeBytes > maxSizeBytes -> OhosImageCachePutResult.RejectedTooLarge
                    cache.put(key, bitmap) -> OhosImageCachePutResult.Stored
                    else -> OhosImageCachePutResult.RejectedTooLarge
                }
            }
        if (result == OhosImageCachePutResult.Stored) {
            androidx.compose.ui.graphics.kLog.d(
                "OhosImageCache: Putting bitmap into cache for key: $key, " +
                    "size: ${sizeBytes / 1024L} KB"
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
}

/**
 * Load and decode [ImageBitmap] from the given [ByteArray].
 *
 * 典型来源：`OhosAssetReader.read("rawfile/…")`（与宿主 `ResourceReader` 读 rawfile 一致）、或 `resourceManager.getMediaContentSync`。
 *
 * @param bytes encoded image data
 * @param directContext Skia GL [DirectContext] from self-render; pass null if unknown (skips native DMA import).
 * @return the decoded [ImageBitmap]
 */
fun loadImageBitmap(bytes: ByteArray, directContext: DirectContext? = null): ImageBitmap =
    loadImageBitmap(
        bytes = bytes,
        directContext = directContext,
        targetWidthPx = null,
        targetHeightPx = null,
        sourceKey = "legacy",
    )

fun loadImageBitmap(
    bytes: ByteArray,
    directContext: DirectContext? = null,
    targetWidthPx: Int? = null,
    targetHeightPx: Int? = null,
    sourceKey: String = "unknown",
    contentScale: ContentScale? = null,
    enableTargetSizeDecodeOverride: Boolean? = null,
): ImageBitmap =
    loadImageBitmapWithConfig(
        bytes = bytes,
        directContext = directContext,
        targetWidthPx = targetWidthPx,
        targetHeightPx = targetHeightPx,
        sourceKey = sourceKey,
        contentScale = contentScale,
        decodeConfig =
            OhosImageLoadConfig.snapshot().let { snapshot ->
                if (enableTargetSizeDecodeOverride == null) {
                    snapshot
                } else {
                    snapshot.copy(targetSizeDecodeEnabled = enableTargetSizeDecodeOverride)
                }
            },
    )

internal fun loadImageBitmapWithConfig(
    bytes: ByteArray,
    directContext: DirectContext?,
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    sourceKey: String,
    contentScale: ContentScale?,
    decodeConfig: OhosImageDecodeConfigSnapshot,
): ImageBitmap {
    OhosImageDecodeTrace.decodeStart(
        path = sourceKey,
        width = targetWidthPx ?: -1,
        height = targetHeightPx ?: -1,
    )
    val targetSizeDecodeEnabled = decodeConfig.targetSizeDecodeEnabled
    val scaleKey = contentScaleCacheKey(contentScale)
    val skipDmaFirstForStrongDownscale =
        targetSizeDecodeEnabled &&
            decodeConfig.skiaEncodedNoCopyEnabled &&
            resolveTargetSizeState(targetWidthPx, targetHeightPx) == TargetSizeState.READY &&
            decodeConfig.dmaSkipFirstWhenTargetToSrcMaxAxisRatio > 0f &&
            shouldSkipDmaFirstForStrongDownscale(
                bytes = bytes,
                targetWidthPx = targetWidthPx!!,
                targetHeightPx = targetHeightPx!!,
                maxAxisRatio = decodeConfig.dmaSkipFirstWhenTargetToSrcMaxAxisRatio,
            )
    if (!skipDmaFirstForStrongDownscale) {
        tryLoadImageBitmapWithFusionTargetSizeDma(
            bytes = bytes,
            sourceKey = sourceKey,
            targetWidthPx = targetWidthPx,
            targetHeightPx = targetHeightPx,
            contentScale = contentScale,
            targetSizeDecodeEnabled = targetSizeDecodeEnabled,
                nativeDmaEnabled = decodeConfig.nativeDmaEnabled,
            )?.let {
            OhosImageDecodeTrace.decodeSuccess(sourceKey, it.width, it.height, usedDma = true)
            return it
        }
        tryLoadImageBitmapWithNativeDma(
            bytes = bytes,
            directContext = directContext,
            sourceKey = sourceKey,
            targetWidthPx = targetWidthPx,
            targetHeightPx = targetHeightPx,
            targetSizeDecodeEnabled = targetSizeDecodeEnabled,
            scaleKey = scaleKey,
                nativeDmaEnabled = decodeConfig.nativeDmaEnabled,
            )?.let {
            if (targetSizeDecodeEnabled) {
                kLog.d(
                    "ImageDecode:",
                    "path=dma source=$sourceKey target=${targetWidthPx ?: -1}x${targetHeightPx ?: -1} scale=$scaleKey"
                )
            }
            return it
        }
    } else if (decodeConfig.nativeDmaEnabled && directContext != null) {
        kLog.d(
            "ImageDecode:",
            "dma_skip source=$sourceKey reason=strong_downscale_prefers_skia_first ratio=${decodeConfig.dmaSkipFirstWhenTargetToSrcMaxAxisRatio} target=${targetWidthPx}x${targetHeightPx} scale=$scaleKey",
        )
    }
    if (decodeConfig.skiaEncodedNoCopyEnabled) {
        try {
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
                )?.let { return it }
            }
            val image = Image.makeFromEncoded(bytes)
            if (image.width > 0 && image.height > 0) {
                var outputImage = image
                if (targetSizeDecodeEnabled) {
                    val plan = buildDecodePlan(
                        srcWidth = image.width,
                        srcHeight = image.height,
                        targetWidthPx = targetWidthPx,
                        targetHeightPx = targetHeightPx,
                        contentScale = contentScale,
                        allowUpscale = false,
                    )
                    kLog.d(
                        "ImageDecode:",
                        "plan source=$sourceKey target=${targetWidthPx ?: -1}x${targetHeightPx ?: -1} scale=$scaleKey out=${plan.outWidth}x${plan.outHeight} sample=${plan.sampleSize}"
                    )
                    outputImage = tryBuildTargetSizedImage(
                        sourceImage = image,
                        plan = plan,
                        sourceKey = sourceKey,
                        contentScale = contentScale,
                    )
                        ?: image
                    val actualPath = if (outputImage === image) {
                        "skia_makeFromEncoded_no_copy"
                    } else {
                        "skia_makeFromEncoded_scaled_no_copy"
                    }
                    kLog.d("ImageDecode:", "path=$actualPath source=$sourceKey target=${targetWidthPx ?: -1}x${targetHeightPx ?: -1} scale=$scaleKey")
                }
                return outputImage.toComposeImageBitmapNoCopy().also {
                    OhosImageDecodeTrace.decodeSuccess(sourceKey, it.width, it.height, usedDma = false)
                }
            }
        } catch (_: Throwable) {
            // fall through
        }
    }
    if (targetSizeDecodeEnabled) {
        kLog.d(
            "ImageDecode:",
            "path=decodeToImageBitmap_fallback source=$sourceKey target=${targetWidthPx ?: -1}x${targetHeightPx ?: -1} scale=$scaleKey"
        )
    }
    OhosImageDecodeTrace.fallback(sourceKey, "decodeToImageBitmap")
    return bytes.decodeToImageBitmap().also {
        OhosImageDecodeTrace.decodeSuccess(sourceKey, it.width, it.height, usedDma = false)
    }
}

private fun tryLoadImageBitmapWithFusionTargetSizeDma(
    bytes: ByteArray,
    sourceKey: String,
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    contentScale: ContentScale?,
    targetSizeDecodeEnabled: Boolean,
    nativeDmaEnabled: Boolean,
): ImageBitmap? {
    if (
        !nativeDmaEnabled ||
        !targetSizeDecodeEnabled ||
        !isOhosTargetSizeDmaDecodeInstalled() ||
        resolveTargetSizeState(targetWidthPx, targetHeightPx) != TargetSizeState.READY
    ) {
        return null
    }
    val sourceSize = peekEncodedDimensions(bytes) ?: return null
    val plan = buildDecodePlan(
        srcWidth = sourceSize.first,
        srcHeight = sourceSize.second,
        targetWidthPx = targetWidthPx,
        targetHeightPx = targetHeightPx,
        contentScale = contentScale,
        allowUpscale = false,
    )
    val crop = if (contentScale == ContentScale.Crop) {
        buildCenterCropSrcRect(
            srcWidth = sourceSize.first,
            srcHeight = sourceSize.second,
            dstWidth = plan.outWidth,
            dstHeight = plan.outHeight,
        )
    } else {
        null
    }
    val request = OhosNativeDmaDecodeRequest(
        desiredWidthPx = plan.outWidth,
        desiredHeightPx = plan.outHeight,
        cropX = crop?.left?.toInt() ?: 0,
        cropY = crop?.top?.toInt() ?: 0,
        cropWidth = crop?.width?.toInt() ?: 0,
        cropHeight = crop?.height?.toInt() ?: 0,
    )
    val result = decodeImageBitmapWithTargetSizeDma(bytes, request)
    if (result == null) {
        OhosImageDecodeTrace.fallback(sourceKey, "fusion_target_size_dma_failed")
    }
    return result
}

/** Intrinsic size from container headers without allocating full decode pixels. */
private fun peekEncodedDimensions(bytes: ByteArray): Pair<Int, Int>? {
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

/**
 * When target box is much smaller than intrinsic on **both** axes (<= [maxAxisRatio]), skip DMA
 * first and let Skia downscale decode run. When target is >= intrinsic on both axes, return false
 * so DMA is tried first.
 */
private fun shouldSkipDmaFirstForStrongDownscale(
    bytes: ByteArray,
    targetWidthPx: Int,
    targetHeightPx: Int,
    maxAxisRatio: Float,
): Boolean {
    val (srcW, srcH) = peekEncodedDimensions(bytes) ?: return false
    if (targetWidthPx <= 0 || targetHeightPx <= 0) return false
    if (targetWidthPx >= srcW && targetHeightPx >= srcH) return false
    val rw = targetWidthPx.toFloat() / srcW.toFloat()
    val rh = targetHeightPx.toFloat() / srcH.toFloat()
    return rw <= maxAxisRatio && rh <= maxAxisRatio
}

/** Returns null so [loadImageBitmap] falls back when disabled or context is null. */
private fun tryLoadImageBitmapWithNativeDma(
    bytes: ByteArray,
    directContext: DirectContext?,
    sourceKey: String,
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    targetSizeDecodeEnabled: Boolean,
    scaleKey: String,
    nativeDmaEnabled: Boolean,
): ImageBitmap? {
    if (!nativeDmaEnabled || directContext == null) {
        if (targetSizeDecodeEnabled) {
            kLog.d(
                "ImageDecode:",
                "dma_skip source=$sourceKey reason=${if (!nativeDmaEnabled) "dma_disabled" else "null_direct_context"} target=${targetWidthPx ?: -1}x${targetHeightPx ?: -1} scale=$scaleKey"
            )
        }
        return null
    }
    // Temporary safety guard:
    // Some HarmonyOS devices crash in native DMA decode path for PNG payloads.
    // Skip DMA for PNG and use existing Skia fallback path to keep runtime stable.
    if (isPngImage(bytes)) {
        if (targetSizeDecodeEnabled) {
            kLog.w(
                "ImageDecode:",
                "dma_skip source=$sourceKey reason=png_temp_guard target=${targetWidthPx ?: -1}x${targetHeightPx ?: -1} scale=$scaleKey"
            )
        }
        return null
    }
    val result = decodeImageBitmapWithNativeDma(bytes, directContext)
    if (targetSizeDecodeEnabled && result == null) {
        kLog.w(
            "ImageDecode:",
            "dma_fallback source=$sourceKey reason=dma_decode_failed target=${targetWidthPx ?: -1}x${targetHeightPx ?: -1} scale=$scaleKey"
        )
    }
    return result
}

private fun isPngImage(bytes: ByteArray): Boolean {
    if (bytes.size < 8) return false
    return bytes[0] == 0x89.toByte() &&
        bytes[1] == 0x50.toByte() &&
        bytes[2] == 0x4E.toByte() &&
        bytes[3] == 0x47.toByte() &&
        bytes[4] == 0x0D.toByte() &&
        bytes[5] == 0x0A.toByte() &&
        bytes[6] == 0x1A.toByte() &&
        bytes[7] == 0x0A.toByte()
}

/**
 * Decode via Skia [Codec] directly into a small [Bitmap] (JPEG-friendly subsampled decode).
 * Skips [ContentScale.Crop] (needs center-crop rect; handled by [tryBuildTargetSizedImage]).
 */
private fun tryDecodeImageBitmapWithSkiaCodec(
    bytes: ByteArray,
    targetWidthPx: Int,
    targetHeightPx: Int,
    contentScale: ContentScale?,
    sourceKey: String,
    scaleKey: String,
): ImageBitmap? {
    if (bytes.isEmpty()) return null
    if (contentScale == ContentScale.Crop) return null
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
        )
        if (plan.mode != "target_decode") return null
        if (plan.outWidth >= srcW && plan.outHeight >= srcH) return null
        val imageInfo = ImageInfo.makeN32(plan.outWidth, plan.outHeight, ColorAlphaType.PREMUL)
        val bitmap = Bitmap()
        try {
            bitmap.allocPixels(imageInfo)
            codec.readPixels(bitmap)
            bitmap.setImmutable()
            kLog.d(
                "ImageDecode:",
                "path=skia_codec_scaled source=$sourceKey target=${targetWidthPx}x${targetHeightPx} scale=$scaleKey src=${srcW}x${srcH} out=${plan.outWidth}x${plan.outHeight} sample=${plan.sampleSize}"
            )
            return bitmap.asComposeImageBitmap()
        } catch (t: Throwable) {
            bitmap.close()
            kLog.d("ImageDecode:", "codec_scaled_skip source=$sourceKey reason=${t.message}")
            return null
        }
    } finally {
        codec.close()
        data.close()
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
    if (plan.outWidth >= sourceImage.width && plan.outHeight >= sourceImage.height) return null
    return try {
        val surface = Surface.makeRasterN32Premul(plan.outWidth, plan.outHeight)
        try {
            val srcRect = when (contentScale) {
                ContentScale.Crop -> buildCenterCropSrcRect(
                    srcWidth = sourceImage.width,
                    srcHeight = sourceImage.height,
                    dstWidth = plan.outWidth,
                    dstHeight = plan.outHeight,
                )
                else -> SkRect.makeXYWH(0f, 0f, sourceImage.width.toFloat(), sourceImage.height.toFloat())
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
    return rememberOhosResourcePainterBundle(
        sourceKey = "resId_$resId",
        mediaResId = resId,
        explicitTargetWidthPx = targetWidthPx,
        explicitTargetHeightPx = targetHeightPx,
        contentScale = contentScale,
        decodeOnlyWhenVisible = false,
    ).painter
}

/**
 * Load a [Painter] from a HarmonyOS resource path.
 * Supports raster image formats (e.g. PNG, JPEG). For SVG, use the Compose resources library and [DrawableResource].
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
    return rememberOhosResourcePainterBundle(
        sourceKey = "path_$path",
        rawFilePath = path,
        explicitTargetWidthPx = targetWidthPx,
        explicitTargetHeightPx = targetHeightPx,
        contentScale = contentScale,
        decodeOnlyWhenVisible = false,
    ).painter
}

internal fun tryLoadOhosMediaResourceWithDma(
    resId: Int,
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    contentScale: ContentScale?,
    decodeConfig: OhosImageDecodeConfigSnapshot = OhosImageLoadConfig.snapshot(),
    expectedManagerGeneration: Long? = null,
): ImageBitmap? {
    if (!decodeConfig.nativeDmaEnabled ||
        !isOhosResourceImageDecodeInstalled()
    ) {
        return null
    }
    return OhosAssetReader.withAcquiredNativeResourceManagerLease { lease ->
        OhosAssetReader.checkGeneration(lease, expectedManagerGeneration)
        decodeResourceImage(
            source = OhosResourceImageSource.MediaResource(lease.manager, resId),
            request = OhosResourceImageDecodeRequest(
                targetWidthPx = targetWidthPx,
                targetHeightPx = targetHeightPx,
                contentScaleMode = contentScale.toOhosTargetSizeMode(),
                decodeSizeBucketPx = decodeConfig.decodeSizeBucketPx,
            ),
        )
    }
}

internal fun tryLoadOhosRawFileWithDma(
    path: String,
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    contentScale: ContentScale?,
    decodeConfig: OhosImageDecodeConfigSnapshot = OhosImageLoadConfig.snapshot(),
    expectedManagerGeneration: Long? = null,
): ImageBitmap? {
    if (!decodeConfig.nativeDmaEnabled ||
        !isOhosResourceImageDecodeInstalled()
    ) {
        return null
    }
    val normalizedPath = OhosAssetReader.normalizeRawFilePath(path)
    return OhosAssetReader.withAcquiredNativeResourceManagerLease { lease ->
        OhosAssetReader.checkGeneration(lease, expectedManagerGeneration)
        decodeResourceImage(
            source = OhosResourceImageSource.RawFile(lease.manager, normalizedPath),
            request = OhosResourceImageDecodeRequest(
                targetWidthPx = targetWidthPx,
                targetHeightPx = targetHeightPx,
                contentScaleMode = contentScale.toOhosTargetSizeMode(),
                decodeSizeBucketPx = decodeConfig.decodeSizeBucketPx,
            ),
        )
    }
}

internal fun loadImageFromResource(
    context: androidx.compose.ui.platform.Context,
    resId: Int,
    skiaDirectContext: DirectContext?,
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    contentScale: ContentScale?,
    allowNativeDma: Boolean = true,
    decodeConfig: OhosImageDecodeConfigSnapshot = OhosImageLoadConfig.snapshot(),
): ImageBitmap {
    if (allowNativeDma) {
        val result = tryLoadOhosMediaResourceWithDma(
            resId = resId,
            targetWidthPx = targetWidthPx,
            targetHeightPx = targetHeightPx,
            contentScale = contentScale,
                decodeConfig = decodeConfig,
            )
        if (result != null) {
            OhosImageDecodeTrace.decodeSuccess("resId_$resId", result.width, result.height, usedDma = true)
            return result
        }
        OhosImageDecodeTrace.fallback("resId_$resId", "resource_dma_failed")
    }
    val jsContext = JsObject(context.rawValue)
    val resourceManager = JsObject(jsContext["resourceManager"])

    // HarmonyOS resourceManager.getMediaContentSync(resId)
    val data = JsEnv.getArrayBufferData(resourceManager.call("getMediaContentSync", resId.nApiValue()))
        ?: throw IllegalArgumentException("Failed to load resource ID: $resId")

    return loadImageBitmapWithConfig(
        bytes = data,
        directContext = skiaDirectContext,
        targetWidthPx = targetWidthPx,
        targetHeightPx = targetHeightPx,
        sourceKey = "resId_$resId",
        contentScale = contentScale,
        decodeConfig = decodeConfig,
    )
}

internal fun loadImageFromResource(
    context: androidx.compose.ui.platform.Context,
    path: String,
    skiaDirectContext: DirectContext?,
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    contentScale: ContentScale?,
    decodeConfig: OhosImageDecodeConfigSnapshot = OhosImageLoadConfig.snapshot(),
    expectedManagerGeneration: Long? = null,
): ImageBitmap {
    if (decodeConfig.nativeDmaEnabled) {
        val result = tryLoadOhosRawFileWithDma(
            path = path,
            targetWidthPx = targetWidthPx,
            targetHeightPx = targetHeightPx,
            contentScale = contentScale,
                decodeConfig = decodeConfig,
                expectedManagerGeneration = expectedManagerGeneration,
            )
        if (result != null) {
            OhosImageDecodeTrace.decodeSuccess("path_$path", result.width, result.height, usedDma = true)
            return result
        }
        OhosImageDecodeTrace.fallback("path_$path", "resource_dma_failed")
    }
    val data = OhosAssetReader.read(path, expectedManagerGeneration)
    return loadImageBitmapWithConfig(
        bytes = data,
        directContext = skiaDirectContext,
        targetWidthPx = targetWidthPx,
        targetHeightPx = targetHeightPx,
        sourceKey = "path_$path",
        contentScale = contentScale,
        decodeConfig = decodeConfig,
    )
}

private fun ContentScale?.toOhosTargetSizeMode(): OhosTargetSizeContentScaleMode = when (this) {
    ContentScale.Crop -> OhosTargetSizeContentScaleMode.Crop
    ContentScale.Fit -> OhosTargetSizeContentScaleMode.Fit
    ContentScale.Inside -> OhosTargetSizeContentScaleMode.Inside
    ContentScale.FillBounds -> OhosTargetSizeContentScaleMode.FillBounds
    ContentScale.FillWidth -> OhosTargetSizeContentScaleMode.FillWidth
    ContentScale.FillHeight -> OhosTargetSizeContentScaleMode.FillHeight
    ContentScale.None -> OhosTargetSizeContentScaleMode.None
    else -> OhosTargetSizeContentScaleMode.Default
}

private fun Int.nApiValue() = JsEnv.createInt32(this)
