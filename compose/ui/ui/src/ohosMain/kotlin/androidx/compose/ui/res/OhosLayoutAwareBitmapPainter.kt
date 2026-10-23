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

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmapOrNull
import androidx.compose.ui.graphics.asSkiaImageOrNull
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.util.fastRoundToInt

@Immutable
internal data class OhosPainterSourceIdentity(
    val sourceKey: String,
    val resourceManagerGeneration: Long,
)

@Immutable
internal data class OhosPainterRequest(
    val sourceIdentity: OhosPainterSourceIdentity,
    val decodeKey: OhosPainterDecodeKey,
    val intrinsicSize: Size,
)

@Immutable
internal data class OhosPainterRequestToken(val generation: Long, val request: OhosPainterRequest)

@Immutable
internal data class OhosPresentedFrame(
    val request: OhosPainterRequest?,
    val bitmap: ImageBitmap,
    val intrinsicSize: Size,
) {
    val sourceIdentity: OhosPainterSourceIdentity?
        get() = request?.sourceIdentity
}

/**
 * Auto-target painter: layout size via [Modifier.ohosImageDecodeLayout]; draw size as fallback.
 */
internal class OhosAutoTargetPainter(
    val decodeTarget: OhosImageDecodeTarget,
    bitmap: ImageBitmap?,
    intrinsicHint: Size? = null,
    private val preferIntrinsicHintAfterDecode: Boolean = false,
) : Painter() {
    private val initialIntrinsicSize = resolveInitialIntrinsicSize(bitmap, intrinsicHint)
    private var presentedFrameState by
        mutableStateOf(
            bitmap?.let {
                OhosPresentedFrame(
                    request = null,
                    bitmap = it,
                    intrinsicSize = initialIntrinsicSize,
                )
            }
        )
    private var pendingIntrinsicSizeState by mutableStateOf(intrinsicHint.validOrNull())
    private var currentRequestToken: OhosPainterRequestToken? = null
    private var nextRequestGeneration = 0L
    private var pinnedDelegate: ImageBitmap? = null
    private var localAlpha = 1f
    private var localColorFilter: ColorFilter? = null

    internal val currentBitmap: ImageBitmap?
        get() = presentedFrameState?.bitmap

    internal val presentedFrame: OhosPresentedFrame?
        get() = presentedFrameState

    internal fun isReadyFor(request: OhosPainterRequest): Boolean {
        val frame = presentedFrameState ?: return false
        if (frame.request != request) return false
        val bmp = frame.bitmap
        val skia = bmp.asSkiaImageOrNull()
        if (skia != null && skia.isClosed) return false
        val skiaBmp = bmp.asSkiaBitmapOrNull()
        if (skiaBmp != null && skiaBmp.isClosed) return false
        return true
    }

    /**
     * Starts a request once. Ordinary recomposition with an equal request reuses the same token.
     */
    internal fun beginRequest(request: OhosPainterRequest): OhosPainterRequestToken {
        if (currentRequestToken?.request == request) {
            currentRequestToken?.let {
                return it
            }
        }
        val token = OhosPainterRequestToken(generation = ++nextRequestGeneration, request = request)
        currentRequestToken = token
        if (presentedFrameState == null) {
            pendingIntrinsicSizeState = request.intrinsicSize.validOrNull()
        }
        return token
    }

    /** Commits bitmap and intrinsic atomically only while [token] is still the current request. */
    internal fun commitIfCurrent(token: OhosPainterRequestToken, bitmap: ImageBitmap): Boolean {
        if (currentRequestToken != token) return false
        val delegate = displayDelegateForPin(bitmap)
        val previous = pinnedDelegate
        if (previous !== delegate) {
            OhosNoCopyImageBitmapPins.pin(delegate)
            pinnedDelegate = delegate
        }
        val frame =
            OhosPresentedFrame(
                request = token.request,
                bitmap = bitmap,
                intrinsicSize = token.request.intrinsicSize,
            )
        presentedFrameState = frame
        pendingIntrinsicSizeState = frame.intrinsicSize.validOrNull()
        if (previous != null && previous !== delegate) {
            OhosNoCopyImageBitmapPins.unpin(previous)
        }
        return true
    }

    /** Drops the committed frame and its pin; call when the painter leaves composition. */
    internal fun releaseCommittedFrame() {
        currentRequestToken = null
        presentedFrameState = null
        val previous = pinnedDelegate ?: return
        pinnedDelegate = null
        OhosNoCopyImageBitmapPins.unpin(previous)
    }

    /**
     * Applies a failure only to the current request and never lets a different resource impersonate
     * it.
     */
    internal fun failIfCurrent(token: OhosPainterRequestToken, error: Throwable): Boolean {
        if (currentRequestToken != token) return false
        if (presentedFrameState?.sourceIdentity != token.request.sourceIdentity) {
            presentedFrameState = null
            pendingIntrinsicSizeState = token.request.intrinsicSize.validOrNull()
            pinnedDelegate?.let {
                pinnedDelegate = null
                OhosNoCopyImageBitmapPins.unpin(it)
            }
        }
        return true
    }

    override val intrinsicSize: Size
        get() {
            return presentedFrameState?.intrinsicSize?.validOrNull()
                ?: pendingIntrinsicSizeState
                ?: Size.Unspecified
        }

    override fun applyAlpha(alpha: Float): Boolean {
        localAlpha = alpha
        return true
    }

    override fun applyColorFilter(colorFilter: ColorFilter?): Boolean {
        localColorFilter = colorFilter
        return true
    }

    override fun DrawScope.onDraw() {
        if (!decodeTarget.layoutReported) {
            decodeTarget.updateDecodeTargetSize(
                widthPx = size.width.fastRoundToInt(),
                heightPx = size.height.fastRoundToInt(),
                fromLayout = false,
            )
        }
        val bmp = presentedFrameState?.bitmap ?: return
        drawImage(
            image = bmp,
            dstSize = IntSize(
                size.width.fastRoundToInt(),
                size.height.fastRoundToInt(),
            ),
            alpha = localAlpha,
            colorFilter = localColorFilter,
        )
    }

    private fun resolveInitialIntrinsicSize(bitmap: ImageBitmap?, intrinsicHint: Size?): Size {
        val validIntrinsicHint = intrinsicHint.validOrNull()
        if (preferIntrinsicHintAfterDecode && validIntrinsicHint != null) {
            return validIntrinsicHint
        }
        return bitmap?.let { Size(it.width.toFloat(), it.height.toFloat()) }
            ?: validIntrinsicHint
            ?: Size.Unspecified
    }
}

private fun Size?.validOrNull(): Size? = this?.takeIf { it.width > 0f && it.height > 0f }
