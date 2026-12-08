/*
 * Copyright 2026-2026 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.window

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WindowDecorProbeTest {
    @Test
    fun onlyExactCapabilityCodeIsPermanentlyUnsupported() {
        assertTrue(
            isWindowDecorUnsupported(WindowDecorProbeFailure(801, "Capability not supported"))
        )
        assertFalse(isWindowDecorUnsupported(WindowDecorProbeFailure(1801, "error 801 in details")))
        assertFalse(
            isWindowDecorUnsupported(WindowDecorProbeFailure(1300002, "window state is abnormal"))
        )
        assertFalse(
            isWindowDecorUnsupported(WindowDecorProbeFailure(null, "Capability not supported 801"))
        )
    }

    @Test
    fun windowChromeNotifierStopsCallingRemovedListeners() {
        var refreshes = 0
        val listener: () -> Unit = { refreshes++ }
        WindowChromeChangeNotifier.add(listener)
        try {
            WindowChromeChangeNotifier.notifyChanged()
            assertEquals(1, refreshes)
        } finally {
            WindowChromeChangeNotifier.remove(listener)
        }
        WindowChromeChangeNotifier.notifyChanged()
        assertEquals(1, refreshes)
    }

    @Test
    fun immersiveLayoutMergeTogglesWhenLayoutFullScreenFlipsAtRuntime() {
        // setWindowLayoutFullScreen(true) flips isLayoutFullScreen immediately while
        // getImmersiveModeEnabledState (API 18 immersive mode) may still report false.
        assertEquals(
            true,
            mergeImmersiveLayoutSignals(layoutFullScreen = true, immersiveModeEnabled = false)
        )
        assertEquals(
            true,
            mergeImmersiveLayoutSignals(layoutFullScreen = true, immersiveModeEnabled = null)
        )
    }

    @Test
    fun immersiveLayoutMergeKeepsImmersiveModeSignalWhenLayoutQueryFails() {
        assertEquals(
            true,
            mergeImmersiveLayoutSignals(layoutFullScreen = null, immersiveModeEnabled = true)
        )
    }

    @Test
    fun immersiveLayoutMergeIsFalseOnlyWhenBothSignalsAreFalse() {
        assertEquals(
            false,
            mergeImmersiveLayoutSignals(layoutFullScreen = false, immersiveModeEnabled = false)
        )
        assertEquals(
            false,
            mergeImmersiveLayoutSignals(layoutFullScreen = false, immersiveModeEnabled = null)
        )
        assertEquals(
            false,
            mergeImmersiveLayoutSignals(layoutFullScreen = null, immersiveModeEnabled = false)
        )
    }

    @Test
    fun immersiveLayoutMergeIsNullOnlyWhenBothQueriesFail() {
        assertNull(
            mergeImmersiveLayoutSignals(layoutFullScreen = null, immersiveModeEnabled = null)
        )
    }
}
