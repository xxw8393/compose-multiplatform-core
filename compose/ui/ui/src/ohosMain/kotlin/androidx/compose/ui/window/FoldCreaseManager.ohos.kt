/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.window

import androidx.compose.runtime.Composable
import androidx.compose.runtime.InternalComposeApi
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.arkui.ArkUIViewController
import androidx.compose.ui.arkui.BasicArkUIViewController
import androidx.compose.ui.arkui.InternalArkUIViewController
import androidx.compose.ui.arkui.messenger.send
import androidx.compose.ui.graphics.kLog
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import kotlin.math.roundToInt

/**
 * Represents a crease rectangle in pixels.
 *
 * Note: Regular class instead of data class to avoid Kotlin/Native IR linkage issues
 * with auto-generated component functions in cross-module scenarios.
 */
public class CreaseRect(
    public val left: Float = 0f,
    public val top: Float = 0f,
    public val width: Float = 0f,
    public val height: Float = 0f
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other == null || this::class != other::class) return false
        other as CreaseRect
        if (left != other.left) return false
        if (top != other.top) return false
        if (width != other.width) return false
        if (height != other.height) return false
        return true
    }

    override fun hashCode(): Int {
        var result = left.hashCode()
        result = 31 * result + top.hashCode()
        result = 31 * result + width.hashCode()
        result = 31 * result + height.hashCode()
        return result
    }

    override fun toString(): String {
        return "CreaseRect(left=$left, top=$top, width=$width, height=$height)"
    }
}

/** Maps the Compose host into the display space in which the fold crease is reported. */
@Composable
@InternalComposeApi
fun rememberComposeHostDisplayOriginPx(viewController: ArkUIViewController): IntOffset? {
    val controller = viewController as? BasicArkUIViewController ?: return null
    val hostOffset = controller.foldHostOffsetPx.value ?: return null
    val manager = FoldCreaseManager.getInstance(viewController)
    val foldDisplay = manager.foldDisplayGeometry ?: return null
    val messenger = (viewController as? InternalArkUIViewController)?.messenger ?: return null
    val reply = controller.foldWindowGeometryReply.value
    if (reply == null) {
        // The initial ArkTS push can precede receiver registration. Query once
        // after composition; later window changes arrive through the push path.
        LaunchedEffect(viewController) {
            if (controller.foldWindowGeometryReply.value == null) {
                val initialReply = try {
                    messenger.send("compose.ui:WindowStage.getWindowRect")
                } catch (_: Exception) {
                    null
                }
                controller.foldWindowGeometryReply.value = initialReply?.takeIf { it.isNotEmpty() }
            }
        }
        return null
    }
    val windowGeometry = validatedComposeHostDisplayGeometry(foldDisplay, hostOffset, reply)
        ?: return null
    SideEffect {
        manager.recordVerifiedFoldDisplay(foldDisplay.verifiedWith(windowGeometry))
    }
    return windowGeometry.hostOriginPx
}

internal data class ValidatedComposeHostDisplayGeometry(
    val hostOriginPx: IntOffset,
    val displaySizePx: IntSize,
    val windowRect: FoldWindowRect,
)

internal data class FoldWindowRect(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
)

internal fun validatedComposeHostDisplayGeometry(
    foldDisplay: FoldDisplayGeometry,
    hostOffset: IntOffset,
    windowReply: String?,
): ValidatedComposeHostDisplayGeometry? {
    val reply = windowReply ?: return null
    val fields = reply.split(',')
    if (fields.size != 7 || fields[4].toLongOrNull() != foldDisplay.displayId) return null
    val values = fields.take(4).map {
        it.toFloatOrNull()?.takeIf { value -> value.isFinite() } ?: return null
    }
    if (values[2] <= 0f || values[3] <= 0f) return null
    val windowRect = FoldWindowRect(values[0], values[1], values[2], values[3])
    if (foldDisplay.verifiedWindowRect != null && foldDisplay.verifiedWindowRect != windowRect) {
        return null
    }
    val displayWidth = fields[5].toIntOrNull()?.takeIf { it > 0 } ?: return null
    val displayHeight = fields[6].toIntOrNull()?.takeIf { it > 0 } ?: return null
    val currentSize = IntSize(displayWidth, displayHeight)
    val expectedSize = foldDisplay.verifiedDisplaySizePx
    if (expectedSize != null && expectedSize != currentSize) return null
    return ValidatedComposeHostDisplayGeometry(
        IntOffset(values[0].roundToInt() + hostOffset.x, values[1].roundToInt() + hostOffset.y),
        currentSize,
        windowRect,
    )
}

internal data class FoldRegionSnapshot(
    val displayId: Long? = null,
    val rects: List<CreaseRect> = emptyList(),
    val displaySizePx: IntSize? = null,
    val source: String = "unknown",
)

internal data class FoldDisplayGeometry(
    val displayId: Long,
    /** Only live crease data supplies the size used for coordinate inversion. */
    val displaySizePx: IntSize?,
    /** Independently validated against the current window; also available for legacy creases. */
    val verifiedDisplaySizePx: IntSize? = displaySizePx,
    val verifiedWindowRect: FoldWindowRect? = null,
)

internal fun FoldDisplayGeometry.verifiedWith(
    window: ValidatedComposeHostDisplayGeometry,
): FoldDisplayGeometry = copy(
    verifiedDisplaySizePx = window.displaySizePx,
    verifiedWindowRect = window.windowRect,
)

/** Keep complete display geometry across a failed crease query for window validation. */
internal fun foldDisplayGeometryFor(
    region: FoldRegionSnapshot,
    lastValid: FoldDisplayGeometry?,
): FoldDisplayGeometry? = region.displayId?.let {
    FoldDisplayGeometry(it, region.displaySizePx)
} ?: lastValid?.takeIf { it.verifiedDisplaySizePx != null && it.verifiedWindowRect != null }

/**
 * Get fold status of foldable device (for ui-adaptive module to call).
 */
@InternalComposeApi
fun getIsFoldableInternal(viewController: ArkUIViewController): Boolean? {
    return try {
        val internalController = viewController as? InternalArkUIViewController
        if (internalController != null) {
            internalController.messenger.send("compose.ui:Display.isFoldable")?.toBooleanStrictOrNull()
        } else {
            kLog.e("Display: isFoldable failed - viewController is not InternalArkUIViewController")
            null
        }
    } catch (e: Exception) {
        kLog.e("Display: isFoldable exception: ${e.message}")
        null
    }
}

@InternalComposeApi
fun getFoldStatusInternal(viewController: ArkUIViewController): Int {
    return try {
        val internalController = viewController as? InternalArkUIViewController
        if (internalController != null) {
            val result = internalController.messenger.send("compose.ui:Display.getFoldStatus")
            result?.toIntOrNull() ?: 0
        } else {
            kLog.e("Display: getFoldStatus failed - viewController is not InternalArkUIViewController")
            0
        }
    } catch (e: Exception) {
        kLog.e("Display: getFoldStatus exception: ${e.message}")
        0
    }
}

/** Manager for fold crease area and fold status. */
@InternalComposeApi
class FoldCreaseManager private constructor(private val viewController: ArkUIViewController) {

    private val _foldRegion = mutableStateOf(FoldRegionSnapshot())
    private val _lastVerifiedFoldDisplay = mutableStateOf<FoldDisplayGeometry?>(null)

    val foldRegion: List<CreaseRect>
        @Composable
        get() = _foldRegion.value.rects

    val foldDisplayId: Long?
        @Composable
        get() = foldDisplayGeometry?.displayId

    val foldDisplaySizePx: IntSize?
        @Composable
        get() = foldDisplayGeometry?.displaySizePx

    internal val foldDisplayGeometry: FoldDisplayGeometry?
        @Composable
        get() {
            val region = _foldRegion.value
            return foldDisplayGeometryFor(
                region,
                if (region.displayId == null) _lastVerifiedFoldDisplay.value else null,
            )
        }

    private val _foldStatus = mutableStateOf(0)

    val foldStatus: Int
        @Composable
        get() = _foldStatus.value

    private val _isFoldable = mutableStateOf<Boolean?>(null)

    val isFoldable: Boolean?
        @Composable
        get() = _isFoldable.value

    init {
        updateFoldRegion()
        _foldStatus.value = getFoldStatusInternal(viewController)
        _isFoldable.value = getIsFoldableInternal(viewController)

        viewController.lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onCreate(owner: LifecycleOwner) {
                    if (owner is ArkUIViewController) {
                        registerFoldStatusChangeListener()
                    }
                }

                override fun onDestroy(owner: LifecycleOwner) {
                    owner.lifecycle.removeObserver(this)
                    remove(viewController)
                }
            }
        )
    }

    private fun registerFoldStatusChangeListener() {
        val internalController = viewController as? InternalArkUIViewController
        if (internalController == null) {
            kLog.e("FoldCreaseManager: viewController is not InternalArkUIViewController, cannot register listener")
            return
        }

        internalController.messenger.onReceive("compose.ui:Display.onFoldStatusChange") { message ->
            val newStatus = message.toIntOrNull() ?: 0
            _foldStatus.value = newStatus
            androidx.compose.ui.platform.textinput.OhosImeGeometryReconciler
                .onDisplayGeometryChanged("foldStatus:$newStatus")
            updateFoldRegion()
            ""
        }
        internalController.messenger.onReceive("compose.ui:Display.onFoldDisplayModeChange") { _ ->
            updateFoldRegion()
            ""
        }
    }

    @Composable
    fun getFoldCreaseInfo(): Pair<List<CreaseRect>, Int> {
        return Pair(foldRegion, foldStatus)
    }

    @InternalComposeApi
    fun refreshFoldRegion() {
        updateFoldRegion()
    }

    private fun updateFoldRegion() {
        _foldRegion.value = readFoldRegion()
    }

    internal fun recordVerifiedFoldDisplay(geometry: FoldDisplayGeometry) {
        if (_lastVerifiedFoldDisplay.value != geometry) {
            _lastVerifiedFoldDisplay.value = geometry
        }
    }

    private fun readFoldRegion(): FoldRegionSnapshot {
        return try {
            val internalController = viewController as? InternalArkUIViewController
            if (internalController != null) {
                val result = internalController.messenger.send("compose.ui:Display.getCurrentFoldCreaseRegion")
                if (result.isNullOrEmpty() || result == "null") {
                    FoldRegionSnapshot()
                } else {
                    kLog.d("FoldCreaseManager: getCurrentFoldCreaseRegion - raw result: $result")
                    parseCreaseRegionData(result)
                }
            } else {
                FoldRegionSnapshot()
            }
        } catch (e: Exception) {
            kLog.e("FoldCreaseManager: getCurrentFoldCreaseRegion - exception: ${e.message}")
            FoldRegionSnapshot()
        }
    }

    private fun parseCreaseRegionData(data: String): FoldRegionSnapshot {
        return try {
            val parts = data.split("|")
            val sourceSuffix = parts.lastOrNull()?.takeIf { it.startsWith("source=") }
            val source = sourceSuffix?.substringAfter("source=") ?: "legacy"
            val idIndex = 0
            val rectEnd = if (sourceSuffix != null) parts.lastIndex else parts.size
            val displayId = parts.getOrNull(idIndex)?.toLongOrNull()
                ?: return FoldRegionSnapshot()
            var displaySizePx: IntSize? = null

            val creaseRects = mutableListOf<CreaseRect>()
            for (i in idIndex + 1 until rectEnd) {
                if (parts[i].startsWith("displaySize=")) {
                    val size = parts[i].substringAfter("displaySize=").split(',')
                    if (size.size != 2) return FoldRegionSnapshot()
                    val width = size[0].toIntOrNull() ?: return FoldRegionSnapshot()
                    val height = size[1].toIntOrNull() ?: return FoldRegionSnapshot()
                    if (width <= 0 || height <= 0) return FoldRegionSnapshot()
                    displaySizePx = IntSize(width, height)
                    continue
                }
                val rectParts = parts[i].split(",")
                if (rectParts.size == 4) {
                    val values = rectParts.map { field ->
                        field.toFloatOrNull()?.takeIf { it.isFinite() }
                    }
                    if (values.any { it == null }) return FoldRegionSnapshot()
                    val left = values[0]!!
                    val top = values[1]!!
                    val width = values[2]!!
                    val height = values[3]!!
                    if (width <= 0f || height <= 0f) return FoldRegionSnapshot()
                    creaseRects.add(CreaseRect(left, top, width, height))
                    kLog.d("FoldCreaseManager: parseCreaseRegionData - rect[$i]: left=$left, top=$top, width=$width, height=$height")
                } else return FoldRegionSnapshot()
            }
            kLog.d("FoldCreaseManager: parsed ${creaseRects.size} $source crease rects on display $displayId")
            FoldRegionSnapshot(displayId, creaseRects, displaySizePx, source)
        } catch (e: Exception) {
            kLog.e("FoldCreaseManager: parseCreaseRegionData - exception: ${e.message}")
            FoldRegionSnapshot()
        }
    }

    companion object {
        private val instances = mutableMapOf<ArkUIViewController, FoldCreaseManager>()

        @InternalComposeApi
        fun getInstance(viewController: ArkUIViewController): FoldCreaseManager {
            return instances.getOrPut(viewController) {
                FoldCreaseManager(viewController)
            }
        }

        internal fun remove(viewController: ArkUIViewController) {
            instances.remove(viewController)
        }
    }
}
