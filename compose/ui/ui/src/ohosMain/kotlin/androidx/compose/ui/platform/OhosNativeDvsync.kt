/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 */

package androidx.compose.ui.platform

import androidx.compose.runtime.platformLockObject
import androidx.compose.runtime.synchronized
import androidx.compose.ui.arkui.BasicArkUIViewController
import androidx.compose.ui.arkui.InternalArkUIViewController
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_getHarmonyApiVersion
import androidx.compose.ui.arkui.utils.androidx_compose_ui_arkui_utils_native_dvsync_set_enabled
import androidx.compose.ui.graphics.kLog
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlin.concurrent.Volatile

/**
 * OHOS Native DVSync (`OH_NativeVSync_DVSyncSwitch`).
 *
 * **Strategy **: Only if [scrollPriorityOrdinal] act as **`MutatePriority.Default.ordinal`**（* *
 * [blockKindOrdinal] act as **`ScrollGesturePerformanceHook.BLOCK_KIND_VELOCITY_FLING`** the switch native。
 * drag (`UserInput`）、accessible `semanticsScrollBy`（`SEMANTICS_ANIMATED`）、`animateScrollBy` Wait for the fling-free label.
 * `Default` **Do not ** open to avoid misuse DVSync。
 *
 * **minimum API**：`OH_NativeVSync_DVSyncSwitch` Document initial version **14**; see `docs/docs/engineering/capi-native-vsync-h.md`。
 *
 * **Logging**：When [LOG_NATIVE_DVSYNC] is `true`, lifecycle and skip reasons go to [kLog] (tag `OhosNativeDvsync:`).
 * Set to `false` for release builds where string literals should be dropped (DCE-friendly).
 *
 * **Skia Native DVSync is invalid**： [NATIVE_DVSYNC_ENABLED] act as `false` The entire path no-op (release available) DCE）。
 * C++/NAPI Reserved for future retest;Fusion path is not used`render == null`）。
 */
@OptIn(ExperimentalForeignApi::class)
internal object OhosNativeDvsync {

    /** Skia `OH_NativeVSync_DVSyncSwitch` master kill-switch. */
    private const val NATIVE_DVSYNC_ENABLED = false

    private const val MIN_NATIVE_VSYNC_DVSYNC_API = 14

    /** Must stay in sync with [androidx.compose.foundation.MutatePriority.Default.ordinal]. */
    private const val MUTATE_PRIORITY_DEFAULT_ORDINAL = 0

    /** Master switch for DVSync lifecycle / skip logging. */
    private const val LOG_NATIVE_DVSYNC = false

    private val flingDepthLock = platformLockObject()
    private val flingDepthByRender = mutableMapOf<COpaquePointer, Int>()
    private val logSeqLock = platformLockObject()

    @Volatile
    private var lifecycleLogSeq: Int = 0

    private fun nextLifecycleLogId(): Int {
        synchronized(logSeqLock) {
            lifecycleLogSeq += 1
            return lifecycleLogSeq
        }
    }

    /** Debug-only labels; ordinals must match [androidx.compose.foundation.MutatePriority] declaration order. */
    private fun mutatePriorityLogName(ordinal: Int): String {
        val name = when (ordinal) {
            0 -> "Default"
            1 -> "UserInput"
            2 -> "PreventUserInput"
            else -> "?"
        }
        return "$ordinal($name)"
    }

    private fun blockKindLogName(ordinal: Int): String {
        val name = when (ordinal) {
            ScrollGesturePerformanceHook.BLOCK_KIND_UNSPECIFIED -> "UNSPECIFIED"
            ScrollGesturePerformanceHook.BLOCK_KIND_VELOCITY_FLING -> "VELOCITY_FLING"
            ScrollGesturePerformanceHook.BLOCK_KIND_SEMANTICS_ANIMATED -> "SEMANTICS_ANIMATED"
            else -> "?"
        }
        return "$ordinal($name)"
    }

    fun onScrollGestureBlock(
        active: Boolean,
        controller: InternalArkUIViewController,
        scrollPriorityOrdinal: Int,
        blockKindOrdinal: Int,
    ) {
        if (!NATIVE_DVSYNC_ENABLED) return
        val ctl = controller.id
        if (scrollPriorityOrdinal != MUTATE_PRIORITY_DEFAULT_ORDINAL) {
            if (LOG_NATIVE_DVSYNC) {
                kLog.d(
                    "OhosNativeDvsync:",
                    "skip active=$active ctl=$ctl prio=${mutatePriorityLogName(scrollPriorityOrdinal)} " +
                        "kind=${blockKindLogName(blockKindOrdinal)} " +
                        "(need prio=${mutatePriorityLogName(MUTATE_PRIORITY_DEFAULT_ORDINAL)})",
                )
            }
            return
        }
        if (blockKindOrdinal != ScrollGesturePerformanceHook.BLOCK_KIND_VELOCITY_FLING) {
            if (LOG_NATIVE_DVSYNC) {
                kLog.d(
                    "OhosNativeDvsync:",
                    "skip active=$active ctl=$ctl prio=${mutatePriorityLogName(scrollPriorityOrdinal)} " +
                        "kind=${blockKindLogName(blockKindOrdinal)} " +
                        "(need kind=${blockKindLogName(ScrollGesturePerformanceHook.BLOCK_KIND_VELOCITY_FLING)})",
                )
            }
            return
        }
        val api = androidx_compose_ui_arkui_utils_getHarmonyApiVersion()
        if (api < MIN_NATIVE_VSYNC_DVSYNC_API) {
            if (LOG_NATIVE_DVSYNC) {
                kLog.d(
                    "OhosNativeDvsync:",
                    "skip active=$active ctl=$ctl api=$api (min=$MIN_NATIVE_VSYNC_DVSYNC_API)",
                )
            }
            return
        }
        val basic = controller as? BasicArkUIViewController
        if (basic == null) {
            if (LOG_NATIVE_DVSYNC) {
                kLog.d("OhosNativeDvsync:", "skip active=$active ctl=$ctl (controller !is BasicArkUIViewController)")
            }
            return
        }
        val r = basic.render
        if (r == null) {
            if (LOG_NATIVE_DVSYNC) {
                kLog.d("OhosNativeDvsync:", "skip active=$active ctl=$ctl (render=null)")
            }
            return
        }
        val id = nextLifecycleLogId()
        val want = if (active) 1 else 0
        val depthChanged = synchronized(flingDepthLock) {
            val prev = flingDepthByRender.getOrPut(r) { 0 }
            val next = if (active) prev + 1 else (prev - 1).coerceAtLeast(0)
            flingDepthByRender[r] = next
            when {
                prev == 0 && next > 0 -> true
                prev > 0 && next == 0 -> true
                else -> false
            }
        }
        if (!depthChanged) {
            if (LOG_NATIVE_DVSYNC) {
                kLog.d(
                    "OhosNativeDvsync:",
                    "#$id skip nested ctl=$ctl active=$active depth=${flingDepthByRender[r]}",
                )
            }
            return
        }
        if (LOG_NATIVE_DVSYNC) {
            kLog.i(
                "OhosNativeDvsync:",
                "#$id native_dvsync_set_enabled ctl=$ctl active=$active enable=$want " +
                    "prio=${mutatePriorityLogName(scrollPriorityOrdinal)} " +
                    "kind=${blockKindLogName(blockKindOrdinal)} api=$api render=$r",
            )
        }
        androidx_compose_ui_arkui_utils_native_dvsync_set_enabled(r, want)
    }

    fun releaseForRender(render: COpaquePointer?) {
        if (!NATIVE_DVSYNC_ENABLED) return
        if (render == null) {
            if (LOG_NATIVE_DVSYNC) {
                kLog.d("OhosNativeDvsync:", "releaseForRender: render=null (no-op)")
            }
            return
        }
        synchronized(flingDepthLock) {
            flingDepthByRender.remove(render)
        }
        val id = nextLifecycleLogId()
        if (LOG_NATIVE_DVSYNC) {
            kLog.i(
                "OhosNativeDvsync:",
                "#$id releaseForRender render=$render -> native disable+destroy",
            )
        }
        androidx_compose_ui_arkui_utils_native_dvsync_set_enabled(render, 0)
    }
}
