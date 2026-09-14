/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

/**
 * Schedules [block] on the next non-prefetch [ChoreographerManager] vsync callback.
 *
 * Unlike [androidx.compose.runtime.withFrameNanos] from a [androidx.compose.runtime.LaunchedEffect]
 * (which resumes on the Recomposer [androidx.compose.runtime.BroadcastFrameClock] inside
 * `BaseComposeScene.render` → `sendFrame`), this runs during [ChoreographerManager.onVsync] —
 * before Compose `onFrameInner` / measure / `sendFrame`.
 *
 * Callbacks posted during touch, effect flush, or layout execute on the **next** vsync, not in the
 * current pointer/`sendFrame` stack.
 */
fun scheduleOhosSnapshotWrite(block: () -> Unit) {
    ChoreographerManager.postFrameCallback(
        object : FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                block()
            }
        }
    )
}
