/*
 * Copyright 2026 The Android Open Source Project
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

package androidx.compose.ui.platform

import androidx.compose.ui.platform.MemoryReclaimSeverity.Hard
import androidx.compose.ui.platform.MemoryReclaimSeverity.Normal
import androidx.compose.ui.platform.MemoryReclaimSeverity.Soft
import androidx.compose.ui.platform.MemoryReclaimSource.Manual
import androidx.compose.ui.platform.MemoryReclaimSource.System
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Covers the reclaim-mapping / gating logic used by `feat(ohos/memory): implement
 * ComposeMemoryReclaim` and `refactor(ohos/memory): drop hide-time inline deep GPU reclaim`.
 */
class OhosMemoryReclaimMappingTest {
    private var restoreAuto: Boolean? = null
    private var restoreSystem: Boolean? = null

    @AfterTest
    fun restorePolicyFlags() {
        restoreAuto?.let { OhosImageMemoryPolicy.autoMemoryReclaimEnabled = it }
        restoreSystem?.let { OhosImageMemoryPolicy.systemLowMemoryReclaimEnabled = it }
        restoreAuto = null
        restoreSystem = null
    }

    private fun setPolicyFlags(auto: Boolean, system: Boolean) {
        if (restoreAuto == null) restoreAuto = OhosImageMemoryPolicy.autoMemoryReclaimEnabled
        if (restoreSystem == null) {
            restoreSystem = OhosImageMemoryPolicy.systemLowMemoryReclaimEnabled
        }
        OhosImageMemoryPolicy.autoMemoryReclaimEnabled = auto
        OhosImageMemoryPolicy.systemLowMemoryReclaimEnabled = system
    }

    @Test
    fun severityAndLevelRoundTrip() {
        assertEquals(LowMemoryLevel.Moderate, Soft.toLowMemoryLevel())
        assertEquals(LowMemoryLevel.Low, Normal.toLowMemoryLevel())
        assertEquals(LowMemoryLevel.Critical, Hard.toLowMemoryLevel())
        listOf(Soft, Normal, Hard).forEach { severity ->
            assertEquals(severity, severity.toLowMemoryLevel().toSeverity())
        }
    }

    @Test
    fun ohosMemoryLevelMapping() {
        assertEquals(LowMemoryLevel.Moderate, mapOhosMemoryLevelToLowMemoryLevel(0))
        assertEquals(LowMemoryLevel.Low, mapOhosMemoryLevelToLowMemoryLevel(1))
        assertEquals(LowMemoryLevel.Critical, mapOhosMemoryLevelToLowMemoryLevel(2))
        // Forward-compatible tier + unknown values stay conservative.
        assertEquals(LowMemoryLevel.Critical, mapOhosMemoryLevelToLowMemoryLevel(3))
        assertEquals(LowMemoryLevel.Moderate, mapOhosMemoryLevelToLowMemoryLevel(99))
        assertEquals(LowMemoryLevel.Moderate, mapOhosMemoryLevelToLowMemoryLevel(-1))
    }

    @Test
    fun androidTrimSpaceDetection() {
        assertFalse(isLikelyAndroidTrimMemoryRaw(4))
        assertTrue(isLikelyAndroidTrimMemoryRaw(5))
        assertTrue(isLikelyAndroidTrimMemoryRaw(80))
    }

    @Test
    fun foregroundTrimMapping() {
        assertEquals(LowMemoryLevel.Moderate, mapAndroidTrimMemoryRawToLowMemoryLevel(0, true))
        assertEquals(LowMemoryLevel.Moderate, mapAndroidTrimMemoryRawToLowMemoryLevel(9, true))
        assertEquals(LowMemoryLevel.Low, mapAndroidTrimMemoryRawToLowMemoryLevel(10, true))
        assertEquals(LowMemoryLevel.Low, mapAndroidTrimMemoryRawToLowMemoryLevel(14, true))
        assertEquals(LowMemoryLevel.Critical, mapAndroidTrimMemoryRawToLowMemoryLevel(15, true))
        assertEquals(LowMemoryLevel.Critical, mapAndroidTrimMemoryRawToLowMemoryLevel(19, true))
    }

    /**
     * P1: scroll-settle soft purge runs inside ComposeSceneRender.flush on Main (serial) or the
     * render thread (parallel). Must not submit(syncCpu=true) or input/frames stall.
     */
    @Test
    fun foregroundInPipelineGpuPurge_mustNotSyncCpu() {
        assertFalse(gpuPurgeSubmitSyncCpu(foregroundInPipeline = true))
        assertTrue(gpuPurgeSubmitSyncCpu(foregroundInPipeline = false))
    }

    @Test
    fun backgroundTrimMapping() {
        assertEquals(LowMemoryLevel.Moderate, mapAndroidTrimMemoryRawToLowMemoryLevel(19, false))
        assertEquals(LowMemoryLevel.Moderate, mapAndroidTrimMemoryRawToLowMemoryLevel(20, false))
        assertEquals(LowMemoryLevel.Moderate, mapAndroidTrimMemoryRawToLowMemoryLevel(39, false))
        assertEquals(LowMemoryLevel.Low, mapAndroidTrimMemoryRawToLowMemoryLevel(40, false))
        assertEquals(LowMemoryLevel.Low, mapAndroidTrimMemoryRawToLowMemoryLevel(59, false))
        assertEquals(LowMemoryLevel.Critical, mapAndroidTrimMemoryRawToLowMemoryLevel(60, false))
        assertEquals(LowMemoryLevel.Critical, mapAndroidTrimMemoryRawToLowMemoryLevel(80, false))
    }

    @Test
    fun masterSwitchDisablesEveryDispatch() {
        setPolicyFlags(auto = false, system = true)
        assertFalse(OhosImageMemoryPolicy.shouldHonorCurrentReclaimDispatch())
        var invoked = false
        val cb = OnLowMemoryCallback { _, _ -> invoked = true }
        LowMemoryMonitor.addCallback(cb)
        try {
            ComposeMemoryReclaim.request(Hard, System)
        } finally {
            LowMemoryMonitor.removeCallback(cb)
        }
        assertFalse(invoked, "auto disabled must short-circuit before dispatch")
    }

    @Test
    fun systemSourceNeedsSystemSwitch() {
        setPolicyFlags(auto = true, system = false)
        assertNull(ComposeMemoryReclaim.currentSource(), "outside request there is no source")
        assertFalse(OhosImageMemoryPolicy.shouldHonorCurrentReclaimDispatch())
        assertFalse(OhosImageMemoryPolicy.systemLowMemoryReclaimActive())
        assertTrue(OhosImageMemoryPolicy.autoMemoryReclaimActive())
    }

    @Test
    fun manualSourceOnlyNeedsMasterSwitch() {
        setPolicyFlags(auto = true, system = false)
        var seenSource: MemoryReclaimSource? = null
        var seenHonored: Boolean? = null
        val cb = OnLowMemoryCallback { _, _ ->
            seenSource = ComposeMemoryReclaim.currentSource()
            seenHonored = OhosImageMemoryPolicy.shouldHonorCurrentReclaimDispatch()
        }
        LowMemoryMonitor.addCallback(cb)
        try {
            ComposeMemoryReclaim.request(Soft, Manual)
        } finally {
            LowMemoryMonitor.removeCallback(cb)
        }
        assertEquals(Manual, seenSource)
        assertEquals(true, seenHonored)
    }

    @Test
    fun hostRawLevelRoutesToSystemSource() {
        setPolicyFlags(auto = true, system = true)
        var seenSource: MemoryReclaimSource? = null
        var seenLevel: LowMemoryLevel? = null
        val cb = OnLowMemoryCallback { level, _ ->
            seenSource = ComposeMemoryReclaim.currentSource()
            seenLevel = level
        }
        LowMemoryMonitor.addCallback(cb)
        try {
            // 2 is inside the HarmonyOS MemoryLevel space (0/1/2) => Critical.
            ComposeMemoryReclaim.requestFromHostRawLevel(2)
        } finally {
            LowMemoryMonitor.removeCallback(cb)
        }
        assertEquals(System, seenSource)
        assertEquals(LowMemoryLevel.Critical, seenLevel)
    }

    @Test
    fun trimDelayContracts() {
        assertEquals(2_000L, OhosImageMemoryPolicy.HIDE_TRIM_DELAY_MS)
        assertEquals(400L, OhosImageMemoryPolicy.NAV_TRANSITION_TRIM_DELAY_MS)
    }
}
