/*
 * Copyright 2025-2025 Huawei Technologies Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.window

import androidx.compose.runtime.Composable
import androidx.compose.runtime.InternalComposeApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.arkui.ArkUIViewController
import androidx.compose.ui.arkui.InternalArkUIViewController
import androidx.compose.ui.arkui.messenger.send
import androidx.compose.ui.graphics.kLog
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner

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

    private val _foldRegion = mutableStateOf<List<CreaseRect>>(emptyList())

    val foldRegion: List<CreaseRect>
        @Composable
        get() = _foldRegion.value

    private val _foldStatus = mutableStateOf(0)

    val foldStatus: Int
        @Composable
        get() = _foldStatus.value

    private val _isFoldable = mutableStateOf<Boolean?>(null)

    val isFoldable: Boolean?
        @Composable
        get() = _isFoldable.value

    init {
        _foldRegion.value = readFoldRegion()
        _foldStatus.value = getFoldStatusInternal(viewController)
        _isFoldable.value = getIsFoldableInternal(viewController)

        viewController.lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onCreate(owner: LifecycleOwner) {
                    if (owner is ArkUIViewController) {
                        registerFoldStatusChangeListener()
                    }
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
            _foldRegion.value = readFoldRegion()
            ""
        }
    }

    @Composable
    fun getFoldCreaseInfo(): Pair<List<CreaseRect>, Int> {
        return Pair(foldRegion, foldStatus)
    }

    @InternalComposeApi
    fun refreshFoldRegion() {
        _foldRegion.value = readFoldRegion()
    }

    private fun readFoldRegion(): List<CreaseRect> {
        return try {
            val internalController = viewController as? InternalArkUIViewController
            if (internalController != null) {
                val result = internalController.messenger.send("compose.ui:Display.getCurrentFoldCreaseRegion")
                if (result.isNullOrEmpty() || result == "null") {
                    emptyList()
                } else {
                    kLog.d("FoldCreaseManager: getCurrentFoldCreaseRegion - raw result: $result")
                    parseCreaseRegionData(result)
                }
            } else {
                emptyList()
            }
        } catch (e: Exception) {
            kLog.e("FoldCreaseManager: getCurrentFoldCreaseRegion - exception: ${e.message}")
            emptyList()
        }
    }

    private fun parseCreaseRegionData(data: String): List<CreaseRect> {
        return try {
            val parts = data.split("|")
            if (parts.isEmpty()) return emptyList()

            val creaseRects = mutableListOf<CreaseRect>()
            for (i in 1 until parts.size) {
                val rectParts = parts[i].split(",")
                if (rectParts.size == 4) {
                    val left = rectParts[0].toFloatOrNull() ?: 0f
                    val top = rectParts[1].toFloatOrNull() ?: 0f
                    val width = rectParts[2].toFloatOrNull() ?: 0f
                    val height = rectParts[3].toFloatOrNull() ?: 0f
                    creaseRects.add(CreaseRect(left, top, width, height))
                    kLog.d("FoldCreaseManager: parseCreaseRegionData - rect[$i]: left=$left, top=$top, width=$width, height=$height")
                }
            }
            kLog.d("FoldCreaseManager: parseCreaseRegionData - parsed ${creaseRects.size} crease rects")
            creaseRects
        } catch (e: Exception) {
            kLog.e("FoldCreaseManager: parseCreaseRegionData - exception: ${e.message}")
            emptyList()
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
    }
}
