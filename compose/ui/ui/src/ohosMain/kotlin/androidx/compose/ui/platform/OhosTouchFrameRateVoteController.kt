/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
 * SPDX-License-Identifier: Apache-2.0
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.compose.ui.platform

/**
 * Per-host touch vote. All calls, including scheduled callbacks, run on the UI thread. Render
 * requests acquire the vote; rendering completion releases it when no work remains. After the last
 * pointer is released, eligibility ends after [TOUCH_UP_WINDOW_MILLIS].
 */
internal class OhosTouchFrameRateVoteController(
    private val nowMillis: () -> Long,
    private val schedule: (Long, () -> Unit) -> (() -> Unit),
    private val onVoteChanged: (Boolean) -> Unit,
) {
    companion object {
        const val TOUCH_UP_WINDOW_MILLIS = 100L
    }

    private var hostActive = true
    private var disposed = false
    private var touchActive = false
    private var eligibleUntil = Long.MIN_VALUE
    private var voting = false
    private var cancelTimer: (() -> Unit)? = null
    private var generation = 0L

    fun onTouchActive(active: Boolean, hasPendingRenderRequest: Boolean = false) {
        if (disposed || !hostActive || touchActive == active) return
        touchActive = active
        if (active) {
            cancelExpiry()
            eligibleUntil = Long.MIN_VALUE
            // A request queued before DOWN may still be waiting for the first frame.
            if (hasPendingRenderRequest) onRenderRequest() else clearVote()
        } else {
            eligibleUntil = nowMillis() + TOUCH_UP_WINDOW_MILLIS
            if (voting) scheduleExpiry(TOUCH_UP_WINDOW_MILLIS)
        }
    }

    fun onRenderRequest() {
        if (disposed || !hostActive) return
        val now = nowMillis()
        if (!touchActive && now >= eligibleUntil) {
            clearVote()
            return
        }
        setVoting(true)
        if (!touchActive && cancelTimer == null) scheduleExpiry(eligibleUntil - now)
    }

    fun onRenderCompleted(hasPendingRenderRequest: Boolean) {
        if (disposed || !hostActive) return
        if (!hasPendingRenderRequest || (!touchActive && nowMillis() >= eligibleUntil)) {
            clearVote()
        }
    }

    fun setHostActive(active: Boolean) {
        if (disposed || hostActive == active) return
        hostActive = active
        if (!active) clear()
    }

    fun reapply() {
        if (disposed || !hostActive || !voting) return
        if (!touchActive && nowMillis() >= eligibleUntil) {
            clearVote()
        } else {
            onVoteChanged(true)
        }
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        clear()
    }

    private fun scheduleExpiry(delayMillis: Long) {
        val scheduledGeneration = generation
        cancelTimer =
            schedule(delayMillis) {
                if (disposed || !hostActive || scheduledGeneration != generation) return@schedule
                cancelTimer = null
                val remaining = eligibleUntil - nowMillis()
                if (remaining > 0) scheduleExpiry(remaining) else setVoting(false)
            }
    }

    private fun clear() {
        touchActive = false
        eligibleUntil = Long.MIN_VALUE
        clearVote()
    }

    private fun clearVote() {
        cancelExpiry()
        setVoting(false)
    }

    private fun cancelExpiry() {
        generation++
        cancelTimer?.invoke()
        cancelTimer = null
    }

    private fun setVoting(active: Boolean) {
        if (voting == active) return
        voting = active
        onVoteChanged(active)
    }
}
