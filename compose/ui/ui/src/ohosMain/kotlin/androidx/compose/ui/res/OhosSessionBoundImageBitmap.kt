/*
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

import androidx.compose.ui.arkui.BasicArkUIViewController
import androidx.compose.ui.graphics.DelegatingImageBitmap
import androidx.compose.ui.graphics.GpuImageBitmapDrawGate
import androidx.compose.ui.graphics.GpuImageBitmapSessionBinding
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.asSkiaImageOrNull
import androidx.compose.ui.graphics.colorspace.ColorSpace
import androidx.compose.ui.graphics.gpuSessionBinding
import androidx.compose.ui.graphics.kLog
import androidx.compose.ui.graphics.releaseSkiaBackingIfHeld
import androidx.compose.ui.layout.ContentScale
import androidx.compose.runtime.platformLockObject
import androidx.compose.runtime.synchronized
import androidx.compose.ui.platform.OHOS_GPU_PROBE_API_ENABLED
import androidx.compose.ui.platform.OhosSkiaDirectContextRegistry
import androidx.compose.ui.platform.MainDispatcherFactory
import androidx.compose.ui.res.internal.OhosAssetReader
import kotlinx.atomicfu.atomic
import kotlin.concurrent.Volatile
import kotlinx.coroutines.withContext
import org.jetbrains.skia.DirectContext

/**
 * Reload recipe kept on session-bound no-copy [ImageBitmap] so stale GPU textures can re-decode
 * without the caller keying [androidx.compose.ui.platform.LocalOhosSkiaDirectContextGeneration].
 *
 * Stale recovery is **async** via [OhosSessionBoundImageReloadScheduler] — never on the draw thread.
 */
internal sealed class OhosImageReloadContext {
    abstract fun reload(directContext: DirectContext, controllerId: String): ImageBitmap?

    /**
     * Reload from pinned encoded bytes — **last resort** when [RawFile], [File], or [MediaResId]
     * cannot be built. The full encoded payload stays reachable for the session-bound wrapper
     * lifetime (significant memory on large assets). Prefer path/id recipes from
     * [buildOhosImageReloadContext].
     */
    class Bytes(
        val bytes: ByteArray,
        val sourceKey: String,
        val targetWidthPx: Int?,
        val targetHeightPx: Int?,
        val contentScale: ContentScale?,
        val enableTargetSizeDecodeOverride: Boolean?,
        val tryNativeDma: Boolean,
        val trySkia: Boolean,
    ) : OhosImageReloadContext() {
        override fun reload(directContext: DirectContext, controllerId: String): ImageBitmap? =
            loadImageBitmapInternal(
                bytes = bytes,
                directContext = directContext,
                controllerId = controllerId,
                targetWidthPx = targetWidthPx,
                targetHeightPx = targetHeightPx,
                sourceKey = sourceKey,
                contentScale = contentScale,
                enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
                tryNativeDma = tryNativeDma,
                trySkia = trySkia,
                skipSessionWrap = true,
            )

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Bytes) return false
            return bytes.contentEquals(other.bytes) &&
                sourceKey == other.sourceKey &&
                targetWidthPx == other.targetWidthPx &&
                targetHeightPx == other.targetHeightPx &&
                contentScale == other.contentScale &&
                enableTargetSizeDecodeOverride == other.enableTargetSizeDecodeOverride &&
                tryNativeDma == other.tryNativeDma &&
                trySkia == other.trySkia
        }

        override fun hashCode(): Int {
            var result = bytes.contentHashCode()
            result = 31 * result + sourceKey.hashCode()
            result = 31 * result + (targetWidthPx ?: 0)
            result = 31 * result + (targetHeightPx ?: 0)
            result = 31 * result + (contentScale?.hashCode() ?: 0)
            result = 31 * result + (enableTargetSizeDecodeOverride?.hashCode() ?: 0)
            result = 31 * result + tryNativeDma.hashCode()
            result = 31 * result + trySkia.hashCode()
            return result
        }
    }

    data class RawFile(
        val rawFilePath: String,
        val sourceKey: String,
        val targetWidthPx: Int?,
        val targetHeightPx: Int?,
        val contentScale: ContentScale?,
        val enableTargetSizeDecodeOverride: Boolean?,
        val tryNativeDma: Boolean,
        val trySkia: Boolean,
    ) : OhosImageReloadContext() {
        override fun reload(directContext: DirectContext, controllerId: String): ImageBitmap? =
            loadImageBitmapInternal(
                bytes = ByteArray(0),
                rawFilePath = rawFilePath,
                directContext = directContext,
                controllerId = controllerId,
                targetWidthPx = targetWidthPx,
                targetHeightPx = targetHeightPx,
                sourceKey = sourceKey,
                contentScale = contentScale,
                enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
                tryNativeDma = tryNativeDma,
                trySkia = trySkia,
                skipSessionWrap = true,
            )
    }

    data class File(
        val filePath: String,
        val sourceKey: String,
        val targetWidthPx: Int?,
        val targetHeightPx: Int?,
        val contentScale: ContentScale?,
        val enableTargetSizeDecodeOverride: Boolean?,
        val tryNativeDma: Boolean,
        val trySkia: Boolean,
    ) : OhosImageReloadContext() {
        override fun reload(directContext: DirectContext, controllerId: String): ImageBitmap? =
            loadImageBitmapFromFileInternal(
                filePath = filePath,
                directContext = directContext,
                controllerId = controllerId,
                targetWidthPx = targetWidthPx,
                targetHeightPx = targetHeightPx,
                sourceKey = sourceKey,
                contentScale = contentScale,
                enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
                tryNativeDma = tryNativeDma,
                trySkia = trySkia,
                skipSessionWrap = true,
            )
    }

    /**
     * [$r] media id reload: re-read via [OhosAssetReader.readMediaContent] on each recovery so the
     * wrapper does not pin encoded [ByteArray] across `@gen` / EGL drift.
     */
    data class MediaResId(
        val resId: Int,
        val sourceKey: String,
        val targetWidthPx: Int?,
        val targetHeightPx: Int?,
        val contentScale: ContentScale?,
        val enableTargetSizeDecodeOverride: Boolean?,
        val tryNativeDma: Boolean,
        val trySkia: Boolean,
    ) : OhosImageReloadContext() {
        override fun reload(directContext: DirectContext, controllerId: String): ImageBitmap? {
            val bytes = OhosAssetReader.readMediaContent(resId, controllerId)
            return loadImageBitmapInternal(
                bytes = bytes,
                directContext = directContext,
                controllerId = controllerId,
                targetWidthPx = targetWidthPx,
                targetHeightPx = targetHeightPx,
                sourceKey = sourceKey,
                contentScale = contentScale,
                enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
                tryNativeDma = tryNativeDma,
                trySkia = trySkia,
                skipSessionWrap = true,
            )
        }
    }

    /**
     * Async reload for [OhosSessionBoundImageReloadScheduler]: DMA import stays on Main (EGL current);
     * native decode / Skia fallback use [runOhosImageDecodeLoad] background split when enabled.
     */
    internal suspend fun reloadAsync(
        directContext: DirectContext,
        controllerId: String,
    ): ImageBitmap? = when (this) {
        is Bytes -> runOhosImageDecodeLoad(
            directContext = directContext,
            loadDma = {
                loadImageBitmapDmaPhase(
                    bytes = bytes,
                    directContext = directContext,
                    controllerId = controllerId,
                    sourceKey = sourceKey,
                    targetWidthPx = targetWidthPx,
                    targetHeightPx = targetHeightPx,
                    contentScale = contentScale,
                    cacheKey = null,
                    enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
                )
            },
            loadSkia = {
                if (!trySkia) null
                else loadImageBitmapInternal(
                    bytes = bytes,
                    directContext = directContext,
                    controllerId = controllerId,
                    targetWidthPx = targetWidthPx,
                    targetHeightPx = targetHeightPx,
                    sourceKey = sourceKey,
                    contentScale = contentScale,
                    enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
                    tryNativeDma = false,
                    trySkia = true,
                    skipSessionWrap = true,
                )
            },
        )
        is RawFile -> runOhosImageDecodeLoad(
            directContext = directContext,
            loadResource = {
                loadResourceImagePhase(
                    directContext = directContext,
                    controllerId = controllerId,
                    sourceKey = sourceKey,
                    targetWidthPx = targetWidthPx,
                    targetHeightPx = targetHeightPx,
                    contentScale = contentScale,
                    cacheKey = null,
                    rawFilePath = rawFilePath,
                    enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
                )
            },
            loadDma = {
                loadImageBitmapDmaPhase(
                    bytes = ByteArray(0),
                    directContext = directContext,
                    controllerId = controllerId,
                    sourceKey = sourceKey,
                    targetWidthPx = targetWidthPx,
                    targetHeightPx = targetHeightPx,
                    contentScale = contentScale,
                    cacheKey = null,
                    rawFilePath = rawFilePath,
                    enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
                )
            },
            loadSkia = {
                if (!trySkia) null
                else loadImageBitmapInternal(
                    bytes = ByteArray(0),
                    rawFilePath = rawFilePath,
                    directContext = directContext,
                    controllerId = controllerId,
                    targetWidthPx = targetWidthPx,
                    targetHeightPx = targetHeightPx,
                    sourceKey = sourceKey,
                    contentScale = contentScale,
                    enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
                    tryNativeDma = false,
                    trySkia = true,
                    skipSessionWrap = true,
                )
            },
        )
        is File -> runOhosImageDecodeLoad(
            directContext = directContext,
            loadDma = {
                // File import stays on Main. runOhosImageDecodeLoad no longer wraps this lambda.
                withContext(MainDispatcherFactory.getDispatcher()) {
                    loadImageBitmapFromFileInternal(
                        filePath = filePath,
                        directContext = directContext,
                        controllerId = controllerId,
                        targetWidthPx = targetWidthPx,
                        targetHeightPx = targetHeightPx,
                        sourceKey = sourceKey,
                        contentScale = contentScale,
                        enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
                        tryNativeDma = true,
                        trySkia = false,
                        skipSessionWrap = true,
                    )
                }
            },
            loadSkia = {
                loadImageBitmapFromFileInternal(
                    filePath = filePath,
                    directContext = directContext,
                    controllerId = controllerId,
                    targetWidthPx = targetWidthPx,
                    targetHeightPx = targetHeightPx,
                    sourceKey = sourceKey,
                    contentScale = contentScale,
                    enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
                    tryNativeDma = false,
                    trySkia = true,
                    skipSessionWrap = true,
                )
            },
        )
        is MediaResId -> {
            var cachedFallbackBytes: ByteArray? = null
            suspend fun fallbackBytes(): ByteArray {
                cachedFallbackBytes?.let { return it }
                return withContext(MainDispatcherFactory.getDispatcher()) {
                    OhosAssetReader.readMediaContent(resId, controllerId)
                }.also {
                    cachedFallbackBytes = it
                }
            }
            runOhosImageDecodeLoad(
                directContext = directContext,
                loadResource = {
                    loadResourceImagePhase(
                        directContext = directContext,
                        controllerId = controllerId,
                        sourceKey = sourceKey,
                        targetWidthPx = targetWidthPx,
                        targetHeightPx = targetHeightPx,
                        contentScale = contentScale,
                        cacheKey = null,
                        mediaResId = resId,
                        enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
                    )
                },
                loadDma = {
                    loadImageBitmapDmaPhase(
                        bytes = fallbackBytes(),
                        directContext = directContext,
                        controllerId = controllerId,
                        sourceKey = sourceKey,
                        targetWidthPx = targetWidthPx,
                        targetHeightPx = targetHeightPx,
                        contentScale = contentScale,
                        cacheKey = null,
                        enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
                    )
                },
                loadSkia = {
                    if (!trySkia) null
                    else loadImageBitmapInternal(
                        bytes = fallbackBytes(),
                        directContext = directContext,
                        controllerId = controllerId,
                        targetWidthPx = targetWidthPx,
                        targetHeightPx = targetHeightPx,
                        sourceKey = sourceKey,
                        contentScale = contentScale,
                        enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
                        tryNativeDma = false,
                        trySkia = true,
                        skipSessionWrap = true,
                    )
                },
            )
        }
    }

    /**
     * One-time CPU soft-decode fallback after no-copy reload is abandoned for the current `@gen`.
     * Skips DMA / no-copy paths; may allocate CPU-backed Skia bitmaps.
     */
    internal suspend fun reloadAsyncCpuOnly(
        directContext: DirectContext,
        controllerId: String,
    ): ImageBitmap? = when (this) {
        is Bytes -> {
            if (!trySkia) null
            else runOhosImageDecodeLoad(
                directContext = directContext,
                loadDma = { null },
                loadSkia = {
                    loadImageBitmapInternal(
                        bytes = bytes,
                        directContext = directContext,
                        controllerId = controllerId,
                        targetWidthPx = targetWidthPx,
                        targetHeightPx = targetHeightPx,
                        sourceKey = sourceKey,
                        contentScale = contentScale,
                        enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
                        tryNativeDma = false,
                        trySkia = true,
                        skipSessionWrap = true,
                    )
                },
            )
        }
        is RawFile -> {
            if (!trySkia) null
            else runOhosImageDecodeLoad(
                directContext = directContext,
                loadDma = { null },
                loadSkia = {
                    loadImageBitmapInternal(
                        bytes = ByteArray(0),
                        rawFilePath = rawFilePath,
                        directContext = directContext,
                        controllerId = controllerId,
                        targetWidthPx = targetWidthPx,
                        targetHeightPx = targetHeightPx,
                        sourceKey = sourceKey,
                        contentScale = contentScale,
                        enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
                        tryNativeDma = false,
                        trySkia = true,
                        skipSessionWrap = true,
                    )
                },
            )
        }
        is File -> runOhosImageDecodeLoad(
            directContext = directContext,
            loadDma = { null },
            loadSkia = {
                loadImageBitmapFromFileInternal(
                    filePath = filePath,
                    directContext = directContext,
                    controllerId = controllerId,
                    targetWidthPx = targetWidthPx,
                    targetHeightPx = targetHeightPx,
                    sourceKey = sourceKey,
                    contentScale = contentScale,
                    enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
                    tryNativeDma = false,
                    trySkia = true,
                    skipSessionWrap = true,
                )
            },
        )
        is MediaResId -> {
            val bytes = withContext(MainDispatcherFactory.getDispatcher()) {
                OhosAssetReader.readMediaContent(resId, controllerId)
            }
            if (!trySkia) null
            else runOhosImageDecodeLoad(
                directContext = directContext,
                loadDma = { null },
                loadSkia = {
                    loadImageBitmapInternal(
                        bytes = bytes,
                        directContext = directContext,
                        controllerId = controllerId,
                        targetWidthPx = targetWidthPx,
                        targetHeightPx = targetHeightPx,
                        sourceKey = sourceKey,
                        contentScale = contentScale,
                        enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
                        tryNativeDma = false,
                        trySkia = true,
                        skipSessionWrap = true,
                    )
                },
            )
        }
    }
}

/** Prefer [OhosImageReloadContext.RawFile] / [MediaResId] / [File] over [OhosImageReloadContext.Bytes]. */
internal fun buildOhosImageReloadContext(
    sourceKey: String,
    targetWidthPx: Int?,
    targetHeightPx: Int?,
    contentScale: ContentScale?,
    enableTargetSizeDecodeOverride: Boolean?,
    tryNativeDma: Boolean,
    trySkia: Boolean,
    controllerId: String?,
    rawFilePath: String? = null,
    mediaResId: Int? = null,
    filePath: String? = null,
    bytes: ByteArray? = null,
): OhosImageReloadContext? {
    if (!rawFilePath.isNullOrEmpty() && !controllerId.isNullOrBlank()) {
        return OhosImageReloadContext.RawFile(
            rawFilePath = rawFilePath,
            sourceKey = sourceKey,
            targetWidthPx = targetWidthPx,
            targetHeightPx = targetHeightPx,
            contentScale = contentScale,
            enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
            tryNativeDma = tryNativeDma,
            trySkia = trySkia,
        )
    }
    if (mediaResId != null && !controllerId.isNullOrBlank()) {
        return OhosImageReloadContext.MediaResId(
            resId = mediaResId,
            sourceKey = sourceKey,
            targetWidthPx = targetWidthPx,
            targetHeightPx = targetHeightPx,
            contentScale = contentScale,
            enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
            tryNativeDma = tryNativeDma,
            trySkia = trySkia,
        )
    }
    if (!filePath.isNullOrEmpty() && canUseNativeFileImageSource(filePath)) {
        return OhosImageReloadContext.File(
            filePath = filePath,
            sourceKey = sourceKey,
            targetWidthPx = targetWidthPx,
            targetHeightPx = targetHeightPx,
            contentScale = contentScale,
            enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
            tryNativeDma = tryNativeDma,
            trySkia = trySkia,
        )
    }
    if (bytes != null && bytes.isNotEmpty()) {
        // Last resort: pins encoded bytes on the wrapper until replaced. Callers should pass
        // rawFilePath / mediaResId / filePath whenever available (see loadImageBitmapInternal).
        return OhosImageReloadContext.Bytes(
            bytes = bytes,
            sourceKey = sourceKey,
            targetWidthPx = targetWidthPx,
            targetHeightPx = targetHeightPx,
            contentScale = contentScale,
            enableTargetSizeDecodeOverride = enableTargetSizeDecodeOverride,
            tryNativeDma = tryNativeDma,
            trySkia = trySkia,
        )
    }
    return null
}

/**
 * Transparent [ImageBitmap] wrapper: schedules async re-decode when Skia `@gen` or EGL drifted.
 */
internal class OhosSessionBoundImageBitmap(
    initial: ImageBitmap,
    binding: GpuImageBitmapSessionBinding,
    private val reloadContext: OhosImageReloadContext,
) : ImageBitmap, DelegatingImageBitmap {
    private data class SessionState(
        val delegate: ImageBitmap,
        val binding: GpuImageBitmapSessionBinding,
    )

    private val stateRef = atomic(SessionState(initial, binding))
    private inline var state: SessionState
        get() = stateRef.value
        set(v) { stateRef.value = v }

    /**
     * Unwrap for [asSkiaImageOrNull] / [releaseSkiaBackingIfHeld]. Without this, close calls on the
     * wrapper are no-ops and BorrowTextureFrom EGLImages leak in Graphic PSS.
     */
    override val underlyingImageBitmap: ImageBitmap
        get() = state.delegate

    /**
     * True once no composition holders remain (or [abandonUnconsumed] ran while unused).
     * Shared flight results must not flip this until the last [adoptForComposition] is balanced.
     */
    @Volatile
    private var releasedFromComposition = false

    /**
     * Number of composition users that have [adoptForComposition] without a matching
     * [releaseFromComposition]. Concurrent painters that share one flight result each take a hold.
     */
    private var compositionHoldCount = 0

    private val releaseLock = platformLockObject()

    /**
     * Composition accepted this wrapper as the displayed bitmap. Takes / retains the SessionBound
     * pin. Concurrent adopters of the same flight-shared wrapper each increment the hold count.
     */
    internal fun adoptForComposition() {
        synchronized(releaseLock) {
            compositionHoldCount++
            if (compositionHoldCount == 1) {
                releasedFromComposition = false
                OhosNoCopyImageBitmapPins.pinDisplayBitmap(state.delegate, state.binding.controllerId)
            }
        }
    }

    /**
     * One composition user left this wrapper. Balances a prior [adoptForComposition]. Resources
     * and `@gen` reload cancel only when the last holder releases — so one painter leaving a
     * shared flight result cannot blank another still-visible painter.
     */
    internal fun releaseFromComposition() {
        synchronized(releaseLock) {
            if (compositionHoldCount <= 0) return
            compositionHoldCount--
            if (compositionHoldCount > 0) return
            releasedFromComposition = true
            OhosSessionBoundImageReloadScheduler.cancel(this)
            OhosNoCopyImageBitmapPins.unpinDisplayBitmap(state.delegate)
            if (OHOS_GPU_PROBE_API_ENABLED) {
                kLog.d(
                    "OhosComposeMemory:",
                    "sessionBoundReleaseFromComposition source=${sourceKeyForLog()} " +
                        OhosNoCopyImageBitmapPins.diagnosticSummary(),
                )
            }
        }
    }

    /**
     * Drop a decode result that this caller will not adopt. If another composition user already
     * holds the shared wrapper, this is a no-op (does not steal their pin / blank their draw).
     */
    internal fun abandonUnconsumed() {
        synchronized(releaseLock) {
            if (compositionHoldCount > 0) return
            if (releasedFromComposition) return
            releasedFromComposition = true
            OhosSessionBoundImageReloadScheduler.cancel(this)
            // Never adopted by anyone: close no-copy / soft backing now.
            state.delegate.releaseSkiaBackingIfHeld()
        }
    }

    internal fun isReleasedFromComposition(): Boolean = releasedFromComposition

    /** Test / diagnostics: live [adoptForComposition] holders. */
    internal fun compositionHoldCountForTest(): Int = synchronized(releaseLock) { compositionHoldCount }

    internal fun controllerIdForReload(): String? = state.binding.controllerId

    internal fun reloadContextForAsync(): OhosImageReloadContext = reloadContext

    internal fun sourceKeyForLog(): String = when (reloadContext) {
        is OhosImageReloadContext.Bytes -> reloadContext.sourceKey
        is OhosImageReloadContext.RawFile -> reloadContext.sourceKey
        is OhosImageReloadContext.File -> reloadContext.sourceKey
        is OhosImageReloadContext.MediaResId -> reloadContext.sourceKey
    }

    internal fun applyReloadResult(reloaded: ImageBitmap) {
        // CAS loop: two concurrent reloads must not both defer-close the same previous bitmap —
        // only the CAS winner owns the release.
        synchronized(releaseLock) {
            val targetBinding = reloaded.gpuSessionBinding() ?: state.binding
            val controllerId = targetBinding.controllerId?.takeIf { it.isNotBlank() }
            val controller = controllerId?.let { BasicArkUIViewController.getController(it) }
            val isControllerActive = controller != null && controller.isActive()

            if (compositionHoldCount == 0 && !isControllerActive) {
                abandonUnconsumedDecodedImageBitmap(reloaded)
                return@synchronized false
            }

            while (true) {
                if (compositionHoldCount == 0 && !isControllerActive) {
                    abandonUnconsumedDecodedImageBitmap(reloaded)
                    return@synchronized false
                }
                val current = stateRef.value
                if (current.delegate === reloaded) return@synchronized false
                val newState = SessionState(
                    delegate = reloaded,
                    binding = targetBinding,
                )
                if (!stateRef.compareAndSet(current, newState)) continue

                // Note: isReleasedFromComposition() is filtered upstream by the reload scheduler.
                // holdCount==0 here is an edge-case reload while unadopted; if the controller is
                // still active, accept and take a composition hold, skipping previous unpin
                // (never composition-pinned).
                val wasRevivedFromRelease = compositionHoldCount == 0
                if (wasRevivedFromRelease) {
                    if (isControllerActive) {
                        releasedFromComposition = false
                        compositionHoldCount = 1
                    } else {
                        stateRef.value = current
                        abandonUnconsumedDecodedImageBitmap(reloaded)
                        return@synchronized false
                    }
                }

                val previous = current.delegate
                if (controllerId != null) {
                    OhosDeferredNoCopySkiaImageRelease.defer(previous, controllerId)
                } else {
                    previous.releaseNoCopySkiaImageIfHeld()
                }

                if (!wasRevivedFromRelease) {
                    OhosNoCopyImageBitmapPins.unpinDisplayBitmap(previous)
                }
                OhosNoCopyImageBitmapPins.pin(reloaded, controllerId)
                return@synchronized true
            }
            @Suppress("UNREACHABLE_CODE")
            false
        }
    }

    internal fun isBindingValid(): Boolean = isBindingValid(state)

    /** Unwrap inner no-copy bitmap for Skia draw; stale skip + async reload live in [GpuImageBitmapDrawGate.validateBeforeDraw]. */
    internal fun unwrapDelegateForDraw(): ImageBitmap = state.delegate

    /**
     * Single snapshot for no-copy draw: validate [SessionState] and unwrap [SessionState.delegate]
     * atomically (avoids torn reads between separate [isBindingValid] and [unwrapDelegateForDraw]).
     */
    internal fun resolveDelegateForNoCopyDrawOrNull(): ImageBitmap? {
        val snapshot = state
        if (!isBindingValid(snapshot)) {
            OhosSessionBoundImageReloadScheduler.schedule(this)
            return null
        }
        return snapshot.delegate
    }

    override val width: Int get() = state.delegate.width
    override val height: Int get() = state.delegate.height
    override val config: ImageBitmapConfig get() = state.delegate.config
    override val hasAlpha: Boolean get() = state.delegate.hasAlpha
    override val colorSpace: ColorSpace get() = state.delegate.colorSpace

    override fun prepareToDraw() {
        state.delegate.prepareToDraw()
    }

    override fun readPixels(
        buffer: IntArray,
        startX: Int,
        startY: Int,
        width: Int,
        height: Int,
        bufferOffset: Int,
        stride: Int,
    ) {
        val snapshot = state
        if (!isBindingValid(snapshot)) {
            OhosSessionBoundImageReloadScheduler.schedule(this)
            clearReadPixelsBuffer(buffer, bufferOffset, width, height)
            return
        }
        snapshot.delegate.readPixels(buffer, startX, startY, width, height, bufferOffset, stride)
    }

    private fun isBindingValid(snapshot: SessionState): Boolean {
        if (releasedFromComposition) return false
        val controllerId = snapshot.binding.controllerId ?: return true
        if (controllerId.isBlank()) return true
        if (!OhosSkiaDirectContextRegistry.isSessionBindingValidForDraw(
                controllerId,
                snapshot.binding.generation,
            )
        ) {
            return false
        }
        return snapshot.delegate.asSkiaImageOrNull()?.isClosed == false
    }
}

private fun clearReadPixelsBuffer(
    buffer: IntArray,
    bufferOffset: Int,
    width: Int,
    height: Int,
) {
    if (width <= 0 || height <= 0 || bufferOffset < 0 || bufferOffset >= buffer.size) return
    val end = minOf(
        buffer.size.toLong(),
        bufferOffset.toLong() + width.toLong() * height.toLong(),
    ).toInt()
    for (i in bufferOffset until end) {
        buffer[i] = 0
    }
}

internal fun wrapSessionBoundIfNeeded(
    bitmap: ImageBitmap,
    binding: GpuImageBitmapSessionBinding?,
    reloadContext: OhosImageReloadContext?,
): ImageBitmap {
    if (reloadContext == null || binding == null || binding.controllerId.isNullOrBlank()) {
        return bitmap
    }
    if (!ohosSessionBoundWrapEnabled()) return bitmap
    if (bitmap is OhosSessionBoundImageBitmap) return bitmap
    if (bitmap.asSkiaImageOrNull() == null) return bitmap
    return OhosSessionBoundImageBitmap(
        initial = bitmap,
        binding = binding,
        reloadContext = reloadContext,
    )
}

private fun ohosSessionBoundWrapEnabled(): Boolean =
    OhosImageLoadConfig.useNativeDmaDecodeWhenAvailable ||
        OhosImageLoadConfig.useSkiaEncodedNoCopy

internal fun finishLoadWithSessionWrap(
    bitmap: ImageBitmap?,
    binding: GpuImageBitmapSessionBinding?,
    reloadContext: OhosImageReloadContext?,
    skipSessionWrap: Boolean,
): ImageBitmap? {
    if (bitmap == null || skipSessionWrap) return bitmap
    return wrapSessionBoundIfNeeded(bitmap, binding, reloadContext)
}

/**
 * Composition accepted [bitmap] as the displayed result. SessionBound → adoptForComposition;
 * soft CPU / non-wrapper → pin so unpin can releaseSkiaBackingIfHeld.
 */
internal fun adoptDecodedImageBitmapForComposition(bitmap: ImageBitmap?) {
    when (bitmap) {
        null -> Unit
        is OhosSessionBoundImageBitmap -> bitmap.adoptForComposition()
        else -> OhosNoCopyImageBitmapPins.pinDisplayBitmap(bitmap)
    }
}

/** Composition left [bitmap] (or replaced it). Balances [adoptDecodedImageBitmapForComposition]. */
internal fun releaseDecodedImageBitmapFromComposition(bitmap: ImageBitmap?) {
    when (bitmap) {
        null -> Unit
        is OhosSessionBoundImageBitmap -> bitmap.releaseFromComposition()
        else -> OhosNoCopyImageBitmapPins.unpinDisplayBitmap(bitmap)
    }
}

/**
 * Drop a decode result that this caller will not adopt.
 *
 * For a flight-shared [OhosSessionBoundImageBitmap], does not release another painter's composition hold.
 * For raw / unadopted bitmaps, closes backing only if the bitmap is not pinned by L2 or active visible users.
 * Calling unpin here was invalid because this caller never pinned the raw bitmap (pins are only taken
 * by L2 cache insertion or composition adoption). Unpinning an unowned pin decremented other users'
 * refcount (e.g. L2 + visible painter: 2 -> 1), causing premature closure (2 -> 1 -> 0) on L2 eviction.
 */
internal fun abandonUnconsumedDecodedImageBitmap(bitmap: ImageBitmap?) {
    when (bitmap) {
        null -> Unit
        is OhosSessionBoundImageBitmap -> bitmap.abandonUnconsumed()
        else -> {
            if (!OhosNoCopyImageBitmapPins.isPinned(bitmap)) {
                bitmap.releaseSkiaBackingIfHeld()
            }
        }
    }
}

@Volatile
private var sessionBoundDrawResolverInstalled = false
private val sessionBoundDrawResolverInstallLock = platformLockObject()

internal fun installOhosSessionBoundImageBitmapDrawResolver() {
    synchronized(sessionBoundDrawResolverInstallLock) {
        if (sessionBoundDrawResolverInstalled) return
        sessionBoundDrawResolverInstalled = true
        val previous = GpuImageBitmapDrawGate.resolveForDraw
        GpuImageBitmapDrawGate.resolveForDraw = { image ->
            when (image) {
                is OhosSessionBoundImageBitmap -> image.unwrapDelegateForDraw()
                else -> previous?.invoke(image) ?: image
            }
        }
    }
}
