/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.arkui.window

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.kLog

/**
 * HarmonyOS window orientation enum.
 */
enum class WindowOrientation(val value: Int) {
    /** Unspecified, decided by system. */
    UNSPECIFIED(0),
    /** Portrait. */
    PORTRAIT(1),
    /** Landscape. */
    LANDSCAPE(2),
    /** Inverted portrait. */
    PORTRAIT_INVERTED(3),
    /** Inverted landscape. */
    LANDSCAPE_INVERTED(4),
    /** Auto-rotate in all directions. */
    AUTO_ROTATION(5),
    /** Auto-rotate in portrait directions only. */
    AUTO_ROTATION_PORTRAIT(6),
    /** Auto-rotate in landscape directions only. */
    AUTO_ROTATION_LANDSCAPE(7),
    /** Auto-rotate, affected by system rotation lock. */
    AUTO_ROTATION_RESTRICTED(8),
    /** Portrait auto-rotate, affected by system rotation lock. */
    AUTO_ROTATION_PORTRAIT_RESTRICTED(9),
    /** Landscape auto-rotate, affected by system rotation lock. */
    AUTO_ROTATION_LANDSCAPE_RESTRICTED(10),
    /** Lock current orientation. */
    LOCKED(11),
    /** Auto-rotate unspecified, decided by system. */
    AUTO_ROTATION_UNSPECIFIED(12),
    /** User-rotated to portrait, then follow sensor. */
    USER_ROTATION_PORTRAIT(13),
    /** User-rotated to landscape, then follow sensor. */
    USER_ROTATION_LANDSCAPE(14),
    /** User-rotated to inverted portrait, then follow sensor. */
    USER_ROTATION_PORTRAIT_INVERTED(15),
    /** User-rotated to inverted landscape, then follow sensor. */
    USER_ROTATION_LANDSCAPE_INVERTED(16),
    /** Follow desktop mode. */
    FOLLOW_DESKTOP(17);

    companion object {
        /** Find enum by raw int value. Returns null if not found. */
        fun fromValue(value: Int): WindowOrientation? =
            entries.find { it.value == value }
    }
}

/**
 * Whether this [WindowOrientation] is landscape.
 */
val WindowOrientation.isLandscape: Boolean
    get() = when (this) {
        WindowOrientation.LANDSCAPE,
        WindowOrientation.LANDSCAPE_INVERTED,
        WindowOrientation.USER_ROTATION_LANDSCAPE,
        WindowOrientation.USER_ROTATION_LANDSCAPE_INVERTED,
        WindowOrientation.AUTO_ROTATION_LANDSCAPE,
        WindowOrientation.AUTO_ROTATION_LANDSCAPE_RESTRICTED -> true
        else -> false
    }

/**
 * HarmonyOS window orientation manager.
 *
 * This is now a compatibility facade that delegates preferred-orientation access to the
 * active [WindowStageManager].
 */
object WindowOrientationManager {
    private const val TAG = "WindowOrientationManager"

    /**
     * Compose state for current preferred orientation.
     *
     * Delegates to the active [WindowStageManager] when available. Falls back to a local state
     * before the window stage bridge is ready.
     */
    private val _preferredOrientation = mutableStateOf(WindowOrientation.UNSPECIFIED)
    private var pendingPreferredOrientation: WindowOrientation? = null
    val preferredOrientation: State<WindowOrientation>
        get() = currentManager()?.preferredOrientationState ?: _preferredOrientation

    // Reads follow the request recipient. If nobody participates, keep window queries available.
    private fun currentManager(): WindowStageManager? =
        WindowStageManager.rotationManagerOrNull() ?: WindowStageManager.activeManagerOrNull()

    /**
     * Sets preferred window orientation.
     *
     * @param orientation target orientation
     */
    fun setPreferredOrientation(orientation: WindowOrientation) {
        val manager = WindowStageManager.rotationManagerOrNull()
        if (manager == null) {
            _preferredOrientation.value = orientation
            pendingPreferredOrientation = orientation
            kLog.w("$TAG: setPreferredOrientation before WindowStageManager is ready, caching requested value only")
            return
        }
        pendingPreferredOrientation = null
        manager.setPreferredOrientation(orientation)
    }

    /**
     * Gets current preferred window orientation.
     *
     * @return current orientation, or [WindowOrientation.UNSPECIFIED] on failure
     */
    fun getPreferredOrientation(): WindowOrientation {
        val manager = currentManager() ?: return _preferredOrientation.value
        return manager.getPreferredOrientation()
    }

    /**
     * Gets current physical display orientation from display.getDefaultDisplaySync().
     *
     * Display orientation values:
     * 0 = PORTRAIT, 1 = LANDSCAPE, 2 = PORTRAIT_INVERTED, 3 = LANDSCAPE_INVERTED
     *
     * @return display orientation value, or 0 (PORTRAIT) on failure
     */
    fun getDisplayOrientation(): Int {
        val manager = currentManager() ?: return 0
        return manager.getDisplayOrientation()
    }

    internal fun consumePendingPreferredOrientation(): WindowOrientation? {
        val pending = pendingPreferredOrientation
        pendingPreferredOrientation = null
        return pending
    }
}
